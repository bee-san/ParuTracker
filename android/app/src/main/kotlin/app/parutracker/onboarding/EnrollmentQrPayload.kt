package app.parutracker.onboarding

import app.parutracker.core.model.ServerUrlNormalizer
import app.parutracker.core.model.ServerUrlResult
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class EnrollmentQrPayload(
    val serverUrl: String,
    val enrollmentCode: String,
    val requiresInsecureHttpApproval: Boolean,
)

sealed interface EnrollmentQrParseResult {
    data class Valid(val payload: EnrollmentQrPayload) : EnrollmentQrParseResult
    data class Invalid(val error: EnrollmentQrPayloadError) : EnrollmentQrParseResult
}

enum class EnrollmentQrPayloadError {
    EMPTY,
    TOO_LARGE,
    INVALID_FORMAT,
    INVALID_SERVER,
    INVALID_CODE,
}

object EnrollmentQrPayloadParser {
    const val MAX_PAYLOAD_BYTES = 2_048
    private const val MAX_SERVER_LENGTH = 1_024
    private const val MAX_CODE_LENGTH = 128
    private const val CURRENT_VERSION = "1"
    private val ENROLLMENT_CODE = Regex("^[A-Za-z0-9_-]+(?:-[A-Za-z0-9_-]+)*$")

    fun parse(rawPayload: String?): EnrollmentQrParseResult {
        val raw = rawPayload.orEmpty()
        if (raw.hasControlCharacters()) {
            return EnrollmentQrParseResult.Invalid(EnrollmentQrPayloadError.INVALID_FORMAT)
        }
        val candidate = raw.trim()
        if (candidate.isEmpty()) {
            return EnrollmentQrParseResult.Invalid(EnrollmentQrPayloadError.EMPTY)
        }
        if (
            candidate.length > MAX_PAYLOAD_BYTES ||
            candidate.toByteArray(StandardCharsets.UTF_8).size > MAX_PAYLOAD_BYTES
        ) {
            return EnrollmentQrParseResult.Invalid(EnrollmentQrPayloadError.TOO_LARGE)
        }
        val uri = runCatching { URI(candidate) }.getOrNull()
            ?: return EnrollmentQrParseResult.Invalid(EnrollmentQrPayloadError.INVALID_FORMAT)
        if (
            !uri.scheme.equals("parutracker", ignoreCase = true) ||
            !uri.host.equals("enroll", ignoreCase = true) ||
            uri.userInfo != null ||
            uri.port != -1 ||
            uri.rawFragment != null ||
            uri.rawPath.orEmpty() !in setOf("", "/")
        ) {
            return EnrollmentQrParseResult.Invalid(EnrollmentQrPayloadError.INVALID_FORMAT)
        }

        val parameters = parseParameters(uri.rawQuery)
            ?: return EnrollmentQrParseResult.Invalid(EnrollmentQrPayloadError.INVALID_FORMAT)
        parameters["v"]?.let { versions ->
            if (versions.singleOrNull() != CURRENT_VERSION) {
                return EnrollmentQrParseResult.Invalid(EnrollmentQrPayloadError.INVALID_FORMAT)
            }
        }
        val serverValues = parameters["server"].orEmpty() + parameters["server_url"].orEmpty()
        val server = serverValues.singleOrNull()
            ?: return EnrollmentQrParseResult.Invalid(EnrollmentQrPayloadError.INVALID_FORMAT)
        val code = parameters["code"]?.singleOrNull()
            ?: return EnrollmentQrParseResult.Invalid(EnrollmentQrPayloadError.INVALID_FORMAT)

        if (server.length > MAX_SERVER_LENGTH || server.hasControlCharacters()) {
            return EnrollmentQrParseResult.Invalid(EnrollmentQrPayloadError.INVALID_SERVER)
        }
        if (
            code.length !in 8..MAX_CODE_LENGTH ||
            code.hasControlCharacters() ||
            !ENROLLMENT_CODE.matches(code)
        ) {
            return EnrollmentQrParseResult.Invalid(EnrollmentQrPayloadError.INVALID_CODE)
        }

        return when (val normalized = ServerUrlNormalizer.normalize(server, allowInsecureHttp = true)) {
            is ServerUrlResult.Invalid ->
                EnrollmentQrParseResult.Invalid(EnrollmentQrPayloadError.INVALID_SERVER)
            is ServerUrlResult.Valid -> EnrollmentQrParseResult.Valid(
                EnrollmentQrPayload(
                    serverUrl = normalized.url,
                    enrollmentCode = code,
                    requiresInsecureHttpApproval = normalized.insecure,
                ),
            )
        }
    }

    private fun parseParameters(rawQuery: String?): Map<String, List<String>>? {
        if (rawQuery.isNullOrEmpty()) return null
        val acceptedKeys = setOf("v", "server", "server_url", "code")
        val values = linkedMapOf<String, MutableList<String>>()
        for (part in rawQuery.split('&')) {
            if (part.isEmpty()) return null
            val separator = part.indexOf('=')
            if (separator <= 0) return null
            val key = decode(part.substring(0, separator)) ?: return null
            val value = decode(part.substring(separator + 1)) ?: return null
            if (key !in acceptedKeys || key.hasControlCharacters() || value.hasControlCharacters()) {
                return null
            }
            values.getOrPut(key) { mutableListOf() } += value
        }
        return values
    }

    private fun decode(value: String): String? = runCatching {
        // URI query values use percent encoding; a literal plus must not become a space.
        URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8.name())
    }.getOrNull()

    private fun String.hasControlCharacters(): Boolean =
        any { it.code < 0x20 || it.code == 0x7f }
}
