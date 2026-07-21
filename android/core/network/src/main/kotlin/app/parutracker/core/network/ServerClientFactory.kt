package app.parutracker.core.network

import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import retrofit2.Retrofit
import java.io.IOException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

data class ServerClient(
    val baseUrl: HttpUrl,
    val enrollmentApi: EnrollmentApi,
    val samplesApi: SamplesApi?,
    val authenticatedApi: AuthenticatedApi?,
    private val okHttpClient: OkHttpClient,
) {
    fun openRealtimeWebSocket(
        circleId: String,
        sinceEventId: String?,
        listener: WebSocketListener,
    ): WebSocket {
        check(authenticatedApi != null) { "Realtime requires an authenticated client" }
        require(UUID_PATTERN.matches(circleId))
        require(sinceEventId == null || EVENT_ID_PATTERN.matches(sinceEventId))
        val url = checkNotNull(baseUrl.resolve("api/v1/realtime")).newBuilder()
            .addQueryParameter("circle_id", circleId)
            .apply {
                sinceEventId?.let { addQueryParameter("since_event_id", it) }
            }
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Sec-WebSocket-Protocol", REALTIME_SUBPROTOCOL)
            .build()
        return okHttpClient.newWebSocket(request, listener)
    }

    companion object {
        const val REALTIME_SUBPROTOCOL = "parutracker.realtime.v1"
        private val UUID_PATTERN =
            Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        private val EVENT_ID_PATTERN = Regex("^[A-Za-z0-9._~-]{1,128}$")
    }
}

sealed interface ConnectionFailure {
    data object CertificateRejected : ConnectionFailure
    data object InsecureHttpBlocked : ConnectionFailure
    data object HostUnreachable : ConnectionFailure
    data class Transport(val cause: IOException) : ConnectionFailure
    data class InvalidPayload(val cause: Throwable) : ConnectionFailure
}

class InsecureHttpNotAllowedException : IllegalArgumentException(
    "HTTP server requires explicit insecure transport approval",
)

@Singleton
class ServerClientFactory @Inject constructor() {
    private val moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()

    fun createEnrollmentClient(
        normalizedServerUrl: String,
        allowInsecureHttp: Boolean,
    ): ServerClient = create(normalizedServerUrl, allowInsecureHttp, token = null)

    fun createAuthenticatedClient(
        normalizedServerUrl: String,
        allowInsecureHttp: Boolean,
        token: String,
    ): ServerClient {
        require(token.isNotBlank())
        return create(normalizedServerUrl, allowInsecureHttp, token)
    }

    private fun create(
        normalizedServerUrl: String,
        allowInsecureHttp: Boolean,
        token: String?,
    ): ServerClient {
        val parsed = normalizedServerUrl.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid server URL")
        require(parsed.username.isEmpty() && parsed.password.isEmpty())
        require(parsed.query == null && parsed.fragment == null)
        if (!parsed.isHttps && !allowInsecureHttp) {
            throw InsecureHttpNotAllowedException()
        }
        val baseUrl = parsed.newBuilder().addPathSegment("").build()
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(GzipRequestInterceptor())
            .apply {
                token?.let { addInterceptor(BearerAuthInterceptor(it)) }
            }
            .build()
        val retrofit = Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(okHttp)
            .addConverterFactory(StrictMoshiConverterFactory(moshi))
            .build()
        return ServerClient(
            baseUrl = baseUrl,
            enrollmentApi = retrofit.create(EnrollmentApi::class.java),
            samplesApi = token?.let { retrofit.create(SamplesApi::class.java) },
            authenticatedApi = token?.let { retrofit.create(AuthenticatedApi::class.java) },
            okHttpClient = okHttp,
        )
    }
}

fun classifyConnectionFailure(error: Throwable): ConnectionFailure = when {
    error is InsecureHttpNotAllowedException -> ConnectionFailure.InsecureHttpBlocked
    error is SSLPeerUnverifiedException ||
        error is SSLHandshakeException ||
        error.cause is CertificateException -> ConnectionFailure.CertificateRejected
    error is UnknownHostException -> ConnectionFailure.HostUnreachable
    error is IOException &&
        error.message.orEmpty().contains("CLEARTEXT", ignoreCase = true) ->
        ConnectionFailure.InsecureHttpBlocked
    error is IOException -> ConnectionFailure.Transport(error)
    else -> ConnectionFailure.InvalidPayload(error)
}
