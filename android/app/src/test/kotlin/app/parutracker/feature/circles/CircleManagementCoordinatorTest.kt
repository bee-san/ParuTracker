package app.parutracker.feature.circles

import app.parutracker.core.network.ApiFailure
import app.parutracker.core.network.DataOrigin
import app.parutracker.core.network.DataState
import app.parutracker.core.network.MutationResult
import app.parutracker.core.network.model.Circle
import app.parutracker.core.network.model.CircleMember
import app.parutracker.core.network.model.CircleMemberPage
import app.parutracker.core.network.model.CirclePage
import app.parutracker.core.network.model.CircleRole
import app.parutracker.core.network.model.CreatedInvitation
import app.parutracker.core.network.model.Invitation
import app.parutracker.core.network.model.InvitationPage
import app.parutracker.core.network.model.InvitationPreview
import app.parutracker.core.network.model.InvitationStatus
import app.parutracker.core.network.model.PageInfo
import app.parutracker.core.network.model.UserSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class CircleManagementCoordinatorTest {
    private val now = Instant.parse("2026-07-21T12:00:00Z")

    @Test
    fun loadsRealCircleMembersAndInvitations() = runBlocking {
        val source = FakeCircleDataSource(now)
        val coordinator = coordinator(source)

        coordinator.load()
        drain()

        val state = coordinator.uiState.value
        assertEquals(CirclesContentState.READY, state.contentState)
        assertEquals("Household", state.selectedCircle?.name)
        assertEquals(listOf("Ada", "Grace"), state.members.map { it.user.displayName })
        assertEquals(1, state.invitations.size)
        assertTrue(state.isOwner)
    }

    @Test
    fun invitationPreviewJoinsWithExplicitSharingChoice() = runBlocking {
        val source = FakeCircleDataSource(now)
        val coordinator = coordinator(source)
        coordinator.load()
        drain()
        val token = "pti_" + "a".repeat(40)

        coordinator.previewInvitation(token)
        drain()
        assertNotNull(coordinator.uiState.value.pendingJoin)

        coordinator.joinCircle(sharingEnabled = false)
        drain()

        assertEquals(false, source.joinSharingEnabled)
        assertEquals("Joined circle", coordinator.uiState.value.selectedCircle?.name)
        assertFalse(coordinator.uiState.value.selectedCircle!!.membership.sharingEnabled)
    }

    @Test
    fun sharingPauseCommitsRepositoryMemberAndCallback() = runBlocking {
        val source = FakeCircleDataSource(now)
        val coordinator = coordinator(source)
        coordinator.load()
        drain()
        var committed: Boolean? = null

        coordinator.setSharing(false) { committed = it }
        drain()

        assertEquals(false, committed)
        assertFalse(coordinator.uiState.value.selectedCircle!!.membership.sharingEnabled)
        assertFalse(coordinator.uiState.value.members.first().sharingEnabled)
        assertEquals("Location sharing is paused.", coordinator.uiState.value.confirmationMessage)
    }

    @Test
    fun failedSharingPauseKeepsPreviouslyCommittedState() = runBlocking {
        val source = FakeCircleDataSource(now).apply {
            sharingFailure = ApiFailure.Http(500, null, null)
        }
        val coordinator = coordinator(source)
        coordinator.load()
        drain()
        var callbackCalled = false

        coordinator.setSharing(false) { callbackCalled = true }
        drain()

        assertTrue(coordinator.uiState.value.selectedCircle!!.membership.sharingEnabled)
        assertTrue(coordinator.uiState.value.members.first().sharingEnabled)
        assertFalse(callbackCalled)
        assertNotNull(coordinator.uiState.value.errorMessage)
    }

    @Test
    fun creatingInvitationAddsItAndExposesTokenForCopying() = runBlocking {
        val source = FakeCircleDataSource(now)
        val coordinator = coordinator(source)
        coordinator.load()
        drain()

        coordinator.createInvitation(expiresInDays = 7, maxUses = 3)
        drain()

        val state = coordinator.uiState.value
        assertEquals("invitation-created", state.invitations.first().id)
        assertEquals(3, state.invitations.first().maxUses)
        assertEquals("pti_" + "b".repeat(40), state.createdInvitation?.invitationToken)
        assertEquals(now.plusSeconds(7 * 86_400L).minusSeconds(5), source.createdExpiresAt)
        assertEquals(3, source.createdMaxUses)

        coordinator.dismissCreatedInvitation()
        assertEquals(null, coordinator.uiState.value.createdInvitation)
    }

    private fun kotlinx.coroutines.CoroutineScope.coordinator(
        source: CircleManagementDataSource,
    ) = CircleManagementCoordinator(
        dataSource = source,
        scope = this,
        clock = Clock.fixed(now, ZoneOffset.UTC),
    )

    private suspend fun drain() {
        repeat(8) { yield() }
    }

    private class FakeCircleDataSource(private val now: Instant) : CircleManagementDataSource {
        private val owner = member(
            id = "member-1",
            name = "Ada",
            role = CircleRole.OWNER,
            sharing = true,
        )
        private val other = member(
            id = "member-2",
            name = "Grace",
            role = CircleRole.MEMBER,
            sharing = false,
        )
        private val household = circle(
            id = "circle-1",
            name = "Household",
            membership = owner,
            count = 2,
        )
        var joinSharingEnabled: Boolean? = null
        var sharingFailure: ApiFailure? = null
        var createdExpiresAt: Instant? = null
        var createdMaxUses: Int? = null

        override fun circles(): Flow<DataState<CirclePage>> = flowOf(
            DataState.Loading,
            DataState.Data(
                CirclePage(listOf(household), PageInfo(false, null)),
                DataOrigin.NETWORK,
            ),
        )

        override fun members(circleId: String): Flow<DataState<CircleMemberPage>> = flowOf(
            DataState.Loading,
            DataState.Data(
                CircleMemberPage(listOf(owner, other), PageInfo(false, null)),
                DataOrigin.NETWORK,
            ),
        )

        override fun invitations(circleId: String): Flow<DataState<InvitationPage>> = flowOf(
            DataState.Loading,
            DataState.Data(
                InvitationPage(
                    listOf(invitation("invitation-1", circleId)),
                    PageInfo(false, null),
                ),
                DataOrigin.NETWORK,
            ),
        )

        override suspend fun createCircle(name: String): MutationResult<Circle> =
            MutationResult.Success(circle("circle-created", name, owner, 1))

        override suspend fun previewInvitation(
            token: String,
        ): MutationResult<InvitationPreview> = MutationResult.Success(
            InvitationPreview(
                circleId = "circle-joined",
                circleName = "Joined circle",
                memberCount = 3,
                expiresAt = now.plusSeconds(86_400),
            ),
        )

        override suspend fun joinCircle(
            token: String,
            sharingEnabled: Boolean,
        ): MutationResult<Circle> {
            joinSharingEnabled = sharingEnabled
            val membership = owner.copy(
                sharingEnabled = sharingEnabled,
                sharingStartedAt = now.takeIf { sharingEnabled },
            )
            return MutationResult.Success(
                circle("circle-joined", "Joined circle", membership, 4),
            )
        }

        override suspend fun setSharing(
            circleId: String,
            enabled: Boolean,
        ): MutationResult<CircleMember> {
            sharingFailure?.let { return MutationResult.Failure(it) }
            return MutationResult.Success(
                owner.copy(
                    sharingEnabled = enabled,
                    sharingStartedAt = now.takeIf { enabled },
                ),
            )
        }

        override suspend fun createInvitation(
            circleId: String,
            expiresAt: Instant,
            maxUses: Int,
        ): MutationResult<CreatedInvitation> {
            createdExpiresAt = expiresAt
            createdMaxUses = maxUses
            return MutationResult.Success(
                CreatedInvitation(
                    invitation("invitation-created", circleId).copy(
                        expiresAt = expiresAt,
                        maxUses = maxUses,
                    ),
                    "pti_" + "b".repeat(40),
                ),
            )
        }

        override suspend fun revokeInvitation(
            circleId: String,
            invitationId: String,
        ): MutationResult<Unit> = MutationResult.Success(Unit)

        override suspend fun updateMemberRole(
            circleId: String,
            userId: String,
            role: CircleRole,
        ): MutationResult<CircleMember> = MutationResult.Success(other.copy(role = role))

        override suspend fun removeMember(
            circleId: String,
            userId: String,
        ): MutationResult<Unit> = MutationResult.Success(Unit)

        override suspend fun leaveCircle(circleId: String): MutationResult<Unit> =
            MutationResult.Success(Unit)

        override suspend fun deleteCircle(circleId: String): MutationResult<Unit> =
            MutationResult.Success(Unit)

        private fun member(
            id: String,
            name: String,
            role: CircleRole,
            sharing: Boolean,
        ) = CircleMember(
            user = UserSummary(id, name),
            role = role,
            sharingEnabled = sharing,
            sharingStartedAt = now.minusSeconds(3_600).takeIf { sharing },
            joinedAt = now.minusSeconds(7_200),
        )

        private fun circle(
            id: String,
            name: String,
            membership: CircleMember,
            count: Int,
        ) = Circle(
            id = id,
            name = name,
            createdBy = membership.user.id,
            createdAt = now.minusSeconds(7_200),
            membership = membership,
            memberCount = count,
        )

        private fun invitation(id: String, circleId: String) = Invitation(
            id = id,
            circleId = circleId,
            expiresAt = now.plusSeconds(86_400),
            maxUses = 5,
            useCount = 0,
            status = InvitationStatus.ACTIVE,
            createdAt = now.minusSeconds(60),
            createdBy = owner.user.id,
        )
    }
}
