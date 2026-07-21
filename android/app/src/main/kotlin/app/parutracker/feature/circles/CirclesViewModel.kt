package app.parutracker.feature.circles

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parutracker.core.network.ApiFailure
import app.parutracker.core.network.ConnectionFailure
import app.parutracker.core.network.DataState
import app.parutracker.core.network.MutationResult
import app.parutracker.core.network.model.Circle
import app.parutracker.core.network.model.CircleMember
import app.parutracker.core.network.model.CircleMemberPage
import app.parutracker.core.network.model.CirclePage
import app.parutracker.core.network.model.CircleRole
import app.parutracker.core.network.model.CreatedInvitation
import app.parutracker.core.network.model.InvitationPage
import app.parutracker.core.network.model.InvitationPreview
import app.parutracker.data.circles.CirclesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Duration
import javax.inject.Inject

internal interface CircleManagementDataSource {
    fun circles(): Flow<DataState<CirclePage>>
    fun members(circleId: String): Flow<DataState<CircleMemberPage>>
    fun invitations(circleId: String): Flow<DataState<InvitationPage>>
    suspend fun createCircle(name: String): MutationResult<Circle>
    suspend fun previewInvitation(token: String): MutationResult<InvitationPreview>
    suspend fun joinCircle(token: String, sharingEnabled: Boolean): MutationResult<Circle>
    suspend fun setSharing(circleId: String, enabled: Boolean): MutationResult<CircleMember>
    suspend fun createInvitation(
        circleId: String,
        expiresAt: java.time.Instant,
        maxUses: Int,
    ): MutationResult<CreatedInvitation>
    suspend fun revokeInvitation(circleId: String, invitationId: String): MutationResult<Unit>
    suspend fun updateMemberRole(
        circleId: String,
        userId: String,
        role: CircleRole,
    ): MutationResult<CircleMember>
    suspend fun removeMember(circleId: String, userId: String): MutationResult<Unit>
    suspend fun leaveCircle(circleId: String): MutationResult<Unit>
    suspend fun deleteCircle(circleId: String): MutationResult<Unit>
}

private class RepositoryCircleManagementDataSource(
    private val repository: CirclesRepository,
) : CircleManagementDataSource {
    override fun circles(): Flow<DataState<CirclePage>> = repository.circles()

    override fun members(circleId: String): Flow<DataState<CircleMemberPage>> =
        repository.members(circleId)

    override fun invitations(circleId: String): Flow<DataState<InvitationPage>> =
        repository.invitations(circleId)

    override suspend fun createCircle(name: String): MutationResult<Circle> =
        repository.createCircle(name)

    override suspend fun previewInvitation(token: String): MutationResult<InvitationPreview> =
        repository.previewInvitation(token)

    override suspend fun joinCircle(
        token: String,
        sharingEnabled: Boolean,
    ): MutationResult<Circle> = repository.joinCircle(token, sharingEnabled)

    override suspend fun setSharing(
        circleId: String,
        enabled: Boolean,
    ): MutationResult<CircleMember> = repository.setSharing(circleId, enabled)

    override suspend fun createInvitation(
        circleId: String,
        expiresAt: java.time.Instant,
        maxUses: Int,
    ): MutationResult<CreatedInvitation> =
        repository.createInvitation(circleId, expiresAt, maxUses)

    override suspend fun revokeInvitation(
        circleId: String,
        invitationId: String,
    ): MutationResult<Unit> = repository.revokeInvitation(circleId, invitationId)

    override suspend fun updateMemberRole(
        circleId: String,
        userId: String,
        role: CircleRole,
    ): MutationResult<CircleMember> = repository.updateMemberRole(circleId, userId, role)

    override suspend fun removeMember(
        circleId: String,
        userId: String,
    ): MutationResult<Unit> = repository.removeMember(circleId, userId)

    override suspend fun leaveCircle(circleId: String): MutationResult<Unit> =
        repository.leaveCircle(circleId)

    override suspend fun deleteCircle(circleId: String): MutationResult<Unit> =
        repository.deleteCircle(circleId)
}

