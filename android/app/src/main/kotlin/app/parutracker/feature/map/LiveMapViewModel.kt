package app.parutracker.feature.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parutracker.core.model.FreshnessPolicy
import app.parutracker.core.network.ApiFailure
import app.parutracker.core.network.ConnectionFailure
import app.parutracker.core.network.DataState
import app.parutracker.core.network.model.CirclePage
import app.parutracker.core.network.model.LatestMembers
import app.parutracker.core.network.model.RealtimeEvent
import app.parutracker.data.circles.CirclesRepository
import app.parutracker.data.circles.RealtimeRepository
import app.parutracker.data.circles.RealtimeState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Clock
import javax.inject.Inject

internal interface LiveMapDataSource {
    fun circles(): Flow<DataState<CirclePage>>
    fun latest(circleId: String): Flow<DataState<LatestMembers>>
    fun realtime(circleId: String): Flow<RealtimeState>
}

private class RepositoryLiveMapDataSource(
    private val circlesRepository: CirclesRepository,
    private val realtimeRepository: RealtimeRepository,
) : LiveMapDataSource {
    override fun circles(): Flow<DataState<CirclePage>> = circlesRepository.circles()

    override fun latest(circleId: String): Flow<DataState<LatestMembers>> =
        circlesRepository.latest(circleId)

    override fun realtime(circleId: String): Flow<RealtimeState> =
        realtimeRepository.events(circleId)
}

@HiltViewModel
class LiveMapViewModel @Inject constructor(
    circlesRepository: CirclesRepository,
    realtimeRepository: RealtimeRepository,
) : ViewModel() {
    private val coordinator = LiveMapCoordinator(
        dataSource = RepositoryLiveMapDataSource(circlesRepository, realtimeRepository),
        scope = viewModelScope,
    )

    val uiState: StateFlow<LiveMapUiState> = coordinator.uiState

    fun onForeground() = coordinator.start()

    fun onBackground() = coordinator.stop()

    fun refresh() = coordinator.refresh()

    fun selectCircle(circleId: String) = coordinator.selectCircle(circleId)

    fun selectMember(memberId: String) = coordinator.selectMember(memberId)
}

