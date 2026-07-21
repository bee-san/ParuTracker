package app.parutracker.feature.map

import app.parutracker.core.network.DataOrigin
import app.parutracker.core.network.DataState
import app.parutracker.core.network.model.ActivityEstimate
import app.parutracker.core.network.model.ActivitySource
import app.parutracker.core.network.model.Circle
import app.parutracker.core.network.model.CircleMember
import app.parutracker.core.network.model.CirclePage
import app.parutracker.core.network.model.CircleRole
import app.parutracker.core.network.model.DerivedActivity
import app.parutracker.core.network.model.LatestLocation
import app.parutracker.core.network.model.LatestMember
import app.parutracker.core.network.model.LatestMembers
import app.parutracker.core.network.model.LocationFreshness
import app.parutracker.core.network.model.PageInfo
import app.parutracker.core.network.model.Position
import app.parutracker.core.network.model.RealtimeEvent
import app.parutracker.core.network.model.UserSummary
import app.parutracker.data.circles.RealtimeState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class LiveMapCoordinatorTest {
    @Test
    fun loadsLatestAndAppliesForegroundRealtimePause() = runBlocking {
        val now = Instant.parse("2026-07-21T12:00:00Z")
        val source = FakeLiveMapDataSource(now)
        val coordinator = LiveMapCoordinator(
            dataSource = source,
            scope = this,
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )

        coordinator.start()
        repeat(5) { yield() }

        assertEquals("circle-1", coordinator.uiState.value.selectedCircleId)
        assertEquals(1, coordinator.uiState.value.mapMembers.size)

        source.realtime.emit(RealtimeState.Connected)
        source.realtime.emit(
            RealtimeState.Event(
                RealtimeEvent.SharingChanged(
                    eventId = "event-1",
                    circleId = "circle-1",
                    memberId = "member-1",
                    occurredAt = now,
                    sharingEnabled = false,
                ),
            ),
        )
        yield()

        val paused = coordinator.uiState.value
        assertEquals(RealtimeConnectionState.CONNECTED, paused.realtime)
        assertFalse(paused.members.single().sharingEnabled)
        assertNull(paused.members.single().location)

        source.realtime.emit(
            RealtimeState.Event(
                RealtimeEvent.SharingChanged(
                    eventId = "event-2",
                    circleId = "circle-1",
                    memberId = "member-1",
                    occurredAt = now,
                    sharingEnabled = true,
                ),
            ),
        )
        repeat(3) { yield() }

        assertEquals(1, coordinator.uiState.value.mapMembers.size)
        coordinator.stop()
    }

    private class FakeLiveMapDataSource(private val now: Instant) : LiveMapDataSource {
        val realtime = MutableSharedFlow<RealtimeState>()
        private val member = CircleMember(
            user = UserSummary("member-1", "Ada"),
            role = CircleRole.OWNER,
            sharingEnabled = true,
            sharingStartedAt = now.minusSeconds(3_600),
            joinedAt = now.minusSeconds(7_200),
        )
        private val circle = Circle(
            id = "circle-1",
            name = "Household",
            createdBy = "member-1",
            createdAt = now.minusSeconds(7_200),
            membership = member,
            memberCount = 1,
        )
        private val location = LatestLocation(
            sampleId = "sample-1",
            capturedAt = now.minusSeconds(10),
            receivedAt = now.minusSeconds(9),
            position = Position(51.5, -0.12),
            accuracyMetres = 8.0,
            activity = ActivityEstimate(
                DerivedActivity.WALKING,
                0.92,
                ActivitySource.CLIENT_ACTIVITY_RECOGNITION,
                false,
            ),
            batteryPercent = 80,
            isCharging = false,
            ageSeconds = 10,
            freshness = LocationFreshness.FRESH,
        )

        override fun circles(): Flow<DataState<CirclePage>> = flowOf(
            DataState.Loading,
            DataState.Data(
                CirclePage(listOf(circle), PageInfo(false, null)),
                DataOrigin.NETWORK,
            ),
        )

        override fun latest(circleId: String): Flow<DataState<LatestMembers>> = flowOf(
            DataState.Loading,
            DataState.Data(
                LatestMembers(
                    circleId,
                    now,
                    listOf(LatestMember(member.user, true, location)),
                ),
                DataOrigin.NETWORK,
            ),
        )

        override fun realtime(circleId: String): Flow<RealtimeState> = realtime
    }
}
