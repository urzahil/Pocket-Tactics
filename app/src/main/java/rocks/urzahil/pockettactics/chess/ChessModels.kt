package rocks.urzahil.pockettactics.chess

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import rocks.urzahil.pockettactics.R

enum class PieceColor {
    WHITE, BLACK;

    fun opposite(): PieceColor = if (this == WHITE) BLACK else WHITE

    fun displayName(): String = if (this == WHITE) "White" else "Black"
}

enum class PieceType(val fenChar: Char, val sanSymbol: String, val uciPromoChar: Char) {
    PAWN('p', "", 'p'),
    KNIGHT('n', "N", 'n'),
    BISHOP('b', "B", 'b'),
    ROOK('r', "R", 'r'),
    QUEEN('q', "Q", 'q'),
    KING('k', "K", 'k');

    companion object {
        fun fromFenChar(c: Char): PieceType? = when (c.lowercaseChar()) {
            'p' -> PAWN
            'n' -> KNIGHT
            'b' -> BISHOP
            'r' -> ROOK
            'q' -> QUEEN
            'k' -> KING
            else -> null
        }

        fun fromUciPromo(c: Char): PieceType? = when (c.lowercaseChar()) {
            'q' -> QUEEN
            'r' -> ROOK
            'b' -> BISHOP
            'n' -> KNIGHT
            else -> null
        }
    }
}

data class Piece(val color: PieceColor, val type: PieceType) {
    fun toFenChar(): Char =
        if (color == PieceColor.WHITE) type.fenChar.uppercaseChar() else type.fenChar

    @DrawableRes
    fun drawableRes(): Int = when (color) {
        PieceColor.WHITE -> when (type) {
            PieceType.KING -> R.drawable.ic_piece_wk
            PieceType.QUEEN -> R.drawable.ic_piece_wq
            PieceType.ROOK -> R.drawable.ic_piece_wr
            PieceType.BISHOP -> R.drawable.ic_piece_wb
            PieceType.KNIGHT -> R.drawable.ic_piece_wn
            PieceType.PAWN -> R.drawable.ic_piece_wp
        }
        PieceColor.BLACK -> when (type) {
            PieceType.KING -> R.drawable.ic_piece_bk
            PieceType.QUEEN -> R.drawable.ic_piece_bq
            PieceType.ROOK -> R.drawable.ic_piece_br
            PieceType.BISHOP -> R.drawable.ic_piece_bb
            PieceType.KNIGHT -> R.drawable.ic_piece_bn
            PieceType.PAWN -> R.drawable.ic_piece_bp
        }
    }

    fun accessibleName(): String = "${color.displayName()} ${type.name.lowercase().replaceFirstChar { it.uppercase() }}"

    /** The piece's spoken name, e.g. "white knight", for screen readers. */
    @StringRes
    fun nameRes(): Int = when (color) {
        PieceColor.WHITE -> when (type) {
            PieceType.KING -> R.string.piece_white_king
            PieceType.QUEEN -> R.string.piece_white_queen
            PieceType.ROOK -> R.string.piece_white_rook
            PieceType.BISHOP -> R.string.piece_white_bishop
            PieceType.KNIGHT -> R.string.piece_white_knight
            PieceType.PAWN -> R.string.piece_white_pawn
        }
        PieceColor.BLACK -> when (type) {
            PieceType.KING -> R.string.piece_black_king
            PieceType.QUEEN -> R.string.piece_black_queen
            PieceType.ROOK -> R.string.piece_black_rook
            PieceType.BISHOP -> R.string.piece_black_bishop
            PieceType.KNIGHT -> R.string.piece_black_knight
            PieceType.PAWN -> R.string.piece_black_pawn
        }
    }
}

/**
 * 0-indexed chess square: file 0..7 ('a'..'h'), rank 0..7 ('1'..'8').
 */
data class Square(val file: Int, val rank: Int) {
    val index: Int get() = rank * 8 + file

    fun isValid(): Boolean = file in 0..7 && rank in 0..7

    fun toAlgebraic(): String = "${('a' + file)}${rank + 1}"

    companion object {
        fun fromIndex(index: Int): Square = Square(file = index % 8, rank = index / 8)

        fun fromAlgebraic(s: String): Square? {
            if (s.length != 2) return null
            val file = s[0] - 'a'
            val rank = s[1] - '1'
            if (file !in 0..7 || rank !in 0..7) return null
            return Square(file, rank)
        }
    }
}

data class CastlingRights(
    val whiteKingSide: Boolean = false,
    val whiteQueenSide: Boolean = false,
    val blackKingSide: Boolean = false,
    val blackQueenSide: Boolean = false
) {
    fun toFen(): String {
        val sb = StringBuilder()
        if (whiteKingSide) sb.append('K')
        if (whiteQueenSide) sb.append('Q')
        if (blackKingSide) sb.append('k')
        if (blackQueenSide) sb.append('q')
        return if (sb.isEmpty()) "-" else sb.toString()
    }

    companion object {
        fun fromFen(token: String): CastlingRights = CastlingRights(
            whiteKingSide = 'K' in token,
            whiteQueenSide = 'Q' in token,
            blackKingSide = 'k' in token,
            blackQueenSide = 'q' in token
        )
    }
}

data class ChessMove(
    val from: Square,
    val to: Square,
    val promotion: PieceType? = null
) {
    fun toUci(): String = buildString {
        append(from.toAlgebraic())
        append(to.toAlgebraic())
        if (promotion != null) append(promotion.uciPromoChar)
    }
}

data class BoardState(
    val pieces: List<Piece?>,
    val activeColor: PieceColor,
    val castlingRights: CastlingRights,
    val enPassantSquare: Square?,
    val halfMoveClock: Int = 0,
    val fullMoveNumber: Int = 1
) {
    fun pieceAt(square: Square): Piece? =
        if (square.isValid()) pieces[square.index] else null

    fun pieceAt(file: Int, rank: Int): Piece? =
        if (file in 0..7 && rank in 0..7) pieces[rank * 8 + file] else null

    fun kingSquare(color: PieceColor): Square? {
        for (i in 0 until 64) {
            val p = pieces[i]
            if (p != null && p.color == color && p.type == PieceType.KING) {
                return Square.fromIndex(i)
            }
        }
        return null
    }
}
