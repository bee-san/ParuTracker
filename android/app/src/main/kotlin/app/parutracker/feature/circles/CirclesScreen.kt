package app.parutracker.feature.circles

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.parutracker.core.designsystem.SectionHeading
import app.parutracker.core.designsystem.StatusLabel
import app.parutracker.core.network.model.CircleMember
import app.parutracker.core.network.model.CircleRole
import app.parutracker.core.network.model.Invitation
import app.parutracker.core.network.model.InvitationStatus
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private enum class CircleDialog {
    CREATE,
    JOIN,
    INVITE,
    LEAVE,
    DELETE,
}

@Composable
fun CirclesScreen(
    contentPadding: PaddingValues,
    sharingEnabled: Boolean,
    onSharingChanged: (Boolean) -> Unit,
    viewModel: CirclesViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) {
        viewModel.load()
    }

    CirclesContent(
        contentPadding = contentPadding,
        state = state,
        fallbackSharingEnabled = sharingEnabled,
        onRefresh = viewModel::refresh,
        onSelectCircle = viewModel::selectCircle,
        onCreateCircle = viewModel::createCircle,
        onPreviewInvitation = viewModel::previewInvitation,
        onDismissJoinPreview = viewModel::dismissJoinPreview,
        onJoinCircle = viewModel::joinCircle,
        onSharingChanged = { enabled ->
            viewModel.setSharing(enabled, onSharingChanged)
        },
        onCreateInvitation = viewModel::createInvitation,
        onRevokeInvitation = viewModel::revokeInvitation,
        onMakeOwner = viewModel::makeOwner,
        onRemoveMember = viewModel::removeMember,
        onLeaveCircle = viewModel::leaveCircle,
        onDeleteCircle = viewModel::deleteCircle,
        onDismissCreatedInvitation = viewModel::dismissCreatedInvitation,
        onDismissMessage = viewModel::dismissMessage,
    )
}

