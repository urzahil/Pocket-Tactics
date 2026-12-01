package rocks.urzahil.pockettactics.download

import androidx.work.WorkInfo
import androidx.work.workDataOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import rocks.urzahil.pockettactics.data.DownloadProgress
import java.util.UUID

class DownloadProgressMappingTest {

    private fun info(
        state: WorkInfo.State,
        output: androidx.work.Data = androidx.work.Data.EMPTY,
        progress: androidx.work.Data = androidx.work.Data.EMPTY
    ) = WorkInfo(UUID.randomUUID(), state, emptySet(), output, progress)

    @Test
    fun `no work means idle`() {
        assertEquals(DownloadProgress(), null.toDownloadProgress(DownloadProgress()))
    }

    @Test
    fun `queued work waits for the network`() {
        val p = info(WorkInfo.State.ENQUEUED).toDownloadProgress(DownloadProgress())
        assertTrue(p.isRunning)
        assertEquals("Waiting for a network connection…", p.statusText)
    }

    @Test
    fun `running work reports the worker's progress`() {
        val p = info(
            WorkInfo.State.RUNNING,
            progress = workDataOf(
                PuzzleDownloadWorker.KEY_IMPORTED to 1500,
                PuzzleDownloadWorker.KEY_BYTES_READ to 50L,
                PuzzleDownloadWorker.KEY_TOTAL_BYTES to 200L,
                PuzzleDownloadWorker.KEY_STATUS to "Streaming"
            )
        ).toDownloadProgress(DownloadProgress())
        assertTrue(p.isRunning)
        assertEquals(1500, p.puzzlesImported)
        assertEquals(0.25f, p.fraction!!, 0.0001f)
        assertEquals("Streaming", p.statusText)
    }

    @Test
    fun `success and failure report their outcome`() {
        val done = info(WorkInfo.State.SUCCEEDED, output = workDataOf(PuzzleDownloadWorker.KEY_IMPORTED to 3_000))
            .toDownloadProgress(DownloadProgress())
        assertFalse(done.isRunning)
        assertFalse(done.alreadyUpToDate)
        assertEquals("Imported 3,000 puzzles for offline play.", done.statusText.replace(' ', ','))

        val upToDate = info(
            WorkInfo.State.SUCCEEDED,
            output = workDataOf(
                PuzzleDownloadWorker.KEY_IMPORTED to 3_000,
                PuzzleDownloadWorker.KEY_UP_TO_DATE to true
            )
        ).toDownloadProgress(DownloadProgress())
        assertFalse(upToDate.isRunning)
        assertTrue(upToDate.alreadyUpToDate)
        assertEquals("Already up to date — 3,000 puzzles offline.", upToDate.statusText.replace(' ', ','))

        val failed = info(WorkInfo.State.FAILED, output = workDataOf(PuzzleDownloadWorker.KEY_ERROR to "HTTP 503"))
            .toDownloadProgress(DownloadProgress())
        assertFalse(failed.isRunning)
        assertEquals("HTTP 503", failed.errorMessage)
    }

    @Test
    fun `a cancelled download reports what the last running state had imported`() {
        val last = DownloadProgress(isRunning = true, puzzlesImported = 1200)
        val stopped = info(WorkInfo.State.CANCELLED).toDownloadProgress(last)
        assertFalse(stopped.isRunning)
        assertEquals(1200, stopped.puzzlesImported)
        assertTrue(stopped.statusText.startsWith("Stopped"))

        val nothing = info(WorkInfo.State.CANCELLED).toDownloadProgress(DownloadProgress())
        assertEquals("Download cancelled.", nothing.statusText)

        val midDownload = DownloadProgress(isRunning = true, compressedBytesRead = 4096L, totalCompressedBytes = 8192L)
        assertEquals(
            "Stopped — the download resumes where it left off.",
            info(WorkInfo.State.CANCELLED).toDownloadProgress(midDownload).statusText
        )
    }

    @Test
    fun `running work reports whether the archive is being imported`() {
        val importing = info(
            WorkInfo.State.RUNNING,
            progress = workDataOf(PuzzleDownloadWorker.KEY_IMPORTING to true)
        ).toDownloadProgress(DownloadProgress())
        assertTrue(importing.isImporting)
        assertFalse(info(WorkInfo.State.RUNNING).toDownloadProgress(DownloadProgress()).isImporting)
    }
}
