package app.parutracker.onboarding

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.parutracker.core.designsystem.ParuTrackerTheme
import app.parutracker.core.model.EnrollmentAction
import app.parutracker.core.model.EnrollmentState
import app.parutracker.core.model.PermissionFlowConfig
import app.parutracker.core.model.PermissionFlowState
import app.parutracker.core.model.PermissionSnapshot
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OnboardingComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun welcomeDisclosureRequiresExplicitSetupAction() {
        var action: EnrollmentAction? = null
        compose.setContent {
            ParuTrackerTheme {
                OnboardingScreen(
                    enrollment = EnrollmentState(),
                    permissions = PermissionFlowState(
                        snapshot = PermissionSnapshot(sdkInt = 35),
                        config = PermissionFlowConfig(activityRecognitionAvailable = true),
                    ),
                    onEnrollmentAction = { action = it },
                    onPermissionsObserved = {},
                    onSkipPermission = {},
                    onContinueViewOnly = {},
                    onFinished = {},
                )
            }
        }

        compose.onNodeWithText("Sharing and recording stay off until you enable them.")
            .assertIsDisplayed()
        compose.onNodeWithText("Set up this device").performClick()
        compose.runOnIdle { assertEquals(EnrollmentAction.Begin, action) }
    }
}