@HiltViewModel
class CirclesViewModel @Inject constructor(
    repository: CirclesRepository,
) : ViewModel() {
    private val coordinator = CircleManagementCoordinator(
        dataSource = RepositoryCircleManagementDataSource(repository),
        scope = viewModelScope,
    )

    val uiState: StateFlow<CircleManagementUiState> = coordinator.uiState

    fun load() = coordinator.load()
    fun refresh() = coordinator.refresh()
    fun selectCircle(circleId: String) = coordinator.selectCircle(circleId)
    fun createCircle(name: String) = coordinator.createCircle(name)
    fun previewInvitation(token: String) = coordinator.previewInvitation(token)
    fun dismissJoinPreview() = coordinator.dismissJoinPreview()
    fun joinCircle(sharingEnabled: Boolean) = coordinator.joinCircle(sharingEnabled)
    fun setSharing(enabled: Boolean, onCommitted: (Boolean) -> Unit = {}) =
        coordinator.setSharing(enabled, onCommitted)
    fun createInvitation(expiresInDays: Int, maxUses: Int) =
        coordinator.createInvitation(expiresInDays, maxUses)
    fun revokeInvitation(invitationId: String) =
        coordinator.revokeInvitation(invitationId)
    fun makeOwner(userId: String) = coordinator.makeOwner(userId)
    fun removeMember(userId: String) = coordinator.removeMember(userId)
    fun leaveCircle() = coordinator.leaveCircle()
    fun deleteCircle() = coordinator.deleteCircle()
    fun dismissCreatedInvitation() = coordinator.dismissCreatedInvitation()
    fun dismissMessage() = coordinator.dismissMessage()
}

