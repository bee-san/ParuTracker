package app.parutracker.feature.settings

import android.content.Context
import app.parutracker.data.auth.ActiveServerSession
import app.parutracker.data.auth.SessionScopeExitReason
import app.parutracker.data.auth.SessionScopeLifecycleHook
import app.parutracker.service.TrackingService
import app.parutracker.sync.UploadScheduler
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidSessionScopeLifecycleHook @Inject constructor(
    @ApplicationContext private val context: Context,
    private val uploadScheduler: UploadScheduler,
) : SessionScopeLifecycleHook {
    override suspend fun onScopeLeaving(
        session: ActiveServerSession,
        reason: SessionScopeExitReason,
    ) {
        TrackingService.stop(context)
        uploadScheduler.cancel()
    }

    override suspend fun onScopeActivated(session: ActiveServerSession) {
        uploadScheduler.schedule()
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SettingsSessionLifecycleModule {
    @Binds
    @IntoSet
    abstract fun bindSessionScopeLifecycleHook(
        implementation: AndroidSessionScopeLifecycleHook,
    ): SessionScopeLifecycleHook
}
