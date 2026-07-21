package app.parutracker.core.network.dto

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = false)
data class PaginationDto(
    @Json(name = "has_more") val hasMore: Boolean,
    @Json(name = "next_cursor") val nextCursor: String?,
)

@JsonClass(generateAdapter = false)
data class PositionDto(
    val latitude: Double,
    val longitude: Double,
)

@JsonClass(generateAdapter = false)
data class BoundsDto(
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
)

@JsonClass(generateAdapter = false)
data class ActivityEstimateDto(
    val type: String,
    val confidence: Double,
    val source: String,
    val corrected: Boolean,
)

@JsonClass(generateAdapter = false)
data class MeResponseDto(
    val user: UserDto,
    val device: DeviceDto,
)

@JsonClass(generateAdapter = false)
data class UpdateMeRequestDto(
    @Json(name = "display_name") val displayName: String? = null,
    val timezone: String? = null,
)

@JsonClass(generateAdapter = false)
data class DeviceListDto(val data: List<DeviceDto>)

@JsonClass(generateAdapter = false)
data class UserSummaryDto(
    val id: String,
    @Json(name = "display_name") val displayName: String,
)

@JsonClass(generateAdapter = false)
data class CircleMemberDto(
    val user: UserSummaryDto,
    val role: String,
    @Json(name = "sharing_enabled") val sharingEnabled: Boolean,
    @Json(name = "sharing_started_at") val sharingStartedAt: String?,
    @Json(name = "joined_at") val joinedAt: String,
)

@JsonClass(generateAdapter = false)
data class CircleDto(
    val id: String,
    val name: String,
    @Json(name = "created_by") val createdBy: String,
    @Json(name = "created_at") val createdAt: String,
    val membership: CircleMemberDto,
    @Json(name = "member_count") val memberCount: Int,
)

@JsonClass(generateAdapter = false)
data class CircleListDto(
    val data: List<CircleDto>,
    val pagination: PaginationDto,
)

@JsonClass(generateAdapter = false)
data class CreateCircleRequestDto(val name: String)

@JsonClass(generateAdapter = false)
data class UpdateCircleRequestDto(val name: String)

@JsonClass(generateAdapter = false)
data class CircleMemberListDto(
    val data: List<CircleMemberDto>,
    val pagination: PaginationDto,
)

@JsonClass(generateAdapter = false)
data class UpdateCircleMemberRequestDto(val role: String)

@JsonClass(generateAdapter = false)
data class UpdateSharingRequestDto(
    @Json(name = "sharing_enabled") val sharingEnabled: Boolean,
)

@JsonClass(generateAdapter = false)
data class InvitationDto(
    val id: String,
    @Json(name = "circle_id") val circleId: String,
    @Json(name = "expires_at") val expiresAt: String,
    @Json(name = "max_uses") val maxUses: Int,
    @Json(name = "use_count") val useCount: Int,
    val status: String,
    @Json(name = "created_at") val createdAt: String,
    @Json(name = "created_by") val createdBy: String,
)

@JsonClass(generateAdapter = false)
data class CreatedInvitationDto(
    val invitation: InvitationDto,
    @Json(name = "invitation_token") val invitationToken: String,
)

@JsonClass(generateAdapter = false)
data class InvitationListDto(
    val data: List<InvitationDto>,
    val pagination: PaginationDto,
)

@JsonClass(generateAdapter = false)
data class CreateInvitationRequestDto(
    @Json(name = "expires_at") val expiresAt: String,
    @Json(name = "max_uses") val maxUses: Int,
)

@JsonClass(generateAdapter = false)
data class InvitationTokenRequestDto(
    @Json(name = "invitation_token") val invitationToken: String,
)

@JsonClass(generateAdapter = false)
data class JoinCircleRequestDto(
    @Json(name = "invitation_token") val invitationToken: String,
    @Json(name = "sharing_enabled") val sharingEnabled: Boolean,
)

