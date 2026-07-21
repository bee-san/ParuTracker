package app.parutracker.feature.places

import app.parutracker.core.network.DataOrigin
import app.parutracker.core.network.model.Place
import app.parutracker.core.network.model.PlaceCategory
import app.parutracker.core.network.model.PlaceSource
import app.parutracker.core.network.model.Position
import app.parutracker.core.network.model.Visit

enum class PlacesTab {
    SAVED,
    SUGGESTIONS,
}

enum class PlacesLoadPhase {
    INITIAL,
    LOADING,
    READY,
    EMPTY,
    FAILURE,
}

enum class PlaceEditorMode {
    CREATE,
    EDIT,
    REVIEW_SUGGESTION,
}

data class PlacesNotice(
    val id: Long,
    val message: String,
)

data class PlaceDraft(
    val original: Place? = null,
    val mode: PlaceEditorMode,
    val name: String = original?.name.orEmpty(),
    val category: PlaceCategory = original?.category ?: PlaceCategory.OTHER,
    val latitude: String = original?.center?.latitude?.toString().orEmpty(),
    val longitude: String = original?.center?.longitude?.toString().orEmpty(),
    val radiusMetres: Int = original?.radiusMetres?.toInt() ?: DEFAULT_RADIUS_METRES,
) {
    val position: Position?
        get() {
            val latitudeValue = latitude.trim().toDoubleOrNull() ?: return null
            val longitudeValue = longitude.trim().toDoubleOrNull() ?: return null
            if (latitudeValue !in -90.0..90.0 || longitudeValue !in -180.0..180.0) {
                return null
            }
            return Position(latitudeValue, longitudeValue)
        }

    val validationMessage: String?
        get() = when {
            name.isBlank() -> "Enter a place name."
            name.trim().length > 120 -> "Place names cannot exceed 120 characters."
            latitude.isBlank() || longitude.isBlank() -> "Enter the place coordinates."
            position == null -> "Enter a valid latitude and longitude."
            radiusMetres !in MIN_RADIUS_METRES..MAX_RADIUS_METRES ->
                "Radius must be between 5 and 5,000 metres."
            else -> null
        }

    companion object {
        const val DEFAULT_RADIUS_METRES = 75
        const val MIN_RADIUS_METRES = 5
        const val MAX_RADIUS_METRES = 5_000
    }
}

data class PlaceEditorState(
    val draft: PlaceDraft,
    val errorMessage: String? = null,
)

data class PlacesVisitEditorState(
    val visit: Visit,
    val places: List<Place>,
    val name: String = visit.name.orEmpty(),
    val selectedPlaceId: String? = visit.placeId,
    val applyToSimilarVisits: Boolean = false,
    val errorMessage: String? = null,
)

data class PlacesUiState(
    val selectedTab: PlacesTab = PlacesTab.SAVED,
    val phase: PlacesLoadPhase = PlacesLoadPhase.INITIAL,
    val places: List<Place> = emptyList(),
    val dataOrigin: DataOrigin? = null,
    val cachedAtMillis: Long? = null,
    val isOffline: Boolean = false,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val nextCursor: String? = null,
    val errorMessage: String? = null,
    val editor: PlaceEditorState? = null,
    val deleteConfirmation: Place? = null,
    val visitEditor: PlacesVisitEditorState? = null,
    val visitLoading: Boolean = false,
    val pendingMutation: Boolean = false,
    val notice: PlacesNotice? = null,
) {
    val visiblePlaces: List<Place>
        get() = when (selectedTab) {
            PlacesTab.SAVED -> places.filterNot(Place::isSuggestion)
            PlacesTab.SUGGESTIONS -> places.filter(Place::isSuggestion)
        }
}

internal object PlacesStateReducer {
    fun loading(
        state: PlacesUiState,
        append: Boolean,
    ): PlacesUiState = when {
        append -> state.copy(isLoadingMore = true, errorMessage = null)
        state.places.isNotEmpty() -> state.copy(isRefreshing = true, errorMessage = null)
        else -> state.copy(
            phase = PlacesLoadPhase.LOADING,
            isRefreshing = false,
            isLoadingMore = false,
            errorMessage = null,
        )
    }

    fun data(
        state: PlacesUiState,
        page: app.parutracker.core.network.model.PlacePage,
        origin: DataOrigin,
        cachedAtMillis: Long?,
        append: Boolean,
    ): PlacesUiState {
        val places = if (append) {
            (state.places + page.data).associateBy(Place::id).values.toList()
        } else {
            page.data
        }
        return state.copy(
            phase = if (places.isEmpty()) PlacesLoadPhase.EMPTY else PlacesLoadPhase.READY,
            places = places,
            dataOrigin = origin,
            cachedAtMillis = cachedAtMillis,
            isOffline = false,
            isRefreshing = false,
            isLoadingMore = false,
            hasMore = page.pagination.hasMore,
            nextCursor = page.pagination.nextCursor,
            errorMessage = null,
            visitEditor = state.visitEditor?.copy(
                places = places.filterNot(Place::isSuggestion),
            ),
        )
    }

    fun offline(
        state: PlacesUiState,
        cachedPage: app.parutracker.core.network.model.PlacePage?,
        cachedAtMillis: Long?,
        append: Boolean,
    ): PlacesUiState {
        if (cachedPage == null) {
            return if (state.places.isEmpty()) {
                state.copy(
                    phase = PlacesLoadPhase.FAILURE,
                    isOffline = true,
                    isRefreshing = false,
                    isLoadingMore = false,
                    errorMessage = "You are offline and no saved places are available.",
                )
            } else {
                state.copy(
                    isOffline = true,
                    isRefreshing = false,
                    isLoadingMore = false,
                    errorMessage = if (append) {
                        "More places cannot be loaded while offline."
                    } else {
                        null
                    },
                )
            }
        }
        val reduced = data(
            state = state,
            page = cachedPage,
            origin = DataOrigin.CACHE,
            cachedAtMillis = cachedAtMillis,
            append = append,
        )
        return reduced.copy(isOffline = true)
    }

    fun failure(
        state: PlacesUiState,
        message: String,
        append: Boolean,
    ): PlacesUiState = if (state.places.isEmpty()) {
        state.copy(
            phase = PlacesLoadPhase.FAILURE,
            isRefreshing = false,
            isLoadingMore = false,
            errorMessage = message,
        )
    } else {
        state.copy(
            isRefreshing = false,
            isLoadingMore = false,
            errorMessage = message,
            hasMore = state.hasMore,
        )
    }
}

internal fun Place.isSuggestion(): Boolean =
    source == PlaceSource.VISIT_CLUSTER && manuallyEditedAt == null

internal fun PlaceCategory.displayName(): String = when (this) {
    PlaceCategory.HOME -> "Home"
    PlaceCategory.WORK -> "Work"
    PlaceCategory.SCHOOL -> "School"
    PlaceCategory.FAMILY -> "Family"
    PlaceCategory.FOOD -> "Food"
    PlaceCategory.SHOPPING -> "Shopping"
    PlaceCategory.RECREATION -> "Recreation"
    PlaceCategory.TRAVEL -> "Travel"
    PlaceCategory.OTHER -> "Other"
}
