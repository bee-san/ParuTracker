package app.parutracker.location.platform

import android.location.Location
import androidx.core.location.LocationCompat
import app.parutracker.location.api.LocationObservation
import java.time.Instant

object AndroidLocationObservationMapper {
    fun map(location: Location, fallbackProvider: String): LocationObservation? = runCatching {
        LocationObservation(
            latitude = location.latitude,
            longitude = location.longitude,
            accuracyMetres = location.accuracy,
            capturedAt = Instant.ofEpochMilli(location.time),
            provider = location.provider?.takeIf(String::isNotBlank) ?: fallbackProvider,
            isMock = LocationCompat.isMock(location),
            altitudeMetres = location.altitude.takeIf { location.hasAltitude() },
            verticalAccuracyMetres = LocationCompat.getVerticalAccuracyMeters(location)
                .takeIf { LocationCompat.hasVerticalAccuracy(location) },
            speedMetresPerSecond = location.speed.takeIf { location.hasSpeed() },
            bearingDegrees = location.bearing.takeIf { location.hasBearing() },
            bearingAccuracyDegrees = LocationCompat.getBearingAccuracyDegrees(location)
                .takeIf { LocationCompat.hasBearingAccuracy(location) },
        )
    }.getOrNull()
}
