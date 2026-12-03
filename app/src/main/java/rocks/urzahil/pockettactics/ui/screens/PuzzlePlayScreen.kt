package rocks.urzahil.pockettactics.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import rocks.urzahil.pockettactics.R
import rocks.urzahil.pockettactics.chess.BoardState
import rocks.urzahil.pockettactics.chess.PieceColor
import rocks.urzahil.pockettactics.chess.PieceType
import rocks.urzahil.pockettactics.chess.Square
import rocks.urzahil.pockettactics.data.DatabaseStats
import rocks.urzahil.pockettactics.data.DownloadProgress
import rocks.urzahil.pockettactics.data.UserPreferences
import rocks.urzahil.pockettactics.ui.ActivePuzzleState
import rocks.urzahil.pockettactics.ui.PuzzlePlayStatus
import rocks.urzahil.pockettactics.ui.components.ChessBoardView
import rocks.urzahil.pockettactics.ui.icons.CloudDownload
import rocks.urzahil.pockettactics.ui.icons.CloudOff
import rocks.urzahil.pockettactics.ui.icons.ErrorOutline
import rocks.urzahil.pockettactics.ui.icons.Explore
import rocks.urzahil.pockettactics.ui.icons.FilterAltOff
import rocks.urzahil.pockettactics.ui.icons.Lightbulb
import rocks.urzahil.pockettactics.ui.icons.LocalFireDepartment
import rocks.urzahil.pockettactics.ui.icons.OpenInNew
import rocks.urzahil.pockettactics.ui.icons.Replay
import rocks.urzahil.pockettactics.ui.icons.SkipNext
import rocks.urzahil.pockettactics.ui.icons.Visibility
import rocks.urzahil.pockettactics.ui.theme.ErrorCrimson
import rocks.urzahil.pockettactics.ui.theme.JetBrainsMonoFontFamily
import rocks.urzahil.pockettactics.ui.theme.SuccessGreen
import rocks.urzahil.pockettactics.ui.theme.WarningAmber

