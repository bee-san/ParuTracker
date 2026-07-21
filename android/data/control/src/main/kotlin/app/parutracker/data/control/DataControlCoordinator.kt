package app.parutracker.data.control

import app.parutracker.core.network.ApiFailure
import app.parutracker.core.network.DataState
import app.parutracker.core.network.MutationResult
import app.parutracker.core.network.model.DeletionJob
import app.parutracker.core.network.model.DeletionJobStatus
import app.parutracker.core.network.model.DeletionPreview
import app.parutracker.core.network.model.DeletionScope
import app.parutracker.core.network.model.ExportArtifact
import app.parutracker.core.network.model.ExportDataset
import app.parutracker.core.network.model.ExportFormat
import app.parutracker.core.network.model.ExportJob
import app.parutracker.core.network.model.JobStatus
import app.parutracker.core.network.model.RegisteredDevice
import app.parutracker.data.auth.SessionLifecycleManager
import app.parutracker.data.auth.SessionResetResult
import app.parutracker.data.auth.SessionScopeExitReason
import java.time.Clock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ExportRequest(
    val format: ExportFormat,
    val datasets: Set<ExportDataset>,
    val from: Instant? = null,
    val to: Instant? = null,
)

sealed interface ControlOperationFailure {
    data class Api(val failure: ApiFailure) : ControlOperationFailure
    data class Job(val code: String?, val message: String?) : ControlOperationFailure
    data object InvalidJobState : ControlOperationFailure
}

sealed interface ExportOperationState {
    data object Idle : ExportOperationState
    data class Requesting(val request: ExportRequest) : ExportOperationState
    data class Processing(val job: ExportJob) : ExportOperationState
    data class DownloadReady(
        val job: ExportJob,
        val artifact: ExportArtifact,
    ) : ExportOperationState
    data class Expired(val job: ExportJob) : ExportOperationState
    data class Canceled(val job: ExportJob?) : ExportOperationState
    data class Failed(
        val job: ExportJob?,
        val failure: ControlOperationFailure,
    ) : ExportOperationState
}

sealed interface DeletionOperationState {
    data object Idle : DeletionOperationState
    data class Previewing(val scope: DeletionScope) : DeletionOperationState
    data class AwaitingConfirmation(
        val preview: DeletionPreview,
        val confirmationRejected: Boolean = false,
    ) : DeletionOperationState
    data class Submitting(val preview: DeletionPreview) : DeletionOperationState
    data class Processing(val job: DeletionJob) : DeletionOperationState
    data class Completed(
        val job: DeletionJob,
        val sessionReset: SessionResetResult? = null,
    ) : DeletionOperationState
    data class PreviewExpired(val preview: DeletionPreview) : DeletionOperationState
    data class Failed(
        val preview: DeletionPreview?,
        val job: DeletionJob?,
        val failure: ControlOperationFailure,
    ) : DeletionOperationState
}

sealed interface DeviceControlState {
    data object Idle : DeviceControlState
    data object Loading : DeviceControlState
    data class Ready(val devices: List<RegisteredDevice>) : DeviceControlState
    data class Revoking(
        val devices: List<RegisteredDevice>,
        val device: RegisteredDevice,
    ) : DeviceControlState
    data class Disconnected(
        val device: RegisteredDevice?,
        val reset: SessionResetResult,
    ) : DeviceControlState
    data class Failed(
        val devices: List<RegisteredDevice>,
        val failure: ApiFailure,
    ) : DeviceControlState
}

@Singleton
class DataControlCoordinator {
    private val repository: ControlRepository
    private val sessionLifecycle: SessionLifecycleManager
    private val clock: Clock
    private val pollIntervalMillis: Long

    private val exportMutex = Mutex()
    private val deletionMutex = Mutex()
    private val deviceMutex = Mutex()

    private val _exportState = MutableStateFlow<ExportOperationState>(ExportOperationState.Idle)
    val exportState: StateFlow<ExportOperationState> = _exportState.asStateFlow()
    private var exportGeneration = 0L

    private val _deletionState =
        MutableStateFlow<DeletionOperationState>(DeletionOperationState.Idle)
    val deletionState: StateFlow<DeletionOperationState> = _deletionState.asStateFlow()

    private val _deviceState = MutableStateFlow<DeviceControlState>(DeviceControlState.Idle)
    val deviceState: StateFlow<DeviceControlState> = _deviceState.asStateFlow()

