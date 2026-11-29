package rocks.urzahil.pockettactics.data

import com.github.luben.zstd.ZstdInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class DownloadProgress(
    val isRunning: Boolean = false,
    val puzzlesImported: Int = 0,
    val compressedBytesRead: Long = 0L,
    val totalCompressedBytes: Long = -1L,
    val statusText: String = "",
    val errorMessage: String? = null
) {
    val fraction: Float?
        get() = when {
            !isRunning -> null
            totalCompressedBytes > 0L ->
                (compressedBytesRead.toFloat() / totalCompressedBytes.toFloat()).coerceIn(0f, 1f)
            else -> null
        }
}

class LichessDownloader(
    private val puzzleDao: PuzzleDao,
    private val okHttpClient: OkHttpClient = defaultClient(),
    private val archiveUrl: String = LICHESS_PUZZLE_DB_URL,
    private val clock: () -> Long = System::currentTimeMillis
) {

    companion object {
        const val LICHESS_PUZZLE_DB_URL = "https://database.lichess.org/lichess_db_puzzle.csv.zst"

        // Each batch binds one parameter per puzzle id; older SQLite builds allow at most 999.
        internal const val BATCH_SIZE = 500
        private const val PROGRESS_INTERVAL_MS = 150L

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /**
     * Streams and decompresses the full Lichess .csv.zst archive straight into Room, without
     * writing an uncompressed copy to disk.
     *
     * Rows are upserted, so the existing catalog stays playable while this runs. Puzzles missing
     * from the new archive are removed only after the whole archive has been imported; a failed or
     * cancelled download keeps every puzzle stored before plus everything imported so far.
     *
     * Returns the number of puzzles imported.
     */
    suspend fun downloadFullDatabase(
        isRefresh: Boolean,
        onProgress: suspend (DownloadProgress) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val importId = clock()
        val streamingText = if (isRefresh) {
            "Refreshing catalog (solved progress preserved)…"
        } else {
            "Streaming full Lichess archive…"
        }
        onProgress(DownloadProgress(isRunning = true, statusText = "Connecting to Lichess database…"))

        val request = Request.Builder()
            .url(archiveUrl)
            .header("User-Agent", "PocketTactics-Android/1.0")
            .build()

        var importedCount = 0
        try {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Lichess server returned HTTP ${response.code}")
                }
                val body = response.body
                val totalBytes = body.contentLength()
                val countingStream = CountingInputStream(BufferedInputStream(body.byteStream(), 128 * 1024))
                var lastEmitMs = 0L

                importStream(countingStream, importId) { count ->
                    importedCount = count
                    val now = clock()
                    if (now - lastEmitMs >= PROGRESS_INTERVAL_MS) {
                        lastEmitMs = now
                        onProgress(
                            DownloadProgress(
                                isRunning = true,
                                puzzlesImported = count,
                                compressedBytesRead = countingStream.bytesRead,
                                totalCompressedBytes = totalBytes,
                                statusText = streamingText
                            )
                        )
                    }
                }

                // A connection that closes early can look like a normal end of stream; never let
                // a partial archive prune the catalog.
                if (totalBytes > 0 && countingStream.bytesRead < totalBytes) {
                    throw IOException("Download ended early. Puzzles imported so far are kept.")
                }
            }

            if (importedCount > 0) {
                onProgress(
                    DownloadProgress(
                        isRunning = true,
                        puzzlesImported = importedCount,
                        statusText = "Removing puzzles no longer in the Lichess archive…"
                    )
                )
                puzzleDao.pruneCatalogToImport(importId)
            }
        } finally {
            // Batches already keep solved flags; this is a cheap safety net. NonCancellable because
            // after a cancelled download a plain suspend call would throw immediately.
            if (importedCount > 0) {
                withContext(NonCancellable) { puzzleDao.syncSolvedFlagsFromHistory() }
            }
        }

        importedCount
    }

    private suspend fun importStream(
        compressed: InputStream,
        importId: Long,
        onBatchStored: suspend (importedSoFar: Int) -> Unit
    ) {
        var importedCount = 0
        val puzzleBatch = ArrayList<PuzzleEntity>(BATCH_SIZE)
        val themeBatch = ArrayList<PuzzleThemeEntity>(BATCH_SIZE * 4)

        suspend fun flush() {
            if (puzzleBatch.isEmpty()) return
            puzzleDao.insertBatchWithThemes(puzzleBatch.toList(), themeBatch.toList())
            importedCount += puzzleBatch.size
            puzzleBatch.clear()
            themeBatch.clear()
            onBatchStored(importedCount)
        }

        ZstdInputStream(compressed).use { zstdIn ->
            BufferedReader(InputStreamReader(zstdIn, Charsets.UTF_8), 128 * 1024).use { reader ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = reader.readLine() ?: break
                    val (puzzle, themes) = LichessCsvParser.parseLine(line, importId) ?: continue
                    puzzleBatch.add(puzzle)
                    themeBatch.addAll(themes)
                    if (puzzleBatch.size >= BATCH_SIZE) flush()
                }
                flush()
            }
        }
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
