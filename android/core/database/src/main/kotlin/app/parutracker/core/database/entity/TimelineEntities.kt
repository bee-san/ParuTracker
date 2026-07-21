package app.parutracker.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "timeline_days",
    primaryKeys = ["server_scope", "user_id", "local_date", "timezone"],
)
data class TimelineDayEntity(
    @ColumnInfo(name = "server_scope") val serverScope: String,
    @ColumnInfo(name = "user_id") val userId: String,
    @ColumnInfo(name = "local_date") val localDate: String,
    @ColumnInfo(name = "timezone") val timezone: String,
    @ColumnInfo(name = "day_started_at_ms") val dayStartedAtMs: Long,
    @ColumnInfo(name = "day_ended_at_ms") val dayEndedAtMs: Long,
    @ColumnInfo(name = "distance_m") val distanceMetres: Double,
    @ColumnInfo(name = "moving_duration_s") val movingDurationSeconds: Long,
    @ColumnInfo(name = "stationary_duration_s") val stationaryDurationSeconds: Long,
    @ColumnInfo(name = "confirmed_place_count") val confirmedPlaceCount: Int,
    @ColumnInfo(name = "etag") val etag: String?,
    @ColumnInfo(name = "cached_at_ms") val cachedAtMs: Long,
)

@Entity(
    tableName = "timeline_items",
    primaryKeys = ["server_scope", "user_id", "local_date", "timezone", "item_id"],
    foreignKeys = [
        ForeignKey(
            entity = TimelineDayEntity::class,
            parentColumns = ["server_scope", "user_id", "local_date", "timezone"],
            childColumns = ["server_scope", "user_id", "local_date", "timezone"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["server_scope", "user_id", "local_date", "timezone"]),
        Index(
            value = ["server_scope", "user_id", "local_date", "timezone", "ordinal"],
            unique = true,
        ),
    ],
)
data class TimelineItemEntity(
    @ColumnInfo(name = "server_scope") val serverScope: String,
    @ColumnInfo(name = "user_id") val userId: String,
    @ColumnInfo(name = "local_date") val localDate: String,
    @ColumnInfo(name = "timezone") val timezone: String,
    @ColumnInfo(name = "item_id") val itemId: String,
    @ColumnInfo(name = "ordinal") val ordinal: Int,
    @ColumnInfo(name = "item_type") val itemType: String,
    @ColumnInfo(name = "started_at_ms") val startedAtMs: Long,
    @ColumnInfo(name = "ended_at_ms") val endedAtMs: Long,
    @ColumnInfo(name = "title") val title: String?,
    @ColumnInfo(name = "activity_type") val activityType: String?,
    @ColumnInfo(name = "distance_m") val distanceMetres: Double?,
    @ColumnInfo(name = "confidence") val confidence: Double?,
    @ColumnInfo(name = "latitude") val latitude: Double?,
    @ColumnInfo(name = "longitude") val longitude: Double?,
    @ColumnInfo(name = "radius_m") val radiusMetres: Double?,
    @ColumnInfo(name = "status") val status: String?,
)