@Composable
fun CirclesContent(
    contentPadding: PaddingValues,
    state: CircleManagementUiState,
    fallbackSharingEnabled: Boolean,
    onRefresh: () -> Unit,
    onSelectCircle: (String) -> Unit,
    onCreateCircle: (String) -> Unit,
    onPreviewInvitation: (String) -> Unit,
    onDismissJoinPreview: () -> Unit,
    onJoinCircle: (Boolean) -> Unit,
    onSharingChanged: (Boolean) -> Unit,
    onCreateInvitation: (Int, Int) -> Unit,
    onRevokeInvitation: (String) -> Unit,
    onMakeOwner: (String) -> Unit,
    onRemoveMember: (String) -> Unit,
    onLeaveCircle: () -> Unit,
    onDeleteCircle: () -> Unit,
    onDismissCreatedInvitation: () -> Unit,
    onDismissMessage: () -> Unit,
) {
    var dialog by remember { mutableStateOf<CircleDialog?>(null) }
    var memberToRemove by remember { mutableStateOf<CircleMember?>(null) }
    val busy = state.action != null

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp,
            top = contentPadding.calculateTopPadding() + 16.dp,
            end = 20.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                SectionHeading(
                    title = "Your circles",
                    supportingText = when (state.circles.size) {
                        0 -> "No memberships"
                        1 -> "1 membership"
                        else -> "${state.circles.size} memberships"
                    },
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onRefresh, enabled = !busy) {
                    if (state.contentState == CirclesContentState.LOADING) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh circles")
                    }
                }
            }
        }

        if (state.errorMessage != null || state.confirmationMessage != null) {
            item {
                CircleNotice(
                    state = state,
                    onDismiss = onDismissMessage,
                    onRetry = onRefresh,
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { dialog = CircleDialog.CREATE },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Text("Create", modifier = Modifier.padding(start = 8.dp))
                }
                OutlinedButton(
                    onClick = { dialog = CircleDialog.JOIN },
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                ) {
                    Icon(Icons.Rounded.GroupAdd, contentDescription = null)
                    Text("Join", modifier = Modifier.padding(start = 8.dp))
                }
            }
        }

        if (state.circles.size > 1) {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(state.circles, key = { it.id }) { circle ->
                        FilterChip(
                            selected = circle.id == state.selectedCircleId,
                            onClick = { onSelectCircle(circle.id) },
                            label = { Text(circle.name, maxLines = 1) },
                            enabled = !busy,
                        )
                    }
                }
            }
        }

        when (state.contentState) {
            CirclesContentState.LOADING -> item {
                LoadingCircles()
            }
            CirclesContentState.EMPTY -> item {
                EmptyCircles(onCreate = { dialog = CircleDialog.CREATE })
            }
            CirclesContentState.UNAVAILABLE -> item {
                UnavailableCircles(onRetry = onRefresh)
            }
            CirclesContentState.READY -> {
                val circle = state.selectedCircle
                if (circle != null) {
                    item {
                        SectionHeading(
                            title = circle.name,
                            supportingText = buildString {
                                append(circle.memberCount)
                                append(if (circle.memberCount == 1) " member" else " members")
                                if (state.isOwner) append(" · Owner")
                            },
                        )
                    }
                    item {
                        SharingControl(
                            enabled = circle.membership.sharingEnabled
                                .takeIf { state.selectedCircle != null }
                                ?: fallbackSharingEnabled,
                            busy = state.action == CircleAction.UPDATE_SHARING,
                            controlsEnabled = !busy || state.action == CircleAction.UPDATE_SHARING,
                            onChanged = onSharingChanged,
                        )
                    }
                    item {
                        MembersSection(
                            state = state,
                            controlsEnabled = !busy,
                            onMakeOwner = onMakeOwner,
                            onRemoveMember = { memberToRemove = it },
                        )
                    }
                    if (state.isOwner) {
                        item {
                            InvitationsSection(
                                state = state,
                                controlsEnabled = !busy,
                                onCreate = { dialog = CircleDialog.INVITE },
                                onRevoke = onRevokeInvitation,
                            )
                        }
                    }
                    item {
                        CircleExitSection(
                            isOwner = state.isOwner,
                            enabled = !busy,
                            onClick = {
                                dialog = if (state.isOwner) {
                                    CircleDialog.DELETE
                                } else {
                                    CircleDialog.LEAVE
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    when (dialog) {
        CircleDialog.CREATE -> CircleInputDialog(
            title = "Create circle",
            label = "Circle name",
            confirm = "Create",
            loading = state.action == CircleAction.CREATE_CIRCLE,
            onDismiss = { if (!busy) dialog = null },
            onConfirm = {
                onCreateCircle(it)
                dialog = null
            },
        )
        CircleDialog.JOIN -> CircleInputDialog(
            title = "Join circle",
            label = "Invitation token",
            confirm = "Continue",
            loading = state.action == CircleAction.PREVIEW_INVITATION,
            onDismiss = { if (!busy) dialog = null },
            onConfirm = {
                onPreviewInvitation(it)
                dialog = null
            },
        )
        CircleDialog.INVITE -> CreateInvitationDialog(
            loading = state.action == CircleAction.CREATE_INVITATION,
            onDismiss = { if (!busy) dialog = null },
            onCreate = { days, uses ->
                onCreateInvitation(days, uses)
                dialog = null
            },
        )
        CircleDialog.LEAVE -> ConfirmationDialog(
            title = "Leave ${state.selectedCircle?.name.orEmpty()}?",
            text = "You will lose access to this circle's shared locations.",
            confirm = "Leave circle",
            destructive = true,
            loading = state.action == CircleAction.LEAVE_CIRCLE,
            onDismiss = { if (!busy) dialog = null },
            onConfirm = {
                onLeaveCircle()
                dialog = null
            },
        )
        CircleDialog.DELETE -> ConfirmationDialog(
            title = "Delete ${state.selectedCircle?.name.orEmpty()}?",
            text = "All memberships and active invitations for this circle will be removed.",
            confirm = "Delete circle",
            destructive = true,
            loading = state.action == CircleAction.DELETE_CIRCLE,
            onDismiss = { if (!busy) dialog = null },
            onConfirm = {
                onDeleteCircle()
                dialog = null
            },
        )
        null -> Unit
    }

    state.pendingJoin?.let { pending ->
        JoinPreviewDialog(
            pending = pending,
            loading = state.action == CircleAction.JOIN_CIRCLE,
            onDismiss = onDismissJoinPreview,
            onJoin = onJoinCircle,
        )
    }

    state.createdInvitation?.let { created ->
        InvitationTokenDialog(
            circleName = state.selectedCircle?.name.orEmpty(),
            token = created.invitationToken,
            onDismiss = onDismissCreatedInvitation,
        )
    }

    memberToRemove?.let { member ->
        ConfirmationDialog(
            title = "Remove ${member.user.displayName}?",
            text = "They will lose access to this circle's shared locations.",
            confirm = "Remove member",
            destructive = true,
            loading = state.action == CircleAction.REMOVE_MEMBER,
            onDismiss = { if (!busy) memberToRemove = null },
            onConfirm = {
                onRemoveMember(member.user.id)
                memberToRemove = null
            },
        )
    }
}

@Composable
private fun CircleNotice(
    state: CircleManagementUiState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
) {
    val error = state.errorMessage
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (error == null) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 8.dp, end = 2.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (error == null) {
                    Icons.Rounded.CheckCircle
                } else {
                    Icons.Rounded.ErrorOutline
                },
                contentDescription = null,
            )
            Text(
                text = error ?: state.confirmationMessage.orEmpty(),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 10.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            if (error != null && state.isOffline) {
                TextButton(onClick = onRetry) {
                    Text("Retry")
                }
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = "Dismiss message")
            }
        }
    }
}

@Composable
private fun LoadingCircles() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CircularProgressIndicator()
        Text("Loading circles", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EmptyCircles(onCreate: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            Icons.Rounded.Groups,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("No circle memberships", fontWeight = FontWeight.Medium)
        FilledTonalButton(onClick = onCreate) {
            Text("Create your first circle")
        }
    }
}

@Composable
private fun UnavailableCircles(onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
        )
        Text("Circles unavailable", fontWeight = FontWeight.Medium)
        TextButton(onClick = onRetry) {
            Text("Try again")
        }
    }
}

@Composable
private fun SharingControl(
    enabled: Boolean,
    busy: Boolean,
    controlsEnabled: Boolean,
    onChanged: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("My location sharing", style = MaterialTheme.typography.titleMedium)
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
                    if (enabled) "Sharing with this circle" else "Sharing paused",
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    if (enabled) {
                        "New locations are visible to circle members."
                    } else {
                        "New locations remain private."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .padding(horizontal = 14.dp)
                        .size(24.dp),
                    strokeWidth = 2.dp,
                )
            } else {
                Switch(
                    checked = enabled,
                    onCheckedChange = onChanged,
                    enabled = controlsEnabled,
                )
            }
        }
    }
}

