package rocks.urzahil.pockettactics.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import rocks.urzahil.pockettactics.testing.inMemoryProgressDatabase

@RunWith(RobolectricTestRunner::class)
class ProgressDaoTest {

    private val db = inMemoryProgressDatabase()
    private val dao = db.progressDao()

    @After
    fun tearDown() = db.close()

    private fun entry(
        theme: String,
        clean: Boolean,
        puzzleRating: Int = 1500,
        at: Long = 1L,
        before: Int = 1500,
        after: Int = 1500
    ) = RatingHistoryEntity(
        puzzleId = "p$at", timestampEpochMs = at, ratingBefore = before, ratingAfter = after,
        ratingDelta = after - before, puzzleRating = puzzleRating, solvedCleanly = clean, usedHint = false,
        mistakes = 0, primaryTheme = theme
    )

    @Test
    fun `theme performance aggregates clean solves per primary theme`() = runTest {
        dao.insertRatingHistory(entry("fork", true))
        dao.insertRatingHistory(entry("fork", false))
        dao.insertRatingHistory(entry("pin", true))

        val stats = dao.observeThemePerformance().first().associateBy { it.theme }
        assertEquals(2, stats.getValue("fork").attempts)
        assertEquals(50, stats.getValue("fork").accuracyPercent)
        assertEquals(100, stats.getValue("pin").accuracyPercent)
    }

    @Test
    fun `the history summary is computed in SQL`() = runTest {
        assertEquals(HistorySummary(), dao.observeHistorySummary().first())

        dao.insertRatingHistory(entry("fork", clean = true, puzzleRating = 1400, at = 1L))
        dao.insertRatingHistory(entry("fork", clean = false, puzzleRating = 2500, at = 2L))
        dao.insertRatingHistory(entry("pin", clean = true, puzzleRating = 1801, at = 3L))

        assertEquals(
            HistorySummary(attempts = 3, cleanSolves = 2, hardestSolved = 1801, avgSolvedRating = 1601),
            dao.observeHistorySummary().first()
        )
        assertEquals(67, dao.observeHistorySummary().first().accuracyPercent)
    }

    @Test
    fun `recent history is newest first and rating steps oldest first`() = runTest {
        dao.insertRatingHistory(entry("a", true, at = 1L, before = 1500, after = 1510))
        dao.insertRatingHistory(entry("b", false, at = 3L, before = 1505, after = 1490))
        dao.insertRatingHistory(entry("c", true, at = 2L, before = 1510, after = 1505))

        assertEquals(listOf(3L, 2L), dao.observeRecentHistory(2).first().map { it.timestampEpochMs })
        assertEquals(
            listOf(RatingStep(1500, 1510), RatingStep(1510, 1505), RatingStep(1505, 1490)),
            dao.observeRatingSteps().first()
        )
    }

    @Test
    fun `the ledger answers which puzzles are solved`() = runTest {
        dao.insertSolvedRecord(SolvedPuzzleEntity("a", 1L, 0, false, 1500))
        dao.insertSolvedRecord(SolvedPuzzleEntity("b", 2L, 1, true, 1600))

        assertEquals(setOf("b"), dao.solvedAmong(listOf("b", "c")).toSet())
        assertEquals(setOf("a", "b"), dao.allSolvedIds().toSet())
        assertEquals(2, dao.observeSolvedCount().first())
    }
}
