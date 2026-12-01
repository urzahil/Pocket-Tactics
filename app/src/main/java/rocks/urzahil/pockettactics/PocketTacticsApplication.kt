package rocks.urzahil.pockettactics

import android.app.Application
import android.os.Build
import android.os.storage.StorageManager
import android.util.Log
import rocks.urzahil.pockettactics.data.FallbackCatalogDownloader
import rocks.urzahil.pockettactics.data.LichessDownloader
import rocks.urzahil.pockettactics.data.PrebuiltCatalogDownloader
import rocks.urzahil.pockettactics.data.PreferencesStore
import rocks.urzahil.pockettactics.data.ProgressDatabase
import rocks.urzahil.pockettactics.data.PuzzleRepository
import rocks.urzahil.pockettactics.data.RoomCatalogDatabaseHolder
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
        val solvedLedger = SolvedLedger.of(progressDao)
        val preferencesStore = PreferencesStore(this)
        // Opening a catalog from before version 5 moves its progress into the progress database.
        val catalogDb = RoomCatalogDatabaseHolder(this) { progressDao }
        val archiveDir = File(noBackupFilesDir, "archive")
        val log: (String) -> Unit = { Log.i("PuzzleImport", it) }
        val prebuiltDownloader = PrebuiltCatalogDownloader(
            catalogDb = catalogDb,
            solvedLedger = solvedLedger,
            archiveDir = archiveDir,
            freeSpace = ::allocatableBytes,
            installedSha256 = preferencesStore::getInstalledCatalogSha256,
            onManifestInstalled = { manifest ->
                preferencesStore.recordInstalledPrebuiltCatalog(
                    sha256 = manifest.sha256,
                    builtAtEpochMs = manifest.builtAtEpochMs
                )
            },
            log = log
        )
        val csvFallbackDownloader = LichessDownloader(
            catalogDb = catalogDb,
            solvedLedger = solvedLedger,
            archiveDir = archiveDir,
            freeSpace = ::allocatableBytes,
            onCsvImported = preferencesStore::clearInstalledPrebuiltCatalog,
            log = log
        )
        PuzzleRepository(
            catalogDb = catalogDb,
            progressDao = progressDao,
            preferencesStore = preferencesStore,
            downloader = FallbackCatalogDownloader(
                primary = prebuiltDownloader,
                fallback = csvFallbackDownloader,
                log = log
            ),
            updateChecker = prebuiltDownloader
        )
    }
}