    @Inject
    constructor(
        repository: ControlRepository,
        sessionLifecycle: SessionLifecycleManager,
    ) : this(
        repository = repository,
        sessionLifecycle = sessionLifecycle,
        clock = Clock.systemUTC(),
        pollIntervalMillis = DEFAULT_POLL_INTERVAL_MILLIS,
    )

    internal constructor(
        repository: ControlRepository,
        sessionLifecycle: SessionLifecycleManager,
        clock: Clock,
        pollIntervalMillis: Long,
    ) {
        require(pollIntervalMillis >= 0)
        this.repository = repository
        this.sessionLifecycle = sessionLifecycle
        this.clock = clock
        this.pollIntervalMillis = pollIntervalMillis
    }

    suspend fun requestExport(request: ExportRequest): ExportOperationState {
        validate(request)
        val generation = exportMutex.withLock {
            if (
                _exportState.value is ExportOperationState.Requesting ||
                _exportState.value is ExportOperationState.Processing
            ) {
                return _exportState.value
            }
            ++exportGeneration
            _exportState.value = ExportOperationState.Requesting(request)
            exportGeneration
        }
        val created = repository.createExport(
            format = request.format,
            datasets = request.datasets,
            from = request.from,
            to = request.to,
        )
        if (!isCurrentExport(generation)) return _exportState.value
        return when (created) {
            is MutationResult.Failure -> setExportState(
                generation,
                ExportOperationState.Failed(
                    job = null,
                    failure = ControlOperationFailure.Api(created.failure),
                ),
            )
            is MutationResult.Success -> pollExport(created.value, generation)
        }
    }

    suspend fun resumeExport(exportId: String): ExportOperationState {
        require(exportId.isNotBlank())
        val generation = exportMutex.withLock {
            ++exportGeneration
            exportGeneration
        }
        return when (val status = repository.export(exportId).awaitResult()) {
            is MutationResult.Failure -> setExportState(
                generation,
                ExportOperationState.Failed(
                    job = null,
                    failure = ControlOperationFailure.Api(status.failure),
                ),
            )
            is MutationResult.Success -> pollExport(status.value, generation)
        }
    }

    suspend fun cancelExport(): ExportOperationState {
        val (job, generation) = exportMutex.withLock {
            val current = _exportState.value
            if (current is ExportOperationState.Requesting) {
                ++exportGeneration
                return ExportOperationState.Canceled(job = null)
                    .also { _exportState.value = it }
            }
            val job = current.exportJob() ?: return current
            ++exportGeneration
            job to exportGeneration
        }
        when (val result = repository.cancelExport(job.id)) {
            is MutationResult.Failure -> return setExportState(
                generation,
                ExportOperationState.Failed(
                    job = job,
                    failure = ControlOperationFailure.Api(result.failure),
                ),
            )
            is MutationResult.Success -> return setExportState(
                generation,
                ExportOperationState.Canceled(job),
            )
        }
    }

    suspend fun openExportDownload(range: String? = null): MutationResult<ExportDownload> {
        val ready = _exportState.value as? ExportOperationState.DownloadReady
            ?: return MutationResult.Failure(
                ApiFailure.InvalidResponse(IllegalStateException("Export is not download-ready")),
            )
        if (!ready.artifact.expiresAt.isAfter(clock.instant())) {
            _exportState.value = ExportOperationState.Expired(ready.job)
            return MutationResult.Failure(
                ApiFailure.InvalidResponse(IllegalStateException("Export artifact has expired")),
            )
        }
        return repository.downloadExport(ready.job.id, range)
    }

    suspend fun clearExportState() {
        exportMutex.withLock {
            if (_exportState.value !is ExportOperationState.Processing) {
                ++exportGeneration
                _exportState.value = ExportOperationState.Idle
            }
        }
    }

    suspend fun previewDeletion(scope: DeletionScope): DeletionOperationState =
        deletionMutex.withLock {
            _deletionState.value = DeletionOperationState.Previewing(scope)
            when (val result = repository.previewDeletion(scope)) {
                is MutationResult.Failure -> DeletionOperationState.Failed(
                    preview = null,
                    job = null,
                    failure = ControlOperationFailure.Api(result.failure),
                ).also { _deletionState.value = it }
                is MutationResult.Success -> {
                    val preview = result.value
                    if (!preview.expiresAt.isAfter(clock.instant())) {
                        DeletionOperationState.PreviewExpired(preview)
                    } else {
                        DeletionOperationState.AwaitingConfirmation(preview)
                    }.also { _deletionState.value = it }
                }
            }
        }

