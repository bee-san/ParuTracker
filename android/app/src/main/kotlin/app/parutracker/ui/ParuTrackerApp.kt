package app.parutracker.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.parutracker.navigation.MainShell
import app.parutracker.onboarding.OnboardingScreen

@Composable
fun ParuTrackerApp(viewModel: MainViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    if (!state.onboardingComplete) {
        OnboardingScreen(
            enrollment = state.enrollment,
            permissions = state.permissions,
            onEnrollmentAction = viewModel::dispatchEnrollment,
            onPermissionsObserved = viewModel::observePermissions,
            onSkipPermission = viewModel::skipPermission,
            onContinueViewOnly = viewModel::continueViewOnly,
            onFinished = viewModel::finishOnboarding,
        )
    } else {
        MainShell(
            state = state,
            onSelectSection = viewModel::selectSection,
            onOpenDiagnostics = viewModel::openDiagnostics,
            onCloseDiagnostics = viewModel::closeDiagnostics,
            onTrackingChanged = viewModel::setTrackingEnabled,
            onSharingCommitted = viewModel::recordSharingEnabled,
            onSharingRequested = viewModel::requestSharingEnabled,
            onResetEnrollment = viewModel::resetEnrollment,
        )
    }
}
