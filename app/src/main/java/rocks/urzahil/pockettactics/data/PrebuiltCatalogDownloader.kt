package rocks.urzahil.pockettactics.data

import com.github.luben.zstd.ZstdInputStream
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
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * Thrown when the prebuilt catalog cannot be used (e.g. release not published yet, schema mismatch,
 * GitHub unreachable, or a checksum that still fails after re-reading the manifest), signalling
 * [FallbackCatalogDownloader] to fall back to importing the Lichess CSV directly.
 *
 * A download interrupted by a flaky connection is not this: it fails with a plain [IOException]
 * and keeps the partial archive, so retrying resumes it instead of starting the slow CSV import.
 */
class PrebuiltUnavailableException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The release no longer matches the manifest that was read (e.g. it was republished meanwhile). */
private class ReleaseChangedException(message: String) : IOException(message)

/** Thrown when the device lacks enough free storage; retrying via CSV fallback will not help. */
class InsufficientStorageException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Checks GitHub Releases (`catalog_v7.json`) for the latest available prebuilt catalog. */
interface CatalogUpdateChecker {
    /**
     * Fetches the latest compatible manifest from GitHub Releases, or returns `null` silently if
     * offline, unreachable, or incompatible with this app's schema version.
     */
    suspend fun fetchLatestManifest(): PrebuiltCatalogManifest?
}

/**
 * Metadata published alongside the prebuilt SQLite catalog (`catalog_v7.json`).
 */
data class PrebuiltCatalogManifest(
    val schemaVersion: Int,
    val identityHash: String,
    val sha256: String,
    val compressedBytes: Long,
    val uncompressedBytes: Long,
    val puzzleCount: Int,
    val assetName: String = PrebuiltCatalogDownloader.DEFAULT_ASSET_NAME,
    val builtAtEpochMs: Long = 0L
)

/**
 * Tries [primary] (the prebuilt SQLite DB from GitHub Releases) first; if unavailable or invalid,
 * transparently falls back to [fallback] (direct Lichess CSV import).
 */
class FallbackCatalogDownloader(
    private val primary: CatalogDownloader,
    private val fallback: CatalogDownloader,
    private val log: (String) -> Unit = {}
) : CatalogDownloader {
    override suspend fun downloadFullDatabase(
        isRefresh: Boolean,
        onProgress: suspend (DownloadProgress) -> Unit
    ): Int {
        return try {
            primary.downloadFullDatabase(isRefresh, onProgress)
        } catch (e: PrebuiltUnavailableException) {
            log("Prebuilt catalog unavailable (${e.message}); falling back to direct Lichess CSV import.")
            fallback.downloadFullDatabase(isRefresh, onProgress)
        }
    }
}

/**
 * Downloads a prebuilt, pre-indexed Room SQLite catalog (`.db.zst`) from GitHub Releases, verifies
 * its SHA-256 digest, and streams decompression directly into `pocket_tactics.db` via
 * [CatalogDatabase.replaceDatabaseFile] — cutting initial setup from ~10 minutes to ~15–30 seconds.
 *
 * Existing catalogs stay playable during the network download, and also during the unpack when
 * there is room for two uncompressed copies; only on a device without that room is the old catalog
 * deleted first. Previously solved puzzles from [solvedLedger] are replayed immediately after
 * reopening, which triggers `theme_counts_on_solve` so `theme_rating_counts` stays exact.
 */
