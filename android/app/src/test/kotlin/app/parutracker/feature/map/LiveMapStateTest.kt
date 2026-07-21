package app.parutracker.feature.map

import app.parutracker.core.model.ActivityType
import app.parutracker.core.model.Freshness
import app.parutracker.core.model.FreshnessPolicy
import app.parutracker.core.map.MapStyles
import app.parutracker.core.network.model.ActivityEstimate
import app.parutracker.core.network.model.ActivitySource
import app.parutracker.core.network.model.DerivedActivity
import app.parutracker.core.network.model.LatestLocation
import app.parutracker.core.network.model.LatestMember
import app.parutracker.core.network.model.LatestMembers
import app.parutracker.core.network.model.LocationFreshness
import app.parutracker.core.network.model.Position
import app.parutracker.core.network.model.RealtimeEvent
import app.parutracker.core.network.model.UserSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant

class LiveMapStateTest {
    private val policy = FreshnessPolicy(
        liveThrough = Duration.ofMinutes(1),
        staleThrough = Duration.ofMinutes(15),
    )

    @Test
    fun mapsAccuracyActivityBatteryAndConservativeServerFreshness() {
        val now = Instant.parse("2026-07-21T12:00:00Z")
        val location = latestLocation(
            capturedAt = now.minusSeconds(20),
            freshness = LocationFreshness.LOST,
            activity = DerivedActivity.WALKING,
            confidence = 0.65,
        )

        val mapped = location.toMemberLocation("member-1", "Ada Lovelace", now, policy)

        assertEquals(51.5, mapped.coordinate.latitude, 0.0)
        assertEquals(-0.12, mapped.coordinate.longitude, 0.0)
        assertEquals(12.5f, mapped.accuracyMetres)
        assertEquals(ActivityType.WALKING, mapped.activity)
        assertEquals(0.65f, mapped.activityConfidence)
        assertEquals(48, mapped.batteryPercent)
        assertEquals(true, mapped.isCharging)
        assertEquals(Freshness.LOST, mapped.freshness)
        assertEquals("Likely walking", activityLabel(mapped))
    }

    @Test
    fun locallyAgesLiveMarkerToStaleThenLost() {
        val capturedAt = Instant.parse("2026-07-21T12:00:00Z")
        val member = LatestMember(
            member = UserSummary("member-1", "Ada"),
            sharingEnabled = true,
            location = latestLocation(capturedAt, LocationFreshness.FRESH),
        ).toLiveMapMember(capturedAt.plusSeconds(30), policy)
        val initial = LiveMapUiState(
            contentState = LiveMapContentState.READY,
            members = listOf(member),
            now = capturedAt.plusSeconds(30),
        )

        val stale = initial.ageLocations(capturedAt.plusSeconds(120), policy)
        val lost = stale.ageLocations(capturedAt.plusSeconds(901), policy)

        assertEquals(Freshness.STALE, stale.members.single().location?.freshness)
        assertEquals(Freshness.LOST, lost.members.single().location?.freshness)
    }

    @Test
    fun realtimePauseImmediatelyRemovesMarker() {
        val now = Instant.parse("2026-07-21T12:00:00Z")
        val latest = LatestMembers(
            circleId = "circle-1",
            generatedAt = now,
            data = listOf(
                LatestMember(
                    member = UserSummary("member-1", "Ada"),
                    sharingEnabled = true,
                    location = latestLocation(now, LocationFreshness.FRESH),
                ),
            ),
        )
        val state = LiveMapUiState(
            contentState = LiveMapContentState.READY,
            members = latest.toLiveMapMembers(now, policy),
            selectedMemberId = "member-1",
            now = now,
        )

        val paused = state.withRealtimeEvent(
            RealtimeEvent.SharingChanged(
                eventId = "event-1",
                circleId = "circle-1",
                memberId = "member-1",
                occurredAt = now,
                sharingEnabled = false,
            ),
            now,
            policy,
        )

        assertFalse(paused.members.single().sharingEnabled)
        assertNull(paused.members.single().location)
        assertEquals(LiveMapContentState.NO_LOCATIONS, paused.contentState)
    }

    @Test
    fun ageLabelsDoNotReportFutureSamplesAsNegative() {
        val now = Instant.parse("2026-07-21T12:00:00Z")

        assertEquals("Just now", locationAgeLabel(now.plusSeconds(30), now))
        assertEquals("59 sec ago", locationAgeLabel(now.minusSeconds(59), now))
        assertEquals("2 min ago", locationAgeLabel(now.minusSeconds(120), now))
        assertEquals("2 hr ago", locationAgeLabel(now.minusSeconds(7_200), now))
    }

    @Test
    fun viewportUsesConfiguredStyleAndFallsBackOnlyForNull() {
        val configured = "https://maps.example.test/styles/household.json"

        assertEquals(
            configured,
            MapViewportState(styleUrl = configured, members = emptyList()).resolvedStyleUrl(),
        )
        assertEquals(
            MapStyles.DEMO,
            MapViewportState(styleUrl = null, members = emptyList()).resolvedStyleUrl(),
        )
    }

    private fun latestLocation(
        capturedAt: Instant,
        freshness: LocationFreshness,
        activity: DerivedActivity = DerivedActivity.STATIONARY,
        confidence: Double = 0.95,
    ) = LatestLocation(
        sampleId = "sample-1",
        capturedAt = capturedAt,
        receivedAt = capturedAt,
        position = Position(latitude = 51.5, longitude = -0.12),
        accuracyMetres = 12.5,
        activity = ActivityEstimate(
            type = activity,
            confidence = confidence,
            source = ActivitySource.SERVER_INFERRED,
            corrected = false,
        ),
        batteryPercent = 48,
        isCharging = true,
        ageSeconds = 0,
        freshness = freshness,
    )
}
