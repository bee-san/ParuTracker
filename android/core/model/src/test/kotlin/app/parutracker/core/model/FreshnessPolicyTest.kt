package app.parutracker.core.model

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.Instant

class FreshnessPolicyTest {
    private val now = Instant.parse("2026-07-21T12:00:00Z")
    private val policy = FreshnessPolicy(
        liveThrough = Duration.ofMinutes(1),
        staleThrough = Duration.ofMinutes(15),
    )

    @Test
    fun `classifies boundary ages`() {
        assertEquals(Freshness.LIVE, policy.classify(now.minusSeconds(60), now))
        assertEquals(Freshness.STALE, policy.classify(now.minusSeconds(61), now))
        assertEquals(Freshness.STALE, policy.classify(now.minusSeconds(900), now))
        assertEquals(Freshness.LOST, policy.classify(now.minusSeconds(901), now))
    }

    @Test
    fun `future clock skew is treated as live`() {
        assertEquals(Freshness.LIVE, policy.classify(now.plusSeconds(30), now))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects inverted thresholds`() {
        FreshnessPolicy(
            liveThrough = Duration.ofMinutes(10),
            staleThrough = Duration.ofMinutes(5),
        )
    }
}
