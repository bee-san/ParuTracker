package app.parutracker.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionReducerTest {
    private val config = PermissionFlowConfig(activityRecognitionAvailable = true)

    @Test
    fun `android 36 sequences every supported permission`() {
        var state = PermissionFlowState(
            snapshot = PermissionSnapshot(sdkInt = 36),
            config = config,
        )
        assertEquals(PermissionStep.FOREGROUND_LOCATION, state.currentStep)

        state = state.observed(
            state.snapshot.copy(foregroundLocation = LocationGrant.PRECISE),
        )
        assertEquals(PermissionStep.NOTIFICATIONS, state.currentStep)

        state = state.observed(
            state.snapshot.copy(notifications = PermissionGrant.GRANTED),
        )
        assertEquals(PermissionStep.ACTIVITY_RECOGNITION, state.currentStep)

        state = state.observed(
            state.snapshot.copy(activityRecognition = PermissionGrant.GRANTED),
        )
        assertEquals(PermissionStep.BACKGROUND_LOCATION, state.currentStep)

        state = state.observed(
            state.snapshot.copy(backgroundLocation = PermissionGrant.GRANTED),
        )
        assertEquals(PermissionStep.COMPLETE, state.currentStep)
    }

    @Test
    fun `oss flavor omits activity recognition`() {
        val snapshot = PermissionSnapshot(
            sdkInt = 36,
            foregroundLocation = LocationGrant.APPROXIMATE,
            notifications = PermissionGrant.GRANTED,
        )
        assertEquals(
            PermissionStep.BACKGROUND_LOCATION,
            nextStep(snapshot, PermissionFlowConfig(activityRecognitionAvailable = false)),
        )
    }

    @Test
    fun `android 9 omits modern permissions`() {
        val snapshot = PermissionSnapshot(
            sdkInt = 28,
            foregroundLocation = LocationGrant.PRECISE,
        )
        assertEquals(PermissionStep.COMPLETE, nextStep(snapshot, config))
    }

    @Test
    fun `optional denial can be skipped without granting it`() {
        val state = PermissionFlowState(
            snapshot = PermissionSnapshot(
                sdkInt = 36,
                foregroundLocation = LocationGrant.PRECISE,
                notifications = PermissionGrant.DENIED,
            ),
            config = config,
            currentStep = PermissionStep.NOTIFICATIONS,
        )
        val next = PermissionReducer.reduce(state, PermissionAction.SkipCurrent)
        assertTrue(PermissionStep.NOTIFICATIONS in next.skippedSteps)
        assertEquals(PermissionStep.ACTIVITY_RECOGNITION, next.currentStep)
    }

    @Test
    fun `view only path ends the flow without fabricating grants`() {
        val state = PermissionFlowState(
            snapshot = PermissionSnapshot(sdkInt = 36),
            config = config,
        )
        val next = PermissionReducer.reduce(
            state,
            PermissionAction.ContinueWithoutTracking,
        )
        assertTrue(next.viewOnly)
        assertEquals(PermissionStep.COMPLETE, next.currentStep)
        assertEquals(LocationGrant.NOT_REQUESTED, next.snapshot.foregroundLocation)
    }

    private fun PermissionFlowState.observed(
        snapshot: PermissionSnapshot,
    ): PermissionFlowState = PermissionReducer.reduce(
        this,
        PermissionAction.PermissionsObserved(snapshot),
    )
}
