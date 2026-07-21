package app.parutracker.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "latest_locations",
    primaryKeys = ["server_scope", "circle_id", "member_id"],
    indices = [Index(value = ["server_scope", "circle_id", "captured_at_ms"])],
)
data class LatestLocationEntity(
    @ColumnInfo(name = "server_scope") val serverScope: String,
    @ColumnInfo(name = "circle_id") val circleId: String,
    @ColumnInfo(name = "member_id") val memberId: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "latitude") val latitude: Double,
    @ColumnInfo(name = "longitude") val longitude: Double,
    @ColumnInfo(name = "accuracy_m") val accuracyMetres: Double,
    @ColumnInfo(name = "captured_at_ms") val capturedAtMs: Long,
    @ColumnInfo(name = "activity_type") val activityType: String,
    @ColumnInfo(name = "activity_confidence") val activityConfidence: Double?,
    @ColumnInfo(name = "battery_percent") val batteryPercent: Int?,
    @ColumnInfo(name = "sharing_enabled") val sharingEnabled: Boolean,
    @ColumnInfo(name = "cached_at_ms") val cachedAtMs: Long,
)
