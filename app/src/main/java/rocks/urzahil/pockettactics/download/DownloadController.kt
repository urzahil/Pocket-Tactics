package rocks.urzahil.pockettactics.download

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import rocks.urzahil.pockettactics.data.DownloadProgress

/** Starts, stops and observes the Lichess archive download. */
interface DownloadController {
    val progress: Flow<DownloadProgress>
    fun start(isRefresh: Boolean)
    fun stop()
}

class WorkManagerDownloadController(context: Context) : DownloadController {

    private val workManager = WorkManager.getInstance(context.applicationContext)

    override val progress: Flow<DownloadProgress> = flow {
        // A cancelled WorkInfo carries no progress, so remember the last running state.
        var lastRunning = DownloadProgress()
        workManager.getWorkInfosForUniqueWorkFlow(UNIQUE_WORK_NAME).collect { infos ->
            val progress = infos.firstOrNull().toDownloadProgress(lastRunning)
            if (progress.isRunning) lastRunning = progress
            emit(progress)
        }
    }

    override fun start(isRefresh: Boolean) {
        val request = OneTimeWorkRequestBuilder<PuzzleDownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf(PuzzleDownloadWorker.KEY_IS_REFRESH to isRefresh))
            .build()
        // KEEP: a second tap while a download is queued or running does nothing.
        workManager.enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    override fun stop() {
        workManager.cancelUniqueWork(UNIQUE_WORK_NAME)
    }

    companion object {
        const val UNIQUE_WORK_NAME = "lichess_puzzle_download"
    }
}

internal fun WorkInfo?.toDownloadProgress(lastRunning: DownloadProgress): DownloadProgress {
    if (this == null) return DownloadProgress()
    return when (state) {
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> DownloadProgress(
            isRunning = true,
            puzzlesImported = lastRunning.puzzlesImported,
            statusText = "Waiting for a network connection…"
        )
        WorkInfo.State.RUNNING -> DownloadProgress(
            isRunning = true,
            puzzlesImported = progress.getInt(PuzzleDownloadWorker.KEY_IMPORTED, 0),
            compressedBytesRead = progress.getLong(PuzzleDownloadWorker.KEY_BYTES_READ, 0L),
            totalCompressedBytes = progress.getLong(PuzzleDownloadWorker.KEY_TOTAL_BYTES, -1L),
            statusText = progress.getString(PuzzleDownloadWorker.KEY_STATUS) ?: "Connecting to Lichess…",
            isImporting = progress.getBoolean(PuzzleDownloadWorker.KEY_IMPORTING, false)
        )
        WorkInfo.State.SUCCEEDED -> {
            val count = outputData.getInt(PuzzleDownloadWorker.KEY_IMPORTED, 0)
            val alreadyUpToDate = outputData.getBoolean(PuzzleDownloadWorker.KEY_UP_TO_DATE, false)
            DownloadProgress(
                puzzlesImported = count,
                statusText = if (alreadyUpToDate) {
                    "Already up to date — %,d puzzles offline.".format(count)
                } else {
                    "Imported %,d puzzles for offline play.".format(count)
                },
                alreadyUpToDate = alreadyUpToDate
            )
        }
        WorkInfo.State.FAILED -> DownloadProgress(
            puzzlesImported = outputData.getInt(PuzzleDownloadWorker.KEY_IMPORTED, 0),
            errorMessage = outputData.getString(PuzzleDownloadWorker.KEY_ERROR)
                ?: "Unable to reach database.lichess.org. Check your internet connection."
        )
        WorkInfo.State.CANCELLED -> {
            val kept = lastRunning.puzzlesImported
            DownloadProgress(
                puzzlesImported = kept,
                statusText = when {
                    kept > 0 -> "Stopped — kept %,d puzzles offline.".format(kept)
                    lastRunning.compressedBytesRead > 0L ->
                        "Stopped — the download resumes where it left off."
                    else -> "Download cancelled."
                }
            )
        }
    }
}
