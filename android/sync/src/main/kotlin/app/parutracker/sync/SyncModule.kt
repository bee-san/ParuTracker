package app.parutracker.sync

import app.parutracker.data.tracking.OutboxUploadTrigger
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WorkManagerOutboxUploadTrigger @Inject constructor(
    private val scheduler: UploadScheduler,
) : OutboxUploadTrigger {
    override fun schedule() {
        scheduler.schedule()
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SyncModule {
    @Binds
    abstract fun bindOutboxUploadTrigger(
        implementation: WorkManagerOutboxUploadTrigger,
    ): OutboxUploadTrigger
}
