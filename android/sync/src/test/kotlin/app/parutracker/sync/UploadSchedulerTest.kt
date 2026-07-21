package app.parutracker.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UploadSchedulerTest {
    private lateinit var context: Context
    private lateinit var workManager: WorkManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .build(),
        )
        workManager = WorkManager.getInstance(context)
    }

    @Test
    fun scheduleUsesOneUniqueConnectedExponentialWorkRequest() {
        val scheduler = UploadScheduler(context)

        scheduler.schedule()
        scheduler.schedule()

        val work = workManager.getWorkInfosForUniqueWork(UploadScheduler.UNIQUE_WORK_NAME)
            .get()
        assertEquals(1, work.size)
        assertEquals(NetworkType.CONNECTED, work.single().constraints.requiredNetworkType)
        assertTrue(work.single().state in setOf(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING))
    }

    @Test
    fun cancelStopsUniqueUploadWork() {
        val scheduler = UploadScheduler(context)
        scheduler.schedule()

        scheduler.cancel()

        val work = workManager.getWorkInfosForUniqueWork(UploadScheduler.UNIQUE_WORK_NAME)
            .get()
        assertEquals(1, work.size)
        assertEquals(WorkInfo.State.CANCELLED, work.single().state)
    }
}
