package app.parutracker.core.model

enum class LocationGrant {
    NOT_REQUESTED,
    DENIED,
    BLOCKED,
    APPROXIMATE,
    PRECISE,
}

enum class PermissionGrant {
    NOT_REQUESTED,
    DENIED,
    BLOCKED,
    GRANTED,
}

data class PermissionSnapshot(
    val sdkInt: Int,
    val foregroundLocation: LocationGrant = LocationGrant.NOT_REQUESTED,
    val notifications: PermissionGrant = PermissionGrant.NOT_REQUESTED,
    val activityRecognition: PermissionGrant = PermissionGrant.NOT_REQUESTED,
    val backgroundLocation: PermissionGrant = PermissionGrant.NOT_REQUESTED,
)

data class PermissionFlowConfig(
    val activityRecognitionAvailable: Boolean,
)

enum class PermissionStep {
    FOREGROUND_LOCATION,
    NOTIFICATIONS,
    ACTIVITY_RECOGNITION,
    BACKGROUND_LOCATION,
    COMPLETE,
}

data class PermissionFlowState(
    val snapshot: PermissionSnapshot,
    val config: PermissionFlowConfig,
    val currentStep: PermissionStep = nextStep(snapshot, config),
    val viewOnly: Boolean = false,
    val skippedSteps: Set<PermissionStep> = emptySet(),
)

sealed interface PermissionAction {
    data class PermissionsObserved(val snapshot: PermissionSnapshot) : PermissionAction
    data object SkipCurrent : PermissionAction
    data object ContinueWithoutTracking : PermissionAction
}

object PermissionReducer {
    fun reduce(state: PermissionFlowState, action: PermissionAction): PermissionFlowState {
        return when (action) {
            is PermissionAction.PermissionsObserved -> state.copy(
                snapshot = action.snapshot,
                currentStep = if (state.viewOnly) {
                    PermissionStep.COMPLETE
                } else {
                    nextStep(action.snapshot, state.config, state.skippedSteps)
                },
            )
            PermissionAction.SkipCurrent -> {
                val skipped = state.skippedSteps + state.currentStep
                state.copy(
                    skippedSteps = skipped,
                    currentStep = nextStep(state.snapshot, state.config, skipped),
                )
            }
            PermissionAction.ContinueWithoutTracking -> state.copy(
                currentStep = PermissionStep.COMPLETE,
                viewOnly = true,
            )
        }
    }
}

fun nextStep(
    snapshot: PermissionSnapshot,
    config: PermissionFlowConfig,
    skippedSteps: Set<PermissionStep> = emptySet(),
): PermissionStep {
    if (
        PermissionStep.FOREGROUND_LOCATION !in skippedSteps &&
        snapshot.foregroundLocation !in setOf(LocationGrant.APPROXIMATE, LocationGrant.PRECISE)
    ) {
        return PermissionStep.FOREGROUND_LOCATION
    }
    if (
        PermissionStep.NOTIFICATIONS !in skippedSteps &&
        snapshot.sdkInt >= 33 &&
        snapshot.notifications != PermissionGrant.GRANTED
    ) {
        return PermissionStep.NOTIFICATIONS
    }
    if (
        PermissionStep.ACTIVITY_RECOGNITION !in skippedSteps &&
        snapshot.sdkInt >= 29 &&
        config.activityRecognitionAvailable &&
        snapshot.activityRecognition != PermissionGrant.GRANTED
    ) {
        return PermissionStep.ACTIVITY_RECOGNITION
    }
    if (
        PermissionStep.BACKGROUND_LOCATION !in skippedSteps &&
        snapshot.sdkInt >= 29 &&
        snapshot.backgroundLocation != PermissionGrant.GRANTED
    ) {
        return PermissionStep.BACKGROUND_LOCATION
    }
    return PermissionStep.COMPLETE
}
