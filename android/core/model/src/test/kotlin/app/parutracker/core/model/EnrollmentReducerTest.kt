package app.parutracker.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class EnrollmentReducerTest {
    @Test
    fun `valid server and credentials advance deterministically`() {
        var state = EnrollmentReducer.reduce(EnrollmentState(), EnrollmentAction.Begin)
        state = EnrollmentReducer.reduce(
            state,
            EnrollmentAction.ServerChanged("tracker.example.com/"),
        )
        state = EnrollmentReducer.reduce(state, EnrollmentAction.SubmitServer)
        assertEquals(EnrollmentStage.SERVER, state.stage)
        assertEquals("https://tracker.example.com", state.normalizedServerUrl)
        assertEquals(true, state.isSubmitting)
        state = EnrollmentReducer.reduce(
            state,
            EnrollmentAction.ServerVerified("0.1.0"),
        )
        assertEquals(EnrollmentStage.CREDENTIALS, state.stage)

        state = EnrollmentReducer.reduce(state, EnrollmentAction.CodeChanged("AB CD 12 34"))
        state = EnrollmentReducer.reduce(
            state,
            EnrollmentAction.DeviceNameChanged("Pixel"),
        )
        state = EnrollmentReducer.reduce(state, EnrollmentAction.SubmitCredentials)
        assertEquals(EnrollmentStage.CREDENTIALS, state.stage)
        assertEquals(true, state.isSubmitting)
        state = EnrollmentReducer.reduce(state, EnrollmentAction.EnrollmentSucceeded)
        assertEquals(EnrollmentStage.PERMISSIONS, state.stage)
        assertEquals("ABCD1234", state.enrollmentCode)
    }

    @Test
    fun `missing code does not advance`() {
        val state = EnrollmentReducer.reduce(
            EnrollmentState(stage = EnrollmentStage.CREDENTIALS, deviceName = "Phone"),
            EnrollmentAction.SubmitCredentials,
        )
        assertEquals(EnrollmentStage.CREDENTIALS, state.stage)
        assertEquals(EnrollmentError.MISSING_CODE, state.validationError)
    }

    @Test
    fun `server and enrollment failures remain on their current steps`() {
        var state = EnrollmentState(
            stage = EnrollmentStage.SERVER,
            serverInput = "https://tracker.example",
        )
        state = EnrollmentReducer.reduce(state, EnrollmentAction.SubmitServer)
        state = EnrollmentReducer.reduce(
            state,
            EnrollmentAction.ServerVerificationFailed(
                EnrollmentError.CERTIFICATE_REJECTED,
            ),
        )
        assertEquals(EnrollmentStage.SERVER, state.stage)
        assertEquals(EnrollmentError.CERTIFICATE_REJECTED, state.validationError)
        assertEquals(false, state.isSubmitting)

        state = state.copy(
            stage = EnrollmentStage.CREDENTIALS,
            enrollmentCode = "ABCD1234",
            deviceName = "Phone",
        )
        state = EnrollmentReducer.reduce(state, EnrollmentAction.SubmitCredentials)
        state = EnrollmentReducer.reduce(
            state,
            EnrollmentAction.EnrollmentFailed(EnrollmentError.ENROLLMENT_REJECTED),
        )
        assertEquals(EnrollmentStage.CREDENTIALS, state.stage)
        assertEquals(EnrollmentError.ENROLLMENT_REJECTED, state.validationError)
    }
}
