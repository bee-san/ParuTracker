package app.parutracker.location.api

import kotlinx.coroutines.flow.Flow
import java.time.Instant

enum class DetectedActivity {
    STILL,
    WALKING,
    RUNNING,
    ON_BICYCLE,
    IN_VEHICLE,
    UNKNOWN,
}

data class ActivityObservation(
    val activity: DetectedActivity,
    val confidence: Int,
    val capturedAt: Instant,
    val source: String,
) {
    init {
        require(confidence in 0..100)
        require(source.isNotBlank())
    }
}

interface ActivityEngine {
    val available: Boolean

    fun observe(): Flow<ActivityObservation>
}
