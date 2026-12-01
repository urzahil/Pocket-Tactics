package rocks.urzahil.pockettactics.ui

import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import rocks.urzahil.pockettactics.PocketTacticsApplication
import rocks.urzahil.pockettactics.chess.BoardState
import rocks.urzahil.pockettactics.chess.ChessEngine
import rocks.urzahil.pockettactics.chess.ChessMove
import rocks.urzahil.pockettactics.chess.PieceColor
import rocks.urzahil.pockettactics.chess.PieceType
import rocks.urzahil.pockettactics.chess.Square
import rocks.urzahil.pockettactics.data.BoardStyle
import rocks.urzahil.pockettactics.data.DatabaseStats
import rocks.urzahil.pockettactics.data.DownloadProgress
import rocks.urzahil.pockettactics.data.HistorySummary
import rocks.urzahil.pockettactics.data.PuzzleEntity
import rocks.urzahil.pockettactics.data.PuzzleRepository
import rocks.urzahil.pockettactics.data.RatingBounds
import rocks.urzahil.pockettactics.data.RatingCurve
import rocks.urzahil.pockettactics.data.RatingFilter
import rocks.urzahil.pockettactics.data.RatingHistoryEntity
import rocks.urzahil.pockettactics.data.ThemeCount
import rocks.urzahil.pockettactics.data.ThemeFormatter
import rocks.urzahil.pockettactics.data.ThemePerformanceStats
import rocks.urzahil.pockettactics.data.UserPreferences
import rocks.urzahil.pockettactics.download.DownloadController
import rocks.urzahil.pockettactics.download.WorkManagerDownloadController
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AppDestination {
    PLAY, TOPICS, DASHBOARD, LIBRARY
}

enum class PuzzlePlayStatus {
    OPPONENT_MOVING,
    PLAYER_TURN,
    GOOD_MOVE,
    WRONG_MOVE,
    SOLVED,
    SOLUTION_REVEALED
}

/** The positions and moves of one line of play, e.g. the puzzle's solution as it was played. */
data class PlayedLine(
    val boards: List<BoardState>,
    val sans: List<String>,
    val moves: List<ChessMove>
)

data class ActivePuzzleState(
    val puzzle: PuzzleEntity,
    val playerColor: PieceColor,
    val boardHistory: List<BoardState>,
    val moveHistorySan: List<String>,
    val moveHistoryMoves: List<ChessMove>,
    val viewPlyIndex: Int,
    val expectedMoveIndex: Int,
    val selectedSquare: Square? = null,
    val legalTargetsFromSelected: List<ChessMove> = emptyList(),
    val pendingPromotion: Pair<Square, Square>? = null,
    val hintStage: Int = 0,
    val hintSourceSquare: Square? = null,
    val hintTargetSquare: Square? = null,
    val wrongMoveSquares: Pair<Square, Square>? = null,
    val status: PuzzlePlayStatus = PuzzlePlayStatus.OPPONENT_MOVING,
    val mistakes: Int = 0,
    val usedHint: Boolean = false,
    val hasRecordedRating: Boolean = false,
    val lastRatingDelta: Int? = null,
    val formattedThemes: List<String> = emptyList(),
    /** The solution line as it stood when the puzzle finished; exploring afterwards branches off it. */
    val mainLine: PlayedLine? = null
) {
    val displayedBoard: BoardState
        get() = boardHistory[viewPlyIndex.coerceIn(0, boardHistory.lastIndex)]

    val displayedLastMove: ChessMove?
        get() = if (viewPlyIndex > 0) moveHistoryMoves.getOrNull(viewPlyIndex - 1) else null

    val isViewingLatest: Boolean
        get() = viewPlyIndex == boardHistory.lastIndex

    /** Whether the board takes moves: while solving, at the latest position; once finished, anywhere. */
    val isInteractive: Boolean
        get() = isFinished ||
            isViewingLatest && (status == PuzzlePlayStatus.PLAYER_TURN || status == PuzzlePlayStatus.WRONG_MOVE || status == PuzzlePlayStatus.GOOD_MOVE)

    val isFinished: Boolean
        get() = status == PuzzlePlayStatus.SOLVED || status == PuzzlePlayStatus.SOLUTION_REVEALED

    /** Which side's pieces can be moved: the player's while solving, either side when exploring. */
    val movableColor: PieceColor
        get() = if (isFinished) displayedBoard.activeColor else playerColor

    /** True once moves were tried on the finished puzzle, away from its solution line. */
    val isExploring: Boolean
        get() = isFinished && mainLine != null && moveHistoryMoves != mainLine.moves

    fun withMainLine(): ActivePuzzleState = copy(mainLine = PlayedLine(boardHistory, moveHistorySan, moveHistoryMoves))
}

