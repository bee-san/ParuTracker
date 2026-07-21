package app.parutracker.feature.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.parutracker.core.designsystem.StatusLabel
import app.parutracker.core.model.Freshness
import java.time.Instant

@Composable
fun LiveMapScreen(
    contentPadding: PaddingValues,
    trackingEnabled: Boolean,
    onTrackingChanged: (Boolean) -> Unit,
    styleUrl: String? = null,
    viewModel: LiveMapViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.onForeground()
                Lifecycle.Event.ON_STOP -> viewModel.onBackground()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            viewModel.onForeground()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onBackground()
        }
    }

    LiveMapContent(
        contentPadding = contentPadding,
        state = state,
        trackingEnabled = trackingEnabled,
        styleUrl = styleUrl,
        onTrackingChanged = onTrackingChanged,
        onSelectCircle = viewModel::selectCircle,
        onSelectMember = viewModel::selectMember,
        onRefresh = viewModel::refresh,
    )
}

@Composable
fun LiveMapContent(
    contentPadding: PaddingValues,
    state: LiveMapUiState,
    trackingEnabled: Boolean,
    styleUrl: String?,
    onTrackingChanged: (Boolean) -> Unit,
    onSelectCircle: (String) -> Unit,
    onSelectMember: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = contentPadding.calculateBottomPadding()),
    ) {
        val memberPanelMaxHeight = minOf(280.dp, maxHeight * 0.42f)
        MapViewport(
            state = MapViewportState(
                styleUrl = styleUrl,
                members = state.mapMembers,
                selectedMemberId = state.selectedMember?.id,
            ),
            modifier = Modifier.fillMaxSize(),
        )

        MapEmptyState(
            state = state,
            onRefresh = onRefresh,
            modifier = Modifier.align(Alignment.Center),
        )

        Column(
            modifier = Modifier
                .statusBarsPadding()
                .padding(12.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LiveMapHeader(
                state = state,
                trackingEnabled = trackingEnabled,
                onTrackingChanged = onTrackingChanged,
                onSelectCircle = onSelectCircle,
                onRefresh = onRefresh,
            )
            if (state.isOffline || state.message != null) {
                MapNotice(state = state, onRefresh = onRefresh)
            }
        }

        if (state.circles.isNotEmpty()) {
            MemberPanel(
                state = state,
                onSelectMember = onSelectMember,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(12.dp)
                    .fillMaxWidth()
                    .heightIn(max = memberPanelMaxHeight),
            )
        }
    }
}

@Composable
private fun LiveMapHeader(
    state: LiveMapUiState,
    trackingEnabled: Boolean,
    onTrackingChanged: (Boolean) -> Unit,
    onSelectCircle: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        tonalElevation = 3.dp,
        shadowElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "Live map",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RecordingStatus(trackingEnabled)
                        RealtimeStatus(state.realtime)
                    }
                }
                IconButton(
                    onClick = onRefresh,
                    enabled = !state.isRefreshing,
                ) {
                    if (state.isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh live map")
                    }
                }
                Switch(
                    checked = trackingEnabled,
                    onCheckedChange = onTrackingChanged,
                )
            }
            if (state.circles.isNotEmpty()) {
                CircleSelector(
                    circles = state.circles,
                    selectedCircleId = state.selectedCircleId,
                    onSelectCircle = onSelectCircle,
                )
            }
        }
    }
}

@Composable
private fun RecordingStatus(enabled: Boolean) {
    StatusLabel(
        text = if (enabled) "Recording" else "Paused",
        color = if (enabled) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    )
}

@Composable
private fun RealtimeStatus(state: RealtimeConnectionState) {
    val (label, color) = when (state) {
        RealtimeConnectionState.CONNECTED -> "Live" to MaterialTheme.colorScheme.primary
        RealtimeConnectionState.CONNECTING -> {
            "Connecting" to MaterialTheme.colorScheme.onSurfaceVariant
        }
        RealtimeConnectionState.RECONNECTING -> {
            "Reconnecting" to MaterialTheme.colorScheme.tertiary
        }
        RealtimeConnectionState.ERROR -> "Disconnected" to MaterialTheme.colorScheme.error
        RealtimeConnectionState.IDLE -> return
    }
    StatusLabel(text = label, color = color)
}

@Composable
private fun CircleSelector(
    circles: List<LiveMapCircle>,
    selectedCircleId: String?,
    onSelectCircle: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selected = circles.firstOrNull { it.id == selectedCircleId } ?: circles.first()
    Box {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Rounded.Groups, contentDescription = null)
            Text(
                text = selected.name,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 8.dp),
                maxLines = 1,
            )
            Icon(Icons.Rounded.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            circles.forEach { circle ->
                DropdownMenuItem(
                    text = { Text(circle.name) },
                    onClick = {
                        expanded = false
                        onSelectCircle(circle.id)
                    },
                )
            }
        }
    }
}

