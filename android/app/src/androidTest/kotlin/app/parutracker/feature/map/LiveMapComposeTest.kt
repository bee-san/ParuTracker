package app.parutracker.feature.map

import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.parutracker.core.designsystem.ParuTrackerTheme
import app.parutracker.core.model.ActivityType
import app.parutracker.core.model.Coordinate
import app.parutracker.core.model.Freshness
import app.parutracker.core.model.MemberLocation
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveMapComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun staleMemberIsNeverPresentedAsLive() {
        val now = Instant.parse("2026-07-21T12:10:00Z")
        val member = LiveMapMember(
            id = "member-1",
            displayName = "Ada",
            sharingEnabled = true,
            location = MemberLocation(
                id = "member-1",
                displayName = "Ada",
                coordinate = Coordinate(51.5, -0.12),
                capturedAt = now.minusSeconds(600),
                accuracyMetres = 18f,
                activity = ActivityType.WALKING,
                activityConfidence = 0.72f,
                batteryPercent = 48,
                isCharging = false,
                freshness = Freshness.STALE,
            ),
        )
        val state = LiveMapUiState(
            contentState = LiveMapContentState.READY,
            circles = listOf(LiveMapCircle("circle-1", "Household")),
            selectedCircleId = "circle-1",
            members = listOf(member),
            selectedMemberId = member.id,
            now = now,
        )

        compose.setContent {
            ParuTrackerTheme {
                MemberPanel(state = state, onSelectMember = {}, modifier = Modifier)
            }
        }

        compose.onNodeWithText("Stale").assertIsDisplayed()
        compose.onNodeWithText("10 min ago").assertIsDisplayed()
        compose.onNodeWithText("18 m").assertIsDisplayed()
    }
}
