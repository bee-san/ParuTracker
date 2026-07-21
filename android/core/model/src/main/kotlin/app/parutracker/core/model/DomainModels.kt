package app.parutracker.core.model

import java.time.Duration
import java.time.Instant

enum class ActivityType {
    STATIONARY,
    WALKING,
    RUNNING,
    CYCLING,
    DRIVING,
    UNKNOWN,
}

data class Coordinate(
    val latitude: Double,
    val longitude: Double,
)

data class MemberLocation(
    val id: String,
    val displayName: String,
    val coordinate: Coordinate,
    val capturedAt: Instant,
    val accuracyMetres: Float,
    val activity: ActivityType,
    val batteryPercent: Int?,
    val activityConfidence: Float? = null,
    val isCharging: Boolean? = null,
    val freshness: Freshness = Freshness.LOST,
)

sealed interface TimelineItem {
    val id: String
    val startedAt: Instant
    val duration: Duration

    data class Visit(
        override val id: String,
        override val startedAt: Instant,
        override val duration: Duration,
        val placeName: String,
        val confirmed: Boolean,
    ) : TimelineItem

    data class Journey(
        override val id: String,
        override val startedAt: Instant,
        override val duration: Duration,
        val activity: ActivityType,
        val distanceMetres: Int,
        val confidence: Float,
    ) : TimelineItem
}

data class PlaceSummary(
    val id: String,
    val name: String,
    val category: String,
    val visitCount: Int,
    val radiusMetres: Int,
    val suggested: Boolean,
)

data class CircleSummary(
    val id: String,
    val name: String,
    val memberCount: Int,
    val sharingEnabled: Boolean,
)
