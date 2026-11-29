package rocks.urzahil.pockettactics.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        PuzzleEntity::class,
        PuzzleThemeEntity::class,
        SolvedPuzzleEntity::class,
        RatingHistoryEntity::class
    ],
    version = 4,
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

        internal val ALL_MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)

        /**
         * Largest size the write-ahead log is cut back to after a checkpoint. An import writes
         * gigabytes through it, and without a limit the file keeps its largest size on disk.
         */
        private const val WAL_SIZE_LIMIT_BYTES = 64L * 1024 * 1024

        private val limitWalSize = object : RoomDatabase.Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                db.query("PRAGMA journal_size_limit = $WAL_SIZE_LIMIT_BYTES").close()
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "pocket_tactics.db"
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    .addCallback(limitWalSize)
                    .fallbackToDestructiveMigration(dropAllTables = false)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
