package rocks.urzahil.pockettactics.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createTempDirectory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import rocks.urzahil.pockettactics.testing.InMemoryPreferencesDataStore
import rocks.urzahil.pockettactics.testing.SamplePuzzles
import rocks.urzahil.pockettactics.testing.inMemoryDatabase
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
class PuzzleRepositoryTest {

    private val db = inMemoryDatabase()
    private val dao = db.puzzleDao()

    @After
    fun tearDown() = db.close()

    /** Always picks the given offset from the lowest rowid as the starting point. */
    private class FixedPivot(private val offset: Long) : Random() {
        override fun nextBits(bitCount: Int): Int = 0
        override fun nextLong(from: Long, until: Long): Long = (from + offset).coerceAtMost(until - 1)
    }

    private suspend fun repository(pivotOffset: Long, vararg rows: String): PuzzleRepository {
        val parsed = rows.map { SamplePuzzles.parse(it) }
        dao.insertBatchWithThemes(parsed.map { it.first }, parsed.flatMap { it.second })
        return PuzzleRepository(
            puzzleDao = dao,
            preferencesStore = PreferencesStore(InMemoryPreferencesDataStore()),
            downloader = LichessDownloader(dao, archiveDir = createTempDirectory("archive").toFile()),
            random = FixedPivot(pivotOffset)
        )
    }

    private val allRows = arrayOf(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)

    @Test
    fun `picks the first match at or after the random starting row`() = runTest {
        val repo = repository(1L, *allRows)
        assertEquals("0000D", repo.getNextUnsolvedPuzzle(emptySet(), 0, 4000, "")?.id)
    }

    @Test
    fun `wraps round to the start when nothing matches after the starting row`() = runTest {
        val repo = repository(2L, *allRows)
        assertEquals("00008", repo.getNextUnsolvedPuzzle(setOf("crushing"), 0, 4000, "")?.id)
    }

    @Test
    fun `skips the excluded puzzle`() = runTest {
        val repo = repository(2L, *allRows)
        assertEquals("00008", repo.getNextUnsolvedPuzzle(emptySet(), 0, 4000, "0008Q")?.id)
    }

    @Test
    fun `returns the excluded puzzle when it is the only match left`() = runTest {
        val repo = repository(0L, *allRows)
        assertEquals("0008Q", repo.getNextUnsolvedPuzzle(setOf("fork"), 0, 4000, "0008Q")?.id)
        assertNull(repo.getNextUnsolvedPuzzle(setOf("fork"), 1400, 4000, "0008Q"))

        dao.markPuzzleSolved("0008Q", 1L, 0, false, 1320)
        assertNull(repo.getNextUnsolvedPuzzle(setOf("fork"), 0, 4000, "0008Q"))
    }

    @Test
    fun `stats follow solves without recounting the catalog`() = runTest {
        val repo = repository(0L, *allRows)
        assertEquals(DatabaseStats(totalCount = 3, unsolvedCount = 3, solvedCount = 0), repo.statsFlow.first())

        dao.markPuzzleSolved("0008Q", 1L, 0, false, 1320)

        assertEquals(DatabaseStats(totalCount = 3, unsolvedCount = 2, solvedCount = 1), repo.statsFlow.first())
    }

    @Test
    fun `an empty catalog has no next puzzle`() = runTest {
        val repo = repository(0L)
        assertNull(repo.getNextUnsolvedPuzzle(emptySet(), 0, 4000, ""))
    }
}
