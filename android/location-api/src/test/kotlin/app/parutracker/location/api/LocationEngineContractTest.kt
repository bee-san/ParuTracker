package app.parutracker.location.api

import java.time.Instant
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationEngineContractTest {
    @Test
    fun locationObservationRejectsInvalidProviderValues() {
        assertThrows(IllegalArgumentException::class.java) {
            observation(latitude = Double.NaN)
        }
        assertThrows(IllegalArgumentException::class.java) {
            observation(speedMetresPerSecond = -1f)
        }
        assertThrows(IllegalArgumentException::class.java) {
            observation(bearingDegrees = 360f)
        }
    }

    @Test
    fun collectorCancellationReachesEngineFlow() = runBlocking {
        var cancelled = false
        val engine = object : LocationEngine {
            override val providerName = "fake"
            override fun availability(): Flow<LocationAvailability> =
                flowOf(LocationAvailability.AVAILABLE)

            override fun observe(policy: LocationRequestPolicy): Flow<LocationObservation> =
                flow {
                    try {
                        emit(observation())
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                }
        }

        assertEquals(51.5, engine.observe(POLICY).first().latitude, 0.0)
        assertTrue(cancelled)
    }

    private fun observation(
        latitude: Double = 51.5,
        speedMetresPerSecond: Float? = 1f,
        bearingDegrees: Float? = 90f,
    ) = LocationObservation(
        latitude = latitude,
        longitude = -0.1,
        accuracyMetres = 5f,
        capturedAt = Instant.parse("2026-07-21T12:00:00Z"),
        provider = "gps",
        isMock = false,
        speedMetresPerSecond = speedMetresPerSecond,
        bearingDegrees = bearingDegrees,
    )

    private companion object {
        val POLICY = LocationRequestPolicy(10_000, 5f, true)
    }
}
