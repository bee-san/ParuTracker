package app.parutracker.data.tracking

import app.parutracker.location.api.ActivityObservation
import app.parutracker.location.api.DetectedActivity
import app.parutracker.location.api.LocationObservation
import java.time.Duration
import java.time.ZoneId
import java.util.Locale
import javax.inject.Inject

data class BatterySnapshot(
    val percent: Int,
    val isCharging: Boolean,
) {
    init {
        require(percent in 0..100)
    }
}

class ObservationDraftMapper @Inject constructor() {
    fun map(
        location: LocationObservation,
        activity: ActivityObservation?,
        battery: BatterySnapshot?,
        timezone: ZoneId,
    ): ObservationDraft {
        val validActivity = activity?.takeIf { it.isValidFor(location) }
        return ObservationDraft(
            capturedAt = location.capturedAt,
            latitude = location.latitude,
            longitude = location.longitude,
            accuracyMetres = location.accuracyMetres.toDouble(),
            altitudeMetres = location.altitudeMetres,
            verticalAccuracyMetres = location.verticalAccuracyMetres?.toDouble(),
            speedMetresPerSecond = location.speedMetresPerSecond?.toDouble(),
            bearingDegrees = location.bearingDegrees?.toDouble(),
            bearingAccuracyDegrees = location.bearingAccuracyDegrees?.toDouble(),
            activityType = validActivity?.activity?.wireName,
            activityConfidence = validActivity?.confidence?.div(100.0),
            activitySource = validActivity?.let { "client_activity_recognition" },
            batteryPercent = battery?.percent,
            isCharging = battery?.isCharging,
            isMock = location.isMock,
            provider = normalizeProvider(location.provider),
            clientTimezone = timezone.id,
        )
    }

    private fun ActivityObservation.isValidFor(location: LocationObservation): Boolean {
        if (source.lowercase(Locale.US) != GMS_ACTIVITY_SOURCE) return false
        val age = Duration.between(capturedAt, location.capturedAt)
        return age <= MAX_ACTIVITY_AGE && age >= MAX_ACTIVITY_FUTURE_SKEW.negated()
    }

    private fun normalizeProvider(provider: String): String =
        when (provider.trim().lowercase(Locale.US)) {
            "fused" -> "fused"
            "gps" -> "gps"
            "network" -> "network"
            "passive" -> "passive"
            "simulated", "mock" -> "simulated"
            else -> "other"
        }

    private val DetectedActivity.wireName: String
        get() = when (this) {
            DetectedActivity.STILL -> "still"
            DetectedActivity.WALKING -> "walking"
            DetectedActivity.RUNNING -> "running"
            DetectedActivity.ON_BICYCLE -> "on_bicycle"
            DetectedActivity.IN_VEHICLE -> "in_vehicle"
            DetectedActivity.UNKNOWN -> "unknown"
        }

    private companion object {
        const val GMS_ACTIVITY_SOURCE = "gms"
        val MAX_ACTIVITY_AGE: Duration = Duration.ofMinutes(2)
        val MAX_ACTIVITY_FUTURE_SKEW: Duration = Duration.ofSeconds(30)
    }
}
