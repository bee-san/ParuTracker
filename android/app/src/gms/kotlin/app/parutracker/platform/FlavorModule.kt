package app.parutracker.platform

import android.content.Context
import app.parutracker.location.api.ActivityEngine
import app.parutracker.location.api.LocationEngine
import app.parutracker.location.gms.GmsActivityEngine
import app.parutracker.location.gms.GmsLocationEngine
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

private object GmsFlavorCapabilities : FlavorCapabilities {
    override val locationProviderName = "Google fused location"
    override val activityRecognitionAvailable = true
}

@Module
@InstallIn(SingletonComponent::class)
object FlavorModule {
    @Provides
    @Singleton
    fun provideFlavorCapabilities(): FlavorCapabilities = GmsFlavorCapabilities

    @Provides
    @Singleton
    fun provideLocationEngine(
        @ApplicationContext context: Context,
    ): LocationEngine = GmsLocationEngine(context)

    @Provides
    @Singleton
    fun provideActivityEngine(
        @ApplicationContext context: Context,
    ): ActivityEngine = GmsActivityEngine(context)
}
