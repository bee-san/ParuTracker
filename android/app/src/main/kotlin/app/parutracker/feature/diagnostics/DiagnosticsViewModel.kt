package app.parutracker.feature.diagnostics

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.parutracker.BuildConfig
import app.parutracker.core.database.dao.ObservationDao
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.data.auth.EnrollmentRepository
import app.parutracker.data.auth.ScopedSessionStatusStore
import app.parutracker.data.auth.ServerConnectionResult
import app.parutracker.location.api.LocationAvailability
import app.parutracker.location.api.LocationEngine
import app.parutracker.service.TrackingStateStore
import app.parutracker.sync.UploadScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    private val snapshotReader: DiagnosticsSnapshotReader,
    private val locationEngine: LocationEngine,
    private val trackingStateStore: TrackingStateStore,
    private val sessionStore: ActiveSessionStore,
    private val sessionStatusStore: ScopedSessionStatusStore,
    private val enrollmentRepository: EnrollmentRepository,
    private val observationDao: ObservationDao,
    @ApplicationContext context: Context,
) : ViewModel() {
    private val workManager = WorkManager.getInstance(context)
    private val _state = MutableStateFlow(
        DiagnosticsState(
            permissions = snapshotReader.permissions(),
            batteryOptimization = snapshotReader.batteryOptimization(),
            providerName = locationEngine.providerName,
            appVersion = BuildConfig.VERSION_NAME,
            flavor = BuildConfig.FLAVOR,
        ),
    )
    val state: StateFlow<DiagnosticsState> = _state.asStateFlow()

    private var queueJob: Job? = null
    private var reachabilityJob: Job? = null

    init {
        observeTracking()
        observeProvider()
        pollSyncState()
        refresh()
    }

    fun refresh() {
        _state.update {
            it.copy(
                permissions = snapshotReader.permissions(),
                batteryOptimization = snapshotReader.batteryOptimization(),
            )
        }
        bindActiveSession()
        refreshReachability()
    }

    private fun observeTracking() {
        viewModelScope.launch {
            trackingStateStore.state.collect { tracking ->
                _state.update {
                    it.copy(
                        serviceStatus = tracking.serviceStatus,
                        lastFix = tracking.lastFix,
                    )
                }
            }
        }
    }

    private fun observeProvider() {
        viewModelScope.launch {
            locationEngine.availability()
                .catch { error ->
                    if (error is CancellationException) throw error
                    _state.update { it.copy(providerState = ProviderState.ERROR) }
                }
                .collect { availability ->
                    _state.update {
                        it.copy(
                            providerState = when (availability) {
                                LocationAvailability.AVAILABLE -> ProviderState.AVAILABLE
                                LocationAvailability.PROVIDER_DISABLED -> ProviderState.DISABLED
                                LocationAvailability.PERMISSION_MISSING ->
                                    ProviderState.PERMISSION_MISSING
                            },
                        )
                    }
                }
        }
    }

    private fun bindActiveSession() {
        queueJob?.cancel()
        val session = sessionStore.current()
        if (session == null) {
            _state.update {
                it.copy(
                    pendingQueue = 0,
                    lastSuccessfulSync = null,
                    serverUrl = null,
                    serverVersion = null,
                    serverReachability = ServerReachability.NOT_CONFIGURED,
                )
            }
            return
        }

        val status = sessionStatusStore.get(session.serverScope)
        _state.update {
            it.copy(
                serverUrl = session.baseUrl,
                serverVersion = status.serverVersion,
                lastSuccessfulSync = status.lastSuccessfulSync,
            )
        }
        queueJob = viewModelScope.launch {
            observationDao.observePendingCount(session.serverScope)
                .collect { count ->
                    if (sessionStore.current()?.serverScope == session.serverScope) {
                        _state.update { it.copy(pendingQueue = count.coerceAtLeast(0)) }
                    }
                }
        }
    }

    private fun refreshReachability() {
        reachabilityJob?.cancel()
        val session = sessionStore.current()
        if (session == null) {
            _state.update { it.copy(serverReachability = ServerReachability.NOT_CONFIGURED) }
            return
        }
        _state.update { it.copy(serverReachability = ServerReachability.CHECKING) }
        reachabilityJob = viewModelScope.launch {
            val result = enrollmentRepository.checkServer(
                serverInput = session.baseUrl,
                allowInsecureHttp = session.allowInsecureHttp,
            )
            if (sessionStore.current()?.serverScope != session.serverScope) return@launch
            when (result) {
                is ServerConnectionResult.Success -> {
                    runCatching {
                        sessionStatusStore.recordServerVersion(
                            session.serverScope,
                            result.server.version,
                        )
                    }
                    _state.update {
                        it.copy(
                            serverReachability = ServerReachability.REACHABLE,
                            serverVersion = result.server.version,
                        )
                    }
                }
                is ServerConnectionResult.Connection,
                is ServerConnectionResult.InvalidServer,
                -> _state.update {
                    it.copy(serverReachability = ServerReachability.UNREACHABLE)
                }
                is ServerConnectionResult.HttpFailure,
                ServerConnectionResult.ServerDisallowsHttp,
                -> _state.update {
                    it.copy(serverReachability = ServerReachability.REJECTED)
                }
                ServerConnectionResult.IncompatibleServer -> _state.update {
                    it.copy(serverReachability = ServerReachability.INCOMPATIBLE)
                }
            }
        }
    }

    private fun pollSyncState() {
        viewModelScope.launch {
            while (isActive) {
                val work = withContext(Dispatchers.IO) {
                    runCatching {
                        workManager.getWorkInfosForUniqueWork(UploadScheduler.UNIQUE_WORK_NAME)
                            .get(WORK_QUERY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    }.getOrDefault(emptyList())
                }
                val pending = _state.value.pendingQueue ?: 0
                val session = sessionStore.current()
                val status = session?.let { sessionStatusStore.get(it.serverScope) }
                _state.update {
                    it.copy(
                        syncState = work.toSyncState(pending),
                        lastSuccessfulSync = status?.lastSuccessfulSync,
                        serverVersion = status?.serverVersion ?: it.serverVersion,
                    )
                }
                delay(WORK_POLL_INTERVAL_MILLIS)
            }
        }
    }

    private companion object {
        const val WORK_QUERY_TIMEOUT_SECONDS = 5L
        const val WORK_POLL_INTERVAL_MILLIS = 5_000L
    }
}

internal fun List<WorkInfo>.toSyncState(pendingCount: Int): SyncState =
    map(WorkInfo::state).toSyncState(pendingCount)

internal fun Collection<WorkInfo.State>.toSyncState(pendingCount: Int): SyncState = when {
    WorkInfo.State.RUNNING in this -> SyncState.RUNNING
    WorkInfo.State.ENQUEUED in this || WorkInfo.State.BLOCKED in this ->
        SyncState.QUEUED
    pendingCount > 0 &&
        (WorkInfo.State.FAILED in this || WorkInfo.State.CANCELLED in this) -> SyncState.FAILED
    else -> SyncState.IDLE
}
