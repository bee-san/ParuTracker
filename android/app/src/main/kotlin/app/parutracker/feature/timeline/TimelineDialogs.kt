package app.parutracker.feature.timeline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.parutracker.core.network.model.DerivedActivity
import app.parutracker.core.network.model.TrackSegment
import app.parutracker.core.network.model.VisitStatus
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimelineDatePickerDialog(
    selectedDate: LocalDate,
    today: LocalDate,
    onDismiss: () -> Unit,
    onSelect: (LocalDate) -> Unit,
) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = selectedDate.toEpochMillis(),
    )
    val candidate = state.selectedDateMillis?.toUtcDate()
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = { candidate?.let(onSelect) },
                enabled = candidate != null && candidate <= today,
            ) {
                Text("Select")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    ) {
        DatePicker(state = state)
    }
}

@Composable
internal fun ActivityCorrectionDialog(
    state: ActivityEditorState,
    mutationPending: Boolean,
    timezone: ZoneId,
    onDismiss: () -> Unit,
    onSelectSegment: (String) -> Unit,
    onCorrect: (DerivedActivity) -> Unit,
    onRevert: () -> Unit,
    onRetry: (String) -> Unit,
) {
    when (state) {
        is ActivityEditorState.Loading -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Journey activity") },
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator()
                    Text("Loading activity segments")
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            },
        )
        is ActivityEditorState.Failure -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Journey activity") },
            text = {
                Text(
                    text = state.message,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                )
            },
            confirmButton = {
                Button(onClick = { onRetry(state.trackId) }) {
                    Text("Retry")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
            },
        )
        is ActivityEditorState.Ready -> ActivityEditor(
            state = state,
            mutationPending = mutationPending,
            timezone = timezone,
            onDismiss = onDismiss,
            onSelectSegment = onSelectSegment,
            onCorrect = onCorrect,
            onRevert = onRevert,
        )
    }
}

@Composable
private fun ActivityEditor(
    state: ActivityEditorState.Ready,
    mutationPending: Boolean,
    timezone: ZoneId,
    onDismiss: () -> Unit,
    onSelectSegment: (String) -> Unit,
    onCorrect: (DerivedActivity) -> Unit,
    onRevert: () -> Unit,
) {
    val segment = state.detail.segments.firstOrNull { it.id == state.selectedSegmentId }
    var selectedActivity by remember(segment?.id, segment?.activity?.type) {
        mutableStateOf(segment?.activity?.type ?: DerivedActivity.UNKNOWN)
    }
    AlertDialog(
        onDismissRequest = { if (!mutationPending) onDismiss() },
        title = { Text("Correct journey activity") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.detail.segments.isEmpty()) {
                    Text("No correctable activity segments were returned for this journey.")
                } else {
                    Text(
                        text = "Segment",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 170.dp),
                    ) {
                        items(state.detail.segments, key = TrackSegment::id) { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(
                                        enabled = !mutationPending,
                                        onClick = { onSelectSegment(item.id) },
                                    )
                                    .padding(vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = item.id == state.selectedSegmentId,
                                    onClick = null,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        activityDisplayName(
                                            item.activity.type,
                                            item.activity.confidence,
                                            item.activity.corrected,
                                        ),
                                    )
                                    Text(
                                        "${dialogTimeRange(item.startedAt, item.endedAt, timezone)} · ${
                                            formatDuration(item.durationSeconds)
                                        }",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                    Text(
                        text = "Correct activity",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(DerivedActivity.entries, key = DerivedActivity::wireValue) { activity ->
                            FilterChip(
                                selected = activity == selectedActivity,
                                onClick = { selectedActivity = activity },
                                enabled = !mutationPending,
                                label = {
                                    Text(activityDisplayName(activity, 1.0, corrected = true))
                                },
                            )
                        }
                    }
                    if (segment?.activity?.corrected == true) {
                        TextButton(
                            onClick = onRevert,
                            enabled = !mutationPending,
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null)
                            Spacer(Modifier.width(7.dp))
                            Text("Use detected activity")
                        }
                    }
                }
                state.errorMessage?.let {
                    Text(
                        text = it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Assertive
                        },
                    )
                }
                if (mutationPending) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.height(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Text("Saving correction")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCorrect(selectedActivity) },
                enabled = segment != null && !mutationPending,
            ) {
                Text("Save correction")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !mutationPending,
            ) {
                Text("Cancel")
            }
        },
    )
}

