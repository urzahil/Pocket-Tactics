package rocks.urzahil.pockettactics.data

import android.database.sqlite.SQLiteFullException
import com.github.luben.zstd.ZstdInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Properties
import java.util.concurrent.TimeUnit

data class DownloadProgress(
    val isRunning: Boolean = false,
    val puzzlesImported: Int = 0,
    val compressedBytesRead: Long = 0L,
    val totalCompressedBytes: Long = -1L,
    val statusText: String = "",
    val errorMessage: String? = null,
    /** False while the archive downloads, true while the downloaded archive is imported. */
    val isImporting: Boolean = false,
    /** True when a refresh check confirmed the installed catalog is already the latest release. */
    val alreadyUpToDate: Boolean = false
) {
    val fraction: Float?
        get() = when {
            !isRunning -> null
            totalCompressedBytes > 0L ->
                (compressedBytesRead.toFloat() / totalCompressedBytes.toFloat()).coerceIn(0f, 1f)
            else -> null
        }
}

/** The solved puzzles, as recorded in the user's progress database. */
interface SolvedLedger {
    /** Which of [puzzleIds] are solved; called with at most [PuzzleDao.MAX_IDS_PER_STATEMENT] ids. */
    suspend fun solvedAmong(puzzleIds: List<String>): Set<String>

    suspend fun allSolvedIds(): List<String>

    companion object {
        fun of(dao: ProgressDao): SolvedLedger = object : SolvedLedger {
            override suspend fun solvedAmong(puzzleIds: List<String>): Set<String> =
                dao.solvedAmong(puzzleIds).toSet()

            override suspend fun allSolvedIds(): List<String> = dao.allSolvedIds()
        }
    }
}

/**
 * Downloads the Lichess puzzle CSV archive to [archiveDir], then imports it directly into Room.
 *
 * Serves as the fallback when the prebuilt SQLite catalog release is unavailable. The compressed
 * archive is saved first so the import never holds a network connection open; dropped connections
 * resume from saved bytes.
 */
