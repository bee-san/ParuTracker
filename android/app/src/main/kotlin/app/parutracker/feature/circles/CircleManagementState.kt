package app.parutracker.feature.circles

import app.parutracker.core.network.model.Circle
import app.parutracker.core.network.model.CircleMember
import app.parutracker.core.network.model.CreatedInvitation
import app.parutracker.core.network.model.Invitation
import app.parutracker.core.network.model.InvitationPreview

enum class CirclesContentState {
    LOADING,
    READY,
    EMPTY,
    UNAVAILABLE,
}

enum class CircleAction {
    CREATE_CIRCLE,
    PREVIEW_INVITATION,
    JOIN_CIRCLE,
    UPDATE_SHARING,
    CREATE_INVITATION,
    REVOKE_INVITATION,
    UPDATE_MEMBER,
    REMOVE_MEMBER,
    LEAVE_CIRCLE,
    DELETE_CIRCLE,
}

data class PendingCircleJoin(
    val token: String,
    val preview: InvitationPreview,
)

data class CircleManagementUiState(
    val contentState: CirclesContentState = CirclesContentState.LOADING,
    val circles: List<Circle> = emptyList(),
    val selectedCircleId: String? = null,
    val members: List<CircleMember> = emptyList(),
    val invitations: List<Invitation> = emptyList(),
    val membersLoading: Boolean = false,
    val invitationsLoading: Boolean = false,
    val action: CircleAction? = null,
    val pendingJoin: PendingCircleJoin? = null,
    val createdInvitation: CreatedInvitation? = null,
    val isOffline: Boolean = false,
    val errorMessage: String? = null,
    val confirmationMessage: String? = null,
) {
    val selectedCircle: Circle?
        get() = circles.firstOrNull { it.id == selectedCircleId }

    val currentUserId: String?
        get() = selectedCircle?.membership?.user?.id

    val isOwner: Boolean
        get() = selectedCircle?.membership?.role ==
            app.parutracker.core.network.model.CircleRole.OWNER

    val detailsLoading: Boolean
        get() = membersLoading || invitationsLoading
}

internal fun CircleManagementUiState.withUpdatedMember(
    updatedMember: CircleMember,
): CircleManagementUiState {
    val updatedMembers = members.map { member ->
        if (member.user.id == updatedMember.user.id) updatedMember else member
    }
    val updatedCircles = circles.map { circle ->
        if (circle.id == selectedCircleId && circle.membership.user.id == updatedMember.user.id) {
            circle.copy(membership = updatedMember)
        } else {
            circle
        }
    }
    return copy(circles = updatedCircles, members = updatedMembers)
}

internal fun CircleManagementUiState.withRemovedMember(userId: String): CircleManagementUiState =
    copy(
        circles = circles.map { circle ->
            if (circle.id == selectedCircleId) {
                circle.copy(memberCount = (circle.memberCount - 1).coerceAtLeast(1))
            } else {
                circle
            }
        },
        members = members.filterNot { it.user.id == userId },
    )

internal fun normalizedCircleName(value: String): String? =
    value.trim().takeIf { it.length in 1..80 }

internal fun normalizedInvitationToken(value: String): String? {
    val token = value.trim()
    return token.takeIf {
        it.length in 32..256 && it.matches(Regex("^[A-Za-z0-9._~-]+$"))
    }
}

internal fun validInvitationSettings(expiresInDays: Int, maxUses: Int): Boolean =
    expiresInDays in 1..30 && maxUses in 1..100