@Composable
fun PuzzlePlayScreen(
    stats: DatabaseStats,
    /** Whether the catalog holds puzzles, or null until that is known. */
    hasCatalog: Boolean?,
    preferences: UserPreferences,
    activePuzzle: ActivePuzzleState?,
    isLoadingPuzzle: Boolean,
    noMatchingPuzzles: Boolean,
    showRefreshBanner: Boolean,
    downloadProgress: DownloadProgress,
    onSquareTap: (Square) -> Unit,
    onPieceDrag: (Square, Square) -> Unit,
    onPromotionSelected: (PieceType) -> Unit,
    onDismissPromotion: () -> Unit,
    onRequestHint: () -> Unit,
    onRevealSolution: () -> Unit,
    onRetryPuzzle: () -> Unit,
    onNextPuzzle: () -> Unit,
    onReturnToSolution: () -> Unit,
    onStepBack: () -> Unit,
    onStepForward: () -> Unit,
    onJumpToPly: (Int) -> Unit,
    onResetFilters: () -> Unit,
    onStartDownload: (Boolean) -> Unit,
    onStopDownload: () -> Unit,
    onDismissRefreshBanner: () -> Unit,
    onOpenLibrary: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (hasCatalog == null) {
        // Not known yet: neither the onboarding nor a puzzle, for the moment it takes to check.
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
        return
    }

    if (!hasCatalog) {
        EmptyDatabaseOnboarding(
            downloadProgress = downloadProgress,
            onStartDownload = { onStartDownload(false) },
            onStopDownload = onStopDownload,
            modifier = modifier
        )
        return
    }

    if (noMatchingPuzzles) {
        NoMatchingPuzzlesState(
            onResetFilters = onResetFilters,
            onOpenLibrary = onOpenLibrary,
            modifier = modifier
        )
        return
    }

    if (isLoadingPuzzle || activePuzzle == null) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
        }
        return
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val isWideLayout = maxWidth >= 720.dp

        if (isWideLayout) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1.15f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center
                ) {
                    ChessBoardView(
                        boardState = activePuzzle.displayedBoard,
                        playerColor = activePuzzle.playerColor,
                        palette = preferences.boardStyle.palette(),
                        lastMove = activePuzzle.displayedLastMove,
                        selectedSquare = activePuzzle.selectedSquare,
                        legalTargets = activePuzzle.legalTargetsFromSelected,
                        hintSource = activePuzzle.hintSourceSquare,
                        hintTarget = activePuzzle.hintTargetSquare,
                        wrongMoveSquares = activePuzzle.wrongMoveSquares,
                        pendingPromotion = activePuzzle.pendingPromotion,
                        isInteractive = activePuzzle.isInteractive,
                        onSquareTap = onSquareTap,
                        onPieceDrag = onPieceDrag,
                        onPromotionSelected = onPromotionSelected,
                        onDismissPromotion = onDismissPromotion,
                        modifier = Modifier.widthIn(max = 540.dp),
                        movableColor = activePuzzle.movableColor,
                        moveSounds = preferences.moveSounds,
                        haptics = preferences.haptics
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(0.95f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (showRefreshBanner) {
                        MonthlyRefreshBanner(
                            hasRemoteUpdate = preferences.hasRemoteCatalogUpdate(),
                            onRefresh = { onStartDownload(true) },
                            onDismiss = onDismissRefreshBanner
                        )
                    }
                    PuzzleHeaderRow(
                        activePuzzle = activePuzzle,
                        streak = preferences.currentStreak
                    )
                    PuzzleStatusBanner(activePuzzle = activePuzzle)
                    MoveHistoryStrip(
                        activePuzzle = activePuzzle,
                        onStepBack = onStepBack,
                        onStepForward = onStepForward,
                        onJumpToPly = onJumpToPly
                    )
                    ThemeTagsCard(
                        activePuzzle = activePuzzle,
                        hideUntilSolved = preferences.hideThemesUntilSolved
                    )
                    PuzzleActionButtons(
                        activePuzzle = activePuzzle,
                        onRequestHint = onRequestHint,
                        onRevealSolution = onRevealSolution,
                        onRetryPuzzle = onRetryPuzzle,
                        onNextPuzzle = onNextPuzzle,
                        onReturnToSolution = onReturnToSolution
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (showRefreshBanner) {
                    MonthlyRefreshBanner(
                        hasRemoteUpdate = preferences.hasRemoteCatalogUpdate(),
                        onRefresh = { onStartDownload(true) },
                        onDismiss = onDismissRefreshBanner,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                PuzzleHeaderRow(
                    activePuzzle = activePuzzle,
                    streak = preferences.currentStreak,
                    modifier = Modifier.fillMaxWidth()
                )

                ChessBoardView(
                    boardState = activePuzzle.displayedBoard,
                    playerColor = activePuzzle.playerColor,
                    palette = preferences.boardStyle.palette(),
                    lastMove = activePuzzle.displayedLastMove,
                    selectedSquare = activePuzzle.selectedSquare,
                    legalTargets = activePuzzle.legalTargetsFromSelected,
                    hintSource = activePuzzle.hintSourceSquare,
                    hintTarget = activePuzzle.hintTargetSquare,
                    wrongMoveSquares = activePuzzle.wrongMoveSquares,
                    pendingPromotion = activePuzzle.pendingPromotion,
                    isInteractive = activePuzzle.isInteractive,
                    onSquareTap = onSquareTap,
                    onPieceDrag = onPieceDrag,
                    onPromotionSelected = onPromotionSelected,
                    onDismissPromotion = onDismissPromotion,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 480.dp),
                    movableColor = activePuzzle.movableColor,
                    moveSounds = preferences.moveSounds,
                    haptics = preferences.haptics
                )

                PuzzleStatusBanner(
                    activePuzzle = activePuzzle,
                    modifier = Modifier.fillMaxWidth()
                )

                MoveHistoryStrip(
                    activePuzzle = activePuzzle,
                    onStepBack = onStepBack,
                    onStepForward = onStepForward,
                    onJumpToPly = onJumpToPly,
                    modifier = Modifier.fillMaxWidth()
                )

                PuzzleActionButtons(
                    activePuzzle = activePuzzle,
                    onRequestHint = onRequestHint,
                    onRevealSolution = onRevealSolution,
                    onRetryPuzzle = onRetryPuzzle,
                    onNextPuzzle = onNextPuzzle,
                    onReturnToSolution = onReturnToSolution,
                    modifier = Modifier.fillMaxWidth()
                )

                ThemeTagsCard(
                    activePuzzle = activePuzzle,
                    hideUntilSolved = preferences.hideThemesUntilSolved,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun PuzzleHeaderRow(
    activePuzzle: ActivePuzzleState,
    streak: Int,
    modifier: Modifier = Modifier
) {
    val isWhite = activePuzzle.playerColor == PieceColor.WHITE
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.testTag("turn_indicator")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(if (isWhite) Color(0xFFFFFCF5) else Color(0xFF1F2224))
                        .border(
                            width = 1.5.dp,
                            color = if (isWhite) Color(0xFF363636) else Color(0xFFDCD6C8),
                            shape = CircleShape
                        )
                )
                Text(
                    text = stringResource(if (isWhite) R.string.white_to_move else R.string.black_to_move),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (streak > 0) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocalFireDepartment,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = streak.toString(),
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            // Puzzle Rating badge (clean — no puzzle number)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.testTag("puzzle_rating_badge")
            ) {
                Text(
                    text = stringResource(R.string.rating_label, activePuzzle.puzzle.rating),
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun PuzzleStatusBanner(
    activePuzzle: ActivePuzzleState,
    modifier: Modifier = Modifier
) {
    val (bgColor, contentColor, icon, message) = if (activePuzzle.isExploring) {
        Quad(
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
            Icons.Default.Explore,
            stringResource(R.string.status_exploring)
        )
    } else when (activePuzzle.status) {
        PuzzlePlayStatus.OPPONENT_MOVING -> Quad(
            MaterialTheme.colorScheme.surfaceContainer,
            MaterialTheme.colorScheme.onSurfaceVariant,
            null,
            stringResource(R.string.status_opponent_playing)
        )
        PuzzlePlayStatus.PLAYER_TURN -> Quad(
            MaterialTheme.colorScheme.surfaceContainerLow,
            MaterialTheme.colorScheme.onSurface,
            null,
            stringResource(R.string.status_find_best_move, activePuzzle.playerColor.displayName())
        )
        PuzzlePlayStatus.GOOD_MOVE -> Quad(
            SuccessGreen.copy(alpha = 0.14f),
            SuccessGreen,
            Icons.Default.CheckCircle,
            stringResource(R.string.status_good_move)
        )
        PuzzlePlayStatus.WRONG_MOVE -> Quad(
            ErrorCrimson.copy(alpha = 0.14f),
            ErrorCrimson,
            Icons.Default.ErrorOutline,
            stringResource(R.string.status_try_again)
        )
        PuzzlePlayStatus.SOLVED -> Quad(
            SuccessGreen.copy(alpha = 0.18f),
            SuccessGreen,
            Icons.Default.CheckCircle,
            stringResource(R.string.status_solved)
        )
        PuzzlePlayStatus.SOLUTION_REVEALED -> Quad(
            WarningAmber.copy(alpha = 0.16f),
            WarningAmber,
            Icons.Default.Visibility,
            stringResource(R.string.status_solution_shown)
        )
    }

    Surface(
        modifier = modifier.testTag("puzzle_status_banner"),
        shape = RoundedCornerShape(14.dp),
        color = bgColor
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = message,
                style = MaterialTheme.typography.titleSmall,
                color = contentColor,
                modifier = Modifier.weight(1f)
            )
            val delta = activePuzzle.lastRatingDelta
            if (delta != null && activePuzzle.isFinished) {
                val deltaPositive = delta >= 0
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = (if (deltaPositive) SuccessGreen else ErrorCrimson).copy(alpha = 0.18f)
                ) {
                    Text(
                        text = stringResource(R.string.rating_delta_elo, delta),
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (deltaPositive) SuccessGreen else ErrorCrimson,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            } else if (!activePuzzle.isViewingLatest) {
                Text(
                    text = stringResource(
                        R.string.ply_position,
                        activePuzzle.viewPlyIndex,
                        activePuzzle.boardHistory.lastIndex
                    ),
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** "24. " before a move White plays from [board], "24... " before one Black plays. */
internal fun moveNumberPrefix(board: BoardState): String =
    if (board.activeColor == PieceColor.WHITE) "${board.fullMoveNumber}. " else "${board.fullMoveNumber}... "

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MoveHistoryStrip(
    activePuzzle: ActivePuzzleState,
    onStepBack: () -> Unit,
    onStepForward: () -> Unit,
    onJumpToPly: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeChip = remember { BringIntoViewRequester() }
    // Keep the highlighted move visible as moves are added or the user steps through them.
    LaunchedEffect(activePuzzle.viewPlyIndex, activePuzzle.moveHistorySan.size) {
        activeChip.bringIntoView()
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onStepBack,
                enabled = activePuzzle.viewPlyIndex > 0,
                modifier = Modifier.testTag("move_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.cd_step_back)
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (activePuzzle.moveHistorySan.isEmpty()) {
                    Text(
                        text = "…",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    activePuzzle.moveHistorySan.forEachIndexed { idx, san ->
                        val ply = idx + 1
                        val isActivePly = ply == activePuzzle.viewPlyIndex
                        // boardHistory[idx] is the position this move was played from.
                        val prefix = activePuzzle.boardHistory.getOrNull(idx)?.let(::moveNumberPrefix).orEmpty()
                        Surface(
                            onClick = { onJumpToPly(ply) },
                            modifier = if (isActivePly) Modifier.bringIntoViewRequester(activeChip) else Modifier,
                            shape = RoundedCornerShape(8.dp),
                            color = if (isActivePly) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                Color.Transparent
                            }
                        ) {
                            Text(
                                text = "$prefix$san",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isActivePly) FontWeight.Bold else FontWeight.Medium,
                                color = if (isActivePly) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            IconButton(
                onClick = onStepForward,
                enabled = activePuzzle.viewPlyIndex < activePuzzle.boardHistory.lastIndex,
                modifier = Modifier.testTag("move_forward_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.cd_step_forward)
                )
            }
        }
    }
}

@Composable
private fun PuzzleActionButtons(
    activePuzzle: ActivePuzzleState,
    onRequestHint: () -> Unit,
    onRevealSolution: () -> Unit,
    onRetryPuzzle: () -> Unit,
    onNextPuzzle: () -> Unit,
    onReturnToSolution: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (activePuzzle.isFinished) {
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FinishedPuzzleLinks(activePuzzle = activePuzzle, onReturnToSolution = onReturnToSolution)
            FinishedPuzzleButtons(activePuzzle, onRetryPuzzle, onNextPuzzle)
        }
    } else {
        SolvingButtons(activePuzzle, onRequestHint, onRevealSolution, onNextPuzzle, modifier)
    }
}

/** The puzzle's page on Lichess, where it can be discussed and analysed with the engine. */
internal fun lichessPuzzleUrl(puzzleId: String): String = "https://lichess.org/training/$puzzleId"

/**
 * After a puzzle: back to its solution line once the board was explored, and links to the
 * puzzle and to the game it was taken from on Lichess.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FinishedPuzzleLinks(
    activePuzzle: ActivePuzzleState,
    onReturnToSolution: () -> Unit
) {
    val uriHandler = LocalUriHandler.current
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (activePuzzle.isExploring) {
            AssistChip(
                onClick = onReturnToSolution,
                label = { Text(stringResource(R.string.action_back_to_solution)) },
                leadingIcon = { Icon(Icons.Default.Replay, contentDescription = null, modifier = Modifier.size(16.dp)) },
                modifier = Modifier.testTag("back_to_solution_button")
            )
        }
        AssistChip(
            onClick = { uriHandler.openUri(lichessPuzzleUrl(activePuzzle.puzzle.id)) },
            label = { Text(stringResource(R.string.action_open_puzzle_on_lichess)) },
            leadingIcon = {
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
            },
            modifier = Modifier.testTag("open_on_lichess_button")
        )
        val gameUrl = activePuzzle.puzzle.fullGameUrl()
        if (gameUrl.startsWith("https://lichess.org/")) {
            AssistChip(
                onClick = { uriHandler.openUri(gameUrl) },
                label = { Text(stringResource(R.string.action_open_game_on_lichess)) },
                leadingIcon = {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                },
                modifier = Modifier.testTag("open_game_on_lichess_button")
            )
        }
    }
}

@Composable
private fun FinishedPuzzleButtons(
    activePuzzle: ActivePuzzleState,
    onRetryPuzzle: () -> Unit,
    onNextPuzzle: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (activePuzzle.status == PuzzlePlayStatus.SOLUTION_REVEALED) {
            OutlinedButton(
                onClick = onRetryPuzzle,
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
                    .testTag("retry_puzzle_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Replay,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.action_retry))
            }
        }

        Button(
            onClick = onNextPuzzle,
            modifier = Modifier
                .weight(1.4f)
                .height(50.dp)
                .testTag("next_puzzle_button"),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text(stringResource(R.string.action_next_puzzle))
            Spacer(Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun SolvingButtons(
    activePuzzle: ActivePuzzleState,
    onRequestHint: () -> Unit,
    onRevealSolution: () -> Unit,
    onNextPuzzle: () -> Unit,
    modifier: Modifier
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledTonalButton(
            onClick = onRequestHint,
            enabled = activePuzzle.isInteractive,
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .testTag("hint_button"),
            shape = RoundedCornerShape(14.dp),
            contentPadding = PaddingValues(horizontal = 10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Lightbulb,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = stringResource(R.string.action_hint),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        OutlinedButton(
            onClick = onRevealSolution,
            enabled = activePuzzle.status != PuzzlePlayStatus.OPPONENT_MOVING,
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .testTag("solution_button"),
            shape = RoundedCornerShape(14.dp),
            contentPadding = PaddingValues(horizontal = 10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Visibility,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = stringResource(R.string.action_solution),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        OutlinedButton(
            onClick = onNextPuzzle,
            modifier = Modifier
                .height(48.dp)
                .testTag("skip_puzzle_button"),
            shape = RoundedCornerShape(14.dp),
            contentPadding = PaddingValues(horizontal = 12.dp)
        ) {
            Icon(
                imageVector = Icons.Default.SkipNext,
                contentDescription = stringResource(R.string.action_skip),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * The puzzle's themes. With [hideUntilSolved] they stay covered while it is being solved, since
 * "Fork" or "Smothered mate" gives the answer away; a tap shows them for this puzzle anyway.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThemeTagsCard(
    activePuzzle: ActivePuzzleState,
    hideUntilSolved: Boolean,
    modifier: Modifier = Modifier
) {
    val themes = activePuzzle.formattedThemes
    if (themes.isEmpty()) return
    var revealedFor by rememberSaveable { mutableStateOf<String?>(null) }
    val hidden = hideUntilSolved && !activePuzzle.isFinished && revealedFor != activePuzzle.puzzle.id
    Surface(
        modifier = modifier.testTag("puzzle_themes_card"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.themes_card_title),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (hidden) {
                TextButton(
                    onClick = { revealedFor = activePuzzle.puzzle.id },
                    contentPadding = PaddingValues(horizontal = 0.dp),
                    modifier = Modifier.testTag("reveal_themes_button")
                ) {
                    Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.themes_hidden_until_solved))
                }
                return@Column
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                themes.forEach { label ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MonthlyRefreshBanner(
    hasRemoteUpdate: Boolean,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.testTag("monthly_refresh_banner"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(
                        if (hasRemoteUpdate) R.string.refresh_update_available_title
                        else R.string.refresh_due_title
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Text(
                    text = stringResource(
                        if (hasRemoteUpdate) R.string.refresh_update_available_subtitle
                        else R.string.refresh_due_subtitle
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                )
            }
            TextButton(
                onClick = onRefresh,
                modifier = Modifier.testTag("banner_refresh_button")
            ) {
                Text(stringResource(R.string.action_refresh_now))
            }
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.cd_dismiss),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun EmptyDatabaseOnboarding(
    downloadProgress: DownloadProgress,
    onStartDownload: () -> Unit,
    onStopDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            tonalElevation = 4.dp,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .height(210.dp)
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Image(
                    painter = painterResource(id = R.drawable.img_chess_hero),
                    contentDescription = stringResource(R.string.cd_chess_hero),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = 0.12f),
                                    Color(0xFF0E1D15).copy(alpha = 0.88f)
                                )
                            )
                        )
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF7BD29A).copy(alpha = 0.22f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.CloudOff,
                                contentDescription = null,
                                tint = Color(0xFFC5F2D5),
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = stringResource(R.string.onboarding_offline_badge),
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFC5F2D5)
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.onboarding_title),
                        style = MaterialTheme.typography.displaySmall,
                        color = Color.White
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = stringResource(R.string.onboarding_subtitle),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            AnimatedVisibility(
                visible = downloadProgress.isRunning || downloadProgress.errorMessage != null || downloadProgress.statusText.isNotEmpty(),
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                DownloadStatusCard(progress = downloadProgress)
            }

            if (downloadProgress.isRunning) {
                OutlinedButton(
                    onClick = onStopDownload,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("stop_download_button"),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text(stringResource(R.string.action_stop_download))
                }
            } else {
                Button(
                    onClick = onStartDownload,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .testTag("start_download_button"),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary
                    )
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudDownload,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.action_download_puzzles),
                        style = MaterialTheme.typography.titleSmall
                    )
                }
            }

            Text(
                text = stringResource(R.string.source_attribution),
                fontFamily = JetBrainsMonoFontFamily,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun DownloadStatusCard(
    progress: DownloadProgress,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("download_status_card"),
        shape = RoundedCornerShape(16.dp),
        color = if (progress.errorMessage != null) {
            ErrorCrimson.copy(alpha = 0.12f)
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        }
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (progress.errorMessage != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = ErrorCrimson
                    )
                    Text(
                        text = progress.errorMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ErrorCrimson
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = progress.statusText,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (progress.isRunning) {
                    val frac = progress.fraction
                    if (frac != null) {
                        LinearProgressIndicator(
                            progress = { frac },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp)),
                            drawStopIndicator = {}
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                    }
                    val mbRead = progress.compressedBytesRead / (1024.0 * 1024.0)
                    val totalMb = progress.totalCompressedBytes / (1024.0 * 1024.0)
                    val progressLine = when {
                        progress.isImporting -> "%,d puzzles imported".format(progress.puzzlesImported)
                        progress.totalCompressedBytes > 0L -> "%.1f / %.1f MB downloaded".format(mbRead, totalMb)
                        else -> "%.1f MB downloaded".format(mbRead)
                    }
                    Text(
                        text = progressLine,
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun NoMatchingPuzzlesState(
    onResetFilters: () -> Unit,
    onOpenLibrary: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.widthIn(max = 420.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.FilterAltOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(44.dp)
                )
                Text(
                    text = stringResource(R.string.no_matching_puzzles_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.no_matching_puzzles_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = onResetFilters,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("reset_filters_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(stringResource(R.string.action_reset_filters))
                }
                OutlinedButton(
                    onClick = onOpenLibrary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(stringResource(R.string.nav_library))
                }
            }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
