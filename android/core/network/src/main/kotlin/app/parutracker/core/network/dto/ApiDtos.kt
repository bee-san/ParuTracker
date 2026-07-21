package app.parutracker.core.network.dto

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = false)
data class ServerInfoDto(
    val name: String,
    @Json(name = "server_version") val serverVersion: String,
    @Json(name = "supported_api_versions") val supportedApiVersions: List<String>,
    @Json(name = "server_time") val serverTime: String,
    val capabilities: ServerCapabilitiesDto,
    val limits: ServerLimitsDto,
)

@JsonClass(generateAdapter = false)
data class ServerCapabilitiesDto(
    val websocket: Boolean,
    val exports: Boolean,
    val deletion: Boolean,
    @Json(name = "reverse_geocoding") val reverseGeocoding: Boolean,
    @Json(name = "map_style_url") val mapStyleUrl: String?,
    @Json(name = "geocoder_attribution") val geocoderAttribution: String?,
    @Json(name = "insecure_http") val insecureHttp: Boolean,
)

@JsonClass(generateAdapter = false)
data class ServerLimitsDto(
    @Json(name = "samples_per_batch") val samplesPerBatch: Int,
    @Json(name = "batch_compressed_bytes") val batchCompressedBytes: Int,
    @Json(name = "batch_decompressed_bytes") val batchDecompressedBytes: Int,
    @Json(name = "history_range_days") val historyRangeDays: Int,
    @Json(name = "page_size_max") val pageSizeMax: Int,
    @Json(name = "geojson_points_max") val geojsonPointsMax: Int,
)

@JsonClass(generateAdapter = false)
data class EnrollmentExchangeRequestDto(
    val code: String,
    @Json(name = "device_name") val deviceName: String,
    val platform: String = "android",
    @Json(name = "app_version") val appVersion: String,
    @Json(name = "client_instance_id") val clientInstanceId: String,
)

@JsonClass(generateAdapter = false)
data class EnrollmentExchangeResponseDto(
    @Json(name = "token_type") val tokenType: String,
    @Json(name = "device_token") val deviceToken: String,
    val user: UserDto,
    val device: DeviceDto,
    val server: ServerInfoDto,
)

@JsonClass(generateAdapter = false)
data class UserDto(
    val id: String,
    @Json(name = "display_name") val displayName: String,
    val timezone: String,
    @Json(name = "created_at") val createdAt: String,
)

@JsonClass(generateAdapter = false)
data class DeviceDto(
    val id: String,
    val name: String,
    val platform: String,
    @Json(name = "app_version") val appVersion: String,
    @Json(name = "created_at") val createdAt: String,
    @Json(name = "last_seen_at") val lastSeenAt: String?,
    @Json(name = "revoked_at") val revokedAt: String?,
    @Json(name = "is_current") val isCurrent: Boolean,
)

@JsonClass(generateAdapter = false)
data class SampleBatchRequestDto(val samples: List<LocationSampleDto>)

@JsonClass(generateAdapter = false)
data class LocationSampleDto(
    val id: String,
    @Json(name = "sequence_number") val sequenceNumber: Long,
    @Json(name = "captured_at") val capturedAt: String,
    val latitude: Double,
    val longitude: Double,
    @Json(name = "accuracy_m") val accuracyMetres: Double,
    @Json(name = "altitude_m") val altitudeMetres: Double?,
    @Json(name = "vertical_accuracy_m") val verticalAccuracyMetres: Double?,
    @Json(name = "speed_mps") val speedMetresPerSecond: Double?,
    @Json(name = "bearing_deg") val bearingDegrees: Double?,
    @Json(name = "bearing_accuracy_deg") val bearingAccuracyDegrees: Double?,
    val activity: SampleActivityDto?,
    @Json(name = "battery_percent") val batteryPercent: Int?,
    @Json(name = "is_charging") val isCharging: Boolean?,
    @Json(name = "is_mock") val isMock: Boolean,
    val provider: String,
    @Json(name = "client_timezone") val clientTimezone: String?,
    val metadata: Map<String, Any>?,
)

@JsonClass(generateAdapter = false)
data class SampleActivityDto(
    val type: String,
    val confidence: Double,
    val source: String,
)

@JsonClass(generateAdapter = false)
data class SampleBatchResponseDto(
    @Json(name = "accepted_ids") val acceptedIds: List<String>,
    @Json(name = "duplicate_ids") val duplicateIds: List<String>,
    val rejected: List<SampleRejectionDto>,
    @Json(name = "server_time") val serverTime: String,
    @Json(name = "next_cursor") val nextCursor: String?,
)

@JsonClass(generateAdapter = false)
data class SampleRejectionDto(
    val id: String,
    val code: String,
    val message: String,
)

@JsonClass(generateAdapter = false)
data class ProblemDto(
    val type: String,
    val title: String,
    val status: Int,
    val detail: String? = null,
    val instance: String? = null,
    val code: String,
    @Json(name = "request_id") val requestId: String,
    val errors: List<FieldErrorDto>? = null,
)

@JsonClass(generateAdapter = false)
data class FieldErrorDto(
    val path: String,
    val code: String,
    val message: String,
)
