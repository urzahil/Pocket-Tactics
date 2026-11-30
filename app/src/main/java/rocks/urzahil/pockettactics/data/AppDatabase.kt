package rocks.urzahil.pockettactics.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * The Lichess puzzle catalog. Everything here can be downloaded again, so it is left out of cloud
 * backups and may be rebuilt from scratch; the user's own progress lives in [ProgressDatabase].
 */
@Database(
    entities = [
        PuzzleEntity::class,
        PuzzleThemeEntity::class,
        ThemeRatingCountEntity::class,
        CatalogMetaEntity::class
    ],
    version = 6,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun puzzleDao(): PuzzleDao

    /**
     * Copies the write-ahead log into the database and truncates it. Best effort: a reader that
     * is still open makes SQLite skip the truncation, which only leaves the file larger.
     */
    fun checkpointWal() {
        try {
            openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        } catch (_: Exception) {
            // Not worth failing an import over.
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        internal val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `rating_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `puzzleId` TEXT NOT NULL,
                        `timestampEpochMs` INTEGER NOT NULL,
                        `ratingBefore` INTEGER NOT NULL,
                        `ratingAfter` INTEGER NOT NULL,
                        `ratingDelta` INTEGER NOT NULL,
                        `puzzleRating` INTEGER NOT NULL,
                        `solvedCleanly` INTEGER NOT NULL,
                        `usedHint` INTEGER NOT NULL,
                        `mistakes` INTEGER NOT NULL,
                        `primaryTheme` TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_rating_history_timestampEpochMs` ON `rating_history` (`timestampEpochMs`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_rating_history_primaryTheme` ON `rating_history` (`primaryTheme`)"
                )
            }
        }

        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `puzzles` ADD COLUMN `importId` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** Drops two indexes no query used, which every imported row had to update. */
        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX IF EXISTS `index_puzzles_popularity`")
                db.execSQL("DROP INDEX IF EXISTS `index_puzzle_themes_puzzleId`")
            }
        }

        /**
         * Moves the solved ledger and the rating history into [ProgressDatabase], then drops them
         * here. The copy commits in the other database first; if this migration then fails, the
         * next start copies the same rows again, which the ignore-on-conflict inserts skip.
         */
        internal fun migration4To5(progressDao: () -> ProgressDao) = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val dao = progressDao()
                db.query(
                    "SELECT puzzleId, solvedAtEpochMs, mistakes, usedHint, rating FROM solved_puzzles"
                ).use { c ->
                    val batch = ArrayList<SolvedPuzzleEntity>(MOVE_BATCH_SIZE)
                    while (c.moveToNext()) {
                        batch += SolvedPuzzleEntity(
                            puzzleId = c.getString(0),
                            solvedAtEpochMs = c.getLong(1),
                            mistakes = c.getInt(2),
                            usedHint = c.getInt(3) != 0,
                            rating = c.getInt(4)
                        )
                        if (batch.size >= MOVE_BATCH_SIZE) {
                            dao.insertMovedSolvedRecords(batch.toList())
                            batch.clear()
                        }
                    }
                    if (batch.isNotEmpty()) dao.insertMovedSolvedRecords(batch)
                }
                db.query(
                    "SELECT id, puzzleId, timestampEpochMs, ratingBefore, ratingAfter, ratingDelta, " +
                        "puzzleRating, solvedCleanly, usedHint, mistakes, primaryTheme FROM rating_history"
                ).use { c ->
                    val batch = ArrayList<RatingHistoryEntity>(MOVE_BATCH_SIZE)
                    while (c.moveToNext()) {
                        batch += RatingHistoryEntity(
                            id = c.getLong(0),
                            puzzleId = c.getString(1),
                            timestampEpochMs = c.getLong(2),
                            ratingBefore = c.getInt(3),
                            ratingAfter = c.getInt(4),
                            ratingDelta = c.getInt(5),
                            puzzleRating = c.getInt(6),
                            solvedCleanly = c.getInt(7) != 0,
                            usedHint = c.getInt(8) != 0,
                            mistakes = c.getInt(9),
                            primaryTheme = c.getString(10)
                        )
                        if (batch.size >= MOVE_BATCH_SIZE) {
                            dao.insertMovedRatingHistory(batch.toList())
                            batch.clear()
                        }
                    }
                    if (batch.isNotEmpty()) dao.insertMovedRatingHistory(batch)
                }
                db.execSQL("DROP TABLE IF EXISTS `solved_puzzles`")
                db.execSQL("DROP TABLE IF EXISTS `rating_history`")
            }
        }

        private const val MOVE_BATCH_SIZE = 500

        /** Adds the precomputed theme counts. They start out stale, so the app builds them once. */
        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `theme_rating_counts` (`theme` TEXT NOT NULL, " +
                        "`rating` INTEGER NOT NULL, `unsolved` INTEGER NOT NULL, PRIMARY KEY(`theme`, `rating`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `catalog_meta` (`key` TEXT NOT NULL, `value` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`key`))"
                )
            }
        }

        internal fun allMigrations(progressDao: () -> ProgressDao): Array<Migration> =
            arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, migration4To5(progressDao), MIGRATION_5_6)

        /**
         * Keeps theme_rating_counts current as puzzles are solved, in the same statement as the
         * isSolved flag. Imports replace rows instead of updating them, which this does not see;
         * they rewrite the counts themselves.
         */
        private const val CREATE_SOLVE_TRIGGER =
            "CREATE TRIGGER IF NOT EXISTS `theme_counts_on_solve` AFTER UPDATE OF `isSolved` ON `puzzles` " +
                "WHEN OLD.`isSolved` = 0 AND NEW.`isSolved` = 1 BEGIN " +
                "UPDATE `theme_rating_counts` SET `unsolved` = `unsolved` - 1 " +
                "WHERE `rating` = NEW.`rating` AND `theme` IN " +
                "(SELECT `theme` FROM `puzzle_themes` WHERE `puzzleId` = NEW.`id`); END"

        /**
         * Largest size the write-ahead log is cut back to after a checkpoint. An import writes
         * gigabytes through it, and without a limit the file keeps its largest size on disk.
         */
        private const val WAL_SIZE_LIMIT_BYTES = 64L * 1024 * 1024

        /** Bounds the write-ahead log and installs the trigger that keeps theme counts current. */
        internal val openCallback = object : RoomDatabase.Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                db.query("PRAGMA journal_size_limit = $WAL_SIZE_LIMIT_BYTES").close()
                db.execSQL(CREATE_SOLVE_TRIGGER)
            }
        }

        const val FILE_NAME = "pocket_tactics.db"

        /**
         * [progressDao] receives the progress moved out of databases older than version 5. The
         * destructive fallback is safe here: from version 5 on this database holds only the
         * catalog, which can be downloaded again.
         */
        fun getInstance(context: Context, progressDao: () -> ProgressDao): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    FILE_NAME
                )
                    .addMigrations(*allMigrations(progressDao))
                    .addCallback(openCallback)
                    .fallbackToDestructiveMigration(dropAllTables = false)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
