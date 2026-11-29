package rocks.urzahil.pockettactics.chess

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChessRulesTest {

    private fun sq(name: String) = requireNotNull(Square.fromAlgebraic(name))

    private fun san(fen: String, uci: String): String {
        val board = ChessEngine.parseFen(fen)
        return ChessEngine.toSan(board, requireNotNull(ChessEngine.parseUciMove(board, uci)))
    }

    @Test
    fun `the starting position has twenty legal moves`() {
        val start = ChessEngine.parseFen("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        assertEquals(20, ChessEngine.legalMoves(start).size)
    }

    @Test
    fun `SAN disambiguates by file, then rank`() {
        // Knights on b1 and f1 can both reach d2.
        assertEquals("Nbd2", san("4k3/8/8/8/8/8/8/1N2KN2 w - - 0 1", "b1d2"))
        // Rooks on a1 and a5 share a file, so the rank decides.
        assertEquals("R1a3", san("4k3/8/8/R7/8/8/8/R3K3 w - - 0 1", "a1a3"))
    }

    @Test
    fun `SAN marks captures, checks, castling and promotion`() {
        assertEquals("exd5", san("4k3/8/8/3p4/4P3/8/8/4K3 w - - 0 1", "e4d5"))
        assertEquals("O-O", san("4k3/8/8/8/8/8/8/4K2R w K - 0 1", "e1g1"))
        assertEquals("e8=Q+", san("k7/4P3/8/8/8/8/8/4K3 w - - 0 1", "e7e8q"))
        assertEquals("Ra8#", san("6k1/5ppp/8/8/8/8/8/R5K1 w - - 0 1", "a1a8"))
    }

    @Test
    fun `cannot castle out of, through or into check`() {
        // A black rook on f8 attacks f1, which the king would pass through.
        val through = ChessEngine.parseFen("4kr2/8/8/8/8/8/8/4K2R w K - 0 1")
        assertFalse(ChessEngine.legalMovesFrom(through, sq("e1")).any { it.to == sq("g1") })

        val inCheck = ChessEngine.parseFen("4k3/8/8/8/8/8/4r3/R3K2R w KQ - 0 1")
        assertTrue(ChessEngine.legalMovesFrom(inCheck, sq("e1")).none { it.to == sq("g1") || it.to == sq("c1") })
    }

    @Test
    fun `moving a rook or king removes castling rights`() {
        val board = ChessEngine.parseFen("r3k2r/8/8/8/8/8/8/R3K2R w KQkq - 0 1")
        val afterRook = ChessEngine.applyMove(board, ChessMove(sq("h1"), sq("h2")))
        assertEquals("Qkq", afterRook.castlingRights.toFen())
        val afterKing = ChessEngine.applyMove(board, ChessMove(sq("e1"), sq("e2")))
        assertEquals("kq", afterKing.castlingRights.toFen())
    }

    @Test
    fun `detects stalemate`() {
        val board = ChessEngine.parseFen("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1")
        assertTrue(ChessEngine.isStalemate(board))
        assertFalse(ChessEngine.isCheckmate(board))
    }

    @Test
    fun `accepts king-onto-rook castling notation`() {
        val board = ChessEngine.parseFen("4k3/8/8/8/8/8/8/4K2R w K - 0 1")
        assertEquals(ChessMove(sq("e1"), sq("g1")), ChessEngine.parseUciMove(board, "e1h1"))
    }

    @Test
    fun `rejects illegal or malformed UCI moves`() {
        val board = ChessEngine.parseFen("4k3/8/8/8/8/8/8/4K2R w K - 0 1")
        assertNull(ChessEngine.parseUciMove(board, "e1e3"))
        assertNull(ChessEngine.parseUciMove(board, "zz"))
        assertNull("not the side to move", ChessEngine.parseUciMove(board, "e8e7"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects a FEN with the wrong number of ranks`() {
        ChessEngine.parseFen("8/8/8 w - - 0 1")
    }

    @Test
    fun `move counters follow the rules`() {
        val board = ChessEngine.parseFen("4k3/8/8/8/8/8/4P3/4K1N1 b - - 3 10")
        val afterBlack = ChessEngine.applyMove(board, ChessMove(sq("e8"), sq("d8")))
        assertEquals(4, afterBlack.halfMoveClock)
        assertEquals(11, afterBlack.fullMoveNumber)
        val afterPawn = ChessEngine.applyMove(afterBlack, ChessMove(sq("e2"), sq("e4")))
        assertEquals(0, afterPawn.halfMoveClock)
        assertEquals(sq("e3"), afterPawn.enPassantSquare)
    }

    @Test
    fun `en passant counts as a capture though the target square is empty`() {
        val board = ChessEngine.parseFen("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 2")
        val enPassant = requireNotNull(ChessEngine.parseUciMove(board, "e5d6"))
        val push = requireNotNull(ChessEngine.parseUciMove(board, "e5e6"))

        assertNull(board.pieceAt(sq("d6")))
        assertTrue(ChessEngine.isCapture(board, enPassant))
        assertFalse(ChessEngine.isCapture(board, push))
        assertEquals("exd6", san("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 2", "e5d6"))
    }
}
