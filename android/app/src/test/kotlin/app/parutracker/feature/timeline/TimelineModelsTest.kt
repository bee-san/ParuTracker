package app.parutracker.feature.timeline

import app.parutracker.core.map.MapStyles
import app.parutracker.core.model.ActivityType
import app.parutracker.core.network.DataOrigin
import app.parutracker.core.network.model.ActivityEstimate
import app.parutracker.core.network.model.ActivitySource
import app.parutracker.core.network.model.Bounds
import app.parutracker.core.network.model.DerivedActivity
import app.parutracker.core.network.model.GeoJsonPosition
import app.parutracker.core.network.model.PageInfo
import app.parutracker.core.network.model.Position
import app.parutracker.core.network.model.TimelineDay
import app.parutracker.core.network.model.TimelineItem
import app.parutracker.core.network.model.TimelineSummary
import app.parutracker.core.network.model.TrackFeature
import app.parutracker.core.network.model.TrackFeatureCollection
import app.parutracker.core.network.model.TrackFeatureProperties
import app.parutracker.core.network.model.TrackSummary
import app.parutracker.core.network.model.Visit
import app.parutracker.core.network.model.VisitStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineModelsTest {
    private val date = LocalDate.of(2026, 7, 21)
    private val timezone = ZoneId.of("Europe/Paris")
    private val start = Instant.parse("2026-07-21T08:00:00Z")

    @Test
    fun offlineCacheRemainsUsableAndCarriesAgeAndFocus() {
        val day = timelineDay(listOf(journey()))
        val initial = uiState()

        val result = TimelineStateReducer.offline(
            state = TimelineStateReducer.loading(initial, clearContent = true),
            cachedDay = day,
            cachedAtMillis = 42L,
        )

        assertEquals(TimelineLoadPhase.READY, result.phase)
        assertTrue(result.isOffline)
        assertEquals(DataOrigin.CACHE, result.dataOrigin)
        assertEquals(42L, result.cachedAtMillis)
        assertEquals("journey:track-1", result.focusedItemId)
        assertEquals(day, result.day)
    }

    @Test
    fun offlineWithoutCacheIsAnActionableFailure() {
        val result = TimelineStateReducer.offline(
            state = uiState(),
            cachedDay = null,
            cachedAtMillis = null,
        )

        assertEquals(TimelineLoadPhase.FAILURE, result.phase)
        assertTrue(result.isOffline)
        assertTrue(requireNotNull(result.errorMessage).contains("not saved"))
        assertNull(result.day)
    }

    @Test
    fun emptyNetworkDayProducesAccessibleEmptyPhase() {
        val result = TimelineStateReducer.data(
            state = uiState(),
            day = timelineDay(emptyList()),
            origin = DataOrigin.NETWORK,
            cachedAtMillis = 100L,
        )

        assertEquals(TimelineLoadPhase.EMPTY, result.phase)
        assertFalse(result.isOffline)
        assertNull(result.focusedItemId)
    }

    @Test
    fun mapUsesConfiguredStyleAndFocusesJourneyWithBoundedPath() {
        val journey = journey()
        val stay = stay()
        val path = trackPath()
        val state = TimelineStateReducer.data(
            state = uiState(),
            day = timelineDay(listOf(journey, stay)),
            origin = DataOrigin.NETWORK,
            cachedAtMillis = null,
        ).copy(paths = mapOf(journey.track.id to path))

        val content = timelineMapContent(state, "https://maps.example.test/style.json")

        assertEquals("https://maps.example.test/style.json", content.styleUrl)
        assertEquals("journey:track-1", content.selectedMemberId)
        assertTrue(content.members.any { it.id == "journey:track-1" })
        assertTrue(content.members.any { it.id == "visit:visit-1" })
        assertEquals(1, content.paths.size)
        assertEquals(ActivityType.WALKING, content.paths.single().activity)
        assertEquals(2, content.paths.single().coordinates.size)
    }

    @Test
    fun demoMapStyleIsOnlyTheUnsetFallback() {
        val state = TimelineStateReducer.data(
            state = uiState(),
            day = timelineDay(listOf(stay())),
            origin = DataOrigin.NETWORK,
            cachedAtMillis = null,
        )

        assertEquals(MapStyles.DEMO, timelineMapContent(state, null).styleUrl)
        assertEquals(MapStyles.DEMO, timelineMapContent(state, "  ").styleUrl)
    }

    @Test
    fun paginationAppendsEntriesPreservesMapAndEnforcesBound() {
        val path = trackPath()
        val initialDay = timelineDay(listOf(journey())).copy(
            pagination = PageInfo(hasMore = true, nextCursor = "page-2"),
        )
        val initial = TimelineStateReducer.data(
            state = uiState(),
            day = initialDay,
            origin = DataOrigin.NETWORK,
            cachedAtMillis = 20L,
        ).copy(paths = mapOf("track-1" to path))
        val nextPage = timelineDay(listOf(stay())).copy(
            pagination = PageInfo(hasMore = true, nextCursor = "page-3"),
        )

        val result = TimelineStateReducer.append(
            state = initial,
            page = nextPage,
            origin = DataOrigin.NETWORK,
            cachedAtMillis = 30L,
            isOffline = false,
            maxEntries = 2,
        )

        assertEquals(2, requireNotNull(result.day).data.size)
        assertEquals("journey:track-1", result.focusedItemId)
        assertEquals(path, result.paths["track-1"])
        assertTrue(result.entryLimitReached)
        assertFalse(result.day.pagination.hasMore)
        assertNull(result.day.pagination.nextCursor)
    }

    @Test
    fun uncertainActivityUsesLikelyLanguageWhileManualDoesNot() {
        assertEquals(
            "Likely walking",
            activityDisplayName(DerivedActivity.WALKING, confidence = 0.6),
        )
        assertEquals(
            "Walking",
            activityDisplayName(
                DerivedActivity.WALKING,
                confidence = 0.6,
                corrected = true,
            ),
        )
        assertEquals(
            "Unknown activity",
            activityDisplayName(DerivedActivity.UNKNOWN, confidence = 0.1),
        )
    }

    private fun uiState() = TimelineUiState(
        members = listOf(TimelineMember("user-1", "Alex")),
        selectedMemberId = "user-1",
        selectedDate = date,
        today = date,
        timezone = timezone,
    )

    private fun timelineDay(items: List<TimelineItem>) = TimelineDay(
        userId = "user-1",
        date = date,
        timezone = timezone,
        dayStartedAt = start,
        dayEndedAt = start.plusSeconds(86_400),
        summary = TimelineSummary(
            distanceMetres = 1_250.0,
            movingDurationSeconds = 900,
            stationaryDurationSeconds = 1_800,
            confirmedPlaceCount = 1,
        ),
        bounds = Bounds(2.2, 48.8, 2.4, 48.9),
        data = items,
        pagination = PageInfo(hasMore = false, nextCursor = null),
    )

    private fun journey(): TimelineItem.Journey {
        val track = TrackSummary(
            id = "track-1",
            userId = "user-1",
            startedAt = start,
            endedAt = start.plusSeconds(900),
            distanceMetres = 1_250.0,
            durationSeconds = 900,
            dominantActivity = DerivedActivity.WALKING,
            confidence = 0.82,
            algorithmVersion = "v1",
            updatedAt = start.plusSeconds(1_000),
            bounds = Bounds(2.2, 48.8, 2.3, 48.9),
        )
        return TimelineItem.Journey(track.startedAt, track.endedAt, track)
    }

    private fun stay(): TimelineItem.Stay {
        val visit = Visit(
            id = "visit-1",
            userId = "user-1",
            placeId = null,
            startedAt = start.plusSeconds(1_200),
            endedAt = start.plusSeconds(3_000),
            durationSeconds = 1_800,
            center = Position(48.8566, 2.3522),
            radiusMetres = 60.0,
            status = VisitStatus.SUGGESTED,
            confidence = 0.88,
            confidenceFactors = emptyList(),
            name = "Cafe",
            manualOverride = false,
            algorithmVersion = "v1",
            updatedAt = start.plusSeconds(3_100),
        )
        return TimelineItem.Stay(visit.startedAt, visit.endedAt, visit)
    }

    private fun trackPath() = TrackFeatureCollection(
        bounds = Bounds(2.2, 48.8, 2.3, 48.9),
        features = listOf(
            TrackFeature(
                id = "feature-1",
                coordinates = listOf(
                    GeoJsonPosition(2.2, 48.8, null),
                    GeoJsonPosition(2.3, 48.9, null),
                ),
                properties = TrackFeatureProperties(
                    trackId = "track-1",
                    segmentId = "segment-1",
                    startedAt = start,
                    endedAt = start.plusSeconds(900),
                    activity = DerivedActivity.WALKING,
                    confidence = 0.82,
                    source = ActivitySource.SERVER_INFERRED,
                    corrected = false,
                ),
            ),
        ),
    )
}
