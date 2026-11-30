package rocks.urzahil.pockettactics.data

import androidx.datastore.preferences.core.intPreferencesKey
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import rocks.urzahil.pockettactics.testing.InMemoryPreferencesDataStore
import rocks.urzahil.pockettactics.testing.SamplePuzzles
import rocks.urzahil.pockettactics.testing.inMemoryDatabase
import rocks.urzahil.pockettactics.testing.inMemoryProgressDatabase
import kotlin.io.path.createTempDirectory

/** The rating rules: each puzzle is rated once, and the stored rating follows the history. */
@RunWith(RobolectricTestRunner::class)
class PuzzleRatingTest {

    private val db = inMemoryDatabase()
    private val dao = db.puzzleDao()
    private val progressDb = inMemoryProgressDatabase()
    private val progressDao = progressDb.progressDao()
    private val preferences = PreferencesStore(InMemoryPreferencesDataStore())

    @After
    fun tearDown() {
        db.close()
        progressDb.close()
    }

    private suspend fun repository(): PuzzleRepository {
        val parsed = listOf(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
            .map { SamplePuzzles.parse(it) }
        dao.insertBatchWithThemes(parsed.map { it.first }, parsed.flatMap { it.second })
        return PuzzleRepository(
            puzzleDao = dao,
            progressDao = progressDao,
            preferencesStore = preferences,
            downloader = LichessDownloader(
                dao,
                SolvedLedger.of(progressDao),
                archiveDir = createTempDirectory("archive").toFile()
            )
        )
    }

    private suspend fun puzzle(id: String) = requireNotNull(dao.getPuzzleById(id))

    private suspend fun history() = progressDao.observeRecentHistory(100).first().reversed()

    @Test
    fun `a missed puzzle is rated once, and solving it later is not rated`() = runTest {
        val repo = repository()

        assertNotNull(repo.recordPuzzleFailedAttempt(puzzle("00008"), mistakes = 1, usedHint = false))
        assertNull(repo.recordPuzzleFailedAttempt(puzzle("00008"), mistakes = 3, usedHint = true))
        assertNull(repo.recordPuzzleSolved(puzzle("00008"), mistakes = 0, usedHint = false, alreadyRated = false))

        assertEquals(1, history().size)
        assertTrue(repo.hasBeenRated("00008"))
        assertTrue("the solve itself is still recorded", dao.getPuzzleById("00008")!!.isSolved)
        assertEquals(history().single().ratingAfter, preferences.getCurrentRating())
    }

    @Test
    fun `a rating written to the history but not to the preferences is applied on reconcile`() = runTest {
        val repo = repository()
        repo.recordPuzzleSolved(puzzle("00008"), mistakes = 0, usedHint = false, alreadyRated = false)
        val before = preferences.preferencesFlow.first()
        assertEquals(1, before.currentStreak)

        // The process died after the history row was written, before the rating was saved.
        val lostId = progressDao.insertRatingHistory(
            RatingHistoryEntity(
                puzzleId = "0000D",
                timestampEpochMs = 2L,
                ratingBefore = before.userRating,
                ratingAfter = before.userRating - 12,
                ratingDelta = -12,
                puzzleRating = 1501,
                solvedCleanly = false,
                usedHint = true,
                mistakes = 0,
                primaryTheme = "endgame"
            )
        )
        repo.reconcileRating()

        val after = preferences.preferencesFlow.first()
        assertEquals(before.userRating - 12, after.userRating)
        assertEquals(0, after.currentStreak)
        assertEquals(before.peakRating, after.peakRating)
        assertEquals(lostId, preferences.appliedRatingHistoryId())

        // Reconciling again, or rating the next puzzle, applies nothing twice.
        repo.reconcileRating()
        assertEquals(before.userRating - 12, preferences.getCurrentRating())
        val (newRating, delta) = requireNotNull(
            repo.recordPuzzleFailedAttempt(puzzle("0008Q"), mistakes = 1, usedHint = false)
        )
        assertEquals(before.userRating - 12 + delta, newRating)
        assertEquals(before.userRating - 12, history().last().ratingBefore)
    }

    @Test
    fun `preferences saved before the history was tracked are taken as matching it`() = runTest {
        val repo = repository()
        repo.recordPuzzleSolved(puzzle("00008"), mistakes = 0, usedHint = false, alreadyRated = false)
        // As an older version left them: a rating, but no record of which attempt it includes.
        val legacyStore = InMemoryPreferencesDataStore()
        legacyStore.updateData { prefs ->
            prefs.toMutablePreferences().apply { set(intPreferencesKey("user_rating"), 1555) }
        }
        val store = PreferencesStore(legacyStore)
        val legacyRepo = PuzzleRepository(
            puzzleDao = dao,
            progressDao = progressDao,
            preferencesStore = store,
            downloader = LichessDownloader(
                dao,
                SolvedLedger.of(progressDao),
                archiveDir = createTempDirectory("archive").toFile()
            )
        )

        legacyRepo.reconcileRating()

        assertEquals(1555, store.getCurrentRating())
        assertEquals(history().single().id, store.appliedRatingHistoryId())
    }

    @Test
    fun `attempts rated at the same time each build on the other's rating`() = runTest {
        val repo = repository()

        listOf("00008", "0000D", "0008Q")
            .map { id -> async { repo.recordPuzzleFailedAttempt(puzzle(id), mistakes = 1, usedHint = false) } }
            .awaitAll()

        val rows = history()
        assertEquals(3, rows.size)
        rows.zipWithNext { earlier, later -> assertEquals(earlier.ratingAfter, later.ratingBefore) }
        assertEquals(rows.last().ratingAfter, preferences.getCurrentRating())
    }
}