    suspend fun confirmDeletion(confirmation: String): DeletionOperationState =
        deletionMutex.withLock {
            val awaiting = _deletionState.value as? DeletionOperationState.AwaitingConfirmation
                ?: return@withLock _deletionState.value
            if (confirmation != REQUIRED_DELETION_CONFIRMATION) {
                return@withLock awaiting.copy(confirmationRejected = true)
                    .also { _deletionState.value = it }
            }
            val preview = awaiting.preview
            if (!preview.expiresAt.isAfter(clock.instant())) {
                return@withLock DeletionOperationState.PreviewExpired(preview)
                    .also { _deletionState.value = it }
            }

            _deletionState.value = DeletionOperationState.Submitting(preview)
            when (
                val result = repository.executeDeletion(
                    previewToken = preview.previewToken,
                    scope = preview.scope,
                )
            ) {
                is MutationResult.Failure -> DeletionOperationState.Failed(
                    preview = preview,
                    job = null,
                    failure = ControlOperationFailure.Api(result.failure),
                ).also { _deletionState.value = it }
                is MutationResult.Success -> pollDeletion(preview, result.value)
            }
        }

    suspend fun resumeDeletion(deletionId: String): DeletionOperationState =
        deletionMutex.withLock {
            require(deletionId.isNotBlank())
            when (val status = repository.deletion(deletionId).awaitResult()) {
                is MutationResult.Failure -> DeletionOperationState.Failed(
                    preview = null,
                    job = null,
                    failure = ControlOperationFailure.Api(status.failure),
                ).also { _deletionState.value = it }
                is MutationResult.Success -> pollDeletion(preview = null, initial = status.value)
            }
        }

    fun clearDeletionState() {
        if (_deletionState.value !is DeletionOperationState.Processing) {
            _deletionState.value = DeletionOperationState.Idle
        }
    }

    suspend fun refreshDevices(): DeviceControlState = deviceMutex.withLock {
        _deviceState.value = DeviceControlState.Loading
        when (val result = repository.devices().awaitResult()) {
            is MutationResult.Failure -> DeviceControlState.Failed(
                devices = emptyList(),
                failure = result.failure,
            ).also { _deviceState.value = it }
            is MutationResult.Success -> DeviceControlState.Ready(result.value)
                .also { _deviceState.value = it }
        }
    }

    suspend fun revokeDevice(device: RegisteredDevice): DeviceControlState =
        deviceMutex.withLock {
            val devices = _deviceState.value.devices()
            _deviceState.value = DeviceControlState.Revoking(devices, device)
            when (val result = repository.revokeDevice(device.id)) {
                is MutationResult.Failure -> DeviceControlState.Failed(devices, result.failure)
                    .also { _deviceState.value = it }
                is MutationResult.Success -> {
                    if (device.isCurrent) {
                        DeviceControlState.Disconnected(
                            device = device,
                            reset = SessionResetResult.NoActiveSession,
                        ).also { _deviceState.value = it }
                    } else {
                        DeviceControlState.Ready(
                            devices.map {
                                if (it.id == device.id) {
                                    it.copy(revokedAt = clock.instant())
                                } else {
                                    it
                                }
                            },
                        ).also { _deviceState.value = it }
                    }
                }
            }
        }

    suspend fun disconnect(): DeviceControlState = clearSession(SessionScopeExitReason.DISCONNECT)

    suspend fun changeServer(): DeviceControlState =
        clearSession(SessionScopeExitReason.CHANGE_SERVER)

    private suspend fun clearSession(reason: SessionScopeExitReason): DeviceControlState =
        deviceMutex.withLock {
            val reset = sessionLifecycle.clearCurrent(reason)
            DeviceControlState.Disconnected(device = null, reset = reset)
                .also { _deviceState.value = it }
        }

    private suspend fun pollExport(
        initial: ExportJob,
        generation: Long,
    ): ExportOperationState {
        var job = initial
        while (isCurrentExport(generation)) {
            val terminal = job.toOperationState(clock.instant())
            if (terminal !is ExportOperationState.Processing) {
                return setExportState(generation, terminal)
            }
            setExportState(generation, terminal)
            waitForPoll()
            if (!isCurrentExport(generation)) return _exportState.value
            when (val result = repository.export(job.id).awaitResult()) {
                is MutationResult.Failure -> {
                    return setExportState(
                        generation,
                        ExportOperationState.Failed(
                            job = job,
                            failure = ControlOperationFailure.Api(result.failure),
                        ),
                    )
                }
                is MutationResult.Success -> job = result.value
            }
        }
        return _exportState.value
    }

