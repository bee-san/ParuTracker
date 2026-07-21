package app.parutracker.feature.timeline

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.parutracker.core.designsystem.StatusLabel
import app.parutracker.core.map.MapLibreViewport
import app.parutracker.core.map.MapStyles
import app.parutracker.core.network.DataOrigin
import app.parutracker.core.network.model.TimelineItem
import app.parutracker.core.network.model.VisitStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

data class TimelineActions(
    val onSelectMember: (String) -> Unit,
    val onPreviousDay: () -> Unit,
    val onNextDay: () -> Unit,
    val onSelectDate: (java.time.LocalDate) -> Unit,
    val onReturnToToday: () -> Unit,
    val onRefresh: () -> Unit,
    val onLoadMore: () -> Unit,
    val onFocus: (String) -> Unit,
    val onEditActivity: (String) -> Unit,
    val onReviewVisit: (app.parutracker.core.network.model.Visit) -> Unit,
    val onCloseActivityEditor: () -> Unit,
    val onSelectActivitySegment: (String) -> Unit,
    val onCorrectActivity: (app.parutracker.core.network.model.DerivedActivity) -> Unit,
    val onRevertActivity: () -> Unit,
    val onCloseVisitEditor: () -> Unit,
    val onSetVisitName: (String) -> Unit,
    val onSelectVisitPlace: (String?) -> Unit,
    val onSetApplyToSimilarVisits: (Boolean) -> Unit,
    val onConfirmVisit: () -> Unit,
    val onDeclineVisit: () -> Unit,
    val onSaveVisit: () -> Unit,
)

@Composable
fun TimelineScreen(
    contentPadding: PaddingValues,
    members: List<TimelineMember> = emptyList(),
    timezone: ZoneId = ZoneId.systemDefault(),
    mapStyleUrl: String? = null,
    viewModel: TimelineViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(members, timezone) {
        viewModel.configure(members, timezone)
    }
    LaunchedEffect(state.notice?.id) {
        val notice = state.notice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(notice.message)
        viewModel.consumeNotice(notice.id)
    }

    TimelineContent(
        state = state,
        actions = TimelineActions(
            onSelectMember = viewModel::selectMember,
            onPreviousDay = viewModel::previousDay,
            onNextDay = viewModel::nextDay,
            onSelectDate = viewModel::selectDate,
            onReturnToToday = viewModel::returnToToday,
            onRefresh = viewModel::refresh,
            onLoadMore = viewModel::loadMore,
            onFocus = viewModel::focus,
            onEditActivity = viewModel::openActivityEditor,
            onReviewVisit = viewModel::openVisitEditor,
            onCloseActivityEditor = viewModel::closeActivityEditor,
            onSelectActivitySegment = viewModel::selectActivitySegment,
            onCorrectActivity = viewModel::correctActivity,
            onRevertActivity = viewModel::revertActivity,
            onCloseVisitEditor = viewModel::closeVisitEditor,
            onSetVisitName = viewModel::setVisitName,
            onSelectVisitPlace = viewModel::selectVisitPlace,
            onSetApplyToSimilarVisits = viewModel::setApplyToSimilarVisits,
            onConfirmVisit = viewModel::confirmVisit,
            onDeclineVisit = viewModel::declineVisit,
            onSaveVisit = viewModel::saveVisitEdits,
        ),
        contentPadding = contentPadding,
        mapStyleUrl = mapStyleUrl,
        snackbarHostState = snackbarHostState,
    )
}

