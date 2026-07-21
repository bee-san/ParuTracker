package app.parutracker.feature.places

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parutracker.core.network.ApiFailure
import app.parutracker.core.network.DataState
import app.parutracker.core.network.MutationResult
import app.parutracker.core.network.model.Place
import app.parutracker.core.network.model.PlaceCategory
import app.parutracker.core.network.model.Position
import app.parutracker.core.network.model.Visit
import app.parutracker.core.network.model.VisitStatus
import app.parutracker.data.places.NullablePatch
import app.parutracker.data.places.PlacePatch
import app.parutracker.data.places.PlacesRepository
import app.parutracker.data.places.VisitReview
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class PlacesViewModel @Inject constructor(
    private val repository: PlacesRepository,
) : ViewModel() {
    private val _uiState = MutableStateFlow(PlacesUiState())
    val uiState: StateFlow<PlacesUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var visitJob: Job? = null
    private var noticeId = 0L

    init {
        refresh()
    }

    fun selectTab(tab: PlacesTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun refresh() {
        loadPage(cursor = null, append = false)
    }

    fun loadMore() {
        val state = _uiState.value
        if (!state.hasMore || state.nextCursor == null || state.isLoadingMore) return
        loadPage(cursor = state.nextCursor, append = true)
    }

    fun openCreate(center: Position? = null) {
        val draft = PlaceDraft(
            mode = PlaceEditorMode.CREATE,
            latitude = center?.latitude?.toString().orEmpty(),
            longitude = center?.longitude?.toString().orEmpty(),
        )
        _uiState.update {
            it.copy(editor = PlaceEditorState(draft), pendingMutation = false)
        }
    }

    fun openEdit(place: Place) {
        val mode = if (place.isSuggestion()) {
            PlaceEditorMode.REVIEW_SUGGESTION
        } else {
            PlaceEditorMode.EDIT
        }
        _uiState.update {
            it.copy(
                editor = PlaceEditorState(PlaceDraft(original = place, mode = mode)),
                pendingMutation = false,
            )
        }
    }

    fun closeEditor() {
        _uiState.update { it.copy(editor = null, pendingMutation = false) }
    }

    fun setDraftName(name: String) {
        updateDraft { copy(name = name) }
    }

    fun setDraftCategory(category: PlaceCategory) {
        updateDraft { copy(category = category) }
    }

    fun setDraftLatitude(latitude: String) {
        updateDraft { copy(latitude = latitude) }
    }

    fun setDraftLongitude(longitude: String) {
        updateDraft { copy(longitude = longitude) }
    }

    fun setDraftRadius(radiusMetres: Int) {
        updateDraft {
            copy(
                radiusMetres = radiusMetres.coerceIn(
                    PlaceDraft.MIN_RADIUS_METRES,
                    PlaceDraft.MAX_RADIUS_METRES,
                ),
            )
        }
    }

    fun savePlace() {
        val editor = _uiState.value.editor ?: return
        val draft = editor.draft
        val validation = draft.validationMessage
        if (validation != null) {
            _uiState.update {
                it.copy(editor = it.editor?.copy(errorMessage = validation))
            }
            return
        }
        if (_uiState.value.pendingMutation) return
        val position = checkNotNull(draft.position)
        _uiState.update {
            it.copy(
                pendingMutation = true,
                editor = it.editor?.copy(errorMessage = null),
            )
        }
        viewModelScope.launch {
            val result = draft.original?.let { original ->
                repository.updatePlace(
                    original.id,
                    PlacePatch(
                        name = draft.name.trim(),
                        category = draft.category,
                        center = position,
                        radiusMetres = draft.radiusMetres.toDouble(),
                    ),
                )
            } ?: repository.createPlace(
                name = draft.name.trim(),
                category = draft.category,
                center = position,
                radiusMetres = draft.radiusMetres.toDouble(),
            )
            when (result) {
                is MutationResult.Success -> {
                    val message = when (draft.mode) {
                        PlaceEditorMode.CREATE -> "Place created."
                        PlaceEditorMode.EDIT -> "Place updated."
                        PlaceEditorMode.REVIEW_SUGGESTION -> "Suggestion saved as a place."
                    }
                    applyPlace(result.value)
                    showNotice(message)
                    _uiState.update { it.copy(editor = null, pendingMutation = false) }
                    refresh()
                }
                is MutationResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            pendingMutation = false,
                            editor = it.editor?.copy(
                                errorMessage = result.failure.readableMessage("save this place"),
                            ),
                        )
                    }
                }
            }
        }
    }

    fun requestDelete(place: Place) {
        _uiState.update { it.copy(deleteConfirmation = place, errorMessage = null) }
    }

    fun cancelDelete() {
        _uiState.update {
            it.copy(
                deleteConfirmation = null,
                pendingMutation = false,
                errorMessage = null,
            )
        }
    }

    fun confirmDelete() {
        val place = _uiState.value.deleteConfirmation ?: return
        if (_uiState.value.pendingMutation) return
        _uiState.update { it.copy(pendingMutation = true) }
        viewModelScope.launch {
            when (val result = repository.deletePlace(place.id)) {
                is MutationResult.Success -> {
                    _uiState.update {
                        val remaining = it.places.filterNot { candidate ->
                            candidate.id == place.id
                        }
                        it.copy(
                            places = remaining,
                            phase = if (remaining.isEmpty()) {
                                PlacesLoadPhase.EMPTY
                            } else {
                                PlacesLoadPhase.READY
                            },
                            deleteConfirmation = null,
                            pendingMutation = false,
                        )
                    }
                    showNotice(
                        if (place.isSuggestion()) {
                            "Suggestion dismissed."
                        } else {
                            "Place deleted."
                        },
                    )
                    refresh()
                }
                is MutationResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            pendingMutation = false,
                            errorMessage = result.failure.readableMessage("delete this place"),
                        )
                    }
                }
            }
        }
    }

    fun openVisit(visitId: String) {
        if (visitId.isBlank()) return
        visitJob?.cancel()
        _uiState.update {
            it.copy(visitLoading = true, errorMessage = null, visitEditor = null)
        }
        visitJob = viewModelScope.launch {
            when (
                val result = repository.visit(visitId)
                    .first { it !is DataState.Loading }
            ) {
                is DataState.Data -> showVisit(result.value)
                is DataState.Offline -> {
                    _uiState.update {
                        it.copy(
                            visitLoading = false,
                            errorMessage = "You are offline and this visit is not saved.",
                        )
                    }
                }
                is DataState.Error -> {
                    _uiState.update {
                        it.copy(
                            visitLoading = false,
                            errorMessage = result.failure.readableMessage("load this visit"),
                        )
                    }
                }
                DataState.Loading -> Unit
            }
        }
    }

    fun openVisit(visit: Visit) {
        visitJob?.cancel()
        showVisit(visit)
    }

    fun closeVisitEditor() {
        visitJob?.cancel()
        _uiState.update { it.copy(visitEditor = null, visitLoading = false, pendingMutation = false) }
    }

    fun setVisitName(name: String) {
        _uiState.update {
            it.copy(
                visitEditor = it.visitEditor?.copy(name = name, errorMessage = null),
            )
        }
    }

    fun selectVisitPlace(placeId: String?) {
        _uiState.update { state ->
            val editor = state.visitEditor ?: return@update state
            if (placeId != null && editor.places.none { it.id == placeId }) {
                state
            } else {
                state.copy(
                    visitEditor = editor.copy(
                        selectedPlaceId = placeId,
                        errorMessage = null,
                    ),
                )
            }
        }
    }

    fun setApplyToSimilarVisits(enabled: Boolean) {
        _uiState.update {
            it.copy(
                visitEditor = it.visitEditor?.copy(
                    applyToSimilarVisits = enabled,
                    errorMessage = null,
                ),
            )
        }
    }

    fun confirmVisit() {
        reviewVisit(VisitStatus.CONFIRMED)
    }

    fun declineVisit() {
        reviewVisit(VisitStatus.DECLINED)
    }

    fun saveVisit() {
        val editor = _uiState.value.visitEditor ?: return
        reviewVisit(
            if (editor.visit.status == VisitStatus.SUGGESTED) {
                VisitStatus.CONFIRMED
            } else {
                null
            },
        )
    }

    fun consumeNotice(id: Long) {
        _uiState.update {
            if (it.notice?.id == id) it.copy(notice = null) else it
        }
    }

    private fun loadPage(
        cursor: String?,
        append: Boolean,
    ) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            repository.places(cursor = cursor, limit = PAGE_SIZE).collect { result ->
                when (result) {
                    DataState.Loading -> _uiState.update {
                        PlacesStateReducer.loading(it, append)
                    }
                    is DataState.Data -> _uiState.update {
                        PlacesStateReducer.data(
                            state = it,
                            page = result.value,
                            origin = result.origin,
                            cachedAtMillis = result.cachedAtMillis,
                            append = append,
                        )
                    }
                    is DataState.Offline -> _uiState.update {
                        PlacesStateReducer.offline(
                            state = it,
                            cachedPage = result.cachedValue,
                            cachedAtMillis = result.cachedAtMillis,
                            append = append,
                        )
                    }
                    is DataState.Error -> _uiState.update {
                        PlacesStateReducer.failure(
                            state = it,
                            message = result.failure.readableMessage("load places"),
                            append = append,
                        )
                    }
                }
            }
        }
    }

    private fun updateDraft(transform: PlaceDraft.() -> PlaceDraft) {
        _uiState.update { state ->
            val editor = state.editor ?: return@update state
            state.copy(
                editor = editor.copy(
                    draft = editor.draft.transform(),
                    errorMessage = null,
                ),
            )
        }
    }

    private fun applyPlace(place: Place) {
        _uiState.update { state ->
            val places = (state.places.filterNot { it.id == place.id } + place)
                .sortedBy { it.name.lowercase() }
            state.copy(
                places = places,
                phase = PlacesLoadPhase.READY,
                visitEditor = state.visitEditor?.copy(places = places),
            )
        }
    }

    private fun showVisit(visit: Visit) {
        _uiState.update {
            it.copy(
                visitLoading = false,
                visitEditor = PlacesVisitEditorState(
                    visit = visit,
                    places = it.places.filterNot(Place::isSuggestion),
                ),
                pendingMutation = false,
            )
        }
    }

    private fun reviewVisit(targetStatus: VisitStatus?) {
        val editor = _uiState.value.visitEditor ?: return
        if (_uiState.value.pendingMutation) return
        if (editor.name.trim().length > 120) {
            _uiState.update {
                it.copy(
                    visitEditor = it.visitEditor?.copy(
                        errorMessage = "Visit names cannot exceed 120 characters.",
                    ),
                )
            }
            return
        }
        val review = editor.toReview(targetStatus)
        if (review == null) {
            closeVisitEditor()
            return
        }
        _uiState.update {
            it.copy(
                pendingMutation = true,
                visitEditor = it.visitEditor?.copy(errorMessage = null),
            )
        }
        viewModelScope.launch {
            when (val result = repository.reviewVisit(editor.visit.id, review)) {
                is MutationResult.Success -> {
                    val message = when (targetStatus) {
                        VisitStatus.CONFIRMED -> "Visit confirmed."
                        VisitStatus.DECLINED -> "Visit declined."
                        VisitStatus.SUGGESTED,
                        null,
                        -> "Visit updated."
                    }
                    _uiState.update {
                        it.copy(visitEditor = null, pendingMutation = false)
                    }
                    showNotice(message)
                    refresh()
                }
                is MutationResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            pendingMutation = false,
                            visitEditor = it.visitEditor?.copy(
                                errorMessage = result.failure.readableMessage(
                                    "save this visit",
                                ),
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun PlacesVisitEditorState.toReview(targetStatus: VisitStatus?): VisitReview? {
        val status = targetStatus?.takeIf { it != visit.status }
        val normalizedName = name.trim()
        val namePatch = when {
            normalizedName == visit.name.orEmpty() -> NullablePatch.Unchanged
            normalizedName.isEmpty() -> NullablePatch.Clear
            else -> NullablePatch.Set(normalizedName)
        }
        val placePatch = when {
            selectedPlaceId == visit.placeId -> NullablePatch.Unchanged
            selectedPlaceId == null -> NullablePatch.Clear
            else -> NullablePatch.Set(selectedPlaceId)
        }
        val applyToSimilar = applyToSimilarVisits.takeIf {
            placePatch !is NullablePatch.Unchanged
        }
        if (
            status == null &&
            namePatch is NullablePatch.Unchanged &&
            placePatch is NullablePatch.Unchanged &&
            applyToSimilar == null
        ) {
            return null
        }
        return VisitReview(
            status = status,
            name = namePatch,
            placeId = placePatch,
            applyPlaceToSimilarVisits = applyToSimilar,
        )
    }

    private fun showNotice(message: String) {
        _uiState.update { it.copy(notice = PlacesNotice(++noticeId, message)) }
    }

    private fun ApiFailure.readableMessage(action: String): String = when (this) {
        ApiFailure.NoActiveSession -> "Finish server enrollment before trying to $action."
        ApiFailure.MissingScopedToken,
        ApiFailure.SessionAuthenticationFailed,
        -> "Your server session has expired. Enroll this device again."
        is ApiFailure.Connection -> "Cannot $action because the server is unreachable."
        is ApiFailure.Http -> problem?.detail
            ?: problem?.title
            ?: if (status == 403) {
                "You do not have permission to $action."
            } else {
                "The server could not $action."
            }
        is ApiFailure.InvalidResponse -> "The server returned place data this app cannot read."
    }

    private companion object {
        const val PAGE_SIZE = 100
    }
}
