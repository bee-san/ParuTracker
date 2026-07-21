package app.parutracker.feature.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parutracker.core.network.ApiFailure
import app.parutracker.core.network.MutationResult
import app.parutracker.core.network.model.DeletionCounts
import app.parutracker.core.network.model.DeletionJobStatus
import app.parutracker.core.network.model.DeletionScope
import app.parutracker.core.network.model.ExportDataset
import app.parutracker.core.network.model.ExportFormat
import app.parutracker.data.control.ControlOperationFailure
import app.parutracker.data.control.DataControlCoordinator
import app.parutracker.data.control.DeletionOperationState
import app.parutracker.data.control.DeviceControlState
import app.parutracker.data.control.ExportOperationState
import app.parutracker.data.control.ExportRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class SettingsDataControlViewModel @Inject constructor(
    private val coordinator: DataControlCoordinator,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val downloadOverlay = MutableStateFlow<ExportUiState?>(null)
    private var exportOperation: Job? = null
    private var deletionOperation: Job? = null

    val state: StateFlow<SettingsDataControlState> = combine(
        coordinator.exportState,
        coordinator.deletionState,
        coordinator.deviceState,
        downloadOverlay,
    ) { export, deletion, devices, overlay ->
        val mappedDevices = devices.toUiState()
        SettingsDataControlState(
            export = overlay ?: export.toUiState(),
            deletion = deletion.toUiState(),
            devices = mappedDevices,
            currentDeviceId = (mappedDevices as? DevicesUiState.Ready)
                ?.devices
                ?.firstOrNull(DeviceUi::isCurrent)
                ?.id,
            sessionCleared = devices is DeviceControlState.Disconnected ||
                deletion is DeletionOperationState.Completed &&
                deletion.sessionReset != null,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = SettingsDataControlState(
            export = coordinator.exportState.value.toUiState(),
            deletion = coordinator.deletionState.value.toUiState(),
            devices = coordinator.deviceState.value.toUiState(),
        ),
    )

    init {
        (coordinator.exportState.value as? ExportOperationState.Processing)?.let { processing ->
            exportOperation = viewModelScope.launch {
                coordinator.resumeExport(processing.job.id)
            }
        }
        (coordinator.deletionState.value as? DeletionOperationState.Processing)?.let { processing ->
            deletionOperation = viewModelScope.launch {
                coordinator.resumeDeletion(processing.job.id)
            }
        }
    }

    fun requestExport(format: ExportFormat, datasets: Set<ExportDataset>) {
        downloadOverlay.value = null
        exportOperation?.cancel()
        exportOperation = viewModelScope.launch {
            coordinator.requestExport(ExportRequest(format = format, datasets = datasets))
        }
    }

    fun cancelExport() {
        viewModelScope.launch {
            coordinator.cancelExport()
            exportOperation?.cancel()
        }
    }

    fun downloadExport(uri: Uri) {
        val ready = coordinator.exportState.value as? ExportOperationState.DownloadReady ?: return
        if (downloadOverlay.value is ExportUiState.Downloading) return
        downloadOverlay.value = ExportUiState.Downloading(ready.artifact.filename)
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                saveExport(uri, ready)
            }
            downloadOverlay.value = if (saved) {
                ExportUiState.Saved(ready.artifact.filename)
            } else {
                ExportUiState.Failed("The export could not be saved.")
            }
        }
    }

    fun previewDeletion(scope: DeletionScope) {
        deletionOperation?.cancel()
        deletionOperation = viewModelScope.launch {
            coordinator.previewDeletion(scope)
        }
    }

    fun confirmDeletion(confirmation: String) {
        deletionOperation?.cancel()
        deletionOperation = viewModelScope.launch {
            coordinator.confirmDeletion(confirmation)
        }
    }

    fun clearDeletion() {
        coordinator.clearDeletionState()
    }

    fun refreshDevices() {
        viewModelScope.launch { coordinator.refreshDevices() }
    }

    fun revokeDevice(deviceId: String) {
        val ready = coordinator.deviceState.value as? DeviceControlState.Ready ?: return
        val device = ready.devices.firstOrNull { it.id == deviceId } ?: return
        viewModelScope.launch { coordinator.revokeDevice(device) }
    }

    private suspend fun saveExport(
        uri: Uri,
        ready: ExportOperationState.DownloadReady,
    ): Boolean {
        val result = coordinator.openExportDownload()
        if (result !is MutationResult.Success) {
            deletePartial(uri)
            return false
        }
        return try {
            result.value.use { download ->
                check(download.status == 200)
                check(download.contentType == ready.artifact.contentType)
                val digest = MessageDigest.getInstance("SHA-256")
                var written = 0L
                val output = checkNotNull(context.contentResolver.openOutputStream(uri, "w"))
                output.use { target ->
                    download.body.byteStream().use { source ->
                        val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                        while (true) {
                            val count = source.read(buffer)
                            if (count < 0) break
                            target.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            written += count
                        }
                    }
                    target.flush()
                }
                check(written == ready.artifact.sizeBytes)
                check(digest.digest().toHex() == ready.artifact.sha256)
            }
            true
        } catch (error: Throwable) {
            deletePartial(uri)
            if (error is CancellationException) throw error
            false
        }
    }

    private fun deletePartial(uri: Uri) {
        runCatching { context.contentResolver.delete(uri, null, null) }
    }

    private companion object {
        const val DOWNLOAD_BUFFER_BYTES = 32 * 1024
    }
}

