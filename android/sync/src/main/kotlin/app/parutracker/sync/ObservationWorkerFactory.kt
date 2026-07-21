package app.parutracker.sync

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ObservationWorkerFactory @Inject constructor(
    private val processor: ObservationUploadProcessor,
) : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? {
        if (workerClassName != ObservationUploadWorker::class.java.name) return null
        return ObservationUploadWorker(appContext, workerParameters, processor)
    }
}
