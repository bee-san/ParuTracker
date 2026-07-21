package app.parutracker

import android.app.Application
import androidx.work.Configuration
import app.parutracker.sync.ObservationWorkerFactory
import app.parutracker.sync.UploadScheduler
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class ParuTrackerApplication : Application(), Configuration.Provider {
    @Inject
    lateinit var workerFactory: ObservationWorkerFactory

    @Inject
    lateinit var uploadScheduler: UploadScheduler

    override fun onCreate() {
        super.onCreate()
        uploadScheduler.schedule()
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
}
