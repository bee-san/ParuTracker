package app.parutracker.core.network.model

import app.parutracker.core.network.dto.ActivityEstimateDto
import app.parutracker.core.network.dto.BoundsDto
import app.parutracker.core.network.dto.CircleDto
import app.parutracker.core.network.dto.CircleListDto
import app.parutracker.core.network.dto.CircleMemberDto
import app.parutracker.core.network.dto.CircleMemberListDto
import app.parutracker.core.network.dto.ConfidenceFactorDto
import app.parutracker.core.network.dto.CreatedInvitationDto
import app.parutracker.core.network.dto.DeletionCountsDto
import app.parutracker.core.network.dto.DeletionJobDto
import app.parutracker.core.network.dto.DeletionPreviewDto
import app.parutracker.core.network.dto.DeletionScopeDto
import app.parutracker.core.network.dto.DeviceDto
import app.parutracker.core.network.dto.DeviceListDto
import app.parutracker.core.network.dto.ExportArtifactDto
import app.parutracker.core.network.dto.ExportJobDto
import app.parutracker.core.network.dto.InvitationDto
import app.parutracker.core.network.dto.InvitationListDto
import app.parutracker.core.network.dto.InvitationPreviewDto
import app.parutracker.core.network.dto.JobErrorDto
import app.parutracker.core.network.dto.LatestLocationDto
import app.parutracker.core.network.dto.LatestMemberDto
import app.parutracker.core.network.dto.LatestMembersResponseDto
import app.parutracker.core.network.dto.MeResponseDto
import app.parutracker.core.network.dto.PaginationDto
import app.parutracker.core.network.dto.PlaceDto
import app.parutracker.core.network.dto.PlaceListDto
import app.parutracker.core.network.dto.PositionDto
import app.parutracker.core.network.dto.ProblemDto
import app.parutracker.core.network.dto.RealtimeLocationEventDto
import app.parutracker.core.network.dto.RealtimeResyncEventDto
import app.parutracker.core.network.dto.RealtimeSharingEventDto
import app.parutracker.core.network.dto.TimelineItemDto
import app.parutracker.core.network.dto.TimelineResponseDto
import app.parutracker.core.network.dto.TimelineSummaryDto
import app.parutracker.core.network.dto.TrackDetailDto
import app.parutracker.core.network.dto.TrackFeatureCollectionDto
import app.parutracker.core.network.dto.TrackFeatureDto
import app.parutracker.core.network.dto.TrackFeaturePropertiesDto
import app.parutracker.core.network.dto.TrackListDto
import app.parutracker.core.network.dto.TrackSegmentDto
import app.parutracker.core.network.dto.TrackSummaryDto
import app.parutracker.core.network.dto.UserDto
import app.parutracker.core.network.dto.UserSummaryDto
import app.parutracker.core.network.dto.VisitDto
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class PageInfo(
    val hasMore: Boolean,
    val nextCursor: String?,
)

data class Position(
    val latitude: Double,
    val longitude: Double,
)

data class Bounds(
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
)

enum class DerivedActivity(val wireValue: String) {
    STATIONARY("stationary"),
    WALKING("walking"),
    RUNNING("running"),
    CYCLING("cycling"),
    DRIVING("driving"),
    UNKNOWN("unknown"),
}

enum class ActivitySource(val wireValue: String) {
    CLIENT_ACTIVITY_RECOGNITION("client_activity_recognition"),
    PROVIDER_SPEED("provider_speed"),
    SERVER_INFERRED("server_inferred"),
    MANUAL("manual"),
}

data class ActivityEstimate(
    val type: DerivedActivity,
    val confidence: Double,
    val source: ActivitySource,
    val corrected: Boolean,
)

data class AccountUser(
    val id: String,
    val displayName: String,
    val timezone: ZoneId,
    val createdAt: Instant,
)

data class RegisteredDevice(
    val id: String,
    val name: String,
    val platform: String,
    val appVersion: String,
    val createdAt: Instant,
    val lastSeenAt: Instant?,
    val revokedAt: Instant?,
    val isCurrent: Boolean,
)

data class Identity(
    val user: AccountUser,
    val device: RegisteredDevice,
)

data class UserSummary(
    val id: String,
    val displayName: String,
)

enum class CircleRole(val wireValue: String) {
    OWNER("owner"),
    MEMBER("member"),
}

data class CircleMember(
    val user: UserSummary,
    val role: CircleRole,
    val sharingEnabled: Boolean,
    val sharingStartedAt: Instant?,
    val joinedAt: Instant,
)

data class Circle(
    val id: String,
    val name: String,
    val createdBy: String,
    val createdAt: Instant,
    val membership: CircleMember,
    val memberCount: Int,
)

