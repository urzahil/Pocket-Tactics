package rocks.urzahil.pockettactics

import android.app.Application
import rocks.urzahil.pockettactics.data.AppDatabase
import rocks.urzahil.pockettactics.data.LichessDownloader
import rocks.urzahil.pockettactics.data.PreferencesStore
import rocks.urzahil.pockettactics.data.ProgressDatabase
import rocks.urzahil.pockettactics.data.PuzzleRepository
import rocks.urzahil.pockettactics.data.SolvedLedger
import java.io.File

/** Owns the app-wide repository shared by the UI and the background download worker. */
class PocketTacticsApplication : Application() {
    val repository: PuzzleRepository by lazy {
        val progressDao = ProgressDatabase.getInstance(this).progressDao()
        // Opening a catalog from before version 5 moves its progress into the progress database.
        val database = AppDatabase.getInstance(this) { progressDao }
        val dao = database.puzzleDao()
        val catalogFile = getDatabasePath(AppDatabase.FILE_NAME)
        PuzzleRepository(
            puzzleDao = dao,
            progressDao = progressDao,
            preferencesStore = PreferencesStore(this),
            downloader = LichessDownloader(
                dao,
                solvedLedger = SolvedLedger.of(progressDao),
                archiveDir = File(noBackupFilesDir, "archive"),
                compactLog = database::checkpointWal,
                catalogBytes = { catalogFile.length() + File(catalogFile.path + "-wal").length() }
            )
        )
    }
}
