package app.parutracker.core.model

enum class EnrollmentStage {
    WELCOME,
    SERVER,
    CREDENTIALS,
    PERMISSIONS,
    COMPLETE,
}

data class EnrollmentState(
    val stage: EnrollmentStage = EnrollmentStage.WELCOME,
    val serverInput: String = "",
    val normalizedServerUrl: String? = null,
    val allowInsecureHttp: Boolean = false,
    val enrollmentCode: String = "",
    val deviceName: String = "",
    val validationError: EnrollmentError? = null,
    val serverVersion: String? = null,
    val isSubmitting: Boolean = false,
)

enum class EnrollmentError {
    INVALID_SERVER,
    INSECURE_SERVER,
    MISSING_CODE,
    MISSING_DEVICE_NAME,
    INVALID_CODE,
    CERTIFICATE_REJECTED,
    SERVER_UNREACHABLE,
    INCOMPATIBLE_SERVER,
    SERVER_DISALLOWS_HTTP,
    ENROLLMENT_REJECTED,
}

sealed interface EnrollmentAction {
    data object Begin : EnrollmentAction
    data class ServerChanged(val value: String) : EnrollmentAction
    data class AllowInsecureChanged(val value: Boolean) : EnrollmentAction
    data object SubmitServer : EnrollmentAction
    data class ServerVerified(val version: String) : EnrollmentAction
    data class ServerVerificationFailed(val error: EnrollmentError) : EnrollmentAction
    data class CodeChanged(val value: String) : EnrollmentAction
    data class DeviceNameChanged(val value: String) : EnrollmentAction
    data object SubmitCredentials : EnrollmentAction
    data object EnrollmentSucceeded : EnrollmentAction
    data class EnrollmentFailed(val error: EnrollmentError) : EnrollmentAction
    data object PermissionsFinished : EnrollmentAction
    data object Back : EnrollmentAction
}

object EnrollmentReducer {
    fun reduce(state: EnrollmentState, action: EnrollmentAction): EnrollmentState = when (action) {
        EnrollmentAction.Begin -> state.copy(stage = EnrollmentStage.SERVER, validationError = null)
        is EnrollmentAction.ServerChanged -> state.copy(
            serverInput = action.value,
            validationError = null,
        )
        is EnrollmentAction.AllowInsecureChanged -> state.copy(
            allowInsecureHttp = action.value,
            validationError = null,
            serverVersion = null,
        )
        EnrollmentAction.SubmitServer -> submitServer(state)
        is EnrollmentAction.ServerVerified -> state.copy(
            stage = EnrollmentStage.CREDENTIALS,
            serverVersion = action.version,
            validationError = null,
            isSubmitting = false,
        )
        is EnrollmentAction.ServerVerificationFailed -> state.copy(
            validationError = action.error,
            isSubmitting = false,
        )
        is EnrollmentAction.CodeChanged -> state.copy(
            enrollmentCode = action.value.filterNot(Char::isWhitespace),
            validationError = null,
        )
        is EnrollmentAction.DeviceNameChanged -> state.copy(
            deviceName = action.value,
            validationError = null,
        )
        EnrollmentAction.SubmitCredentials -> submitCredentials(state)
        EnrollmentAction.EnrollmentSucceeded -> state.copy(
            stage = EnrollmentStage.PERMISSIONS,
            validationError = null,
            isSubmitting = false,
        )
        is EnrollmentAction.EnrollmentFailed -> state.copy(
            validationError = action.error,
            isSubmitting = false,
        )
        EnrollmentAction.PermissionsFinished -> state.copy(
            stage = EnrollmentStage.COMPLETE,
            validationError = null,
            isSubmitting = false,
        )
        EnrollmentAction.Back -> state.copy(
            stage = when (state.stage) {
                EnrollmentStage.WELCOME -> EnrollmentStage.WELCOME
                EnrollmentStage.SERVER -> EnrollmentStage.WELCOME
                EnrollmentStage.CREDENTIALS -> EnrollmentStage.SERVER
                EnrollmentStage.PERMISSIONS -> EnrollmentStage.CREDENTIALS
                EnrollmentStage.COMPLETE -> EnrollmentStage.PERMISSIONS
            },
            validationError = null,
            isSubmitting = false,
        )
    }

    private fun submitServer(state: EnrollmentState): EnrollmentState {
        return when (
            val result = ServerUrlNormalizer.normalize(
                state.serverInput,
                state.allowInsecureHttp,
            )
        ) {
            is ServerUrlResult.Valid -> state.copy(
                normalizedServerUrl = result.url,
                validationError = null,
                isSubmitting = true,
            )
            is ServerUrlResult.Invalid -> state.copy(
                validationError = if (result.reason == ServerUrlError.INSECURE_NOT_ALLOWED) {
                    EnrollmentError.INSECURE_SERVER
                } else {
                    EnrollmentError.INVALID_SERVER
                },
                isSubmitting = false,
            )
        }
    }

    private fun submitCredentials(state: EnrollmentState): EnrollmentState {
        return when {
            state.enrollmentCode.isBlank() -> state.copy(
                validationError = EnrollmentError.MISSING_CODE,
                isSubmitting = false,
            )
            state.enrollmentCode.length !in 8..128 ||
                !ENROLLMENT_CODE.matches(state.enrollmentCode) -> state.copy(
                validationError = EnrollmentError.INVALID_CODE,
                isSubmitting = false,
            )
            state.deviceName.isBlank() -> state.copy(
                validationError = EnrollmentError.MISSING_DEVICE_NAME,
                isSubmitting = false,
            )
            state.deviceName.length > 80 -> state.copy(
                validationError = EnrollmentError.MISSING_DEVICE_NAME,
                isSubmitting = false,
            )
            else -> state.copy(validationError = null, isSubmitting = true)
        }
    }

    private val ENROLLMENT_CODE = Regex("^[A-Za-z0-9_-]+(?:-[A-Za-z0-9_-]+)*$")
}
