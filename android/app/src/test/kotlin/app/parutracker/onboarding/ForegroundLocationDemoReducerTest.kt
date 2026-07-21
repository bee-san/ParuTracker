package app.parutracker.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundLocationDemoReducerTest {
    @Test
    fun backgroundSettingsUnlockOnlyAfterStartedCaptureIsObserved() {
        var state = ForegroundLocationDemoState.IDLE

        state = ForegroundLocationDemoReducer.reduce(
            state,
            ForegroundLocationDemoEvent.LOCATION_OBSERVED,
        )
        assertEquals(ForegroundLocationDemoState.IDLE, state)
        assertFalse(ForegroundLocationDemoReducer.canOpenBackgroundLocationSettings(state))

        state = ForegroundLocationDemoReducer.reduce(
            state,
            ForegroundLocationDemoEvent.START,
        )
        assertEquals(ForegroundLocationDemoState.CAPTURING, state)
        assertFalse(ForegroundLocationDemoReducer.canOpenBackgroundLocationSettings(state))

        state = ForegroundLocationDemoReducer.reduce(
            state,
            ForegroundLocationDemoEvent.LOCATION_OBSERVED,
        )
        assertEquals(ForegroundLocationDemoState.OBSERVED, state)
        assertTrue(ForegroundLocationDemoReducer.canOpenBackgroundLocationSettings(state))
    }

    @Test
    fun failuresDoNotUnlockSettingsAndCanBeRetried() {
        val failures = listOf(
            ForegroundLocationDemoEvent.PERMISSION_MISSING,
            ForegroundLocationDemoEvent.PROVIDER_UNAVAILABLE,
            ForegroundLocationDemoEvent.TIMED_OUT,
            ForegroundLocationDemoEvent.FAILED,
        )

        failures.forEach { failure ->
            val capturing = ForegroundLocationDemoReducer.reduce(
                ForegroundLocationDemoState.IDLE,
                ForegroundLocationDemoEvent.START,
            )
            val failed = ForegroundLocationDemoReducer.reduce(capturing, failure)

            assertFalse(
                ForegroundLocationDemoReducer.canOpenBackgroundLocationSettings(failed),
            )
            assertEquals(
                ForegroundLocationDemoState.CAPTURING,
                ForegroundLocationDemoReducer.reduce(
                    failed,
                    ForegroundLocationDemoEvent.START,
                ),
            )
        }
    }

    @Test
    fun staleFailureCannotRelockAnObservedCapture() {
        val observed = ForegroundLocationDemoReducer.reduce(
            ForegroundLocationDemoState.CAPTURING,
            ForegroundLocationDemoEvent.LOCATION_OBSERVED,
        )

        assertEquals(
            ForegroundLocationDemoState.OBSERVED,
            ForegroundLocationDemoReducer.reduce(
                observed,
                ForegroundLocationDemoEvent.TIMED_OUT,
            ),
        )
        assertEquals(
            ForegroundLocationDemoState.OBSERVED,
            ForegroundLocationDemoReducer.reduce(
                observed,
                ForegroundLocationDemoEvent.START,
            ),
        )
    }
}
