package rocks.urzahil.pockettactics.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DownloadNotificationTextTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `shows the phase and percentage, never a puzzle count`() {
        assertEquals(
            "Importing puzzles… 42%",
            PuzzleDownloadWorker.notificationText(context, "Importing puzzles…", 42)
        )
        assertEquals("Downloading archive…", PuzzleDownloadWorker.notificationText(context, "Downloading archive…", null))
        assertEquals("Connecting…", PuzzleDownloadWorker.notificationText(context, "", null))
    }
}
