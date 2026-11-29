package rocks.urzahil.pockettactics.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import rocks.urzahil.pockettactics.chess.PieceColor
import rocks.urzahil.pockettactics.ui.theme.ChessBoardPalette
import rocks.urzahil.pockettactics.ui.theme.SlateBoardPalette
import rocks.urzahil.pockettactics.ui.theme.TournamentBoardPalette
import rocks.urzahil.pockettactics.ui.theme.WalnutBoardPalette
import kotlin.math.pow
import kotlin.math.roundToInt

@Entity(
    tableName = "puzzles",
    indices = [
        Index(value = ["isSolved", "rating"]),
        Index(value = ["rating"]),
        Index(value = ["popularity"])
    ]
)
data class PuzzleEntity(
    @PrimaryKey val id: String,
    val fen: String,
    val moves: String,
    val rating: Int,
    val ratingDeviation: Int,
    val popularity: Int,
    val nbPlays: Int,
    val themes: String,
    val gameUrl: String,
    val openingTags: String,
    val isSolved: Boolean = false,
    /**
     * Which download wrote this row. A refresh upserts rows under a new id and only deletes rows
     * with an older id once the whole archive has been imported, so a failed or stopped refresh
     * never shrinks the catalog.
     */
    @ColumnInfo(defaultValue = "0") val importId: Long = 0L
) {
    fun moveList(): List<String> = moves.trim().split(' ').filter { it.isNotEmpty() }

    fun themeList(): List<String> = themes.trim().split(' ').filter { it.isNotEmpty() }

    /**
     * In Lichess puzzles, FEN is the position BEFORE moves[0] (the opponent's setup blunder).
     * Therefore, the player who solves the puzzle is the OPPOSITE color of FEN's active color.
     */
    fun playerColor(): PieceColor {
        val parts = fen.trim().split(' ')
        val fenActiveIsBlack = parts.getOrNull(1) == "b"
        return if (fenActiveIsBlack) PieceColor.WHITE else PieceColor.BLACK
    }

    fun primaryThemeKey(): String =
        ThemeFormatter.sortThemesForDisplay(themeList()).firstOrNull() ?: "tactics"
}

@Entity(
    tableName = "puzzle_themes",
    primaryKeys = ["puzzleId", "theme"],
    indices = [
        Index(value = ["theme"]),
        Index(value = ["puzzleId"])
    ]
)
data class PuzzleThemeEntity(
    val puzzleId: String,
    val theme: String
)

/**
 * Separate persistent solved ledger so refreshing the Lichess puzzle catalog
 * never re-exposes previously solved puzzles.
 */
@Entity(tableName = "solved_puzzles")
data class SolvedPuzzleEntity(
    @PrimaryKey val puzzleId: String,
    val solvedAtEpochMs: Long,
    val mistakes: Int,
    val usedHint: Boolean,
    val rating: Int
)

/**
 * Chronological record of user's tactical rating changes after each completed/attempted puzzle.
 */
@Entity(
    tableName = "rating_history",
    indices = [
        Index(value = ["timestampEpochMs"]),
        Index(value = ["primaryTheme"])
    ]
)
data class RatingHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val puzzleId: String,
    val timestampEpochMs: Long,
    val ratingBefore: Int,
    val ratingAfter: Int,
    val ratingDelta: Int,
    val puzzleRating: Int,
    val solvedCleanly: Boolean,
    val usedHint: Boolean,
    val mistakes: Int,
    val primaryTheme: String
)

data class DatabaseStats(
    val totalCount: Int = 0,
    val unsolvedCount: Int = 0,
    val solvedCount: Int = 0
)

data class ThemeCount(
    val theme: String,
    val unsolvedCount: Int
)

data class ThemePerformanceStats(
    val theme: String,
    val attempts: Int,
    val cleanSolves: Int
) {
    val accuracyPercent: Int
        get() = if (attempts > 0) ((cleanSolves * 100.0) / attempts).roundToInt() else 0
}

enum class BoardStyle(val storageKey: String) {
    WALNUT("walnut"),
    TOURNAMENT("tournament"),
    SLATE("slate");

    fun palette(): ChessBoardPalette = when (this) {
        WALNUT -> WalnutBoardPalette
        TOURNAMENT -> TournamentBoardPalette
        SLATE -> SlateBoardPalette
    }

    companion object {
        fun fromKey(key: String?): BoardStyle =
            entries.firstOrNull { it.storageKey == key } ?: WALNUT
    }
}

/**
 * Standard Elo rating updater for chess puzzles.
 */
object EloRatingCalculator {
    const val INITIAL_RATING = 1500
    private const val K_FACTOR = 32.0
    private const val MIN_RATING = 400
    private const val MAX_RATING = 3500

    fun computeNewRating(
        userRating: Int,
        puzzleRating: Int,
        solvedCleanly: Boolean
    ): Pair<Int, Int> {
        val expected = 1.0 / (1.0 + 10.0.pow((puzzleRating - userRating) / 400.0))
        val actual = if (solvedCleanly) 1.0 else 0.0
        var delta = (K_FACTOR * (actual - expected)).roundToInt()
        // Guarantee at least +1 on clean solve and -1 on miss so feedback feels responsive
        if (solvedCleanly && delta < 1) delta = 1
        if (!solvedCleanly && delta > -1) delta = -1
        val next = (userRating + delta).coerceIn(MIN_RATING, MAX_RATING)
        return next to (next - userRating)
    }
}
