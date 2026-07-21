package app.parutracker.feature.places

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.parutracker.core.designsystem.StatusLabel
import app.parutracker.core.network.DataOrigin
import app.parutracker.core.network.model.Place
import app.parutracker.core.network.model.PlaceCategory
import app.parutracker.core.network.model.Position
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

data class PlacesActions(
    val onSelectTab: (PlacesTab) -> Unit,
    val onRefresh: () -> Unit,
    val onLoadMore: () -> Unit,
    val onAdd: () -> Unit,
    val onEdit: (Place) -> Unit,
    val onDelete: (Place) -> Unit,
    val onCloseEditor: () -> Unit,
    val onSetDraftName: (String) -> Unit,
    val onSetDraftCategory: (PlaceCategory) -> Unit,
    val onSetDraftLatitude: (String) -> Unit,
    val onSetDraftLongitude: (String) -> Unit,
    val onSetDraftRadius: (Int) -> Unit,
    val onSavePlace: () -> Unit,
    val onCancelDelete: () -> Unit,
    val onConfirmDelete: () -> Unit,
    val onCloseVisitEditor: () -> Unit,
    val onSetVisitName: (String) -> Unit,
    val onSelectVisitPlace: (String?) -> Unit,
    val onSetApplyToSimilarVisits: (Boolean) -> Unit,
    val onConfirmVisit: () -> Unit,
    val onDeclineVisit: () -> Unit,
    val onSaveVisit: () -> Unit,
)

@Composable
fun PlacesScreen(
    contentPadding: PaddingValues,
    reviewVisitId: String? = null,
    newPlaceCenter: Position? = null,
    geocoderAttribution: String? = null,
    viewModel: PlacesViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(reviewVisitId) {
        reviewVisitId?.let(viewModel::openVisit)
    }
    LaunchedEffect(state.notice?.id) {
        val notice = state.notice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(notice.message)
        viewModel.consumeNotice(notice.id)
    }

    PlacesContent(
        state = state,
        actions = PlacesActions(
            onSelectTab = viewModel::selectTab,
            onRefresh = viewModel::refresh,
            onLoadMore = viewModel::loadMore,
            onAdd = { viewModel.openCreate(newPlaceCenter) },
            onEdit = viewModel::openEdit,
            onDelete = viewModel::requestDelete,
            onCloseEditor = viewModel::closeEditor,
            onSetDraftName = viewModel::setDraftName,
            onSetDraftCategory = viewModel::setDraftCategory,
            onSetDraftLatitude = viewModel::setDraftLatitude,
            onSetDraftLongitude = viewModel::setDraftLongitude,
            onSetDraftRadius = viewModel::setDraftRadius,
            onSavePlace = viewModel::savePlace,
            onCancelDelete = viewModel::cancelDelete,
            onConfirmDelete = viewModel::confirmDelete,
            onCloseVisitEditor = viewModel::closeVisitEditor,
            onSetVisitName = viewModel::setVisitName,
            onSelectVisitPlace = viewModel::selectVisitPlace,
            onSetApplyToSimilarVisits = viewModel::setApplyToSimilarVisits,
            onConfirmVisit = viewModel::confirmVisit,
            onDeclineVisit = viewModel::declineVisit,
            onSaveVisit = viewModel::saveVisit,
        ),
        contentPadding = contentPadding,
        geocoderAttribution = geocoderAttribution,
        snackbarHostState = snackbarHostState,
    )
}

