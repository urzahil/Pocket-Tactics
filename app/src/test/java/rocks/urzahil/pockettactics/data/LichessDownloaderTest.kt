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
import rocks.urzahil.pockettactics.testing.FakeSolvedLedger
import rocks.urzahil.pockettactics.testing.SamplePuzzles
import java.io.ByteArrayOutputStream
import java.io.IOException

class LichessDownloaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val dao = FakePuzzleDao()
    private val ledger = FakeSolvedLedger()
    private var catalogBytes = 0L
    private var now = 1_000L
    private var freeBytes = Long.MAX_VALUE
    private var logCompactions = 0
    private val logged = mutableListOf<String>()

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

    /** Stands in for SQLiteFullException, which plain JVM tests cannot construct. */
    private class StorageFull : RuntimeException("database or disk is full")

    private fun downloader() = LichessDownloader(
        catalogDb = CatalogDatabase.fixed(dao),
        solvedLedger = ledger,
        archiveDir = archiveDir,
        archiveUrl = server.url("/lichess_db_puzzle.csv.zst").toString(),
        clock = { now++ },
        retryDelayMs = { 0L },
        freeSpace = { freeBytes },
        compactLog = { logCompactions++ },
        catalogBytes = { catalogBytes },
        isStorageFull = { it is StorageFull },
        log = { logged += it }
    )

    private fun solve(id: String) = runBlocking {
        ledger.solved += id
        dao.markPuzzleFlagSolved(id)
    }

    /** Free storage a first import of the current [archive] needs, archive included. */
    private val firstImportBytes
        get() = archive.size * (1 + LichessDownloader.CATALOG_BYTES_PER_ARCHIVE_BYTE) + LichessDownloader.SPACE_MARGIN_BYTES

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
        assertTrue("fork" in dao.puzzles.getValue("0008Q").themeList())
        assertTrue(dao.themeDict.values.any { it.theme == "fork" && it.isRare })
        assertTrue(progress.all { it.isRunning })
        assertTrue("a download phase was reported", progress.any { !it.isImporting && it.compressedBytesRead > 0 })
        assertEquals(3, progress.last().puzzlesImported)
        assertTrue(progress.last().isImporting)
        assertEquals("PocketTactics-Android/1.0", server.takeRequest().getHeader("User-Agent"))
        assertTrue("the archive is deleted after the import", archiveDir.listFiles().isNullOrEmpty())
        assertEquals("the write-ahead log is compacted once", 1, logCompactions)
        runBlocking { assertTrue("the theme counts are current", dao.themeCountsReady()) }
        val forkCounts = dao.themeCounts.filter { it.theme == "fork" }
        assertEquals(listOf(ThemeRatingCountEntity("fork", 1320, 1)), forkCounts)
        assertEquals(1, dao.themeCounts.single { it.theme == "short" && it.rating == 1501 }.unsolved)
    }

    @Test
    fun `a complete refresh removes puzzles dropped from the archive but keeps solved ones solved`() {
        publish(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW)
        download()
        solve("0000D")

        publish(SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
        assertEquals(2, download(isRefresh = true))

        assertEquals("00008 was dropped from the archive", setOf("0000D", "0008Q"), dao.puzzles.keys)
        assertTrue("0000D stays solved", dao.puzzles.getValue("0000D").isSolved)
        assertTrue("rare themes of 00008 are gone", dao.rareThemes.none { it.second == "00008" })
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
    fun `free storage must cover the catalog the import builds, not just the archive`() {
        publish(*allRows)
        freeBytes = firstImportBytes - 1

        assertTrue(assertDownloadFails(isRefresh = false).message!!.contains("storage"))
        assertEquals("nothing was downloaded", 1, server.requestCount)
    }

    @Test
    fun `a refresh needs room only for the part of the catalog it adds`() {
        publish(*allRows)
        freeBytes = firstImportBytes - 1
        // The existing catalog is as big as the new one will be; rows are rewritten in place.
        catalogBytes = archive.size * LichessDownloader.CATALOG_BYTES_PER_ARCHIVE_BYTE

        assertEquals(3, download(isRefresh = true))
    }

    @Test
    fun `a finished archive kept from an earlier run is not imported without room for it`() {
        publish(*allRows)
        dao.failNextInsert = IllegalStateException("interrupted")
        try {
            download()
            fail("expected the import to fail")
        } catch (_: IllegalStateException) {
        }
        assertFalse("the finished archive is kept for the next start", archiveDir.listFiles().isNullOrEmpty())
        val requestsBefore = server.requestCount
        runBlocking { assertFalse("a stopped import leaves the theme counts stale", dao.themeCountsReady()) }

        freeBytes = LichessDownloader.SPACE_MARGIN_BYTES - 1
        val error = assertDownloadFails(isRefresh = false)

        assertTrue(error.message!!.contains("storage"))
        assertEquals("the kept archive was reused", requestsBefore, server.requestCount)
        assertTrue(dao.puzzles.isEmpty())
    }

    @Test
    fun `storage running out during the import deletes the archive and says so`() {
        publish(*allRows)
        dao.failNextInsert = StorageFull()

        val error = assertDownloadFails(isRefresh = false)

        assertTrue(error.message!!, error.message!!.startsWith("Storage ran out while importing puzzles."))
        assertTrue(error.cause is StorageFull)
        assertTrue("the archive's space is freed", archiveDir.listFiles().isNullOrEmpty())
        assertEquals("the safety-net flag sync did not run", 0, logCompactions)
    }

    @Test
    fun `an import into an empty catalog skips pruning stale rows, a refresh does not`() {
        publish(*allRows)
        download()
        assertEquals(0, dao.pruneCalls)

        download(isRefresh = true)
        assertEquals(1, dao.pruneCalls)
    }

    @Test
    fun `puzzles in the solved ledger are imported as solved`() {
        // As after restoring a backup: the progress is there, the catalog is not.
        ledger.solved += "0008Q"
        publish(*allRows)

        download()

        assertTrue(dao.puzzles.getValue("0008Q").isSolved)
        assertFalse(dao.puzzles.getValue("00008").isSolved)
        assertTrue("solved puzzles count towards no theme", dao.themeCounts.none { it.theme == "fork" })
    }

    @Test
    fun `an archive that cannot be decompressed is deleted`() {
        archive = "this is not zstd".toByteArray()

        assertDownloadFails(isRefresh = false)

        assertTrue(archiveDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `an archive whose columns moved is not imported and the catalog is kept`() {
        publish(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW)
        download()
        val generation = runBlocking { dao.catalogGeneration() }

        archive = zstd(
            SamplePuzzles.csv(SamplePuzzles.FORK_ROW)
                .replaceFirst("Rating,RatingDeviation", "RatingDeviation,Rating")
        )
        val error = assertDownloadFails()

        assertTrue(error.message!!, error.message!!.contains("format"))
        assertEquals(setOf("00008", "0000D"), dao.puzzles.keys)
        assertEquals("the theme counts were left current", generation, runBlocking { dao.catalogGeneration() })
        assertTrue(archiveDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `an archive with many unreadable rows does not remove puzzles missing from it`() {
        publish(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW)
        download()

        publish(SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW, "BAD,fen,e2e4,notANumber,1,1,1,fork,")
        val error = assertDownloadFails()

        assertTrue(error.message!!, error.message!!.startsWith("1 of 3 puzzles in the archive could not be read"))
        assertTrue("00008 was kept though the archive lacks it", "00008" in dao.puzzles)
        assertTrue("readable rows were still imported", "0008Q" in dao.puzzles)
        runBlocking { assertTrue("theme counts are rebuilt later", !dao.themeCountsReady()) }
    }

    @Test
    fun `an archive far smaller than the catalog does not replace it`() {
        publish(*allRows)
        download()

        publish(SamplePuzzles.FORK_ROW)
        val error = assertDownloadFails()

        assertTrue(error.message!!, error.message!!.contains("far fewer"))
        assertEquals(3, dao.puzzles.size)
    }

    @Test
    fun `a resumed part of a different size of file starts the download over`() {
        publish(*allRows)
        val half = archive.size / 2
        script += dropAfter(half)
        script += {
            MockResponse()
                .setResponseCode(206)
                .setHeader("ETag", etag)
                .setHeader("Content-Range", "bytes $half-${archive.size + 9}/${archive.size + 10}")
                .setBody(Buffer().write(archive.copyOfRange(half, archive.size)))
        }

        assertEquals(3, download())

        server.takeRequest()
        assertEquals("bytes=$half-", server.takeRequest().getHeader("Range"))
        assertNull("the saved part was dropped", server.takeRequest().getHeader("Range"))
    }

    @Test
    fun `a completed import is summarised for checking the storage estimate`() {
        publish(*allRows)
        download()

        val summary = logged.single()
        assertTrue(summary, summary.startsWith("Imported 3 puzzles (0 unreadable rows)"))
    }
}
