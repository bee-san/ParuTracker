package app.parutracker.onboarding

enum class ForegroundLocationDemoState {
    IDLE,
    CAPTURING,
    OBSERVED,
    PERMISSION_MISSING,
    PROVIDER_UNAVAILABLE,
    TIMED_OUT,
    FAILED,
}

enum class ForegroundLocationDemoEvent {
    START,
    LOCATION_OBSERVED,
    PERMISSION_MISSING,
    PROVIDER_UNAVAILABLE,
    TIMED_OUT,
    FAILED,
}

object ForegroundLocationDemoReducer {
    fun reduce(
        state: ForegroundLocationDemoState,
        event: ForegroundLocationDemoEvent,
    ): ForegroundLocationDemoState = when {
        event == ForegroundLocationDemoEvent.START &&
            state != ForegroundLocationDemoState.OBSERVED ->
            ForegroundLocationDemoState.CAPTURING
        state != ForegroundLocationDemoState.CAPTURING -> state
        event == ForegroundLocationDemoEvent.LOCATION_OBSERVED ->
            ForegroundLocationDemoState.OBSERVED
        event == ForegroundLocationDemoEvent.PERMISSION_MISSING ->
            ForegroundLocationDemoState.PERMISSION_MISSING
        event == ForegroundLocationDemoEvent.PROVIDER_UNAVAILABLE ->
            ForegroundLocationDemoState.PROVIDER_UNAVAILABLE
        event == ForegroundLocationDemoEvent.TIMED_OUT ->
            ForegroundLocationDemoState.TIMED_OUT
        event == ForegroundLocationDemoEvent.FAILED ->
            ForegroundLocationDemoState.FAILED
        else -> state
    }

    fun canOpenBackgroundLocationSettings(state: ForegroundLocationDemoState): Boolean =
        state == ForegroundLocationDemoState.OBSERVED
}
