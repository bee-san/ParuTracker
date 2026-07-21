package app.parutracker.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import app.parutracker.core.database.entity.LatestLocationEntity
import app.parutracker.core.database.entity.TimelineDayEntity
import app.parutracker.core.database.entity.TimelineItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface LatestLocationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(locations: List<LatestLocationEntity>)

    @Query(
        """
        SELECT * FROM latest_locations
        WHERE server_scope = :serverScope AND circle_id = :circleId
        ORDER BY display_name COLLATE NOCASE, member_id
        """,
    )
    fun observeCircle(serverScope: String, circleId: String): Flow<List<LatestLocationEntity>>

    @Query("DELETE FROM latest_locations WHERE server_scope = :serverScope")
    suspend fun clearServer(serverScope: String)
}

@Dao
interface TimelineDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDay(day: TimelineDayEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertItems(items: List<TimelineItemEntity>)

    @Query(
        """
        DELETE FROM timeline_items
        WHERE server_scope = :serverScope AND user_id = :userId
          AND local_date = :localDate AND timezone = :timezone
        """,
    )
    suspend fun deleteItems(
        serverScope: String,
        userId: String,
        localDate: String,
        timezone: String,
    )

    @Transaction
    suspend fun replaceDay(day: TimelineDayEntity, items: List<TimelineItemEntity>) {
        require(items.all {
            it.serverScope == day.serverScope &&
                it.userId == day.userId &&
                it.localDate == day.localDate &&
                it.timezone == day.timezone
        })
        upsertDay(day)
        deleteItems(day.serverScope, day.userId, day.localDate, day.timezone)
        upsertItems(items)
    }

    @Query(
        """
        SELECT * FROM timeline_days
        WHERE server_scope = :serverScope AND user_id = :userId
          AND local_date = :localDate AND timezone = :timezone
        """,
    )
    fun observeDayMetadata(
        serverScope: String,
        userId: String,
        localDate: String,
        timezone: String,
    ): Flow<TimelineDayEntity?>

    @Query(
        """
        SELECT * FROM timeline_items
        WHERE server_scope = :serverScope AND user_id = :userId
          AND local_date = :localDate AND timezone = :timezone
        ORDER BY ordinal
        """,
    )
    fun observeDayItems(
        serverScope: String,
        userId: String,
        localDate: String,
        timezone: String,
    ): Flow<List<TimelineItemEntity>>

    @Query("DELETE FROM timeline_days WHERE server_scope = :serverScope")
    suspend fun clearServer(serverScope: String)
}
