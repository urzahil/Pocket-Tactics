package rocks.urzahil.pockettactics.chess

import kotlin.math.abs

/**
 * Pure Kotlin chess rules engine supporting FEN parsing, strict legal move generation
 * (castling, en passant, promotion, pins), check/checkmate detection, UCI parsing, and SAN formatting.
 */
object ChessEngine {

    private val knightOffsets = arrayOf(
        -2 to -1, -2 to 1, -1 to -2, -1 to 2,
        1 to -2, 1 to 2, 2 to -1, 2 to 1
    )

    private val kingOffsets = arrayOf(
        -1 to -1, -1 to 0, -1 to 1,
        0 to -1, 0 to 1,
        1 to -1, 1 to 0, 1 to 1
    )

    private val diagonalDirs = arrayOf(-1 to -1, -1 to 1, 1 to -1, 1 to 1)
    private val orthogonalDirs = arrayOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)

    private val castlingFen = Regex("-|K?Q?k?q?")
    private val counterFen = Regex("\\d{1,4}")

    /**
     * Parses [fen], rejecting anything that is not a legal position description with
     * [IllegalArgumentException]: wrong rank widths, a missing or extra king, pawns on the first or
     * last rank, the side not to move in check, or malformed castling, en passant or move counters.
     * The two move counters may be left out.
     */
    fun parseFen(fen: String): BoardState {
        val parts = fen.trim().split(Regex("\\s+"))
        require(parts.size == 4 || parts.size == 6) { "Invalid FEN: $fen" }

        val board = MutableList<Piece?>(64) { null }
        val ranks = parts[0].split('/')
        require(ranks.size == 8) { "Invalid FEN board ranks: $fen" }

        for (fenRankIdx in 0 until 8) {
            val rank = 7 - fenRankIdx
            var file = 0
            var lastWasDigit = false
            for (ch in ranks[fenRankIdx]) {
                if (ch in '1'..'8') {
                    require(!lastWasDigit) { "Consecutive empty-square counts in $fen" }
                    file += ch.digitToInt()
                    lastWasDigit = true
                } else {
                    val type = PieceType.fromFenChar(ch)
                        ?: throw IllegalArgumentException("Unknown FEN piece '$ch' in $fen")
                    require(file < 8) { "Rank ${rank + 1} is wider than the board in $fen" }
                    require(type != PieceType.PAWN || rank in 1..6) { "Pawn on rank ${rank + 1} in $fen" }
                    val color = if (ch.isUpperCase()) PieceColor.WHITE else PieceColor.BLACK
                    board[rank * 8 + file] = Piece(color, type)
                    file++
                    lastWasDigit = false
                }
            }
            require(file == 8) { "Rank ${rank + 1} does not cover 8 files in $fen" }
        }
        for (color in PieceColor.entries) {
            require(board.count { it == Piece(color, PieceType.KING) } == 1) { "Need exactly one $color king in $fen" }
        }

        val activeColor = when (parts[1]) {
            "w" -> PieceColor.WHITE
            "b" -> PieceColor.BLACK
            else -> throw IllegalArgumentException("Invalid side to move in $fen")
        }
        require(castlingFen.matches(parts[2]) && parts[2].isNotEmpty()) { "Invalid castling rights in $fen" }
        val castling = CastlingRights.fromFen(parts[2])

        val enPassant = if (parts[3] == "-") {
            null
        } else {
            val square = Square.fromAlgebraic(parts[3])
            // Behind a pawn that just moved two squares: rank 6 when White moves, 3 when Black does.
            val expectedRank = if (activeColor == PieceColor.WHITE) 5 else 2
            require(square != null && square.rank == expectedRank) { "Invalid en passant square in $fen" }
            square
        }
        val counters = parts.drop(4)
        require(counters.all { counterFen.matches(it) }) { "Invalid move counters in $fen" }
        val halfMove = counters.getOrNull(0)?.toInt() ?: 0
        val fullMove = counters.getOrNull(1)?.toInt() ?: 1
        require(fullMove >= 1) { "Invalid full move number in $fen" }

        val state = BoardState(
            pieces = board,
            activeColor = activeColor,
            castlingRights = castling,
            enPassantSquare = enPassant,
            halfMoveClock = halfMove,
            fullMoveNumber = fullMove
        )
        require(!isKingInCheck(state, activeColor.opposite())) { "The side not to move is in check in $fen" }
        return state
    }

    fun isSquareAttackedBy(state: BoardState, target: Square, attacker: PieceColor): Boolean {
        // Pawn attacks
        val pawnSourceRank = if (attacker == PieceColor.WHITE) target.rank - 1 else target.rank + 1
        if (pawnSourceRank in 0..7) {
            for (df in intArrayOf(-1, 1)) {
                val p = state.pieceAt(target.file + df, pawnSourceRank)
                if (p != null && p.color == attacker && p.type == PieceType.PAWN) return true
            }
        }

        // Knight attacks
        for ((df, dr) in knightOffsets) {
            val p = state.pieceAt(target.file + df, target.rank + dr)
            if (p != null && p.color == attacker && p.type == PieceType.KNIGHT) return true
        }

        // King attacks
        for ((df, dr) in kingOffsets) {
            val p = state.pieceAt(target.file + df, target.rank + dr)
            if (p != null && p.color == attacker && p.type == PieceType.KING) return true
        }

        // Diagonal rays (Bishop / Queen)
        for ((df, dr) in diagonalDirs) {
            var f = target.file + df
            var r = target.rank + dr
            while (f in 0..7 && r in 0..7) {
                val p = state.pieceAt(f, r)
                if (p != null) {
                    if (p.color == attacker && (p.type == PieceType.BISHOP || p.type == PieceType.QUEEN)) {
                        return true
                    }
                    break
                }
                f += df
                r += dr
            }
        }

        // Orthogonal rays (Rook / Queen)
        for ((df, dr) in orthogonalDirs) {
            var f = target.file + df
            var r = target.rank + dr
            while (f in 0..7 && r in 0..7) {
                val p = state.pieceAt(f, r)
                if (p != null) {
                    if (p.color == attacker && (p.type == PieceType.ROOK || p.type == PieceType.QUEEN)) {
                        return true
                    }
                    break
                }
                f += df
                r += dr
            }
        }

        return false
    }

    fun isKingInCheck(state: BoardState, color: PieceColor): Boolean {
        val kingSq = state.kingSquare(color) ?: return false
        return isSquareAttackedBy(state, kingSq, color.opposite())
    }

    fun legalMoves(state: BoardState): List<ChessMove> {
        val pseudo = mutableListOf<ChessMove>()
        for (i in 0 until 64) {
            val piece = state.pieces[i] ?: continue
            if (piece.color != state.activeColor) continue
            generatePseudoLegalFrom(state, Square.fromIndex(i), piece, pseudo)
        }
        return pseudo.filter { move ->
            val next = applyMove(state, move)
            !isKingInCheck(next, state.activeColor)
        }
    }

    fun legalMovesFrom(state: BoardState, from: Square): List<ChessMove> {
        val piece = state.pieceAt(from) ?: return emptyList()
        if (piece.color != state.activeColor) return emptyList()
        val pseudo = mutableListOf<ChessMove>()
        generatePseudoLegalFrom(state, from, piece, pseudo)
        return pseudo.filter { move ->
            val next = applyMove(state, move)
            !isKingInCheck(next, state.activeColor)
        }
    }

    fun isCheckmate(state: BoardState): Boolean =
        isKingInCheck(state, state.activeColor) && legalMoves(state).isEmpty()

    fun isStalemate(state: BoardState): Boolean =
        !isKingInCheck(state, state.activeColor) && legalMoves(state).isEmpty()

    fun parseUciMove(state: BoardState, uci: String): ChessMove? {
        val trimmed = uci.trim().lowercase()
        if (trimmed.length < 4) return null
        val from = Square.fromAlgebraic(trimmed.substring(0, 2)) ?: return null
        val rawTo = Square.fromAlgebraic(trimmed.substring(2, 4)) ?: return null
        val promo = if (trimmed.length >= 5) PieceType.fromUciPromo(trimmed[4]) else null

        val legal = legalMovesFrom(state, from)
        // Direct match
        legal.firstOrNull { it.to == rawTo && it.promotion == promo }?.let { return it }

        // Handle Chess960 / Lichess king-onto-rook castling notation (e.g., e1h1 -> e1g1)
        val movingPiece = state.pieceAt(from)
        if (movingPiece?.type == PieceType.KING && from.file == 4) {
            val mappedTo = when {
                from.rank == 0 && rawTo == Square(7, 0) -> Square(6, 0)
                from.rank == 0 && rawTo == Square(0, 0) -> Square(2, 0)
                from.rank == 7 && rawTo == Square(7, 7) -> Square(6, 7)
                from.rank == 7 && rawTo == Square(0, 7) -> Square(2, 7)
                else -> null
            }
            if (mappedTo != null) {
                legal.firstOrNull { it.to == mappedTo }?.let { return it }
            }
        }
        return null
    }

    fun applyMove(state: BoardState, move: ChessMove): BoardState {
        val nextPieces = state.pieces.toMutableList()
        val movingPiece = nextPieces[move.from.index]
            ?: throw IllegalStateException("No piece at ${move.from.toAlgebraic()}")
        val capturedPiece = nextPieces[move.to.index]

        nextPieces[move.from.index] = null

        var nextEnPassant: Square? = null
        var isEnPassantCapture = false

        if (movingPiece.type == PieceType.PAWN) {
            // Double push creates en passant target square
            if (abs(move.to.rank - move.from.rank) == 2) {
                val midRank = (move.from.rank + move.to.rank) / 2
                nextEnPassant = Square(move.from.file, midRank)
            }
            // En passant capture removes the opponent pawn on the original rank
            if (move.to == state.enPassantSquare && move.from.file != move.to.file && capturedPiece == null) {
                val capturedPawnSq = Square(move.to.file, move.from.rank)
                nextPieces[capturedPawnSq.index] = null
                isEnPassantCapture = true
            }
        }

        // Handle castling rook displacement
        if (movingPiece.type == PieceType.KING && abs(move.to.file - move.from.file) == 2) {
            val rank = move.from.rank
            if (move.to.file == 6) {
                // King-side castling
                nextPieces[Square(5, rank).index] = nextPieces[Square(7, rank).index]
                nextPieces[Square(7, rank).index] = null
            } else if (move.to.file == 2) {
                // Queen-side castling
                nextPieces[Square(3, rank).index] = nextPieces[Square(0, rank).index]
                nextPieces[Square(0, rank).index] = null
            }
        }

        val placedPiece = if (move.promotion != null) {
            Piece(movingPiece.color, move.promotion)
        } else {
            movingPiece
        }
        nextPieces[move.to.index] = placedPiece

        // Update castling rights
        var wk = state.castlingRights.whiteKingSide
        var wq = state.castlingRights.whiteQueenSide
        var bk = state.castlingRights.blackKingSide
        var bq = state.castlingRights.blackQueenSide

        if (movingPiece.type == PieceType.KING) {
            if (movingPiece.color == PieceColor.WHITE) {
                wk = false; wq = false
            } else {
                bk = false; bq = false
            }
        }
        if (move.from == Square(7, 0) || move.to == Square(7, 0)) wk = false
        if (move.from == Square(0, 0) || move.to == Square(0, 0)) wq = false
        if (move.from == Square(7, 7) || move.to == Square(7, 7)) bk = false
        if (move.from == Square(0, 7) || move.to == Square(0, 7)) bq = false

        val nextHalfMove = if (movingPiece.type == PieceType.PAWN || capturedPiece != null || isEnPassantCapture) {
            0
        } else {
            state.halfMoveClock + 1
        }
        val nextFullMove = if (state.activeColor == PieceColor.BLACK) {
            state.fullMoveNumber + 1
        } else {
            state.fullMoveNumber
        }

        return BoardState(
            pieces = nextPieces,
            activeColor = state.activeColor.opposite(),
            castlingRights = CastlingRights(wk, wq, bk, bq),
            enPassantSquare = nextEnPassant,
            halfMoveClock = nextHalfMove,
            fullMoveNumber = nextFullMove
        )
    }

    /** Whether [move] takes a piece, en passant included (the captured pawn is not on [ChessMove.to]). */
    fun isCapture(state: BoardState, move: ChessMove): Boolean {
        if (state.pieceAt(move.to) != null) return true
        val piece = state.pieceAt(move.from) ?: return false
        return piece.type == PieceType.PAWN && move.to == state.enPassantSquare && move.from.file != move.to.file
    }

    /**
     * Converts a legal move into standard algebraic notation (SAN), e.g., "Nf6+", "Qxf7#", "O-O", "e8=Q".
     */
    fun toSan(state: BoardState, move: ChessMove): String {
        val piece = state.pieceAt(move.from) ?: return move.toUci()
        val after = applyMove(state, move)
        val checkSuffix = when {
            isCheckmate(after) -> "#"
            isKingInCheck(after, after.activeColor) -> "+"
            else -> ""
        }

        // Castling
        if (piece.type == PieceType.KING && abs(move.to.file - move.from.file) == 2) {
            return (if (move.to.file == 6) "O-O" else "O-O-O") + checkSuffix
        }

        val isCapture = isCapture(state, move)

        val sb = StringBuilder()
        if (piece.type == PieceType.PAWN) {
            if (isCapture) {
                sb.append(('a' + move.from.file))
                sb.append('x')
            }
            sb.append(move.to.toAlgebraic())
            if (move.promotion != null) {
                sb.append('=')
                sb.append(move.promotion.sanSymbol)
            }
        } else {
            sb.append(piece.type.sanSymbol)
            // Disambiguation when multiple identical pieces can reach move.to
            val rivals = legalMoves(state).filter { other ->
                other.from != move.from &&
                    other.to == move.to &&
                    state.pieceAt(other.from)?.type == piece.type
            }
            if (rivals.isNotEmpty()) {
                val sameFile = rivals.any { it.from.file == move.from.file }
                val sameRank = rivals.any { it.from.rank == move.from.rank }
                if (!sameFile) {
                    sb.append(('a' + move.from.file))
                } else if (!sameRank) {
                    sb.append(move.from.rank + 1)
                } else {
                    sb.append(move.from.toAlgebraic())
                }
            }
            if (isCapture) sb.append('x')
            sb.append(move.to.toAlgebraic())
        }
        sb.append(checkSuffix)
        return sb.toString()
    }

    private fun generatePseudoLegalFrom(
        state: BoardState,
        from: Square,
        piece: Piece,
        out: MutableList<ChessMove>
    ) {
        when (piece.type) {
            PieceType.PAWN -> generatePawnMoves(state, from, piece.color, out)
            PieceType.KNIGHT -> generateSteppingMoves(state, from, piece.color, knightOffsets, out)
            PieceType.BISHOP -> generateSlidingMoves(state, from, piece.color, diagonalDirs, out)
            PieceType.ROOK -> generateSlidingMoves(state, from, piece.color, orthogonalDirs, out)
            PieceType.QUEEN -> {
                generateSlidingMoves(state, from, piece.color, diagonalDirs, out)
                generateSlidingMoves(state, from, piece.color, orthogonalDirs, out)
            }
            PieceType.KING -> {
                generateSteppingMoves(state, from, piece.color, kingOffsets, out)
                generateCastlingMoves(state, from, piece.color, out)
            }
        }
    }

    private fun generatePawnMoves(
        state: BoardState,
        from: Square,
        color: PieceColor,
        out: MutableList<ChessMove>
    ) {
        val dir = if (color == PieceColor.WHITE) 1 else -1
        val startRank = if (color == PieceColor.WHITE) 1 else 6
        val promoRank = if (color == PieceColor.WHITE) 7 else 0

        val oneStep = Square(from.file, from.rank + dir)
        if (oneStep.isValid() && state.pieceAt(oneStep) == null) {
            addPawnMoveWithOptionalPromotion(from, oneStep, promoRank, out)
            if (from.rank == startRank) {
                val twoStep = Square(from.file, from.rank + 2 * dir)
                if (state.pieceAt(twoStep) == null) {
                    out.add(ChessMove(from, twoStep))
                }
            }
        }

        for (df in intArrayOf(-1, 1)) {
            val captureSq = Square(from.file + df, from.rank + dir)
            if (!captureSq.isValid()) continue
            val targetPiece = state.pieceAt(captureSq)
            val canCaptureNormal = targetPiece != null && targetPiece.color != color
            val canCaptureEnPassant = captureSq == state.enPassantSquare
            if (canCaptureNormal || canCaptureEnPassant) {
                addPawnMoveWithOptionalPromotion(from, captureSq, promoRank, out)
            }
        }
    }

    private fun addPawnMoveWithOptionalPromotion(
        from: Square,
        to: Square,
        promoRank: Int,
        out: MutableList<ChessMove>
    ) {
        if (to.rank == promoRank) {
            out.add(ChessMove(from, to, PieceType.QUEEN))
            out.add(ChessMove(from, to, PieceType.ROOK))
            out.add(ChessMove(from, to, PieceType.BISHOP))
            out.add(ChessMove(from, to, PieceType.KNIGHT))
        } else {
            out.add(ChessMove(from, to))
        }
    }

    private fun generateSteppingMoves(
        state: BoardState,
        from: Square,
        color: PieceColor,
        offsets: Array<Pair<Int, Int>>,
        out: MutableList<ChessMove>
    ) {
        for ((df, dr) in offsets) {
            val to = Square(from.file + df, from.rank + dr)
            if (!to.isValid()) continue
            val target = state.pieceAt(to)
            if (target == null || target.color != color) {
                out.add(ChessMove(from, to))
            }
        }
    }

    private fun generateSlidingMoves(
        state: BoardState,
        from: Square,
        color: PieceColor,
        dirs: Array<Pair<Int, Int>>,
        out: MutableList<ChessMove>
    ) {
        for ((df, dr) in dirs) {
            var f = from.file + df
            var r = from.rank + dr
            while (f in 0..7 && r in 0..7) {
                val to = Square(f, r)
                val target = state.pieceAt(to)
                if (target == null) {
                    out.add(ChessMove(from, to))
                } else {
                    if (target.color != color) {
                        out.add(ChessMove(from, to))
                    }
                    break
                }
                f += df
                r += dr
            }
        }
    }

    private fun generateCastlingMoves(
        state: BoardState,
        from: Square,
        color: PieceColor,
        out: MutableList<ChessMove>
    ) {
        val rank = if (color == PieceColor.WHITE) 0 else 7
        if (from != Square(4, rank)) return
        val enemy = color.opposite()
        if (isSquareAttackedBy(state, from, enemy)) return

        val canKingSide = if (color == PieceColor.WHITE) state.castlingRights.whiteKingSide else state.castlingRights.blackKingSide
        if (canKingSide) {
            val rook = state.pieceAt(7, rank)
            if (rook?.type == PieceType.ROOK && rook.color == color &&
                state.pieceAt(5, rank) == null &&
                state.pieceAt(6, rank) == null &&
                !isSquareAttackedBy(state, Square(5, rank), enemy) &&
                !isSquareAttackedBy(state, Square(6, rank), enemy)
            ) {
                out.add(ChessMove(from, Square(6, rank)))
            }
        }

        val canQueenSide = if (color == PieceColor.WHITE) state.castlingRights.whiteQueenSide else state.castlingRights.blackQueenSide
        if (canQueenSide) {
            val rook = state.pieceAt(0, rank)
            if (rook?.type == PieceType.ROOK && rook.color == color &&
                state.pieceAt(1, rank) == null &&
                state.pieceAt(2, rank) == null &&
                state.pieceAt(3, rank) == null &&
                !isSquareAttackedBy(state, Square(3, rank), enemy) &&
                !isSquareAttackedBy(state, Square(2, rank), enemy)
            ) {
                out.add(ChessMove(from, Square(2, rank)))
            }
        }
    }
}