private fun ExportOperationState.toUiState(): ExportUiState = when (this) {
    ExportOperationState.Idle -> ExportUiState.Idle
    is ExportOperationState.Requesting -> ExportUiState.Requesting
    is ExportOperationState.Processing -> ExportUiState.Processing(job.progressPercent)
    is ExportOperationState.DownloadReady -> ExportUiState.DownloadReady(
        filename = artifact.filename,
        contentType = artifact.contentType,
        sizeBytes = artifact.sizeBytes,
        expiresAt = artifact.expiresAt,
    )
    is ExportOperationState.Expired -> ExportUiState.Expired
    is ExportOperationState.Canceled -> ExportUiState.Canceled
    is ExportOperationState.Failed -> ExportUiState.Failed(failure.displayMessage())
}

private fun DeletionOperationState.toUiState(): DeletionUiState = when (this) {
    DeletionOperationState.Idle -> DeletionUiState.Idle
    is DeletionOperationState.Previewing -> DeletionUiState.Previewing
    is DeletionOperationState.AwaitingConfirmation -> DeletionUiState.AwaitingConfirmation(
        preview = DeletionPreviewUi(
            scopeLabel = preview.scope.displayName(),
            counts = preview.counts.toUi(),
            rebuildRequired = preview.rebuildRequired,
            expiresAt = preview.expiresAt,
            warnings = preview.warnings,
        ),
        confirmationRejected = confirmationRejected,
    )
    is DeletionOperationState.Submitting -> DeletionUiState.Processing(
        phase = "Starting deletion",
        progressPercent = 0,
        deletedCounts = EMPTY_DELETION_COUNTS,
    )
    is DeletionOperationState.Processing -> DeletionUiState.Processing(
        phase = job.status.displayName(),
        progressPercent = job.progressPercent,
        deletedCounts = job.deletedCounts.toUi(),
    )
    is DeletionOperationState.Completed -> DeletionUiState.Completed(job.deletedCounts.toUi())
    is DeletionOperationState.PreviewExpired -> DeletionUiState.PreviewExpired
    is DeletionOperationState.Failed -> DeletionUiState.Failed(failure.displayMessage())
}

private fun DeviceControlState.toUiState(): DevicesUiState = when (this) {
    DeviceControlState.Idle -> DevicesUiState.Idle
    DeviceControlState.Loading -> DevicesUiState.Loading
    is DeviceControlState.Ready -> DevicesUiState.Ready(
        devices = devices.map {
            DeviceUi(
                id = it.id,
                name = it.name,
                appVersion = it.appVersion,
                lastSeenAt = it.lastSeenAt,
                isCurrent = it.isCurrent,
                revoked = it.revokedAt != null,
            )
        },
    )
    is DeviceControlState.Revoking -> DevicesUiState.Ready(
        devices = devices.map {
            DeviceUi(
                id = it.id,
                name = it.name,
                appVersion = it.appVersion,
                lastSeenAt = it.lastSeenAt,
                isCurrent = it.isCurrent,
                revoked = it.revokedAt != null,
            )
        },
        revokingDeviceId = device.id,
    )
    is DeviceControlState.Disconnected -> DevicesUiState.Disconnected
    is DeviceControlState.Failed -> DevicesUiState.Failed(failure.displayMessage())
}

private fun ControlOperationFailure.displayMessage(): String = when (this) {
    is ControlOperationFailure.Api -> failure.displayMessage()
    is ControlOperationFailure.Job -> message ?: "The server operation failed."
    ControlOperationFailure.InvalidJobState -> "The server returned an invalid job state."
}

private fun ApiFailure.displayMessage(): String = when (this) {
    ApiFailure.NoActiveSession,
    ApiFailure.MissingScopedToken,
    ApiFailure.SessionAuthenticationFailed,
    -> "This device is not connected to the server."
    is ApiFailure.Connection -> "The server is unreachable."
    is ApiFailure.Http -> problem?.detail ?: "The server rejected the request (HTTP $status)."
    is ApiFailure.InvalidResponse -> "The server returned an invalid response."
}

private fun DeletionScope.displayName(): String = when (this) {
    is DeletionScope.Range -> "Location data from $from through $to"
    is DeletionScope.Device -> "All location data from this device"
    DeletionScope.AllLocationData -> "All location data"
    DeletionScope.Account -> "The account and all location data"
}

private fun DeletionJobStatus.displayName(): String = when (this) {
    DeletionJobStatus.QUEUED -> "Queued"
    DeletionJobStatus.DELETING -> "Deleting"
    DeletionJobStatus.REBUILDING -> "Rebuilding derived data"
    DeletionJobStatus.COMPLETED -> "Completed"
    DeletionJobStatus.FAILED -> "Failed"
}

private fun DeletionCounts.toUi(): DeletionCountsUi = DeletionCountsUi(
    rawSamples = rawSamples,
    tracks = tracks,
    trackSegments = trackSegments,
    visits = visits,
    places = places,
    activityCorrections = activityCorrections,
)

private fun ByteArray.toHex(): String =
    joinToString(separator = "") { "%02x".format(it.toInt() and 0xff) }

private val EMPTY_DELETION_COUNTS = DeletionCountsUi(
    rawSamples = 0,
    tracks = 0,
    trackSegments = 0,
    visits = 0,
    places = 0,
    activityCorrections = 0,
)
