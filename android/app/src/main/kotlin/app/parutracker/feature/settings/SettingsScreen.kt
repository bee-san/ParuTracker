package app.parutracker.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.parutracker.core.designsystem.SectionHeading
import app.parutracker.core.network.model.DeletionScope
import app.parutracker.core.network.model.ExportDataset
import app.parutracker.core.network.model.ExportFormat
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeParseException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    contentPadding: PaddingValues,
    trackingEnabled: Boolean,
    sharingEnabled: Boolean,
    sharingAvailable: Boolean,
    sharingUpdatePending: Boolean,
    onTrackingChanged: (Boolean) -> Unit,
    onSharingChanged: (Boolean) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onResetEnrollment: () -> Unit,
    sessionViewModel: SettingsSessionViewModel = hiltViewModel(),
    dataControlViewModel: SettingsDataControlViewModel = hiltViewModel(),
) {
    val sessionReset by sessionViewModel.state.collectAsStateWithLifecycle()
    val dataControl by dataControlViewModel.state.collectAsStateWithLifecycle()
    val exportDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        uri?.let(dataControlViewModel::downloadExport)
    }
    var showExport by rememberSaveable { mutableStateOf(false) }
    var showDeletion by rememberSaveable { mutableStateOf(false) }
    var showDevices by rememberSaveable { mutableStateOf(false) }
    var resetConfirmation by rememberSaveable { mutableStateOf<SessionResetAction?>(null) }
    var revokeConfirmation by remember { mutableStateOf<DeviceUi?>(null) }

    LaunchedEffect(sessionReset) {
        if (sessionReset is SessionResetUiState.Completed) {
            sessionViewModel.consumeCompletion()
            onResetEnrollment()
        }
    }
    LaunchedEffect(dataControl.sessionCleared) {
        if (dataControl.sessionCleared) onResetEnrollment()
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp,
            top = contentPadding.calculateTopPadding() + 16.dp,
            end = 20.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            SectionHeading(
                title = "Recording and sharing",
                supportingText = "These controls are independent.",
            )
        }
        item {
            RecordingSharingControls(
                trackingEnabled = trackingEnabled,
                sharingEnabled = sharingEnabled,
                sharingAvailable = sharingAvailable,
                sharingUpdatePending = sharingUpdatePending,
                onTrackingChanged = onTrackingChanged,
                onSharingChanged = onSharingChanged,
            )
        }
        item {
            SectionHeading(
                title = "Server",
                supportingText = "Device enrollment and connectivity",
                modifier = Modifier.padding(top = 18.dp),
            )
        }
        item {
            ActionRow(
                title = "Diagnostics",
                detail = "Permissions, provider, queue, and sync",
                icon = Icons.Rounded.HealthAndSafety,
                onClick = onOpenDiagnostics,
            )
            HorizontalDivider()
            ActionRow(
                title = "Manage devices",
                detail = dataControl.devices.summary(),
                icon = Icons.Rounded.Devices,
                enabled = dataControl.devices !is DevicesUiState.Unavailable,
                onClick = {
                    showDevices = true
                    dataControlViewModel.refreshDevices()
                },
            )
            HorizontalDivider()
            ActionRow(
                title = "Disconnect this device",
                detail = "Remove this server enrollment",
                icon = Icons.Rounded.LinkOff,
                enabled = sessionReset !is SessionResetUiState.Running,
                onClick = { resetConfirmation = SessionResetAction.DISCONNECT },
            )
            HorizontalDivider()
            ActionRow(
                title = "Change server",
                detail = "Disconnect, then enroll with another server",
                icon = Icons.AutoMirrored.Rounded.ArrowForward,
                enabled = sessionReset !is SessionResetUiState.Running,
                onClick = { resetConfirmation = SessionResetAction.CHANGE_SERVER },
            )
        }
        item {
            SectionHeading(
                title = "Your data",
                supportingText = "Exports expire; deletions are irreversible.",
                modifier = Modifier.padding(top = 18.dp),
            )
        }
        item {
            ActionRow(
                title = "Export location data",
                detail = dataControl.export.summary(),
                icon = Icons.Rounded.CloudDownload,
                enabled = dataControl.export !is ExportUiState.Unavailable,
                onClick = { showExport = true },
            )
            HorizontalDivider()
            ActionRow(
                title = "Delete location data",
                detail = dataControl.deletion.summary(),
                icon = Icons.Rounded.DeleteForever,
                enabled = dataControl.deletion !is DeletionUiState.Unavailable,
                destructive = true,
                onClick = { showDeletion = true },
            )
        }
    }

    if (showExport) {
        ExportDialog(
            state = dataControl.export,
            onDismiss = { showExport = false },
            onRequest = dataControlViewModel::requestExport,
            onCancel = dataControlViewModel::cancelExport,
            onDownload = {
                val ready = dataControl.export as? ExportUiState.DownloadReady
                if (ready != null) exportDocumentLauncher.launch(ready.filename)
            },
        )
    }
    if (showDeletion) {
        DeletionDialog(
            state = dataControl.deletion,
            currentDeviceId = dataControl.currentDeviceId,
            onDismiss = { showDeletion = false },
            onPreview = dataControlViewModel::previewDeletion,
            onConfirm = dataControlViewModel::confirmDeletion,
            onClear = dataControlViewModel::clearDeletion,
        )
    }
    if (showDevices) {
        DevicesDialog(
            state = dataControl.devices,
            onDismiss = { showDevices = false },
            onRefresh = dataControlViewModel::refreshDevices,
            onRevoke = { revokeConfirmation = it },
        )
    }
    resetConfirmation?.let { action ->
        AlertDialog(
            onDismissRequest = { resetConfirmation = null },
            title = {
                Text(
                    if (action == SessionResetAction.CHANGE_SERVER) {
                        "Change server?"
                    } else {
                        "Disconnect device?"
                    },
                )
            },
            text = {
                Text("Tracking and uploads stop, and this server's local session and cached data are cleared.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        resetConfirmation = null
                        sessionViewModel.reset(action)
                    },
                ) {
                    Text(
                        if (action == SessionResetAction.CHANGE_SERVER) {
                            "Disconnect and continue"
                        } else {
                            "Disconnect"
                        },
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { resetConfirmation = null }) { Text("Cancel") }
            },
        )
    }
    revokeConfirmation?.let { device ->
        AlertDialog(
            onDismissRequest = { revokeConfirmation = null },
            title = { Text("Revoke ${device.name}?") },
            text = {
                Text(
                    if (device.isCurrent) {
                        "This device will disconnect immediately and stop uploading."
                    } else {
                        "This device will no longer be able to read or upload data."
                    },
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        revokeConfirmation = null
                        dataControlViewModel.revokeDevice(device.id)
                    },
                ) { Text("Revoke") }
            },
            dismissButton = {
                TextButton(onClick = { revokeConfirmation = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun ExportDialog(
    state: ExportUiState,
    onDismiss: () -> Unit,
    onRequest: (ExportFormat, Set<ExportDataset>) -> Unit,
    onCancel: () -> Unit,
    onDownload: () -> Unit,
) {
    var format by rememberSaveable { mutableStateOf(ExportFormat.GEOJSON) }
    var datasets by remember {
        mutableStateOf(
            setOf(
                ExportDataset.RAW_SAMPLES,
                ExportDataset.TRACKS,
                ExportDataset.VISITS,
                ExportDataset.PLACES,
                ExportDataset.CORRECTIONS,
            ),
        )
    }
    val active = state is ExportUiState.Requesting ||
        state is ExportUiState.Processing ||
        state is ExportUiState.Downloading
    AlertDialog(
        onDismissRequest = { if (!active) onDismiss() },
        title = { Text("Export location data") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Format", fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExportFormat.entries.forEach { option ->
                        FilterChip(
                            selected = format == option,
                            onClick = { format = option },
                            label = { Text(option.displayName()) },
                            enabled = !active,
                        )
                    }
                }
                Text("Include", fontWeight = FontWeight.Medium)
                ExportDataset.entries.forEach { dataset ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !active) {
                                datasets = datasets.toggle(dataset)
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = dataset in datasets,
                            onCheckedChange = {
                                datasets = datasets.toggle(dataset)
                            },
                            enabled = !active,
                        )
                        Text(dataset.displayName())
                    }
                }
                ExportStatus(state)
            }
        },
        confirmButton = {
            when (state) {
                is ExportUiState.DownloadReady -> Button(onClick = onDownload) {
                    Icon(Icons.Rounded.Download, contentDescription = null)
                    Text("Download", modifier = Modifier.padding(start = 8.dp))
                }
                is ExportUiState.Requesting,
                is ExportUiState.Processing,
                -> TextButton(onClick = onCancel) {
                    Icon(Icons.Rounded.Cancel, contentDescription = null)
                    Text("Cancel", modifier = Modifier.padding(start = 8.dp))
                }
                is ExportUiState.Downloading -> Unit
                is ExportUiState.Saved -> Button(onClick = onDismiss) { Text("Done") }
                else -> Button(
                    onClick = { onRequest(format, datasets) },
                    enabled = datasets.isNotEmpty() && state !is ExportUiState.Unavailable,
                ) { Text("Request export") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !active) { Text("Close") }
        },
    )
}

