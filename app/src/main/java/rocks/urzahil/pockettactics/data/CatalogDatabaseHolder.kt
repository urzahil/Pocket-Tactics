package rocks.urzahil.pockettactics.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Owns the open catalog [PuzzleDao] and coordinates atomic on-disk replacement of the catalog
 * SQLite file (for prebuilt database downloads) without crashing live Room [kotlinx.coroutines.flow.Flow]
 * observers or racing in-flight queries.
 */
interface CatalogDatabase {
    /**
     * Current catalog DAO, or `null` briefly during an on-disk database swap so Room [kotlinx.coroutines.flow.Flow]
     * collectors unsubscribe and close their cursors before the old SQLite file is closed.
     */
    val daoFlow: StateFlow<PuzzleDao?>

    /** Runs [block] against the active catalog DAO, waiting if a database swap is in progress. */
    suspend fun <T> withDao(block: suspend (PuzzleDao) -> T): T

    /**
     * The Room identity hash this app build expects of a catalog file, or `null` if unknown. A
     * prebuilt catalog built from a different schema must not replace the live one.
     */
    suspend fun schemaIdentityHash(): String? = null

    /**
     * Replaces the catalog with a new SQLite file that [writeInto] streams into a temporary path.
     * The file is checked against this app's schema before it goes live, then Room is reopened,
     * [onReopened] runs (e.g. to replay solved flags) and the new DAO is published to [daoFlow].
     *
     * With [deleteOldFirst] the current catalog is deleted before [writeInto] runs, so the device
     * never holds two uncompressed copies; that step then finishes even if the caller is
     * cancelled, as stopping it would leave no catalog at all. Without it, the current catalog
     * stays live and untouched until the new file has been written and checked. Once the old
     * catalog is gone, the rest of the swap also finishes regardless of cancellation.
     */
    suspend fun replaceDatabaseFile(
        deleteOldFirst: Boolean,
        writeInto: suspend (tempDbFile: File) -> Unit,
        onReopened: suspend (PuzzleDao) -> Unit = {}
    )

    /** Total bytes currently occupied by the catalog database and its write-ahead log on disk. */
    fun catalogBytes(): Long

    /** Best-effort WAL checkpoint + truncation after a direct CSV import. */
    fun checkpointWal()

    companion object {
        /** Simple non-swappable wrapper around a single [PuzzleDao], for unit tests. */
        fun fixed(dao: PuzzleDao): CatalogDatabase = object : CatalogDatabase {
            override val daoFlow: StateFlow<PuzzleDao?> = MutableStateFlow(dao)

            override suspend fun <T> withDao(block: suspend (PuzzleDao) -> T): T = block(dao)

            override suspend fun replaceDatabaseFile(
                deleteOldFirst: Boolean,
                writeInto: suspend (tempDbFile: File) -> Unit,
                onReopened: suspend (PuzzleDao) -> Unit
            ) {
                throw UnsupportedOperationException("Fixed CatalogDatabase does not support file swaps")
            }

            override fun catalogBytes(): Long = 0L

            override fun checkpointWal() {}
        }
    }
}

/**
 * Production [CatalogDatabase] backed by [AppDatabase].
 *
 * Counts in-flight [withDao] calls so they run without blocking each other, while
 * [replaceDatabaseFile] drains them and detaches Room flows before closing and replacing
 * `pocket_tactics.db`. The bookkeeping never suspends, so a cancelled caller cannot leave a call
 * counted and the next swap waiting for it forever.
 */
