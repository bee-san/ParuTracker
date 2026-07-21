package app.parutracker.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "observations",
    primaryKeys = ["server_scope", "id"],
    indices = [
        Index(
            value = ["server_scope", "client_instance_id", "sequence_number"],
            unique = true,
            name = "index_observations_device_sequence",
        ),
        Index(
            value = ["server_scope", "upload_state", "next_attempt_at_ms", "sequence_number"],
            name = "index_observations_pending_batch",
        ),
    ],
)
data class ObservationEntity(
    @ColumnInfo(name = "server_scope") val serverScope: String,
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "client_instance_id") val clientInstanceId: String,
    @ColumnInfo(name = "sequence_number") val sequenceNumber: Long,
    @ColumnInfo(name = "captured_at_ms") val capturedAtMs: Long,
    @ColumnInfo(name = "latitude") val latitude: Double,
    @ColumnInfo(name = "longitude") val longitude: Double,
    @ColumnInfo(name = "accuracy_m") val accuracyMetres: Double,
    @ColumnInfo(name = "altitude_m") val altitudeMetres: Double? = null,
    @ColumnInfo(name = "vertical_accuracy_m") val verticalAccuracyMetres: Double? = null,
    @ColumnInfo(name = "speed_mps") val speedMetresPerSecond: Double? = null,
    @ColumnInfo(name = "bearing_deg") val bearingDegrees: Double? = null,
    @ColumnInfo(name = "bearing_accuracy_deg") val bearingAccuracyDegrees: Double? = null,
    @ColumnInfo(name = "activity_type") val activityType: String? = null,
    @ColumnInfo(name = "activity_confidence") val activityConfidence: Double? = null,
    @ColumnInfo(name = "activity_source") val activitySource: String? = null,
    @ColumnInfo(name = "battery_percent") val batteryPercent: Int? = null,
    @ColumnInfo(name = "is_charging") val isCharging: Boolean? = null,
    @ColumnInfo(name = "is_mock") val isMock: Boolean,
    @ColumnInfo(name = "provider") val provider: String,
    @ColumnInfo(name = "client_timezone") val clientTimezone: String? = null,
    @ColumnInfo(name = "metadata_json") val metadataJson: String? = null,
    @ColumnInfo(name = "upload_state") val uploadState: String = UploadState.PENDING,
    @ColumnInfo(name = "attempt_count") val attemptCount: Int = 0,
    @ColumnInfo(name = "last_attempt_at_ms") val lastAttemptAtMs: Long? = null,
    @ColumnInfo(name = "next_attempt_at_ms") val nextAttemptAtMs: Long = 0,
    @ColumnInfo(name = "last_error_code") val lastErrorCode: String? = null,
    @ColumnInfo(name = "last_error_message") val lastErrorMessage: String? = null,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
)

object UploadState {
    const val PENDING = "pending"
    const val REJECTED = "rejected"
}