class LichessDownloader(
    private val catalogDb: CatalogDatabase,
    private val solvedLedger: SolvedLedger,
    private val archiveDir: File,
    private val okHttpClient: OkHttpClient = defaultClient(),
    private val archiveUrl: String = LICHESS_PUZZLE_DB_URL,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Pause before retry number [attempt] (1-based) after a failure. */
    private val retryDelayMs: (attempt: Int) -> Long = { attempt -> minOf(2_000L shl (attempt - 1), 30_000L) },
    /** Free bytes on [File]'s volume; the app counts clearable caches too (see PocketTacticsApplication). */
    //noinspection UsableSpace
    private val freeSpace: (File) -> Long = { it.usableSpace },
    /** Shrinks the database's write-ahead log after an import has written through it. */
    private val compactLog: () -> Unit = { catalogDb.checkpointWal() },
    /** Bytes the catalog database already takes on disk, which an import reuses. */
    private val catalogBytes: () -> Long = { catalogDb.catalogBytes() },
    /** Whether [Throwable] means the database could not grow because storage is full. */
    private val isStorageFull: (Throwable) -> Boolean = { it is SQLiteFullException },
    /** Called after a direct CSV import succeeds (e.g. to clear stale prebuilt manifest metadata). */
    private val onCsvImported: suspend () -> Unit = {},
    /** Receives a summary of each completed import, to check the storage estimates against. */
    private val log: (String) -> Unit = {}
) : CatalogDownloader {

    /** Convenience constructor for unit tests with a fixed [PuzzleDao]. */
    constructor(
        puzzleDao: PuzzleDao,
        solvedLedger: SolvedLedger,
        archiveDir: File,
        okHttpClient: OkHttpClient = defaultClient(),
        archiveUrl: String = LICHESS_PUZZLE_DB_URL,
        clock: () -> Long = System::currentTimeMillis,
        retryDelayMs: (attempt: Int) -> Long = { attempt -> minOf(2_000L shl (attempt - 1), 30_000L) },
        freeSpace: (File) -> Long = { it.usableSpace },
        compactLog: () -> Unit = {},
        catalogBytes: () -> Long = { 0L },
        isStorageFull: (Throwable) -> Boolean = { it is SQLiteFullException },
        log: (String) -> Unit = {}
    ) : this(
        catalogDb = CatalogDatabase.fixed(puzzleDao),
        solvedLedger = solvedLedger,
        archiveDir = archiveDir,
        okHttpClient = okHttpClient,
        archiveUrl = archiveUrl,
        clock = clock,
        retryDelayMs = retryDelayMs,
        freeSpace = freeSpace,
        compactLog = compactLog,
        catalogBytes = catalogBytes,
        isStorageFull = isStorageFull,
        log = log
    )

    companion object {
        const val LICHESS_PUZZLE_DB_URL = "https://database.lichess.org/lichess_db_puzzle.csv.zst"

        private const val UPDATE_HINT = "An app update may be needed to read it."

        // Solved IDs are preloaded once into memory and there is no puzzle_themes table to delete
        // from, so batches are no longer capped by SQLite's 999 bind-parameter limit.
        internal const val BATCH_SIZE = 10_000

        /** Failed attempts in a row, with no new bytes saved, before the download gives up. */
        internal const val MAX_FAILED_ATTEMPTS = 5

        /** A finished archive left by an import that did not complete is reused for this long. */
        internal const val COMPLETE_ARCHIVE_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

        /**
         * Size of the imported v7 catalog per byte of compressed CSV archive. Without the 24M-row
         * `puzzle_themes` table (~1.84 GB) or `index_puzzles_rating`, 310 MB of CSV imports to
         * roughly ~1.3–1.5 GB (~4.5–5x).
         */
        internal const val CATALOG_BYTES_PER_ARCHIVE_BYTE = 5L

        /** Room kept free beyond the estimated catalog, for the write-ahead log and the like. */
        internal const val SPACE_MARGIN_BYTES = 128L * 1024 * 1024

        /**
         * Most rows, in percent, that may fail to parse before an import counts as unreadable.
         * The real archive has none; many suggest its format changed under the parser.
         */
        internal const val MAX_REJECTED_PERCENT = 1

        /**
         * An archive with fewer puzzles than this share of the catalog, in percent, is not trusted
         * to replace it: Lichess adds puzzles and rarely removes any.
         */
        internal const val MIN_RETAINED_PERCENT = 50

        private const val PROGRESS_INTERVAL_MS = 150L
        private const val ARCHIVE_FILE = "lichess_db_puzzle.csv.zst.part"
        private const val META_FILE = "lichess_db_puzzle.csv.zst.meta"

        // HTTP/1.1: a single long transfer gains nothing from HTTP/2, whose stream resets
        // ("stream was reset: PROTOCOL_ERROR") were the most common way downloads failed.
        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val archiveFile get() = File(archiveDir, ARCHIVE_FILE)
    private val metaFile get() = File(archiveDir, META_FILE)

    /** What the server said about the archive being saved: how to resume it and how big it is. */
    private data class ArchiveMeta(val validator: String, val totalBytes: Long, val completedAtMs: Long = 0L)

    /** A failure that retrying will not fix, such as HTTP 404 or a full disk. */
    private class PermanentDownloadException(message: String) : IOException(message)

    /** What one pass over the archive read. */
    private class ImportCounts(val imported: Int, val rejected: Int)

    /**
     * Downloads the full archive, then imports it. Rows are upserted, so the existing catalog
     * stays playable while this runs. Puzzles missing from the new archive are removed only after
     * the whole archive has been imported; a failed or stopped run keeps every puzzle stored before
     * plus everything imported so far.
     *
     * Returns the number of puzzles imported.
     */
    override suspend fun downloadFullDatabase(
        isRefresh: Boolean,
        onProgress: suspend (DownloadProgress) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val importId = clock()
        onProgress(DownloadProgress(isRunning = true, statusText = "Connecting to database…"))

        val totalBytes = downloadArchive(onProgress)

        // A finished archive kept from an earlier run skips the download's own check.
        val importNeeds = importSpaceNeeded(totalBytes)
        val freeBeforeImport = freeSpace(archiveDir)
        if (freeBeforeImport < importNeeds) {
            throw PermanentDownloadException(notEnoughStorage(importNeeds, freeBeforeImport))
        }
        // What the archive is checked against before it may replace the catalog.
        val catalogSizeBefore = catalogDb.withDao { it.countPuzzles() }
        val catalogBytesBefore = catalogBytes()
        val importStartMs = clock()
        var peakCatalogBytes = catalogBytesBefore
        var rejectedCount = 0

        var importedCount = 0
        var completed = false
        val themeCounts = ThemeRatingCounter()
        val existingDict = catalogDb.withDao { it.getAllThemeDict() }
        val themeEncoder = if (existingDict.isEmpty()) {
            ThemeBitEncoder.withKnownThemes()
        } else {
            ThemeBitEncoder(existingDict)
        }
        try {
            val importingText = if (isRefresh) {
                "Refreshing puzzles…"
            } else {
                "Importing puzzles…"
            }
            try {
                val counts = importArchive(totalBytes, importId, themeCounts, themeEncoder) { count, bytesRead ->
                    peakCatalogBytes = maxOf(peakCatalogBytes, catalogBytes())
                    onProgress(
                        DownloadProgress(
                            isRunning = true,
                            puzzlesImported = count,
                            compressedBytesRead = bytesRead,
                            totalCompressedBytes = totalBytes,
                            statusText = importingText,
                            isImporting = true
                        )
                    )
                }
                importedCount = counts.imported
                rejectedCount = counts.rejected
                checkImportIsComplete(counts, catalogSizeBefore)
            } catch (e: IOException) {
                // A complete archive that cannot be read is corrupt; download it again next time.
                deleteArchive()
                throw e
            } catch (e: Exception) {
                if (e is CancellationException || !isStorageFull(e)) throw e
                // Free the archive's space too, so a full phone recovers; a retry downloads it again
                // and reuses the rows imported so far.
                deleteArchive()
                val needed = totalBytes + importSpaceNeeded(totalBytes)
                throw PermanentDownloadException(
                    "Storage ran out while importing puzzles. " + notEnoughStorage(needed, freeSpace(archiveDir))
                ).apply { initCause(e) }
            }

            if (importedCount > 0) {
                // Only scan/prune stale rows when refreshing an existing catalog; on a fresh empty
                // import there are zero stale rows, saving an unnecessary full table scan.
                if (catalogSizeBefore > 0) {
                    onProgress(
                        DownloadProgress(
                            isRunning = true,
                            puzzlesImported = importedCount,
                            statusText = "Removing puzzles no longer in the archive…",
                            isImporting = true
                        )
                    )
                    catalogDb.withDao { it.pruneCatalogToImport(importId) }
                }
                val themeTotals = themeCounts.totalByTheme()
                val bitMap = themeEncoder.allBitIndices()
                val rareBitIndices = bitMap.entries
                    .asSequence()
                    .filter { (themeTotals[it.key] ?: 0) < ThemeBits.RARE_THEME_THRESHOLD }
                    .map { it.value }
                    .toList()
                catalogDb.withDao { dao ->
                    dao.rebuildRareThemes(rareBitIndices)
                    dao.replaceThemeCounts(themeCounts.toEntities(), dao.catalogGeneration())
                }
            }
            deleteArchive()
            if (importedCount > 0) onCsvImported()
            completed = true
            log(
                "Imported $importedCount puzzles ($rejectedCount unreadable rows) from a " +
                    "${totalBytes.toMegabytes()} MB archive in ${(clock() - importStartMs) / 1000} s. " +
                    "Catalog ${catalogBytesBefore.toMegabytes()} MB before, ${catalogBytes().toMegabytes()} MB after, " +
                    "${peakCatalogBytes.toMegabytes()} MB at most with its log; estimated " +
                    "${(totalBytes * CATALOG_BYTES_PER_ARCHIVE_BYTE).toMegabytes()} MB. Free storage " +
                    "${freeBeforeImport.toMegabytes()} MB before, ${freeSpace(archiveDir).toMegabytes()} MB after."
            )
        } finally {
            // Batches already keep solved flags; this catches puzzles solved while their batch was
            // being written. NonCancellable because after a cancelled download a plain suspend
            // call would throw immediately.
            if (importedCount > 0) {
                withContext(NonCancellable) {
                    try {
                        catalogDb.withDao { it.markAllSolved(solvedLedger.allSolvedIds()) }
                        compactLog()
                    } catch (e: Exception) {
                        // Do not hide the failure that is already on its way out.
                        if (completed) throw e
                    }
                }
            }
        }

        importedCount
    }

    /** Saves the whole archive to [archiveFile], resuming any earlier part. Returns its size. */
    private suspend fun downloadArchive(onProgress: suspend (DownloadProgress) -> Unit): Long {
        archiveDir.mkdirs()
        var meta = readMeta()
        if (meta == null || archiveFile.length() > meta.totalBytes) {
            deleteArchive()
            meta = null
        } else if (meta.completedAtMs > 0L) {
            if (clock() - meta.completedAtMs <= COMPLETE_ARCHIVE_MAX_AGE_MS && archiveFile.length() == meta.totalBytes) {
                return meta.totalBytes
            }
            deleteArchive()
            meta = null
        }

        var failedAttempts = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val sizeBefore = archiveFile.length()
            try {
                meta = downloadOnce(meta, onProgress)
                val done = meta.copy(completedAtMs = clock())
                writeMeta(done)
                return done.totalBytes
            } catch (e: CancellationException) {
                throw e
            } catch (e: PermanentDownloadException) {
                throw e
            } catch (e: IOException) {
                meta = readMeta()
                if (archiveFile.length() > sizeBefore) failedAttempts = 0
                failedAttempts++
                if (failedAttempts >= MAX_FAILED_ATTEMPTS) throw e
                onProgress(
                    DownloadProgress(
                        isRunning = true,
                        compressedBytesRead = archiveFile.length(),
                        totalCompressedBytes = meta?.totalBytes ?: -1L,
                        statusText = "Connection lost, retrying…"
                    )
                )
                delay(retryDelayMs(failedAttempts))
            }
        }
    }

    /**
     * One request: asks for the rest of the archive when part of it is saved, or all of it.
     * Returns once the archive is complete; throws [IOException] if the connection drops.
     */
    private suspend fun downloadOnce(
        knownMeta: ArchiveMeta?,
        onProgress: suspend (DownloadProgress) -> Unit
    ): ArchiveMeta {
        val saved = if (knownMeta != null) archiveFile.length() else 0L
        val request = Request.Builder()
            .url(archiveUrl)
            .header("User-Agent", "PocketTactics-Android/1.0")
            .apply {
                if (knownMeta != null && saved > 0L) {
                    header("Range", "bytes=$saved-")
                    // The server sends the whole file instead if the archive changed since.
                    header("If-Range", knownMeta.validator)
                }
            }
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            // A resumed part must continue the saved bytes of the same archive, and be its rest.
            val resumed = response.code == 206 && knownMeta != null &&
                contentRange(response) == ContentRange(saved, knownMeta.totalBytes) &&
                response.body.contentLength().let { it < 0L || it == knownMeta.totalBytes - saved }
            val meta: ArchiveMeta
            val startAt: Long
            when {
                resumed -> {
                    meta = knownMeta!!
                    startAt = saved
                }
                response.isSuccessful && response.code != 206 -> {
                    val total = response.body.contentLength()
                    meta = ArchiveMeta(
                        validator = response.header("ETag") ?: response.header("Last-Modified").orEmpty(),
                        totalBytes = total
                    )
                    startAt = 0L
                }
                response.code == 206 -> {
                    // A range we did not ask for: start over.
                    deleteArchive()
                    throw IOException("Lichess server sent an unexpected part of the archive.")
                }
                response.code == 416 -> {
                    deleteArchive()
                    throw IOException("Lichess server could not resume the download.")
                }
                response.code >= 500 || response.code == 408 || response.code == 429 ->
                    throw IOException("Lichess server returned HTTP ${response.code}")
                else -> throw PermanentDownloadException("Lichess server returned HTTP ${response.code}")
            }

            if (meta.totalBytes > 0L) {
                // The archive's rest, then room for the import that follows it.
                val needed = meta.totalBytes - startAt + importSpaceNeeded(meta.totalBytes)
                // Starting over overwrites the saved part, so its space counts as free.
                val reclaimed = if (startAt == 0L) archiveFile.length() else 0L
                val free = freeSpace(archiveDir)
                if (free < needed - reclaimed) {
                    throw PermanentDownloadException(notEnoughStorage(needed - reclaimed, free))
                }
            }
            // Resuming needs a validator and a known size; without them the part is not kept.
            if (meta.validator.isNotEmpty() && meta.totalBytes > 0L) writeMeta(meta) else metaFile.delete()

            val total = meta.totalBytes
            var written = startAt
            var lastEmitMs = 0L
            FileOutputStream(archiveFile, startAt > 0L).use { out ->
                response.body.byteStream().use { input ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        written += n
                        val now = clock()
                        if (now - lastEmitMs >= PROGRESS_INTERVAL_MS) {
                            lastEmitMs = now
                            onProgress(
                                DownloadProgress(
                                    isRunning = true,
                                    compressedBytesRead = written,
                                    totalCompressedBytes = total,
                                    statusText = "Downloading archive…"
                                )
                            )
                        }
                    }
                }
            }
            // A connection that closes early can look like a normal end of stream.
            if (total > 0L && written < total) {
                throw IOException("Download ended early.")
            }
            return if (total > 0L) meta else meta.copy(totalBytes = written)
        }
    }

    /**
     * Free storage an import of an archive of [archiveBytes] needs: the catalog it builds, less
     * what the catalog already takes, since a refresh rewrites rows in place.
     */
    private fun importSpaceNeeded(archiveBytes: Long): Long =
        (archiveBytes * CATALOG_BYTES_PER_ARCHIVE_BYTE - catalogBytes()).coerceAtLeast(0L) + SPACE_MARGIN_BYTES

    /**
     * Throws unless the archive was read well enough to replace the catalog: only then are the
     * puzzles it lacks removed. On failure the rows already written stay, alongside every
     * puzzle stored before, as after a stopped download.
     */
    private fun checkImportIsComplete(counts: ImportCounts, catalogSizeBefore: Int) {
        val rows = counts.imported.toLong() + counts.rejected
        if (counts.rejected * 100L > rows * MAX_REJECTED_PERCENT) {
            throw PermanentDownloadException(
                "%,d of %,d puzzles in the archive could not be read, so the puzzles already stored were kept. "
                    .format(counts.rejected, rows) + UPDATE_HINT
            )
        }
        if (counts.imported * 100L < catalogSizeBefore.toLong() * MIN_RETAINED_PERCENT) {
            throw PermanentDownloadException(
                "The archive holds only %,d puzzles, far fewer than the %,d stored, so they were kept."
                    .format(counts.imported, catalogSizeBefore)
            )
        }
    }

    private fun notEnoughStorage(neededBytes: Long, freeBytes: Long): String =
        "Not enough free storage: %,d MB needed, %,d MB free.".format(
            neededBytes.toMegabytes(),
            freeBytes / (1024 * 1024)
        )

    private fun Long.toMegabytes(): Long = (this + (1024 * 1024 - 1)) / (1024 * 1024)

    /** Where a 206 response's bytes start, and the size of the whole file it is part of. */
    private data class ContentRange(val start: Long, val total: Long)

    private fun contentRange(response: Response): ContentRange? {
        val match = response.header("Content-Range")
            ?.let { Regex("""bytes (\d+)-(\d+)/(\d+)""").matchEntire(it.trim()) }
            ?: return null
        val (start, end, total) = match.destructured
        val range = ContentRange(start.toLongOrNull() ?: return null, total.toLongOrNull() ?: return null)
        // The part must run to the end of the file: the request asked for everything after start.
        return range.takeIf { end.toLongOrNull() == range.total - 1 }
    }

    private suspend fun importArchive(
        totalBytes: Long,
        importId: Long,
        themeCounts: ThemeRatingCounter,
        themeEncoder: ThemeBitEncoder,
        onProgress: suspend (importedSoFar: Int, bytesRead: Long) -> Unit
    ): ImportCounts {
        val counting = CountingInputStream(BufferedInputStream(FileInputStream(archiveFile), 128 * 1024))
        var lastEmitMs = 0L
        var imported = 0
        onProgress(0, 0L)
        val counts = importStream(counting, importId, themeCounts, themeEncoder) { count ->
            imported = count
            val now = clock()
            if (now - lastEmitMs >= PROGRESS_INTERVAL_MS) {
                lastEmitMs = now
                onProgress(count, counting.bytesRead)
            }
        }
        if (counting.bytesRead < totalBytes) throw IOException("The downloaded archive is incomplete.")
        onProgress(imported, totalBytes)
        return counts
    }

    private suspend fun importStream(
        compressed: InputStream,
        importId: Long,
        themeCounts: ThemeRatingCounter,
        themeEncoder: ThemeBitEncoder,
        onBatchStored: suspend (importedSoFar: Int) -> Unit
    ): ImportCounts {
        var importedCount = 0
        var rejectedCount = 0
        val puzzleBatch = ArrayList<PuzzleEntity>(BATCH_SIZE)
        // Load all solved IDs once instead of querying ProgressDatabase on every batch.
        val solvedIds = solvedLedger.allSolvedIds().toHashSet()

        suspend fun flush() {
            if (puzzleBatch.isEmpty()) return
            currentCoroutineContext().ensureActive()
            if (solvedIds.isNotEmpty()) {
                for (i in puzzleBatch.indices) {
                    if (puzzleBatch[i].id in solvedIds) puzzleBatch[i] = puzzleBatch[i].copy(isSolved = true)
                }
            }
            val newDictEntries = themeEncoder.drainNewEntries()
            // Room copies the rows into its statements, so the batch can be reused afterwards.
            catalogDb.withDao { it.insertBatch(puzzleBatch, newDictEntries) }
            for (i in puzzleBatch.indices) {
                val puzzle = puzzleBatch[i]
                if (!puzzle.isSolved) themeCounts.addSpaceSeparated(puzzle.themes, puzzle.rating)
            }
            importedCount += puzzleBatch.size
            puzzleBatch.clear()
            onBatchStored(importedCount)
        }

        ZstdInputStream(compressed).use { zstdIn ->
            BufferedReader(InputStreamReader(zstdIn, Charsets.UTF_8), 256 * 1024).use { reader ->
                // Columns read by position: a reordered or renamed archive must not be imported
                // as if it were the format the parser knows.
                var header = reader.readLine()
                while (header != null && header.isBlank()) header = reader.readLine()
                if (header == null || !LichessCsvParser.isExpectedHeader(header)) {
                    throw PermanentDownloadException(
                        "The puzzle archive is not in the format this version expects. $UPDATE_HINT"
                    )
                }
                // The precomputed theme counts go stale with the first batch; a complete import
                // rewrites them, and otherwise the app rebuilds them (ThemeCountsBuilder).
                catalogDb.withDao { it.bumpCatalogGeneration() }
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    val parsed = LichessCsvParser.parseLine(line, importId, themeEncoder)
                    if (parsed == null) {
                        rejectedCount++
                        continue
                    }
                    puzzleBatch.add(parsed)
                    if (puzzleBatch.size >= BATCH_SIZE) flush()
                }
                flush()
            }
        }
        return ImportCounts(importedCount, rejectedCount)
    }

    private fun readMeta(): ArchiveMeta? {
        if (!metaFile.exists() || !archiveFile.exists()) return null
        return try {
            val props = Properties().apply { metaFile.inputStream().use { load(it) } }
            ArchiveMeta(
                validator = props.getProperty("validator")?.takeIf { it.isNotEmpty() } ?: return null,
                totalBytes = props.getProperty("totalBytes")?.toLongOrNull()?.takeIf { it > 0L } ?: return null,
                completedAtMs = props.getProperty("completedAtMs")?.toLongOrNull() ?: 0L
            )
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun writeMeta(meta: ArchiveMeta) {
        val props = Properties().apply {
            setProperty("validator", meta.validator)
            setProperty("totalBytes", meta.totalBytes.toString())
            setProperty("completedAtMs", meta.completedAtMs.toString())
        }
        metaFile.outputStream().use { props.store(it, null) }
    }

    private fun deleteArchive() {
        archiveFile.delete()
        metaFile.delete()
    }

    private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
        @Volatile
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = super.read()
            if (b != -1) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) bytesRead += count
            return count
        }
    }
}
