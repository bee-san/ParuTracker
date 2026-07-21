package app.parutracker.feature.timeline

import app.parutracker.core.map.MapContent
import app.parutracker.core.map.MapPathSegment
import app.parutracker.core.map.MapStyles
import app.parutracker.core.model.ActivityType
import app.parutracker.core.model.Coordinate
import app.parutracker.core.model.Freshness
import app.parutracker.core.model.MemberLocation
import app.parutracker.core.network.DataOrigin
import app.parutracker.core.network.model.Bounds
import app.parutracker.core.network.model.DerivedActivity
import app.parutracker.core.network.model.Place
import app.parutracker.core.network.model.TimelineDay
import app.parutracker.core.network.model.TimelineItem
import app.parutracker.core.network.model.TrackDetail
import app.parutracker.core.network.model.TrackFeatureCollection
import app.parutracker.core.network.model.Visit
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

data class TimelineMember(
    val id: String,
    val displayName: String,
)

enum class TimelineLoadPhase {
    INITIAL,
    LOADING,
    READY,
    EMPTY,
    FAILURE,
}

data class TimelineNotice(
    val id: Long,
    val message: String,
)

sealed interface ActivityEditorState {
    val trackId: String

    data class Loading(
        override val trackId: String,
    ) : ActivityEditorState

    data class Ready(
        val detail: TrackDetail,
        val selectedSegmentId: String?,
        val errorMessage: String? = null,
    ) : ActivityEditorState {
        override val trackId: String = detail.summary.id
    }

    data class Failure(
        override val trackId: String,
        val message: String,
    ) : ActivityEditorState
}

data class TimelineVisitEditorState(
    val visit: Visit,
    val places: List<Place> = emptyList(),
    val name: String = visit.name.orEmpty(),
    val selectedPlaceId: String? = visit.placeId,
    val applyToSimilarVisits: Boolean = false,
    val isLoadingPlaces: Boolean = true,
    val placeLoadMessage: String? = null,
    val errorMessage: String? = null,
)

data class TimelineUiState(
    val members: List<TimelineMember> = emptyList(),
    val selectedMemberId: String? = null,
    val selectedDate: LocalDate,
    val today: LocalDate,
    val timezone: ZoneId,
    val phase: TimelineLoadPhase = TimelineLoadPhase.INITIAL,
    val day: TimelineDay? = null,
    val dataOrigin: DataOrigin? = null,
    val cachedAtMillis: Long? = null,
    val isOffline: Boolean = false,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val entryLimitReached: Boolean = false,
    val errorMessage: String? = null,
    val paths: Map<String, TrackFeatureCollection> = emptyMap(),
    val pathLoadsRemaining: Int = 0,
    val mapTrackLimitReached: Boolean = false,
    val focusedItemId: String? = null,
    val activityEditor: ActivityEditorState? = null,
    val visitEditor: TimelineVisitEditorState? = null,
    val pendingMutation: Boolean = false,
    val notice: TimelineNotice? = null,
)

internal object TimelineStateReducer {
    fun loading(
        state: TimelineUiState,
        clearContent: Boolean,
    ): TimelineUiState = if (clearContent || state.day == null) {
        state.copy(
            phase = TimelineLoadPhase.LOADING,
            day = null,
            dataOrigin = null,
            cachedAtMillis = null,
            isOffline = false,
            isRefreshing = false,
            isLoadingMore = false,
            entryLimitReached = false,
            errorMessage = null,
            paths = emptyMap(),
            pathLoadsRemaining = 0,
            mapTrackLimitReached = false,
            focusedItemId = null,
        )
    } else {
        state.copy(
            isRefreshing = true,
            isLoadingMore = false,
            errorMessage = null,
        )
    }

    fun loadingMore(state: TimelineUiState): TimelineUiState = state.copy(
        isLoadingMore = true,
        errorMessage = null,
    )

    fun data(
        state: TimelineUiState,
        day: TimelineDay,
        origin: DataOrigin,
        cachedAtMillis: Long?,
    ): TimelineUiState = state.withDay(
        day = day,
        origin = origin,
        cachedAtMillis = cachedAtMillis,
        isOffline = false,
    )