@Composable
fun PlacesContent(
    state: PlacesUiState,
    actions: PlacesActions,
    contentPadding: PaddingValues,
    geocoderAttribution: String? = null,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = contentPadding.calculateTopPadding()),
    ) {
        TabRow(selectedTabIndex = state.selectedTab.ordinal) {
            PlacesTab.entries.forEach { tab ->
                val label = when (tab) {
                    PlacesTab.SAVED -> "Saved"
                    PlacesTab.SUGGESTIONS -> "Suggestions"
                }
                Tab(
                    selected = state.selectedTab == tab,
                    onClick = { actions.onSelectTab(tab) },
                    text = { Text(label) },
                )
            }
        }
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 20.dp,
                    top = 16.dp,
                    end = 20.dp,
                    bottom = contentPadding.calculateBottomPadding() + 28.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "add") {
                    Button(
                        onClick = actions.onAdd,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Add a place")
                    }
                }

                if (state.isRefreshing) {
                    item(key = "refresh-progress") {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = "Refreshing places" },
                        )
                    }
                }

                if (state.isOffline || state.dataOrigin == DataOrigin.CACHE) {
                    item(key = "cache-state") {
                        PlacesCacheStatus(state)
                    }
                }

                if (state.errorMessage != null && state.places.isNotEmpty()) {
                    item(key = "inline-error") {
                        PlacesInlineError(state.errorMessage, actions.onRefresh)
                    }
                }

                if (state.visitLoading) {
                    item(key = "visit-loading") {
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            tonalElevation = 1.dp,
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                                Text("Loading visit")
                            }
                        }
                    }
                }

                when (state.phase) {
                    PlacesLoadPhase.INITIAL,
                    PlacesLoadPhase.LOADING,
                    -> item(key = "loading") {
                        PlacesLoadingState()
                    }
                    PlacesLoadPhase.FAILURE -> item(key = "failure") {
                        PlacesErrorState(
                            message = state.errorMessage ?: "Places could not be loaded.",
                            onRetry = actions.onRefresh,
                        )
                    }
                    PlacesLoadPhase.EMPTY,
                    PlacesLoadPhase.READY,
                    -> {
                        if (state.visiblePlaces.isEmpty()) {
                            item(key = "empty-${state.selectedTab}") {
                                PlacesEmptyState(
                                    tab = state.selectedTab,
                                    onAdd = actions.onAdd,
                                    onRefresh = actions.onRefresh,
                                )
                            }
                        } else {
                            item(key = "heading") {
                                Text(
                                    text = when (state.selectedTab) {
                                        PlacesTab.SAVED -> "Saved places"
                                        PlacesTab.SUGGESTIONS -> "Places to review"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.semantics { heading() },
                                )
                            }
                            items(
                                items = state.visiblePlaces,
                                key = Place::id,
                            ) { place ->
                                if (state.selectedTab == PlacesTab.SUGGESTIONS) {
                                    SuggestionCard(
                                        place = place,
                                        onReview = { actions.onEdit(place) },
                                        onDismiss = { actions.onDelete(place) },
                                    )
                                } else {
                                    SavedPlaceCard(
                                        place = place,
                                        onEdit = { actions.onEdit(place) },
                                        onDelete = { actions.onDelete(place) },
                                    )
                                }
                            }
                        }
                        if (state.hasMore) {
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
                                            "Load more"
                                        },
                                    )
                                }
                            }
                        }
                        geocoderAttribution?.takeIf(String::isNotBlank)?.let { attribution ->
                            item(key = "geocoder-attribution") {
                                Text(
                                    text = "Geocoding attribution: $attribution",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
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
    }

    state.editor?.let {
        PlaceEditorDialog(
            state = it,
            mutationPending = state.pendingMutation,
            onDismiss = actions.onCloseEditor,
            onNameChange = actions.onSetDraftName,
            onCategoryChange = actions.onSetDraftCategory,
            onLatitudeChange = actions.onSetDraftLatitude,
            onLongitudeChange = actions.onSetDraftLongitude,
            onRadiusChange = actions.onSetDraftRadius,
            onSave = actions.onSavePlace,
        )
    }
    state.deleteConfirmation?.let {
        DeletePlaceDialog(
            place = it,
            mutationPending = state.pendingMutation,
            errorMessage = state.errorMessage,
            onDismiss = actions.onCancelDelete,
            onConfirm = actions.onConfirmDelete,
        )
    }
    state.visitEditor?.let {
        PlacesVisitDialog(
            state = it,
            mutationPending = state.pendingMutation,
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
private fun SavedPlaceCard(
    place: Place,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Rounded.Place,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(place.name, fontWeight = FontWeight.SemiBold)
                    Text(
                        place.category.displayName(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Rounded.Edit, contentDescription = "Edit ${place.name}")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.Delete, contentDescription = "Delete ${place.name}")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Text("${place.radiusMetres.toInt()} m radius")
                Text(
                    if (place.visitCount == 1) "1 visit" else "${place.visitCount} visits",
                )
            }
        }
    }
}

@Composable
private fun SuggestionCard(
    place: Place,
    onReview: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        tonalElevation = 1.dp,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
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
                    Text(place.name, fontWeight = FontWeight.SemiBold)
                    Text(
                        "${place.category.displayName()} · ${place.radiusMetres.toInt()} m radius",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusLabel("Review", MaterialTheme.colorScheme.tertiary)
            }
            Text(
                if (place.visitCount == 1) {
                    "Based on 1 recurring visit"
                } else {
                    "Based on ${place.visitCount} recurring visits"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        Icons.Rounded.Delete,
                        contentDescription = "Dismiss ${place.name} suggestion",
                    )
                }
                FilledTonalButton(onClick = onReview) {
                    Icon(Icons.Rounded.Edit, contentDescription = null)
                    Spacer(Modifier.width(7.dp))
                    Text("Review")
                }
            }
        }
    }
}

@Composable
private fun PlacesCacheStatus(state: PlacesUiState) {
    val message = when {
        state.isOffline && state.cachedAtMillis != null ->
            "Offline. Showing places saved ${placesCacheTime(state.cachedAtMillis)}."
        state.isOffline -> "Offline. Server changes are unavailable."
        state.dataOrigin == DataOrigin.CACHE ->
            "Showing a server-validated copy saved on this device."
        else -> return
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.CloudOff, contentDescription = null)
            Text(message)
        }
    }
}

@Composable
private fun PlacesInlineError(
    message: String,
    onRetry: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Assertive },
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.ErrorOutline, contentDescription = null)
            Spacer(Modifier.width(10.dp))
            Text(message, modifier = Modifier.weight(1f))
            IconButton(onClick = onRetry) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Retry places")
            }
        }
    }
}

@Composable
private fun PlacesLoadingState() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 58.dp)
            .semantics { contentDescription = "Loading places" },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator()
        Text("Loading places")
    }
}

@Composable
private fun PlacesErrorState(
    message: String,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 44.dp)
            .semantics { liveRegion = LiveRegionMode.Assertive },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Icon(
            Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
        )
        Text(
            "Places unavailable",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            message,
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
private fun PlacesEmptyState(
    tab: PlacesTab,
    onAdd: () -> Unit,
    onRefresh: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 42.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            Icons.Rounded.Place,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            if (tab == PlacesTab.SAVED) "No saved places" else "No suggestions",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            if (tab == PlacesTab.SAVED) {
                "Create a place for locations you visit."
            } else {
                "Recurring locations that need review will appear here."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (tab == PlacesTab.SAVED) {
            FilledTonalButton(onClick = onAdd) {
                Icon(Icons.Rounded.Add, contentDescription = null)
                Spacer(Modifier.width(7.dp))
                Text("Add place")
            }
        } else {
            TextButton(onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, contentDescription = null)
                Spacer(Modifier.width(7.dp))
                Text("Check again")
            }
        }
    }
}

private fun placesCacheTime(cachedAtMillis: Long): String {
    val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
    return "at ${formatter.format(Instant.ofEpochMilli(cachedAtMillis))}"
}
