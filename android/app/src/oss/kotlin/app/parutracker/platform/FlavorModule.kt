package app.parutracker.platform

import android.content.Context
import app.parutracker.location.api.ActivityEngine
import app.parutracker.location.api.LocationEngine
import app.parutracker.location.platform.PlatformActivityEngine
import app.parutracker.location.platform.PlatformLocationEngine
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

private object OssFlavorCapabilities : FlavorCapabilities {
    override val locationProviderName = "Android platform location"
    override val activityRecognitionAvailable = false
}

@Module
@InstallIn(SingletonComponent::class)
object FlavorModule {
    @Provides
    @Singleton
    fun provideFlavorCapabilities(): FlavorCapabilities = OssFlavorCapabilities

    @Provides
    @Singleton
    fun provideLocationEngine(
        @ApplicationContext context: Context,
    ): LocationEngine = PlatformLocationEngine(context)

    @Provides
    @Singleton
    fun provideActivityEngine(): ActivityEngine = PlatformActivityEngine
}
