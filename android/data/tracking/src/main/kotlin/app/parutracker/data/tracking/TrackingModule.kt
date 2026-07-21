package app.parutracker.data.tracking

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.time.Clock

@Module
@InstallIn(SingletonComponent::class)
object TrackingModule {
    @Provides
    fun provideClock(): Clock = Clock.systemUTC()
}
