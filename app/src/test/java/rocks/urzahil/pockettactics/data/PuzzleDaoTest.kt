package rocks.urzahil.pockettactics.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import rocks.urzahil.pockettactics.testing.SamplePuzzles
import rocks.urzahil.pockettactics.testing.inMemoryDatabase

@RunWith(RobolectricTestRunner::class)
class PuzzleDaoTest {

    private val db = inMemoryDatabase()
    private val dao = db.puzzleDao()

    @After
    fun tearDown() = db.close()

    private suspend fun insert(importId: Long, vararg rows: String) {
        val parsed = rows.map { SamplePuzzles.parse(it, importId) }
        dao.insertBatchWithThemes(parsed.map { it.first }, parsed.flatMap { it.second })
    }

    @Test
    fun `marking puzzles solved in chunks flags every listed puzzle that is in the catalog`() = runTest {
        insert(1L, SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
        // More ids than one statement takes, most of them not in the catalog.
        val ids = (1..1200).map { "missing$it" } + listOf("0000D", "0008Q")

        dao.markAllSolved(ids)

        assertEquals(2, dao.observeSolvedCount().first())
        assertTrue(dao.hasUnsolved())
        assertFalse(requireNotNull(dao.getPuzzleById("00008")).isSolved)
    }

    @Test
    fun `a batch written without replacing themes keeps the rows' earlier themes`() = runTest {
        insert(1L, SamplePuzzles.ENDGAME_ROW)
        val retagged = SamplePuzzles.parse(SamplePuzzles.ENDGAME_ROW.replace("advantage endgame short", "crushing"))

        dao.insertBatchWithThemes(listOf(retagged.first), retagged.second, replaceThemes = false)

        assertEquals(4, dao.countThemeRowsCapped(listOf("advantage", "endgame", "short", "crushing"), 10))
        assertTrue(dao.hasAnyPuzzle())
    }

    @Test
    fun `re-importing a puzzle replaces its themes`() = runTest {
        insert(1L, SamplePuzzles.ENDGAME_ROW)
        val retagged = SamplePuzzles.ENDGAME_ROW.replace("advantage endgame short", "crushing endgame")
        insert(2L, retagged)
        ThemeCountsBuilder(dao).rebuild()

        val themes = dao.observeThemeCounts(0, 4000).first().map { it.theme }.toSet()
        assertEquals(setOf("crushing", "endgame"), themes)
    }

    @Test
    fun `prune removes only puzzles from other imports and their themes`() = runTest {
        insert(1L, SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW)
        insert(2L, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)

        val removed = dao.pruneCatalogToImport(2L)

        assertEquals(1, removed)
        assertEquals(2, dao.countPuzzles())
        ThemeCountsBuilder(dao).rebuild()
        val themes = dao.observeThemeCounts(0, 4000).first().map { it.theme }
        assertFalse("themes of the pruned puzzle are gone", "hangingPiece" in themes)
        assertTrue("fork" in themes)
    }

    @Test
    fun `first unsolved puzzle honours the rowid range, rating range, themes and the excluded id`() = runTest {
        insert(1L, SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
        val range = dao.getRowIdRange()
        val first = requireNotNull(range.lowest)
        val last = requireNotNull(range.highest)
        assertEquals(2L, last - first)

        assertEquals("00008", dao.findFirstUnsolvedPuzzle(first, last, 0, 4000, listOf(""))?.id)
        assertEquals("0000D", dao.findFirstUnsolvedPuzzle(first + 1, last, 0, 4000, listOf(""))?.id)
        assertEquals("0000D", dao.findFirstUnsolvedPuzzle(first, last, 0, 4000, listOf("00008"))?.id)
        assertEquals("0008Q", dao.findFirstUnsolvedPuzzle(first, last, 1300, 1400, listOf(""))?.id)
        assertNull(dao.findFirstUnsolvedPuzzle(first, last, 1300, 1400, listOf("0008Q")))
        assertNull(dao.findFirstUnsolvedPuzzle(first, first + 1, 1300, 1400, listOf("")))

        assertEquals("0008Q", dao.findFirstUnsolvedPuzzleByThemes(first, last, listOf("fork"), 0, 4000, listOf(""))?.id)
        assertEquals("0000D", dao.findFirstUnsolvedPuzzleByThemes(first, last, listOf("short", "pin"), 0, 4000, listOf(""))?.id)
        assertNull(dao.findFirstUnsolvedPuzzleByThemes(first, last, listOf("fork"), 1400, 4000, listOf("")))

        dao.markPuzzleFlagSolved("0008Q")
        assertNull(dao.findFirstUnsolvedPuzzleByThemes(first, last, listOf("fork"), 0, 4000, listOf("")))
        assertNotNull(dao.findFirstUnsolvedPuzzle(first, last, 0, 4000, listOf("")))
    }

    @Test
    fun `rowid range is empty for an empty catalog`() = runTest {
        assertEquals(RowIdRange(null, null), dao.getRowIdRange())
    }

    @Test
    fun `rating extremes follow the catalog`() = runTest {
        assertEquals(RatingExtremes(null, null), dao.observeRatingExtremes().first())

        insert(1L, SamplePuzzles.MATE_ROW, SamplePuzzles.withRating("LOW", 399), SamplePuzzles.withRating("TOP", 3330))
        assertEquals(RatingExtremes(399, 3330), dao.observeRatingExtremes().first())
    }

    @Test
    fun `matching counts count each puzzle once across several themes`() = runTest {
        insert(1L, SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)

        assertEquals(
            2,
            dao.observeMatchingUnsolvedCountByThemes(listOf("advantage", "short"), 0, 4000).first()
        )
        assertEquals(2, dao.observeMatchingUnsolvedCount(1300, 1600).first())
    }

    @Test
    fun `the index-driven lookups for sparse filters agree with the rowid walk`() = runTest {
        insert(1L, SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
        val range = dao.getRowIdRange()
        val first = requireNotNull(range.lowest)
        val last = requireNotNull(range.highest)

        assertEquals(3, dao.countUnsolvedInRatingCapped(0, 4000, 10))
        assertEquals(2, dao.countUnsolvedInRatingCapped(0, 4000, 2))
        assertEquals(0, dao.countUnsolvedInRatingCapped(3000, 4000, 10))
        // advantage appears on two puzzles, fork on one.
        assertEquals(3, dao.countThemeRowsCapped(listOf("advantage", "fork"), 10))
        assertEquals(0, dao.countThemeRowsCapped(listOf("zugzwang"), 10))

        assertEquals("00008", dao.findFirstUnsolvedInSparseRating(first, last, 0, 4000, listOf(""))?.id)
        assertEquals("0000D", dao.findFirstUnsolvedInSparseRating(first + 1, last, 0, 4000, listOf(""))?.id)
        assertEquals("0008Q", dao.findFirstUnsolvedInSparseRating(first, last, 1300, 1400, listOf(""))?.id)
        assertNull(dao.findFirstUnsolvedInSparseRating(first, last, 1300, 1400, listOf("0008Q")))

        assertEquals("0000D", dao.findFirstUnsolvedInSparseRatingByThemes(first, last, listOf("short"), 0, 4000, listOf(""))?.id)
        assertNull(dao.findFirstUnsolvedInSparseRatingByThemes(first, last, listOf("fork"), 1400, 4000, listOf("")))

        assertEquals("0000D", dao.findFirstUnsolvedWithRareThemes(first, last, listOf("advantage", "fork"), 0, 4000, listOf(""))?.id)
        assertEquals("0008Q", dao.findFirstUnsolvedWithRareThemes(first + 2, last, listOf("advantage"), 0, 4000, listOf(""))?.id)
        assertEquals("0008Q", dao.findFirstUnsolvedWithRareThemes(first, last, listOf("advantage"), 0, 4000, listOf("0000D"))?.id)
        assertNull(dao.findFirstUnsolvedWithRareThemes(first, last, listOf("advantage"), 1600, 4000, listOf("")))

        dao.markPuzzleFlagSolved("0008Q")
        assertNull(dao.findFirstUnsolvedWithRareThemes(first, last, listOf("fork"), 0, 4000, listOf("")))
        assertNull(dao.findFirstUnsolvedInSparseRating(first, last, 1300, 1400, listOf("")))
    }

    @Test
    fun `theme counts sum a rating range, follow solves and go stale when an import starts`() = runTest {
        insert(1L, SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
        assertFalse("never built", dao.themeCountsReady())

        ThemeCountsBuilder(dao).rebuild()
        assertTrue(dao.themeCountsReady())
        assertTrue(dao.observeThemeCountsReady().first())
        // advantage: 0000D (1501) and 0008Q (1320); short: the same two; fork: 0008Q.
        val all = dao.observeThemeCounts(0, 4000).first().associate { it.theme to it.unsolvedCount }
        assertEquals(2, all["advantage"])
        assertEquals(1, all["fork"])
        assertEquals(1, all["crushing"])
        val low = dao.observeThemeCounts(1300, 1400).first().associate { it.theme to it.unsolvedCount }
        assertEquals(mapOf("advantage" to 1, "rookEndgame" to 1, "fork" to 1, "short" to 1), low)

        // The trigger takes a solved puzzle out of every theme it has, at its rating.
        dao.markPuzzleFlagSolved("0008Q")
        val afterSolve = dao.observeThemeCounts(0, 4000).first().associate { it.theme to it.unsolvedCount }
        assertEquals(1, afterSolve["advantage"])
        assertNull("fork has nothing unsolved left", afterSolve["fork"])
        // Solving it again changes nothing.
        dao.markAllSolved(listOf("0008Q"))
        assertEquals(afterSolve, dao.observeThemeCounts(0, 4000).first().associate { it.theme to it.unsolvedCount })

        dao.bumpCatalogGeneration()
        assertFalse(dao.themeCountsReady())
    }

    @Test
    fun `a puzzle solved while theme counts are rebuilt is not left counted as unsolved`() = runTest {
        insert(1L, SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
        // Solves 00008 right after the scan has counted it as unsolved.
        var solvedDuringScan = false
        val racing = object : PuzzleDao by dao {
            override suspend fun unsolvedRatingThemesAfter(afterRowId: Long, limit: Int): List<RatingThemesRow> =
                dao.unsolvedRatingThemesAfter(afterRowId, limit).also {
                    if (!solvedDuringScan) {
                        solvedDuringScan = true
                        dao.markPuzzleFlagSolved("00008")
                    }
                }
        }

        ThemeCountsBuilder(racing).rebuild()

        assertTrue(dao.themeCountsReady())
        val counts = dao.observeThemeCounts(0, 4000).first().associate { it.theme to it.unsolvedCount }
        assertNull("crushing is only on 00008", counts["crushing"])
        assertEquals(2, counts["advantage"])
    }

    @Test
    fun `theme counts are swapped in only if no puzzle was solved since they were corrected`() = runTest {
        insert(1L, SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW)
        val generation = dao.catalogGeneration()

        assertFalse(dao.replaceThemeCountsIfSolvedCount(emptyList(), generation, solvedCount = 1))
        assertFalse(dao.themeCountsReady())
        assertTrue(dao.replaceThemeCountsIfSolvedCount(emptyList(), generation, solvedCount = 0))
        assertTrue(dao.themeCountsReady())
    }
}