@JsonClass(generateAdapter = false)
data class InvitationPreviewDto(
    @Json(name = "circle_id") val circleId: String,
    @Json(name = "circle_name") val circleName: String,
    @Json(name = "member_count") val memberCount: Int,
    @Json(name = "expires_at") val expiresAt: String,
)

@JsonClass(generateAdapter = false)
data class LatestLocationDto(
    @Json(name = "sample_id") val sampleId: String,
    @Json(name = "captured_at") val capturedAt: String,
    @Json(name = "received_at") val receivedAt: String,
    val position: PositionDto,
    @Json(name = "accuracy_m") val accuracyMetres: Double,
    val activity: ActivityEstimateDto,
    @Json(name = "battery_percent") val batteryPercent: Int?,
    @Json(name = "is_charging") val isCharging: Boolean? = null,
    @Json(name = "age_seconds") val ageSeconds: Long,
    val freshness: String,
)

@JsonClass(generateAdapter = false)
data class LatestMemberDto(
    val member: UserSummaryDto,
    @Json(name = "sharing_enabled") val sharingEnabled: Boolean,
    val location: LatestLocationDto?,
)

@JsonClass(generateAdapter = false)
data class LatestMembersResponseDto(
    @Json(name = "circle_id") val circleId: String,
    @Json(name = "generated_at") val generatedAt: String,
    val data: List<LatestMemberDto>,
)

@JsonClass(generateAdapter = false)
data class TrackSummaryDto(
    val id: String,
    @Json(name = "user_id") val userId: String,
    @Json(name = "started_at") val startedAt: String,
    @Json(name = "ended_at") val endedAt: String,
    @Json(name = "distance_m") val distanceMetres: Double,
    @Json(name = "duration_s") val durationSeconds: Long,
    @Json(name = "dominant_activity") val dominantActivity: String,
    val confidence: Double,
    @Json(name = "algorithm_version") val algorithmVersion: String,
    @Json(name = "updated_at") val updatedAt: String,
    val bounds: BoundsDto? = null,
)

@JsonClass(generateAdapter = false)
data class TrackSegmentDto(
    val id: String,
    @Json(name = "track_id") val trackId: String,
    @Json(name = "started_at") val startedAt: String,
    @Json(name = "ended_at") val endedAt: String,
    @Json(name = "distance_m") val distanceMetres: Double,
    @Json(name = "duration_s") val durationSeconds: Long,
    val activity: ActivityEstimateDto,
    @Json(name = "algorithm_version") val algorithmVersion: String,
)

@JsonClass(generateAdapter = false)
data class TrackDetailDto(
    val id: String,
    @Json(name = "user_id") val userId: String,
    @Json(name = "started_at") val startedAt: String,
    @Json(name = "ended_at") val endedAt: String,
    @Json(name = "distance_m") val distanceMetres: Double,
    @Json(name = "duration_s") val durationSeconds: Long,
    @Json(name = "dominant_activity") val dominantActivity: String,
    val confidence: Double,
    @Json(name = "algorithm_version") val algorithmVersion: String,
    @Json(name = "updated_at") val updatedAt: String,
    val bounds: BoundsDto? = null,
    val segments: List<TrackSegmentDto>,
)

@JsonClass(generateAdapter = false)
data class TrackListDto(
    val data: List<TrackSummaryDto>,
    val pagination: PaginationDto,
)

@JsonClass(generateAdapter = false)
data class GeoJsonLineStringDto(
    val type: String,
    val coordinates: List<List<Double>>,
)

@JsonClass(generateAdapter = false)
data class TrackFeaturePropertiesDto(
    @Json(name = "track_id") val trackId: String,
    @Json(name = "segment_id") val segmentId: String,
    @Json(name = "started_at") val startedAt: String,
    @Json(name = "ended_at") val endedAt: String,
    val activity: String,
    val confidence: Double,
    val source: String,
    val corrected: Boolean,
)

