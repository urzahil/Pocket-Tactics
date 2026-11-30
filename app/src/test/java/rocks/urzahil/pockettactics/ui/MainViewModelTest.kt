package rocks.urzahil.pockettactics.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.io.path.createTempDirectory
import androidx.lifecycle.SavedStateHandle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import rocks.urzahil.pockettactics.chess.PieceColor
import rocks.urzahil.pockettactics.chess.Square
import rocks.urzahil.pockettactics.data.AppDatabase
import rocks.urzahil.pockettactics.data.DownloadProgress
import rocks.urzahil.pockettactics.data.EloRatingCalculator
import rocks.urzahil.pockettactics.data.LichessDownloader
import rocks.urzahil.pockettactics.data.PreferencesStore
import rocks.urzahil.pockettactics.data.ProgressDatabase
import rocks.urzahil.pockettactics.data.PuzzleRepository
import rocks.urzahil.pockettactics.data.RatingBounds
import rocks.urzahil.pockettactics.data.RatingFilter
import rocks.urzahil.pockettactics.data.SolvedLedger
import rocks.urzahil.pockettactics.data.ThemeCount
import rocks.urzahil.pockettactics.download.DownloadController
import rocks.urzahil.pockettactics.testing.SamplePuzzles
import rocks.urzahil.pockettactics.testing.inMemoryDatabase
import rocks.urzahil.pockettactics.testing.inMemoryProgressDatabase
import rocks.urzahil.pockettactics.testing.InMemoryPreferencesDataStore

