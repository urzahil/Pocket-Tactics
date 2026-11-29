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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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

    @After
    fun tearDown() {
        room?.close()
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
            it.execSQL(
                "INSERT INTO solved_puzzles (puzzleId, solvedAtEpochMs, mistakes, usedHint, rating) " +
                    "VALUES ('0000D', 7, 0, 0, 1501)"
            )
        }
    }

    private fun openMigrated(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
            .also { room = it }

    private fun assertDataKept(db: AppDatabase) = runBlocking {
        val dao = db.puzzleDao()
        assertEquals(1, dao.countPuzzles())
        assertEquals(1, dao.observeSolvedCount().first())
        assertEquals(1, dao.observeTotalSolvedHistoryCount().first())

        // Rows from before the migration belong to no import, so the next complete download
        // replaces them instead of keeping them forever.
        db.openHelper.readableDatabase.query("SELECT importId FROM puzzles").use { c ->
            c.moveToFirst()
            assertEquals(0L, c.getLong(0))
        }
        db.openHelper.readableDatabase.query("SELECT theme FROM puzzle_themes").use { c ->
            c.moveToFirst()
            assertEquals("endgame", c.getString(0))
        }
    }

    @Test
    fun `migrates version 1 to the current version`() {
        createVersion(1)
        val db = openMigrated()
        assertDataKept(db)
        assertEquals(0, runBlocking { db.puzzleDao().observeRatingHistory().first() }.size)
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
