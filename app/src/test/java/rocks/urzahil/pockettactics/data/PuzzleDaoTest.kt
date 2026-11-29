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
    fun `re-importing a solved puzzle keeps it solved`() = runTest {
        insert(1L, SamplePuzzles.ENDGAME_ROW)
        dao.markPuzzleSolved("0000D", solvedAtEpochMs = 5L, mistakes = 0, usedHint = false, rating = 1501)

        // A refresh writes the row again with isSolved = false from the CSV.
        insert(2L, SamplePuzzles.ENDGAME_ROW)

        val stats = dao.observeStats().first()
        assertEquals(1, stats.totalCount)
        assertEquals(1, stats.solvedCount)
        assertEquals(0, dao.countUnsolved())
    }

    @Test
    fun `re-importing a puzzle replaces its themes`() = runTest {
        insert(1L, SamplePuzzles.ENDGAME_ROW)
        val retagged = SamplePuzzles.ENDGAME_ROW.replace("advantage endgame short", "crushing endgame")
        insert(2L, retagged)

        val themes = dao.observeThemeCounts(0, 4000).first().map { it.theme }.toSet()
        assertEquals(setOf("crushing", "endgame"), themes)
    }

    @Test
    fun `prune removes only puzzles from other imports and keeps the solved ledger`() = runTest {
        insert(1L, SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW)
        dao.markPuzzleSolved("00008", solvedAtEpochMs = 5L, mistakes = 0, usedHint = false, rating = 1877)
        insert(2L, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)

        val removed = dao.pruneCatalogToImport(2L)

        assertEquals(1, removed)
        assertEquals(2, dao.observeStats().first().totalCount)
        assertEquals(1, dao.observeTotalSolvedHistoryCount().first())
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

        assertEquals("00008", dao.findFirstUnsolvedPuzzle(first, last, 0, 4000, "")?.id)
        assertEquals("0000D", dao.findFirstUnsolvedPuzzle(first + 1, last, 0, 4000, "")?.id)
        assertEquals("0000D", dao.findFirstUnsolvedPuzzle(first, last, 0, 4000, "00008")?.id)
        assertEquals("0008Q", dao.findFirstUnsolvedPuzzle(first, last, 1300, 1400, "")?.id)
        assertNull(dao.findFirstUnsolvedPuzzle(first, last, 1300, 1400, "0008Q"))
        assertNull(dao.findFirstUnsolvedPuzzle(first, first + 1, 1300, 1400, ""))

        assertEquals("0008Q", dao.findFirstUnsolvedPuzzleByThemes(first, last, listOf("fork"), 0, 4000, "")?.id)
        assertEquals("0000D", dao.findFirstUnsolvedPuzzleByThemes(first, last, listOf("short", "pin"), 0, 4000, "")?.id)
        assertNull(dao.findFirstUnsolvedPuzzleByThemes(first, last, listOf("fork"), 1400, 4000, ""))

        dao.markPuzzleSolved("0008Q", 1L, 0, false, 1320)
        assertNull(dao.findFirstUnsolvedPuzzleByThemes(first, last, listOf("fork"), 0, 4000, ""))
        assertNotNull(dao.findFirstUnsolvedPuzzle(first, last, 0, 4000, ""))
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
    fun `theme performance aggregates clean solves per primary theme`() = runTest {
        fun entry(theme: String, clean: Boolean) = RatingHistoryEntity(
            puzzleId = "p", timestampEpochMs = 1L, ratingBefore = 1500, ratingAfter = 1500,
            ratingDelta = 0, puzzleRating = 1500, solvedCleanly = clean, usedHint = false,
            mistakes = 0, primaryTheme = theme
        )
        dao.insertRatingHistory(entry("fork", true))
        dao.insertRatingHistory(entry("fork", false))
        dao.insertRatingHistory(entry("pin", true))

        val stats = dao.observeThemePerformance().first().associateBy { it.theme }
        assertEquals(2, stats.getValue("fork").attempts)
        assertEquals(50, stats.getValue("fork").accuracyPercent)
        assertEquals(100, stats.getValue("pin").accuracyPercent)
    }
}
