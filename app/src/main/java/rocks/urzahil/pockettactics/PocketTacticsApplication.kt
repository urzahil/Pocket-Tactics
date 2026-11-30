package rocks.urzahil.pockettactics

import android.app.Application
import android.os.Build
import android.util.Log
import android.os.storage.StorageManager
import rocks.urzahil.pockettactics.data.AppDatabase
import rocks.urzahil.pockettactics.data.LichessDownloader
import rocks.urzahil.pockettactics.data.PreferencesStore
import rocks.urzahil.pockettactics.data.ProgressDatabase
import rocks.urzahil.pockettactics.data.PuzzleRepository
import rocks.urzahil.pockettactics.data.SolvedLedger
import java.io.File
import java.io.IOException

/** Owns the app-wide repository shared by the UI and the background download worker. */
class PocketTacticsApplication : Application() {
    /**
     * Free storage on [dir]'s volume, counting cached data the system would clear to make room
     * (Android 8+), so a phone full of caches is not refused an import it could take.
     */
    private fun allocatableBytes(dir: File): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return dir.usableSpace
        return try {
            val storage = getSystemService(StorageManager::class.java)
            storage.getAllocatableBytes(storage.getUuidForPath(dir.apply { mkdirs() }))
        } catch (_: IOException) {
            dir.usableSpace
        }
    }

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
                freeSpace = ::allocatableBytes,
                compactLog = database::checkpointWal,
                catalogBytes = { catalogFile.length() + File(catalogFile.path + "-wal").length() },
                log = { Log.i("PuzzleImport", it) }
            )
        )
    }
}
