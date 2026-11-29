package rocks.urzahil.pockettactics.data

import com.github.luben.zstd.ZstdOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import rocks.urzahil.pockettactics.testing.FakePuzzleDao
import rocks.urzahil.pockettactics.testing.SamplePuzzles
import java.io.ByteArrayOutputStream
import java.io.IOException

class LichessDownloaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val dao = FakePuzzleDao()
    private var now = 1_000L
    private var freeBytes = Long.MAX_VALUE
    private var logCompactions = 0

    /** What the server answers next; once empty, it serves [archive] and honours Range requests. */
    private val script = ArrayDeque<(RecordedRequest) -> MockResponse>()
    private var archive = ByteArray(0)
    private val etag = "\"v1\""

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                (script.removeFirstOrNull() ?: ::serveArchive)(request)
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private val archiveDir get() = tmp.root.resolve("archive")

    private fun downloader() = LichessDownloader(
        puzzleDao = dao,
        archiveDir = archiveDir,
        archiveUrl = server.url("/lichess_db_puzzle.csv.zst").toString(),
        clock = { now++ },
        retryDelayMs = { 0L },
        freeSpace = { freeBytes },
        compactLog = { logCompactions++ }
    )

    private fun zstd(text: String): ByteArray = ByteArrayOutputStream().also { out ->
        ZstdOutputStream(out).use { it.write(text.toByteArray()) }
    }.toByteArray()

    private fun publish(vararg rows: String) {
        archive = zstd(SamplePuzzles.csv(*rows))
    }

    /** The whole archive, or the requested rest of it when the ETag still matches. */
    private fun serveArchive(request: RecordedRequest): MockResponse {
        val start = request.getHeader("Range")
            ?.takeIf { request.getHeader("If-Range") == etag }
            ?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        val response = MockResponse()
            .setHeader("ETag", etag)
            .setBody(Buffer().write(archive.copyOfRange(start, archive.size)))
        if (start > 0) {
            response.setResponseCode(206)
                .setHeader("Content-Range", "bytes $start-${archive.size - 1}/${archive.size}")
        }
        return response
    }

    /** Sends the first [bytes] of the archive, announces all of it, then drops the connection. */
    private fun dropAfter(bytes: Int): (RecordedRequest) -> MockResponse = {
        MockResponse()
            .setHeader("ETag", etag)
            .setBody(Buffer().write(archive.copyOfRange(0, bytes)))
            .setHeader("Content-Length", archive.size)
            .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
    }

    private fun download(isRefresh: Boolean = false, progress: MutableList<DownloadProgress>? = null) =
        runBlocking { downloader().downloadFullDatabase(isRefresh) { progress?.add(it) } }

    private fun assertDownloadFails(isRefresh: Boolean = true): IOException {
        try {
            download(isRefresh)
        } catch (e: IOException) {
            return e
        }
        fail("expected the download to fail")
        throw AssertionError()
    }

    private val allRows = arrayOf(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)

    @Test
    fun `downloads, imports every row, reports both phases and deletes the archive`() {
        publish(*allRows)
        val progress = mutableListOf<DownloadProgress>()

        val imported = download(progress = progress)

        assertEquals(3, imported)
        assertEquals(3, dao.puzzles.size)
        assertTrue(dao.themes.any { it.puzzleId == "0008Q" && it.theme == "fork" })
        assertTrue(progress.all { it.isRunning })
        assertTrue("a download phase was reported", progress.any { !it.isImporting && it.compressedBytesRead > 0 })
        assertEquals(3, progress.last().puzzlesImported)
        assertTrue(progress.last().isImporting)
        assertEquals("PocketTactics-Android/1.0", server.takeRequest().getHeader("User-Agent"))
        assertTrue("the archive is deleted after the import", archiveDir.listFiles().isNullOrEmpty())
        assertEquals("the write-ahead log is compacted once", 1, logCompactions)
    }

    @Test
    fun `a complete refresh removes puzzles dropped from the archive but keeps solved ones solved`() {
        publish(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW)
        download()
        runBlocking { dao.markPuzzleSolved("0000D", 1L, 0, false, 1501) }

        publish(SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
        assertEquals(2, download(isRefresh = true))

        assertEquals("00008 was dropped from the archive", setOf("0000D", "0008Q"), dao.puzzles.keys)
        assertTrue("0000D stays solved", dao.puzzles.getValue("0000D").isSolved)
        assertTrue("themes of 00008 are gone", dao.themes.none { it.puzzleId == "00008" })
    }

    @Test
    fun `a dropped connection resumes from the bytes already saved`() {
        publish(*allRows)
        val half = archive.size / 2
        script += dropAfter(half)

        assertEquals(3, download())

        assertNull(server.takeRequest().getHeader("Range"))
        val resumed = server.takeRequest()
        assertEquals("bytes=$half-", resumed.getHeader("Range"))
        assertEquals(etag, resumed.getHeader("If-Range"))
    }

    @Test
    fun `a server that ignores Range restarts the download from the beginning`() {
        publish(*allRows)
        script += dropAfter(archive.size / 2)
        script += { MockResponse().setBody(Buffer().write(archive)) }

        assertEquals(3, download())
        assertEquals(3, dao.puzzles.size)
    }

    @Test
    fun `a download that keeps failing keeps the catalog and resumes on the next start`() {
        publish(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW)
        download()

        publish(SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
        val half = archive.size / 2
        script += dropAfter(half)
        repeat(LichessDownloader.MAX_FAILED_ATTEMPTS - 1) { script += { MockResponse().setResponseCode(503) } }
        assertDownloadFails()

        assertTrue("nothing was pruned", dao.puzzles.keys.containsAll(listOf("00008", "0000D")))
        assertFalse("the saved part is kept", archiveDir.listFiles().isNullOrEmpty())

        // The next start picks up where the last one stopped.
        server.requestCount.let { before -> repeat(before) { server.takeRequest() } }
        assertEquals(2, download(isRefresh = true))
        assertEquals("bytes=$half-", server.takeRequest().getHeader("Range"))
        assertEquals(setOf("0000D", "0008Q"), dao.puzzles.keys)
    }

    @Test
    fun `server errors are retried`() {
        publish(*allRows)
        script += { MockResponse().setResponseCode(503) }
        script += { MockResponse().setResponseCode(429) }

        assertEquals(3, download())
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `an HTTP error that retrying cannot fix fails at once without touching the catalog`() {
        publish(SamplePuzzles.ENDGAME_ROW)
        download()
        script += { MockResponse().setResponseCode(404) }

        val error = assertDownloadFails()

        assertTrue(error.message!!.contains("404"))
        assertEquals(2, server.requestCount)
        assertEquals(1, dao.puzzles.size)
    }

    @Test
    fun `too little free storage fails before saving anything`() {
        publish(*allRows)
        freeBytes = 1_000L

        val error = assertDownloadFails(isRefresh = false)

        assertTrue(error.message!!.contains("storage"))
        assertTrue(dao.puzzles.isEmpty())
    }

    @Test
    fun `an archive that cannot be decompressed is deleted`() {
        archive = "this is not zstd".toByteArray()

        assertDownloadFails(isRefresh = false)

        assertTrue(archiveDir.listFiles().isNullOrEmpty())
    }
}