@Composable
private fun ExportStatus(state: ExportUiState) {
    when (state) {
        ExportUiState.Idle,
        ExportUiState.Unavailable,
        -> Unit
        ExportUiState.Requesting -> ProgressStatus("Requesting export", null)
        is ExportUiState.Processing ->
            ProgressStatus("Preparing export", state.progressPercent)
        is ExportUiState.DownloadReady -> Text(
            "${state.filename} (${state.sizeBytes.formatBytes()})",
            color = MaterialTheme.colorScheme.primary,
        )
        is ExportUiState.Downloading -> ProgressStatus("Saving ${state.filename}", null)
        is ExportUiState.Saved -> Text(
            "${state.filename} saved",
            color = MaterialTheme.colorScheme.primary,
        )
        ExportUiState.Expired -> ErrorText("The export has expired. Request a new one.")
        ExportUiState.Canceled -> Text("Export canceled")
        is ExportUiState.Failed -> ErrorText(state.message)
    }
}

@Composable
internal fun DeletionDialog(
    state: DeletionUiState,
    currentDeviceId: String?,
    onDismiss: () -> Unit,
    onPreview: (DeletionScope) -> Unit,
    onConfirm: (String) -> Unit,
    onClear: () -> Unit,
) {
    var selection by rememberSaveable { mutableStateOf(DeletionSelection.DATE_RANGE) }
    var fromDate by rememberSaveable { mutableStateOf(LocalDate.now().minusDays(30).toString()) }
    var throughDate by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var dateError by rememberSaveable { mutableStateOf(false) }
    var confirmation by rememberSaveable(state is DeletionUiState.AwaitingConfirmation) {
        mutableStateOf("")
    }
    val active = state is DeletionUiState.Previewing || state is DeletionUiState.Processing

    AlertDialog(
        onDismissRequest = { if (!active) onDismiss() },
        title = { Text("Delete location data") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state !is DeletionUiState.AwaitingConfirmation &&
                    state !is DeletionUiState.Processing
                ) {
                    DeletionSelection.entries.forEach { option ->
                        FilterChip(
                            selected = selection == option,
                            onClick = { selection = option },
                            label = { Text(option.displayName()) },
                            enabled = option != DeletionSelection.THIS_DEVICE ||
                                currentDeviceId != null,
                        )
                    }
                    if (selection == DeletionSelection.DATE_RANGE) {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedTextField(
                                value = fromDate,
                                onValueChange = {
                                    fromDate = it
                                    dateError = false
                                },
                                modifier = Modifier.weight(1f),
                                label = { Text("From") },
                                singleLine = true,
                                isError = dateError,
                            )
                            OutlinedTextField(
                                value = throughDate,
                                onValueChange = {
                                    throughDate = it
                                    dateError = false
                                },
                                modifier = Modifier.weight(1f),
                                label = { Text("Through") },
                                singleLine = true,
                                isError = dateError,
                            )
                        }
                    }
                }
                when (state) {
                    is DeletionUiState.AwaitingConfirmation -> {
                        DeletionPreview(state.preview)
                        OutlinedTextField(
                            value = confirmation,
                            onValueChange = { confirmation = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Type DELETE to confirm") },
                            singleLine = true,
                            isError = state.confirmationRejected,
                        )
                    }
                    DeletionUiState.Previewing -> ProgressStatus("Preparing preview", null)
                    is DeletionUiState.Processing ->
                        ProgressStatus(state.phase, state.progressPercent)
                    is DeletionUiState.Completed -> Text(
                        "Deletion complete: ${state.deletedCounts.rawSamples} raw samples removed.",
                        color = MaterialTheme.colorScheme.primary,
                    )
                    DeletionUiState.PreviewExpired ->
                        ErrorText("The preview expired. Create a new preview.")
                    is DeletionUiState.Failed -> ErrorText(state.message)
                    DeletionUiState.Idle,
                    DeletionUiState.Unavailable,
                    -> Unit
                }
            }
        },
        confirmButton = {
            when (state) {
                is DeletionUiState.AwaitingConfirmation -> Button(
                    onClick = { onConfirm(confirmation) },
                    enabled = confirmation == "DELETE",
                ) { Text("Delete permanently") }
                is DeletionUiState.Processing,
                DeletionUiState.Previewing,
                -> Unit
                is DeletionUiState.Completed -> Button(
                    onClick = {
                        onClear()
                        onDismiss()
                    },
                ) { Text("Done") }
                else -> Button(
                    onClick = {
                        val scope = deletionScope(
                            selection = selection,
                            fromDate = fromDate,
                            throughDate = throughDate,
                            currentDeviceId = currentDeviceId,
                        )
                        if (scope == null) {
                            dateError = true
                        } else {
                            onPreview(scope)
                        }
                    },
                    enabled = state !is DeletionUiState.Unavailable,
                ) { Text("Preview deletion") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !active) { Text("Close") }
        },
    )
}