data class CirclePage(
    val data: List<Circle>,
    val pagination: PageInfo,
)

data class CircleMemberPage(
    val data: List<CircleMember>,
    val pagination: PageInfo,
)

enum class InvitationStatus(val wireValue: String) {
    ACTIVE("active"),
    EXHAUSTED("exhausted"),
    EXPIRED("expired"),
    REVOKED("revoked"),
}

data class Invitation(
    val id: String,
    val circleId: String,
    val expiresAt: Instant,
    val maxUses: Int,
    val useCount: Int,
    val status: InvitationStatus,
    val createdAt: Instant,
    val createdBy: String,
)

data class CreatedInvitation(
    val invitation: Invitation,
    val invitationToken: String,
)

data class InvitationPage(
    val data: List<Invitation>,
    val pagination: PageInfo,
)

data class InvitationPreview(
    val circleId: String,
    val circleName: String,
    val memberCount: Int,
    val expiresAt: Instant,
)

enum class LocationFreshness(val wireValue: String) {
    FRESH("fresh"),
    STALE("stale"),
    LOST("lost"),
}

data class LatestLocation(
    val sampleId: String,
    val capturedAt: Instant,
    val receivedAt: Instant,
    val position: Position,
    val accuracyMetres: Double,
    val activity: ActivityEstimate,
    val batteryPercent: Int?,
    val isCharging: Boolean?,
    val ageSeconds: Long,
    val freshness: LocationFreshness,
)

data class LatestMember(
    val member: UserSummary,
    val sharingEnabled: Boolean,
    val location: LatestLocation?,
)

data class LatestMembers(
    val circleId: String,
    val generatedAt: Instant,
    val data: List<LatestMember>,
)

data class TrackSummary(
    val id: String,
    val userId: String,
    val startedAt: Instant,
    val endedAt: Instant,
    val distanceMetres: Double,
    val durationSeconds: Long,
    val dominantActivity: DerivedActivity,
    val confidence: Double,
    val algorithmVersion: String,
    val updatedAt: Instant,
    val bounds: Bounds?,
)

data class TrackSegment(
    val id: String,
    val trackId: String,
    val startedAt: Instant,
    val endedAt: Instant,
    val distanceMetres: Double,
    val durationSeconds: Long,
    val activity: ActivityEstimate,
    val algorithmVersion: String,
)

data class TrackDetail(
    val summary: TrackSummary,
    val segments: List<TrackSegment>,
)

data class TrackPage(
    val data: List<TrackSummary>,
    val pagination: PageInfo,
)

data class GeoJsonPosition(
    val longitude: Double,
    val latitude: Double,
    val altitudeMetres: Double?,
)

data class TrackFeatureProperties(
    val trackId: String,
    val segmentId: String,
    val startedAt: Instant,
    val endedAt: Instant,
    val activity: DerivedActivity,
    val confidence: Double,
    val source: ActivitySource,
    val corrected: Boolean,
)

data class TrackFeature(
    val id: String,
    val coordinates: List<GeoJsonPosition>,
    val properties: TrackFeatureProperties,
)

data class TrackFeatureCollection(
    val bounds: Bounds,
    val features: List<TrackFeature>,
)

enum class VisitStatus(val wireValue: String) {
    SUGGESTED("suggested"),
    CONFIRMED("confirmed"),
    DECLINED("declined"),
}

data class ConfidenceFactor(
    val name: String,
    val score: Double,
)

data class Visit(
    val id: String,
    val userId: String,
    val placeId: String?,
    val startedAt: Instant,
    val endedAt: Instant,
    val durationSeconds: Long,
    val center: Position,
    val radiusMetres: Double,
    val status: VisitStatus,
    val confidence: Double,
    val confidenceFactors: List<ConfidenceFactor>,
    val name: String?,
    val manualOverride: Boolean,
    val algorithmVersion: String,
    val updatedAt: Instant,
)

sealed interface TimelineItem {
    val startedAt: Instant
    val endedAt: Instant

    data class Journey(
        override val startedAt: Instant,
        override val endedAt: Instant,
        val track: TrackSummary,
    ) : TimelineItem

    data class Stay(
        override val startedAt: Instant,
        override val endedAt: Instant,
        val visit: Visit,
    ) : TimelineItem
}

data class TimelineSummary(
    val distanceMetres: Double,
    val movingDurationSeconds: Long,
    val stationaryDurationSeconds: Long,
    val confirmedPlaceCount: Int,
)