@JsonClass(generateAdapter = false)
data class TrackFeatureDto(
    val type: String,
    val id: String,
    val geometry: GeoJsonLineStringDto,
    val properties: TrackFeaturePropertiesDto,
)

@JsonClass(generateAdapter = false)
data class TrackFeatureCollectionDto(
    val type: String,
    val bbox: List<Double>,
    val features: List<TrackFeatureDto>,
)

@JsonClass(generateAdapter = false)
data class ConfidenceFactorDto(
    val name: String,
    val score: Double,
)

@JsonClass(generateAdapter = false)
data class VisitDto(
    val id: String,
    @Json(name = "user_id") val userId: String,
    @Json(name = "place_id") val placeId: String?,
    @Json(name = "started_at") val startedAt: String,
    @Json(name = "ended_at") val endedAt: String,
    @Json(name = "duration_s") val durationSeconds: Long,
    val center: PositionDto,
    @Json(name = "radius_m") val radiusMetres: Double,
    val status: String,
    val confidence: Double,
    @Json(name = "confidence_factors") val confidenceFactors: List<ConfidenceFactorDto>,
    val name: String?,
    @Json(name = "manual_override") val manualOverride: Boolean,
    @Json(name = "algorithm_version") val algorithmVersion: String,
    @Json(name = "updated_at") val updatedAt: String,
)

@JsonClass(generateAdapter = false)
data class TimelineItemDto(
    val type: String,
    @Json(name = "started_at") val startedAt: String,
    @Json(name = "ended_at") val endedAt: String,
    val visit: VisitDto? = null,
    val track: TrackSummaryDto? = null,
)

@JsonClass(generateAdapter = false)
data class TimelineSummaryDto(
    @Json(name = "distance_m") val distanceMetres: Double,
    @Json(name = "moving_duration_s") val movingDurationSeconds: Long,
    @Json(name = "stationary_duration_s") val stationaryDurationSeconds: Long,
    @Json(name = "confirmed_place_count") val confirmedPlaceCount: Int,
)

@JsonClass(generateAdapter = false)
data class TimelineResponseDto(
    @Json(name = "user_id") val userId: String,
    val date: String,
    val timezone: String,
    @Json(name = "day_started_at") val dayStartedAt: String,
    @Json(name = "day_ended_at") val dayEndedAt: String,
    val summary: TimelineSummaryDto,
    val bounds: BoundsDto?,
    val data: List<TimelineItemDto>,
    val pagination: PaginationDto,
)

@JsonClass(generateAdapter = false)
data class ActivityCorrectionRequestDto(val activity: String)

@JsonClass(generateAdapter = false)
data class PlaceDto(
    val id: String,
    val name: String,
    val category: String,
    val center: PositionDto,
    @Json(name = "radius_m") val radiusMetres: Double,
    val source: String,
    @Json(name = "visit_count") val visitCount: Int,
    @Json(name = "first_seen_at") val firstSeenAt: String?,
    @Json(name = "last_seen_at") val lastSeenAt: String?,
    @Json(name = "manually_edited_at") val manuallyEditedAt: String?,
    @Json(name = "created_at") val createdAt: String,
    @Json(name = "updated_at") val updatedAt: String,
)

@JsonClass(generateAdapter = false)
data class PlaceListDto(
    val data: List<PlaceDto>,
    val pagination: PaginationDto,
)

@JsonClass(generateAdapter = false)
data class CreatePlaceRequestDto(
    val name: String,
    val category: String,
    val center: PositionDto,
    @Json(name = "radius_m") val radiusMetres: Double,
)

@JsonClass(generateAdapter = false)
data class UpdatePlaceRequestDto(
    val name: String? = null,
    val category: String? = null,
    val center: PositionDto? = null,
    @Json(name = "radius_m") val radiusMetres: Double? = null,
)