@Composable
private fun DeletionPreview(preview: DeletionPreviewUi) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(preview.scopeLabel, fontWeight = FontWeight.SemiBold)
        Text("${preview.counts.rawSamples} raw samples")
        Text("${preview.counts.tracks} tracks and ${preview.counts.visits} visits")
        Text("${preview.counts.places} places")
        if (preview.rebuildRequired) Text("Affected derived data will be rebuilt.")
        preview.warnings.forEach { ErrorText(it) }
        Text(
            "Server backups are not modified.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DevicesDialog(
    state: DevicesUiState,
    onDismiss: () -> Unit,
    onRefresh: () -> Unit,
    onRevoke: (DeviceUi) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Devices") },
        text = {
            when (state) {
                DevicesUiState.Idle -> Text("Load enrolled devices to manage access.")
                DevicesUiState.Loading -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) { CircularProgressIndicator() }
                is DevicesUiState.Ready -> LazyColumn {
                    items(state.devices, key = DeviceUi::id) { device ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (device.isCurrent) "${device.name} (this device)" else device.name,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    "App ${device.appVersion}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!device.revoked) {
                                if (state.revokingDeviceId == device.id) {
                                    CircularProgressIndicator()
                                } else {
                                    TextButton(onClick = { onRevoke(device) }) {
                                        Text("Revoke")
                                    }
                                }
                            } else {
                                Text("Revoked", color = MaterialTheme.colorScheme.error)
                            }
                        }
                        HorizontalDivider()
                    }
                }
                is DevicesUiState.Failed -> ErrorText(state.message)
                DevicesUiState.Disconnected -> Text("This device is disconnected.")
                DevicesUiState.Unavailable -> Text("Device management is unavailable.")
            }
        },
        confirmButton = {
            TextButton(onClick = onRefresh, enabled = state !is DevicesUiState.Loading) {
                Text("Refresh")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun ProgressStatus(label: String, progressPercent: Int?) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label)
        if (progressPercent == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(
                progress = { progressPercent.coerceIn(0, 100) / 100f },
                modifier = Modifier.fillMaxWidth(),
            )
            Text("$progressPercent%")
        }
    }
}

