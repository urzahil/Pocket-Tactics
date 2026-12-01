package rocks.urzahil.pockettactics.data

import com.github.luben.zstd.ZstdOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import rocks.urzahil.pockettactics.testing.FakePuzzleDao
import rocks.urzahil.pockettactics.testing.FakeSolvedLedger
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

class PrebuiltCatalogDownloaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val dao = FakePuzzleDao()
    private val ledger = FakeSolvedLedger()
    private var now = 10_000L
    private var freeBytes = Long.MAX_VALUE
    private var existingCatalogBytes = 0L
    private var replacedFileBytes: ByteArray? = null
    private var installedSha256 = ""
    private var lastInstalledManifest: PrebuiltCatalogManifest? = null
    private var schemaHash: String? = null
    private var deletedOldFirst: Boolean? = null

    private val script = ArrayDeque<(RecordedRequest) -> MockResponse>()
    private var rawDbBytes = "SQLite format 3\u0000fake-catalog-payload".repeat(256).toByteArray()
    private var compressedDbBytes = ByteArray(0)
    private var manifestJson = ""
    private val etag = "\"catalog-v7-etag\""

    private val catalogDb = object : CatalogDatabase {
        override val daoFlow: StateFlow<PuzzleDao?> = MutableStateFlow(dao)

        override suspend fun <T> withDao(block: suspend (PuzzleDao) -> T): T = block(dao)

        override suspend fun schemaIdentityHash(): String? = schemaHash

        override suspend fun replaceDatabaseFile(
            deleteOldFirst: Boolean,
            writeInto: suspend (tempDbFile: File) -> Unit,
            onReopened: suspend (PuzzleDao) -> Unit
        ) {
            deletedOldFirst = deleteOldFirst
            val out = tmp.newFile("swapped.db")
            writeInto(out)
            replacedFileBytes = out.readBytes()
            onReopened(dao)
        }

        override fun catalogBytes(): Long = existingCatalogBytes
        override fun checkpointWal() {}
    }

    @Before
    fun setUp() {
        publishPrebuilt()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                script.removeFirstOrNull()?.let { return it(request) }
                return when {
                    request.path?.endsWith(".json") == true -> MockResponse().setBody(manifestJson)
                    else -> serveArchive(request)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private val archiveDir get() = tmp.root.resolve("prebuilt-archive")

    private fun publishPrebuilt(
        schemaVersion: Int = AppDatabase.SCHEMA_VERSION,
        shaOverride: String? = null,
        identityHash: String = "abc123",
        puzzleCount: Int = 6_100_000,
        builtAtEpochMs: Long = 1_750_000_000_000L
    ) {
        compressedDbBytes = ByteArrayOutputStream().also { out ->
            ZstdOutputStream(out).use { it.write(rawDbBytes) }
        }.toByteArray()
        val sha = shaOverride ?: sha256(compressedDbBytes)
        manifestJson = """
            {
              "schemaVersion": $schemaVersion,
              "identityHash": "$identityHash",
              "assetName": "pocket_tactics_v7.db.zst",
              "sha256": "$sha",
              "compressedBytes": ${compressedDbBytes.size},
              "uncompressedBytes": ${rawDbBytes.size},
              "puzzleCount": $puzzleCount,
              "builtAtEpochMs": $builtAtEpochMs
            }
        """.trimIndent()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun serveArchive(request: RecordedRequest): MockResponse {
        val start = request.getHeader("Range")
            ?.takeIf { request.getHeader("If-Range") == etag }
            ?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        val response = MockResponse()
            .setHeader("ETag", etag)
            .setBody(Buffer().write(compressedDbBytes.copyOfRange(start, compressedDbBytes.size)))
        if (start > 0) {
            response.setResponseCode(206)
                .setHeader("Content-Range", "bytes $start-${compressedDbBytes.size - 1}/${compressedDbBytes.size}")
        }
        return response
    }

    private fun downloader() = PrebuiltCatalogDownloader(
        catalogDb = catalogDb,
        solvedLedger = ledger,
        archiveDir = archiveDir,
        manifestUrl = server.url("/catalog_v7.json").toString(),
        releaseBaseUrl = server.url("/").toString(),
        clock = { now++ },
        retryDelayMs = { 0L },
        freeSpace = { freeBytes },
        installedSha256 = { installedSha256 },
        onManifestInstalled = { lastInstalledManifest = it }
    )

    @Test
    fun `downloads, verifies sha256, unpacks into catalog file, replays solved ids and cleans up`() = runBlocking {
        dao.puzzles["0000D"] = PuzzleEntity("0000D", "fen", "e2e4 e7e5", 1500, "endgame", "")
        ledger.solved += "0000D"
        val progress = mutableListOf<DownloadProgress>()

        val count = downloader().downloadFullDatabase(isRefresh = false) { progress += it }

        assertEquals(6_100_000, count)
        assertArrayEquals(rawDbBytes, replacedFileBytes)
        assertEquals("room for both copies keeps the old catalog until the new one is ready", false, deletedOldFirst)
        assertTrue("solved ledger was replayed after swap", dao.puzzles.getValue("0000D").isSolved)
        assertTrue("compressed archive deleted after swap", archiveDir.listFiles().isNullOrEmpty())
        assertTrue(progress.any { it.isImporting })
    }

    @Test
    fun `resumes prebuilt archive download after dropped connection`() = runBlocking {
        val half = compressedDbBytes.size / 2
        // 1st request: manifest; 2nd request: truncated archive; 3rd request: Range resume.
        script += { MockResponse().setBody(manifestJson) }
        script += {
            MockResponse()
                .setHeader("ETag", etag)
                .setBody(Buffer().write(compressedDbBytes.copyOfRange(0, half)))
                .setHeader("Content-Length", compressedDbBytes.size)
                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
        }

        val count = downloader().downloadFullDatabase(isRefresh = false) {}

        assertEquals(6_100_000, count)
        assertArrayEquals(rawDbBytes, replacedFileBytes)
        server.takeRequest() // manifest
        server.takeRequest() // truncated
        val resumed = server.takeRequest()
        assertEquals("bytes=$half-", resumed.getHeader("Range"))
        assertEquals(etag, resumed.getHeader("If-Range"))
    }

    @Test
    fun `checksum mismatch deletes downloaded file and triggers fallback`() = runBlocking {
        publishPrebuilt(shaOverride = "0".repeat(64))
        var fallbackCalls = 0
        val coordinator = FallbackCatalogDownloader(
            primary = downloader(),
            fallback = object : CatalogDownloader {
                override suspend fun downloadFullDatabase(
                    isRefresh: Boolean,
                    onProgress: suspend (DownloadProgress) -> Unit
                ): Int {
                    fallbackCalls++
                    return 42
                }
            }
        )

        val imported = coordinator.downloadFullDatabase(isRefresh = false) {}

        assertEquals(42, imported)
        assertEquals(1, fallbackCalls)
        assertTrue("corrupt archive removed", archiveDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `schema version mismatch or 404 falls back to direct CSV import`() = runBlocking {
        publishPrebuilt(schemaVersion = AppDatabase.SCHEMA_VERSION + 1)
        var fallbackCalls = 0
        val coordinator = FallbackCatalogDownloader(
            primary = downloader(),
            fallback = object : CatalogDownloader {
                override suspend fun downloadFullDatabase(
                    isRefresh: Boolean,
                    onProgress: suspend (DownloadProgress) -> Unit
                ): Int {
                    fallbackCalls++
                    return 99
                }
            }
        )

        assertEquals(99, coordinator.downloadFullDatabase(isRefresh = false) {})
        assertEquals(1, fallbackCalls)
    }

    @Test
    fun `insufficient storage fails directly without falling back to CSV import`() = runBlocking {
        freeBytes = 1024L
        var fallbackCalls = 0
        val coordinator = FallbackCatalogDownloader(
            primary = downloader(),
            fallback = object : CatalogDownloader {
                override suspend fun downloadFullDatabase(
                    isRefresh: Boolean,
                    onProgress: suspend (DownloadProgress) -> Unit
                ): Int {
                    fallbackCalls++
                    return 1
                }
            }
        )

        try {
            coordinator.downloadFullDatabase(isRefresh = false) {}
            fail("expected InsufficientStorageException")
        } catch (e: InsufficientStorageException) {
            assertTrue(e.message!!.contains("storage"))
        }
        assertEquals(0, fallbackCalls)
    }

    @Test
    fun `refresh credits existing catalog bytes when checking unpack storage`() = runBlocking {
        existingCatalogBytes = rawDbBytes.size.toLong()
        // Only enough space for the compressed archive + margin, NOT two uncompressed copies.
        freeBytes = compressedDbBytes.size.toLong() + PrebuiltCatalogDownloader.SPACE_MARGIN_BYTES + 1024L

        val count = downloader().downloadFullDatabase(isRefresh = true) {}

        assertEquals(6_100_000, count)
        assertArrayEquals(rawDbBytes, replacedFileBytes)
        assertEquals("no room for two copies deletes the old catalog first", true, deletedOldFirst)
    }

    private fun fallbackCounting(onFallback: () -> Unit) = object : CatalogDownloader {
        override suspend fun downloadFullDatabase(
            isRefresh: Boolean,
            onProgress: suspend (DownloadProgress) -> Unit
        ): Int {
            onFallback()
            return 7
        }
    }

    @Test
    fun `catalog built from a different schema identity is never downloaded`() = runBlocking {
        schemaHash = "the-apps-own-hash"
        publishPrebuilt(identityHash = "some-other-hash")
        var fallbackCalls = 0

        val imported = FallbackCatalogDownloader(downloader(), fallbackCounting { fallbackCalls++ })
            .downloadFullDatabase(isRefresh = false) {}

        assertEquals(7, imported)
        assertEquals(1, fallbackCalls)
        assertEquals("only the manifest was fetched", 1, server.requestCount)
        assertEquals(null, downloader().fetchLatestManifest())

        schemaHash = "some-other-hash"
        assertEquals(sha256(compressedDbBytes), downloader().fetchLatestManifest()?.sha256)
    }

    @Test
    fun `release republished during download restarts with the new manifest instead of falling back`() = runBlocking {
        // The manifest read first points at an asset that a newer build has since replaced.
        val staleManifest = manifestJson.replace(sha256(compressedDbBytes), "1".repeat(64))
        manifestJson = manifestJson.replace("pocket_tactics_v7.db.zst", "pocket_tactics_v7-next.db.zst")
        script += { MockResponse().setBody(staleManifest) }
        script += { MockResponse().setResponseCode(404) }
        var fallbackCalls = 0

        val count = FallbackCatalogDownloader(downloader(), fallbackCounting { fallbackCalls++ })
            .downloadFullDatabase(isRefresh = false) {}

        assertEquals(6_100_000, count)
        assertEquals(0, fallbackCalls)
        assertArrayEquals(rawDbBytes, replacedFileBytes)
        server.takeRequest() // stale manifest
        assertTrue(server.takeRequest().path!!.endsWith("pocket_tactics_v7.db.zst"))
        assertTrue(server.takeRequest().path!!.endsWith(".json"))
        assertTrue(server.takeRequest().path!!.endsWith("pocket_tactics_v7-next.db.zst"))
    }

    @Test
    fun `interrupted download keeps the partial archive and does not fall back to CSV`() = runBlocking {
        val half = compressedDbBytes.size / 2
        script += { MockResponse().setBody(manifestJson) }
        script += {
            MockResponse()
                .setHeader("ETag", etag)
                .setBody(Buffer().write(compressedDbBytes.copyOfRange(0, half)))
                .setHeader("Content-Length", compressedDbBytes.size)
                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
        }
        // Every later attempt (OkHttp may retry each once itself) fails to connect.
        repeat(4 * PrebuiltCatalogDownloader.MAX_FAILED_ATTEMPTS) {
            script += { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        }
        var fallbackCalls = 0

        try {
            FallbackCatalogDownloader(downloader(), fallbackCounting { fallbackCalls++ })
                .downloadFullDatabase(isRefresh = false) {}
            fail("expected the interrupted download to fail")
        } catch (e: PrebuiltUnavailableException) {
            fail("a flaky connection must not trigger the CSV fallback: $e")
        } catch (e: java.io.IOException) {
            assertTrue(e.message!!.contains("interrupted"))
        }
        assertEquals(0, fallbackCalls)
        assertEquals("partial archive kept for resuming", half.toLong(), archiveDir.listFiles()!!.filter { it.name.endsWith(".part") }.single().length())
    }

    @Test
    fun `manifest missing for a moment while it is republished is fetched again`() = runBlocking {
        script += { MockResponse().setResponseCode(404) }

        val count = downloader().downloadFullDatabase(isRefresh = false) {}

        assertEquals(6_100_000, count)
        assertArrayEquals(rawDbBytes, replacedFileBytes)
    }

    @Test
    fun `fetchLatestManifest returns manifest with build timestamp or null on mismatch or 404`() = runBlocking {
        val manifest = downloader().fetchLatestManifest()
        assertEquals(1_750_000_000_000L, manifest?.builtAtEpochMs)
        assertEquals(sha256(compressedDbBytes), manifest?.sha256)

        publishPrebuilt(schemaVersion = AppDatabase.SCHEMA_VERSION + 1)
        assertEquals(null, downloader().fetchLatestManifest())

        script += { MockResponse().setResponseCode(404) }
        assertEquals(null, downloader().fetchLatestManifest())
    }

    @Test
    fun `refresh skips downloading archive when installed sha256 already matches latest manifest`() = runBlocking {
        dao.puzzles["0000D"] = PuzzleEntity("0000D", "fen", "e2e4 e7e5", 1500, "endgame", "")
        installedSha256 = sha256(compressedDbBytes)
        val progress = mutableListOf<DownloadProgress>()

        val count = downloader().downloadFullDatabase(isRefresh = true) { progress += it }

        assertEquals(1, count)
        assertEquals("only the manifest was fetched", 1, server.requestCount)
        assertEquals("database file was not replaced", null, replacedFileBytes)
        assertTrue(progress.last().alreadyUpToDate)
        assertEquals(installedSha256, lastInstalledManifest?.sha256)
    }
}
