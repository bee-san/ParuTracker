package app.parutracker.core.model

import java.net.URI
import java.util.Locale

sealed interface ServerUrlResult {
    data class Valid(val url: String, val insecure: Boolean) : ServerUrlResult
    data class Invalid(val reason: ServerUrlError) : ServerUrlResult
}

enum class ServerUrlError {
    EMPTY,
    INVALID,
    UNSUPPORTED_SCHEME,
    INSECURE_NOT_ALLOWED,
    CREDENTIALS_NOT_ALLOWED,
    QUERY_NOT_ALLOWED,
}

object ServerUrlNormalizer {
    fun normalize(input: String, allowInsecureHttp: Boolean = false): ServerUrlResult {
        val candidate = input.trim()
        if (candidate.isEmpty()) return ServerUrlResult.Invalid(ServerUrlError.EMPTY)

        val withScheme = if ("://" in candidate) candidate else "https://$candidate"
        val uri = runCatching { URI(withScheme) }.getOrNull()
            ?: return ServerUrlResult.Invalid(ServerUrlError.INVALID)
        val scheme = uri.scheme?.lowercase(Locale.US)
            ?: return ServerUrlResult.Invalid(ServerUrlError.INVALID)

        if (scheme != "https" && scheme != "http") {
            return ServerUrlResult.Invalid(ServerUrlError.UNSUPPORTED_SCHEME)
        }
        if (scheme == "http" && !allowInsecureHttp) {
            return ServerUrlResult.Invalid(ServerUrlError.INSECURE_NOT_ALLOWED)
        }
        if (uri.userInfo != null) {
            return ServerUrlResult.Invalid(ServerUrlError.CREDENTIALS_NOT_ALLOWED)
        }
        if (uri.rawQuery != null || uri.rawFragment != null) {
            return ServerUrlResult.Invalid(ServerUrlError.QUERY_NOT_ALLOWED)
        }

        val host = uri.host?.lowercase(Locale.US)
            ?: return ServerUrlResult.Invalid(ServerUrlError.INVALID)
        if (uri.port !in -1..65_535) {
            return ServerUrlResult.Invalid(ServerUrlError.INVALID)
        }
        val port = when {
            uri.port == -1 -> -1
            scheme == "https" && uri.port == 443 -> -1
            scheme == "http" && uri.port == 80 -> -1
            else -> uri.port
        }
        val path = uri.path.orEmpty().trimEnd('/').ifEmpty { "" }
        val normalized = URI(scheme, null, host, port, path, null, null).toASCIIString()
        return ServerUrlResult.Valid(normalized, insecure = scheme == "http")
    }
}