internal class CircleManagementCoordinator(
    private val dataSource: CircleManagementDataSource,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val mutableState = MutableStateFlow(CircleManagementUiState())
    val uiState: StateFlow<CircleManagementUiState> = mutableState.asStateFlow()

    private var loaded = false
    private var circlesJob: Job? = null
    private var membersJob: Job? = null
    private var invitationsJob: Job? = null
    private var actionJob: Job? = null

    fun load() {
        if (!loaded) {
            loaded = true
            loadCircles()
        } else {
            refresh()
        }
    }

    fun refresh() {
        loadCircles()
    }

    fun selectCircle(circleId: String) {
        if (mutableState.value.circles.none { it.id == circleId }) return
        if (mutableState.value.selectedCircleId == circleId) return
        mutableState.update {
            it.copy(
                selectedCircleId = circleId,
                members = emptyList(),
                invitations = emptyList(),
                errorMessage = null,
                confirmationMessage = null,
                isOffline = false,
            )
        }
        loadDetails(circleId)
    }

    fun createCircle(rawName: String) {
        val name = normalizedCircleName(rawName)
        if (name == null) {
            showError("Circle names must be between 1 and 80 characters.")
            return
        }
        launchAction(CircleAction.CREATE_CIRCLE) {
            when (val result = dataSource.createCircle(name)) {
                is MutationResult.Success -> {
                    val circle = result.value
                    mutableState.update {
                        it.copy(
                            circles = (it.circles.filterNot { item -> item.id == circle.id } + circle)
                                .sortedBy { item -> item.name.lowercase() },
                            selectedCircleId = circle.id,
                            members = listOf(circle.membership),
                            invitations = emptyList(),
                            contentState = CirclesContentState.READY,
                            action = null,
                            isOffline = false,
                            errorMessage = null,
                            confirmationMessage = "${circle.name} was created.",
                        )
                    }
                    loadDetails(circle.id)
                }
                is MutationResult.Failure -> finishActionWithFailure(result.failure)
            }
        }
    }

    fun previewInvitation(rawToken: String) {
        val token = normalizedInvitationToken(rawToken)
        if (token == null) {
            showError("Enter a complete invitation token.")
            return
        }
        launchAction(CircleAction.PREVIEW_INVITATION) {
            when (val result = dataSource.previewInvitation(token)) {
                is MutationResult.Success -> mutableState.update {
                    it.copy(
                        action = null,
                        pendingJoin = PendingCircleJoin(token, result.value),
                        isOffline = false,
                        errorMessage = null,
                    )
                }
                is MutationResult.Failure -> finishActionWithFailure(result.failure)
            }
        }
    }

    fun dismissJoinPreview() {
        if (mutableState.value.action == CircleAction.JOIN_CIRCLE) return
        mutableState.update { it.copy(pendingJoin = null) }
    }

    fun joinCircle(sharingEnabled: Boolean) {
        val pending = mutableState.value.pendingJoin ?: return
        launchAction(CircleAction.JOIN_CIRCLE) {
            when (val result = dataSource.joinCircle(pending.token, sharingEnabled)) {
                is MutationResult.Success -> {
                    val circle = result.value
                    mutableState.update {
                        it.copy(
                            circles = (it.circles.filterNot { item -> item.id == circle.id } + circle)
                                .sortedBy { item -> item.name.lowercase() },
                            selectedCircleId = circle.id,
                            members = listOf(circle.membership),
                            invitations = emptyList(),
                            contentState = CirclesContentState.READY,
                            action = null,
                            pendingJoin = null,
                            isOffline = false,
                            errorMessage = null,
                            confirmationMessage = "You joined ${circle.name}.",
                        )
                    }
                    loadDetails(circle.id)
                }
                is MutationResult.Failure -> finishActionWithFailure(result.failure)
            }
        }
    }

    fun setSharing(enabled: Boolean, onCommitted: (Boolean) -> Unit = {}) {
        val circle = mutableState.value.selectedCircle ?: return
        if (circle.membership.sharingEnabled == enabled) return
        launchAction(CircleAction.UPDATE_SHARING) {
            when (val result = dataSource.setSharing(circle.id, enabled)) {
                is MutationResult.Success -> {
                    mutableState.value = mutableState.value
                        .withUpdatedMember(result.value)
                        .copy(
                            action = null,
                            isOffline = false,
                            errorMessage = null,
                            confirmationMessage = if (enabled) {
                                "Location sharing is on."
                            } else {
                                "Location sharing is paused."
                            },
                        )
                    onCommitted(enabled)
                }
                is MutationResult.Failure -> finishActionWithFailure(result.failure)
            }
        }
    }

    fun createInvitation(expiresInDays: Int, maxUses: Int) {
        val circle = mutableState.value.selectedCircle ?: return
        if (!mutableState.value.isOwner) return
        if (!validInvitationSettings(expiresInDays, maxUses)) {
            showError("Invitations can last 1 to 30 days and allow 1 to 100 uses.")
            return
        }
        val expiresAt = clock.instant()
            .plus(Duration.ofDays(expiresInDays.toLong()))
            .minusSeconds(5)
        launchAction(CircleAction.CREATE_INVITATION) {
            when (
                val result = dataSource.createInvitation(circle.id, expiresAt, maxUses)
            ) {
                is MutationResult.Success -> mutableState.update {
                    it.copy(
                        invitations = listOf(result.value.invitation) +
                            it.invitations.filterNot { invitation ->
                                invitation.id == result.value.invitation.id
                            },
                        createdInvitation = result.value,
                        action = null,
                        isOffline = false,
                        errorMessage = null,
                        confirmationMessage = null,
                    )
                }
                is MutationResult.Failure -> finishActionWithFailure(result.failure)
            }
        }
    }

    fun revokeInvitation(invitationId: String) {
        val circle = mutableState.value.selectedCircle ?: return
        if (!mutableState.value.isOwner) return
        launchAction(CircleAction.REVOKE_INVITATION) {
            when (val result = dataSource.revokeInvitation(circle.id, invitationId)) {
                is MutationResult.Success -> mutableState.update {
                    it.copy(
                        invitations = it.invitations.filterNot { invitation ->
                            invitation.id == invitationId
                        },
                        action = null,
                        isOffline = false,
                        errorMessage = null,
                        confirmationMessage = "Invitation revoked.",
                    )
                }
                is MutationResult.Failure -> finishActionWithFailure(result.failure)
            }
        }
    }

    fun makeOwner(userId: String) {
        val circle = mutableState.value.selectedCircle ?: return
        if (!canManageMember(userId)) return
        launchAction(CircleAction.UPDATE_MEMBER) {
            when (
                val result = dataSource.updateMemberRole(circle.id, userId, CircleRole.OWNER)
            ) {
                is MutationResult.Success -> {
                    mutableState.value = mutableState.value
                        .withUpdatedMember(result.value)
                        .copy(
                            action = null,
                            isOffline = false,
                            errorMessage = null,
                            confirmationMessage = "${result.value.user.displayName} is now an owner.",
                        )
                }
                is MutationResult.Failure -> finishActionWithFailure(result.failure)
            }
        }
    }

    fun removeMember(userId: String) {
        val circle = mutableState.value.selectedCircle ?: return
        if (!canManageMember(userId)) return
        val name = mutableState.value.members
            .firstOrNull { it.user.id == userId }
            ?.user
            ?.displayName
            ?: "Member"
        launchAction(CircleAction.REMOVE_MEMBER) {
            when (val result = dataSource.removeMember(circle.id, userId)) {
                is MutationResult.Success -> {
                    mutableState.value = mutableState.value
                        .withRemovedMember(userId)
                        .copy(
                            action = null,
                            isOffline = false,
                            errorMessage = null,
                            confirmationMessage = "$name was removed.",
                        )
                }
                is MutationResult.Failure -> finishActionWithFailure(result.failure)
            }
        }
    }

    fun leaveCircle() {
        val circle = mutableState.value.selectedCircle ?: return
        launchAction(CircleAction.LEAVE_CIRCLE) {
            when (val result = dataSource.leaveCircle(circle.id)) {
                is MutationResult.Success -> removeSelectedCircle(
                    circle = circle,
                    confirmation = "You left ${circle.name}.",
                )
                is MutationResult.Failure -> finishActionWithFailure(result.failure)
            }
        }
    }

    fun deleteCircle() {
        val circle = mutableState.value.selectedCircle ?: return
        if (!mutableState.value.isOwner) return
        launchAction(CircleAction.DELETE_CIRCLE) {
            when (val result = dataSource.deleteCircle(circle.id)) {
                is MutationResult.Success -> removeSelectedCircle(
                    circle = circle,
                    confirmation = "${circle.name} was deleted.",
                )
                is MutationResult.Failure -> finishActionWithFailure(result.failure)
            }
        }
    }

    fun dismissCreatedInvitation() {
        mutableState.update { it.copy(createdInvitation = null) }
    }

    fun dismissMessage() {
        mutableState.update { it.copy(errorMessage = null, confirmationMessage = null) }
    }

    private fun loadCircles() {
        circlesJob?.cancel()
        circlesJob = scope.launch {
            dataSource.circles()
                .catch { error -> finishReadWithFailure(error.toApiFailure()) }
                .collect { result ->
                    when (result) {
                        DataState.Loading -> mutableState.update {
                            it.copy(
                                contentState = if (it.circles.isEmpty()) {
                                    CirclesContentState.LOADING
                                } else {
                                    it.contentState
                                },
                                errorMessage = null,
                            )
                        }
                        is DataState.Data -> applyCircles(result.value)
                        is DataState.Offline -> finishReadWithFailure(
                            result.failure,
                            offline = true,
                        )
                        is DataState.Error -> finishReadWithFailure(result.failure)
                    }
                }
        }
    }

    private fun applyCircles(page: CirclePage) {
        val previousSelection = mutableState.value.selectedCircleId
        val selectedCircleId = previousSelection
            ?.takeIf { selected -> page.data.any { it.id == selected } }
            ?: page.data.firstOrNull()?.id
        val selectionChanged = selectedCircleId != previousSelection
        mutableState.update {
            it.copy(
                circles = page.data,
                selectedCircleId = selectedCircleId,
                members = if (selectionChanged) emptyList() else it.members,
                invitations = if (selectionChanged) emptyList() else it.invitations,
                contentState = if (page.data.isEmpty()) {
                    CirclesContentState.EMPTY
                } else {
                    CirclesContentState.READY
                },
                isOffline = false,
                errorMessage = null,
            )
        }
        if (selectedCircleId == null) {
            membersJob?.cancel()
            invitationsJob?.cancel()
            mutableState.update {
                it.copy(membersLoading = false, invitationsLoading = false)
            }
        } else {
            loadDetails(selectedCircleId)
        }
    }

    private fun loadDetails(circleId: String) {
        mutableState.update { it.copy(isOffline = false) }
        loadMembers(circleId)
        if (mutableState.value.selectedCircle?.membership?.role == CircleRole.OWNER) {
            loadInvitations(circleId)
        } else {
            invitationsJob?.cancel()
            mutableState.update {
                it.copy(invitations = emptyList(), invitationsLoading = false)
            }
        }
    }

    private fun loadMembers(circleId: String) {
        membersJob?.cancel()
        membersJob = scope.launch {
            dataSource.members(circleId)
                .catch { error -> finishMembersWithFailure(circleId, error.toApiFailure()) }
                .collect { result ->
                    if (mutableState.value.selectedCircleId != circleId) return@collect
                    when (result) {
                        DataState.Loading -> mutableState.update {
                            it.copy(membersLoading = true)
                        }
                        is DataState.Data -> mutableState.update {
                            it.copy(
                                members = result.value.data,
                                membersLoading = false,
                            )
                        }
                        is DataState.Offline -> finishMembersWithFailure(
                            circleId,
                            result.failure,
                            offline = true,
                        )
                        is DataState.Error -> finishMembersWithFailure(circleId, result.failure)
                    }
                }
        }
    }

    private fun loadInvitations(circleId: String) {
        invitationsJob?.cancel()
        invitationsJob = scope.launch {
            dataSource.invitations(circleId)
                .catch { error -> finishInvitationsWithFailure(circleId, error.toApiFailure()) }
                .collect { result ->
                    if (mutableState.value.selectedCircleId != circleId) return@collect
                    when (result) {
                        DataState.Loading -> mutableState.update {
                            it.copy(invitationsLoading = true)
                        }
                        is DataState.Data -> mutableState.update {
                            it.copy(
                                invitations = result.value.data,
                                invitationsLoading = false,
                            )
                        }
                        is DataState.Offline -> finishInvitationsWithFailure(
                            circleId,
                            result.failure,
                            offline = true,
                        )
                        is DataState.Error -> finishInvitationsWithFailure(
                            circleId,
                            result.failure,
                        )
                    }
                }
        }
    }

    private fun removeSelectedCircle(circle: Circle, confirmation: String) {
        val remaining = mutableState.value.circles.filterNot { it.id == circle.id }
        val nextCircleId = remaining.firstOrNull()?.id
        mutableState.update {
            it.copy(
                circles = remaining,
                selectedCircleId = nextCircleId,
                members = emptyList(),
                invitations = emptyList(),
                contentState = if (remaining.isEmpty()) {
                    CirclesContentState.EMPTY
                } else {
                    CirclesContentState.READY
                },
                action = null,
                isOffline = false,
                errorMessage = null,
                confirmationMessage = confirmation,
            )
        }
        if (nextCircleId != null) loadDetails(nextCircleId)
    }

    private fun canManageMember(userId: String): Boolean =
        mutableState.value.isOwner &&
            userId != mutableState.value.currentUserId &&
            mutableState.value.members.any { it.user.id == userId }

    private fun launchAction(action: CircleAction, block: suspend () -> Unit) {
        if (mutableState.value.action != null) return
        actionJob?.cancel()
        mutableState.update {
            it.copy(
                action = action,
                errorMessage = null,
                confirmationMessage = null,
            )
        }
        actionJob = scope.launch {
            try {
                block()
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                finishActionWithFailure(error.toApiFailure())
            }
        }
    }

    private fun finishActionWithFailure(failure: ApiFailure) {
        mutableState.update {
            it.copy(
                action = null,
                isOffline = failure is ApiFailure.Connection,
                errorMessage = failure.circleMessage(),
            )
        }
    }

    private fun finishReadWithFailure(failure: ApiFailure, offline: Boolean = false) {
        mutableState.update {
            it.copy(
                contentState = if (it.circles.isEmpty()) {
                    CirclesContentState.UNAVAILABLE
                } else {
                    it.contentState
                },
                isOffline = offline || failure is ApiFailure.Connection,
                errorMessage = failure.circleMessage(),
            )
        }
    }

    private fun finishMembersWithFailure(
        circleId: String,
        failure: ApiFailure,
        offline: Boolean = false,
    ) {
        if (mutableState.value.selectedCircleId != circleId) return
        mutableState.update {
            it.copy(
                membersLoading = false,
                isOffline = offline || failure is ApiFailure.Connection,
                errorMessage = failure.circleMessage(),
            )
        }
    }

    private fun finishInvitationsWithFailure(
        circleId: String,
        failure: ApiFailure,
        offline: Boolean = false,
    ) {
        if (mutableState.value.selectedCircleId != circleId) return
        mutableState.update {
            it.copy(
                invitationsLoading = false,
                isOffline = offline || failure is ApiFailure.Connection,
                errorMessage = failure.circleMessage(),
            )
        }
    }

    private fun showError(message: String) {
        mutableState.update {
            it.copy(errorMessage = message, confirmationMessage = null)
        }
    }
}

