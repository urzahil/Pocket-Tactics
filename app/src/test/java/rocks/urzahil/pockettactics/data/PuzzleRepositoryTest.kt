package rocks.urzahil.pockettactics.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createTempDirectory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import rocks.urzahil.pockettactics.testing.InMemoryPreferencesDataStore
import rocks.urzahil.pockettactics.testing.SamplePuzzles
import rocks.urzahil.pockettactics.testing.inMemoryDatabase
import rocks.urzahil.pockettactics.testing.inMemoryProgressDatabase
import kotlin.random.Random

/**
 * Runs every case twice: once with filters treated as dense (the rowid walk) and once as sparse
 * (the index lookups), since the three sample puzzles would otherwise always count as sparse.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class PuzzleRepositoryTest(private val sparseMatchCap: Int) {

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "sparse below {0} matches")
        fun caps(): List<Array<Any>> = listOf(arrayOf(1), arrayOf(PuzzleRepository.SPARSE_MATCH_CAP))
    }

    private val db = inMemoryDatabase()
    private val dao = db.puzzleDao()
    private val progressDb = inMemoryProgressDatabase()
    private val progressDao = progressDb.progressDao()

    @After
    fun tearDown() {
        db.close()
        progressDb.close()
    }

    /** Always picks the given offset from the lowest rowid as the starting point. */
    private class FixedPivot(private val offset: Long) : Random() {
        override fun nextBits(bitCount: Int): Int = 0
        override fun nextLong(from: Long, until: Long): Long = (from + offset).coerceAtMost(until - 1)
    }

    private suspend fun repository(pivotOffset: Long, vararg rows: String): PuzzleRepository {
        if (rows.isNotEmpty()) {
            SamplePuzzles.insert(dao, 0L, *rows)
            if (sparseMatchCap > 1) {
                dao.rebuildRareThemes(dao.getAllThemeDict().map { it.bitIndex })
            }
        }
        return PuzzleRepository(
            catalogDb = CatalogDatabase.fixed(dao),
            progressDao = progressDao,
            preferencesStore = PreferencesStore(InMemoryPreferencesDataStore()),
            downloader = LichessDownloader(
                CatalogDatabase.fixed(dao),
                SolvedLedger.of(progressDao),
                archiveDir = createTempDirectory("archive").toFile()
            ),
            random = FixedPivot(pivotOffset),
            sparseMatchCap = sparseMatchCap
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

        repo.markPuzzleSolved(requireNotNull(dao.getPuzzleById("0008Q")), 1L, 0, false)
        assertNull(repo.getNextUnsolvedPuzzle(setOf("fork"), 0, 4000, "0008Q"))
    }

    @Test
    fun `stats follow solves without recounting the catalog`() = runTest {
        val repo = repository(0L, *allRows)
        assertEquals(DatabaseStats(totalCount = 3, unsolvedCount = 3, solvedCount = 0), repo.statsFlow.first())

        repo.markPuzzleSolved(requireNotNull(dao.getPuzzleById("0008Q")), 1L, 0, false)

        assertEquals(DatabaseStats(totalCount = 3, unsolvedCount = 2, solvedCount = 1), repo.statsFlow.first())
        assertEquals("the solve is in the progress ledger", listOf("0008Q"), progressDao.allSolvedIds())
    }

    @Test
    fun `a filter nothing matches finds nothing, through every path`() = runTest {
        val repo = repository(1L, *allRows)
        assertNull(repo.getNextUnsolvedPuzzle(emptySet(), 3000, 4000, ""))
        assertNull(repo.getNextUnsolvedPuzzle(setOf("zugzwang"), 0, 4000, ""))
        assertNull(repo.getNextUnsolvedPuzzle(setOf("fork"), 1400, 4000, ""))
        assertEquals("0000D", repo.getNextUnsolvedPuzzle(setOf("advantage"), 1400, 4000, "")?.id)
    }

    @Test
    fun `an empty catalog has no next puzzle`() = runTest {
        val repo = repository(0L)
        assertNull(repo.getNextUnsolvedPuzzle(emptySet(), 0, 4000, ""))
    }
}
