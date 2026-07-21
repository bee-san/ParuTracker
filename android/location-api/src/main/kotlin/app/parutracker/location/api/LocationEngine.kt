package app.parutracker.location.api

import kotlinx.coroutines.flow.Flow
import java.time.Instant

data class LocationRequestPolicy(
    val intervalMillis: Long,
    val minimumDistanceMetres: Float,
    val highAccuracy: Boolean,
    val requireFreshFix: Boolean = false,
) {
    init {
        require(intervalMillis in 1_000..3_600_000)
        require(minimumDistanceMetres.isFinite() && minimumDistanceMetres in 0f..100_000f)
    }
}

data class LocationObservation(
    val latitude: Double,
    val longitude: Double,
    val accuracyMetres: Float,
    val capturedAt: Instant,
    val provider: String,
    val isMock: Boolean,
    val altitudeMetres: Double? = null,
    val verticalAccuracyMetres: Float? = null,
    val speedMetresPerSecond: Float? = null,
    val bearingDegrees: Float? = null,
    val bearingAccuracyDegrees: Float? = null,
) {
    init {
        require(latitude.isFinite() && latitude in -90.0..90.0)
        require(longitude.isFinite() && longitude in -180.0..180.0)
        require(accuracyMetres.isFinite() && accuracyMetres in 0f..100_000f)
        require(provider.isNotBlank())
        checkOptionalRange(altitudeMetres, -12_000.0, 100_000.0, "altitudeMetres")
        checkOptionalRange(
            verticalAccuracyMetres?.toDouble(),
            0.0,
            100_000.0,
            "verticalAccuracyMetres",
        )
        checkOptionalRange(
            speedMetresPerSecond?.toDouble(),
            0.0,
            1_000.0,
            "speedMetresPerSecond",
        )
        checkOptionalRange(
            bearingDegrees?.toDouble(),
            0.0,
            360.0,
            "bearingDegrees",
            upperExclusive = true,
        )
        checkOptionalRange(
            bearingAccuracyDegrees?.toDouble(),
            0.0,
            180.0,
            "bearingAccuracyDegrees",
        )
    }

    private fun checkOptionalRange(
        value: Double?,
        minimum: Double,
        maximum: Double,
        name: String,
        upperExclusive: Boolean = false,
    ) {
        if (value == null) return
        require(value.isFinite()) { "$name must be finite" }
        require(value >= minimum && if (upperExclusive) value < maximum else value <= maximum) {
            "$name is outside the supported range"
        }
    }
}

enum class LocationAvailability {
    AVAILABLE,
    PERMISSION_MISSING,
    PROVIDER_DISABLED,
}

sealed class LocationEngineException(message: String, cause: Throwable? = null) :
    IllegalStateException(message, cause) {
    class PermissionMissing(cause: Throwable? = null) :
        LocationEngineException("Location permission is required", cause)

    class ProviderDisabled(cause: Throwable? = null) :
        LocationEngineException("Location provider is disabled", cause)
}

interface LocationEngine {
    val providerName: String

    fun availability(): Flow<LocationAvailability>

    fun observe(policy: LocationRequestPolicy): Flow<LocationObservation>
}