internal class LiveMapCoordinator(
    private val dataSource: LiveMapDataSource,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.systemUTC(),
    private val freshnessPolicy: FreshnessPolicy = FreshnessPolicy(),
    private val freshnessTickMillis: Long = 15_000L,
) {
    private val mutableState = MutableStateFlow(LiveMapUiState(now = clock.instant()))
    val uiState: StateFlow<LiveMapUiState> = mutableState.asStateFlow()

    private var foreground = false
    private var circlesJob: Job? = null
    private var latestJob: Job? = null
    private var realtimeJob: Job? = null
    private var freshnessJob: Job? = null

    fun start() {
        if (foreground) return
        foreground = true
        startFreshnessClock()
        val selectedCircleId = mutableState.value.selectedCircleId
        if (mutableState.value.circles.isEmpty() || selectedCircleId == null) {
            loadCircles()
        } else {
            openCircle(selectedCircleId, clearMembers = false)
        }
    }

    fun stop() {
        if (!foreground) return
        foreground = false
        circlesJob?.cancel()
        latestJob?.cancel()
        realtimeJob?.cancel()
        freshnessJob?.cancel()
        mutableState.update { it.copy(realtime = RealtimeConnectionState.IDLE) }
    }

    fun refresh() {
        loadCircles()
    }

    fun selectCircle(circleId: String) {
        if (mutableState.value.circles.none { it.id == circleId }) return
        if (mutableState.value.selectedCircleId == circleId) return
        mutableState.update {
            it.copy(
                selectedCircleId = circleId,
                selectedMemberId = null,
                members = emptyList(),
                contentState = LiveMapContentState.LOADING,
                isOffline = false,
                cachedAtMillis = null,
                message = null,
            )
        }
        openCircle(circleId, clearMembers = true)
    }

    fun selectMember(memberId: String) {
        if (mutableState.value.members.none { it.id == memberId }) return
        mutableState.update { it.copy(selectedMemberId = memberId) }
    }

    private fun loadCircles() {
        circlesJob?.cancel()
        circlesJob = scope.launch {
            dataSource.circles()
                .catch { error -> handleReadFailure(error.toApiFailure()) }
                .collect { result ->
                    when (result) {
                        DataState.Loading -> mutableState.update {
                            it.copy(
                                contentState = if (it.circles.isEmpty()) {
                                    LiveMapContentState.LOADING
                                } else {
                                    it.contentState
                                },
                                isRefreshing = it.circles.isNotEmpty(),
                                message = null,
                            )
                        }
                        is DataState.Data -> applyCircles(result.value)
                        is DataState.Offline -> handleReadFailure(result.failure, offline = true)
                        is DataState.Error -> handleReadFailure(result.failure)
                    }
                }
        }
    }

    private fun applyCircles(page: CirclePage) {
        val circles = page.data.map { LiveMapCircle(it.id, it.name) }
        val previousSelection = mutableState.value.selectedCircleId
        val selectedCircleId = previousSelection
            ?.takeIf { selected -> circles.any { it.id == selected } }
            ?: circles.firstOrNull()?.id
        mutableState.update {
            it.copy(
                circles = circles,
                selectedCircleId = selectedCircleId,
                members = if (selectedCircleId == previousSelection) it.members else emptyList(),
                selectedMemberId = if (selectedCircleId == previousSelection) {
                    it.selectedMemberId
                } else {
                    null
                },
                contentState = if (circles.isEmpty()) {
                    LiveMapContentState.NO_CIRCLES
                } else {
                    LiveMapContentState.LOADING
                },
                isRefreshing = false,
                isOffline = false,
                message = null,
            )
        }
        if (selectedCircleId == null) {
            latestJob?.cancel()
            realtimeJob?.cancel()
        } else {
            openCircle(
                circleId = selectedCircleId,
                clearMembers = selectedCircleId != previousSelection,
            )
        }
    }

    private fun openCircle(circleId: String, clearMembers: Boolean) {
        latestJob?.cancel()
        realtimeJob?.cancel()
        if (clearMembers) {
            mutableState.update {
                it.copy(
                    members = emptyList(),
                    selectedMemberId = null,
                    contentState = LiveMapContentState.LOADING,
                )
            }
        }
        loadLatest(circleId)
        if (foreground) {
            collectRealtime(circleId)
        }
    }

    private fun loadLatest(circleId: String) {
        latestJob?.cancel()
        latestJob = scope.launch {
            dataSource.latest(circleId)
                .catch { error -> handleLatestFailure(circleId, error.toApiFailure()) }
                .collect { result ->
                    if (mutableState.value.selectedCircleId != circleId) return@collect
                    when (result) {
                        DataState.Loading -> mutableState.update {
                            it.copy(
                                contentState = if (it.members.isEmpty()) {
                                    LiveMapContentState.LOADING
                                } else {
                                    it.contentState
                                },
                                isRefreshing = it.members.isNotEmpty(),
                                message = null,
                            )
                        }
                        is DataState.Data -> applyLatest(
                            circleId = circleId,
                            latest = result.value,
                            offline = false,
                            cachedAtMillis = result.cachedAtMillis,
                        )
                        is DataState.Offline -> {
                            val cachedValue = result.cachedValue
                            if (cachedValue == null) {
                                handleLatestFailure(circleId, result.failure, offline = true)
                            } else {
                                applyLatest(
                                    circleId = circleId,
                                    latest = cachedValue,
                                    offline = true,
                                    cachedAtMillis = result.cachedAtMillis,
                                )
                            }
                        }
                        is DataState.Error -> handleLatestFailure(circleId, result.failure)
                    }
                }
        }
    }

    private fun applyLatest(
        circleId: String,
        latest: LatestMembers,
        offline: Boolean,
        cachedAtMillis: Long?,
    ) {
        if (mutableState.value.selectedCircleId != circleId) return
        val now = clock.instant()
        val members = latest.toLiveMapMembers(now, freshnessPolicy)
        mutableState.update {
            it.copy(
                members = members,
                selectedMemberId = it.selectedMemberId
                    ?.takeIf { selected -> members.any { member -> member.id == selected } }
                    ?: members.firstOrNull()?.id,
                now = now,
                contentState = members.contentState(),
                isRefreshing = false,
                isOffline = offline,
                cachedAtMillis = cachedAtMillis,
                message = null,
            )
        }
    }

    private fun collectRealtime(circleId: String) {
        realtimeJob?.cancel()
        realtimeJob = scope.launch {
            dataSource.realtime(circleId)
                .catch { error ->
                    if (error is CancellationException) throw error
                    if (mutableState.value.selectedCircleId == circleId) {
                        mutableState.update {
                            it.copy(
                                realtime = RealtimeConnectionState.ERROR,
                                message = error.toApiFailure().userMessage(),
                            )
                        }
                    }
                }
                .collect { realtime ->
                    if (mutableState.value.selectedCircleId != circleId) return@collect
                    when (realtime) {
                        is RealtimeState.Connecting -> mutableState.update {
                            it.copy(realtime = RealtimeConnectionState.CONNECTING)
                        }
                        RealtimeState.Connected -> mutableState.update {
                            it.copy(
                                realtime = RealtimeConnectionState.CONNECTED,
                                isOffline = false,
                            )
                        }
                        is RealtimeState.Reconnecting -> mutableState.update {
                            it.copy(realtime = RealtimeConnectionState.RECONNECTING)
                        }
                        is RealtimeState.Error -> mutableState.update {
                            it.copy(
                                realtime = RealtimeConnectionState.ERROR,
                                message = realtime.failure.userMessage(),
                            )
                        }
                        is RealtimeState.Event -> applyRealtimeEvent(circleId, realtime.value)
                    }
                }
        }
    }

    private fun applyRealtimeEvent(circleId: String, event: RealtimeEvent) {
        val current = mutableState.value
        if (event is RealtimeEvent.ResyncRequired || current.members.none { it.id == event.memberId }) {
            loadLatest(circleId)
            return
        }
        mutableState.value = current.withRealtimeEvent(
            event = event,
            now = clock.instant(),
            freshnessPolicy = freshnessPolicy,
        )
        if (event is RealtimeEvent.SharingChanged && event.sharingEnabled) {
            loadLatest(circleId)
        }
    }

    private fun startFreshnessClock() {
        freshnessJob?.cancel()
        freshnessJob = scope.launch {
            while (isActive) {
                mutableState.update { it.ageLocations(clock.instant(), freshnessPolicy) }
                delay(freshnessTickMillis)
            }
        }
    }

    private fun handleReadFailure(failure: ApiFailure, offline: Boolean = false) {
        mutableState.update {
            it.copy(
                contentState = if (it.circles.isEmpty()) {
                    LiveMapContentState.UNAVAILABLE
                } else {
                    it.contentState
                },
                isRefreshing = false,
                isOffline = offline || failure is ApiFailure.Connection,
                message = failure.userMessage(),
            )
        }
    }

    private fun handleLatestFailure(
        circleId: String,
        failure: ApiFailure,
        offline: Boolean = false,
    ) {
        if (mutableState.value.selectedCircleId != circleId) return
        mutableState.update {
            it.copy(
                contentState = if (it.members.isEmpty()) {
                    LiveMapContentState.UNAVAILABLE
                } else {
                    it.contentState
                },
                isRefreshing = false,
                isOffline = offline || failure is ApiFailure.Connection,
                message = failure.userMessage(),
            )
        }
    }
}