class PrebuiltCatalogDownloader(
    private val catalogDb: CatalogDatabase,
    private val solvedLedger: SolvedLedger,
    private val archiveDir: File,
    private val okHttpClient: OkHttpClient = defaultClient(),
    private val manifestUrl: String = DEFAULT_MANIFEST_URL,
    private val releaseBaseUrl: String = DEFAULT_RELEASE_BASE_URL,
    private val expectedSchemaVersion: Int = AppDatabase.SCHEMA_VERSION,
    private val clock: () -> Long = System::currentTimeMillis,
    private val retryDelayMs: (attempt: Int) -> Long = { attempt -> minOf(2_000L shl (attempt - 1), 30_000L) },
    //noinspection UsableSpace
    private val freeSpace: (File) -> Long = { it.usableSpace },
    /** SHA-256 of the currently installed prebuilt catalog, so a refresh skips identical builds. */
    private val installedSha256: suspend () -> String = { "" },
    /** Persists the installed manifest metadata once installation or up-to-date check succeeds. */
    private val onManifestInstalled: suspend (PrebuiltCatalogManifest) -> Unit = {},
    private val log: (String) -> Unit = {}
) : CatalogDownloader, CatalogUpdateChecker {

    companion object {
        const val DEFAULT_RELEASE_TAG = "catalog-v${AppDatabase.SCHEMA_VERSION}"
        const val DEFAULT_ASSET_NAME = "pocket_tactics_v${AppDatabase.SCHEMA_VERSION}.db.zst"
        const val DEFAULT_MANIFEST_NAME = "catalog_v${AppDatabase.SCHEMA_VERSION}.json"
        const val DEFAULT_RELEASE_BASE_URL =
            "https://github.com/urzahil/Pocket-Tactics/releases/download/$DEFAULT_RELEASE_TAG"
        const val DEFAULT_MANIFEST_URL = "$DEFAULT_RELEASE_BASE_URL/$DEFAULT_MANIFEST_NAME"

        internal const val MAX_FAILED_ATTEMPTS = 5
        /** Manifests read per download: the first, and one more if the release changed meanwhile. */
        internal const val MAX_MANIFEST_READS = 2
        internal const val COMPLETE_ARCHIVE_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
        internal const val SPACE_MARGIN_BYTES = 128L * 1024 * 1024

        private const val PROGRESS_INTERVAL_MS = 150L
        private const val ARCHIVE_FILE = "catalog_v${AppDatabase.SCHEMA_VERSION}.db.zst.part"
        private const val META_FILE = "catalog_v${AppDatabase.SCHEMA_VERSION}.db.zst.meta"

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        /**
         * Parses the flat JSON manifest without relying on `org.json`, so it runs identically on
         * Android and plain JVM unit tests.
         */
        internal fun parseManifest(json: String): PrebuiltCatalogManifest? {
            val strings = HashMap<String, String>()
            val numbers = HashMap<String, Long>()
            val stringPattern = Regex(""""([A-Za-z0-9_]+)"\s*:\s*"([^"\\]*)"""")
            for (m in stringPattern.findAll(json)) {
                strings[m.groupValues[1]] = m.groupValues[2]
            }
            val numberPattern = Regex(""""([A-Za-z0-9_]+)"\s*:\s*(-?\d+)""")
            for (m in numberPattern.findAll(json)) {
                numbers[m.groupValues[1]] = m.groupValues[2].toLongOrNull() ?: return null
            }

            val schemaVersion = numbers["schemaVersion"]?.toInt() ?: return null
            val sha256 = strings["sha256"]?.lowercase()?.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
                ?: return null
            val compressedBytes = numbers["compressedBytes"]?.takeIf { it > 0L } ?: return null
            val uncompressedBytes = numbers["uncompressedBytes"]?.takeIf { it > 0L } ?: return null
            val puzzleCount = numbers["puzzleCount"]?.toInt()?.takeIf { it > 0 } ?: return null
            val identityHash = strings["identityHash"].orEmpty()
            val assetName = strings["assetName"]?.takeIf { it.isNotBlank() && '/' !in it && '\\' !in it }
                ?: DEFAULT_ASSET_NAME
            val builtAtEpochMs = numbers["builtAtEpochMs"]?.takeIf { it > 0L } ?: 0L

            return PrebuiltCatalogManifest(
                schemaVersion = schemaVersion,
                identityHash = identityHash,
                sha256 = sha256,
                compressedBytes = compressedBytes,
                uncompressedBytes = uncompressedBytes,
                puzzleCount = puzzleCount,
                assetName = assetName,
                builtAtEpochMs = builtAtEpochMs
            )
        }
    }

    private val archiveFile get() = File(archiveDir, ARCHIVE_FILE)
    private val metaFile get() = File(archiveDir, META_FILE)

    private data class SavedArchiveMeta(
        val validator: String,
        val totalBytes: Long,
        val sha256: String,
        val completedAtMs: Long = 0L
    )

    override suspend fun fetchLatestManifest(): PrebuiltCatalogManifest? = withContext(Dispatchers.IO) {
        try {
            fetchManifest().takeIf { incompatibility(it) == null }
        } catch (_: IOException) {
            null
        }
    }

    override suspend fun downloadFullDatabase(
        isRefresh: Boolean,
        onProgress: suspend (DownloadProgress) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        onProgress(DownloadProgress(isRunning = true, statusText = "Checking puzzle catalog…"))
        var manifest = fetchCompatibleManifest()

        // Skip re-downloading hundreds of megabytes if the phone already holds this exact build.
        if (isRefresh &&
            manifest.sha256.equals(installedSha256(), ignoreCase = true) &&
            catalogDb.withDao { it.hasAnyPuzzle() }
        ) {
            val count = catalogDb.withDao { it.countPuzzles() }.takeIf { it > 0 } ?: manifest.puzzleCount
            onManifestInstalled(manifest)
            onProgress(
                DownloadProgress(
                    isRunning = true,
                    puzzlesImported = count,
                    compressedBytesRead = manifest.compressedBytes,
                    totalCompressedBytes = manifest.compressedBytes,
                    statusText = "Already up to date.",
                    alreadyUpToDate = true
                )
            )
            log("Prebuilt catalog is already up to date (sha256=${manifest.sha256.take(12)}…, $count puzzles).")
            return@withContext count
        }

        val startMs = clock()
        for (read in 1..MAX_MANIFEST_READS) {
            try {
                downloadArchive("${releaseBaseUrl.trimEnd('/')}/${manifest.assetName}", manifest, onProgress)

                // Verify SHA-256 before touching the live database.
                onProgress(
                    DownloadProgress(
                        isRunning = true,
                        compressedBytesRead = manifest.compressedBytes,
                        totalCompressedBytes = manifest.compressedBytes,
                        statusText = "Verifying puzzle database…",
                        isImporting = true
                    )
                )
                if (!sha256Of(archiveFile).equals(manifest.sha256, ignoreCase = true)) {
                    deleteArchive()
                    throw ReleaseChangedException("Downloaded catalog checksum mismatch.")
                }
                break
            } catch (e: ReleaseChangedException) {
                // A monthly rebuild may have replaced the release while this was downloading.
                val latest = fetchCompatibleManifest()
                if (read == MAX_MANIFEST_READS || latest.sha256.equals(manifest.sha256, ignoreCase = true)) {
                    deleteArchive()
                    throw PrebuiltUnavailableException(e.message ?: "Prebuilt catalog release changed.", e)
                }
                log("Prebuilt catalog release changed during download; restarting with the new build.")
                manifest = latest
            }
        }

        // Keep the current catalog playable (and safe if unpacking fails) whenever there is room
        // for both copies; otherwise delete it first, crediting its bytes toward the space needed.
        val freeBeforeUnpack = freeSpace(archiveDir)
        val deleteOldFirst = freeBeforeUnpack < manifest.uncompressedBytes + SPACE_MARGIN_BYTES
        if (deleteOldFirst) {
            val unpackNeeds = unpackSpaceNeeded(manifest.uncompressedBytes)
            if (freeBeforeUnpack < unpackNeeds) {
                throw InsufficientStorageException(notEnoughStorage(unpackNeeds, freeBeforeUnpack))
            }
        }

        val unpackStatus = if (isRefresh) "Updating puzzle database…" else "Unpacking puzzle database…"
        var importedCount = manifest.puzzleCount
        try {
            catalogDb.replaceDatabaseFile(
                deleteOldFirst = deleteOldFirst,
                writeInto = { tempDbFile ->
                    decompressArchive(archiveFile, manifest.compressedBytes, tempDbFile) { bytesRead ->
                        onProgress(
                            DownloadProgress(
                                isRunning = true,
                                puzzlesImported = ((bytesRead.toDouble() / manifest.compressedBytes) * manifest.puzzleCount)
                                    .toInt()
                                    .coerceIn(0, manifest.puzzleCount),
                                compressedBytesRead = bytesRead,
                                totalCompressedBytes = manifest.compressedBytes,
                                statusText = unpackStatus,
                                isImporting = true
                            )
                        )
                    }
                },
                onReopened = { dao ->
                    withContext(NonCancellable) {
                        val solvedIds = solvedLedger.allSolvedIds()
                        if (solvedIds.isNotEmpty()) {
                            onProgress(
                                DownloadProgress(
                                    isRunning = true,
                                    puzzlesImported = manifest.puzzleCount,
                                    compressedBytesRead = manifest.compressedBytes,
                                    totalCompressedBytes = manifest.compressedBytes,
                                    statusText = "Restoring your solved puzzles…",
                                    isImporting = true
                                )
                            )
                            dao.markAllSolved(solvedIds)
                        }
                        if (importedCount <= 0) importedCount = dao.countPuzzles()
                    }
                }
            )
        } catch (e: IOException) {
            deleteArchive()
            throw PrebuiltUnavailableException("Could not unpack prebuilt catalog: ${e.message}", e)
        }

        deleteArchive()
        onManifestInstalled(manifest)
        onProgress(
            DownloadProgress(
                isRunning = true,
                puzzlesImported = importedCount,
                compressedBytesRead = manifest.compressedBytes,
                totalCompressedBytes = manifest.compressedBytes,
                statusText = unpackStatus,
                isImporting = true
            )
        )
        log(
            "Installed prebuilt catalog of $importedCount puzzles (${manifest.compressedBytes.toMegabytes()} MB -> " +
                "${manifest.uncompressedBytes.toMegabytes()} MB) in ${(clock() - startMs) / 1000} s."
        )
        importedCount
    }

    /** Fetches and checks the manifest, deleting any saved archive of a release this app can't use. */
    private suspend fun fetchCompatibleManifest(): PrebuiltCatalogManifest {
        val manifest = fetchManifest()
        incompatibility(manifest)?.let { reason ->
            deleteArchive()
            throw PrebuiltUnavailableException(reason)
        }
        return manifest
    }

    /** Why this app can't install a catalog built for [manifest], or `null` if it can. */
    private suspend fun incompatibility(manifest: PrebuiltCatalogManifest): String? {
        if (manifest.schemaVersion != expectedSchemaVersion) {
            return "Prebuilt catalog schema v${manifest.schemaVersion} does not match app schema v$expectedSchemaVersion."
        }
        val expectedHash = catalogDb.schemaIdentityHash()
        if (expectedHash != null && manifest.identityHash != expectedHash) {
            return "Prebuilt catalog was built from a different v${manifest.schemaVersion} schema."
        }
        return null
    }

    private suspend fun fetchManifest(): PrebuiltCatalogManifest {
        val request = Request.Builder()
            .url(manifestUrl)
            .header("User-Agent", "PocketTactics-Android/1.0")
            .build()
        try {
            for (attempt in 1..2) {
                okHttpClient.newCall(request).execute().use { response ->
                    // Publishing replaces the manifest, so it can be missing for a moment.
                    if (response.code == 404 && attempt == 1) return@use
                    if (!response.isSuccessful) {
                        throw PrebuiltUnavailableException("Manifest request returned HTTP ${response.code}.")
                    }
                    val body = response.body.string()
                    return parseManifest(body)
                        ?: throw PrebuiltUnavailableException("Catalog manifest could not be parsed.")
                }
                delay(retryDelayMs(1))
            }
            throw PrebuiltUnavailableException("Manifest request returned HTTP 404.")
        } catch (e: PrebuiltUnavailableException) {
            throw e
        } catch (e: IOException) {
            throw PrebuiltUnavailableException("Could not fetch prebuilt catalog manifest: ${e.message}", e)
        }
    }

    private suspend fun downloadArchive(
        assetUrl: String,
        manifest: PrebuiltCatalogManifest,
        onProgress: suspend (DownloadProgress) -> Unit
    ) {
        archiveDir.mkdirs()
        var meta = readMeta()
        if (meta == null || meta.sha256 != manifest.sha256 || archiveFile.length() > meta.totalBytes) {
            deleteArchive()
            meta = null
        } else if (meta.completedAtMs > 0L) {
            if (clock() - meta.completedAtMs <= COMPLETE_ARCHIVE_MAX_AGE_MS && archiveFile.length() == manifest.compressedBytes) {
                return
            }
            deleteArchive()
            meta = null
        }

        var failedAttempts = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val sizeBefore = archiveFile.length()
            try {
                meta = downloadOnce(assetUrl, manifest, meta, onProgress)
                writeMeta(meta.copy(completedAtMs = clock()))
                return
            } catch (e: InsufficientStorageException) {
                throw e
            } catch (e: PrebuiltUnavailableException) {
                throw e
            } catch (e: ReleaseChangedException) {
                throw e
            } catch (e: IOException) {
                meta = readMeta()
                if (archiveFile.length() > sizeBefore) failedAttempts = 0
                failedAttempts++
                if (failedAttempts >= MAX_FAILED_ATTEMPTS) {
                    // Keep the partial archive: trying again later resumes it.
                    throw IOException(
                        "Puzzle database download keeps getting interrupted. Check your connection and try again.",
                        e
                    )
                }
                onProgress(
                    DownloadProgress(
                        isRunning = true,
                        compressedBytesRead = archiveFile.length(),
                        totalCompressedBytes = manifest.compressedBytes,
                        statusText = "Connection lost, retrying…"
                    )
                )
                delay(retryDelayMs(failedAttempts))
            }
        }
    }

    private suspend fun downloadOnce(
        assetUrl: String,
        manifest: PrebuiltCatalogManifest,
        knownMeta: SavedArchiveMeta?,
        onProgress: suspend (DownloadProgress) -> Unit
    ): SavedArchiveMeta {
        val saved = if (knownMeta != null) archiveFile.length() else 0L
        val request = Request.Builder()
            .url(assetUrl)
            .header("User-Agent", "PocketTactics-Android/1.0")
            .apply {
                if (knownMeta != null && saved > 0L && knownMeta.validator.isNotEmpty()) {
                    header("Range", "bytes=$saved-")
                    header("If-Range", knownMeta.validator)
                }
            }
            .build()

        okHttpClient.newCall(request).execute().use { response ->
            val resumed = response.code == 206 && knownMeta != null &&
                contentRange(response) == ContentRange(saved, knownMeta.totalBytes) &&
                response.body.contentLength().let { it < 0L || it == knownMeta.totalBytes - saved }

            val meta: SavedArchiveMeta
            val startAt: Long
            when {
                resumed -> {
                    meta = knownMeta
                    startAt = saved
                }
                response.isSuccessful && response.code != 206 -> {
                    val total = response.body.contentLength().takeIf { it > 0L } ?: manifest.compressedBytes
                    meta = SavedArchiveMeta(
                        validator = response.header("ETag") ?: response.header("Last-Modified").orEmpty(),
                        totalBytes = total,
                        sha256 = manifest.sha256
                    )
                    startAt = 0L
                }
                response.code == 206 || response.code == 416 -> {
                    deleteArchive()
                    throw IOException("Server could not resume prebuilt catalog download.")
                }
                response.code >= 500 || response.code == 408 || response.code == 429 ->
                    throw IOException("Release server returned HTTP ${response.code}")
                response.code == 404 || response.code == 410 -> {
                    deleteArchive()
                    throw ReleaseChangedException("Prebuilt catalog asset is gone (HTTP ${response.code}).")
                }
                else -> throw PrebuiltUnavailableException("Release server returned HTTP ${response.code}")
            }

            // Free space check: remaining download bytes + net growth once unpacked.
            val remainingDownload = (meta.totalBytes - startAt).coerceAtLeast(0L)
            val reclaimed = if (startAt == 0L) archiveFile.length() else 0L
            val needed = remainingDownload + unpackSpaceNeeded(manifest.uncompressedBytes)
            val free = freeSpace(archiveDir)
            if (free < needed - reclaimed) {
                throw InsufficientStorageException(notEnoughStorage(needed - reclaimed, free))
            }

            if (meta.validator.isNotEmpty() && meta.totalBytes > 0L) writeMeta(meta) else metaFile.delete()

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
                                    totalCompressedBytes = meta.totalBytes,
                                    statusText = "Downloading puzzle database…"
                                )
                            )
                        }
                    }
                }
            }
            if ((meta.totalBytes > 0L && written < meta.totalBytes) || written < manifest.compressedBytes) {
                throw IOException("Prebuilt catalog download ended early.")
            }
            return meta.copy(totalBytes = written)
        }
    }

    private suspend fun decompressArchive(
        source: File,
        totalCompressedBytes: Long,
        target: File,
        onBytesRead: suspend (Long) -> Unit
    ) {
        val counting = CountingInputStream(BufferedInputStream(FileInputStream(source), 256 * 1024))
        var lastEmitMs = 0L
        onBytesRead(0L)
        ZstdInputStream(counting).use { zstdIn ->
            BufferedOutputStream(FileOutputStream(target), 256 * 1024).use { out ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = zstdIn.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    val now = clock()
                    if (now - lastEmitMs >= PROGRESS_INTERVAL_MS) {
                        lastEmitMs = now
                        onBytesRead(counting.bytesRead)
                    }
                }
                out.flush()
            }
        }
        onBytesRead(totalCompressedBytes)
    }

    private suspend fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun unpackSpaceNeeded(uncompressedBytes: Long): Long =
        (uncompressedBytes - catalogDb.catalogBytes()).coerceAtLeast(0L) + SPACE_MARGIN_BYTES

    private fun notEnoughStorage(neededBytes: Long, freeBytes: Long): String =
        "Not enough free storage: %,d MB needed, %,d MB free.".format(
            neededBytes.toMegabytes(),
            freeBytes / (1024 * 1024)
        )

    private fun Long.toMegabytes(): Long = (this + (1024 * 1024 - 1)) / (1024 * 1024)

    private data class ContentRange(val start: Long, val total: Long)

    private fun contentRange(response: Response): ContentRange? {
        val match = response.header("Content-Range")
            ?.let { Regex("""bytes (\d+)-(\d+)/(\d+)""").matchEntire(it.trim()) }
            ?: return null
        val (start, end, total) = match.destructured
        val range = ContentRange(start.toLongOrNull() ?: return null, total.toLongOrNull() ?: return null)
        return range.takeIf { end.toLongOrNull() == range.total - 1 }
    }

    private fun readMeta(): SavedArchiveMeta? {
        if (!metaFile.exists() || !archiveFile.exists()) return null
        return try {
            val props = Properties().apply { metaFile.inputStream().use { load(it) } }
            SavedArchiveMeta(
                validator = props.getProperty("validator").orEmpty(),
                totalBytes = props.getProperty("totalBytes")?.toLongOrNull()?.takeIf { it > 0L } ?: return null,
                sha256 = props.getProperty("sha256")?.takeIf { it.length == 64 } ?: return null,
                completedAtMs = props.getProperty("completedAtMs")?.toLongOrNull() ?: 0L
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun writeMeta(meta: SavedArchiveMeta) {
        val props = Properties().apply {
            setProperty("validator", meta.validator)
            setProperty("totalBytes", meta.totalBytes.toString())
            setProperty("sha256", meta.sha256)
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
