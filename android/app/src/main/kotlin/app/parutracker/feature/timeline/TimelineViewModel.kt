package app.parutracker.feature.timeline

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parutracker.core.network.ApiFailure
import app.parutracker.core.network.DataState
import app.parutracker.core.network.MutationResult
import app.parutracker.core.network.model.DerivedActivity
import app.parutracker.core.network.model.TimelineDay
import app.parutracker.core.network.model.TimelineItem
import app.parutracker.core.network.model.TrackFeatureCollection
import app.parutracker.core.network.model.VisitStatus
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.data.places.NullablePatch
import app.parutracker.data.places.PlacesRepository
import app.parutracker.data.places.VisitReview
import app.parutracker.data.timeline.TimelineRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class TimelineViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val timelineRepository: TimelineRepository,
    private val placesRepository: PlacesRepository,
    sessionStore: ActiveSessionStore,
) : ViewModel() {
    private val initialTimezone = savedStateHandle.get<String>(KEY_TIMEZONE)
        ?.let { runCatching { ZoneId.of(it) }.getOrNull() }
        ?: ZoneId.systemDefault()
    private val initialToday = LocalDate.now(initialTimezone)
    private val sessionUserId = sessionStore.current()?.userId
    private val initialMemberId = savedStateHandle.get<String>(KEY_MEMBER_ID) ?: sessionUserId
    private val initialDate = savedStateHandle.get<String>(KEY_DATE)
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?.coerceAtMost(initialToday)
        ?: initialToday

    private val _uiState = MutableStateFlow(
        TimelineUiState(
            members = sessionUserId?.let { listOf(TimelineMember(it, "You")) }.orEmpty(),
            selectedMemberId = initialMemberId,
            selectedDate = initialDate,
            today = initialToday,
            timezone = initialTimezone,
        ),
    )
    val uiState: StateFlow<TimelineUiState> = _uiState.asStateFlow()

    private var dayJob: Job? = null
    private var pageJob: Job? = null
    private var mapJob: Job? = null
    private var activityEditorJob: Job? = null
    private var placesJob: Job? = null
    private var loadGeneration = 0L
    private var noticeId = 0L

    init {
        refresh(clearContent = true)
    }

    fun configure(
        members: List<TimelineMember>,
        timezone: ZoneId,
    ) {
        val normalizedMembers = members
            .filter { it.id.isNotBlank() && it.displayName.isNotBlank() }
            .distinctBy(TimelineMember::id)
        val current = _uiState.value
        val nextMembers = normalizedMembers.ifEmpty { current.members }
        val nextMemberId = current.selectedMemberId
            ?.takeIf { selected -> nextMembers.any { it.id == selected } }
            ?: nextMembers.firstOrNull()?.id
        val nextToday = LocalDate.now(timezone)
        val nextDate = current.selectedDate.coerceAtMost(nextToday)
        val queryChanged = nextMemberId != current.selectedMemberId ||
            timezone != current.timezone ||
            nextDate != current.selectedDate
        _uiState.update {
            it.copy(
                members = nextMembers,
                selectedMemberId = nextMemberId,
                selectedDate = nextDate,
                today = nextToday,
                timezone = timezone,
            )
        }
        savedStateHandle[KEY_MEMBER_ID] = nextMemberId
        savedStateHandle[KEY_DATE] = nextDate.toString()
        savedStateHandle[KEY_TIMEZONE] = timezone.id
        if (queryChanged) {
            refresh(clearContent = true)
        }
    }

    fun selectMember(memberId: String) {
        val current = _uiState.value
        if (memberId == current.selectedMemberId || current.members.none { it.id == memberId }) {
            return
        }
        savedStateHandle[KEY_MEMBER_ID] = memberId
        _uiState.update { it.copy(selectedMemberId = memberId) }
        refresh(clearContent = true)
    }

    fun selectDate(date: LocalDate) {
        val current = _uiState.value
        val selected = date.coerceAtMost(current.today)
        if (selected == current.selectedDate) return
        savedStateHandle[KEY_DATE] = selected.toString()
        _uiState.update { it.copy(selectedDate = selected) }
        refresh(clearContent = true)
    }

    fun previousDay() {
        selectDate(_uiState.value.selectedDate.minusDays(1))
    }

    fun nextDay() {
        val current = _uiState.value
        if (current.selectedDate < current.today) {
            selectDate(current.selectedDate.plusDays(1))
        }
    }

    fun returnToToday() {
        selectDate(_uiState.value.today)
    }

    fun refresh() {
        refresh(clearContent = false)
    }

    fun loadMore() {
        val query = _uiState.value
        val day = query.day ?: return
        val cursor = day.pagination.nextCursor
        val memberId = query.selectedMemberId
        if (
            memberId == null ||
            cursor == null ||
            day.pagination.hasMore.not() ||
            query.isLoadingMore ||
            query.entryLimitReached
        ) {
            return
        }
        val generation = loadGeneration
        pageJob?.cancel()
        pageJob = viewModelScope.launch {
            timelineRepository.day(
                userId = memberId,
                date = query.selectedDate,
                timezone = query.timezone,
                cursor = cursor,
                limit = MAX_TIMELINE_ITEMS,
            ).collect { result ->
                if (generation != loadGeneration) return@collect
                when (result) {
                    DataState.Loading -> _uiState.update(
                        TimelineStateReducer::loadingMore,
                    )
                    is DataState.Data -> appendPage(
                        page = result.value,
                        origin = result.origin,
                        cachedAtMillis = result.cachedAtMillis,
                        isOffline = false,
                        generation = generation,
                    )
                    is DataState.Offline -> {
                        val cachedPage = result.cachedValue
                        if (cachedPage == null) {
                            _uiState.update {
                                it.copy(
                                    isLoadingMore = false,
                                    isOffline = true,
                                    errorMessage = "More entries are not saved on this device.",
                                )
                            }
                        } else {
                            appendPage(
                                page = cachedPage,
                                origin = app.parutracker.core.network.DataOrigin.CACHE,
                                cachedAtMillis = result.cachedAtMillis,
                                isOffline = true,
                                generation = generation,
                            )
                        }
                    }
                    is DataState.Error -> _uiState.update {
                        TimelineStateReducer.failure(
                            it,
                            result.failure.readableMessage("load more timeline entries"),
                        )
                    }
                }
            }
        }
    }

    fun focus(itemId: String) {
        if (_uiState.value.day?.data.orEmpty().any { timelineItemId(it) == itemId }) {
            _uiState.update { it.copy(focusedItemId = itemId) }
        }
    }

    fun openActivityEditor(trackId: String) {
        activityEditorJob?.cancel()
        _uiState.update { it.copy(activityEditor = ActivityEditorState.Loading(trackId)) }
        activityEditorJob = viewModelScope.launch {
            when (
                val result = timelineRepository.track(trackId)
                    .first { it !is DataState.Loading }
            ) {
                is DataState.Data -> {
                    val selected = result.value.segments.firstOrNull()?.id
                    _uiState.update {
                        it.copy(
                            activityEditor = ActivityEditorState.Ready(
                                detail = result.value,
                                selectedSegmentId = selected,
                            ),
                        )
                    }
                }
                is DataState.Offline -> {
                    val detail = result.cachedValue
                    _uiState.update {
                        it.copy(
                            activityEditor = if (detail == null) {
                                ActivityEditorState.Failure(
                                    trackId,
                                    "You are offline and these segment details are not saved.",
                                )
                            } else {
                                ActivityEditorState.Ready(
                                    detail = detail,
                                    selectedSegmentId = detail.segments.firstOrNull()?.id,
                                )
                            },
                        )
                    }
                }
                is DataState.Error -> {
                    _uiState.update {
                        it.copy(
                            activityEditor = ActivityEditorState.Failure(
                                trackId,
                                result.failure.readableMessage("load journey details"),
                            ),
                        )
                    }
                }
                DataState.Loading -> Unit
            }
        }
    }

    fun selectActivitySegment(segmentId: String) {
        _uiState.update { state ->
            val editor = state.activityEditor as? ActivityEditorState.Ready
                ?: return@update state
            if (editor.detail.segments.none { it.id == segmentId }) {
                state
            } else {
                state.copy(activityEditor = editor.copy(selectedSegmentId = segmentId))
            }
        }
    }

    fun correctActivity(activity: DerivedActivity) {
        val editor = _uiState.value.activityEditor as? ActivityEditorState.Ready ?: return
        val segmentId = editor.selectedSegmentId ?: return
        runActivityMutation {
            timelineRepository.correctActivity(segmentId, activity)
        }
    }

    fun revertActivity() {
        val editor = _uiState.value.activityEditor as? ActivityEditorState.Ready ?: return
        val segment = editor.detail.segments.firstOrNull { it.id == editor.selectedSegmentId }
            ?: return
        if (!segment.activity.corrected) return
        runActivityMutation {
            timelineRepository.revertActivity(segment.id)
        }
    }

    fun closeActivityEditor() {
        activityEditorJob?.cancel()
        _uiState.update { it.copy(activityEditor = null, pendingMutation = false) }
    }

    fun openVisitEditor(visit: app.parutracker.core.network.model.Visit) {
        placesJob?.cancel()
        _uiState.update {
            it.copy(
                visitEditor = TimelineVisitEditorState(visit = visit),
                pendingMutation = false,
            )
        }
        placesJob = viewModelScope.launch {
            when (
                val result = placesRepository.places(limit = MAX_PLACES)
                    .first { it !is DataState.Loading }
            ) {
                is DataState.Data -> updateVisitPlaces(result.value.data, null)
                is DataState.Offline -> updateVisitPlaces(
                    result.cachedValue?.data.orEmpty(),
                    if (result.cachedValue == null) {
                        "Saved places are unavailable while offline."
                    } else {
                        "Showing saved places while offline."
                    },
                )
                is DataState.Error -> updateVisitPlaces(
                    emptyList(),
                    result.failure.readableMessage("load saved places"),
                )
                DataState.Loading -> Unit
            }
        }
    }

    fun setVisitName(name: String) {
        _uiState.update { state ->
            state.copy(visitEditor = state.visitEditor?.copy(name = name, errorMessage = null))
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
        _uiState.update { state ->
            state.copy(
                visitEditor = state.visitEditor?.copy(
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

    fun saveVisitEdits() {
        val editor = _uiState.value.visitEditor ?: return
        val status = if (editor.visit.status == VisitStatus.SUGGESTED) {
            VisitStatus.CONFIRMED
        } else {
            null
        }
        reviewVisit(status)
    }

    fun closeVisitEditor() {
        placesJob?.cancel()
        _uiState.update { it.copy(visitEditor = null, pendingMutation = false) }
    }

    fun consumeNotice(noticeId: Long) {
        _uiState.update { state ->
            if (state.notice?.id == noticeId) state.copy(notice = null) else state
        }
    }

    private fun refresh(clearContent: Boolean) {
        val query = _uiState.value
        val memberId = query.selectedMemberId
        if (memberId == null) {
            _uiState.update {
                TimelineStateReducer.failure(
                    it,
                    "No timeline member is available. Finish enrollment or select a member.",
                )
            }
            return
        }
        val generation = ++loadGeneration
        dayJob?.cancel()
        pageJob?.cancel()
        mapJob?.cancel()
        dayJob = viewModelScope.launch {
            timelineRepository.day(
                userId = memberId,
                date = query.selectedDate,
                timezone = query.timezone,
                limit = MAX_TIMELINE_ITEMS,
            ).collect { result ->
                if (generation != loadGeneration) return@collect
                when (result) {
                    DataState.Loading -> _uiState.update {
                        TimelineStateReducer.loading(it, clearContent)
                    }
                    is DataState.Data -> {
                        _uiState.update {
                            TimelineStateReducer.data(
                                it,
                                result.value,
                                result.origin,
                                result.cachedAtMillis,
                            )
                        }
                        hydrateMapPaths(result.value, generation)
                    }
                    is DataState.Offline -> {
                        _uiState.update {
                            TimelineStateReducer.offline(
                                it,
                                result.cachedValue,
                                result.cachedAtMillis,
                            )
                        }
                        result.cachedValue?.let { hydrateMapPaths(it, generation) }
                    }
                    is DataState.Error -> _uiState.update {
                        TimelineStateReducer.failure(
                            it,
                            result.failure.readableMessage("load this timeline"),
                        )
                    }
                }
            }
        }
    }

    private fun appendPage(
        page: TimelineDay,
        origin: app.parutracker.core.network.DataOrigin,
        cachedAtMillis: Long?,
        isOffline: Boolean,
        generation: Long,
    ) {
        _uiState.update {
            TimelineStateReducer.append(
                state = it,
                page = page,
                origin = origin,
                cachedAtMillis = cachedAtMillis,
                isOffline = isOffline,
                maxEntries = MAX_TIMELINE_ENTRIES,
            )
        }
        _uiState.value.day?.let { hydrateMapPaths(it, generation) }
    }

    private fun hydrateMapPaths(
        day: TimelineDay,
        generation: Long,
    ) {
        mapJob?.cancel()
        mapJob = viewModelScope.launch {
            val allTrackIds = day.data
                .filterIsInstance<TimelineItem.Journey>()
                .map { it.track.id }
                .distinct()
            val trackIds = allTrackIds.take(MAX_MAP_TRACKS)
            val loadedTrackIds = _uiState.value.paths.keys
            val missingTrackIds = trackIds.filterNot(loadedTrackIds::contains)
            _uiState.update {
                it.copy(
                    pathLoadsRemaining = missingTrackIds.size,
                    mapTrackLimitReached = allTrackIds.size > trackIds.size,
                )
            }
            coroutineScope {
                missingTrackIds.forEach { trackId ->
                    launch {
                        val result = timelineRepository.geoJson(trackId, MAX_POINTS_PER_TRACK)
                            .first { it !is DataState.Loading }
                        if (generation != loadGeneration) return@launch
                        val path = when (result) {
                            is DataState.Data -> result.value
                            is DataState.Offline -> result.cachedValue
                            is DataState.Error,
                            DataState.Loading,
                            -> null
                        }
                        updatePath(trackId, path)
                    }
                }
            }
        }
    }

    private fun updatePath(
        trackId: String,
        path: TrackFeatureCollection?,
    ) {
        _uiState.update { state ->
            state.copy(
                paths = if (path == null) state.paths else state.paths + (trackId to path),
                pathLoadsRemaining = (state.pathLoadsRemaining - 1).coerceAtLeast(0),
            )
        }
    }

    private fun runActivityMutation(
        mutation: suspend () -> MutationResult<app.parutracker.core.network.model.TrackSegment>,
    ) {
        if (_uiState.value.pendingMutation) return
        _uiState.update { state ->
            val editor = state.activityEditor as? ActivityEditorState.Ready
            state.copy(
                pendingMutation = true,
                activityEditor = editor?.copy(errorMessage = null) ?: state.activityEditor,
            )
        }
        viewModelScope.launch {
            when (val result = mutation()) {
                is MutationResult.Success -> {
                    showNotice("Activity correction saved.")
                    _uiState.update { it.copy(activityEditor = null, pendingMutation = false) }
                    refresh(clearContent = false)
                }
                is MutationResult.Failure -> {
                    _uiState.update { state ->
                        val editor = state.activityEditor as? ActivityEditorState.Ready
                        state.copy(
                            pendingMutation = false,
                            activityEditor = editor?.copy(
                                errorMessage = result.failure.readableMessage(
                                    "save the activity correction",
                                ),
                            ) ?: state.activityEditor,
                        )
                    }
                }
            }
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
            when (val result = placesRepository.reviewVisit(editor.visit.id, review)) {
                is MutationResult.Success -> {
                    val message = when (targetStatus) {
                        VisitStatus.CONFIRMED -> "Visit confirmed."
                        VisitStatus.DECLINED -> "Visit declined."
                        VisitStatus.SUGGESTED,
                        null,
                        -> "Visit changes saved."
                    }
                    showNotice(message)
                    _uiState.update { it.copy(visitEditor = null, pendingMutation = false) }
                    refresh(clearContent = false)
                }
                is MutationResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            pendingMutation = false,
                            visitEditor = it.visitEditor?.copy(
                                errorMessage = result.failure.readableMessage(
                                    "save the visit",
                                ),
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun TimelineVisitEditorState.toReview(targetStatus: VisitStatus?): VisitReview? {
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

    private fun updateVisitPlaces(
        places: List<app.parutracker.core.network.model.Place>,
        message: String?,
    ) {
        _uiState.update { state ->
            val editor = state.visitEditor ?: return@update state
            state.copy(
                visitEditor = editor.copy(
                    places = places.filterNot {
                        it.source == app.parutracker.core.network.model.PlaceSource.VISIT_CLUSTER &&
                            it.manuallyEditedAt == null
                    },
                    isLoadingPlaces = false,
                    placeLoadMessage = message,
                ),
            )
        }
    }

    private fun showNotice(message: String) {
        val notice = TimelineNotice(++noticeId, message)
        _uiState.update { it.copy(notice = notice) }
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
        is ApiFailure.InvalidResponse -> "The server returned timeline data this app cannot read."
    }

    private companion object {
        const val KEY_MEMBER_ID = "timeline.member"
        const val KEY_DATE = "timeline.date"
        const val KEY_TIMEZONE = "timeline.timezone"
        const val MAX_TIMELINE_ITEMS = 100
        const val MAX_TIMELINE_ENTRIES = 500
        const val MAX_MAP_TRACKS = 24
        const val MAX_POINTS_PER_TRACK = 750
        const val MAX_PLACES = 100
    }
}