data class TimelineDay(
    val userId: String,
    val date: LocalDate,
    val timezone: ZoneId,
    val dayStartedAt: Instant,
    val dayEndedAt: Instant,
    val summary: TimelineSummary,
    val bounds: Bounds?,
    val data: List<TimelineItem>,
    val pagination: PageInfo,
)

enum class PlaceCategory(val wireValue: String) {
    HOME("home"),
    WORK("work"),
    SCHOOL("school"),
    FAMILY("family"),
    FOOD("food"),
    SHOPPING("shopping"),
    RECREATION("recreation"),
    TRAVEL("travel"),
    OTHER("other"),
}

enum class PlaceSource(val wireValue: String) {
    MANUAL("manual"),
    VISIT_CLUSTER("visit_cluster"),
    REVERSE_GEOCODER("reverse_geocoder"),
}

data class Place(
    val id: String,
    val name: String,
    val category: PlaceCategory,
    val center: Position,
    val radiusMetres: Double,
    val source: PlaceSource,
    val visitCount: Int,
    val firstSeenAt: Instant?,
    val lastSeenAt: Instant?,
    val manuallyEditedAt: Instant?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class PlacePage(
    val data: List<Place>,
    val pagination: PageInfo,
)

enum class ExportFormat(val wireValue: String) {
    GEOJSON("geojson"),
    GPX("gpx"),
    JSON("json"),
}

enum class ExportDataset(val wireValue: String) {
    RAW_SAMPLES("raw_samples"),
    TRACKS("tracks"),
    VISITS("visits"),
    PLACES("places"),
    CORRECTIONS("corrections"),
}

enum class JobStatus(val wireValue: String) {
    QUEUED("queued"),
    RUNNING("running"),
    COMPLETED("completed"),
    FAILED("failed"),
    CANCELED("canceled"),
}

data class JobError(
    val code: String,
    val message: String,
)

data class ExportArtifact(
    val downloadPath: String,
    val contentType: String,
    val filename: String,
    val sizeBytes: Long,
    val sha256: String,
    val expiresAt: Instant,
)

data class ExportJob(
    val id: String,
    val status: JobStatus,
    val format: ExportFormat,
    val datasets: Set<ExportDataset>,
    val progressPercent: Int,
    val createdAt: Instant,
    val updatedAt: Instant,
    val artifact: ExportArtifact?,
    val error: JobError?,
)

sealed interface DeletionScope {
    data class Range(val from: Instant, val to: Instant) : DeletionScope
    data class Device(val deviceId: String) : DeletionScope
    data object AllLocationData : DeletionScope
    data object Account : DeletionScope
}

data class DeletionCounts(
    val rawSamples: Long,
    val tracks: Long,
    val trackSegments: Long,
    val visits: Long,
    val places: Long,
    val activityCorrections: Long,
)

data class DeletionPreview(
    val previewToken: String,
    val scope: DeletionScope,
    val counts: DeletionCounts,
    val rebuildRequired: Boolean,
    val expiresAt: Instant,
    val warnings: List<String>,
)

enum class DeletionJobStatus(val wireValue: String) {
    QUEUED("queued"),
    DELETING("deleting"),
    REBUILDING("rebuilding"),
    COMPLETED("completed"),
    FAILED("failed"),
}

data class DeletionJob(
    val id: String,
    val scope: DeletionScope,
    val status: DeletionJobStatus,
    val progressPercent: Int,
    val deletedCounts: DeletionCounts,
    val createdAt: Instant,
    val updatedAt: Instant,
    val completedAt: Instant?,
    val error: JobError?,
)

sealed interface RealtimeEvent {
    val eventId: String
    val circleId: String
    val memberId: String
    val occurredAt: Instant

    data class LocationUpdated(
        override val eventId: String,
        override val circleId: String,
        override val memberId: String,
        override val occurredAt: Instant,
        val capturedAt: Instant,
        val location: LatestLocation,
    ) : RealtimeEvent

    data class SharingChanged(
        override val eventId: String,
        override val circleId: String,
        override val memberId: String,
        override val occurredAt: Instant,
        val sharingEnabled: Boolean,
    ) : RealtimeEvent

    data class ResyncRequired(
        override val eventId: String,
        override val circleId: String,
        override val memberId: String,
        override val occurredAt: Instant,
        val reason: ResyncReason,
    ) : RealtimeEvent
}

enum class ResyncReason(val wireValue: String) {
    CURSOR_EXPIRED("cursor_expired"),
    AUTHORIZATION_CHANGED("authorization_changed"),
    BUFFER_OVERFLOW("buffer_overflow"),
}

data class ApiProblem(
    val type: String,
    val title: String,
    val status: Int,
    val detail: String?,
    val instance: String?,
    val code: String,
    val requestId: String,
    val errors: List<ApiFieldError>,
)

data class ApiFieldError(
    val path: String,
    val code: String,
    val message: String,
)

fun PaginationDto.toModel(): PageInfo {
    require(nextCursor == null || nextCursor.length in 1..2048)
    require(!hasMore || nextCursor != null)
    return PageInfo(hasMore, nextCursor)
}

fun PositionDto.toModel(): Position {
    require(latitude.isFinite() && latitude in -90.0..90.0)
    require(longitude.isFinite() && longitude in -180.0..180.0)
    return Position(latitude, longitude)
}

fun BoundsDto.toModel(): Bounds {
    require(west.isFinite() && west in -180.0..180.0)
    require(east.isFinite() && east in -180.0..180.0)
    require(south.isFinite() && south in -90.0..90.0)
    require(north.isFinite() && north in -90.0..90.0)
    require(south <= north)
    return Bounds(west, south, east, north)
}

fun ActivityEstimateDto.toModel(): ActivityEstimate {
    require(confidence.isFinite() && confidence in 0.0..1.0)
    return ActivityEstimate(
        type = enumByWire<DerivedActivity>(type),
        confidence = confidence,
        source = enumByWire<ActivitySource>(source),
        corrected = corrected,
    )
}

fun UserDto.toAccountUser(): AccountUser {
    requireUuid(id)
    requireText(displayName, 80)
    return AccountUser(id, displayName, ZoneId.of(timezone), parseInstant(createdAt))
}

fun DeviceDto.toRegisteredDevice(): RegisteredDevice {
    requireUuid(id)
    requireText(name, 80)
    require(platform == "android")
    requireText(appVersion, 64)
    val created = parseInstant(createdAt)
    val lastSeen = lastSeenAt?.let(::parseInstant)
    val revoked = revokedAt?.let(::parseInstant)
    require(lastSeen == null || !lastSeen.isBefore(created))
    require(revoked == null || !revoked.isBefore(created))
    return RegisteredDevice(
        id, name, platform, appVersion, created, lastSeen, revoked, isCurrent,
    )
}

fun MeResponseDto.toModel(): Identity = Identity(user.toAccountUser(), device.toRegisteredDevice())

fun DeviceListDto.toModel(): List<RegisteredDevice> {
    require(data.size <= 100)
    return data.map(DeviceDto::toRegisteredDevice).requireUniqueBy(RegisteredDevice::id)
}

fun UserSummaryDto.toModel(): UserSummary {
    requireUuid(id)
    requireText(displayName, 80)
    return UserSummary(id, displayName)
}

fun CircleMemberDto.toModel(): CircleMember {
    val joined = parseInstant(joinedAt)
    val sharingStarted = sharingStartedAt?.let(::parseInstant)
    require(sharingEnabled == (sharingStarted != null))
    require(sharingStarted == null || !sharingStarted.isBefore(joined))
    return CircleMember(
        user.toModel(),
        enumByWire<CircleRole>(role),
        sharingEnabled,
        sharingStarted,
        joined,
    )
}

fun CircleDto.toModel(): Circle {
    requireUuid(id)
    requireUuid(createdBy)
    requireText(name, 80)
    require(memberCount in 1..100)
    return Circle(id, name, createdBy, parseInstant(createdAt), membership.toModel(), memberCount)
}

fun CircleListDto.toModel(): CirclePage {
    require(data.size <= 100)
    return CirclePage(data.map(CircleDto::toModel).requireUniqueBy(Circle::id), pagination.toModel())
}

fun CircleMemberListDto.toModel(): CircleMemberPage {
    require(data.size <= 100)
    return CircleMemberPage(
        data.map(CircleMemberDto::toModel).requireUniqueBy { it.user.id },
        pagination.toModel(),
    )
}

fun InvitationDto.toModel(): Invitation {
    requireUuid(id)
    requireUuid(circleId)
    requireUuid(createdBy)
    require(maxUses in 1..100)
    require(useCount in 0..maxUses)
    return Invitation(
        id,
        circleId,
        parseInstant(expiresAt),
        maxUses,
        useCount,
        enumByWire<InvitationStatus>(status),
        parseInstant(createdAt),
        createdBy,
    )
}

fun CreatedInvitationDto.toModel(): CreatedInvitation {
    requireToken(invitationToken, 32, 256)
    return CreatedInvitation(invitation.toModel(), invitationToken)
}

fun InvitationListDto.toModel(): InvitationPage {
    require(data.size <= 100)
    return InvitationPage(
        data.map(InvitationDto::toModel).requireUniqueBy(Invitation::id),
        pagination.toModel(),
    )
}

fun InvitationPreviewDto.toModel(): InvitationPreview {
    requireUuid(circleId)
    requireText(circleName, 80)
    require(memberCount in 1..100)
    return InvitationPreview(circleId, circleName, memberCount, parseInstant(expiresAt))
}

fun LatestLocationDto.toModel(): LatestLocation {
    requireUuid(sampleId)
    require(accuracyMetres.isFinite() && accuracyMetres in 0.0..100_000.0)
    require(batteryPercent == null || batteryPercent in 0..100)
    require(ageSeconds in 0..315_576_000)
    val captured = parseInstant(capturedAt)
    val received = parseInstant(receivedAt)
    require(!received.isBefore(captured.minusSeconds(86_400)))
    return LatestLocation(
        sampleId,
        captured,
        received,
        position.toModel(),
        accuracyMetres,
        activity.toModel(),
        batteryPercent,
        isCharging,
        ageSeconds,
        enumByWire<LocationFreshness>(freshness),
    )
}

fun LatestMemberDto.toModel(): LatestMember {
    require(sharingEnabled || location == null)
    return LatestMember(member.toModel(), sharingEnabled, location?.toModel())
}

fun LatestMembersResponseDto.toModel(): LatestMembers {
    requireUuid(circleId)
    require(data.size <= 100)
    return LatestMembers(
        circleId,
        parseInstant(generatedAt),
        data.map(LatestMemberDto::toModel).requireUniqueBy { it.member.id },
    )
}

fun TrackSummaryDto.toModel(): TrackSummary = mapTrackSummary(
    id = id,
    userId = userId,
    startedAt = startedAt,
    endedAt = endedAt,
    distanceMetres = distanceMetres,
    durationSeconds = durationSeconds,
    dominantActivity = dominantActivity,
    confidence = confidence,
    algorithmVersion = algorithmVersion,
    updatedAt = updatedAt,
    bounds = bounds,
)

fun TrackSegmentDto.toModel(): TrackSegment {
    requireUuid(id)
    requireUuid(trackId)
    require(distanceMetres.isFinite() && distanceMetres in 0.0..100_000_000.0)
    require(durationSeconds in 0..315_576_000)
    requireText(algorithmVersion, 64)
    val start = parseInstant(startedAt)
    val end = parseInstant(endedAt)
    require(!end.isBefore(start))
    return TrackSegment(
        id,
        trackId,
        start,
        end,
        distanceMetres,
        durationSeconds,
        activity.toModel(),
        algorithmVersion,
    )
}

fun TrackDetailDto.toModel(): TrackDetail {
    val summary = mapTrackSummary(
        id, userId, startedAt, endedAt, distanceMetres, durationSeconds,
        dominantActivity, confidence, algorithmVersion, updatedAt, bounds,
    )
    require(segments.size <= 1000)
    val mapped = segments.map(TrackSegmentDto::toModel).requireUniqueBy(TrackSegment::id)
    require(mapped.all { it.trackId == summary.id })
    require(mapped.zipWithNext().all { (left, right) -> !right.startedAt.isBefore(left.startedAt) })
    return TrackDetail(summary, mapped)
}

fun TrackListDto.toModel(): TrackPage {
    require(data.size <= 100)
    return TrackPage(
        data.map(TrackSummaryDto::toModel).requireUniqueBy(TrackSummary::id),
        pagination.toModel(),
    )
}

fun TrackFeatureCollectionDto.toModel(): TrackFeatureCollection {
    require(type == "FeatureCollection")
    require(bbox.size == 4)
    val bounds = BoundsDto(bbox[0], bbox[1], bbox[2], bbox[3]).toModel()
    require(features.size <= 1000)
    return TrackFeatureCollection(
        bounds,
        features.map(TrackFeatureDto::toModel).requireUniqueBy(TrackFeature::id),
    )
}

fun TrackFeatureDto.toModel(): TrackFeature {
    require(type == "Feature")
    requireUuid(id)
    require(geometry.type == "LineString")
    require(geometry.coordinates.size in 2..10_000)
    return TrackFeature(
        id,
        geometry.coordinates.map(::mapGeoJsonPosition),
        properties.toModel(),
    )
}

fun TrackFeaturePropertiesDto.toModel(): TrackFeatureProperties {
    requireUuid(trackId)
    requireUuid(segmentId)
    require(confidence.isFinite() && confidence in 0.0..1.0)
    val start = parseInstant(startedAt)
    val end = parseInstant(endedAt)
    require(!end.isBefore(start))
    return TrackFeatureProperties(
        trackId,
        segmentId,
        start,
        end,
        enumByWire<DerivedActivity>(activity),
        confidence,
        enumByWire<ActivitySource>(source),
        corrected,
    )
}

fun ConfidenceFactorDto.toModel(): ConfidenceFactor {
    require(name in CONFIDENCE_FACTORS)
    require(score.isFinite() && score in 0.0..1.0)
    return ConfidenceFactor(name, score)
}

fun VisitDto.toModel(): Visit {
    requireUuid(id)
    requireUuid(userId)
    placeId?.let(::requireUuid)
    require(durationSeconds in 0..315_576_000)
    require(radiusMetres.isFinite() && radiusMetres in 0.0..100_000.0)
    require(confidence.isFinite() && confidence in 0.0..1.0)
    require(confidenceFactors.size <= 10)
    name?.let { requireText(it, 120) }
    requireText(algorithmVersion, 64)
    val start = parseInstant(startedAt)
    val end = parseInstant(endedAt)
    require(!end.isBefore(start))
    return Visit(
        id,
        userId,
        placeId,
        start,
        end,
        durationSeconds,
        center.toModel(),
        radiusMetres,
        enumByWire<VisitStatus>(status),
        confidence,
        confidenceFactors.map(ConfidenceFactorDto::toModel).requireUniqueBy(ConfidenceFactor::name),
        name,
        manualOverride,
        algorithmVersion,
        parseInstant(updatedAt),
    )
}

fun TimelineItemDto.toModel(): TimelineItem {
    val start = parseInstant(startedAt)
    val end = parseInstant(endedAt)
    require(!end.isBefore(start))
    return when (type) {
        "journey" -> {
            require(track != null && visit == null)
            TimelineItem.Journey(start, end, track.toModel())
        }
        "visit" -> {
            require(visit != null && track == null)
            TimelineItem.Stay(start, end, visit.toModel())
        }
        else -> throw IllegalArgumentException("Unknown timeline item type: $type")
    }
}

fun TimelineSummaryDto.toModel(): TimelineSummary {
    require(distanceMetres.isFinite() && distanceMetres in 0.0..100_000_000.0)
    require(movingDurationSeconds in 0..86_400)
    require(stationaryDurationSeconds in 0..86_400)
    require(confirmedPlaceCount in 0..10_000)
    return TimelineSummary(
        distanceMetres,
        movingDurationSeconds,
        stationaryDurationSeconds,
        confirmedPlaceCount,
    )
}

fun TimelineResponseDto.toModel(): TimelineDay {
    requireUuid(userId)
    require(data.size <= 100)
    val parsedDate = LocalDate.parse(date)
    val zone = ZoneId.of(timezone)
    val start = parseInstant(dayStartedAt)
    val end = parseInstant(dayEndedAt)
    require(end.isAfter(start))
    val items = data.map(TimelineItemDto::toModel)
    require(items.zipWithNext().all { (left, right) -> !right.startedAt.isBefore(left.startedAt) })
    return TimelineDay(
        userId,
        parsedDate,
        zone,
        start,
        end,
        summary.toModel(),
        bounds?.toModel(),
        items,
        pagination.toModel(),
    )
}

fun PlaceDto.toModel(): Place {
    requireUuid(id)
    requireText(name, 120)
    require(radiusMetres.isFinite() && radiusMetres in 5.0..5_000.0)
    require(visitCount >= 0)
    val created = parseInstant(createdAt)
    val updated = parseInstant(updatedAt)
    require(!updated.isBefore(created))
    return Place(
        id,
        name,
        enumByWire<PlaceCategory>(category),
        center.toModel(),
        radiusMetres,
        enumByWire<PlaceSource>(source),
        visitCount,
        firstSeenAt?.let(::parseInstant),
        lastSeenAt?.let(::parseInstant),
        manuallyEditedAt?.let(::parseInstant),
        created,
        updated,
    )
}

fun PlaceListDto.toModel(): PlacePage {
    require(data.size <= 100)
    return PlacePage(
        data.map(PlaceDto::toModel).requireUniqueBy(Place::id),
        pagination.toModel(),
    )
}

fun JobErrorDto.toModel(): JobError {
    require(ERROR_CODE.matches(code))
    requireText(message, 512)
    return JobError(code, message)
}

fun ExportArtifactDto.toModel(): ExportArtifact {
    require(DOWNLOAD_PATH.matches(downloadPath))
    require(contentType in EXPORT_CONTENT_TYPES)
    require(FILENAME.matches(filename) && filename.length <= 180)
    require(sizeBytes in 0..1_099_511_627_776L)
    require(SHA256.matches(sha256))
    return ExportArtifact(
        downloadPath,
        contentType,
        filename,
        sizeBytes,
        sha256,
        parseInstant(expiresAt),
    )
}

fun ExportJobDto.toModel(): ExportJob {
    requireUuid(id)
    require(datasets.size in 1..5)
    require(progressPercent in 0..100)
    val mappedDatasets = datasets.map { enumByWire<ExportDataset>(it) }.toSet()
    require(mappedDatasets.size == datasets.size)
    return ExportJob(
        id,
        enumByWire<JobStatus>(status),
        enumByWire<ExportFormat>(format),
        mappedDatasets,
        progressPercent,
        parseInstant(createdAt),
        parseInstant(updatedAt),
        artifact?.toModel(),
        error?.toModel(),
    )
}

fun DeletionScopeDto.toModel(): DeletionScope = when (scope) {
    "range" -> {
        require(from != null && to != null && deviceId == null)
        val start = parseInstant(from)
        val end = parseInstant(to)
        require(end.isAfter(start))
        DeletionScope.Range(start, end)
    }
    "device" -> {
        require(from == null && to == null && deviceId != null)
        requireUuid(deviceId)
        DeletionScope.Device(deviceId)
    }
    "all_location_data" -> {
        require(from == null && to == null && deviceId == null)
        DeletionScope.AllLocationData
    }
    "account" -> {
        require(from == null && to == null && deviceId == null)
        DeletionScope.Account
    }
    else -> throw IllegalArgumentException("Unknown deletion scope: $scope")
}

fun DeletionScope.toDto(): DeletionScopeDto = when (this) {
    is DeletionScope.Range -> {
        require(to.isAfter(from))
        DeletionScopeDto(scope = "range", from = from.toString(), to = to.toString())
    }
    is DeletionScope.Device -> {
        requireUuid(deviceId)
        DeletionScopeDto(scope = "device", deviceId = deviceId)
    }
    DeletionScope.AllLocationData -> DeletionScopeDto(scope = "all_location_data")
    DeletionScope.Account -> DeletionScopeDto(scope = "account")
}

fun DeletionCountsDto.toModel(): DeletionCounts {
    require(listOf(rawSamples, tracks, trackSegments, visits, places, activityCorrections).all { it >= 0 })
    return DeletionCounts(rawSamples, tracks, trackSegments, visits, places, activityCorrections)
}

fun DeletionPreviewDto.toModel(): DeletionPreview {
    requireToken(previewToken, 32, 512)
    require(warnings.size <= 10)
    warnings.forEach { requireText(it, 512) }
    return DeletionPreview(
        previewToken,
        scope.toModel(),
        counts.toModel(),
        rebuildRequired,
        parseInstant(expiresAt),
        warnings,
    )
}

fun DeletionJobDto.toModel(): DeletionJob {
    requireUuid(id)
    require(progressPercent in 0..100)
    return DeletionJob(
        id,
        scope.toModel(),
        enumByWire<DeletionJobStatus>(status),
        progressPercent,
        deletedCounts.toModel(),
        parseInstant(createdAt),
        parseInstant(updatedAt),
        completedAt?.let(::parseInstant),
        error?.toModel(),
    )
}

fun RealtimeLocationEventDto.toModel(): RealtimeEvent.LocationUpdated {
    require(type == "location.updated")
    val base = realtimeBase(eventId, circleId, memberId, occurredAt)
    val capture = parseInstant(capturedAt)
    val location = payload.toModel()
    require(capture == location.capturedAt)
    return RealtimeEvent.LocationUpdated(
        base.eventId, base.circleId, base.memberId, base.occurredAt, capture, location,
    )
}

fun RealtimeSharingEventDto.toModel(): RealtimeEvent.SharingChanged {
    require(type == "sharing.changed")
    val base = realtimeBase(eventId, circleId, memberId, occurredAt)
    return RealtimeEvent.SharingChanged(
        base.eventId,
        base.circleId,
        base.memberId,
        base.occurredAt,
        payload.sharingEnabled,
    )
}

fun RealtimeResyncEventDto.toModel(): RealtimeEvent.ResyncRequired {
    require(type == "resync_required")
    val base = realtimeBase(eventId, circleId, memberId, occurredAt)
    return RealtimeEvent.ResyncRequired(
        base.eventId,
        base.circleId,
        base.memberId,
        base.occurredAt,
        enumByWire<ResyncReason>(payload.reason),
    )
}

fun ProblemDto.toModel(): ApiProblem {
    require(status in 400..599)
    require(type.length <= 512)
    URI(type)
    requireText(title, 128)
    detail?.let { require(it.length <= 2048) }
    instance?.let {
        require(it.length <= 512)
        URI(it)
    }
    require(ERROR_CODE.matches(code))
    requireUuid(requestId)
    val mappedErrors = errors.orEmpty().map {
        requireText(it.path, 256)
        require(ERROR_CODE.matches(it.code))
        requireText(it.message, 512)
        ApiFieldError(it.path, it.code, it.message)
    }
    require(mappedErrors.size <= 100)
    return ApiProblem(type, title, status, detail, instance, code, requestId, mappedErrors)
}

private fun mapTrackSummary(
    id: String,
    userId: String,
    startedAt: String,
    endedAt: String,
    distanceMetres: Double,
    durationSeconds: Long,
    dominantActivity: String,
    confidence: Double,
    algorithmVersion: String,
    updatedAt: String,
    bounds: BoundsDto?,
): TrackSummary {
    requireUuid(id)
    requireUuid(userId)
    require(distanceMetres.isFinite() && distanceMetres in 0.0..100_000_000.0)
    require(durationSeconds in 0..315_576_000)
    require(confidence.isFinite() && confidence in 0.0..1.0)
    requireText(algorithmVersion, 64)
    val start = parseInstant(startedAt)
    val end = parseInstant(endedAt)
    require(!end.isBefore(start))
    return TrackSummary(
        id,
        userId,
        start,
        end,
        distanceMetres,
        durationSeconds,
        enumByWire<DerivedActivity>(dominantActivity),
        confidence,
        algorithmVersion,
        parseInstant(updatedAt),
        bounds?.toModel(),
    )
}

private fun mapGeoJsonPosition(values: List<Double>): GeoJsonPosition {
    require(values.size in 2..3)
    val longitude = values[0]
    val latitude = values[1]
    require(longitude.isFinite() && longitude in -180.0..180.0)
    require(latitude.isFinite() && latitude in -90.0..90.0)
    val altitude = values.getOrNull(2)
    require(altitude == null || altitude.isFinite() && altitude in -12_000.0..100_000.0)
    return GeoJsonPosition(longitude, latitude, altitude)
}

private data class RealtimeBase(
    val eventId: String,
    val circleId: String,
    val memberId: String,
    val occurredAt: Instant,
)

private fun realtimeBase(
    eventId: String,
    circleId: String,
    memberId: String,
    occurredAt: String,
): RealtimeBase {
    require(EVENT_ID.matches(eventId))
    requireUuid(circleId)
    requireUuid(memberId)
    return RealtimeBase(eventId, circleId, memberId, parseInstant(occurredAt))
}

private inline fun <reified T : Enum<T>> enumByWire(value: String): T =
    enumValues<T>().singleOrNull {
        when (it) {
            is DerivedActivity -> it.wireValue == value
            is ActivitySource -> it.wireValue == value
            is CircleRole -> it.wireValue == value
            is InvitationStatus -> it.wireValue == value
            is LocationFreshness -> it.wireValue == value
            is VisitStatus -> it.wireValue == value
            is PlaceCategory -> it.wireValue == value
            is PlaceSource -> it.wireValue == value
            is ExportFormat -> it.wireValue == value
            is ExportDataset -> it.wireValue == value
            is JobStatus -> it.wireValue == value
            is DeletionJobStatus -> it.wireValue == value
            is ResyncReason -> it.wireValue == value
            else -> false
        }
    } ?: throw IllegalArgumentException("Unknown ${T::class.java.simpleName}: $value")

private fun parseInstant(value: String): Instant = Instant.parse(value)

private fun requireUuid(value: String): String {
    require(UUID_PATTERN.matches(value))
    UUID.fromString(value)
    return value
}

private fun requireText(value: String, maximum: Int) {
    require(value.isNotBlank() && value.length <= maximum)
}

private fun requireToken(value: String, minimum: Int, maximum: Int) {
    require(value.length in minimum..maximum && TOKEN.matches(value))
}

private fun <T, K> List<T>.requireUniqueBy(selector: (T) -> K): List<T> {
    require(map(selector).distinct().size == size)
    return this
}

private val UUID_PATTERN =
    Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private val TOKEN = Regex("^[A-Za-z0-9._~-]+$")
private val EVENT_ID = Regex("^[A-Za-z0-9._~-]{1,128}$")
private val ERROR_CODE = Regex("^[a-z][a-z0-9_]{0,63}$")
private val SHA256 = Regex("^[a-f0-9]{64}$")
private val FILENAME = Regex("^[A-Za-z0-9._-]+$")
private val DOWNLOAD_PATH =
    Regex("^/api/v1/exports/[0-9a-fA-F-]{36}/download$")
private val CONFIDENCE_FACTORS =
    setOf("dwell", "sample_count", "radius", "stationary_evidence", "recurrence")
private val EXPORT_CONTENT_TYPES = setOf(
    "application/geo+json",
    "application/gpx+xml",
    "application/json",
    "application/zip",
)
