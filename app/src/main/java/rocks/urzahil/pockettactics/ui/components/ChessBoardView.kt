package rocks.urzahil.pockettactics.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.zIndex
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import rocks.urzahil.pockettactics.R
import rocks.urzahil.pockettactics.chess.BoardState
import rocks.urzahil.pockettactics.chess.ChessEngine
import rocks.urzahil.pockettactics.chess.ChessMove
import rocks.urzahil.pockettactics.chess.Piece
import rocks.urzahil.pockettactics.chess.PieceColor
import rocks.urzahil.pockettactics.chess.PieceType
import rocks.urzahil.pockettactics.chess.Square
import rocks.urzahil.pockettactics.ui.theme.ChessBoardPalette
import rocks.urzahil.pockettactics.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.floor
import kotlin.math.roundToInt

/** How long a moved piece takes to slide to its new square. */
private const val SLIDE_MS = 160

private val promotionChoices = listOf(PieceType.QUEEN, PieceType.KNIGHT, PieceType.ROOK, PieceType.BISHOP)

/**
 * Interactive tournament chessboard rendered strictly from [playerColor]'s point of view
 * (White at bottom when playerColor == WHITE; Black at bottom when playerColor == BLACK).
 * Supports tap-to-move, drag-and-drop and, through TalkBack or Switch Access, a square at a time.
 *
 * Pieces of [movableColor] can be picked up. A position reached by [lastMove] from the one shown
 * before slides that piece across ([animateMoves]) and gives [moveSounds] / [haptics] feedback.
 */