@Composable
private fun MembersSection(
    state: CircleManagementUiState,
    controlsEnabled: Boolean,
    onMakeOwner: (String) -> Unit,
    onRemoveMember: (CircleMember) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Members", style = MaterialTheme.typography.titleMedium)
            if (state.membersLoading) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }
        if (state.members.isEmpty() && !state.membersLoading) {
            Text(
                "Member details are unavailable.",
                modifier = Modifier.padding(vertical = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.members.forEachIndexed { index, member ->
            if (index > 0) HorizontalDivider()
            MemberRow(
                member = member,
                isCurrentUser = member.user.id == state.currentUserId,
                canManage = state.isOwner &&
                    member.user.id != state.currentUserId &&
                    controlsEnabled,
                onMakeOwner = { onMakeOwner(member.user.id) },
                onRemove = { onRemoveMember(member) },
            )
        }
    }
}

@Composable
private fun MemberRow(
    member: CircleMember,
    isCurrentUser: Boolean,
    canManage: Boolean,
    onMakeOwner: () -> Unit,
    onRemove: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Rounded.Person,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                buildString {
                    append(member.user.displayName)
                    if (isCurrentUser) append(" (you)")
                },
                fontWeight = FontWeight.Medium,
            )
            Text(
                if (member.role == CircleRole.OWNER) "Owner" else "Member",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        StatusLabel(
            text = if (member.sharingEnabled) "Sharing" else "Paused",
            color = if (member.sharingEnabled) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        if (canManage) {
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        Icons.Rounded.MoreVert,
                        contentDescription = "Manage ${member.user.displayName}",
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    if (member.role != CircleRole.OWNER) {
                        DropdownMenuItem(
                            text = { Text("Make owner") },
                            onClick = {
                                menuExpanded = false
                                onMakeOwner()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Remove member") },
                        onClick = {
                            menuExpanded = false
                            onRemove()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun InvitationsSection(
    state: CircleManagementUiState,
    controlsEnabled: Boolean,
    onCreate: () -> Unit,
    onRevoke: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Invitations", style = MaterialTheme.typography.titleMedium)
            FilledTonalButton(onClick = onCreate, enabled = controlsEnabled) {
                Icon(Icons.Rounded.GroupAdd, contentDescription = null)
                Text("Invite", modifier = Modifier.padding(start = 8.dp))
            }
        }
        if (state.invitationsLoading) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(16.dp)
                    .size(24.dp),
                strokeWidth = 2.dp,
            )
        } else if (state.invitations.isEmpty()) {
            Text(
                "No invitations",
                modifier = Modifier.padding(vertical = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            state.invitations.forEachIndexed { index, invitation ->
                if (index > 0) HorizontalDivider()
                InvitationRow(
                    invitation = invitation,
                    enabled = controlsEnabled,
                    onRevoke = { onRevoke(invitation.id) },
                )
            }
        }
    }
}

@Composable
private fun InvitationRow(
    invitation: Invitation,
    enabled: Boolean,
    onRevoke: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                "${invitation.useCount} of ${invitation.maxUses} uses",
                fontWeight = FontWeight.Medium,
            )
            Text(
                "Expires ${dateFormatter.format(invitation.expiresAt)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        StatusLabel(
            text = invitation.status.displayName(),
            color = if (invitation.status == InvitationStatus.ACTIVE) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        if (invitation.status == InvitationStatus.ACTIVE) {
            IconButton(onClick = onRevoke, enabled = enabled) {
                Icon(Icons.Rounded.Block, contentDescription = "Revoke invitation")
            }
        }
    }
}

@Composable
private fun CircleExitSection(isOwner: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider()
        TextButton(onClick = onClick, enabled = enabled) {
            Icon(
                if (isOwner) Icons.Rounded.Delete else Icons.Rounded.Close,
                contentDescription = null,
            )
            Text(
                if (isOwner) "Delete circle" else "Leave circle",
                modifier = Modifier.padding(start = 8.dp),
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun CircleInputDialog(
    title: String,
    label: String,
    confirm: String,
    loading: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(label) },
                singleLine = true,
                enabled = !loading,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            FilledTonalButton(
                onClick = { onConfirm(value.trim()) },
                enabled = value.isNotBlank() && !loading,
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .size(16.dp),
                        strokeWidth = 2.dp,
                    )
                }
                Text(confirm)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !loading) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun JoinPreviewDialog(
    pending: PendingCircleJoin,
    loading: Boolean,
    onDismiss: () -> Unit,
    onJoin: (Boolean) -> Unit,
) {
    var shareLocation by remember(pending.token) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Join ${pending.preview.circleName}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("${pending.preview.memberCount} current members")
                Text(
                    "Invitation expires ${dateFormatter.format(pending.preview.expiresAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Share my location", fontWeight = FontWeight.Medium)
                        Text(
                            if (shareLocation) "Start sharing when I join" else "Join with sharing off",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = shareLocation,
                        onCheckedChange = { shareLocation = it },
                        enabled = !loading,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = { onJoin(shareLocation) }, enabled = !loading) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .size(16.dp),
                        strokeWidth = 2.dp,
                    )
                }
                Text("Join circle")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !loading) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun CreateInvitationDialog(
    loading: Boolean,
    onDismiss: () -> Unit,
    onCreate: (Int, Int) -> Unit,
) {
    var days by remember { mutableStateOf("7") }
    var maxUses by remember { mutableStateOf("1") }
    val parsedDays = days.toIntOrNull()
    val parsedUses = maxUses.toIntOrNull()
    val valid = parsedDays != null && parsedUses != null &&
        validInvitationSettings(parsedDays, parsedUses)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create invitation") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = days,
                    onValueChange = { days = it.filter(Char::isDigit).take(2) },
                    label = { Text("Expires in days") },
                    supportingText = { Text("1 to 30 days") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = !loading,
                )
                OutlinedTextField(
                    value = maxUses,
                    onValueChange = { maxUses = it.filter(Char::isDigit).take(3) },
                    label = { Text("Maximum uses") },
                    supportingText = { Text("1 to 100 people") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = !loading,
                )
            }
        },
        confirmButton = {
            FilledTonalButton(
                onClick = { onCreate(requireNotNull(parsedDays), requireNotNull(parsedUses)) },
                enabled = valid && !loading,
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .size(16.dp),
                        strokeWidth = 2.dp,
                    )
                }
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !loading) {
                Text("Cancel")
            }
        },
    )
}

@Suppress("DEPRECATION")
@Composable
private fun InvitationTokenDialog(
    circleName: String,
    token: String,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(token) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Invitation for $circleName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = token,
                    style = MaterialTheme.typography.bodyMedium,
                )
                FilledTonalButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(token))
                        copied = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null)
                    Text(
                        if (copied) "Copied" else "Copy invitation token",
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Done")
            }
        },
    )
}

@Composable
private fun ConfirmationDialog(
    title: String,
    text: String,
    confirm: String,
    destructive: Boolean,
    loading: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !loading) {
                if (loading) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .size(16.dp),
                        strokeWidth = 2.dp,
                    )
                }
                Text(
                    text = confirm,
                    color = if (destructive) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !loading) {
                Text("Cancel")
            }
        },
    )
}

private fun InvitationStatus.displayName(): String = when (this) {
    InvitationStatus.ACTIVE -> "Active"
    InvitationStatus.EXHAUSTED -> "Used"
    InvitationStatus.EXPIRED -> "Expired"
    InvitationStatus.REVOKED -> "Revoked"
}

private val dateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