@Composable
internal fun TimelineVisitDialog(
    state: TimelineVisitEditorState,
    mutationPending: Boolean,
    timezone: ZoneId,
    onDismiss: () -> Unit,
    onNameChange: (String) -> Unit,
    onPlaceSelected: (String?) -> Unit,
    onApplyToSimilarChanged: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDecline: () -> Unit,
    onSave: () -> Unit,
) {
    val scrollState = rememberScrollState()
    AlertDialog(
        onDismissRequest = { if (!mutationPending) onDismiss() },
        title = {
            Text(
                if (state.visit.status == VisitStatus.SUGGESTED) {
                    "Review suggested visit"
                } else {
                    "Edit visit"
                },
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(dialogTimeRange(state.visit.startedAt, state.visit.endedAt, timezone))
                    Text(formatDuration(state.visit.durationSeconds))
                }
                Text(
                    "${(state.visit.confidence * 100).roundToInt()}% detection confidence",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = state.name,
                    onValueChange = onNameChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Visit name") },
                    placeholder = { Text("Optional") },
                    supportingText = { Text("${state.name.length}/120") },
                    isError = state.name.length > 120,
                    enabled = !mutationPending,
                    singleLine = true,
                )
                VisitPlaceSelector(
                    state = state,
                    enabled = !mutationPending,
                    onPlaceSelected = onPlaceSelected,
                )
                if (
                    state.selectedPlaceId != null &&
                    state.selectedPlaceId != state.visit.placeId
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                enabled = !mutationPending,
                                onClick = {
                                    onApplyToSimilarChanged(!state.applyToSimilarVisits)
                                },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = state.applyToSimilarVisits,
                            onCheckedChange = null,
                        )
                        Text("Attach this place to similar visits")
                    }
                }
                state.placeLoadMessage?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                when (state.visit.status) {
                    VisitStatus.SUGGESTED -> Unit
                    VisitStatus.CONFIRMED -> TextButton(
                        onClick = onDecline,
                        enabled = !mutationPending,
                    ) {
                        Text("Mark as not a visit")
                    }
                    VisitStatus.DECLINED -> FilledTonalButton(
                        onClick = onConfirm,
                        enabled = !mutationPending,
                    ) {
                        Text("Confirm visit")
                    }
                }
                state.errorMessage?.let {
                    Text(
                        text = it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Assertive
                        },
                    )
                }
                if (mutationPending) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.height(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Text("Saving visit")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = if (state.visit.status == VisitStatus.SUGGESTED) {
                    onConfirm
                } else {
                    onSave
                },
                enabled = !mutationPending && state.name.length <= 120,
            ) {
                Text(
                    if (state.visit.status == VisitStatus.SUGGESTED) {
                        "Confirm"
                    } else {
                        "Save"
                    },
                )
            }
        },
        dismissButton = {
            Row {
                if (state.visit.status == VisitStatus.SUGGESTED) {
                    TextButton(
                        onClick = onDecline,
                        enabled = !mutationPending,
                    ) {
                        Text("Decline")
                    }
                }
                TextButton(
                    onClick = onDismiss,
                    enabled = !mutationPending,
                ) {
                    Text("Cancel")
                }
            }
        },
    )
}

@Composable
private fun VisitPlaceSelector(
    state: TimelineVisitEditorState,
    enabled: Boolean,
    onPlaceSelected: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedName = state.places
        .firstOrNull { it.id == state.selectedPlaceId }
        ?.name
        ?: if (state.selectedPlaceId == null) "No saved place" else "Current place"
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = "Saved place",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                enabled = enabled && !state.isLoadingPlaces,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Link, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (state.isLoadingPlaces) "Loading places" else selectedName,
                    modifier = Modifier.weight(1f),
                )
                Icon(Icons.Rounded.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text("No saved place") },
                    onClick = {
                        onPlaceSelected(null)
                        expanded = false
                    },
                )
                state.places.forEach { place ->
                    DropdownMenuItem(
                        text = { Text(place.name) },
                        onClick = {
                            onPlaceSelected(place.id)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

private fun dialogTimeRange(start: Instant, end: Instant, timezone: ZoneId): String {
    val formatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        .withZone(timezone)
    return "${formatter.format(start)} - ${formatter.format(end)}"
}

private fun LocalDate.toEpochMillis(): Long =
    atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun Long.toUtcDate(): LocalDate =
    Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()
