package app.parutracker.feature.places

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.parutracker.core.designsystem.ParuTrackerTheme
import app.parutracker.core.network.model.Position
import app.parutracker.core.network.model.Visit
import app.parutracker.core.network.model.VisitStatus
import java.time.Instant
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlacesComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun suggestedVisitCanBeExplicitlyConfirmed() {
        var confirmed = false
        val start = Instant.parse("2026-07-21T10:00:00Z")
        val visit = Visit(
            id = "visit-1",
            userId = "user-1",
            placeId = null,
            startedAt = start,
            endedAt = start.plusSeconds(1_800),
            durationSeconds = 1_800,
            center = Position(51.5, -0.12),
            radiusMetres = 50.0,
            status = VisitStatus.SUGGESTED,
            confidence = 0.84,
            confidenceFactors = emptyList(),
            name = null,
            manualOverride = false,
            algorithmVersion = "v1",
            updatedAt = start.plusSeconds(1_900),
        )

        compose.setContent {
            ParuTrackerTheme {
                PlacesVisitDialog(
                    state = PlacesVisitEditorState(visit = visit, places = emptyList()),
                    mutationPending = false,
                    onDismiss = {},
                    onNameChange = {},
                    onPlaceSelected = {},
                    onApplyToSimilarChanged = {},
                    onConfirm = { confirmed = true },
                    onDecline = {},
                    onSave = {},
                )
            }
        }

        compose.onNodeWithText("Review suggested visit").assertIsDisplayed()
        compose.onNodeWithText("Confirm").performClick()
        compose.runOnIdle { assertTrue(confirmed) }
    }
}
