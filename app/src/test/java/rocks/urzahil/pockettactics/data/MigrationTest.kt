package rocks.urzahil.pockettactics.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import rocks.urzahil.pockettactics.testing.inMemoryProgressDatabase
import java.io.File

/**
 * Creates each older database version from its exported schema (app/schemas), migrates it by
 * opening it with Room, and checks the data survived. Room validates the migrated schema against
 * the current entities when it opens the database, and throws if they differ.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dbName = "migration-test.db"
    private var room: AppDatabase? = null
    private val progress = inMemoryProgressDatabase()

    @After
    fun tearDown() {
        room?.close()
        progress.close()
        context.deleteDatabase(dbName)
    }

    private fun createVersion(version: Int) {
        val schemaDir = File(requireNotNull(System.getProperty("room.schemaDirectory")))
        val schema = JSONObject(
            File(schemaDir, "${AppDatabase::class.java.name}/$version.json").readText()
        ).getJSONObject("database")

        context.deleteDatabase(dbName)
        val db = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(dbName).apply { parentFile?.mkdirs() }, null)
        db.use {
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                it.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) {
                    it.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) it.execSQL(setup.getString(i))
            it.version = version

            it.execSQL(
                "INSERT INTO puzzles (id, fen, moves, rating, ratingDeviation, popularity, nbPlays, " +
                    "themes, gameUrl, openingTags, isSolved) VALUES ('0000D', " +
                    "'5rk1/1p3ppp/pq3b2/8/8/1P1Q1N2/P4PPP/3R2K1 w - - 2 27', 'd3d6 f8d8', 1501, 74, 96, 1, " +
                    "'endgame', '', '', 1)"
            )
            it.execSQL("INSERT INTO puzzle_themes (puzzleId, theme) VALUES ('0000D', 'endgame')")
            if (version >= 5) return@use // the progress lives in its own database from here on
            it.execSQL(
                "INSERT INTO solved_puzzles (puzzleId, solvedAtEpochMs, mistakes, usedHint, rating) " +
                    "VALUES ('0000D', 7, 0, 0, 1501)"
            )
            if (version >= 2) {
                it.execSQL(
                    "INSERT INTO rating_history (id, puzzleId, timestampEpochMs, ratingBefore, ratingAfter, " +
                        "ratingDelta, puzzleRating, solvedCleanly, usedHint, mistakes, primaryTheme) " +
                        "VALUES (41, '0000D', 7, 1500, 1508, 8, 1501, 1, 0, 0, 'endgame')"
                )
            }
        }
    }

    private fun openMigrated(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.allMigrations { progress.progressDao() })
            .allowMainThreadQueries()
            .build()
            .also { room = it }

    private fun assertDataKept(db: AppDatabase, historyRows: Int = 1) = runBlocking {
        val dao = db.puzzleDao()
        assertEquals(1, dao.countPuzzles())
        assertEquals(1, dao.observeSolvedCount().first())

        // The user's progress moved to its own database, and left the catalog.
        val progressDao = progress.progressDao()
        assertEquals(listOf("0000D"), progressDao.allSolvedIds())
        val history = progressDao.observeRecentHistory(10).first()
        assertEquals(historyRows, history.size)
        if (historyRows > 0) {
            assertEquals(41L, history.single().id)
            assertEquals(1508, history.single().ratingAfter)
            assertTrue(history.single().solvedCleanly)
        }
        db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
            val names = buildList { while (c.moveToNext()) add(c.getString(0)) }
            assertFalse("solved_puzzles" in names)
            assertFalse("rating_history" in names)
            assertFalse("puzzle_themes" in names)
            assertTrue("theme_dict" in names)
            assertTrue("rare_puzzle_themes" in names)
        }

        // Rows from before the migration belong to no import, so the next complete download
        // replaces them instead of keeping them forever.
        db.openHelper.readableDatabase.query("SELECT importId, themeMaskLo FROM puzzles").use { c ->
            c.moveToFirst()
            assertEquals(0L, c.getLong(0))
            assertEquals(1L, c.getLong(1))
        }
        db.openHelper.readableDatabase.query("SELECT bitIndex, theme FROM theme_dict").use { c ->
            c.moveToFirst()
            assertEquals(0, c.getInt(0))
            assertEquals("endgame", c.getString(1))
        }
    }

    @Test
    fun `migrates version 1 to the current version`() {
        createVersion(1)
        assertDataKept(openMigrated(), historyRows = 0)
    }

    @Test
    fun `migrates version 2 to the current version`() {
        createVersion(2)
        assertDataKept(openMigrated())
    }

    @Test
    fun `migrates version 3 to the current version and drops the unused indexes`() {
        createVersion(3)
        val db = openMigrated()
        assertDataKept(db)
        db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'index'").use { c ->
            val names = buildList { while (c.moveToNext()) add(c.getString(0)) }
            assertFalse("index_puzzles_popularity" in names)
            assertFalse("index_puzzle_themes_puzzleId" in names)
        }
    }

    @Test
    fun `migrates version 4 to the current version and moves the progress out`() {
        createVersion(4)
        assertDataKept(openMigrated())
    }

    @Test
    fun `migrates version 5 to the current version with theme counts still to build`() = runBlocking {
        createVersion(5)
        val db = openMigrated()
        val dao = db.puzzleDao()

        assertEquals(1, dao.countPuzzles())
        assertFalse(dao.themeCountsReady())
        ThemeCountsBuilder(dao).rebuild()
        assertTrue(dao.themeCountsReady())
        // The sample row is marked solved, so it counts towards no theme.
        assertEquals(emptyList<ThemeCount>(), dao.observeThemeCounts(0, 4000).first())
    }

    @Test
    fun `migrates version 6 to the current version, encodes theme bitmasks and drops puzzle_themes`() = runBlocking {
        createVersion(6)
        val db = openMigrated()
        val dao = db.puzzleDao()

        assertEquals(1, dao.countPuzzles())
        val dict = dao.getAllThemeDict()
        assertEquals(listOf(ThemeDictEntity(bitIndex = 0, theme = "endgame", isRare = false)), dict)
        val puzzle = requireNotNull(dao.getPuzzleById("0000D"))
        assertEquals(1L, puzzle.themeMaskLo)
        assertEquals(0L, puzzle.themeMaskHi)

        db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'index'").use { c ->
            val names = buildList { while (c.moveToNext()) add(c.getString(0)) }
            assertFalse("index_puzzles_rating" in names)
            assertFalse("index_puzzles_isSolved_rating" in names)
            assertTrue("index_puzzles_isSolved_rating_themeMaskLo_themeMaskHi" in names)
            assertTrue("index_theme_dict_theme" in names)
        }
    }

    @Test
    fun `progress already moved by an interrupted migration is not duplicated`() {
        createVersion(4)
        // As if a first attempt had copied the rows and then failed before dropping the tables.
        runBlocking {
            progress.progressDao().insertSolvedRecord(SolvedPuzzleEntity("0000D", 7L, 0, false, 1501))
            progress.progressDao().insertRatingHistory(
                RatingHistoryEntity(41L, "0000D", 7L, 1500, 1508, 8, 1501, true, false, 0, "endgame")
            )
        }
        assertDataKept(openMigrated())
    }

    @Test
    fun `the checked-in schema for the current version matches the entities`() {
        // A fresh database records the version and the identity hash Room computed from the entities.
        context.deleteDatabase(dbName)
        val db = openMigrated()
        val version = db.openHelper.readableDatabase.version
        val schemaDir = File(requireNotNull(System.getProperty("room.schemaDirectory")))
        val exportedHash = JSONObject(
            File(schemaDir, "${AppDatabase::class.java.name}/$version.json").readText()
        ).getJSONObject("database").getString("identityHash")

        db.openHelper.readableDatabase.query("SELECT identity_hash FROM room_master_table").use { c ->
            c.moveToFirst()
            assertEquals("app/schemas/.../$version.json is out of date", c.getString(0), exportedHash)
        }
    }
}