private inline fun MutableStateFlow<LiveMapUiState>.update(
    transform: (LiveMapUiState) -> LiveMapUiState,
) {
    value = transform(value)
}

private fun Throwable.toApiFailure(): ApiFailure {
    if (this is CancellationException) throw this
    return ApiFailure.InvalidResponse(this)
}

internal fun ApiFailure.userMessage(): String = when (this) {
    ApiFailure.NoActiveSession -> "Connect to a server to load circles."
    ApiFailure.MissingScopedToken -> "Your device token is unavailable. Enroll this device again."
    ApiFailure.SessionAuthenticationFailed -> "Your session is no longer authorized."
    is ApiFailure.Http -> problem?.title ?: when (status) {
        401 -> "Your session is no longer authorized."
        403 -> "You no longer have access to this circle."
        404 -> "This circle is no longer available."
        429 -> "The server is busy. Try again shortly."
        else -> "The server could not load live locations."
    }
    is ApiFailure.Connection -> when (failure) {
        ConnectionFailure.CertificateRejected -> "The server certificate was rejected."
        ConnectionFailure.HostUnreachable -> "The server is unreachable."
        ConnectionFailure.InsecureHttpBlocked -> "Android blocked the insecure server connection."
        is ConnectionFailure.InvalidPayload -> "The server returned invalid location data."
        is ConnectionFailure.Transport -> "The server connection was interrupted."
    }
    is ApiFailure.InvalidResponse -> "The server returned invalid location data."
}
