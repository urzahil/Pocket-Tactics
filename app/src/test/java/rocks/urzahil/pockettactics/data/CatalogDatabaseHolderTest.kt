package rocks.urzahil.pockettactics.data

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import rocks.urzahil.pockettactics.testing.inMemoryProgressDatabase
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class CatalogDatabaseHolderTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val progress = inMemoryProgressDatabase()
    private lateinit var holder: RoomCatalogDatabaseHolder

    @Before
    fun setUp() {
        context.deleteDatabase(AppDatabase.FILE_NAME)
        holder = RoomCatalogDatabaseHolder(context) { progress.progressDao() }
        runBlocking { holder.withDao { it.insertPuzzles(listOf(puzzle("OLD"))) } }
    }

    @After
    fun tearDown() {
        runBlocking { holder.withDao { } }
        progress.close()
        context.deleteDatabase(AppDatabase.FILE_NAME)
        context.deleteDatabase(SOURCE_NAME)
    }

    private fun puzzle(id: String) = PuzzleEntity(id, "fen", "e2e4 e7e5", 1500, "fork", "")

    /** A complete v7 catalog file built by Room itself, like the prebuilt release. */
    private fun builtCatalog(vararg ids: String, identityHash: String? = null): File {
        context.deleteDatabase(SOURCE_NAME)
        val source = Room.databaseBuilder(context, AppDatabase::class.java, SOURCE_NAME)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .allowMainThreadQueries()
            .build()
        runBlocking { source.puzzleDao().insertPuzzles(ids.map(::puzzle)) }
        if (identityHash != null) {
            source.openHelper.writableDatabase.execSQL(
                "UPDATE room_master_table SET identity_hash = '$identityHash' WHERE id = 42"
            )
        }
        source.close()
        return context.getDatabasePath(SOURCE_NAME)
    }

    private suspend fun ids(): List<String> = holder.withDao { dao ->
        listOfNotNull(dao.getPuzzleById("OLD")?.id, dao.getPuzzleById("NEW")?.id)
    }

    @Test
    fun `knows the identity hash this build expects`() = runBlocking {
        assertNotNull(holder.schemaIdentityHash())
    }

    @Test
    fun `replaces the catalog with a compatible file and replays onReopened`() = runBlocking {
        val file = builtCatalog("NEW")
        var reopenedCount = -1

        holder.replaceDatabaseFile(
            deleteOldFirst = false,
            writeInto = { temp -> file.copyTo(temp, overwrite = true) },
            onReopened = { reopenedCount = it.countPuzzles() }
        )

        assertEquals(1, reopenedCount)
        assertEquals(listOf("NEW"), ids())
        assertNotNull(holder.daoFlow.value)
    }

    @Test
    fun `a file built from another schema is rejected and the old catalog stays`() = runBlocking {
        val file = builtCatalog("NEW", identityHash = "not-this-apps-schema")

        try {
            holder.replaceDatabaseFile(
                deleteOldFirst = false,
                writeInto = { temp -> file.copyTo(temp, overwrite = true) }
            )
            fail("expected the incompatible catalog to be rejected")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("different"))
        }

        assertEquals(listOf("OLD"), ids())
        assertNotNull(holder.daoFlow.value)
    }

    @Test
    fun `a failed write after deleting the old catalog leaves an empty, usable catalog`() = runBlocking {
        try {
            holder.replaceDatabaseFile(
                deleteOldFirst = true,
                writeInto = { temp ->
                    temp.writeText("half an archive")
                    throw IOException("disk full")
                }
            )
            fail("expected the write to fail")
        } catch (e: IOException) {
            assertEquals("disk full", e.message)
        }

        assertEquals(emptyList<String>(), ids())
        assertNotNull(holder.daoFlow.value)
    }

    @Test
    fun `a failed write keeps the old catalog when it was not deleted first`() = runBlocking {
        try {
            holder.replaceDatabaseFile(
                deleteOldFirst = false,
                writeInto = { throw IOException("connection lost") }
            )
            fail("expected the write to fail")
        } catch (_: IOException) {
        }

        assertEquals(listOf("OLD"), ids())
    }

    @Test
    fun `a caller cancelled mid-query does not keep the swap waiting`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val reader = launch {
            holder.withDao {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        val file = builtCatalog("NEW")

        val swap = async {
            holder.replaceDatabaseFile(
                deleteOldFirst = false,
                writeInto = { temp -> file.copyTo(temp, overwrite = true) }
            )
        }
        reader.cancel()

        withTimeout(10_000) { swap.await() }
        assertEquals(listOf("NEW"), ids())
    }

    private companion object {
        const val SOURCE_NAME = "prebuilt-source.db"
    }
}