@Composable
private fun MapNotice(state: LiveMapUiState, onRefresh: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (state.isOffline) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (state.isOffline) {
                    Icons.Rounded.CloudOff
                } else {
                    Icons.Rounded.ErrorOutline
                },
                contentDescription = null,
            )
            Text(
                text = state.message ?: offlineLabel(state),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 10.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = onRefresh) {
                Text("Retry")
            }
        }
    }
}

@Composable
private fun MapEmptyState(
    state: LiveMapUiState,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val title: String
    val detail: String
    val showProgress: Boolean
    when (state.contentState) {
        LiveMapContentState.LOADING -> {
            title = "Loading locations"
            detail = "Contacting your server"
            showProgress = true
        }
        LiveMapContentState.NO_CIRCLES -> {
            title = "No circles"
            detail = "Create or join a circle from the Circles tab."
            showProgress = false
        }
        LiveMapContentState.NO_LOCATIONS -> {
            title = "No shared locations"
            detail = "Members who share a location will appear here."
            showProgress = false
        }
        LiveMapContentState.UNAVAILABLE -> {
            title = if (state.isOffline) "Map unavailable offline" else "Locations unavailable"
            detail = state.message ?: "The latest member locations could not be loaded."
            showProgress = false
        }
        LiveMapContentState.READY -> return
    }
    Surface(
        modifier = modifier.padding(horizontal = 32.dp),
        shape = MaterialTheme.shapes.small,
        tonalElevation = 4.dp,
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (showProgress) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
            } else {
                Icon(
                    imageVector = if (state.contentState == LiveMapContentState.NO_CIRCLES) {
                        Icons.Rounded.Groups
                    } else {
                        Icons.Rounded.Schedule
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.contentState == LiveMapContentState.UNAVAILABLE) {
                TextButton(onClick = onRefresh) {
                    Text("Try again")
                }
            }
        }
    }
}

@Composable
internal fun MemberPanel(
    state: LiveMapUiState,
    onSelectMember: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        tonalElevation = 3.dp,
        shadowElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.selectedCircle?.name ?: "Circle",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "${state.members.count { it.location != null }} visible",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.members.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.members, key = LiveMapMember::id) { member ->
                        FilterChip(
                            selected = member.id == state.selectedMember?.id,
                            onClick = { onSelectMember(member.id) },
                            label = { Text(member.displayName, maxLines = 1) },
                        )
                    }
                }
            }
            HorizontalDivider()
            val member = state.selectedMember
            if (member == null) {
                Text(
                    text = "No members are available.",
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                MemberDetails(member = member, now = state.now)
            }
        }
    }
}

@Composable
private fun MemberDetails(member: LiveMapMember, now: Instant) {
    val location = member.location
    Column(
        modifier = Modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(member.displayName, fontWeight = FontWeight.SemiBold)
            if (location == null) {
                StatusLabel(
                    text = if (member.sharingEnabled) "No location" else "Sharing paused",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FreshnessLabel(location.freshness)
            }
        }
        if (location == null) {
            Text(
                text = if (member.sharingEnabled) {
                    "This member has not shared a location yet."
                } else {
                    "This member is not sharing new locations."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                MemberMetric(
                    label = "Updated",
                    value = locationAgeLabel(location.capturedAt, now),
                    modifier = Modifier.weight(1f),
                )
                MemberMetric(
                    label = "Accuracy",
                    value = "${location.accuracyMetres.toInt()} m",
                    modifier = Modifier.weight(1f),
                )
                MemberMetric(
                    label = "Activity",
                    value = activityLabel(location),
                    modifier = Modifier.weight(1f),
                )
            }
            val battery = location.batteryPercent
            if (battery != null) {
                Text(
                    text = buildString {
                        append("Battery ")
                        append(battery)
                        append('%')
                        if (location.isCharging == true) append(" · Charging")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MemberMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(end = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
        )
    }
}

@Composable
private fun FreshnessLabel(freshness: Freshness) {
    val label = when (freshness) {
        Freshness.LIVE -> "Live"
        Freshness.STALE -> "Stale"
        Freshness.LOST -> "Lost"
    }
    StatusLabel(text = label, color = freshnessColor(freshness))
}

private fun offlineLabel(state: LiveMapUiState): String {
    val cachedAt = state.cachedAtMillis ?: return "Offline. Showing available locations."
    return "Offline copy from ${locationAgeLabel(Instant.ofEpochMilli(cachedAt), state.now)}."
}
