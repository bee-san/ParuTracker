package app.parutracker.data.tracking

import app.parutracker.location.api.ActivityObservation
import app.parutracker.location.api.DetectedActivity
import app.parutracker.location.api.LocationObservation
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ObservationDraftMapperTest {
    private val mapper = ObservationDraftMapper()
    private val fixTime = Instant.parse("2026-07-21T12:00:00Z")

    @Test
    fun mapsCompleteLocationBatteryTimezoneAndFreshGmsActivity() {
        val draft = mapper.map(
            location = location(),
            activity = ActivityObservation(
                activity = DetectedActivity.WALKING,
                confidence = 87,
                capturedAt = fixTime.minusSeconds(20),
                source = "gms",
            ),
            battery = BatterySnapshot(percent = 63, isCharging = true),
            timezone = ZoneId.of("Europe/London"),
        )

        assertEquals(42.5, draft.altitudeMetres)
        assertEquals(3.5, draft.verticalAccuracyMetres)
        assertEquals(1.25, draft.speedMetresPerSecond)
        assertEquals(180.0, draft.bearingDegrees)
        assertEquals(4.0, draft.bearingAccuracyDegrees)
        assertEquals("walking", draft.activityType)
        assertEquals(0.87, requireNotNull(draft.activityConfidence), 0.0001)
        assertEquals("client_activity_recognition", draft.activitySource)
        assertEquals(63, draft.batteryPercent)
        assertEquals(true, draft.isCharging)
        assertEquals("Europe/London", draft.clientTimezone)
        assertEquals("fused", draft.provider)
        assertFalse(draft.isMock)
    }

    @Test
    fun staleOrNonGmsActivityIsAbsent() {
        val stale = mapper.map(
            location(),
            ActivityObservation(
                DetectedActivity.IN_VEHICLE,
                90,
                fixTime.minusSeconds(121),
                "gms",
            ),
            null,
            ZoneId.of("UTC"),
        )
        val oss = mapper.map(
            location(),
            ActivityObservation(
                DetectedActivity.WALKING,
                90,
                fixTime,
                "platform",
            ),
            null,
            ZoneId.of("UTC"),
        )

        assertNull(stale.activityType)
        assertNull(stale.activityConfidence)
        assertNull(stale.activitySource)
        assertNull(oss.activityType)
    }

    @Test
    fun speedDoesNotFabricateActivityEvidence() {
        val draft = mapper.map(location(), null, null, ZoneId.of("UTC"))

        assertEquals(1.25, draft.speedMetresPerSecond)
        assertNull(draft.activityType)
        assertNull(draft.activitySource)
    }

    private fun location() = LocationObservation(
        latitude = 51.5,
        longitude = -0.1,
        accuracyMetres = 6f,
        capturedAt = fixTime,
        provider = "fused",
        isMock = false,
        altitudeMetres = 42.5,
        verticalAccuracyMetres = 3.5f,
        speedMetresPerSecond = 1.25f,
        bearingDegrees = 180f,
        bearingAccuracyDegrees = 4f,
    )
}
