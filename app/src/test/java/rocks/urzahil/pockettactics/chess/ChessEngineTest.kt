package rocks.urzahil.pockettactics.chess

import rocks.urzahil.pockettactics.data.LichessCsvParser
import rocks.urzahil.pockettactics.data.ThemeBitEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChessEngineTest {

    @Test
    fun `walkthrough real Lichess puzzle 00008 verifies POV and all moves`() {
        val csvLine =
            "00008,r6k/pp2r2p/4Rp1Q/3p4/8/1N1P2R1/PqP2bPP/7K b - - 0 24,f2g3 e6e7 b2b1 b3c1 b1c1 h6c1,1877,76,95,7211,crushing hangingPiece long middlegame,https://lichess.org/787zsVup/black#48,"
        val parsed = LichessCsvParser.parseLine(csvLine, themeEncoder = ThemeBitEncoder.withKnownThemes())
        assertNotNull(parsed)
        val puzzle = parsed!!

        assertEquals("00008", puzzle.id)
        assertEquals(1877, puzzle.rating)
        assertEquals(4, puzzle.themeList().size)
        // Raw FEN has Black to move -> opponent plays f2g3 -> player is White!
        assertEquals(PieceColor.WHITE, puzzle.playerColor())

        var board = ChessEngine.parseFen(puzzle.fen)
        assertEquals(PieceColor.BLACK, board.activeColor)

        val moves = puzzle.moveList()
        assertEquals(6, moves.size)

        for (uci in moves) {
            val move = ChessEngine.parseUciMove(board, uci)
            assertNotNull("Expected legal move for $uci", move)
            board = ChessEngine.applyMove(board, move!!)
        }
        // Final white queen captures on c1
        assertEquals(Piece(PieceColor.WHITE, PieceType.QUEEN), board.pieceAt(Square.fromAlgebraic("c1")!!))
    }

    @Test
    fun `castling both sides and rook displacement`() {
        val fen = "r3k2r/pppppppp/8/8/8/8/PPPPPPPP/R3K2R w KQkq - 0 1"
        val board = ChessEngine.parseFen(fen)
        val kingMoves = ChessEngine.legalMovesFrom(board, Square.fromAlgebraic("e1")!!)
        val ucies = kingMoves.map { it.toUci() }.toSet()

        assertTrue("e1g1" in ucies)
        assertTrue("e1c1" in ucies)

        val afterShort = ChessEngine.applyMove(board, ChessEngine.parseUciMove(board, "e1g1")!!)
        assertEquals(Piece(PieceColor.WHITE, PieceType.KING), afterShort.pieceAt(Square.fromAlgebraic("g1")!!))
        assertEquals(Piece(PieceColor.WHITE, PieceType.ROOK), afterShort.pieceAt(Square.fromAlgebraic("f1")!!))
        assertNull(afterShort.pieceAt(Square.fromAlgebraic("h1")!!))
        assertEquals("O-O", ChessEngine.toSan(board, ChessEngine.parseUciMove(board, "e1g1")!!))
    }

    @Test
    fun `en passant capture removes enemy pawn and respects horizontal pin`() {
        // Legal en passant
        val board = ChessEngine.parseFen("4k3/8/8/3pP3/8/8/8/4K3 w - d6 0 1")
        val epMove = ChessEngine.parseUciMove(board, "e5d6")
        assertNotNull(epMove)
        val after = ChessEngine.applyMove(board, epMove!!)
        assertNull(after.pieceAt(Square.fromAlgebraic("d5")!!))
        assertEquals(Piece(PieceColor.WHITE, PieceType.PAWN), after.pieceAt(Square.fromAlgebraic("d6")!!))

        // Horizontal pin: White king on a5, black rook on h5 -> en passant exposes king and MUST be illegal!
        val pinnedBoard = ChessEngine.parseFen("4k3/8/8/K2pP2r/8/8/8/8 w - d6 0 1")
        assertNull(ChessEngine.parseUciMove(pinnedBoard, "e5d6"))
    }

    @Test
    fun `pawn promotion generates four piece choices and detects checkmate`() {
        val board = ChessEngine.parseFen("6k1/4Pppp/8/8/8/8/8/4K3 w - - 0 1")
        val promoMoves = ChessEngine.legalMovesFrom(board, Square.fromAlgebraic("e7")!!)
        assertEquals(4, promoMoves.size)
        val queenPromo = ChessEngine.parseUciMove(board, "e7e8q")!!
        val san = ChessEngine.toSan(board, queenPromo)
        assertEquals("e8=Q#", san)
        val after = ChessEngine.applyMove(board, queenPromo)
        assertTrue(ChessEngine.isCheckmate(after))
        assertFalse(ChessEngine.isStalemate(after))
    }
}
