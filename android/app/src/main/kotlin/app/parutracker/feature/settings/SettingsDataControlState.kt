package app.parutracker.feature.settings

import java.time.Instant

data class SettingsDataControlState(
    val export: ExportUiState = ExportUiState.Unavailable,
    val deletion: DeletionUiState = DeletionUiState.Unavailable,
    val devices: DevicesUiState = DevicesUiState.Unavailable,
    val currentDeviceId: String? = null,
    val sessionCleared: Boolean = false,
)

sealed interface ExportUiState {
    data object Unavailable : ExportUiState
    data object Idle : ExportUiState
    data object Requesting : ExportUiState
    data class Processing(val progressPercent: Int) : ExportUiState
    data class DownloadReady(
        val filename: String,
        val contentType: String,
        val sizeBytes: Long,
        val expiresAt: Instant,
    ) : ExportUiState
    data class Downloading(val filename: String) : ExportUiState
    data class Saved(val filename: String) : ExportUiState
    data object Expired : ExportUiState
    data object Canceled : ExportUiState
    data class Failed(val message: String) : ExportUiState
}

data class DeletionCountsUi(
    val rawSamples: Long,
    val tracks: Long,
    val trackSegments: Long,
    val visits: Long,
    val places: Long,
    val activityCorrections: Long,
)

data class DeletionPreviewUi(
    val scopeLabel: String,
    val counts: DeletionCountsUi,
    val rebuildRequired: Boolean,
    val expiresAt: Instant,
    val warnings: List<String>,
)

sealed interface DeletionUiState {
    data object Unavailable : DeletionUiState
    data object Idle : DeletionUiState
    data object Previewing : DeletionUiState
    data class AwaitingConfirmation(
        val preview: DeletionPreviewUi,
        val confirmationRejected: Boolean = false,
    ) : DeletionUiState
    data class Processing(
        val phase: String,
        val progressPercent: Int,
        val deletedCounts: DeletionCountsUi,
    ) : DeletionUiState
    data class Completed(val deletedCounts: DeletionCountsUi) : DeletionUiState
    data object PreviewExpired : DeletionUiState
    data class Failed(val message: String) : DeletionUiState
}

data class DeviceUi(
    val id: String,
    val name: String,
    val appVersion: String,
    val lastSeenAt: Instant?,
    val isCurrent: Boolean,
    val revoked: Boolean,
)

sealed interface DevicesUiState {
    data object Unavailable : DevicesUiState
    data object Idle : DevicesUiState
    data object Loading : DevicesUiState
    data class Ready(
        val devices: List<DeviceUi>,
        val revokingDeviceId: String? = null,
    ) : DevicesUiState
    data object Disconnected : DevicesUiState
    data class Failed(val message: String) : DevicesUiState
}

enum class DeletionSelection {
    DATE_RANGE,
    THIS_DEVICE,
    ALL_LOCATION_DATA,
    ACCOUNT,
}
