package rocks.urzahil.pockettactics.ui.components

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import rocks.urzahil.pockettactics.chess.ChessEngine
import rocks.urzahil.pockettactics.chess.ChessMove
import rocks.urzahil.pockettactics.chess.PieceColor
import rocks.urzahil.pockettactics.chess.PieceType
import rocks.urzahil.pockettactics.chess.Square
import rocks.urzahil.pockettactics.ui.theme.PocketTacticsTheme
import rocks.urzahil.pockettactics.ui.theme.WalnutBoardPalette

@RunWith(RobolectricTestRunner::class)
class ChessBoardViewTest {

    @get:Rule
    val compose = createComposeRule()

    private fun sq(name: String) = requireNotNull(Square.fromAlgebraic(name))

    private fun setBoard(
        fen: String,
        legalTargets: List<ChessMove> = emptyList(),
        selected: Square? = null,
        pendingPromotion: Pair<Square, Square>? = null,
        onTap: (Square) -> Unit = {},
        onPromotion: (PieceType) -> Unit = {}
    ) {
        compose.setContent {
            PocketTacticsTheme {
                ChessBoardView(
                    boardState = ChessEngine.parseFen(fen),
                    playerColor = PieceColor.WHITE,
                    palette = WalnutBoardPalette,
                    lastMove = null,
                    selectedSquare = selected,
                    legalTargets = legalTargets,
                    hintSource = null,
                    hintTarget = null,
                    wrongMoveSquares = null,
                    pendingPromotion = pendingPromotion,
                    isInteractive = true,
                    onSquareTap = onTap,
                    onPieceDrag = { _, _ -> },
                    onPromotionSelected = onPromotion,
                    onDismissPromotion = {}
                )
            }
        }
    }

    @Test
    fun `every square can be read and played through accessibility actions`() {
        val tapped = mutableListOf<Square>()
        val board = ChessEngine.parseFen("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 2")
        setBoard(
            fen = "4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 2",
            legalTargets = ChessEngine.legalMovesFrom(board, sq("e5")),
            selected = sq("e5"),
            onTap = { tapped += it }
        )

        compose.onNodeWithTag("square_e5")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("e5, white pawn")))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "selected"))
        compose.onNodeWithTag("square_e4")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("e4, empty")))
        // The en passant square is empty, but taking there is a capture.
        compose.onNodeWithTag("square_d6")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "can capture here"))
        compose.onNodeWithTag("square_e6")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "can move here"))

        compose.onNodeWithTag("square_d6").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(sq("d6")), tapped)
    }

    @Test
    fun `the promotion picker sits on the promotion file and offers all four pieces`() {
        val picked = mutableListOf<PieceType>()
        setBoard(
            fen = "8/4P1k1/8/8/8/8/8/4K3 w - - 0 1",
            pendingPromotion = sq("e7") to sq("e8"),
            onPromotion = { picked += it }
        )

        val square = compose.onNodeWithTag("square_e8").fetchSemanticsNode().boundsInRoot
        listOf("q", "n", "r", "b").forEachIndexed { i, promo ->
            val bounds = compose.onNodeWithTag("promo_$promo").fetchSemanticsNode().boundsInRoot
            assertEquals("on the e-file", square.center.x, bounds.center.x, 1f)
            assertEquals("stacked down from e8", square.center.y + i * square.height, bounds.center.y, 1f)
        }

        compose.onNodeWithTag("promo_n").performClick()
        assertEquals(listOf(PieceType.KNIGHT), picked)
    }
}
