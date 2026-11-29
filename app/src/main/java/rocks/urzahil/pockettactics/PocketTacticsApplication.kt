package rocks.urzahil.pockettactics

import android.app.Application
import rocks.urzahil.pockettactics.data.AppDatabase
import rocks.urzahil.pockettactics.data.LichessDownloader
import rocks.urzahil.pockettactics.data.PreferencesStore
import rocks.urzahil.pockettactics.data.PuzzleRepository
import java.io.File

/** Owns the app-wide repository shared by the UI and the background download worker. */
class PocketTacticsApplication : Application() {
    val repository: PuzzleRepository by lazy {
        val database = AppDatabase.getInstance(this)
        val dao = database.puzzleDao()
        PuzzleRepository(
            puzzleDao = dao,
            preferencesStore = PreferencesStore(this),
            downloader = LichessDownloader(
                dao,
                archiveDir = File(noBackupFilesDir, "archive"),
                compactLog = database::checkpointWal
            )
        )
    }
}
