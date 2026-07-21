package app.parutracker.feature.map

import app.parutracker.core.model.ActivityType
import app.parutracker.core.model.Coordinate
import app.parutracker.core.model.Freshness
import app.parutracker.core.model.FreshnessPolicy
import app.parutracker.core.model.MemberLocation
import app.parutracker.core.network.model.DerivedActivity
import app.parutracker.core.network.model.LatestLocation
import app.parutracker.core.network.model.LatestMember
import app.parutracker.core.network.model.LatestMembers
import app.parutracker.core.network.model.LocationFreshness
import app.parutracker.core.network.model.RealtimeEvent
import java.time.Duration
import java.time.Instant
import java.util.Locale

enum class LiveMapContentState {
    LOADING,
    READY,
    NO_CIRCLES,
    NO_LOCATIONS,
    UNAVAILABLE,
}

enum class RealtimeConnectionState {
    IDLE,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR,
}

data class LiveMapCircle(
    val id: String,
    val name: String,
)

data class LiveMapMember(
    val id: String,
    val displayName: String,
    val sharingEnabled: Boolean,
    val location: MemberLocation?,
)

data class LiveMapUiState(
    val contentState: LiveMapContentState = LiveMapContentState.LOADING,
    val circles: List<LiveMapCircle> = emptyList(),
    val selectedCircleId: String? = null,
    val members: List<LiveMapMember> = emptyList(),
    val selectedMemberId: String? = null,
    val now: Instant = Instant.EPOCH,
    val realtime: RealtimeConnectionState = RealtimeConnectionState.IDLE,
    val isRefreshing: Boolean = false,
    val isOffline: Boolean = false,
    val cachedAtMillis: Long? = null,
    val message: String? = null,
) {
    val selectedCircle: LiveMapCircle?
        get() = circles.firstOrNull { it.id == selectedCircleId }

    val selectedMember: LiveMapMember?
        get() = members.firstOrNull { it.id == selectedMemberId }
            ?: members.firstOrNull()

    val mapMembers: List<MemberLocation>
        get() = members.mapNotNull(LiveMapMember::location)
}

internal fun LatestMembers.toLiveMapMembers(
    now: Instant,
    freshnessPolicy: FreshnessPolicy,
): List<LiveMapMember> = data.map { it.toLiveMapMember(now, freshnessPolicy) }

internal fun LatestMember.toLiveMapMember(
    now: Instant,
    freshnessPolicy: FreshnessPolicy,
): LiveMapMember = LiveMapMember(
    id = member.id,
    displayName = member.displayName,
    sharingEnabled = sharingEnabled,
    location = location?.toMemberLocation(
        memberId = member.id,
        displayName = member.displayName,
        now = now,
        freshnessPolicy = freshnessPolicy,
    ),
)

internal fun LatestLocation.toMemberLocation(
    memberId: String,
    displayName: String,
    now: Instant,
    freshnessPolicy: FreshnessPolicy,
): MemberLocation = MemberLocation(
    id = memberId,
    displayName = displayName,
    coordinate = Coordinate(position.latitude, position.longitude),
    capturedAt = capturedAt,
    accuracyMetres = accuracyMetres.toFloat(),
    activity = activity.type.toActivityType(),
    activityConfidence = activity.confidence.toFloat(),
    batteryPercent = batteryPercent,
    isCharging = isCharging,
    freshness = conservativeFreshness(
        reported = freshness.toFreshness(),
        calculated = freshnessPolicy.classify(capturedAt, now),
    ),
)

internal fun LiveMapUiState.withRealtimeEvent(
    event: RealtimeEvent,
    now: Instant,
    freshnessPolicy: FreshnessPolicy,
): LiveMapUiState {
    val memberIndex = members.indexOfFirst { it.id == event.memberId }
    if (memberIndex < 0) return this

    val updatedMembers = members.toMutableList()
    val current = updatedMembers[memberIndex]
    updatedMembers[memberIndex] = when (event) {
        is RealtimeEvent.LocationUpdated -> current.copy(
            sharingEnabled = true,
            location = event.location.toMemberLocation(
                memberId = current.id,
                displayName = current.displayName,
                now = now,
                freshnessPolicy = freshnessPolicy,
            ),
        )
        is RealtimeEvent.SharingChanged -> current.copy(
            sharingEnabled = event.sharingEnabled,
            location = current.location.takeIf { event.sharingEnabled },
        )
        is RealtimeEvent.ResyncRequired -> current
    }
    return copy(
        members = updatedMembers,
        selectedMemberId = selectedMemberId.takeIf { id ->
            updatedMembers.any { it.id == id }
        } ?: updatedMembers.firstOrNull()?.id,
        now = now,
        contentState = updatedMembers.contentState(),
        isOffline = false,
    )
}

internal fun LiveMapUiState.ageLocations(
    now: Instant,
    freshnessPolicy: FreshnessPolicy,
): LiveMapUiState = copy(
    now = now,
    members = members.map { member ->
        member.copy(
            location = member.location?.let { location ->
                location.copy(
                    freshness = conservativeFreshness(
                        reported = location.freshness,
                        calculated = freshnessPolicy.classify(location.capturedAt, now),
                    ),
                )
            },
        )
    },
)

internal fun List<LiveMapMember>.contentState(): LiveMapContentState =
    if (any { it.location != null }) {
        LiveMapContentState.READY
    } else {
        LiveMapContentState.NO_LOCATIONS
    }

internal fun locationAgeLabel(capturedAt: Instant, now: Instant): String {
    val age = Duration.between(capturedAt, now).coerceAtLeast(Duration.ZERO)
    val seconds = age.seconds
    return when {
        seconds < 10 -> "Just now"
        seconds < 60 -> "$seconds sec ago"
        seconds < 3_600 -> "${seconds / 60} min ago"
        seconds < 86_400 -> "${seconds / 3_600} hr ago"
        else -> "${seconds / 86_400} d ago"
    }
}

internal fun activityLabel(location: MemberLocation): String {
    val label = when (location.activity) {
        ActivityType.STATIONARY -> "Stationary"
        ActivityType.WALKING -> "Walking"
        ActivityType.RUNNING -> "Running"
        ActivityType.CYCLING -> "Cycling"
        ActivityType.DRIVING -> "Driving"
        ActivityType.UNKNOWN -> "Unknown activity"
    }
    val confidence = location.activityConfidence
    return if (
        location.activity != ActivityType.UNKNOWN &&
        confidence != null &&
        confidence in 0.5f..<0.8f
    ) {
        "Likely ${label.lowercase(Locale.ROOT)}"
    } else {
        label
    }
}

private fun conservativeFreshness(reported: Freshness, calculated: Freshness): Freshness =
    if (reported.ordinal >= calculated.ordinal) reported else calculated

private fun LocationFreshness.toFreshness(): Freshness = when (this) {
    LocationFreshness.FRESH -> Freshness.LIVE
    LocationFreshness.STALE -> Freshness.STALE
    LocationFreshness.LOST -> Freshness.LOST
}

private fun DerivedActivity.toActivityType(): ActivityType = when (this) {
    DerivedActivity.STATIONARY -> ActivityType.STATIONARY
    DerivedActivity.WALKING -> ActivityType.WALKING
    DerivedActivity.RUNNING -> ActivityType.RUNNING
    DerivedActivity.CYCLING -> ActivityType.CYCLING
    DerivedActivity.DRIVING -> ActivityType.DRIVING
    DerivedActivity.UNKNOWN -> ActivityType.UNKNOWN
}