/**
 * Plays real Lichess puzzle 00008 through the ViewModel. The opponent opens with f2g3; White then
 * plays e6e7 (b2b1) b3c1 (b1c1) h6c1.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MainViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: AppDatabase
    private lateinit var progressDb: ProgressDatabase
    private val downloads = FakeDownloadController()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        // Room runs its queries on the test dispatcher, so virtual time drives everything.
        db = inMemoryDatabase(queryContext = dispatcher)
        progressDb = inMemoryProgressDatabase(queryContext = dispatcher)
    }

    @After
    fun tearDown() {
        db.close()
        progressDb.close()
        Dispatchers.resetMain()
    }

    private fun sq(name: String) = requireNotNull(Square.fromAlgebraic(name))

    private suspend fun TestScope.newViewModel(
        vararg rows: String = arrayOf(SamplePuzzles.MATE_ROW),
        savedState: SavedStateHandle = SavedStateHandle()
    ): Pair<MainViewModel, PuzzleRepository> {
        val dao = db.puzzleDao()
        val parsed = rows.map { SamplePuzzles.parse(it) }
        dao.insertBatchWithThemes(parsed.map { it.first }, parsed.flatMap { it.second })
        val progressDao = progressDb.progressDao()
        val repository = PuzzleRepository(
            puzzleDao = dao,
            progressDao = progressDao,
            preferencesStore = PreferencesStore(InMemoryPreferencesDataStore()),
            downloader = LichessDownloader(
                dao,
                SolvedLedger.of(progressDao),
                archiveDir = createTempDirectory("archive").toFile()
            )
        )
        val vm = MainViewModel(repository, downloads, savedState)
        advanceUntilIdle() // loads the first puzzle and plays the opponent's setup move
        return vm to repository
    }

    private fun MainViewModel.play(from: String, to: String) = onPieceDragged(sq(from), sq(to))

    /** Every rated attempt, oldest first. */
    private suspend fun ratedAttempts() = progressDb.progressDao().observeRecentHistory(1000).first().reversed()

    @Test
    fun `loads a puzzle and plays the opponent's setup move`() = runTest(dispatcher) {
        val (vm, _) = newViewModel()
        val state = requireNotNull(vm.activePuzzle.value)

        assertEquals("00008", state.puzzle.id)
        assertEquals(PieceColor.WHITE, state.playerColor)
        assertEquals(PuzzlePlayStatus.PLAYER_TURN, state.status)
        assertEquals(listOf("Bxg3"), state.moveHistorySan)
        assertTrue(state.isInteractive)
    }

    @Test
    fun `a clean solve marks the puzzle solved and raises the rating`() = runTest(dispatcher) {
        val (vm, repository) = newViewModel()

        vm.play("e6", "e7"); advanceUntilIdle()
        vm.play("b3", "c1"); advanceUntilIdle()
        vm.play("h6", "c1"); advanceUntilIdle()

        val state = requireNotNull(vm.activePuzzle.value)
        assertEquals(PuzzlePlayStatus.SOLVED, state.status)
        assertEquals(listOf("Bxg3", "Rxe7", "Qb1+", "Nc1", "Qxc1+", "Qxc1"), state.moveHistorySan)
        assertTrue(state.lastRatingDelta!! > 0)
        assertEquals(1, repository.statsFlow.first().solvedCount)
        val history = ratedAttempts().single()
        assertTrue(history.solvedCleanly)
        assertTrue(repository.preferencesFlow.first().userRating > EloRatingCalculator.INITIAL_RATING)
    }

    @Test
    fun `a wrong move is flagged and does not advance the puzzle`() = runTest(dispatcher) {
        val (vm, _) = newViewModel()

        vm.play("h2", "g3")
        val state = requireNotNull(vm.activePuzzle.value)
        assertEquals(PuzzlePlayStatus.WRONG_MOVE, state.status)
        assertEquals(1, state.mistakes)
        assertEquals(sq("h2") to sq("g3"), state.wrongMoveSquares)
        assertEquals(1, state.moveHistorySan.size)

        advanceUntilIdle()
        assertNull("the red flash clears", vm.activePuzzle.value!!.wrongMoveSquares)
    }

    @Test
    fun `skipping after a mistake records a miss`() = runTest(dispatcher) {
        val (vm, repository) = newViewModel(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW)
        // Make sure the mate puzzle is the one being played.
        while (vm.activePuzzle.value!!.puzzle.id != "00008") {
            vm.loadNextPuzzle(); advanceUntilIdle()
        }
        val ratedBefore = ratedAttempts().size

        vm.play("h2", "g3")
        vm.loadNextPuzzle()
        advanceUntilIdle()

        val history = ratedAttempts()
        assertEquals(ratedBefore + 1, history.size)
        assertFalse(history.last().solvedCleanly)
        assertEquals("00008", history.last().puzzleId)
        assertEquals(0, repository.statsFlow.first().solvedCount)
    }

    @Test
    fun `a mistake is rated at once, so closing the app cannot dodge it`() = runTest(dispatcher) {
        val (vm, _) = newViewModel()

        vm.play("h2", "g3"); advanceUntilIdle()

        val miss = ratedAttempts().single()
        assertFalse(miss.solvedCleanly)
        assertEquals(1, miss.mistakes)
        assertTrue(vm.activePuzzle.value!!.hasRecordedRating)

        // A second mistake and a hint do not rate it again.
        vm.play("h2", "g3"); advanceUntilIdle()
        vm.requestHint(); advanceUntilIdle()
        assertEquals(1, ratedAttempts().size)
    }

    @Test
    fun `a hint is rated as a miss at once and the solve after it is not rated`() = runTest(dispatcher) {
        val (vm, repository) = newViewModel()

        vm.requestHint(); advanceUntilIdle()
        assertTrue(ratedAttempts().single().usedHint)

        vm.play("e6", "e7"); advanceUntilIdle()
        vm.play("b3", "c1"); advanceUntilIdle()
        vm.play("h6", "c1"); advanceUntilIdle()

        assertEquals(PuzzlePlayStatus.SOLVED, vm.activePuzzle.value!!.status)
        assertTrue("the miss's rating change is shown", vm.activePuzzle.value!!.lastRatingDelta!! < 0)
        assertEquals(1, ratedAttempts().size)
        assertEquals(1, repository.statsFlow.first().solvedCount)
    }

    @Test
    fun `the screen and the puzzle on the board survive the process being killed`() = runTest(dispatcher) {
        val savedState = SavedStateHandle()
        val (vm, _) = newViewModel(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, savedState = savedState)
        val puzzleId = vm.activePuzzle.value!!.puzzle.id
        vm.play("a1", "a2") // no legal move there: nothing happens
        vm.requestHint(); advanceUntilIdle()
        vm.selectDestination(AppDestination.DASHBOARD)

        // A new ViewModel over the same database and saved state, as after the process died.
        val restored = MainViewModel(
            PuzzleRepository(
                puzzleDao = db.puzzleDao(),
                progressDao = progressDb.progressDao(),
                preferencesStore = PreferencesStore(InMemoryPreferencesDataStore()),
                downloader = LichessDownloader(
                    db.puzzleDao(),
                    SolvedLedger.of(progressDb.progressDao()),
                    archiveDir = createTempDirectory("archive").toFile()
                )
            ),
            downloads,
            savedState
        )
        advanceUntilIdle()

        assertEquals(AppDestination.DASHBOARD, restored.selectedDestination.value)
        assertEquals(puzzleId, restored.activePuzzle.value!!.puzzle.id)
        assertTrue("already rated, so solving it now is not rated again", restored.activePuzzle.value!!.hasRecordedRating)
    }

    @Test
    fun `skipping without a mistake or hint is free`() = runTest(dispatcher) {
        val (vm, repository) = newViewModel()
        vm.loadNextPuzzle()
        advanceUntilIdle()
        assertEquals(0, ratedAttempts().size)
    }

    @Test
    fun `retrying after a mistake records the miss once and solving it later does not rate again`() =
        runTest(dispatcher) {
            val (vm, repository) = newViewModel()

            vm.play("h2", "g3")
            vm.retryCurrentPuzzle(); advanceUntilIdle()
            assertEquals(1, ratedAttempts().size)

            vm.play("e6", "e7"); advanceUntilIdle()
            vm.play("b3", "c1"); advanceUntilIdle()
            vm.play("h6", "c1"); advanceUntilIdle()

            assertEquals(PuzzlePlayStatus.SOLVED, vm.activePuzzle.value!!.status)
            assertEquals(1, ratedAttempts().size)
            assertEquals(1, repository.statsFlow.first().solvedCount)
        }

    @Test
    fun `a hint shows the piece, then the target square`() = runTest(dispatcher) {
        val (vm, _) = newViewModel()

        vm.requestHint()
        var state = vm.activePuzzle.value!!
        assertTrue(state.usedHint)
        assertEquals(sq("e6"), state.hintSourceSquare)
        assertNull(state.hintTargetSquare)

        vm.requestHint()
        state = vm.activePuzzle.value!!
        assertEquals(sq("e7"), state.hintTargetSquare)
    }

    @Test
    fun `a hint is ignored while the opponent's reply is pending`() = runTest(dispatcher) {
        val (vm, _) = newViewModel()

        vm.play("e6", "e7")
        assertEquals(PuzzlePlayStatus.GOOD_MOVE, vm.activePuzzle.value!!.status)
        vm.requestHint()

        val state = vm.activePuzzle.value!!
        assertFalse(state.usedHint)
        assertNull(state.hintSourceSquare)
        advanceUntilIdle()
        assertEquals(PuzzlePlayStatus.PLAYER_TURN, vm.activePuzzle.value!!.status)
    }

    @Test
    fun `revealing the solution plays it out and records a miss`() = runTest(dispatcher) {
        val (vm, repository) = newViewModel()

        vm.revealSolution()
        advanceUntilIdle()

        val state = vm.activePuzzle.value!!
        assertEquals(PuzzlePlayStatus.SOLUTION_REVEALED, state.status)
        assertEquals(6, state.moveHistorySan.size)
        assertTrue(state.lastRatingDelta!! < 0)
        assertEquals(0, repository.statsFlow.first().solvedCount)
        assertFalse(ratedAttempts().single().solvedCleanly)
    }

    @Test
    fun `a finished puzzle can be explored freely, for both sides, and put back`() = runTest(dispatcher) {
        val (vm, _) = newViewModel()
        vm.revealSolution(); advanceUntilIdle()
        val solution = vm.activePuzzle.value!!.moveHistorySan
        assertFalse(vm.activePuzzle.value!!.isExploring)

        // Branch off right after the setup move with a different White move...
        vm.jumpToPly(1)
        assertTrue(vm.activePuzzle.value!!.isInteractive)
        vm.play("h2", "g3")
        var state = vm.activePuzzle.value!!
        assertTrue(state.isExploring)
        assertEquals(listOf("Bxg3", "hxg3"), state.moveHistorySan)
        assertEquals(PieceColor.BLACK, state.movableColor)

        // ...and answer it for Black.
        vm.play("b2", "b1")
        state = vm.activePuzzle.value!!
        assertEquals(listOf("Bxg3", "hxg3", "Qb1+"), state.moveHistorySan)
        assertEquals(3, state.viewPlyIndex)
        advanceUntilIdle()
        assertEquals("exploring is not rated", 1, ratedAttempts().size)

        vm.returnToSolutionLine()
        state = vm.activePuzzle.value!!
        assertFalse(state.isExploring)
        assertEquals(solution, state.moveHistorySan)
        assertEquals(state.boardHistory.lastIndex, state.viewPlyIndex)
    }

    @Test
    fun `a puzzle from the recent list replays on the Play screen without being rated again`() =
        runTest(dispatcher) {
            val (vm, repository) = newViewModel()
            vm.play("e6", "e7"); advanceUntilIdle()
            vm.play("b3", "c1"); advanceUntilIdle()
            vm.play("h6", "c1"); advanceUntilIdle()
            vm.selectDestination(AppDestination.DASHBOARD)

            vm.playPuzzle("00008"); advanceUntilIdle()

            val state = vm.activePuzzle.value!!
            assertEquals(AppDestination.PLAY, vm.selectedDestination.value)
            assertEquals("00008", state.puzzle.id)
            assertEquals(PuzzlePlayStatus.PLAYER_TURN, state.status)
            assertTrue(state.hasRecordedRating)
            vm.play("h2", "g3"); advanceUntilIdle()
            assertEquals("the miss on a replay is not rated", 1, ratedAttempts().size)
            assertEquals(1, repository.statsFlow.first().solvedCount)
        }

    @Test
    fun `my level serves puzzles around the user's rating`() = runTest(dispatcher) {
        val (vm, _) = newViewModel(
            SamplePuzzles.withRating("EASY", 1000),
            SamplePuzzles.withRating("NEAR", 1600),
            SamplePuzzles.withRating("HARD", 2600)
        )

        vm.applyFilters(RatingFilter.NO_MIN, RatingFilter.NO_MAX, emptySet(), jumpToPlay = true, matchMyRating = true)
        advanceUntilIdle()

        // The starting rating is 1500, so the window is 1300-1700.
        assertEquals("NEAR", vm.activePuzzle.value!!.puzzle.id)
    }

    @Test
    fun `the catalog is known at once, and theme counts not yet built are built in the background`() =
        runTest(dispatcher) {
            val (vm, _) = newViewModel(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.themeCounts.collect {} }
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.themeCountsLoading.collect {} }
            advanceUntilIdle()

            assertEquals(true, vm.hasCatalog.value)
            assertFalse(vm.themeCountsLoading.value)
            val counts = vm.themeCounts.value.associate { it.theme to it.unsolvedCount }
            assertEquals(1, counts["fork"])
            assertEquals(1, counts["crushing"])
        }

    @Test
    fun `theme counts are not rebuilt while a download runs, which would slow the import`() =
        runTest(dispatcher) {
            // Still downloading the archive: the import has not begun, but it is about to.
            downloads.progress.value = DownloadProgress(isRunning = true)
            val (vm, _) = newViewModel(SamplePuzzles.MATE_ROW, SamplePuzzles.FORK_ROW)
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.themeCounts.collect {} }
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.themeCountsLoading.collect {} }
            advanceUntilIdle()

            assertFalse(db.puzzleDao().themeCountsReady())
            assertFalse("nothing to wait for on Topics during a download", vm.themeCountsLoading.value)
            assertEquals(emptyList<ThemeCount>(), vm.themeCounts.value)

            // The download stopped part-way: now the counts are rebuilt.
            downloads.progress.value = DownloadProgress()
            advanceUntilIdle()

            assertTrue(db.puzzleDao().themeCountsReady())
            assertEquals(1, vm.themeCounts.value.single { it.theme == "fork" }.unsolvedCount)
        }

    @Test
    fun `an empty catalog is reported as empty, not as unknown`() = runTest(dispatcher) {
        val (vm, _) = newViewModel(*emptyArray<String>())
        assertEquals(false, vm.hasCatalog.value)
        assertNull(vm.activePuzzle.value)
    }

    @Test
    fun `history navigation stays within the played moves`() = runTest(dispatcher) {
        val (vm, _) = newViewModel()

        vm.stepHistoryBack()
        assertEquals(0, vm.activePuzzle.value!!.viewPlyIndex)
        assertFalse(vm.activePuzzle.value!!.isInteractive)
        vm.stepHistoryBack()
        assertEquals(0, vm.activePuzzle.value!!.viewPlyIndex)
        vm.jumpToPly(99)
        assertEquals(1, vm.activePuzzle.value!!.viewPlyIndex)
        assertTrue(vm.activePuzzle.value!!.isInteractive)
    }

    @Test
    fun `filters with no match show the empty state`() = runTest(dispatcher) {
        val (vm, _) = newViewModel()

        vm.applyFilters(minRating = 2500, maxRating = 3000, themes = emptySet(), jumpToPlay = true)
        advanceUntilIdle()

        assertTrue(vm.noMatchingPuzzles.value)
        assertNull(vm.activePuzzle.value)
    }

    @Test
    fun `the draft count follows the selection being edited`() = runTest(dispatcher) {
        val (vm, _) = newViewModel(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.draftMatchingCount.collect {} }

        vm.updateDraftFilter(1300, 1600, emptySet())
        advanceUntilIdle()
        assertEquals(2, vm.draftMatchingCount.value)

        vm.updateDraftFilter(RatingFilter.NO_MIN, RatingFilter.NO_MAX, setOf("fork"))
        advanceTimeBy(50) // still debouncing
        assertEquals(2, vm.draftMatchingCount.value)
        advanceUntilIdle()
        assertEquals(1, vm.draftMatchingCount.value)
    }

    @Test
    fun `the full range reaches puzzles outside the old 400-3000 limits`() = runTest(dispatcher) {
        val (vm, _) = newViewModel(
            SamplePuzzles.MATE_ROW,
            SamplePuzzles.withRating("LOW", 399),
            SamplePuzzles.withRating("TOP", 3330)
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.ratingBounds.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.draftMatchingCount.collect {} }

        vm.updateDraftFilter(RatingFilter.NO_MIN, RatingFilter.NO_MAX, emptySet())
        advanceUntilIdle()
        assertEquals(RatingBounds(350, 3350), vm.ratingBounds.value)
        assertEquals(3, vm.draftMatchingCount.value)

        // "2200+" includes the hardest puzzle.
        vm.applyFilters(2200, RatingFilter.NO_MAX, emptySet(), jumpToPlay = true)
        advanceUntilIdle()
        assertEquals("TOP", vm.activePuzzle.value!!.puzzle.id)

        vm.resetFiltersAndPlay()
        advanceUntilIdle()
        assertFalse(vm.noMatchingPuzzles.value)
    }

    @Test
    fun `download requests go to the download controller`() = runTest(dispatcher) {
        val (vm, _) = newViewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.downloadProgress.collect {} }

        vm.startDownload(replaceExisting = true)
        vm.stopDownload()
        downloads.progress.value = DownloadProgress(isRunning = true, puzzlesImported = 7)
        advanceUntilIdle()

        assertEquals(listOf("start refresh=true", "stop"), downloads.calls)
        assertEquals(7, vm.downloadProgress.value.puzzlesImported)
        assertNotNull(vm.activePuzzle.value)
    }

    @Test
    fun `catalog counts are re-read every few seconds while the archive is imported`() = runTest(dispatcher) {
        val (vm, _) = newViewModel()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.stats.collect {} }
        advanceUntilIdle()
        assertEquals(1, vm.stats.value.totalCount)

        downloads.progress.value = DownloadProgress(isRunning = true, isImporting = true)
        runCurrent()
        val (puzzle, themes) = SamplePuzzles.parse(SamplePuzzles.ENDGAME_ROW)
        db.puzzleDao().insertBatchWithThemes(listOf(puzzle), themes)

        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals("not re-read after every batch", 1, vm.stats.value.totalCount)

        advanceTimeBy(MainViewModel.IMPORT_REFRESH_MS)
        runCurrent()
        assertEquals(2, vm.stats.value.totalCount)

        // Back to following the catalog live once the import ends; this also stops the polling.
        downloads.progress.value = DownloadProgress()
        advanceUntilIdle()
        assertEquals(2, vm.stats.value.totalCount)
    }

    @Test
    fun `a puzzle opened from the Dashboard is not replaced by a slower load started before it`() =
        runTest(dispatcher) {
            val (vm, _) = newViewModel(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)

            // Only 0000D is rated 1500-1600, so the load could only ever pick it.
            vm.loadNextPuzzle(overrideMin = 1500, overrideMax = 1600)
            vm.playPuzzle("0008Q")
            advanceUntilIdle()

            assertEquals("0008Q", vm.activePuzzle.value!!.puzzle.id)
            assertFalse(vm.isLoadingPuzzle.value)
        }

    @Test
    fun `a newer load wins over an older one and clears the loading flag once`() = runTest(dispatcher) {
        val (vm, _) = newViewModel(SamplePuzzles.MATE_ROW, SamplePuzzles.ENDGAME_ROW, SamplePuzzles.FORK_ROW)

        vm.loadNextPuzzle(overrideMin = 1500, overrideMax = 1600)
        vm.loadNextPuzzle(overrideMin = 1300, overrideMax = 1400)
        assertTrue(vm.isLoadingPuzzle.value)
        advanceUntilIdle()

        assertEquals("0008Q", vm.activePuzzle.value!!.puzzle.id)
        assertFalse(vm.isLoadingPuzzle.value)
    }

    @Test
    fun `an unplayable puzzle is skipped and never offered again`() = runTest(dispatcher) {
        // A rank one square short: the FEN does not parse.
        val broken = SamplePuzzles.ENDGAME_ROW.replaceFirst("0000D,5rk1/1p3ppp/", "BROKEN,5rk1/1p3pp/")
        val (vm, _) = newViewModel(broken, SamplePuzzles.MATE_ROW)

        assertEquals("00008", vm.activePuzzle.value!!.puzzle.id)
        repeat(5) {
            vm.loadNextPuzzle(); advanceUntilIdle()
            assertEquals("00008", vm.activePuzzle.value!!.puzzle.id)
        }
        assertFalse(vm.noMatchingPuzzles.value)
    }

    @Test
    fun `a filter that only matches unplayable puzzles shows the empty state instead of retrying forever`() =
        runTest(dispatcher) {
            val broken = SamplePuzzles.ENDGAME_ROW.replaceFirst("0000D,5rk1/1p3ppp/", "BROKEN,5rk1/1p3pp/")
            val badMove = SamplePuzzles.FORK_ROW.replaceFirst(",e7f7 f5e5", ",e7e1 f5e5")
            val (vm, _) = newViewModel(broken, badMove)

            assertNull(vm.activePuzzle.value)
            assertTrue(vm.noMatchingPuzzles.value)
            assertFalse(vm.isLoadingPuzzle.value)
        }

    @Test
    fun `a missed puzzle that comes up again is never rated again, even when solved`() = runTest(dispatcher) {
        val (vm, repository) = newViewModel()
        vm.play("h2", "g3"); advanceUntilIdle()
        assertEquals(1, ratedAttempts().size)

        // The only unsolved puzzle, so Next serves it again.
        vm.loadNextPuzzle(); advanceUntilIdle()
        val again = vm.activePuzzle.value!!
        assertEquals("00008", again.puzzle.id)
        assertTrue("shown as already rated", again.hasRecordedRating)
        assertEquals(0, again.mistakes)

        vm.play("e6", "e7"); advanceUntilIdle()
        vm.play("b3", "c1"); advanceUntilIdle()
        vm.play("h6", "c1"); advanceUntilIdle()

        assertEquals(PuzzlePlayStatus.SOLVED, vm.activePuzzle.value!!.status)
        assertNull("no rating change for the solve", vm.activePuzzle.value!!.lastRatingDelta)
        assertEquals(1, ratedAttempts().size)
        assertEquals(1, repository.statsFlow.first().solvedCount)
    }

    @Test
    fun `a revealed puzzle that comes up again is not rated again`() = runTest(dispatcher) {
        val (vm, _) = newViewModel()
        vm.revealSolution(); advanceUntilIdle()
        vm.loadNextPuzzle(); advanceUntilIdle()

        vm.play("h2", "g3"); advanceUntilIdle()
        vm.revealSolution(); advanceUntilIdle()

        assertEquals(1, ratedAttempts().size)
    }

    @Test
    fun `a miss saved before the process died, but never written, is rated on restore`() = runTest(dispatcher) {
        // As left by a process killed between saving the miss and writing it to the history.
        val savedState = SavedStateHandle(
            mapOf("puzzle_id" to "00008", "puzzle_rated" to true, "miss_mistakes" to 2, "miss_hint" to true)
        )
        val (vm, _) = newViewModel(savedState = savedState)

        val miss = ratedAttempts().single()
        assertEquals("00008", miss.puzzleId)
        assertEquals(2, miss.mistakes)
        assertTrue(miss.usedHint)
        assertTrue(vm.activePuzzle.value!!.hasRecordedRating)

        // Restoring again, now that it was written, does not rate it twice.
        newViewModel(*emptyArray<String>(), savedState = savedState)
        assertEquals(1, ratedAttempts().size)
    }

    private class FakeDownloadController : DownloadController {
        override val progress = MutableStateFlow(DownloadProgress())
        val calls = mutableListOf<String>()
        override fun start(isRefresh: Boolean) {
            calls += "start refresh=$isRefresh"
        }

        override fun stop() {
            calls += "stop"
        }
    }
}