/** The rating range and themes being edited on the Topics screen, before they are played. */
data class FilterSelection(val minRating: Int, val maxRating: Int, val themes: Set<String>)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class MainViewModel(
    private val repository: PuzzleRepository,
    private val downloadController: DownloadController,
    /** Survives the process being killed in the background, unlike the rest of this state. */
    private val savedState: SavedStateHandle
) : ViewModel() {

    private val _selectedDestination = MutableStateFlow(
        savedState.get<String>(KEY_DESTINATION)
            ?.let { name -> AppDestination.entries.firstOrNull { it.name == name } }
            ?: AppDestination.PLAY
    )
    val selectedDestination: StateFlow<AppDestination> = _selectedDestination.asStateFlow()

    /**
     * True while the downloaded archive is being written to the catalog. Each import batch
     * invalidates every query on the puzzles table, and the counts below read the whole table, so
     * re-running them after every batch made the import slower and slower as the catalog grew.
     */
    private val isImporting: StateFlow<Boolean> = downloadController.progress
        .map { it.isRunning && it.isImporting }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /**
     * True while a download is queued, waiting for a network or running, straight from the
     * worker: the first value is the real state, not a default that reads "not running".
     */
    private val downloadRunning: Flow<Boolean> = downloadController.progress
        .map { it.isRunning }
        .distinctUntilChanged()

    /** Follows this query live, but only re-reads it every [IMPORT_REFRESH_MS] during an import. */
    private fun <T> Flow<T>.polledWhileImporting(): Flow<T> {
        val source = this
        return isImporting.flatMapLatest { importing ->
            if (!importing) {
                source
            } else {
                flow {
                    while (true) {
                        emit(source.first())
                        delay(IMPORT_REFRESH_MS)
                    }
                }
            }
        }
    }

    val stats: StateFlow<DatabaseStats> = repository.statsFlow
        .polledWhileImporting()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DatabaseStats())

    val solvedHistoryCount: StateFlow<Int> = repository.solvedHistoryCountFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val preferences: StateFlow<UserPreferences> = repository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPreferences())

    /** Whether the catalog holds puzzles; null until known, so the onboarding is not flashed. */
    val hasCatalog: StateFlow<Boolean?> = repository.hasCatalogFlow
        .polledWhileImporting()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    // Reads the small precomputed table, which imports leave alone until they finish.
    val themeCounts: StateFlow<List<ThemeCount>> = preferences
        .flatMapLatest { prefs ->
            repository.observeThemeCounts(prefs.effectiveMinRating, prefs.effectiveMaxRating)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /**
     * True while the per-theme counts are being rebuilt, e.g. once after an update. Not during a
     * download: the import rewrites them when it completes.
     */
    val themeCountsLoading: StateFlow<Boolean> = combine(repository.themeCountsReadyFlow, downloadRunning) { ready, running ->
        !ready && !running
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val matchingUnsolvedCount: StateFlow<Int> = preferences
        .flatMapLatest { prefs ->
            repository.observeMatchingUnsolvedCount(
                themes = prefs.selectedThemes,
                minRating = prefs.effectiveMinRating,
                maxRating = prefs.effectiveMaxRating
            ).polledWhileImporting()
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val draftFilter = MutableStateFlow<FilterSelection?>(null)

    /** Unsolved puzzles matching the Topics screen's current, possibly unsaved, selection. */
    val draftMatchingCount: StateFlow<Int> = draftFilter
        .debounce(150L)
        .flatMapLatest { draft ->
            if (draft == null) {
                matchingUnsolvedCount
            } else {
                repository.observeMatchingUnsolvedCount(draft.themes, draft.minRating, draft.maxRating)
                    .polledWhileImporting()
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    /** The rating slider's range, following the lowest and highest rating in the catalog. */
    val ratingBounds: StateFlow<RatingBounds> = repository.ratingBoundsFlow
        .polledWhileImporting()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RatingFilter.FALLBACK_BOUNDS)

    // The Dashboard's queries. MainActivity collects them only while the Dashboard is shown, and
    // WhileSubscribed stops them soon after, so solving on the Play screen does not re-run them.
    val historySummary: StateFlow<HistorySummary> = repository.historySummaryFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HistorySummary())

    val recentHistory: StateFlow<List<RatingHistoryEntity>> = repository.recentHistoryFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val ratingCurve: StateFlow<RatingCurve> = repository.ratingCurveFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), RatingCurve.EMPTY)

    val themePerformance: StateFlow<List<ThemePerformanceStats>> = repository.themePerformanceFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _activePuzzle = MutableStateFlow<ActivePuzzleState?>(null)
    val activePuzzle: StateFlow<ActivePuzzleState?> = _activePuzzle.asStateFlow()

    private val _isLoadingPuzzle = MutableStateFlow(false)
    val isLoadingPuzzle: StateFlow<Boolean> = _isLoadingPuzzle.asStateFlow()

    private val _noMatchingPuzzles = MutableStateFlow(false)
    val noMatchingPuzzles: StateFlow<Boolean> = _noMatchingPuzzles.asStateFlow()

    val downloadProgress: StateFlow<DownloadProgress> = downloadController.progress
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DownloadProgress())

    private val _refreshBannerDismissed = MutableStateFlow(false)
    val showRefreshBanner: StateFlow<Boolean> = combine(
        preferences,
        stats,
        _refreshBannerDismissed,
        downloadProgress
    ) { prefs, dbStats, dismissed, dl ->
        !dismissed && !dl.isRunning && dbStats.totalCount > 0 && prefs.shouldSuggestRefresh()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private var puzzleTransitionJob: Job? = null
    private var wrongFlashJob: Job? = null

    /** The puzzle load in progress, if any; a newer load or a puzzle opened directly cancels it. */
    private var loadJob: Job? = null

    /** Puzzles found unplayable this session, e.g. with a bad FEN; they are not offered again. */
    private val rejectedPuzzleIds = mutableSetOf<String>()

    init {
        viewModelScope.launch {
            repository.reconcileRating()
            restoreSavedPuzzle()
            // Not the stats: counting the whole catalog takes seconds on a cold start.
            repository.hasUnsolvedFlow.polledWhileImporting().collect { hasUnsolved ->
                if (hasUnsolved && _activePuzzle.value == null && !_isLoadingPuzzle.value) {
                    loadNextPuzzle()
                }
            }
        }
        // Brings the per-theme counts up to date while no download is running. The rebuild scans
        // the whole catalog, so a download that starts meanwhile cancels it (collectLatest)
        // rather than competing with it for the disk; the import then writes the counts itself.
        viewModelScope.launch {
            combine(repository.themeCountsReadyFlow, downloadRunning) { ready, running -> !ready && !running }
                .distinctUntilChanged()
                .collectLatest { stale -> if (stale) repository.ensureThemeCounts() }
        }
        // Checks GitHub Releases at most once every 24h for a newer prebuilt catalog (silent offline).
        viewModelScope.launch {
            repository.checkForCatalogUpdate(force = false)
        }
    }

    fun selectDestination(destination: AppDestination) {
        _selectedDestination.value = destination
        savedState[KEY_DESTINATION] = destination.name
        if (destination == AppDestination.LIBRARY) {
            viewModelScope.launch { repository.checkForCatalogUpdate(force = true) }
        }
    }

    /** After the process was killed: starts the puzzle that was on the board over again. */
    private suspend fun restoreSavedPuzzle() {
        val puzzleId = savedState.get<String>(KEY_PUZZLE_ID) ?: return
        val puzzle = repository.getPuzzleById(puzzleId)
        // A solved puzzle was finished; the next one loads as usual. So does one the user asked
        // for meanwhile.
        if (puzzle == null || puzzle.isSolved || _activePuzzle.value != null || loadJob != null) return
        val missed = savedState.get<Boolean>(KEY_PUZZLE_RATED) == true
        if (missed) {
            // The miss was saved here before it was written to the rating history, so the
            // process may have died in between. Rating it again does nothing if it was written.
            repository.recordPuzzleFailedAttempt(
                puzzle = puzzle,
                mistakes = savedState.get<Int>(KEY_MISS_MISTAKES) ?: 1,
                usedHint = savedState.get<Boolean>(KEY_MISS_HINT) == true
            )
        }
        startPuzzle(puzzle, alreadyRated = missed || repository.hasBeenRated(puzzle.id))
    }

    fun dismissRefreshBanner() {
        _refreshBannerDismissed.value = true
    }

    fun setBoardStyle(style: BoardStyle) {
        viewModelScope.launch { repository.setBoardStyle(style) }
    }

    /**
     * With [matchMyRating], puzzles follow the user's rating instead of [minRating]..[maxRating],
     * which are kept for when it is turned off again.
     */
    fun applyFilters(
        minRating: Int,
        maxRating: Int,
        themes: Set<String>,
        jumpToPlay: Boolean = false,
        matchMyRating: Boolean = false
    ) {
        viewModelScope.launch {
            repository.setFilters(minRating, maxRating, themes, matchMyRating)
            if (jumpToPlay) {
                selectDestination(AppDestination.PLAY)
                val rating = repository.preferencesFlow.first().userRating
                loadNextPuzzle(
                    overrideMin = if (matchMyRating) RatingFilter.matchMin(rating) else minRating,
                    overrideMax = if (matchMyRating) RatingFilter.matchMax(rating) else maxRating,
                    overrideThemes = themes
                )
            }
        }
    }

    fun setHideThemesUntilSolved(enabled: Boolean) {
        viewModelScope.launch { repository.setHideThemesUntilSolved(enabled) }
    }

    fun setMoveSounds(enabled: Boolean) {
        viewModelScope.launch { repository.setMoveSounds(enabled) }
    }

    fun setHaptics(enabled: Boolean) {
        viewModelScope.launch { repository.setHaptics(enabled) }
    }

    fun resetFiltersAndPlay() {
        applyFilters(
            minRating = RatingFilter.NO_MIN,
            maxRating = RatingFilter.NO_MAX,
            themes = emptySet(),
            jumpToPlay = true
        )
    }

    fun updateDraftFilter(minRating: Int, maxRating: Int, themes: Set<String>) {
        draftFilter.value = FilterSelection(minRating, maxRating, themes)
    }

    /** Starts the archive download in the background; [replaceExisting] marks a refresh. */
    fun startDownload(replaceExisting: Boolean) {
        downloadController.start(isRefresh = replaceExisting)
    }

    fun stopDownload() {
        downloadController.stop()
    }

    fun loadNextPuzzle(
        overrideMin: Int? = null,
        overrideMax: Int? = null,
        overrideThemes: Set<String>? = null
    ) {
        puzzleTransitionJob?.cancel()
        wrongFlashJob?.cancel()

        val prefs = preferences.value
        val minR = overrideMin ?: prefs.effectiveMinRating
        val maxR = overrideMax ?: prefs.effectiveMaxRating
        val themes = overrideThemes ?: prefs.selectedThemes
        val excludeId = _activePuzzle.value?.puzzle?.id.orEmpty()

        launchPuzzleLoad {
            repeat(MAX_LOAD_ATTEMPTS) {
                val next = repository.getNextUnsolvedPuzzle(
                    themes = themes,
                    minRating = minR,
                    maxRating = maxR,
                    excludeId = excludeId,
                    skipIds = rejectedPuzzleIds.toSet()
                )
                if (next == null) {
                    showNoMatchingPuzzles()
                    return@launchPuzzleLoad
                }
                _noMatchingPuzzles.value = false
                // A puzzle missed before can come up again, but it is not rated again.
                if (startPuzzle(next, alreadyRated = repository.hasBeenRated(next.id))) return@launchPuzzleLoad
            }
            // Only unplayable puzzles came up: let the user change the filters rather than spin.
            showNoMatchingPuzzles()
        }
    }

    private fun showNoMatchingPuzzles() {
        _noMatchingPuzzles.value = true
        _activePuzzle.value = null
    }

    /**
     * Runs [load] as the only puzzle load. Starting another, or opening a puzzle directly,
     * cancels it, so an older, slower load can never replace the puzzle asked for last.
     */
    private fun launchPuzzleLoad(load: suspend () -> Unit) {
        loadJob?.cancel()
        _isLoadingPuzzle.value = true
        // Started only once stored in loadJob, which its own finally block compares against.
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                load()
            } finally {
                // A load that replaced this one owns the flag now.
                if (loadJob === coroutineContext[Job]) {
                    loadJob = null
                    _isLoadingPuzzle.value = false
                }
            }
        }
        loadJob = job
        job.start()
    }

    fun retryCurrentPuzzle() {
        val current = _activePuzzle.value ?: return
        loadJob?.cancel()
        startPuzzle(current.puzzle, alreadyRated = current.hasRecordedRating)
    }

    /**
     * As on Lichess, a puzzle is missed from the first mistake or hint, and the miss is rated
     * right then. Rating it only on Next or Retry let closing the app, or the system killing it,
     * dodge the loss. Solving it afterwards marks it solved without rating it again.
     */
    private fun rateMissOnce(state: ActivePuzzleState, mistakes: Int, usedHint: Boolean) {
        if (state.hasRecordedRating) return
        val puzzleId = state.puzzle.id
        _activePuzzle.update { if (it?.puzzle?.id == puzzleId) it.copy(hasRecordedRating = true) else it }
        // Enough to rate the miss after a restore, should the process die before it is written.
        savedState[KEY_MISS_MISTAKES] = mistakes
        savedState[KEY_MISS_HINT] = usedHint
        savedState[KEY_PUZZLE_RATED] = true
        viewModelScope.launch {
            val (_, delta) = repository.recordPuzzleFailedAttempt(
                puzzle = state.puzzle,
                mistakes = mistakes,
                usedHint = usedHint
            ) ?: return@launch
            _activePuzzle.update { curr ->
                if (curr?.puzzle?.id == puzzleId) curr.copy(lastRatingDelta = delta) else curr
            }
        }
    }

    /**
     * Puts [puzzle] on the board. Returns false, changing nothing, if it cannot be played; it is
     * then remembered as rejected and not offered again this session.
     */
    private fun startPuzzle(puzzle: PuzzleEntity, alreadyRated: Boolean): Boolean {
        val moves = puzzle.moveList()
        val initialBoard = try {
            ChessEngine.parseFen(puzzle.fen)
        } catch (_: IllegalArgumentException) {
            null
        }
        val setupMove = if (initialBoard != null && moves.size >= 2) {
            ChessEngine.parseUciMove(initialBoard, moves[0])
        } else {
            null
        }
        val problem = when {
            moves.size < 2 -> "fewer than two moves"
            initialBoard == null -> "invalid FEN"
            setupMove == null -> "illegal opening move ${moves[0]}"
            ChessEngine.parseUciMove(ChessEngine.applyMove(initialBoard, setupMove), moves[1]) == null ->
                "illegal first reply ${moves[1]}"
            else -> null
        }
        if (problem != null) {
            rejectedPuzzleIds += puzzle.id
            Log.w(TAG, "Skipping puzzle ${puzzle.id}: $problem")
            return false
        }
        checkNotNull(initialBoard)
        checkNotNull(setupMove)

        puzzleTransitionJob?.cancel()
        wrongFlashJob?.cancel()

        val playerColor = puzzle.playerColor()
        val sortedThemes = ThemeFormatter.sortThemesForDisplay(puzzle.themeList())
            .map { ThemeFormatter.format(it) }
            .filter { it.isNotEmpty() }

        savedState[KEY_PUZZLE_ID] = puzzle.id
        savedState[KEY_PUZZLE_RATED] = alreadyRated
        _activePuzzle.value = ActivePuzzleState(
            puzzle = puzzle,
            playerColor = playerColor,
            boardHistory = listOf(initialBoard),
            moveHistorySan = emptyList(),
            moveHistoryMoves = emptyList(),
            viewPlyIndex = 0,
            expectedMoveIndex = 0,
            hasRecordedRating = alreadyRated,
            status = PuzzlePlayStatus.OPPONENT_MOVING,
            formattedThemes = sortedThemes
        )

        puzzleTransitionJob = viewModelScope.launch {
            delay(320L)
            val san = ChessEngine.toSan(initialBoard, setupMove)
            val boardAfterSetup = ChessEngine.applyMove(initialBoard, setupMove)
            _activePuzzle.update { current ->
                if (current == null || current.puzzle.id != puzzle.id) return@update current
                current.copy(
                    boardHistory = listOf(initialBoard, boardAfterSetup),
                    moveHistorySan = listOf(san),
                    moveHistoryMoves = listOf(setupMove),
                    viewPlyIndex = 1,
                    expectedMoveIndex = 1,
                    status = PuzzlePlayStatus.PLAYER_TURN
                )
            }
        }
        return true
    }

    fun onSquareTapped(square: Square) {
        val state = _activePuzzle.value ?: return
        if (!state.isInteractive || state.pendingPromotion != null) return

        val board = state.displayedBoard
        val selected = state.selectedSquare

        if (selected != null) {
            if (selected == square) {
                _activePuzzle.update {
                    it?.copy(selectedSquare = null, legalTargetsFromSelected = emptyList())
                }
                return
            }

            val matchingMoves = state.legalTargetsFromSelected.filter { it.to == square }
            if (matchingMoves.isNotEmpty()) {
                if (matchingMoves.size > 1 && matchingMoves.any { it.promotion != null }) {
                    _activePuzzle.update {
                        it?.copy(pendingPromotion = selected to square)
                    }
                } else {
                    playMove(matchingMoves.first())
                }
                return
            }
        }

        val piece = board.pieceAt(square)
        if (piece != null && piece.color == board.activeColor && piece.color == state.movableColor) {
            val legal = ChessEngine.legalMovesFrom(board, square)
            _activePuzzle.update {
                it?.copy(
                    selectedSquare = square,
                    legalTargetsFromSelected = legal
                )
            }
        } else {
            _activePuzzle.update {
                it?.copy(selectedSquare = null, legalTargetsFromSelected = emptyList())
            }
        }
    }

    fun onPieceDragged(from: Square, to: Square) {
        val state = _activePuzzle.value ?: return
        if (!state.isInteractive || state.pendingPromotion != null) return
        if (from == to) return

        val board = state.displayedBoard
        val piece = board.pieceAt(from) ?: return
        if (piece.color != board.activeColor || piece.color != state.movableColor) return

        val matchingMoves = ChessEngine.legalMovesFrom(board, from).filter { it.to == to }
        if (matchingMoves.isEmpty()) {
            _activePuzzle.update {
                it?.copy(selectedSquare = null, legalTargetsFromSelected = emptyList())
            }
            return
        }

        if (matchingMoves.size > 1 && matchingMoves.any { it.promotion != null }) {
            _activePuzzle.update {
                it?.copy(
                    selectedSquare = from,
                    legalTargetsFromSelected = matchingMoves,
                    pendingPromotion = from to to
                )
            }
        } else {
            playMove(matchingMoves.first())
        }
    }

    /** A move on the board: an attempt at the solution, or a free move once the puzzle is over. */
    private fun playMove(move: ChessMove) {
        if (_activePuzzle.value?.isFinished == true) exploreMove(move) else attemptPlayerMove(move)
    }

    /**
     * After the puzzle: plays [move] from the position on screen, for either side, without any
     * rating. Moves after that position are dropped, so trying a sideline branches off there.
     */
    private fun exploreMove(move: ChessMove) {
        _activePuzzle.update { state ->
            if (state == null || !state.isFinished) return@update state
            val ply = state.viewPlyIndex.coerceIn(0, state.boardHistory.lastIndex)
            val from = state.boardHistory[ply]
            val after = ChessEngine.applyMove(from, move)
            state.copy(
                boardHistory = state.boardHistory.take(ply + 1) + after,
                moveHistorySan = state.moveHistorySan.take(ply) + ChessEngine.toSan(from, move),
                moveHistoryMoves = state.moveHistoryMoves.take(ply) + move,
                viewPlyIndex = ply + 1,
                selectedSquare = null,
                legalTargetsFromSelected = emptyList(),
                pendingPromotion = null
            )
        }
    }

    /** Puts the solution line back after exploring, showing its final position. */
    fun returnToSolutionLine() {
        _activePuzzle.update { state ->
            val line = state?.mainLine ?: return@update state
            state.copy(
                boardHistory = line.boards,
                moveHistorySan = line.sans,
                moveHistoryMoves = line.moves,
                viewPlyIndex = line.boards.lastIndex,
                selectedSquare = null,
                legalTargetsFromSelected = emptyList(),
                pendingPromotion = null
            )
        }
    }

    /** Opens [puzzleId] on the Play screen, e.g. from the Dashboard. A replay is not rated again. */
    fun playPuzzle(puzzleId: String) {
        launchPuzzleLoad {
            val puzzle = repository.getPuzzleById(puzzleId) ?: return@launchPuzzleLoad
            _noMatchingPuzzles.value = false
            selectDestination(AppDestination.PLAY)
            startPuzzle(puzzle, alreadyRated = true)
        }
    }

    fun onPromotionSelected(pieceType: PieceType) {
        val state = _activePuzzle.value ?: return
        val (from, to) = state.pendingPromotion ?: return
        val board = state.displayedBoard
        val move = ChessEngine.legalMovesFrom(board, from)
            .firstOrNull { it.to == to && it.promotion == pieceType }

        _activePuzzle.update {
            it?.copy(pendingPromotion = null, selectedSquare = null, legalTargetsFromSelected = emptyList())
        }

        if (move != null) {
            playMove(move)
        }
    }

    fun dismissPromotionPicker() {
        _activePuzzle.update { it?.copy(pendingPromotion = null) }
    }

    private fun attemptPlayerMove(move: ChessMove) {
        val state = _activePuzzle.value ?: return
        val moves = state.puzzle.moveList()
        val expectedUci = moves.getOrNull(state.expectedMoveIndex) ?: return
        val currentBoard = state.displayedBoard

        val expectedMove = ChessEngine.parseUciMove(currentBoard, expectedUci)
        val boardAfter = ChessEngine.applyMove(currentBoard, move)
        val isExactMatch = expectedMove != null && move == expectedMove
        val isImmediateMate = ChessEngine.isCheckmate(boardAfter)

        if (isExactMatch || isImmediateMate) {
            val san = ChessEngine.toSan(currentBoard, move)
            val newHistory = state.boardHistory + boardAfter
            val newSans = state.moveHistorySan + san
            val newMoves = state.moveHistoryMoves + move
            val nextIdx = state.expectedMoveIndex + 1
            val puzzleCompleted = isImmediateMate || nextIdx >= moves.size

            if (puzzleCompleted) {
                _activePuzzle.update {
                    it?.copy(
                        boardHistory = newHistory,
                        moveHistorySan = newSans,
                        moveHistoryMoves = newMoves,
                        viewPlyIndex = newHistory.lastIndex,
                        expectedMoveIndex = nextIdx,
                        selectedSquare = null,
                        legalTargetsFromSelected = emptyList(),
                        hintStage = 0,
                        hintSourceSquare = null,
                        hintTargetSquare = null,
                        wrongMoveSquares = null,
                        hasRecordedRating = true,
                        status = PuzzlePlayStatus.SOLVED
                    )?.withMainLine()
                }
                viewModelScope.launch {
                    val result = repository.recordPuzzleSolved(
                        puzzle = state.puzzle,
                        mistakes = state.mistakes,
                        usedHint = state.usedHint,
                        alreadyRated = state.hasRecordedRating
                    )
                    if (result != null) {
                        _activePuzzle.update { curr ->
                            if (curr?.puzzle?.id == state.puzzle.id) {
                                curr.copy(lastRatingDelta = result.second)
                            } else curr
                        }
                    }
                }
            } else {
                _activePuzzle.update {
                    it?.copy(
                        boardHistory = newHistory,
                        moveHistorySan = newSans,
                        moveHistoryMoves = newMoves,
                        viewPlyIndex = newHistory.lastIndex,
                        expectedMoveIndex = nextIdx,
                        selectedSquare = null,
                        legalTargetsFromSelected = emptyList(),
                        hintStage = 0,
                        hintSourceSquare = null,
                        hintTargetSquare = null,
                        wrongMoveSquares = null,
                        status = PuzzlePlayStatus.GOOD_MOVE
                    )
                }

                val puzzleId = state.puzzle.id
                puzzleTransitionJob = viewModelScope.launch {
                    delay(380L)
                    val latest = _activePuzzle.value ?: return@launch
                    if (latest.puzzle.id != puzzleId) return@launch
                    val replyUci = moves.getOrNull(nextIdx) ?: return@launch
                    val replyMove = ChessEngine.parseUciMove(boardAfter, replyUci)
                    if (replyMove == null) {
                        _activePuzzle.update {
                            it?.copy(status = PuzzlePlayStatus.SOLVED, hasRecordedRating = true)?.withMainLine()
                        }
                        val result = repository.recordPuzzleSolved(
                            puzzle = state.puzzle,
                            mistakes = latest.mistakes,
                            usedHint = latest.usedHint,
                            alreadyRated = latest.hasRecordedRating
                        )
                        if (result != null) {
                            _activePuzzle.update { curr ->
                                if (curr?.puzzle?.id == puzzleId) curr.copy(lastRatingDelta = result.second) else curr
                            }
                        }
                        return@launch
                    }
                    val replySan = ChessEngine.toSan(boardAfter, replyMove)
                    val boardAfterReply = ChessEngine.applyMove(boardAfter, replyMove)
                    val updatedHistory = latest.boardHistory + boardAfterReply
                    _activePuzzle.update {
                        it?.copy(
                            boardHistory = updatedHistory,
                            moveHistorySan = it.moveHistorySan + replySan,
                            moveHistoryMoves = it.moveHistoryMoves + replyMove,
                            viewPlyIndex = updatedHistory.lastIndex,
                            expectedMoveIndex = nextIdx + 1,
                            status = PuzzlePlayStatus.PLAYER_TURN
                        )
                    }
                }
            }
        } else {
            wrongFlashJob?.cancel()
            _activePuzzle.update {
                it?.copy(
                    selectedSquare = null,
                    legalTargetsFromSelected = emptyList(),
                    wrongMoveSquares = move.from to move.to,
                    mistakes = it.mistakes + 1,
                    status = PuzzlePlayStatus.WRONG_MOVE
                )
            }
            rateMissOnce(state, mistakes = state.mistakes + 1, usedHint = state.usedHint)
            wrongFlashJob = viewModelScope.launch {
                delay(700L)
                _activePuzzle.update { it?.copy(wrongMoveSquares = null) }
            }
        }
    }

    fun requestHint() {
        val state = _activePuzzle.value ?: return
        if (!state.isInteractive || state.isFinished) return
        // Between a correct move and the opponent's reply the next expected move is the
        // opponent's; hinting then would reveal their reply and still count as a used hint.
        if (state.displayedBoard.activeColor != state.playerColor) return
        val expectedUci = state.puzzle.moveList().getOrNull(state.expectedMoveIndex) ?: return
        val expectedMove = ChessEngine.parseUciMove(state.displayedBoard, expectedUci) ?: return

        val nextStage = (state.hintStage + 1).coerceAtMost(2)
        _activePuzzle.update {
            it?.copy(
                usedHint = true,
                hintStage = nextStage,
                hintSourceSquare = expectedMove.from,
                hintTargetSquare = if (nextStage >= 2) expectedMove.to else null,
                selectedSquare = expectedMove.from,
                legalTargetsFromSelected = ChessEngine.legalMovesFrom(it.displayedBoard, expectedMove.from)
            )
        }
        rateMissOnce(state, mistakes = state.mistakes, usedHint = true)
    }

    fun revealSolution() {
        val state = _activePuzzle.value ?: return
        if (state.isFinished) return
        puzzleTransitionJob?.cancel()

        val moves = state.puzzle.moveList()
        val history = state.boardHistory.toMutableList()
        val sans = state.moveHistorySan.toMutableList()
        val playedMoves = state.moveHistoryMoves.toMutableList()

        var board = history.last()
        var idx = state.expectedMoveIndex
        while (idx < moves.size) {
            val move = ChessEngine.parseUciMove(board, moves[idx]) ?: break
            sans.add(ChessEngine.toSan(board, move))
            playedMoves.add(move)
            board = ChessEngine.applyMove(board, move)
            history.add(board)
            idx++
        }

        val currentPly = state.viewPlyIndex.coerceIn(0, history.lastIndex)
        _activePuzzle.update {
            it?.copy(
                boardHistory = history,
                moveHistorySan = sans,
                moveHistoryMoves = playedMoves,
                viewPlyIndex = currentPly,
                expectedMoveIndex = idx,
                selectedSquare = null,
                legalTargetsFromSelected = emptyList(),
                pendingPromotion = null,
                hintStage = 0,
                hintSourceSquare = null,
                hintTargetSquare = null,
                wrongMoveSquares = null,
                usedHint = true,
                hasRecordedRating = true,
                status = PuzzlePlayStatus.SOLUTION_REVEALED
            )?.withMainLine()
        }

        rateMissOnce(state, mistakes = state.mistakes + 1, usedHint = true)
    }

    fun stepHistoryBack() {
        _activePuzzle.update { state ->
            if (state == null || state.viewPlyIndex <= 0) return@update state
            state.copy(
                viewPlyIndex = state.viewPlyIndex - 1,
                selectedSquare = null,
                legalTargetsFromSelected = emptyList()
            )
        }
    }

    fun stepHistoryForward() {
        _activePuzzle.update { state ->
            if (state == null || state.viewPlyIndex >= state.boardHistory.lastIndex) return@update state
            state.copy(
                viewPlyIndex = state.viewPlyIndex + 1,
                selectedSquare = null,
                legalTargetsFromSelected = emptyList()
            )
        }
    }

    fun jumpToPly(plyIndex: Int) {
        _activePuzzle.update { state ->
            if (state == null) return@update null
            state.copy(
                viewPlyIndex = plyIndex.coerceIn(0, state.boardHistory.lastIndex),
                selectedSquare = null,
                legalTargetsFromSelected = emptyList()
            )
        }
    }

    companion object {
        /** How often catalog counts are re-read while an import is writing to the catalog. */
        const val IMPORT_REFRESH_MS = 15_000L

        private const val KEY_DESTINATION = "destination"
        private const val KEY_PUZZLE_ID = "puzzle_id"
        /** True once the puzzle on the board was rated, or missed with the rating not yet written. */
        private const val KEY_PUZZLE_RATED = "puzzle_rated"
        private const val KEY_MISS_MISTAKES = "miss_mistakes"
        private const val KEY_MISS_HINT = "miss_hint"

        /** Unplayable puzzles one load skips before it gives up and shows the empty state. */
        private const val MAX_LOAD_ATTEMPTS = 10

        private const val TAG = "MainViewModel"

        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as PocketTacticsApplication
                MainViewModel(app.repository, WorkManagerDownloadController(app), createSavedStateHandle())
            }
        }
    }
}