    fun offline(
        state: TimelineUiState,
        cachedDay: TimelineDay?,
        cachedAtMillis: Long?,
    ): TimelineUiState {
        if (cachedDay == null) {
            return state.copy(
                phase = TimelineLoadPhase.FAILURE,
                day = null,
                dataOrigin = null,
                cachedAtMillis = null,
                isOffline = true,
                isRefreshing = false,
                isLoadingMore = false,
                entryLimitReached = false,
                errorMessage = "You are offline and this day is not saved on this device.",
                paths = emptyMap(),
                pathLoadsRemaining = 0,
                mapTrackLimitReached = false,
                focusedItemId = null,
            )
        }
        return state.withDay(
            day = cachedDay,
            origin = DataOrigin.CACHE,
            cachedAtMillis = cachedAtMillis,
            isOffline = true,
        )
    }

    fun failure(
        state: TimelineUiState,
        message: String,
    ): TimelineUiState = if (state.day == null) {
        state.copy(
            phase = TimelineLoadPhase.FAILURE,
            isRefreshing = false,
            isLoadingMore = false,
            errorMessage = message,
            isOffline = false,
        )
    } else {
        state.copy(
            isRefreshing = false,
            isLoadingMore = false,
            errorMessage = message,
        )
    }

    fun append(
        state: TimelineUiState,
        page: TimelineDay,
        origin: DataOrigin,
        cachedAtMillis: Long?,
        isOffline: Boolean,
        maxEntries: Int,
    ): TimelineUiState {
        require(maxEntries > 0)
        val current = state.day ?: return data(state, page, origin, cachedAtMillis)
        val allItems = (current.data + page.data)
            .associateBy(::timelineItemId)
            .values
            .sortedBy(TimelineItem::startedAt)
        val limitedItems = allItems.take(maxEntries)
        val limitReached = allItems.size > limitedItems.size ||
            (limitedItems.size >= maxEntries && page.pagination.hasMore)
        val pagination = if (limitReached) {
            page.pagination.copy(hasMore = false, nextCursor = null)
        } else {
            page.pagination
        }
        val mergedDay = current.copy(
            bounds = current.bounds ?: page.bounds,
            data = limitedItems,
            pagination = pagination,
        )
        return state.copy(
            phase = if (limitedItems.isEmpty()) {
                TimelineLoadPhase.EMPTY
            } else {
                TimelineLoadPhase.READY
            },
            day = mergedDay,
            dataOrigin = origin,
            cachedAtMillis = listOfNotNull(state.cachedAtMillis, cachedAtMillis).minOrNull(),
            isOffline = isOffline,
            isRefreshing = false,
            isLoadingMore = false,
            entryLimitReached = limitReached,
            errorMessage = null,
        )
    }

    private fun TimelineUiState.withDay(
        day: TimelineDay,
        origin: DataOrigin,
        cachedAtMillis: Long?,
        isOffline: Boolean,
    ): TimelineUiState {
        val itemIds = day.data.map(::timelineItemId).toSet()
        val focus = focusedItemId?.takeIf(itemIds::contains)
            ?: day.data.firstOrNull()?.let(::timelineItemId)
        return copy(
            phase = if (day.data.isEmpty()) TimelineLoadPhase.EMPTY else TimelineLoadPhase.READY,
            day = day,
            dataOrigin = origin,
            cachedAtMillis = cachedAtMillis,
            isOffline = isOffline,
            isRefreshing = false,
            isLoadingMore = false,
            entryLimitReached = false,
            errorMessage = null,
            paths = emptyMap(),
            pathLoadsRemaining = 0,
            mapTrackLimitReached = false,
            focusedItemId = focus,
        )
    }
}

internal fun timelineItemId(item: TimelineItem): String = when (item) {
    is TimelineItem.Journey -> "journey:${item.track.id}"
    is TimelineItem.Stay -> "visit:${item.visit.id}"
}

