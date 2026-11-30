package rocks.urzahil.pockettactics.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface PuzzleDao {

    companion object {
        const val MAX_IDS_PER_STATEMENT = 500

        const val KEY_CATALOG_GENERATION = "catalog_generation"
        const val KEY_THEME_COUNTS_FOR = "theme_counts_for"

        private const val THEME_COUNTS_READY =
            "SELECT COALESCE((SELECT value FROM catalog_meta WHERE `key` = '$KEY_THEME_COUNTS_FOR'), -1) = " +
                "COALESCE((SELECT value FROM catalog_meta WHERE `key` = '$KEY_CATALOG_GENERATION'), 0)"
    }

    /** Reads the whole table, so call it only when the catalog's size may have changed. */
    @Query("SELECT COUNT(*) FROM puzzles")
    suspend fun countPuzzles(): Int

    /** Reads only the solved rows of the isSolved/rating index, so it stays cheap to re-run. */
    @Query("SELECT COUNT(*) FROM puzzles WHERE isSolved = 1")
    fun observeSolvedCount(): Flow<Int>

    // Two subqueries, so SQLite reads each end of the rating index instead of scanning all of it.
    @Query(
        "SELECT (SELECT MIN(rating) FROM puzzles) AS lowest, " +
            "(SELECT MAX(rating) FROM puzzles) AS highest"
    )
    fun observeRatingExtremes(): Flow<RatingExtremes>

    /**
     * Unsolved puzzles per theme in the rating range, from the precomputed theme_rating_counts.
     * Only meaningful while [observeThemeCountsReady] is true.
     */
    @Query(
        """
        SELECT theme, SUM(unsolved) AS unsolvedCount
        FROM theme_rating_counts
        WHERE rating BETWEEN :minRating AND :maxRating
        GROUP BY theme
        HAVING unsolvedCount > 0
        ORDER BY unsolvedCount DESC
        """
    )
    fun observeThemeCounts(minRating: Int, maxRating: Int): Flow<List<ThemeCount>>

    /** Whether theme_rating_counts was built for the catalog as it is now. */
    @Query(THEME_COUNTS_READY)
    fun observeThemeCountsReady(): Flow<Boolean>

    @Query(THEME_COUNTS_READY)
    suspend fun themeCountsReady(): Boolean

    /** Bumped when an import starts changing the catalog; the theme counts are stale until rebuilt. */
    @Query(
        "INSERT OR REPLACE INTO catalog_meta (`key`, value) VALUES ('$KEY_CATALOG_GENERATION', " +
            "COALESCE((SELECT value FROM catalog_meta WHERE `key` = '$KEY_CATALOG_GENERATION'), 0) + 1)"
    )
    suspend fun bumpCatalogGeneration()

    @Query("SELECT COALESCE((SELECT value FROM catalog_meta WHERE `key` = '$KEY_CATALOG_GENERATION'), 0)")
    suspend fun catalogGeneration(): Long

    /** Unsolved puzzles after [afterRowId] in rowid order; the unary + keeps it a rowid walk. */
    @Query(
        "SELECT rowid AS rowId, rating, themes FROM puzzles " +
            "WHERE rowid > :afterRowId AND +isSolved = 0 ORDER BY rowid LIMIT :limit"
    )
    suspend fun unsolvedRatingThemesAfter(afterRowId: Long, limit: Int): List<RatingThemesRow>

    /** Solved puzzles' theme rows, for correcting a theme count rebuild (see ThemeCountsBuilder). */
    @Query("SELECT rowid AS rowId, rating, themes FROM puzzles WHERE isSolved = 1")
    suspend fun solvedRatingThemes(): List<RatingThemesRow>

    @Query("SELECT COUNT(*) FROM puzzles WHERE isSolved = 1")
    suspend fun countSolved(): Int

    @Query("DELETE FROM theme_rating_counts")
    suspend fun clearThemeCounts()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertThemeCounts(counts: List<ThemeRatingCountEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCatalogMeta(entry: CatalogMetaEntity)

    /** Swaps in theme counts built for catalog generation [builtFor]. */
    @Transaction
    suspend fun replaceThemeCounts(counts: List<ThemeRatingCountEntity>, builtFor: Long) {
        clearThemeCounts()
        insertThemeCounts(counts)
        insertCatalogMeta(CatalogMetaEntity(KEY_THEME_COUNTS_FOR, builtFor))
    }

    /**
     * As [replaceThemeCounts], but only while exactly [solvedCount] puzzles are solved; returns
     * whether it swapped. Puzzles are only ever marked solved, so an equal count means none was
     * solved since the caller read it.
     */
    @Transaction
    suspend fun replaceThemeCountsIfSolvedCount(
        counts: List<ThemeRatingCountEntity>,
        builtFor: Long,
        solvedCount: Int
    ): Boolean {
        if (countSolved() != solvedCount) return false
        replaceThemeCounts(counts, builtFor)
        return true
    }

    @Query(
        """
        SELECT COUNT(*) FROM puzzles
        WHERE isSolved = 0
          AND rating BETWEEN :minRating AND :maxRating
        """
    )
    fun observeMatchingUnsolvedCount(minRating: Int, maxRating: Int): Flow<Int>

    @Query(
        """
        SELECT COUNT(DISTINCT p.id) FROM puzzles p
        INNER JOIN puzzle_themes pt ON p.id = pt.puzzleId
        WHERE p.isSolved = 0
          AND pt.theme IN (:themes)
          AND p.rating BETWEEN :minRating AND :maxRating
        """
    )
    fun observeMatchingUnsolvedCountByThemes(
        themes: List<String>,
        minRating: Int,
        maxRating: Int
    ): Flow<Int>

    @Query(
        "SELECT (SELECT MIN(rowid) FROM puzzles) AS lowest, " +
            "(SELECT MAX(rowid) FROM puzzles) AS highest"
    )
    suspend fun getRowIdRange(): RowIdRange

    /**
     * The first unsolved puzzle in the filter whose rowid lies in [fromRowId]..[toRowId], in rowid
     * order. Started from a random rowid it picks a random puzzle while reading only the rows up to
     * the first match; ORDER BY RANDOM() would read every matching row. The unary + keeps SQLite
     * from using the isSolved/rating index, which would make it read and sort the whole range.
     */
    @Query(
        """
        SELECT * FROM puzzles
        WHERE rowid BETWEEN :fromRowId AND :toRowId
          AND +isSolved = 0
          AND +rating BETWEEN :minRating AND :maxRating
          AND id NOT IN (:excludeIds)
        ORDER BY rowid
        LIMIT 1
        """
    )
    suspend fun findFirstUnsolvedPuzzle(
        fromRowId: Long,
        toRowId: Long,
        minRating: Int,
        maxRating: Int,
        excludeIds: List<String>
    ): PuzzleEntity?

    /** As [findFirstUnsolvedPuzzle], limited to puzzles with at least one of [themes]. */
    @Query(
        """
        SELECT * FROM puzzles p
        WHERE p.rowid BETWEEN :fromRowId AND :toRowId
          AND +p.isSolved = 0
          AND +p.rating BETWEEN :minRating AND :maxRating
          AND p.id NOT IN (:excludeIds)
          AND EXISTS (
            SELECT 1 FROM puzzle_themes pt
            WHERE pt.puzzleId = p.id AND pt.theme IN (:themes)
          )
        ORDER BY p.rowid
        LIMIT 1
        """
    )
    suspend fun findFirstUnsolvedPuzzleByThemes(
        fromRowId: Long,
        toRowId: Long,
        themes: List<String>,
        minRating: Int,
        maxRating: Int,
        excludeIds: List<String>
    ): PuzzleEntity?

    /**
     * Unsolved puzzles in the rating range, counted only up to [cap]. Reads at most [cap] entries
     * of the isSolved/rating index, so it tells cheaply whether the range is sparse.
     */
    @Query(
        """
        SELECT COUNT(*) FROM (
          SELECT 1 FROM puzzles
          WHERE isSolved = 0 AND rating BETWEEN :minRating AND :maxRating
          LIMIT :cap
        )
        """
    )
    suspend fun countUnsolvedInRatingCapped(minRating: Int, maxRating: Int, cap: Int): Int

    /** Theme rows for any of [themes], solved or not, counted only up to [cap]. */
    @Query(
        """
        SELECT COUNT(*) FROM (
          SELECT 1 FROM puzzle_themes WHERE theme IN (:themes) LIMIT :cap
        )
        """
    )
    suspend fun countThemeRowsCapped(themes: List<String>, cap: Int): Int

    /**
     * As [findFirstUnsolvedPuzzle], for a sparse rating range: reads the isSolved/rating index
     * and sorts its few matches, instead of walking rowids past millions of non-matching rows.
     */
    @Query(
        """
        SELECT * FROM puzzles INDEXED BY index_puzzles_isSolved_rating
        WHERE isSolved = 0
          AND rating BETWEEN :minRating AND :maxRating
          AND rowid BETWEEN :fromRowId AND :toRowId
          AND id NOT IN (:excludeIds)
        ORDER BY rowid
        LIMIT 1
        """
    )
    suspend fun findFirstUnsolvedInSparseRating(
        fromRowId: Long,
        toRowId: Long,
        minRating: Int,
        maxRating: Int,
        excludeIds: List<String>
    ): PuzzleEntity?

    /** As [findFirstUnsolvedInSparseRating], limited to puzzles with at least one of [themes]. */
    @Query(
        """
        SELECT * FROM puzzles p INDEXED BY index_puzzles_isSolved_rating
        WHERE p.isSolved = 0
          AND p.rating BETWEEN :minRating AND :maxRating
          AND p.rowid BETWEEN :fromRowId AND :toRowId
          AND p.id NOT IN (:excludeIds)
          AND EXISTS (
            SELECT 1 FROM puzzle_themes pt
            WHERE pt.puzzleId = p.id AND pt.theme IN (:themes)
          )
        ORDER BY p.rowid
        LIMIT 1
        """
    )
    suspend fun findFirstUnsolvedInSparseRatingByThemes(
        fromRowId: Long,
        toRowId: Long,
        themes: List<String>,
        minRating: Int,
        maxRating: Int,
        excludeIds: List<String>
    ): PuzzleEntity?

    /**
     * As [findFirstUnsolvedPuzzleByThemes], for rare themes: starts from the theme index
     * (CROSS JOIN keeps SQLite from reordering the join) and looks up each of its few puzzles.
     */
    @Query(
        """
        SELECT p.* FROM puzzle_themes pt CROSS JOIN puzzles p ON p.id = pt.puzzleId
        WHERE pt.theme IN (:themes)
          AND p.isSolved = 0
          AND p.rating BETWEEN :minRating AND :maxRating
          AND p.rowid BETWEEN :fromRowId AND :toRowId
          AND p.id NOT IN (:excludeIds)
        ORDER BY p.rowid
        LIMIT 1
        """
    )
    suspend fun findFirstUnsolvedWithRareThemes(
        fromRowId: Long,
        toRowId: Long,
        themes: List<String>,
        minRating: Int,
        maxRating: Int,
        excludeIds: List<String>
    ): PuzzleEntity?

    @Query("SELECT * FROM puzzles WHERE id = :puzzleId")
    suspend fun getPuzzleById(puzzleId: String): PuzzleEntity?

    @Query("SELECT EXISTS (SELECT 1 FROM puzzles WHERE isSolved = 0)")
    suspend fun hasUnsolved(): Boolean

    @Query("SELECT EXISTS (SELECT 1 FROM puzzles)")
    suspend fun hasAnyPuzzle(): Boolean

    /** Cheap, unlike counting: reads one index entry. */
    @Query("SELECT EXISTS (SELECT 1 FROM puzzles)")
    fun observeHasAnyPuzzle(): Flow<Boolean>

    @Query("SELECT EXISTS (SELECT 1 FROM puzzles WHERE isSolved = 0)")
    fun observeHasUnsolved(): Flow<Boolean>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPuzzles(puzzles: List<PuzzleEntity>)

    @Query("DELETE FROM puzzle_themes WHERE puzzleId IN (:puzzleIds)")
    suspend fun deleteThemesFor(puzzleIds: List<String>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPuzzleThemes(themes: List<PuzzleThemeEntity>)

    @Query("UPDATE puzzles SET isSolved = 1 WHERE id = :puzzleId")
    suspend fun markPuzzleFlagSolved(puzzleId: String)

    /** Keep the list under 999 ids: older SQLite versions cap a statement at 999 parameters. */
    @Query("UPDATE puzzles SET isSolved = 1 WHERE id IN (:puzzleIds) AND isSolved = 0")
    suspend fun markSolved(puzzleIds: List<String>)

    /** Sets isSolved on every puzzle in [puzzleIds], in one transaction so observers re-read once. */
    @Transaction
    suspend fun markAllSolved(puzzleIds: List<String>) {
        puzzleIds.chunked(MAX_IDS_PER_STATEMENT).forEach { markSolved(it) }
    }

    /**
     * Upserts a batch of puzzles, whose isSolved flags the caller has already set from the solved
     * ledger. [replaceThemes] removes the themes re-imported rows had before; an import into an
     * empty catalog skips that lookup, since no row has any yet.
     * Keep batches under 999 rows: older SQLite versions cap a statement at 999 parameters.
     */
    @Transaction
    suspend fun insertBatchWithThemes(
        puzzles: List<PuzzleEntity>,
        themes: List<PuzzleThemeEntity>,
        replaceThemes: Boolean = true
    ) {
        if (replaceThemes) deleteThemesFor(puzzles.map { it.id })
        insertPuzzles(puzzles)
        insertPuzzleThemes(themes)
    }

    @Query(
        "DELETE FROM puzzle_themes WHERE puzzleId IN " +
            "(SELECT id FROM puzzles WHERE importId != :currentImportId)"
    )
    suspend fun deleteThemesOfOtherImports(currentImportId: Long)

    @Query("DELETE FROM puzzles WHERE importId != :currentImportId")
    suspend fun deletePuzzlesOfOtherImports(currentImportId: Long): Int

    /**
     * Removes puzzles that the latest complete download no longer contains. Call only after the
     * whole archive was imported under [currentImportId]. The solved ledger is untouched.
     */
    @Transaction
    suspend fun pruneCatalogToImport(currentImportId: Long): Int {
        deleteThemesOfOtherImports(currentImportId)
        return deletePuzzlesOfOtherImports(currentImportId)
    }
}
