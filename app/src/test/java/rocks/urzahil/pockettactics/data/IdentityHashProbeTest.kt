package rocks.urzahil.pockettactics.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** TEMPORARY: prints Room's identity hash so 4.json can be filled in. Removed in the next commit. */
@RunWith(RobolectricTestRunner::class)
class IdentityHashProbeTest {
    @Test
    fun printIdentityHash() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val hash = db.openHelper.readableDatabase.query("SELECT identity_hash FROM room_master_table").use {
            it.moveToFirst(); it.getString(0)
        }
        db.close()
        fail("ROOM_IDENTITY_HASH=$hash")
    }
}