internal fun timelineMapContent(
    state: TimelineUiState,
    styleUrl: String? = null,
): MapContent {
    val day = state.day
    val focusedItem = day?.data?.firstOrNull { timelineItemId(it) == state.focusedItemId }
    val visitMarkers = day?.data.orEmpty()
        .filterIsInstance<TimelineItem.Stay>()
        .map { stay ->
            MemberLocation(
                id = timelineItemId(stay),
                displayName = stay.visit.name ?: "Visit",
                coordinate = Coordinate(
                    latitude = stay.visit.center.latitude,
                    longitude = stay.visit.center.longitude,
                ),
                capturedAt = stay.startedAt,
                accuracyMetres = stay.visit.radiusMetres.toFloat(),
                activity = ActivityType.STATIONARY,
                batteryPercent = null,
                activityConfidence = stay.visit.confidence.toFloat(),
                freshness = Freshness.LIVE,
            )
        }
    val journeyMarker = (focusedItem as? TimelineItem.Journey)?.let { journey ->
        val coordinate = state.paths[journey.track.id]?.focusCoordinate()
            ?: journey.track.bounds?.center()
            ?: return@let null
        MemberLocation(
            id = timelineItemId(journey),
            displayName = activityDisplayName(
                journey.track.dominantActivity,
                journey.track.confidence,
            ),
            coordinate = coordinate,
            capturedAt = journey.startedAt,
            accuracyMetres = 1f,
            activity = journey.track.dominantActivity.toCoreActivity(),
            batteryPercent = null,
            activityConfidence = journey.track.confidence.toFloat(),
            freshness = Freshness.LIVE,
        )
    }
    val paths = state.paths.toSortedMap().values.flatMap { collection ->
        collection.features.map { feature ->
            MapPathSegment(
                id = feature.id,
                coordinates = feature.coordinates.map {
                    Coordinate(latitude = it.latitude, longitude = it.longitude)
                },
                activity = feature.properties.activity.toCoreActivity(),
                confidence = feature.properties.confidence.toFloat(),
            )
        }
    }
    val markers = visitMarkers + listOfNotNull(journeyMarker)
    return MapContent(
        styleUrl = styleUrl?.takeIf(String::isNotBlank) ?: MapStyles.DEMO,
        members = markers,
        paths = paths,
        selectedMemberId = state.focusedItemId?.takeIf { focusedId ->
            markers.any { it.id == focusedId }
        },
    )
}

internal fun DerivedActivity.toCoreActivity(): ActivityType = when (this) {
    DerivedActivity.STATIONARY -> ActivityType.STATIONARY
    DerivedActivity.WALKING -> ActivityType.WALKING
    DerivedActivity.RUNNING -> ActivityType.RUNNING
    DerivedActivity.CYCLING -> ActivityType.CYCLING
    DerivedActivity.DRIVING -> ActivityType.DRIVING
    DerivedActivity.UNKNOWN -> ActivityType.UNKNOWN
}

internal fun activityDisplayName(
    activity: DerivedActivity,
    confidence: Double,
    corrected: Boolean = false,
): String {
    val label = when (activity) {
        DerivedActivity.STATIONARY -> "Stationary"
        DerivedActivity.WALKING -> "Walking"
        DerivedActivity.RUNNING -> "Running"
        DerivedActivity.CYCLING -> "Cycling"
        DerivedActivity.DRIVING -> "Driving"
        DerivedActivity.UNKNOWN -> "Unknown activity"
    }
    return if (!corrected && activity != DerivedActivity.UNKNOWN && confidence < 0.75) {
        "Likely ${label.lowercase()}"
    } else {
        label
    }
}

internal fun formatDistance(metres: Double): String = when {
    metres >= 10_000 -> "${(metres / 1_000).roundToInt()} km"
    metres >= 1_000 -> String.format(java.util.Locale.getDefault(), "%.1f km", metres / 1_000)
    else -> "${metres.roundToInt()} m"
}

internal fun formatDuration(seconds: Long): String {
    val safeSeconds = seconds.coerceAtLeast(0)
    val hours = safeSeconds / 3_600
    val minutes = (safeSeconds % 3_600) / 60
    return when {
        hours > 0 && minutes > 0 -> "${hours}h ${minutes}m"
        hours > 0 -> "${hours}h"
        minutes > 0 -> "${minutes}m"
        else -> "<1m"
    }
}

private fun TrackFeatureCollection.focusCoordinate(): Coordinate? {
    val coordinates = features.flatMap { it.coordinates }
    val point = coordinates.getOrNull(coordinates.lastIndex / 2) ?: return null
    return Coordinate(point.latitude, point.longitude)
}

private fun Bounds.center(): Coordinate {
    val centerLongitude = if (west <= east) {
        (west + east) / 2.0
    } else {
        ((west + east + 360.0) / 2.0).let { if (it > 180.0) it - 360.0 else it }
    }
    return Coordinate(
        latitude = (south + north) / 2.0,
        longitude = centerLongitude,
    )
}