class RoomCatalogDatabaseHolder(
    context: Context,
    private val progressDao: () -> ProgressDao
) : CatalogDatabase {

    private val appContext = context.applicationContext
    private val dbFile: File get() = appContext.getDatabasePath(AppDatabase.FILE_NAME)

    private val swapMutex = Mutex()

    /** Guards [currentDb], [swapping], [activeCalls] and [drained]. */
    private val lock = Any()

    @Volatile
    private var currentDb: AppDatabase = AppDatabase.open(appContext, progressDao)

    private val _daoFlow = MutableStateFlow<PuzzleDao?>(currentDb.puzzleDao())
    override val daoFlow: StateFlow<PuzzleDao?> = _daoFlow.asStateFlow()

    private var swapping = false
    private var activeCalls = 0
    private var drained: CompletableDeferred<Unit>? = null

    override suspend fun <T> withDao(block: suspend (PuzzleDao) -> T): T {
        val dao = acquireDao()
        return try {
            block(dao)
        } finally {
            releaseDao()
        }
    }

    private suspend fun acquireDao(): PuzzleDao {
        while (true) {
            synchronized(lock) {
                if (!swapping) {
                    activeCalls++
                    return currentDb.puzzleDao()
                }
            }
            // A swap sets daoFlow to null under the lock, so this waits for it to finish.
            _daoFlow.filterNotNull().first()
        }
    }

    private fun releaseDao() {
        val signal = synchronized(lock) {
            activeCalls--
            if (swapping && activeCalls == 0) drained.also { drained = null } else null
        }
        signal?.complete(Unit)
    }

    /**
     * Stops new calls and detaches Room flows. Returns the current database and, if calls are
     * still running, a signal that completes once the last of them has finished.
     */
    private fun beginSwap(): Pair<AppDatabase, CompletableDeferred<Unit>?> = synchronized(lock) {
        swapping = true
        _daoFlow.value = null
        val wait = if (activeCalls > 0) CompletableDeferred<Unit>().also { drained = it } else null
        currentDb to wait
    }

    private fun finishSwap(db: AppDatabase) {
        synchronized(lock) {
            currentDb = db
            swapping = false
            drained = null
            _daoFlow.value = db.puzzleDao()
        }
    }

    override suspend fun schemaIdentityHash(): String? = withContext(Dispatchers.IO) {
        try {
            withDao { currentDb.identityHash() }
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun replaceDatabaseFile(
        deleteOldFirst: Boolean,
        writeInto: suspend (tempDbFile: File) -> Unit,
        onReopened: suspend (PuzzleDao) -> Unit
    ) = swapMutex.withLock {
        val expectedHash = schemaIdentityHash()
        val target = dbFile
        val parent = target.parentFile?.apply { mkdirs() }
            ?: throw IOException("Database directory is unavailable.")
        val tempFile = File(parent, "${AppDatabase.FILE_NAME}.incoming")

        var oldDb: AppDatabase? = null
        var oldDbClosed = false
        var oldFilesDeleted = false
        var installed = false
        try {
            withContext(Dispatchers.IO) { tempFile.delete() }
            if (!deleteOldFirst) {
                // The current catalog stays playable while the new one is written.
                withContext(Dispatchers.IO) {
                    writeInto(tempFile)
                    checkCompatible(tempFile, expectedHash)
                }
            }

            val (db, drainedSignal) = beginSwap()
            oldDb = db
            drainedSignal?.await()
            withContext(NonCancellable + Dispatchers.IO) {
                db.close()
                oldDbClosed = true
            }
            if (deleteOldFirst) {
                withContext(NonCancellable + Dispatchers.IO) {
                    deleteDbFiles(target)
                    oldFilesDeleted = true
                    writeInto(tempFile)
                    checkCompatible(tempFile, expectedHash)
                }
            }
            withContext(NonCancellable + Dispatchers.IO) {
                deleteDbFiles(target)
                oldFilesDeleted = true
                if (!tempFile.renameTo(target)) {
                    throw IOException("Could not move unpacked catalog database into place.")
                }
            }

            // From here the new file is in place and the old one gone, so finish even if cancelled.
            val reopened = AppDatabase.open(appContext, progressDao)
            try {
                withContext(NonCancellable + Dispatchers.IO) {
                    // Room opens lazily; open now so a file it rejects fails here, not in the UI.
                    try {
                        reopened.openHelper.writableDatabase
                    } catch (e: IOException) {
                        throw e
                    } catch (e: Exception) {
                        throw IOException("The unpacked catalog could not be opened: ${e.message}", e)
                    }
                    onReopened(reopened.puzzleDao())
                }
            } catch (e: Throwable) {
                reopened.close()
                throw e
            }
            finishSwap(reopened)
            installed = true
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                tempFile.delete()
                val detached = oldDb
                if (detached != null && !installed) {
                    when {
                        !oldDbClosed -> finishSwap(detached)
                        else -> {
                            // Never leave a half-written or rejected file where Room would open it.
                            if (oldFilesDeleted) deleteDbFiles(target)
                            finishSwap(AppDatabase.open(appContext, progressDao))
                        }
                    }
                }
            }
        }
    }

    /**
     * Rejects a file this build of Room would refuse to open (or would migrate or wipe): it must be
     * at [AppDatabase.SCHEMA_VERSION] and, when [expectedHash] is known, have the same identity hash.
     */
    private fun checkCompatible(file: File, expectedHash: String?) {
        if (!file.exists() || file.length() == 0L) {
            throw IOException("Unpacked catalog database file is missing or empty.")
        }
        val (version, hash) = try {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val version = db.version
                val hash = db.rawQuery(IDENTITY_HASH_QUERY, null).use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
                version to hash
            }
        } catch (e: Exception) {
            throw IOException("Unpacked catalog is not a readable database: ${e.message}", e)
        }
        if (version != AppDatabase.SCHEMA_VERSION) {
            throw IOException("Unpacked catalog is schema v$version, app expects v${AppDatabase.SCHEMA_VERSION}.")
        }
        if (expectedHash != null && hash != expectedHash) {
            throw IOException("Unpacked catalog was built from a different v$version schema.")
        }
    }

    override fun catalogBytes(): Long {
        val file = dbFile
        return file.length() + File(file.path + "-wal").length()
    }

    override fun checkpointWal() {
        currentDb.checkpointWal()
    }

    private fun deleteDbFiles(base: File) {
        base.delete()
        File(base.path + "-wal").delete()
        File(base.path + "-shm").delete()
        File(base.path + "-journal").delete()
    }

    private companion object {
        const val IDENTITY_HASH_QUERY = "SELECT identity_hash FROM room_master_table WHERE id = 42"

        /** The identity hash Room stored when it created or validated this open database. */
        fun AppDatabase.identityHash(): String? =
            openHelper.readableDatabase.query(IDENTITY_HASH_QUERY).use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
    }
}
