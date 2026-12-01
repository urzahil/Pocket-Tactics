package rocks.urzahil.pockettactics.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import rocks.urzahil.pockettactics.MainActivity
import rocks.urzahil.pockettactics.PocketTacticsApplication
import rocks.urzahil.pockettactics.R
import rocks.urzahil.pockettactics.data.DownloadProgress
import rocks.urzahil.pockettactics.data.PuzzleRepository

/**
 * Downloads and imports the Lichess archive as a foreground service, so it keeps going when the
 * app is in the background or its activity is destroyed.
 */
class PuzzleDownloadWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    private val repository: PuzzleRepository
        get() = (applicationContext as PocketTacticsApplication).repository

    override suspend fun doWork(): Result {
        val isRefresh = inputData.getBoolean(KEY_IS_REFRESH, false)
        var lastProgress = DownloadProgress(isRunning = true)
        var lastNotificationMs = 0L
        var lastWorkProgressMs = 0L

        promoteToForeground(lastProgress)
        return try {
            val imported = repository.downloadFullLichessDatabase(isRefresh) { progress ->
                val phaseChanged = progress.isImporting != lastProgress.isImporting ||
                    progress.statusText != lastProgress.statusText
                lastProgress = progress
                val now = System.currentTimeMillis()
                // WorkManager persists setProgress() to its own SQLite DB; throttling avoids
                // thousands of extra flash syncs competing with catalog writes.
                if (phaseChanged || now - lastWorkProgressMs >= WORK_PROGRESS_INTERVAL_MS) {
                    lastWorkProgressMs = now
                    setProgress(progress.toWorkData())
                }
                if (phaseChanged || now - lastNotificationMs >= NOTIFICATION_INTERVAL_MS) {
                    lastNotificationMs = now
                    promoteToForeground(progress)
                }
            }
            Result.success(
                workDataOf(
                    KEY_IMPORTED to imported,
                    KEY_UP_TO_DATE to lastProgress.alreadyUpToDate
                )
            )
        } catch (ce: CancellationException) {
            withContext(NonCancellable) { repository.recordPartialDownload() }
            throw ce
        } catch (e: Exception) {
            repository.recordPartialDownload()
            Result.failure(
                workDataOf(
                    KEY_IMPORTED to lastProgress.puzzlesImported,
                    KEY_ERROR to (e.localizedMessage
                        ?: "Unable to reach database.lichess.org. Check your internet connection.")
                )
            )
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo =
        foregroundInfo(DownloadProgress(isRunning = true))

    private suspend fun promoteToForeground(progress: DownloadProgress) {
        try {
            setForeground(foregroundInfo(progress))
        } catch (_: IllegalStateException) {
            // Android 12+ refuses foreground services started from the background. The download
            // still runs, just without the notification and the protection it gives.
        }
    }

    private fun foregroundInfo(progress: DownloadProgress): ForegroundInfo {
        val context = applicationContext
        createChannel(context)
        val cancelIntent = WorkManager.getInstance(context).createCancelPendingIntent(id)
        val percent = progress.fraction?.let { (it * 100).toInt() }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setContentIntent(openLibraryIntent(context))
            .setContentTitle(context.getString(R.string.download_notification_title))
            .setContentText(
                if (progress.puzzlesImported > 0) {
                    context.resources.getQuantityString(
                        R.plurals.download_notification_progress,
                        progress.puzzlesImported,
                        progress.puzzlesImported
                    )
                } else {
                    progress.statusText.ifEmpty { context.getString(R.string.download_notification_connecting) }
                }
            )
            .setProgress(100, percent ?: 0, percent == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(0, context.getString(R.string.download_notification_stop), cancelIntent)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    /** Opens the app on the Library screen, which shows the download's progress. */
    private fun openLibraryIntent(context: Context): PendingIntent {
        // CLEAR_TOP with SINGLE_TOP hands the intent to the running activity, if any.
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_LIBRARY, true)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.download_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
        )
    }

    companion object {
        const val KEY_IS_REFRESH = "is_refresh"
        const val KEY_IMPORTED = "imported"
        const val KEY_BYTES_READ = "bytes_read"
        const val KEY_TOTAL_BYTES = "total_bytes"
        const val KEY_STATUS = "status"
        const val KEY_IMPORTING = "importing"
        const val KEY_UP_TO_DATE = "up_to_date"
        const val KEY_ERROR = "error"

        private const val CHANNEL_ID = "puzzle_download"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIFICATION_INTERVAL_MS = 1_000L
        private const val WORK_PROGRESS_INTERVAL_MS = 750L

        private fun DownloadProgress.toWorkData() = workDataOf(
            KEY_IMPORTED to puzzlesImported,
            KEY_BYTES_READ to compressedBytesRead,
            KEY_TOTAL_BYTES to totalCompressedBytes,
            KEY_STATUS to statusText,
            KEY_IMPORTING to isImporting
        )
    }
}