@Composable
fun ChessBoardView(
    boardState: BoardState,
    playerColor: PieceColor,
    palette: ChessBoardPalette,
    lastMove: ChessMove?,
    selectedSquare: Square?,
    legalTargets: List<ChessMove>,
    hintSource: Square?,
    hintTarget: Square?,
    wrongMoveSquares: Pair<Square, Square>?,
    pendingPromotion: Pair<Square, Square>?,
    isInteractive: Boolean,
    onSquareTap: (Square) -> Unit,
    onPieceDrag: (Square, Square) -> Unit,
    onPromotionSelected: (PieceType) -> Unit,
    onDismissPromotion: () -> Unit,
    modifier: Modifier = Modifier,
    movableColor: PieceColor = playerColor,
    animateMoves: Boolean = true,
    moveSounds: Boolean = false,
    haptics: Boolean = false
) {
    val flipped = playerColor == PieceColor.BLACK
    val legalTargetSet = remember(legalTargets) { legalTargets.map { it.to }.toSet() }
    // En passant lands on an empty square, so captures are told by the move, not the square.
    val captureTargetSet = remember(boardState, legalTargets) {
        legalTargets.filter { ChessEngine.isCapture(boardState, it) }.map { it.to }.toSet()
    }
    val checkedKingSquare = remember(boardState) {
        if (ChessEngine.isKingInCheck(boardState, boardState.activeColor)) {
            boardState.kingSquare(boardState.activeColor)
        } else {
            null
        }
    }

    var draggingFrom by remember(boardState) { mutableStateOf<Square?>(null) }
    var draggingPiece by remember(boardState) { mutableStateOf<Piece?>(null) }
    var dragOffsetPx by remember(boardState) { mutableStateOf(Offset.Zero) }

    // Move feedback: the slide, a sound and a tick, for each position reached by lastMove.
    val hapticFeedback = LocalHapticFeedback.current
    val soundPlayer = rememberMoveSoundPlayer(moveSounds)
    val slide = remember { Animatable(1f) }
    var slidingMove by remember { mutableStateOf<ChessMove?>(null) }
    var previousBoard by remember { mutableStateOf<BoardState?>(null) }
    // A piece the user dropped is already on its square; it should not slide there again.
    var droppedMove by remember { mutableStateOf<Pair<Square, Square>?>(null) }

    LaunchedEffect(boardState) {
        val before = previousBoard
        previousBoard = boardState
        val move = lastMove ?: return@LaunchedEffect
        if (before == null || before.pieceAt(move.from) == null) return@LaunchedEffect
        if (ChessEngine.applyMove(before, move) != boardState) return@LaunchedEffect

        val isCapture = ChessEngine.isCapture(before, move)
        soundPlayer?.play(isCapture)
        if (haptics) {
            hapticFeedback.performHapticFeedback(
                if (isCapture) HapticFeedbackType.Confirm else HapticFeedbackType.SegmentTick
            )
        }
        val wasDropped = droppedMove == (move.from to move.to)
        droppedMove = null
        if (!animateMoves || wasDropped) return@LaunchedEffect
        slidingMove = move
        try {
            slide.snapTo(0f)
            slide.animateTo(1f, tween(SLIDE_MS))
        } finally {
            slidingMove = null
        }
    }

    LaunchedEffect(wrongMoveSquares) {
        if (haptics && wrongMoveSquares != null) hapticFeedback.performHapticFeedback(HapticFeedbackType.Reject)
    }

    Surface(
        modifier = modifier
            .aspectRatio(1f)
            .shadow(elevation = 8.dp, shape = RoundedCornerShape(14.dp))
            .testTag("chess_board"),
        shape = RoundedCornerShape(14.dp),
        color = palette.borderColor
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(4.dp)
                .clip(RoundedCornerShape(10.dp))
        ) {
            val density = LocalDensity.current
            val boardSizePx = with(density) { maxWidth.toPx() }
            val squareSizeDp = maxWidth / 8f
            val squareSizePx = boardSizePx / 8f

            fun offsetToSquare(offset: Offset): Square? {
                val col = floor(offset.x / squareSizePx).toInt()
                val row = floor(offset.y / squareSizePx).toInt()
                if (col !in 0..7 || row !in 0..7) return null
                val file = if (flipped) 7 - col else col
                val rank = if (flipped) row else 7 - row
                return Square(file, rank)
            }

            fun columnOf(sq: Square): Int = if (flipped) 7 - sq.file else sq.file
            fun rowOf(sq: Square): Int = if (flipped) sq.rank else 7 - sq.rank

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(boardState, flipped, isInteractive) {
                        detectTapGestures { offset ->
                            if (!isInteractive) return@detectTapGestures
                            offsetToSquare(offset)?.let(onSquareTap)
                        }
                    }
                    .pointerInput(boardState, flipped, isInteractive, movableColor) {
                        detectDragGestures(
                            onDragStart = { startOffset ->
                                if (!isInteractive) return@detectDragGestures
                                val sq = offsetToSquare(startOffset) ?: return@detectDragGestures
                                val piece = boardState.pieceAt(sq)
                                if (piece != null && piece.color == boardState.activeColor && piece.color == movableColor) {
                                    draggingFrom = sq
                                    draggingPiece = piece
                                    dragOffsetPx = startOffset
                                    onSquareTap(sq)
                                }
                            },
                            onDrag = { change, dragAmount ->
                                if (draggingFrom != null) {
                                    change.consume()
                                    dragOffsetPx += dragAmount
                                }
                            },
                            onDragEnd = {
                                val from = draggingFrom
                                val dropSq = offsetToSquare(dragOffsetPx)
                                draggingFrom = null
                                draggingPiece = null
                                if (from != null && dropSq != null && from != dropSq) {
                                    droppedMove = from to dropSq
                                    onPieceDrag(from, dropSq)
                                }
                            },
                            onDragCancel = {
                                draggingFrom = null
                                draggingPiece = null
                            }
                        )
                    }
            ) {
                // 1. Board squares, highlights, check glow & legal move indicators on Canvas
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val sqW = size.width / 8f
                    val sqH = size.height / 8f

                    for (row in 0 until 8) {
                        for (col in 0 until 8) {
                            val file = if (flipped) 7 - col else col
                            val rank = if (flipped) row else 7 - row
                            val sq = Square(file, rank)
                            val isLight = (file + rank) % 2 != 0

                            val isLastMove = lastMove != null && (sq == lastMove.from || sq == lastMove.to)
                            val isSelected = sq == selectedSquare
                            val isWrong = wrongMoveSquares != null &&
                                (sq == wrongMoveSquares.first || sq == wrongMoveSquares.second)

                            val baseColor = when {
                                isWrong -> palette.wrongMoveFlash.copy(alpha = 0.78f)
                                isSelected -> palette.selectedSquare
                                isLastMove -> if (isLight) palette.lastMoveLight else palette.lastMoveDark
                                isLight -> palette.lightSquare
                                else -> palette.darkSquare
                            }

                            val topLeft = Offset(col * sqW, row * sqH)
                            drawRect(color = baseColor, topLeft = topLeft, size = Size(sqW, sqH))

                            // King in check radial glow
                            if (sq == checkedKingSquare) {
                                val center = Offset(topLeft.x + sqW / 2f, topLeft.y + sqH / 2f)
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(
                                            palette.checkGlow.copy(alpha = 0.85f),
                                            palette.checkGlow.copy(alpha = 0.35f),
                                            Color.Transparent
                                        ),
                                        center = center,
                                        radius = sqW * 0.62f
                                    ),
                                    radius = sqW * 0.62f,
                                    center = center
                                )
                            }

                            // Hint ring highlight
                            if (sq == hintSource || sq == hintTarget) {
                                val strokePx = sqW * 0.1f
                                drawRect(
                                    color = palette.hintHighlight,
                                    topLeft = Offset(topLeft.x + strokePx / 2f, topLeft.y + strokePx / 2f),
                                    size = Size(sqW - strokePx, sqH - strokePx),
                                    style = Stroke(width = strokePx)
                                )
                            }

                            // Legal move target indicators
                            if (sq in legalTargetSet) {
                                val center = Offset(topLeft.x + sqW / 2f, topLeft.y + sqH / 2f)
                                if (sq in captureTargetSet) {
                                    // Capture ring
                                    drawCircle(
                                        color = palette.legalDot,
                                        radius = sqW * 0.44f,
                                        center = center,
                                        style = Stroke(width = sqW * 0.11f)
                                    )
                                } else {
                                    // Quiet move dot
                                    drawCircle(
                                        color = palette.legalDot,
                                        radius = sqW * 0.16f,
                                        center = center
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Algebraic coordinates along left rank & bottom file edges. Each square's
                // accessibility label already names it, so the coordinates are not read out.
                for (i in 0 until 8) {
                    val rankNum = if (flipped) i + 1 else 8 - i
                    val rankFile = if (flipped) 7 else 0
                    val rankIsLight = (rankFile + (rankNum - 1)) % 2 != 0
                    Text(
                        text = rankNum.toString(),
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (rankIsLight) palette.darkSquare else palette.lightSquare,
                        modifier = Modifier
                            .offset(x = 3.dp, y = squareSizeDp * i + 2.dp)
                            .clearAndSetSemantics {}
                    )

                    val fileChar = if (flipped) ('h' - i) else ('a' + i)
                    val bottomRank = if (flipped) 7 else 0
                    val fileIsLight = ((fileChar - 'a') + bottomRank) % 2 != 0
                    Box(
                        modifier = Modifier
                            .offset(x = squareSizeDp * i, y = squareSizeDp * 7)
                            .size(squareSizeDp)
                            .padding(end = 3.dp, bottom = 1.dp)
                            .clearAndSetSemantics {},
                        contentAlignment = Alignment.BottomEnd
                    ) {
                        Text(
                            text = fileChar.toString(),
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (fileIsLight) palette.darkSquare else palette.lightSquare
                        )
                    }
                }

                // 3. Chess pieces; the one that just moved slides in from where it came from.
                val sliding = slidingMove
                for (row in 0 until 8) {
                    for (col in 0 until 8) {
                        val file = if (flipped) 7 - col else col
                        val rank = if (flipped) row else 7 - row
                        val sq = Square(file, rank)
                        val piece = boardState.pieceAt(sq) ?: continue
                        if (sq == draggingFrom) continue

                        val pieceModifier = if (sliding != null && sq == sliding.to) {
                            val fromX = columnOf(sliding.from) * squareSizePx
                            val fromY = rowOf(sliding.from) * squareSizePx
                            val toX = col * squareSizePx
                            val toY = row * squareSizePx
                            Modifier
                                .zIndex(1f)
                                .offset {
                                    val t = slide.value
                                    IntOffset(
                                        x = (fromX + (toX - fromX) * t).roundToInt(),
                                        y = (fromY + (toY - fromY) * t).roundToInt()
                                    )
                                }
                        } else {
                            Modifier.offset(x = squareSizeDp * col, y = squareSizeDp * row)
                        }

                        Box(
                            modifier = pieceModifier
                                .size(squareSizeDp)
                                .padding(2.dp)
                                .testTag("piece_${sq.toAlgebraic()}"),
                            contentAlignment = Alignment.Center
                        ) {
                            Image(
                                painter = painterResource(id = piece.drawableRes()),
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }

                // 4. Lifted piece while dragging
                val lifted = draggingPiece
                if (lifted != null) {
                    val liftedSizePx = squareSizePx * 1.18f
                    Image(
                        painter = painterResource(id = lifted.drawableRes()),
                        contentDescription = null,
                        modifier = Modifier
                            .zIndex(2f)
                            .offset {
                                IntOffset(
                                    x = (dragOffsetPx.x - liftedSizePx / 2f).roundToInt(),
                                    y = (dragOffsetPx.y - liftedSizePx * 0.72f).roundToInt()
                                )
                            }
                            .size(squareSizeDp * 1.18f)
                    )
                }

                // 5. One accessibility node per square, rank 8 to rank 1 as seen, so TalkBack and
                // Switch Access can read the position and play by activating squares.
                val emptyLabel = stringResource(R.string.cd_square_empty)
                val selectedLabel = stringResource(R.string.cd_square_selected)
                val targetLabel = stringResource(R.string.cd_square_legal_target)
                val captureLabel = stringResource(R.string.cd_square_capture_target)
                val lastMoveLabel = stringResource(R.string.cd_square_last_move)
                val activateLabel = stringResource(R.string.cd_square_activate)
                val pieceNames = PieceColor.entries.flatMap { color ->
                    PieceType.entries.map { type -> Piece(color, type) }
                }.associateWith { stringResource(it.nameRes()) }
                for (row in 0 until 8) {
                    for (col in 0 until 8) {
                        val file = if (flipped) 7 - col else col
                        val rank = if (flipped) row else 7 - row
                        val sq = Square(file, rank)
                        val piece = boardState.pieceAt(sq)
                        val label = "${sq.toAlgebraic()}, ${piece?.let { pieceNames.getValue(it) } ?: emptyLabel}"
                        val state = listOfNotNull(
                            selectedLabel.takeIf { sq == selectedSquare },
                            when {
                                sq in captureTargetSet -> captureLabel
                                sq in legalTargetSet -> targetLabel
                                else -> null
                            },
                            lastMoveLabel.takeIf { lastMove != null && (sq == lastMove.from || sq == lastMove.to) }
                        ).joinToString(", ")
                        Box(
                            modifier = Modifier
                                .offset(x = squareSizeDp * col, y = squareSizeDp * row)
                                .size(squareSizeDp)
                                .testTag("square_${sq.toAlgebraic()}")
                                .semantics {
                                    contentDescription = label
                                    if (state.isNotEmpty()) stateDescription = state
                                    selected = sq == selectedSquare
                                    if (isInteractive && pendingPromotion == null) {
                                        role = Role.Button
                                        onClick(label = activateLabel) {
                                            onSquareTap(sq)
                                            true
                                        }
                                    }
                                }
                        )
                    }
                }

                // 6. Promotion picker: the four pieces stacked on the promotion file, from the
                // promotion square toward the middle, so the rest of the board stays readable.
                if (pendingPromotion != null) {
                    val target = pendingPromotion.second
                    val col = columnOf(target)
                    val targetRow = rowOf(target)
                    val downward = targetRow < 4
                    val promotingColor = boardState.activeColor
                    val title = stringResource(R.string.choose_promotion)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(3f)
                            .background(Color.Black.copy(alpha = 0.3f))
                            .clickable(onClickLabel = stringResource(R.string.cd_dismiss_promotion), onClick = onDismissPromotion)
                            .semantics { paneTitle = title }
                            .testTag("promotion_picker")
                    ) {
                        promotionChoices.forEachIndexed { i, type ->
                            val row = if (downward) targetRow + i else targetRow - i
                            val promoPiece = Piece(promotingColor, type)
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                shadowElevation = 6.dp,
                                modifier = Modifier
                                    .offset(x = squareSizeDp * col, y = squareSizeDp * row)
                                    .size(squareSizeDp)
                                    .padding(2.dp)
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                    .clip(CircleShape)
                                    .clickable { onPromotionSelected(type) }
                                    .testTag("promo_${type.uciPromoChar}")
                            ) {
                                Image(
                                    painter = painterResource(id = promoPiece.drawableRes()),
                                    contentDescription = pieceNames.getValue(promoPiece),
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
