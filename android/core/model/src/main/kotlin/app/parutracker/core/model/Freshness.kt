package app.parutracker.core.model

import java.time.Duration
import java.time.Instant

enum class Freshness {
    LIVE,
    STALE,
    LOST,
}

data class FreshnessPolicy(
    val liveThrough: Duration = Duration.ofMinutes(1),
    val staleThrough: Duration = Duration.ofMinutes(15),
) {
    init {
        require(!liveThrough.isNegative)
        require(staleThrough >= liveThrough)
    }

    fun classify(capturedAt: Instant, now: Instant): Freshness {
        val age = Duration.between(capturedAt, now).coerceAtLeast(Duration.ZERO)
        return when {
            age <= liveThrough -> Freshness.LIVE
            age <= staleThrough -> Freshness.STALE
            else -> Freshness.LOST
        }
    }
}
