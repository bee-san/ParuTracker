package app.parutracker.location.platform

import android.location.Location
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlatformLocationEngineTest {
    @Test
    fun mapsAllSupportedAndroidLocationFields() {
        val location = Location("gps").apply {
            latitude = 51.5
            longitude = -0.1
            accuracy = 6f
            time = 1_753_099_200_000
            altitude = 42.5
            verticalAccuracyMeters = 3f
            speed = 1.5f
            bearing = 180f
            bearingAccuracyDegrees = 4f
        }

        val mapped = requireNotNull(AndroidLocationObservationMapper.map(location, "other"))

        assertEquals(42.5, mapped.altitudeMetres)
        assertEquals(3f, mapped.verticalAccuracyMetres)
        assertEquals(1.5f, mapped.speedMetresPerSecond)
        assertEquals(180f, mapped.bearingDegrees)
        assertEquals(4f, mapped.bearingAccuracyDegrees)
        assertEquals("gps", mapped.provider)
    }

    @Test
    fun ossActivityEngineAlwaysLeavesActivityAbsent() = runBlocking {
        assertFalse(PlatformActivityEngine.available)
        assertNull(PlatformActivityEngine.observe().firstOrNull())
    }
}
