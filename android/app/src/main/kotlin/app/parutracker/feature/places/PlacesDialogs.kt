package app.parutracker.feature.places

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.parutracker.core.network.model.Place
import app.parutracker.core.network.model.PlaceCategory
import app.parutracker.core.network.model.VisitStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.roundToInt

@Composable
internal fun PlaceEditorDialog(
    state: PlaceEditorState,
    mutationPending: Boolean,
    onDismiss: () -> Unit,
    onNameChange: (String) -> Unit,
    onCategoryChange: (PlaceCategory) -> Unit,
    onLatitudeChange: (String) -> Unit,
    onLongitudeChange: (String) -> Unit,
    onRadiusChange: (Int) -> Unit,
    onSave: () -> Unit,
) {
    val draft = state.draft
    val scrollState = rememberScrollState()
    AlertDialog(
        onDismissRequest = { if (!mutationPending) onDismiss() },
        title = {
            Text(
                when (draft.mode) {
                    PlaceEditorMode.CREATE -> "Add place"
                    PlaceEditorMode.EDIT -> "Edit place"
                    PlaceEditorMode.REVIEW_SUGGESTION -> "Review place suggestion"
                },
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 500.dp)
                    .verticalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = onNameChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Name") },
                    supportingText = { Text("${draft.name.length}/120") },
                    isError = draft.name.length > 120,
                    enabled = !mutationPending,
                    singleLine = true,
                )
                PlaceCategorySelector(
                    category = draft.category,
                    enabled = !mutationPending,
                    onCategoryChange = onCategoryChange,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = draft.latitude,
                        onValueChange = onLatitudeChange,
                        modifier = Modifier.weight(1f),
                        label = { Text("Latitude") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        isError = draft.latitude.isNotBlank() &&
                            draft.latitude.toDoubleOrNull()?.let { it !in -90.0..90.0 } != false,
                        enabled = !mutationPending,
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = draft.longitude,
                        onValueChange = onLongitudeChange,
                        modifier = Modifier.weight(1f),
                        label = { Text("Longitude") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        isError = draft.longitude.isNotBlank() &&
                            draft.longitude.toDoubleOrNull()?.let { it !in -180.0..180.0 } != false,
                        enabled = !mutationPending,
                        singleLine = true,
                    )
                }
                RadiusStepper(
                    radiusMetres = draft.radiusMetres,
                    enabled = !mutationPending,
                    onRadiusChange = onRadiusChange,
                )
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
                        Text("Saving place")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onSave,
                enabled = draft.validationMessage == null && !mutationPending,
            ) {
                Text(
                    if (draft.mode == PlaceEditorMode.REVIEW_SUGGESTION) {
                        "Save place"
                    } else {
                        "Save"
                    },
                )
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
private fun PlaceCategorySelector(
    category: PlaceCategory,
    enabled: Boolean,
    onCategoryChange: (PlaceCategory) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = "Category",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(category.displayName(), modifier = Modifier.weight(1f))
                Icon(Icons.Rounded.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                PlaceCategory.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.displayName()) },
                        onClick = {
                            onCategoryChange(option)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun RadiusStepper(
    radiusMetres: Int,
    enabled: Boolean,
    onRadiusChange: (Int) -> Unit,
) {
    val step = if (radiusMetres < 100) 5 else 25
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = "Radius",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { onRadiusChange(radiusMetres - step) },
                enabled = enabled && radiusMetres > PlaceDraft.MIN_RADIUS_METRES,
            ) {
                Icon(Icons.Rounded.Remove, contentDescription = "Decrease radius")
            }
            Text(
                "$radiusMetres m",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            IconButton(
                onClick = { onRadiusChange(radiusMetres + step) },
                enabled = enabled && radiusMetres < PlaceDraft.MAX_RADIUS_METRES,
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Increase radius")
            }
        }
    }
}

@Composable
internal fun DeletePlaceDialog(
    place: Place,
    mutationPending: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val suggestion = place.isSuggestion()
    AlertDialog(
        onDismissRequest = { if (!mutationPending) onDismiss() },
        title = {
            Text(if (suggestion) "Dismiss suggestion?" else "Delete ${place.name}?")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (suggestion) {
                        "This removes the suggested place from the current list."
                    } else {
                        "The place will be removed. Existing visits may become unlinked."
                    },
                )
                errorMessage?.let {
                    Text(
                        text = it,
                        color = MaterialTheme.colorScheme.error,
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
                        Text(if (suggestion) "Dismissing suggestion" else "Deleting place")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !mutationPending,
            ) {
                Text(if (suggestion) "Dismiss" else "Delete")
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
internal fun PlacesVisitDialog(
    state: PlacesVisitEditorState,
    mutationPending: Boolean,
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
                    Text(placeDialogTimeRange(state.visit.startedAt, state.visit.endedAt))
                    Text(placeDialogDuration(state.visit.durationSeconds))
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
                PlacesVisitSelector(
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
private fun PlacesVisitSelector(
    state: PlacesVisitEditorState,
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
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Link, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(selectedName, modifier = Modifier.weight(1f))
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

private fun placeDialogTimeRange(start: Instant, end: Instant): String {
    val formatter = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
    return "${formatter.format(start)} - ${formatter.format(end)}"
}

private fun placeDialogDuration(seconds: Long): String {
    val safeSeconds = seconds.coerceAtLeast(0)
    val hours = safeSeconds / 3_600
    val minutes = (safeSeconds % 3_600) / 60
    return when {
        hours > 0 && minutes > 0 -> "${hours}h ${minutes}m"
        hours > 0 -> "${hours}h"
        minutes > 0 -> "${minutes}m"
        else -> "<1m"
    }
}
