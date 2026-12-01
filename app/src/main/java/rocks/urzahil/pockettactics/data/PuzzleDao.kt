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

    /** Reads only the solved rows of the covering index, so it stays cheap to re-run. */
    @Query("SELECT COUNT(*) FROM puzzles WHERE isSolved = 1")
    fun observeSolvedCount(): Flow<Int>

    // Four scalar seeks against each end of isSolved=0 and isSolved=1 in the covering index,
    // avoiding a separate rating-only index across 6M rows.
    @Query(
        """
        SELECT
            CASE
                WHEN min0 IS NULL THEN min1
                WHEN min1 IS NULL THEN min0
                WHEN min0 < min1 THEN min0
                ELSE min1
            END AS lowest,
            CASE
                WHEN max0 IS NULL THEN max1
                WHEN max1 IS NULL THEN max0
                WHEN max0 > max1 THEN max0
                ELSE max1
            END AS highest
        FROM (
            SELECT
                (SELECT MIN(rating) FROM puzzles WHERE isSolved = 0) AS min0,
                (SELECT MIN(rating) FROM puzzles WHERE isSolved = 1) AS min1,
                (SELECT MAX(rating) FROM puzzles WHERE isSolved = 0) AS max0,
                (SELECT MAX(rating) FROM puzzles WHERE isSolved = 1) AS max1
        )
        """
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

    /** Instant unsolved count for a single theme from precomputed theme_rating_counts. */
    @Query(
        """
        SELECT COALESCE(SUM(unsolved), 0)
        FROM theme_rating_counts
        WHERE theme = :theme AND rating BETWEEN :minRating AND :maxRating
        """
    )
    fun observeMatchingUnsolvedCountForTheme(theme: String, minRating: Int, maxRating: Int): Flow<Int>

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

    /**
     * Covering-index count of unsolved puzzles matching any theme in [maskLo]/[maskHi].
     * Scans only the compact `(isSolved, rating, themeMaskLo, themeMaskHi)` index without touching
     * the main table or joining a 24M-row theme table.
     */
    @Query(
        """
        SELECT COUNT(*) FROM puzzles
        WHERE isSolved = 0
          AND rating BETWEEN :minRating AND :maxRating
          AND ((themeMaskLo & :maskLo) != 0 OR (themeMaskHi & :maskHi) != 0)
        """
    )
    fun observeMatchingUnsolvedCountByThemeMask(
        maskLo: Long,
        maskHi: Long,
        minRating: Int,
        maxRating: Int
    ): Flow<Int>

    @Query("SELECT * FROM theme_dict ORDER BY bitIndex")
    suspend fun getAllThemeDict(): List<ThemeDictEntity>

    @Query("SELECT * FROM theme_dict ORDER BY bitIndex")
    fun observeThemeDict(): Flow<List<ThemeDictEntity>>

    @Query("SELECT * FROM theme_dict WHERE theme IN (:themes)")
    suspend fun getThemeDictByNames(themes: List<String>): List<ThemeDictEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertThemeDict(entries: List<ThemeDictEntity>)

    @Query("UPDATE theme_dict SET isRare = 0")
    suspend fun clearRareThemeFlags()

    @Query("UPDATE theme_dict SET isRare = 1 WHERE bitIndex IN (:rareBitIndices)")
    suspend fun markRareThemeFlags(rareBitIndices: List<Int>)

    @Query("DELETE FROM rare_puzzle_themes")
    suspend fun clearRarePuzzleThemes()

    @Query(
        """
        INSERT OR IGNORE INTO rare_puzzle_themes (themeId, puzzleRowId)
        SELECT :bitIndex, rowid FROM puzzles
        WHERE (:bitIndex < ${ThemeBits.LO_BITS} AND (themeMaskLo & (1 << :bitIndex)) != 0)
           OR (:bitIndex >= ${ThemeBits.LO_BITS} AND (themeMaskHi & (1 << (:bitIndex - ${ThemeBits.LO_BITS}))) != 0)
        """
    )
    suspend fun populateRareTheme(bitIndex: Int)

    /** Rebuilds the compact rare-theme inverted index for themes below [ThemeBits.RARE_THEME_THRESHOLD]. */
    @Transaction
    suspend fun rebuildRareThemes(rareBitIndices: List<Int>) {
        clearRarePuzzleThemes()
        clearRareThemeFlags()
        if (rareBitIndices.isNotEmpty()) {
            markRareThemeFlags(rareBitIndices)
            for (bit in rareBitIndices) {
                populateRareTheme(bit)
            }
        }
    }

    @Query(
        "SELECT (SELECT MIN(rowid) FROM puzzles) AS lowest, " +
            "(SELECT MAX(rowid) FROM puzzles) AS highest"
    )
    suspend fun getRowIdRange(): RowIdRange

    /**
     * The first unsolved puzzle in the filter whose rowid lies in [fromRowId]..[toRowId], in rowid
     * order. Started from a random rowid it picks a random puzzle while reading only the rows up to
     * the first match; ORDER BY RANDOM() would read every matching row. The unary + keeps SQLite
     * from using the covering index, which would make it read and sort the whole range.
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

    /** As [findFirstUnsolvedPuzzle], checking theme membership in-place via the bitmask. */
    @Query(
        """
        SELECT * FROM puzzles
        WHERE rowid BETWEEN :fromRowId AND :toRowId
          AND +isSolved = 0
          AND +rating BETWEEN :minRating AND :maxRating
          AND ((+themeMaskLo & :maskLo) != 0 OR (+themeMaskHi & :maskHi) != 0)
          AND id NOT IN (:excludeIds)
        ORDER BY rowid
        LIMIT 1
        """
    )
    suspend fun findFirstUnsolvedPuzzleByThemeMask(
        fromRowId: Long,
        toRowId: Long,
        maskLo: Long,
        maskHi: Long,
        minRating: Int,
        maxRating: Int,
        excludeIds: List<String>
    ): PuzzleEntity?

    /**
     * Unsolved puzzles in the rating range, counted only up to [cap]. Reads at most [cap] entries
     * of the covering index, so it tells cheaply whether the range is sparse.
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

    /**
     * As [findFirstUnsolvedPuzzle], for a sparse rating range: reads the covering index and sorts
     * its few matches, instead of walking rowids past millions of non-matching rows.
     */
    @Query(
        """
        SELECT * FROM puzzles INDEXED BY index_puzzles_isSolved_rating_themeMaskLo_themeMaskHi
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

    /**
     * As [findFirstUnsolvedInSparseRating], filtering themes directly inside the covering index
     * before fetching any row from `puzzles`.
     */
    @Query(
        """
        SELECT * FROM puzzles INDEXED BY index_puzzles_isSolved_rating_themeMaskLo_themeMaskHi
        WHERE isSolved = 0
          AND rating BETWEEN :minRating AND :maxRating
          AND ((themeMaskLo & :maskLo) != 0 OR (themeMaskHi & :maskHi) != 0)
          AND rowid BETWEEN :fromRowId AND :toRowId
          AND id NOT IN (:excludeIds)
        ORDER BY rowid
        LIMIT 1
        """
    )
    suspend fun findFirstUnsolvedInSparseRatingByThemeMask(
        fromRowId: Long,
        toRowId: Long,
        maskLo: Long,
        maskHi: Long,
        minRating: Int,
        maxRating: Int,
        excludeIds: List<String>
    ): PuzzleEntity?

    /**
     * For rare themes (all selected themes have [ThemeDictEntity.isRare] = true): seeks directly
     * into `rare_puzzle_themes` at `(themeId, fromRowId)` and jumps to `puzzles` by integer rowid.
     */
    @Query(
        """
        SELECT p.* FROM rare_puzzle_themes rt CROSS JOIN puzzles p ON p.rowid = rt.puzzleRowId
        WHERE rt.themeId IN (:themeIds)
          AND rt.puzzleRowId BETWEEN :fromRowId AND :toRowId
          AND p.isSolved = 0
          AND p.rating BETWEEN :minRating AND :maxRating
          AND p.id NOT IN (:excludeIds)
        ORDER BY rt.puzzleRowId
        LIMIT 1
        """
    )
    suspend fun findFirstUnsolvedWithRareThemes(
        fromRowId: Long,
        toRowId: Long,
        themeIds: List<Int>,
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

    /** Upserts a batch of puzzles and any newly assigned theme dictionary entries in one transaction. */
    @Transaction
    suspend fun insertBatch(
        puzzles: List<PuzzleEntity>,
        newThemeDictEntries: List<ThemeDictEntity> = emptyList()
    ) {
        if (newThemeDictEntries.isNotEmpty()) insertThemeDict(newThemeDictEntries)
        insertPuzzles(puzzles)
    }

    @Query("DELETE FROM puzzles WHERE importId != :currentImportId")
    suspend fun deletePuzzlesOfOtherImports(currentImportId: Long): Int

    /**
     * Removes puzzles that the latest complete download no longer contains. Call only after the
     * whole archive was imported under [currentImportId]. The solved ledger is untouched.
     */
    @Transaction
    suspend fun pruneCatalogToImport(currentImportId: Long): Int =
        deletePuzzlesOfOtherImports(currentImportId)
}