@Composable
private fun ErrorText(message: String) {
    Text(message, color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun RecordingSharingControls(
    trackingEnabled: Boolean,
    sharingEnabled: Boolean,
    sharingAvailable: Boolean,
    sharingUpdatePending: Boolean,
    onTrackingChanged: (Boolean) -> Unit,
    onSharingChanged: (Boolean) -> Unit,
) {
    ToggleRow(
        title = "Record location",
        detail = if (trackingEnabled) "Enabled on this device" else "Paused on this device",
        checked = trackingEnabled,
        onCheckedChange = onTrackingChanged,
    )
    HorizontalDivider()
    ToggleRow(
        title = "Share with circle",
        detail = when {
            !sharingAvailable -> "Join a circle to share location"
            sharingUpdatePending -> "Updating sharing"
            sharingEnabled -> "New locations are visible"
            else -> "New locations are private"
        },
        checked = sharingEnabled,
        onCheckedChange = onSharingChanged,
        enabled = sharingAvailable && !sharingUpdatePending,
    )
}

@Composable
private fun ToggleRow(
    title: String,
    detail: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            modifier = Modifier.semantics {
                contentDescription = title
                stateDescription = if (checked) "On" else "Off"
            },
        )
    }
}

@Composable
private fun ActionRow(
    title: String,
    detail: String,
    icon: ImageVector,
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = when {
                !enabled -> MaterialTheme.colorScheme.outline
                destructive -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.primary
            },
        )
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.outline
                },
            )
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun deletionScope(
    selection: DeletionSelection,
    fromDate: String,
    throughDate: String,
    currentDeviceId: String?,
): DeletionScope? = when (selection) {
    DeletionSelection.DATE_RANGE -> try {
        val zone = ZoneId.systemDefault()
        val from = LocalDate.parse(fromDate).atStartOfDay(zone).toInstant()
        val to = LocalDate.parse(throughDate).plusDays(1).atStartOfDay(zone).toInstant()
        DeletionScope.Range(from, to).takeIf { to.isAfter(from) }
    } catch (_: DateTimeParseException) {
        null
    }
    DeletionSelection.THIS_DEVICE -> currentDeviceId?.let(DeletionScope::Device)
    DeletionSelection.ALL_LOCATION_DATA -> DeletionScope.AllLocationData
    DeletionSelection.ACCOUNT -> DeletionScope.Account
}

