package app.parutracker.feature.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.parutracker.core.designsystem.SectionHeading
import app.parutracker.service.LastLocationFix
import app.parutracker.service.TrackingServiceStatus
import app.parutracker.ui.MainUiState
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    contentPadding: PaddingValues,
    state: MainUiState,
    onBack: () -> Unit,
    viewModel: DiagnosticsViewModel = hiltViewModel(),
) {
    val diagnostics by viewModel.state.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Diagnostics") },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                }
            },
            actions = {
                IconButton(onClick = viewModel::refresh) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh diagnostics")
                }
            },
        )
        LazyColumn(
            contentPadding = PaddingValues(
                start = 20.dp,
                top = 12.dp,
                end = 20.dp,
                bottom = contentPadding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                SectionHeading(title = "Capture", supportingText = "Current device state")
                DiagnosticRow("Foreground service", diagnostics.serviceStatus.displayName())
                HorizontalDivider()
                DiagnosticRow(
                    "Location provider",
                    "${diagnostics.providerName}\n${diagnostics.providerState.displayName()}",
                )
                HorizontalDivider()
                DiagnosticRow("Last fix", diagnostics.lastFix.displayName())
                HorizontalDivider()
                DiagnosticRow(
                    "Battery optimization",
                    diagnostics.batteryOptimization.displayName(),
                )
            }
            item {
                SectionHeading(
                    title = "Permissions",
                    modifier = Modifier.padding(top = 18.dp),
                )
                DiagnosticRow(
                    "Foreground location",
                    diagnostics.permissions.foregroundLocation.displayName(),
                )
                HorizontalDivider()
                DiagnosticRow(
                    "Background location",
                    diagnostics.permissions.backgroundLocation.displayName(),
                )
                HorizontalDivider()
                DiagnosticRow(
                    "Notifications",
                    diagnostics.permissions.notifications.displayName(),
                )
                HorizontalDivider()
                DiagnosticRow(
                    "Activity recognition",
                    if (state.permissions.config.activityRecognitionAvailable) {
                        diagnostics.permissions.activityRecognition.displayName()
                    } else {
                        "Not available in OSS"
                    },
                )
            }
            item {
                SectionHeading(
                    title = "Queue and sync",
                    modifier = Modifier.padding(top = 18.dp),
                )
                DiagnosticRow(
                    "Pending queue",
                    diagnostics.pendingQueue?.toString() ?: "Checking",
                )
                HorizontalDivider()
                DiagnosticRow("Sync", diagnostics.syncState.displayName())
                HorizontalDivider()
                DiagnosticRow(
                    "Last successful sync",
                    diagnostics.lastSuccessfulSync.displayName("Never"),
                )
            }
            item {
                SectionHeading(
                    title = "Server",
                    modifier = Modifier.padding(top = 18.dp),
                )
                DiagnosticRow("Address", diagnostics.serverUrl ?: "Not enrolled")
                HorizontalDivider()
                DiagnosticRow(
                    "Reachability",
                    diagnostics.serverReachability.displayName(),
                )
            }
            item {
                SectionHeading(
                    title = "Versions",
                    modifier = Modifier.padding(top = 18.dp),
                )
                DiagnosticRow("App", diagnostics.appVersion)
                HorizontalDivider()
                DiagnosticRow("Flavor", diagnostics.flavor)
                HorizontalDivider()
                DiagnosticRow("Server", diagnostics.serverVersion ?: "Unknown")
            }
            item {
                Text(
                    text = "After a force-stop, Android will not restart tracking until you open ParuTracker again.",
                    modifier = Modifier.padding(top = 22.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(0.42f),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            text = value,
            modifier = Modifier.weight(0.58f),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.End,
        )
    }
}

private fun ForegroundLocationAccess.displayName(): String = when (this) {
    ForegroundLocationAccess.PRECISE -> "Precise"
    ForegroundLocationAccess.APPROXIMATE -> "Approximate"
    ForegroundLocationAccess.DENIED -> "Denied"
}

private fun PermissionAccess.displayName(): String = when (this) {
    PermissionAccess.ALLOWED -> "Allowed"
    PermissionAccess.DENIED -> "Denied"
    PermissionAccess.NOT_REQUIRED -> "Not required"
}

private fun NotificationAccess.displayName(): String = when (this) {
    NotificationAccess.ALLOWED -> "Allowed"
    NotificationAccess.RUNTIME_PERMISSION_DENIED -> "Permission denied"
    NotificationAccess.DISABLED -> "Disabled in system settings"
}

private fun BatteryOptimizationState.displayName(): String = when (this) {
    BatteryOptimizationState.OPTIMIZED -> "Optimized"
    BatteryOptimizationState.EXEMPT -> "Unrestricted"
    BatteryOptimizationState.UNKNOWN -> "Unknown"
}

private fun ProviderState.displayName(): String = when (this) {
    ProviderState.CHECKING -> "Checking"
    ProviderState.AVAILABLE -> "Available"
    ProviderState.DISABLED -> "Location services off"
    ProviderState.PERMISSION_MISSING -> "Permission missing"
    ProviderState.ERROR -> "Check failed"
}

private fun TrackingServiceStatus.displayName(): String = when (this) {
    TrackingServiceStatus.PAUSED -> "Stopped"
    TrackingServiceStatus.STARTING -> "Starting"
    TrackingServiceStatus.RECORDING -> "Recording"
    TrackingServiceStatus.WAITING_FOR_PROVIDER -> "Waiting for provider"
    TrackingServiceStatus.BLOCKED_PERMISSION -> "Blocked by permission"
    TrackingServiceStatus.ERROR -> "Error"
}

private fun SyncState.displayName(): String = when (this) {
    SyncState.IDLE -> "Idle"
    SyncState.QUEUED -> "Queued"
    SyncState.RUNNING -> "Uploading"
    SyncState.FAILED -> "Needs retry"
}

private fun ServerReachability.displayName(): String = when (this) {
    ServerReachability.NOT_CONFIGURED -> "Not configured"
    ServerReachability.CHECKING -> "Checking"
    ServerReachability.REACHABLE -> "Reachable"
    ServerReachability.UNREACHABLE -> "Unreachable"
    ServerReachability.REJECTED -> "Connection rejected"
    ServerReachability.INCOMPATIBLE -> "Incompatible"
}

private fun LastLocationFix?.displayName(): String = this?.let {
    "${capturedAt.displayName("Unknown")}\n${accuracyMetres.toInt()} m accuracy, $provider"
} ?: "None"

private fun Instant?.displayName(fallback: String): String = this?.let(
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z")
        .withZone(ZoneId.systemDefault())::format,
) ?: fallback