    private suspend fun isCurrentExport(generation: Long): Boolean =
        exportMutex.withLock { exportGeneration == generation }

    private suspend fun setExportState(
        generation: Long,
        state: ExportOperationState,
    ): ExportOperationState = exportMutex.withLock {
        if (exportGeneration == generation) {
            _exportState.value = state
            state
        } else {
            _exportState.value
        }
    }

    private suspend fun pollDeletion(
        preview: DeletionPreview?,
        initial: DeletionJob,
    ): DeletionOperationState {
        var job = initial
        while (true) {
            when (job.status) {
                DeletionJobStatus.COMPLETED -> {
                    val reset = if (job.scope == DeletionScope.Account) {
                        sessionLifecycle.clearCurrent(SessionScopeExitReason.ACCOUNT_DELETED)
                    } else {
                        null
                    }
                    return DeletionOperationState.Completed(job, reset)
                        .also { _deletionState.value = it }
                }
                DeletionJobStatus.FAILED -> {
                    return DeletionOperationState.Failed(
                        preview = preview,
                        job = job,
                        failure = ControlOperationFailure.Job(
                            job.error?.code,
                            job.error?.message,
                        ),
                    ).also { _deletionState.value = it }
                }
                DeletionJobStatus.QUEUED,
                DeletionJobStatus.DELETING,
                DeletionJobStatus.REBUILDING,
                -> {
                    _deletionState.value = DeletionOperationState.Processing(job)
                    waitForPoll()
                    when (val result = repository.deletion(job.id).awaitResult()) {
                        is MutationResult.Failure -> {
                            return DeletionOperationState.Failed(
                                preview = preview,
                                job = job,
                                failure = ControlOperationFailure.Api(result.failure),
                            ).also { _deletionState.value = it }
                        }
                        is MutationResult.Success -> job = result.value
                    }
                }
            }
        }
    }

    private suspend fun waitForPoll() {
        if (pollIntervalMillis > 0) delay(pollIntervalMillis)
    }

    private fun validate(request: ExportRequest) {
        require(request.datasets.isNotEmpty())
        require((request.from == null) == (request.to == null))
        require(request.from == null || requireNotNull(request.to).isAfter(request.from))
    }

    private companion object {
        const val REQUIRED_DELETION_CONFIRMATION = "DELETE"
        const val DEFAULT_POLL_INTERVAL_MILLIS = 1_000L
    }
}

private suspend fun <T> Flow<DataState<T>>.awaitResult(): MutationResult<T> =
    when (val state = first { it !is DataState.Loading }) {
        is DataState.Data -> MutationResult.Success(state.value)
        is DataState.Error -> MutationResult.Failure(state.failure)
        is DataState.Offline -> MutationResult.Failure(state.failure)
        DataState.Loading -> error("Loading state was filtered")
    }

private fun ExportJob.toOperationState(now: Instant): ExportOperationState = when (status) {
    JobStatus.QUEUED,
    JobStatus.RUNNING,
    -> if (artifact == null && error == null) {
        ExportOperationState.Processing(this)
    } else {
        ExportOperationState.Failed(this, ControlOperationFailure.InvalidJobState)
    }
    JobStatus.COMPLETED -> {
        val readyArtifact = artifact
        when {
            progressPercent != 100 || readyArtifact == null || error != null ->
                ExportOperationState.Failed(this, ControlOperationFailure.InvalidJobState)
            !readyArtifact.expiresAt.isAfter(now) -> ExportOperationState.Expired(this)
            else -> ExportOperationState.DownloadReady(this, readyArtifact)
        }
    }
    JobStatus.FAILED -> ExportOperationState.Failed(
        this,
        ControlOperationFailure.Job(error?.code, error?.message),
    )
    JobStatus.CANCELED -> ExportOperationState.Canceled(this)
}

private fun ExportOperationState.exportJob(): ExportJob? = when (this) {
    is ExportOperationState.Processing -> job
    is ExportOperationState.DownloadReady -> job
    is ExportOperationState.Expired -> job
    is ExportOperationState.Canceled -> job
    is ExportOperationState.Failed -> job
    ExportOperationState.Idle,
    is ExportOperationState.Requesting,
    -> null
}

private fun DeviceControlState.devices(): List<RegisteredDevice> = when (this) {
    is DeviceControlState.Ready -> devices
    is DeviceControlState.Revoking -> devices
    is DeviceControlState.Failed -> devices
    DeviceControlState.Idle,
    DeviceControlState.Loading,
    is DeviceControlState.Disconnected,
    -> emptyList()
}
