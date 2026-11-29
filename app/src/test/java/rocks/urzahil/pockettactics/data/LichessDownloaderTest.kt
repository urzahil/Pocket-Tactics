package rocks.urzahil.pockettactics.data

import com.github.luben.zstd.ZstdOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import rocks.urzahil.pockettactics.testing.FakePuzzleDao
import rocks.urzahil.pockettactics.testing.SamplePuzzles
import java.io.ByteArrayOutputStream
import java.io.IOException

class LichessDownloaderTest {

    private val server = MockWebServer()
    private val dao = FakePuzzleDao()
    private var now = 1_000L

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun downloader() = LichessDownloader(
        puzzleDao = dao,
        archiveUrl = server.url("/lichess_db_puzzle.csv.zst").toString(),
        clock = { now++ }
    )

    private fun zstd(text: String): ByteArray = ByteArrayOutputStream().also { out ->
        ZstdOutputStream(out).use { it.write(text.toByteArray()) }
    }.toByteArray()

    private fun enqueueArchive(vararg rows: String) {
        server.enqueue(MockResponse().setBody(Buffer().write(zstd(SamplePuzzles.csv(*rows)))))
    }

    private fun download(isRefresh: Boolean = false, progress: MutableList<DownloadProgress>? = null) =
        runBlocking { downloader().downloadFullDatabase(isRefresh) { progress?.add(it) } }

    @Test
    fun `imports every row of the archive and reports progress`() {
        enqueueArchive(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
        val progress = mutableListOf<DownloadProgress>()

        val imported = download(progress = progress)

        assertEquals(3, imported)
        assertEquals(3, dao.puzzles.size)
        assertTrue(dao.themes.any { it.puzzleId == "0008Q" && it.theme == "fork" })
        assertTrue(progress.all { it.isRunning })
        assertEquals(3, progress.last().puzzlesImported)
        assertEquals("PocketTactics-Android/1.0", server.takeRequest().getHeader("User-Agent"))
    }

    @Test
    fun `a complete refresh removes puzzles dropped from the archive but keeps solved ones solved`() {
        enqueueArchive(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW)
        download()
        runBlocking { dao.markPuzzleSolved("0000D", 1L, 0, false, 1501) }

        enqueueArchive(SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
        assertEquals(2, download(isRefresh = true))

        assertEquals("00008 was dropped from the archive", setOf("0000D", "0008Q"), dao.puzzles.keys)
        assertTrue("0000D stays solved", dao.puzzles.getValue("0000D").isSolved)
        assertTrue("themes of 00008 are gone", dao.themes.none { it.puzzleId == "00008" })
    }

    @Test
    fun `a download that ends early keeps the previous catalog`() {
        enqueueArchive(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW)
        download()

        // The server announces more bytes than it sends, then closes the connection.
        val partial = zstd(SamplePuzzles.csv(SamplePuzzles.FORK_ROW))
        server.enqueue(
            MockResponse()
                .setBody(Buffer().write(partial))
                .setHeader("Content-Length", partial.size + 10_000)
                .setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        )
        try {
            download(isRefresh = true)
            fail("expected the truncated download to fail")
        } catch (_: IOException) {
        }

        // Nothing from the previous catalog was pruned.
        assertTrue(dao.puzzles.keys.containsAll(listOf("00008", "0000D")))
    }

    @Test
    fun `an HTTP error fails without touching the catalog`() {
        enqueueArchive(SamplePuzzles.ENDGAME_ROW)
        download()
        server.enqueue(MockResponse().setResponseCode(503))

        try {
            download(isRefresh = true)
            fail("expected HTTP 503 to fail")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("503"))
        }
        assertEquals(1, dao.puzzles.size)
    }
}
