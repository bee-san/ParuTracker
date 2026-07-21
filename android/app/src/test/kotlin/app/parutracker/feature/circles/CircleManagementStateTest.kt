package app.parutracker.feature.circles

import app.parutracker.core.network.model.Circle
import app.parutracker.core.network.model.CircleMember
import app.parutracker.core.network.model.CircleRole
import app.parutracker.core.network.model.UserSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class CircleManagementStateTest {
    @Test
    fun sharingUpdateChangesMembershipAndMemberRowTogether() {
        val original = member(sharing = true)
        val state = CircleManagementUiState(
            circles = listOf(circle(original)),
            selectedCircleId = "circle-1",
            members = listOf(original),
        )
        val paused = original.copy(sharingEnabled = false, sharingStartedAt = null)

        val updated = state.withUpdatedMember(paused)

        assertFalse(updated.selectedCircle!!.membership.sharingEnabled)
        assertFalse(updated.members.single().sharingEnabled)
    }

    @Test
    fun memberRemovalUpdatesCountAndRows() {
        val owner = member()
        val second = member(
            id = "member-2",
            name = "Grace",
            role = CircleRole.MEMBER,
        )
        val state = CircleManagementUiState(
            circles = listOf(circle(owner).copy(memberCount = 2)),
            selectedCircleId = "circle-1",
            members = listOf(owner, second),
        )

        val updated = state.withRemovedMember("member-2")

        assertEquals(1, updated.selectedCircle?.memberCount)
        assertEquals(listOf("member-1"), updated.members.map { it.user.id })
    }

    @Test
    fun validatesNamesTokensAndInvitationLimits() {
        val token = "pti_" + "a".repeat(40)

        assertEquals("Household", normalizedCircleName("  Household  "))
        assertNull(normalizedCircleName(" ".repeat(4)))
        assertNull(normalizedCircleName("a".repeat(81)))
        assertEquals(token, normalizedInvitationToken(token))
        assertNull(normalizedInvitationToken("short"))
        assertTrue(validInvitationSettings(30, 100))
        assertFalse(validInvitationSettings(31, 1))
        assertFalse(validInvitationSettings(7, 0))
    }

    private fun member(
        id: String = "member-1",
        name: String = "Ada",
        role: CircleRole = CircleRole.OWNER,
        sharing: Boolean = true,
    ) = CircleMember(
        user = UserSummary(id, name),
        role = role,
        sharingEnabled = sharing,
        sharingStartedAt = Instant.parse("2026-07-21T11:00:00Z").takeIf { sharing },
        joinedAt = Instant.parse("2026-07-20T12:00:00Z"),
    )

    private fun circle(membership: CircleMember) = Circle(
        id = "circle-1",
        name = "Household",
        createdBy = "member-1",
        createdAt = Instant.parse("2026-07-20T12:00:00Z"),
        membership = membership,
        memberCount = 1,
    )
}
