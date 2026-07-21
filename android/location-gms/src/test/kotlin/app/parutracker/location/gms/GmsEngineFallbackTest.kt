package app.parutracker.location.gms

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.parutracker.location.api.LocationAvailability
import app.parutracker.location.api.LocationEngine
import app.parutracker.location.api.LocationObservation
import app.parutracker.location.api.LocationRequestPolicy
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GmsEngineFallbackTest {
    @Test
    fun unavailableGoogleServicesUsesPlatformFallback() = runBlocking {
        val fallback = FakeLocationEngine()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val engine = GmsLocationEngine(
            context = context,
            platformFallback = fallback,
            googleServicesAvailable = { false },
        )

        val result = engine.observe(POLICY).first()

        assertEquals("gps", result.provider)
        assertEquals(POLICY, fallback.lastPolicy)
    }

    @Test
    fun unavailableOrUnpermittedActivityProducesNoEvidence() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertNull(GmsActivityEngine(context).observe().firstOrNull())
    }

    private class FakeLocationEngine : LocationEngine {
        override val providerName = "fake"
        var lastPolicy: LocationRequestPolicy? = null

        override fun availability(): Flow<LocationAvailability> =
            flowOf(LocationAvailability.AVAILABLE)

        override fun observe(policy: LocationRequestPolicy): Flow<LocationObservation> {
            lastPolicy = policy
            return flowOf(
                LocationObservation(
                    latitude = 51.5,
                    longitude = -0.1,
                    accuracyMetres = 5f,
                    capturedAt = Instant.parse("2026-07-21T12:00:00Z"),
                    provider = "gps",
                    isMock = false,
                ),
            )
        }
    }

    private companion object {
        val POLICY = LocationRequestPolicy(10_000, 5f, true, requireFreshFix = true)
    }
}