private fun Set<ExportDataset>.toggle(dataset: ExportDataset): Set<ExportDataset> =
    if (dataset in this) this - dataset else this + dataset

private fun ExportFormat.displayName(): String = when (this) {
    ExportFormat.GEOJSON -> "GeoJSON"
    ExportFormat.GPX -> "GPX"
    ExportFormat.JSON -> "JSON"
}

private fun ExportDataset.displayName(): String = when (this) {
    ExportDataset.RAW_SAMPLES -> "Raw samples"
    ExportDataset.TRACKS -> "Tracks"
    ExportDataset.VISITS -> "Visits"
    ExportDataset.PLACES -> "Places"
    ExportDataset.CORRECTIONS -> "Corrections"
}

private fun DeletionSelection.displayName(): String = when (this) {
    DeletionSelection.DATE_RANGE -> "Date range"
    DeletionSelection.THIS_DEVICE -> "This device"
    DeletionSelection.ALL_LOCATION_DATA -> "All location data"
    DeletionSelection.ACCOUNT -> "Account"
}

private fun ExportUiState.summary(): String = when (this) {
    ExportUiState.Unavailable -> "Unavailable"
    ExportUiState.Idle -> "GeoJSON, GPX, or JSON"
    ExportUiState.Requesting -> "Requesting export"
    is ExportUiState.Processing -> "Preparing: $progressPercent%"
    is ExportUiState.DownloadReady -> "Ready to download: $filename"
    is ExportUiState.Downloading -> "Saving $filename"
    is ExportUiState.Saved -> "$filename saved"
    ExportUiState.Expired -> "Export expired"
    ExportUiState.Canceled -> "Export canceled"
    is ExportUiState.Failed -> message
}

private fun DeletionUiState.summary(): String = when (this) {
    DeletionUiState.Unavailable -> "Unavailable"
    DeletionUiState.Idle -> "Preview a range before deletion"
    DeletionUiState.Previewing -> "Preparing preview"
    is DeletionUiState.AwaitingConfirmation -> "Awaiting confirmation"
    is DeletionUiState.Processing -> "$phase: $progressPercent%"
    is DeletionUiState.Completed -> "Deletion complete"
    DeletionUiState.PreviewExpired -> "Preview expired"
    is DeletionUiState.Failed -> message
}

private fun DevicesUiState.summary(): String = when (this) {
    DevicesUiState.Unavailable -> "Unavailable"
    DevicesUiState.Idle -> "Review and revoke enrolled devices"
    DevicesUiState.Loading -> "Loading devices"
    is DevicesUiState.Ready -> "${devices.size} enrolled"
    DevicesUiState.Disconnected -> "This device is disconnected"
    is DevicesUiState.Failed -> message
}

private fun Long.formatBytes(): String = when {
    this >= 1_048_576 -> "%.1f MB".format(this / 1_048_576.0)
    this >= 1_024 -> "%.1f KB".format(this / 1_024.0)
    else -> "$this B"
}
