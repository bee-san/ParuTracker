package app.parutracker.feature.settings

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.parutracker.core.designsystem.ParuTrackerTheme
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun recordingAndSharingRequireIndependentActions() {
        var trackingRequest: Boolean? = null
        var sharingRequest: Boolean? = null
        compose.setContent {
            ParuTrackerTheme {
                RecordingSharingControls(
                    trackingEnabled = false,
                    sharingEnabled = false,
                    sharingAvailable = true,
                    sharingUpdatePending = false,
                    onTrackingChanged = { trackingRequest = it },
                    onSharingChanged = { sharingRequest = it },
                )
            }
        }

        compose.onNodeWithContentDescription("Record location").assertIsOff()
        compose.onNodeWithContentDescription("Share with circle").assertIsOff()
        compose.onNodeWithContentDescription("Record location")
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle {
            assertEquals(true, trackingRequest)
            assertNull(sharingRequest)
        }
        compose.onNodeWithContentDescription("Share with circle")
            .performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnIdle { assertEquals(true, sharingRequest) }
    }

    @Test
    fun deletionRequiresTypedConfirmation() {
        var confirmed = false
        compose.setContent {
            ParuTrackerTheme {
                DeletionDialog(
                    state = DeletionUiState.AwaitingConfirmation(
                        preview = DeletionPreviewUi(
                            scopeLabel = "All location data",
                            counts = DeletionCountsUi(12, 2, 3, 1, 1, 0),
                            rebuildRequired = true,
                            expiresAt = Instant.parse("2026-07-21T12:15:00Z"),
                            warnings = emptyList(),
                        ),
                    ),
                    currentDeviceId = "device-1",
                    onDismiss = {},
                    onPreview = {},
                    onConfirm = { confirmed = true },
                    onClear = {},
                )
            }
        }

        compose.onNodeWithText("Type DELETE to confirm").performTextInput("DELETE")
        compose.onNodeWithText("Delete permanently").assertIsEnabled().performClick()
        compose.runOnIdle { assertTrue(confirmed) }
    }
}
