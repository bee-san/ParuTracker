package app.parutracker.feature.places

import app.parutracker.core.network.DataOrigin
import app.parutracker.core.network.model.PageInfo
import app.parutracker.core.network.model.Place
import app.parutracker.core.network.model.PlaceCategory
import app.parutracker.core.network.model.PlacePage
import app.parutracker.core.network.model.PlaceSource
import app.parutracker.core.network.model.Position
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacesModelsTest {
    private val now = Instant.parse("2026-07-21T12:00:00Z")

    @Test
    fun clusterSourceIsSuggestionUntilManuallyEdited() {
        val suggestion = place(
            id = "suggested",
            source = PlaceSource.VISIT_CLUSTER,
            manuallyEditedAt = null,
        )
        val accepted = suggestion.copy(manuallyEditedAt = now)

        assertTrue(suggestion.isSuggestion())
        assertFalse(accepted.isSuggestion())
    }

    @Test
    fun tabsSeparateSavedPlacesFromSuggestions() {
        val saved = place("saved", PlaceSource.MANUAL, now)
        val suggestion = place("suggested", PlaceSource.VISIT_CLUSTER, null)
        val state = PlacesUiState(
            phase = PlacesLoadPhase.READY,
            places = listOf(saved, suggestion),
        )

        assertEquals(listOf(saved), state.visiblePlaces)
        assertEquals(
            listOf(suggestion),
            state.copy(selectedTab = PlacesTab.SUGGESTIONS).visiblePlaces,
        )
    }

    @Test
    fun offlineCacheRemainsVisibleWithOriginAndAge() {
        val cached = place("saved", PlaceSource.MANUAL, now)

        val result = PlacesStateReducer.offline(
            state = PlacesUiState(),
            cachedPage = page(listOf(cached)),
            cachedAtMillis = 99L,
            append = false,
        )

        assertEquals(PlacesLoadPhase.READY, result.phase)
        assertTrue(result.isOffline)
        assertEquals(DataOrigin.CACHE, result.dataOrigin)
        assertEquals(99L, result.cachedAtMillis)
        assertEquals(listOf(cached), result.places)
    }

    @Test
    fun offlineWithoutCacheProvidesFailureState() {
        val result = PlacesStateReducer.offline(
            state = PlacesUiState(),
            cachedPage = null,
            cachedAtMillis = null,
            append = false,
        )

        assertEquals(PlacesLoadPhase.FAILURE, result.phase)
        assertTrue(result.isOffline)
        assertTrue(requireNotNull(result.errorMessage).contains("no saved places"))
    }

    @Test
    fun appendedPageReplacesDuplicateAndKeepsPagination() {
        val old = place("same", PlaceSource.MANUAL, now).copy(name = "Old")
        val updated = old.copy(name = "Updated")
        val added = place("new", PlaceSource.MANUAL, now)
        val initial = PlacesUiState(
            phase = PlacesLoadPhase.READY,
            places = listOf(old),
        )

        val result = PlacesStateReducer.data(
            state = initial,
            page = PlacePage(
                data = listOf(updated, added),
                pagination = PageInfo(hasMore = true, nextCursor = "next"),
            ),
            origin = DataOrigin.NETWORK,
            cachedAtMillis = 10L,
            append = true,
        )

        assertEquals(2, result.places.size)
        assertEquals("Updated", result.places.first { it.id == "same" }.name)
        assertTrue(result.hasMore)
        assertEquals("next", result.nextCursor)
    }

    @Test
    fun transientRefreshFailureKeepsExistingPaginationAvailable() {
        val initial = PlacesUiState(
            phase = PlacesLoadPhase.READY,
            places = listOf(place("saved", PlaceSource.MANUAL, now)),
            hasMore = true,
            nextCursor = "next",
        )

        val result = PlacesStateReducer.failure(
            state = initial,
            message = "Temporary failure",
            append = false,
        )

        assertEquals(PlacesLoadPhase.READY, result.phase)
        assertTrue(result.hasMore)
        assertEquals("next", result.nextCursor)
        assertEquals("Temporary failure", result.errorMessage)
    }

    @Test
    fun draftRequiresNameCoordinatesAndBoundedRadius() {
        val empty = PlaceDraft(mode = PlaceEditorMode.CREATE)
        assertEquals("Enter a place name.", empty.validationMessage)
        assertNull(empty.position)

        val valid = empty.copy(
            name = "Home",
            latitude = "48.8566",
            longitude = "2.3522",
            radiusMetres = 75,
        )
        assertNull(valid.validationMessage)
        assertEquals(Position(48.8566, 2.3522), valid.position)

        assertEquals(
            "Enter a valid latitude and longitude.",
            valid.copy(latitude = "91").validationMessage,
        )
        assertEquals(
            "Radius must be between 5 and 5,000 metres.",
            valid.copy(radiusMetres = 5_001).validationMessage,
        )
    }

    private fun page(places: List<Place>) = PlacePage(
        data = places,
        pagination = PageInfo(hasMore = false, nextCursor = null),
    )

    private fun place(
        id: String,
        source: PlaceSource,
        manuallyEditedAt: Instant?,
    ) = Place(
        id = id,
        name = "Home",
        category = PlaceCategory.HOME,
        center = Position(48.8566, 2.3522),
        radiusMetres = 75.0,
        source = source,
        visitCount = 4,
        firstSeenAt = now.minusSeconds(10_000),
        lastSeenAt = now.minusSeconds(100),
        manuallyEditedAt = manuallyEditedAt,
        createdAt = now.minusSeconds(20_000),
        updatedAt = now,
    )
}