@Composable
fun TimelineContent(
    state: TimelineUiState,
    actions: TimelineActions,
    contentPadding: PaddingValues,
    mapStyleUrl: String? = null,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    var showDatePicker by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 20.dp,
                top = contentPadding.calculateTopPadding() + 12.dp,
                end = 20.dp,
                bottom = contentPadding.calculateBottomPadding() + 28.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "selectors") {
                TimelineSelectors(
                    state = state,
                    onSelectMember = actions.onSelectMember,
                    onPreviousDay = actions.onPreviousDay,
                    onNextDay = actions.onNextDay,
                    onOpenDatePicker = { showDatePicker = true },
                )
            }

            if (state.isRefreshing) {
                item(key = "refresh-progress") {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "Refreshing timeline" },
                    )
                }
            }

            if (state.isOffline || state.dataOrigin == DataOrigin.CACHE) {
                item(key = "cache-state") {
                    CacheStatus(state)
                }
            }

            if (state.errorMessage != null && state.day != null) {
                item(key = "nonblocking-error") {
                    InlineError(
                        message = state.errorMessage,
                        onRetry = actions.onRefresh,
                    )
                }
            }

            when (state.phase) {
                TimelineLoadPhase.INITIAL,
                TimelineLoadPhase.LOADING,
                -> item(key = "loading") {
                    LoadingState()
                }
                TimelineLoadPhase.FAILURE -> item(key = "failure") {
                    ErrorState(
                        message = state.errorMessage ?: "The timeline could not be loaded.",
                        onRetry = actions.onRefresh,
                    )
                }
                TimelineLoadPhase.EMPTY -> {
                    state.day?.let { day ->
                        item(key = "summary") {
                            TimelineSummary(day.summary)
                        }
                    }
                    item(key = "empty") {
                        EmptyState(
                            isToday = state.selectedDate == state.today,
                            onReturnToToday = actions.onReturnToToday,
                            onRetry = actions.onRefresh,
                        )
                    }
                }
                TimelineLoadPhase.READY -> {
                    val day = state.day
                    if (day != null) {
                        item(key = "summary") {
                            TimelineSummary(day.summary)
                        }
                        item(key = "map") {
                            HistoricalMap(
                                state = state,
                                mapStyleUrl = mapStyleUrl,
                            )
                        }
                        if (state.mapTrackLimitReached) {
                            item(key = "map-limit") {
                                Text(
                                    text = "The map is limited to the first 24 journeys for this day.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        item(key = "entries-heading") {
                            Text(
                                text = "Day timeline",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                        items(
                            items = day.data,
                            key = ::timelineItemId,
                            contentType = {
                                when (it) {
                                    is TimelineItem.Journey -> "journey"
                                    is TimelineItem.Stay -> "visit"
                                }
                            },
                        ) { item ->
                            when (item) {
                                is TimelineItem.Journey -> JourneyCard(
                                    item = item,
                                    selected = state.focusedItemId == timelineItemId(item),
                                    path = state.paths[item.track.id],
                                    timezone = state.timezone,
                                    onFocus = { actions.onFocus(timelineItemId(item)) },
                                    onEditActivity = {
                                        actions.onEditActivity(item.track.id)
                                    },
                                )
                                is TimelineItem.Stay -> VisitCard(
                                    item = item,
                                    selected = state.focusedItemId == timelineItemId(item),
                                    timezone = state.timezone,
                                    onFocus = { actions.onFocus(timelineItemId(item)) },
                                    onReview = { actions.onReviewVisit(item.visit) },
                                )
                            }
                        }
                        if (day.pagination.hasMore) {
                            item(key = "load-more") {
                                OutlinedButton(
                                    onClick = actions.onLoadMore,
                                    enabled = !state.isLoadingMore,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    if (state.isLoadingMore) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                        )
                                        Spacer(Modifier.width(8.dp))
                                    }
                                    Text(
                                        if (state.isLoadingMore) {
                                            "Loading more"
                                        } else {
                                            "Load more entries"
                                        },
                                    )
                                }
                            }
                        }
                        if (state.entryLimitReached) {
                            item(key = "entry-limit") {
                                Text(
                                    text = "Showing the first 500 entries for this day.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    bottom = contentPadding.calculateBottomPadding() + 8.dp,
                ),
        )
    }

    if (showDatePicker) {
        TimelineDatePickerDialog(
            selectedDate = state.selectedDate,
            today = state.today,
            onDismiss = { showDatePicker = false },
            onSelect = {
                actions.onSelectDate(it)
                showDatePicker = false
            },
        )
    }

    state.activityEditor?.let {
        ActivityCorrectionDialog(
            state = it,
            mutationPending = state.pendingMutation,
            timezone = state.timezone,
            onDismiss = actions.onCloseActivityEditor,
            onSelectSegment = actions.onSelectActivitySegment,
            onCorrect = actions.onCorrectActivity,
            onRevert = actions.onRevertActivity,
            onRetry = actions.onEditActivity,
        )
    }
    state.visitEditor?.let {
        TimelineVisitDialog(
            state = it,
            mutationPending = state.pendingMutation,
            timezone = state.timezone,
            onDismiss = actions.onCloseVisitEditor,
            onNameChange = actions.onSetVisitName,
            onPlaceSelected = actions.onSelectVisitPlace,
            onApplyToSimilarChanged = actions.onSetApplyToSimilarVisits,
            onConfirm = actions.onConfirmVisit,
            onDecline = actions.onDeclineVisit,
            onSave = actions.onSaveVisit,
        )
    }
}

@Composable
private fun TimelineSelectors(
    state: TimelineUiState,
    onSelectMember: (String) -> Unit,
    onPreviousDay: () -> Unit,
    onNextDay: () -> Unit,
    onOpenDatePicker: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.members.size > 1) {
            Text(
                text = "Member",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(state.members, key = TimelineMember::id) { member ->
                    FilterChip(
                        selected = member.id == state.selectedMemberId,
                        onClick = { onSelectMember(member.id) },
                        label = {
                            Text(
                                text = member.displayName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }
        } else {
            state.members.firstOrNull()?.let {
                Text(
                    text = it.displayName,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            IconButton(onClick = onPreviousDay) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Previous day",
                )
            }
            TextButton(
                onClick = onOpenDatePicker,
                modifier = Modifier.semantics {
                    stateDescription = if (state.selectedDate == state.today) {
                        "Today"
                    } else {
                        state.selectedDate.dayOfWeek.name.lowercase()
                    }
                },
            ) {
                Icon(Icons.Rounded.Event, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        state.selectedDate.format(
                            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM),
                        ),
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        if (state.selectedDate == state.today) {
                            "Today"
                        } else {
                            state.selectedDate.dayOfWeek.name
                                .lowercase()
                                .replaceFirstChar { it.uppercase() }
                        },
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            IconButton(
                onClick = onNextDay,
                enabled = state.selectedDate < state.today,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = "Next day",
                )
            }
        }
    }
}

@Composable
private fun TimelineSummary(summary: app.parutracker.core.network.model.TimelineSummary) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Daily summary",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SummaryMetric(
                label = "Distance",
                value = formatDistance(summary.distanceMetres),
                modifier = Modifier.weight(1f),
            )
            SummaryMetric(
                label = "Moving",
                value = formatDuration(summary.movingDurationSeconds),
                modifier = Modifier.weight(1f),
            )
            SummaryMetric(
                label = "Places",
                value = summary.confirmedPlaceCount.toString(),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SummaryMetric(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun HistoricalMap(
    state: TimelineUiState,
    mapStyleUrl: String?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "Map",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(236.dp)
                .clip(MaterialTheme.shapes.small)
                .semantics {
                    contentDescription = "Historical map for ${state.selectedDate}"
                },
        ) {
            MapLibreViewport(
                content = timelineMapContent(state, mapStyleUrl),
                modifier = Modifier.fillMaxSize(),
            )
            if (state.pathLoadsRemaining > 0) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                    shape = MaterialTheme.shapes.small,
                    tonalElevation = 2.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                        )
                        Text("Loading paths", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun JourneyCard(
    item: TimelineItem.Journey,
    selected: Boolean,
    path: app.parutracker.core.network.model.TrackFeatureCollection?,
    timezone: ZoneId,
    onFocus: () -> Unit,
    onEditActivity: () -> Unit,
) {
    val corrected = path?.features?.any { it.properties.corrected } == true
    val title = activityDisplayName(
        item.track.dominantActivity,
        item.track.confidence,
        corrected,
    )
    TimelineCard(
        selected = selected,
        stateLabel = if (selected) "Focused on map" else "Not focused on map",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Route,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Text(
                    text = timeRange(item.startedAt, item.endedAt, timezone),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onFocus) {
                Icon(Icons.Rounded.Map, contentDescription = "Show journey on map")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Text(formatDistance(item.track.distanceMetres))
            Text(formatDuration(item.track.durationSeconds))
            Text("${(item.track.confidence * 100).roundToInt()}% confidence")
        }
        if (corrected) {
            StatusLabel("Manually corrected", MaterialTheme.colorScheme.primary)
        }
        TextButton(onClick = onEditActivity) {
            Icon(Icons.Rounded.Edit, contentDescription = null)
            Spacer(Modifier.width(7.dp))
            Text("Correct activity")
        }
    }
}

@Composable
private fun VisitCard(
    item: TimelineItem.Stay,
    selected: Boolean,
    timezone: ZoneId,
    onFocus: () -> Unit,
    onReview: () -> Unit,
) {
    TimelineCard(
        selected = selected,
        stateLabel = if (selected) "Focused on map" else "Not focused on map",
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Rounded.Place,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.tertiary,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.visit.name ?: "Unnamed visit",
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = timeRange(item.startedAt, item.endedAt, timezone),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onFocus) {
                Icon(Icons.Rounded.Map, contentDescription = "Show visit on map")
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusLabel(
                text = when (item.visit.status) {
                    VisitStatus.SUGGESTED -> "Needs review"
                    VisitStatus.CONFIRMED -> "Confirmed"
                    VisitStatus.DECLINED -> "Declined"
                },
                color = when (item.visit.status) {
                    VisitStatus.SUGGESTED -> MaterialTheme.colorScheme.tertiary
                    VisitStatus.CONFIRMED -> MaterialTheme.colorScheme.primary
                    VisitStatus.DECLINED -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Text(formatDuration(item.visit.durationSeconds))
            Text("${(item.visit.confidence * 100).roundToInt()}% confidence")
        }
        TextButton(onClick = onReview) {
            Icon(Icons.Rounded.Edit, contentDescription = null)
            Spacer(Modifier.width(7.dp))
            Text(if (item.visit.status == VisitStatus.SUGGESTED) "Review visit" else "Edit visit")
        }
    }
}

@Composable
private fun TimelineCard(
    selected: Boolean,
    stateLabel: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { stateDescription = stateLabel },
        shape = MaterialTheme.shapes.small,
        tonalElevation = 1.dp,
        border = if (selected) {
            BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
        } else {
            null
        },
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
private fun CacheStatus(state: TimelineUiState) {
    val message = when {
        state.isOffline && state.cachedAtMillis != null ->
            "Offline. Showing the copy saved ${cacheTime(state.cachedAtMillis, state.timezone)}."
        state.isOffline -> "Offline. No server connection is available."
        state.dataOrigin == DataOrigin.CACHE ->
            "Showing a server-validated copy saved on this device."
        else -> return
    }
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.CloudOff, contentDescription = null)
            Text(message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun InlineError(
    message: String,
    onRetry: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Assertive },
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.ErrorOutline, contentDescription = null)
            Spacer(Modifier.width(10.dp))
            Text(message, modifier = Modifier.weight(1f))
            IconButton(onClick = onRetry) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Retry timeline")
            }
        }
    }
}

@Composable
private fun LoadingState() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 64.dp)
            .semantics { contentDescription = "Loading timeline" },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CircularProgressIndicator()
        Text("Loading timeline")
    }
}

@Composable
private fun ErrorState(
    message: String,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp)
            .semantics { liveRegion = LiveRegionMode.Assertive },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
        )
        Text(
            text = "Timeline unavailable",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onRetry) {
            Icon(Icons.Rounded.Refresh, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Retry")
        }
    }
}

@Composable
private fun EmptyState(
    isToday: Boolean,
    onReturnToToday: () -> Unit,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 42.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Icon(
            Icons.Rounded.Event,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = "No timeline entries",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = "No visits or journeys were recorded for this member and date.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!isToday) {
            FilledTonalButton(onClick = onReturnToToday) {
                Text("Return to today")
            }
        }
        TextButton(onClick = onRetry) {
            Icon(Icons.Rounded.Refresh, contentDescription = null)
            Spacer(Modifier.width(7.dp))
            Text("Check again")
        }
    }
}

private fun timeRange(start: Instant, end: Instant, timezone: ZoneId): String {
    val formatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        .withZone(timezone)
    return "${formatter.format(start)} - ${formatter.format(end)}"
}

private fun cacheTime(cachedAtMillis: Long, timezone: ZoneId): String {
    val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(timezone)
    return "at ${formatter.format(Instant.ofEpochMilli(cachedAtMillis))}"
}
