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
        Index(value = ["rating"])
    ]
)
data class PuzzleEntity(
    @PrimaryKey val id: String,
    val fen: String,
    val moves: String,
    val rating: Int,
    val themes: String,
    val gameUrl: String,
    val isSolved: Boolean = false,
    /**
     * Which download wrote this row. A refresh upserts rows under a new id and only deletes rows
     * with an older id once the whole archive has been imported, so a failed or stopped refresh
     * never shrinks the catalog.
     */
    @ColumnInfo(defaultValue = "0") val importId: Long = 0L,
    // Columns from the Lichess CSV that nothing reads. Imports leave them at 0 and "", which
    // SQLite stores in no payload bytes; dropping them would rewrite the multi-gigabyte table.
    val ratingDeviation: Int = 0,
    val popularity: Int = 0,
    val nbPlays: Int = 0,
    val openingTags: String = ""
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
    // The primary key's index already serves lookups by puzzleId.
    primaryKeys = ["puzzleId", "theme"],
    indices = [
        Index(value = ["theme"])
    ]
)
data class PuzzleThemeEntity(
    val puzzleId: String,
    val theme: String
)

/**
 * How many unsolved puzzles have [theme] at exactly [rating]. Summing a rating range of this small
 * table (a few hundred thousand rows) gives the Topics screen's per-theme counts in milliseconds,
 * where joining every puzzle's themes took minutes on a phone. An import writes it; a trigger
 * (see [AppDatabase]) takes each puzzle out as it is solved.
 */
@Entity(tableName = "theme_rating_counts", primaryKeys = ["theme", "rating"])
data class ThemeRatingCountEntity(
    val theme: String,
    val rating: Int,
    val unsolved: Int
)

/** Small key/value facts about the catalog, such as which import the theme counts belong to. */
@Entity(tableName = "catalog_meta")
data class CatalogMetaEntity(
    @PrimaryKey val key: String,
    val value: Long
)

/** One puzzle's rating and themes, read in rowid pages to rebuild [ThemeRatingCountEntity]. */
data class RatingThemesRow(val rowId: Long, val rating: Int, val themes: String)

/**
 * Separate persistent solved ledger so refreshing the Lichess puzzle catalog
 * never re-exposes previously solved puzzles. Lives in [ProgressDatabase].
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
 * Lives in [ProgressDatabase].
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

/** Totals over the whole rating history, computed in SQL. */
data class HistorySummary(
    val attempts: Int = 0,
    val cleanSolves: Int = 0,
    /** Highest-rated puzzle solved cleanly, or null before the first clean solve. */
    val hardestSolved: Int? = null,
    /** Average rating of the puzzles solved cleanly, or null before the first clean solve. */
    val avgSolvedRating: Int? = null
) {
    val accuracyPercent: Int
        get() = if (attempts > 0) ((cleanSolves * 100.0) / attempts).roundToInt() else 0
}

/** The user's rating before and after one rated attempt. */
data class RatingStep(val ratingBefore: Int, val ratingAfter: Int)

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
