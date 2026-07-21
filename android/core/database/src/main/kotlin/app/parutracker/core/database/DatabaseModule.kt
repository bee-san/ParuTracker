package app.parutracker.core.database

import android.content.Context
import app.parutracker.core.database.dao.LatestLocationDao
import app.parutracker.core.database.dao.ObservationDao
import app.parutracker.core.database.dao.ResponseCacheDao
import app.parutracker.core.database.dao.TimelineDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ParuTrackerDatabase =
        ParuTrackerDatabase.create(context)

    @Provides
    fun provideObservationDao(database: ParuTrackerDatabase): ObservationDao =
        database.observationDao()

    @Provides
    fun provideLatestLocationDao(database: ParuTrackerDatabase): LatestLocationDao =
        database.latestLocationDao()

    @Provides
    fun provideTimelineDao(database: ParuTrackerDatabase): TimelineDao =
        database.timelineDao()

    @Provides
    fun provideResponseCacheDao(database: ParuTrackerDatabase): ResponseCacheDao =
        database.responseCacheDao()
}
