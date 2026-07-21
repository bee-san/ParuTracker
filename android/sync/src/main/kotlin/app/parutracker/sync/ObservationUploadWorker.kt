package app.parutracker.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class ObservationUploadWorker(
    context: Context,
    workerParameters: WorkerParameters,
    private val processor: ObservationUploadProcessor,
) : CoroutineWorker(context, workerParameters) {
    override suspend fun doWork(): Result {
        repeat(MAX_BATCHES_PER_RUN) {
            when (processor.uploadNextBatch()) {
                UploadStepResult.Uploaded -> Unit
                UploadStepResult.QueueEmpty -> return Result.success()
                UploadStepResult.Retry -> return Result.retry()
                UploadStepResult.AuthenticationFailed,
                UploadStepResult.PermanentFailure,
                -> return Result.failure()
            }
        }
        return Result.retry()
    }

    private companion object {
        const val MAX_BATCHES_PER_RUN = 20
    }
}
