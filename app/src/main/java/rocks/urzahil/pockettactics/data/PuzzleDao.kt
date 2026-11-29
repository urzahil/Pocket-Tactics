package rocks.urzahil.pockettactics.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface PuzzleDao {

    @Query(
        """
        SELECT 
            COUNT(*) AS totalCount,
            SUM(CASE WHEN isSolved = 0 THEN 1 ELSE 0 END) AS unsolvedCount,
            SUM(CASE WHEN isSolved = 1 THEN 1 ELSE 0 END) AS solvedCount
        FROM puzzles
        """
    )
    fun observeStats(): Flow<DatabaseStats>

    @Query("SELECT MIN(rating) AS lowest, MAX(rating) AS highest FROM puzzles")
    fun observeRatingExtremes(): Flow<RatingExtremes>

    @Query("SELECT COUNT(*) FROM solved_puzzles")
    fun observeTotalSolvedHistoryCount(): Flow<Int>

    @Query(
        """
        SELECT pt.theme AS theme, COUNT(*) AS unsolvedCount
        FROM puzzle_themes pt
        INNER JOIN puzzles p ON p.id = pt.puzzleId
        WHERE p.isSolved = 0 AND p.rating BETWEEN :minRating AND :maxRating
        GROUP BY pt.theme
        ORDER BY unsolvedCount DESC
        """
    )
    fun observeThemeCounts(minRating: Int, maxRating: Int): Flow<List<ThemeCount>>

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
        """
        SELECT * FROM puzzles
        WHERE isSolved = 0
          AND rating BETWEEN :minRating AND :maxRating
          AND id != :excludeId
        ORDER BY RANDOM()
        LIMIT 1
        """
    )
    suspend fun getRandomUnsolvedPuzzle(
        minRating: Int,
        maxRating: Int,
        excludeId: String
    ): PuzzleEntity?

    @Query(
        """
        SELECT DISTINCT p.* FROM puzzles p
        INNER JOIN puzzle_themes pt ON p.id = pt.puzzleId
        WHERE p.isSolved = 0
          AND pt.theme IN (:themes)
          AND p.rating BETWEEN :minRating AND :maxRating
          AND p.id != :excludeId
        ORDER BY RANDOM()
        LIMIT 1
        """
    )
    suspend fun getRandomUnsolvedPuzzleByThemes(
        themes: List<String>,
        minRating: Int,
        maxRating: Int,
        excludeId: String
    ): PuzzleEntity?

    @Query("SELECT COUNT(*) FROM puzzles WHERE isSolved = 0")
    suspend fun countUnsolved(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPuzzles(puzzles: List<PuzzleEntity>)

    @Query("DELETE FROM puzzle_themes WHERE puzzleId IN (:puzzleIds)")
    suspend fun deleteThemesFor(puzzleIds: List<String>)

    @Query(
        "UPDATE puzzles SET isSolved = 1 " +
            "WHERE id IN (:puzzleIds) AND id IN (SELECT puzzleId FROM solved_puzzles)"
    )
    suspend fun restoreSolvedFlagsFor(puzzleIds: List<String>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPuzzleThemes(themes: List<PuzzleThemeEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSolvedRecord(record: SolvedPuzzleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRatingHistory(entry: RatingHistoryEntity)

    @Query("SELECT * FROM rating_history ORDER BY timestampEpochMs ASC, id ASC")
    fun observeRatingHistory(): Flow<List<RatingHistoryEntity>>

    @Query(
        """
        SELECT 
            primaryTheme AS theme,
            COUNT(*) AS attempts,
            SUM(CASE WHEN solvedCleanly = 1 THEN 1 ELSE 0 END) AS cleanSolves
        FROM rating_history
        GROUP BY primaryTheme
        ORDER BY attempts DESC
        LIMIT 8
        """
    )
    fun observeThemePerformance(): Flow<List<ThemePerformanceStats>>

    @Query("UPDATE puzzles SET isSolved = 1 WHERE id = :puzzleId")
    suspend fun markPuzzleFlagSolved(puzzleId: String)

    @Query("UPDATE puzzles SET isSolved = 1 WHERE id IN (SELECT puzzleId FROM solved_puzzles)")
    suspend fun syncSolvedFlagsFromHistory()

    @Transaction
    suspend fun markPuzzleSolved(
        puzzleId: String,
        solvedAtEpochMs: Long,
        mistakes: Int,
        usedHint: Boolean,
        rating: Int
    ) {
        insertSolvedRecord(
            SolvedPuzzleEntity(
                puzzleId = puzzleId,
                solvedAtEpochMs = solvedAtEpochMs,
                mistakes = mistakes,
                usedHint = usedHint,
                rating = rating
            )
        )
        markPuzzleFlagSolved(puzzleId)
    }

    /**
     * Upserts a batch of puzzles. Re-imported rows replace their old themes, and rows that are in
     * the solved ledger keep isSolved = 1 so they never resurface mid-refresh.
     * Keep batches under 999 rows: older SQLite versions cap a statement at 999 parameters.
     */
    @Transaction
    suspend fun insertBatchWithThemes(
        puzzles: List<PuzzleEntity>,
        themes: List<PuzzleThemeEntity>
    ) {
        val ids = puzzles.map { it.id }
        deleteThemesFor(ids)
        insertPuzzles(puzzles)
        insertPuzzleThemes(themes)
        restoreSolvedFlagsFor(ids)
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