private inline fun MutableStateFlow<CircleManagementUiState>.update(
    transform: (CircleManagementUiState) -> CircleManagementUiState,
) {
    value = transform(value)
}

private fun Throwable.toApiFailure(): ApiFailure {
    if (this is CancellationException) throw this
    return ApiFailure.InvalidResponse(this)
}

internal fun ApiFailure.circleMessage(): String = when (this) {
    ApiFailure.NoActiveSession -> "Connect to a server to manage circles."
    ApiFailure.MissingScopedToken -> "Your device token is unavailable. Enroll this device again."
    ApiFailure.SessionAuthenticationFailed -> "Your session is no longer authorized."
    is ApiFailure.Http -> problem?.title ?: when (status) {
        400, 422 -> "Check the entered details and try again."
        401 -> "Your session is no longer authorized."
        403 -> "You do not have permission to make this change."
        404 -> "This circle or invitation is no longer available."
        409 -> "That change conflicts with the current circle state."
        429 -> "The server is busy. Try again shortly."
        else -> "The server could not complete the circle request."
    }
    is ApiFailure.Connection -> when (failure) {
        ConnectionFailure.CertificateRejected -> "The server certificate was rejected."
        ConnectionFailure.HostUnreachable -> "The server is unreachable."
        ConnectionFailure.InsecureHttpBlocked -> "Android blocked the insecure server connection."
        is ConnectionFailure.InvalidPayload -> "The server returned invalid circle data."
        is ConnectionFailure.Transport -> "The server connection was interrupted."
    }
    is ApiFailure.InvalidResponse -> "The server returned invalid circle data."
}
