package rocks.urzahil.pockettactics.data

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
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
     * Closes the current catalog database, deletes its files to reclaim space, invokes [writeInto]
     * to stream the new SQLite file into a temporary path, renames it into place, reopens Room,
     * invokes [onReopened] (e.g. to replay solved flags), and publishes the new DAO to [daoFlow].
     */
    suspend fun replaceDatabaseFile(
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
 * Uses a lightweight reader counter + swap mutex so concurrent queries run without blocking each
 * other, while [replaceDatabaseFile] cleanly drains in-flight calls and detaches Room flows before
 * closing and replacing `pocket_tactics.db`.
 */
class RoomCatalogDatabaseHolder(
    private val context: Context,
    private val progressDao: () -> ProgressDao
) : CatalogDatabase {

    private val appContext = context.applicationContext
    private val dbFile: File get() = appContext.getDatabasePath(AppDatabase.FILE_NAME)

    private val swapMutex = Mutex()
    private val stateMutex = Mutex()

    @Volatile
    private var currentDb: AppDatabase = AppDatabase.open(appContext, progressDao)

    private val _daoFlow = MutableStateFlow<PuzzleDao?>(currentDb.puzzleDao())
    override val daoFlow: StateFlow<PuzzleDao?> = _daoFlow.asStateFlow()

    private var swapping = false
    private var activeCalls = 0
    private var drainedSignal: CompletableDeferred<Unit>? = null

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
            val acquired = stateMutex.withLock {
                if (!swapping) {
                    activeCalls++
                    currentDb.puzzleDao()
                } else {
                    null
                }
            }
            if (acquired != null) return acquired
            // Wait until the swap finishes and publishes the reopened DAO.
            _daoFlow.filterNotNull().first()
        }
    }

    private suspend fun releaseDao() {
        stateMutex.withLock {
            activeCalls--
            if (swapping && activeCalls == 0) {
                drainedSignal?.complete(Unit)
                drainedSignal = null
            }
        }
    }

    override suspend fun replaceDatabaseFile(
        writeInto: suspend (tempDbFile: File) -> Unit,
        onReopened: suspend (PuzzleDao) -> Unit
    ) = swapMutex.withLock {
        val oldDb: AppDatabase
        val waitForDrain: CompletableDeferred<Unit>?
        stateMutex.withLock {
            swapping = true
            oldDb = currentDb
            waitForDrain = if (activeCalls > 0) {
                CompletableDeferred<Unit>().also { drainedSignal = it }
            } else {
                null
            }
        }

        // Detach live Room Flow observers so they close their cursors.
        _daoFlow.value = null
        waitForDrain?.await()

        val target = dbFile
        val parent = target.parentFile?.apply { mkdirs() }
            ?: throw IOException("Database directory is unavailable.")
        val tempFile = File(parent, "${AppDatabase.FILE_NAME}.incoming")

        var replaced = false
        try {
            withContext(Dispatchers.IO) {
                oldDb.close()
                deleteDbFiles(target)
                tempFile.delete()
                writeInto(tempFile)
                if (!tempFile.exists() || tempFile.length() == 0L) {
                    throw IOException("Unpacked catalog database file is missing or empty.")
                }
                if (!tempFile.renameTo(target)) {
                    throw IOException("Could not move unpacked catalog database into place.")
                }
            }

            val reopened = AppDatabase.open(appContext, progressDao)
            try {
                onReopened(reopened.puzzleDao())
            } catch (e: Exception) {
                reopened.close()
                throw e
            }

            stateMutex.withLock {
                currentDb = reopened
                swapping = false
            }
            _daoFlow.value = reopened.puzzleDao()
            replaced = true
        } finally {
            if (!replaced) {
                tempFile.delete()
                val recovered = AppDatabase.open(appContext, progressDao)
                stateMutex.withLock {
                    currentDb = recovered
                    swapping = false
                }
                _daoFlow.value = recovered.puzzleDao()
            }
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
}
