package rocks.urzahil.pockettactics.ui

import androidx.lifecycle.ViewModel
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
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
    val formattedThemes: List<String> = emptyList()
) {
    val displayedBoard: BoardState
        get() = boardHistory[viewPlyIndex.coerceIn(0, boardHistory.lastIndex)]

    val displayedLastMove: ChessMove?
        get() = if (viewPlyIndex > 0) moveHistoryMoves.getOrNull(viewPlyIndex - 1) else null

    val isViewingLatest: Boolean
        get() = viewPlyIndex == boardHistory.lastIndex

    val isInteractive: Boolean
        get() = isViewingLatest && (status == PuzzlePlayStatus.PLAYER_TURN || status == PuzzlePlayStatus.WRONG_MOVE || status == PuzzlePlayStatus.GOOD_MOVE)

    val isFinished: Boolean
        get() = status == PuzzlePlayStatus.SOLVED || status == PuzzlePlayStatus.SOLUTION_REVEALED
}

/** The rating range and themes being edited on the Topics screen, before they are played. */
data class FilterSelection(val minRating: Int, val maxRating: Int, val themes: Set<String>)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class MainViewModel(
    private val repository: PuzzleRepository,
    private val downloadController: DownloadController
) : ViewModel() {

    private val _selectedDestination = MutableStateFlow(AppDestination.PLAY)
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

    /** Follows this query live, but keeps its last value during an import. */
    private fun <T> Flow<T>.frozenWhileImporting(): Flow<T> {
        val source = this
        return isImporting.flatMapLatest { importing -> if (importing) emptyFlow() else source }
    }

    val stats: StateFlow<DatabaseStats> = repository.statsFlow
        .polledWhileImporting()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DatabaseStats())

    val solvedHistoryCount: StateFlow<Int> = repository.solvedHistoryCountFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val preferences: StateFlow<UserPreferences> = repository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPreferences())

    val themeCounts: StateFlow<List<ThemeCount>> = preferences
        .flatMapLatest { prefs ->
            // A join over every theme of every puzzle: too slow to re-read even every few seconds.
            repository.observeThemeCounts(prefs.minRating, prefs.maxRating).frozenWhileImporting()
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val matchingUnsolvedCount: StateFlow<Int> = preferences
        .flatMapLatest { prefs ->
            repository.observeMatchingUnsolvedCount(
                themes = prefs.selectedThemes,
                minRating = prefs.minRating,
                maxRating = prefs.maxRating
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
        !dismissed && !dl.isRunning && dbStats.totalCount > 0 && prefs.isRefreshDue()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private var puzzleTransitionJob: Job? = null
    private var wrongFlashJob: Job? = null

    init {
        viewModelScope.launch {
            stats.collect { dbStats ->
                if (dbStats.unsolvedCount > 0 && _activePuzzle.value == null && !_isLoadingPuzzle.value) {
                    loadNextPuzzle()
                }
            }
        }
    }

    fun selectDestination(destination: AppDestination) {
        _selectedDestination.value = destination
    }

    fun dismissRefreshBanner() {
        _refreshBannerDismissed.value = true
    }

    fun setBoardStyle(style: BoardStyle) {
        viewModelScope.launch { repository.setBoardStyle(style) }
    }

    fun applyFilters(
        minRating: Int,
        maxRating: Int,
        themes: Set<String>,
        jumpToPlay: Boolean = false
    ) {
        viewModelScope.launch {
            repository.setFilters(minRating, maxRating, themes)
            if (jumpToPlay) {
                _selectedDestination.value = AppDestination.PLAY
                loadNextPuzzle(overrideMin = minRating, overrideMax = maxRating, overrideThemes = themes)
            }
        }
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
        recordAbandonedAttemptIfNeeded()

        val prefs = preferences.value
        val minR = overrideMin ?: prefs.minRating
        val maxR = overrideMax ?: prefs.maxRating
        val themes = overrideThemes ?: prefs.selectedThemes
        val excludeId = _activePuzzle.value?.puzzle?.id.orEmpty()

        viewModelScope.launch {
            _isLoadingPuzzle.value = true
            val next = repository.getNextUnsolvedPuzzle(
                themes = themes,
                minRating = minR,
                maxRating = maxR,
                excludeId = excludeId
            )
            _isLoadingPuzzle.value = false
            if (next == null) {
                _noMatchingPuzzles.value = true
                _activePuzzle.value = null
            } else {
                _noMatchingPuzzles.value = false
                startPuzzle(next, alreadyRated = false)
            }
        }
    }

    fun retryCurrentPuzzle() {
        recordAbandonedAttemptIfNeeded()
        val current = _activePuzzle.value ?: return
        startPuzzle(current.puzzle, alreadyRated = current.hasRecordedRating)
    }

    /**
     * Solving after a mistake or a hint costs rating, so leaving such a puzzle unfinished
     * (Next or Retry) must cost the same; otherwise skipping would dodge every loss.
     */
    private fun recordAbandonedAttemptIfNeeded() {
        val state = _activePuzzle.value ?: return
        if (state.isFinished || state.hasRecordedRating) return
        if (state.mistakes == 0 && !state.usedHint) return
        _activePuzzle.update { it?.copy(hasRecordedRating = true) }
        viewModelScope.launch {
            repository.recordPuzzleFailedAttempt(
                puzzle = state.puzzle,
                mistakes = state.mistakes,
                usedHint = state.usedHint
            )
        }
    }

    private fun startPuzzle(puzzle: PuzzleEntity, alreadyRated: Boolean) {
        puzzleTransitionJob?.cancel()
        wrongFlashJob?.cancel()

        val moves = puzzle.moveList()
        if (moves.size < 2) {
            loadNextPuzzle()
            return
        }

        val initialBoard = try {
            ChessEngine.parseFen(puzzle.fen)
        } catch (_: Exception) {
            loadNextPuzzle()
            return
        }

        val setupMove = ChessEngine.parseUciMove(initialBoard, moves[0])
        if (setupMove == null) {
            loadNextPuzzle()
            return
        }

        val playerColor = puzzle.playerColor()
        val sortedThemes = ThemeFormatter.sortThemesForDisplay(puzzle.themeList())
            .map { ThemeFormatter.format(it) }
            .filter { it.isNotEmpty() }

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
                    attemptPlayerMove(matchingMoves.first())
                }
                return
            }
        }

        val piece = board.pieceAt(square)
        if (piece != null && piece.color == board.activeColor && piece.color == state.playerColor) {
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
        if (piece.color != board.activeColor || piece.color != state.playerColor) return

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
            attemptPlayerMove(matchingMoves.first())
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
            attemptPlayerMove(move)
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
                    )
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
                        _activePuzzle.update { it?.copy(status = PuzzlePlayStatus.SOLVED, hasRecordedRating = true) }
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
            wrongFlashJob = viewModelScope.launch {
                delay(700L)
                _activePuzzle.update { it?.copy(wrongMoveSquares = null) }
            }
        }
    }

    fun requestHint() {
        val state = _activePuzzle.value ?: return
        if (!state.isInteractive) return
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

        val shouldRateMiss = !state.hasRecordedRating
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
            )
        }

        if (shouldRateMiss) {
            viewModelScope.launch {
                val (_, delta) = repository.recordPuzzleFailedAttempt(
                    puzzle = state.puzzle,
                    mistakes = state.mistakes + 1,
                    usedHint = true
                )
                _activePuzzle.update { curr ->
                    if (curr?.puzzle?.id == state.puzzle.id) curr.copy(lastRatingDelta = delta) else curr
                }
            }
        }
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

        val Factory = viewModelFactory {
            initializer {
                val app = this[APPLICATION_KEY] as PocketTacticsApplication
                MainViewModel(app.repository, WorkManagerDownloadController(app))
            }
        }
    }
}
