package rocks.urzahil.pockettactics.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/**
 * The user's own progress: which puzzles they solved and how their rating moved. Kept apart from
 * the multi-gigabyte puzzle catalog ([AppDatabase]) so it stays small enough for cloud backup
 * (see res/xml/data_extraction_rules.xml) and is never dropped along with the catalog.
 *
 * It has no destructive fallback: a schema change without a migration fails loudly instead of
 * wiping the user's history.
 */
@Database(
    entities = [
        SolvedPuzzleEntity::class,
        RatingHistoryEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class ProgressDatabase : RoomDatabase() {
    abstract fun progressDao(): ProgressDao

    companion object {
        const val FILE_NAME = "user_progress.db"

        @Volatile
        private var INSTANCE: ProgressDatabase? = null

        fun getInstance(context: Context): ProgressDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    ProgressDatabase::class.java,
                    FILE_NAME
                )
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

@Dao
interface ProgressDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSolvedRecord(record: SolvedPuzzleEntity)

    /** Returns the new row's id. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRatingHistory(entry: RatingHistoryEntity): Long

    /** Whether [puzzleId] was ever rated. A puzzle is rated once, whether solved or missed. */
    @Query("SELECT EXISTS (SELECT 1 FROM rating_history WHERE puzzleId = :puzzleId)")
    suspend fun hasRatingFor(puzzleId: String): Boolean

    /** The latest rated attempt, whose ratingAfter is the user's current rating. */
    @Query("SELECT * FROM rating_history ORDER BY id DESC LIMIT 1")
    suspend fun latestRatingHistory(): RatingHistoryEntity?

    /** Blocking, for the catalog migration that moves progress out of the old database. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertMovedSolvedRecords(records: List<SolvedPuzzleEntity>)

    /** Blocking, for the catalog migration that moves progress out of the old database. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertMovedRatingHistory(entries: List<RatingHistoryEntity>)

    @Query("SELECT COUNT(*) FROM solved_puzzles")
    fun observeSolvedCount(): Flow<Int>

    /** Which of [puzzleIds] are in the solved ledger. Keep the list under 999 ids. */
    @Query("SELECT puzzleId FROM solved_puzzles WHERE puzzleId IN (:puzzleIds)")
    suspend fun solvedAmong(puzzleIds: List<String>): List<String>

    @Query("SELECT puzzleId FROM solved_puzzles")
    suspend fun allSolvedIds(): List<String>

    @Query(
        """
        SELECT
            COUNT(*) AS attempts,
            COALESCE(SUM(solvedCleanly), 0) AS cleanSolves,
            MAX(CASE WHEN solvedCleanly = 1 THEN puzzleRating END) AS hardestSolved,
            CAST(ROUND(AVG(CASE WHEN solvedCleanly = 1 THEN puzzleRating END)) AS INTEGER) AS avgSolvedRating
        FROM rating_history
        """
    )
    fun observeHistorySummary(): Flow<HistorySummary>

    /** The latest [limit] rated attempts, newest first. */
    @Query("SELECT * FROM rating_history ORDER BY timestampEpochMs DESC, id DESC LIMIT :limit")
    fun observeRecentHistory(limit: Int): Flow<List<RatingHistoryEntity>>

    /** Every rating change in order, as two integers per row for the rating chart. */
    @Query("SELECT ratingBefore, ratingAfter FROM rating_history ORDER BY timestampEpochMs ASC, id ASC")
    fun observeRatingSteps(): Flow<List<RatingStep>>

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
}
