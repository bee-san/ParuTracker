package app.parutracker.onboarding

import app.parutracker.core.model.EnrollmentAction
import app.parutracker.core.model.EnrollmentReducer
import app.parutracker.core.model.EnrollmentStage
import app.parutracker.core.model.EnrollmentState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnrollmentQrPayloadParserTest {
    @Test
    fun validPayloadNormalizesServerAndFillsBothEnrollmentFields() {
        val result = EnrollmentQrPayloadParser.parse(
            "parutracker://enroll?v=1&" +
                "server=https%3A%2F%2FTracker.Example.com%3A443%2F&code=ABCD-1234",
        )

        val payload = (result as EnrollmentQrParseResult.Valid).payload
        assertEquals("https://tracker.example.com", payload.serverUrl)
        assertEquals("ABCD-1234", payload.enrollmentCode)
        assertFalse(payload.requiresInsecureHttpApproval)

        var enrollment = EnrollmentState(stage = EnrollmentStage.SERVER)
        enrollment = EnrollmentReducer.reduce(
            enrollment,
            EnrollmentAction.ServerChanged(payload.serverUrl),
        )
        enrollment = EnrollmentReducer.reduce(
            enrollment,
            EnrollmentAction.CodeChanged(payload.enrollmentCode),
        )
        enrollment = EnrollmentReducer.reduce(enrollment, EnrollmentAction.SubmitServer)
        enrollment = EnrollmentReducer.reduce(
            enrollment,
            EnrollmentAction.ServerVerified("1.0.0"),
        )

        assertEquals(EnrollmentStage.CREDENTIALS, enrollment.stage)
        assertEquals("ABCD-1234", enrollment.enrollmentCode)
    }

    @Test
    fun httpPayloadRequiresSeparateInsecureApproval() {
        val result = EnrollmentQrPayloadParser.parse(
            "parutracker://enroll?server=http%3A%2F%2Ftracker.local%3A80&code=abcdefgh",
        )

        val payload = (result as EnrollmentQrParseResult.Valid).payload
        assertEquals("http://tracker.local", payload.serverUrl)
        assertTrue(payload.requiresInsecureHttpApproval)
    }

    @Test
    fun rejectsOversizedOrMalformedPayloads() {
        assertInvalid(
            "x".repeat(EnrollmentQrPayloadParser.MAX_PAYLOAD_BYTES + 1),
            EnrollmentQrPayloadError.TOO_LARGE,
        )
        assertInvalid(
            "parutracker://enroll?server=https%3A%2F%2Ftracker.example&code=%ZZ12345",
            EnrollmentQrPayloadError.INVALID_FORMAT,
        )
        assertInvalid(
            "https://tracker.example/enroll?code=ABCD1234",
            EnrollmentQrPayloadError.INVALID_FORMAT,
        )
        assertInvalid(
            "parutracker://enroll?server=https%3A%2F%2Ftracker.example&code=ABCD1234\n",
            EnrollmentQrPayloadError.INVALID_FORMAT,
        )
    }

    @Test
    fun rejectsUnknownDuplicateAndUnsupportedVersionFields() {
        assertInvalid(
            "parutracker://enroll?server=https%3A%2F%2Fone.example&" +
                "server=https%3A%2F%2Ftwo.example&code=ABCD1234",
            EnrollmentQrPayloadError.INVALID_FORMAT,
        )
        assertInvalid(
            "parutracker://enroll?v=1&v=1&" +
                "server=https%3A%2F%2Ftracker.example&code=ABCD1234",
            EnrollmentQrPayloadError.INVALID_FORMAT,
        )
        assertInvalid(
            "parutracker://enroll?v=2&" +
                "server=https%3A%2F%2Ftracker.example&code=ABCD1234",
            EnrollmentQrPayloadError.INVALID_FORMAT,
        )
        assertInvalid(
            "parutracker://enroll?server=https%3A%2F%2Ftracker.example&" +
                "code=ABCD1234&token=secret",
            EnrollmentQrPayloadError.INVALID_FORMAT,
        )
    }

    @Test
    fun rejectsInvalidServerAndCodeWithoutPartialSuccess() {
        assertInvalid(
            "parutracker://enroll?server=ftp%3A%2F%2Ftracker.example&code=ABCD1234",
            EnrollmentQrPayloadError.INVALID_SERVER,
        )
        assertInvalid(
            "parutracker://enroll?server=https%3A%2F%2Ftracker.example%2F%3Fleak%3D1&" +
                "code=ABCD1234",
            EnrollmentQrPayloadError.INVALID_SERVER,
        )
        assertInvalid(
            "parutracker://enroll?server=https%3A%2F%2Ftracker.example&code=short",
            EnrollmentQrPayloadError.INVALID_CODE,
        )
        assertInvalid(
            "parutracker://enroll?server=https%3A%2F%2Ftracker.example&code=ABCD%2B1234",
            EnrollmentQrPayloadError.INVALID_CODE,
        )
    }

    private fun assertInvalid(rawPayload: String, expected: EnrollmentQrPayloadError) {
        val result = EnrollmentQrPayloadParser.parse(rawPayload)
        assertEquals(expected, (result as EnrollmentQrParseResult.Invalid).error)
    }
}