@JsonClass(generateAdapter = false)
data class CreateExportRequestDto(
    val format: String,
    val datasets: List<String>,
    val from: String? = null,
    val to: String? = null,
)

@JsonClass(generateAdapter = false)
data class ExportArtifactDto(
    @Json(name = "download_path") val downloadPath: String,
    @Json(name = "content_type") val contentType: String,
    val filename: String,
    @Json(name = "size_bytes") val sizeBytes: Long,
    val sha256: String,
    @Json(name = "expires_at") val expiresAt: String,
)

@JsonClass(generateAdapter = false)
data class JobErrorDto(
    val code: String,
    val message: String,
)

@JsonClass(generateAdapter = false)
data class ExportJobDto(
    val id: String,
    val status: String,
    val format: String,
    val datasets: List<String>,
    @Json(name = "progress_percent") val progressPercent: Int,
    @Json(name = "created_at") val createdAt: String,
    @Json(name = "updated_at") val updatedAt: String,
    val artifact: ExportArtifactDto?,
    val error: JobErrorDto?,
)

@JsonClass(generateAdapter = false)
data class DeletionScopeDto(
    val scope: String,
    val from: String? = null,
    val to: String? = null,
    @Json(name = "device_id") val deviceId: String? = null,
)

@JsonClass(generateAdapter = false)
data class DeletionCountsDto(
    @Json(name = "raw_samples") val rawSamples: Long,
    val tracks: Long,
    @Json(name = "track_segments") val trackSegments: Long,
    val visits: Long,
    val places: Long,
    @Json(name = "activity_corrections") val activityCorrections: Long,
)

@JsonClass(generateAdapter = false)
data class DeletionPreviewDto(
    @Json(name = "preview_token") val previewToken: String,
    val scope: DeletionScopeDto,
    val counts: DeletionCountsDto,
    @Json(name = "rebuild_required") val rebuildRequired: Boolean,
    @Json(name = "expires_at") val expiresAt: String,
    val warnings: List<String>,
)

@JsonClass(generateAdapter = false)
data class ExecuteDeletionRequestDto(
    @Json(name = "preview_token") val previewToken: String,
    val scope: DeletionScopeDto,
    val confirmation: String,
)

@JsonClass(generateAdapter = false)
data class DeletionJobDto(
    val id: String,
    val scope: DeletionScopeDto,
    val status: String,
    @Json(name = "progress_percent") val progressPercent: Int,
    @Json(name = "deleted_counts") val deletedCounts: DeletionCountsDto,
    @Json(name = "created_at") val createdAt: String,
    @Json(name = "updated_at") val updatedAt: String,
    @Json(name = "completed_at") val completedAt: String?,
    val error: JobErrorDto?,
)

@JsonClass(generateAdapter = false)
data class RealtimeLocationEventDto(
    @Json(name = "event_id") val eventId: String,
    val type: String,
    @Json(name = "circle_id") val circleId: String,
    @Json(name = "member_id") val memberId: String,
    @Json(name = "occurred_at") val occurredAt: String,
    @Json(name = "captured_at") val capturedAt: String,
    val payload: LatestLocationDto,
)

@JsonClass(generateAdapter = false)
data class RealtimeSharingEventDto(
    @Json(name = "event_id") val eventId: String,
    val type: String,
    @Json(name = "circle_id") val circleId: String,
    @Json(name = "member_id") val memberId: String,
    @Json(name = "occurred_at") val occurredAt: String,
    val payload: UpdateSharingRequestDto,
)

@JsonClass(generateAdapter = false)
data class RealtimeResyncPayloadDto(val reason: String)

@JsonClass(generateAdapter = false)
data class RealtimeResyncEventDto(
    @Json(name = "event_id") val eventId: String,
    val type: String,
    @Json(name = "circle_id") val circleId: String,
    @Json(name = "member_id") val memberId: String,
    @Json(name = "occurred_at") val occurredAt: String,
    val payload: RealtimeResyncPayloadDto,
)
