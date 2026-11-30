package rocks.urzahil.pockettactics.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test
import rocks.urzahil.pockettactics.chess.ChessEngine

class MoveNumberTest {

    @Test
    fun `moves are numbered as in a game, with an ellipsis before Black's`() {
        // Puzzle 00008: Black's setup move from move 24, then White answers.
        val start = ChessEngine.parseFen("r6k/pp2r2p/4Rp1Q/3p4/8/1N1P2R1/PqP2bPP/7K b - - 0 24")
        val afterSetup = ChessEngine.applyMove(start, requireNotNull(ChessEngine.parseUciMove(start, "f2g3")))
        val afterReply = ChessEngine.applyMove(afterSetup, requireNotNull(ChessEngine.parseUciMove(afterSetup, "e6e7")))

        assertEquals("24... ", moveNumberPrefix(start))
        assertEquals("25. ", moveNumberPrefix(afterSetup))
        assertEquals("25... ", moveNumberPrefix(afterReply))
    }

    @Test
    fun `the Lichess puzzle link uses the puzzle id`() {
        assertEquals("https://lichess.org/training/00008", lichessPuzzleUrl("00008"))
    }
}
