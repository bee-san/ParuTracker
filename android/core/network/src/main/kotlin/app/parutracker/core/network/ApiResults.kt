package app.parutracker.core.network

import app.parutracker.core.network.model.ApiProblem
import kotlinx.coroutines.CancellationException
import retrofit2.Response
import java.security.MessageDigest
import java.util.UUID

sealed interface ApiFailure {
    data object NoActiveSession : ApiFailure
    data object MissingScopedToken : ApiFailure
    data object SessionAuthenticationFailed : ApiFailure
    data class Http(
        val status: Int,
        val problem: ApiProblem?,
        val retryAfterSeconds: Long?,
    ) : ApiFailure
    data class Connection(val failure: ConnectionFailure) : ApiFailure
    data class InvalidResponse(val cause: Throwable) : ApiFailure
}

enum class DataOrigin {
    NETWORK,
    CACHE,
}

sealed interface DataState<out T> {
    data object Loading : DataState<Nothing>
    data class Data<T>(
        val value: T,
        val origin: DataOrigin,
        val etag: String? = null,
        val cachedAtMillis: Long? = null,
    ) : DataState<T>
    data class Offline<T>(
        val cachedValue: T?,
        val failure: ApiFailure.Connection,
        val cachedAtMillis: Long? = null,
    ) : DataState<T>
    data class Error(val failure: ApiFailure) : DataState<Nothing>
}

sealed interface MutationResult<out T> {
    data class Success<T>(val value: T) : MutationResult<T>
    data class Failure(val failure: ApiFailure) : MutationResult<Nothing>
}

sealed interface ApiCallResult<out T> {
    data class Success<T>(
        val value: T,
        val etag: String?,
        val status: Int,
    ) : ApiCallResult<T>
    data class NotModified(val etag: String?) : ApiCallResult<Nothing>
    data class Failure(val failure: ApiFailure) : ApiCallResult<Nothing>
}

suspend fun <D, T> performApiCall(
    call: suspend () -> Response<D>,
    mapper: (D) -> T,
): ApiCallResult<T> {
    val response = try {
        call()
    } catch (error: Throwable) {
        error.rethrowCancellation()
        return ApiCallResult.Failure(error.toApiFailure())
    }
    if (response.code() == 304) {
        return ApiCallResult.NotModified(response.headers()["ETag"])
    }
    if (!response.isSuccessful) {
        return ApiCallResult.Failure(response.toApiFailure())
    }
    val body = response.body()
        ?: return ApiCallResult.Failure(
            ApiFailure.InvalidResponse(ProtocolException("Successful response had no body")),
        )
    return try {
        ApiCallResult.Success(mapper(body), response.headers()["ETag"], response.code())
    } catch (error: Throwable) {
        error.rethrowCancellation()
        ApiCallResult.Failure(ApiFailure.InvalidResponse(error))
    }
}

suspend fun performEmptyApiCall(
    call: suspend () -> Response<Unit>,
): MutationResult<Unit> {
    val response = try {
        call()
    } catch (error: Throwable) {
        error.rethrowCancellation()
        return MutationResult.Failure(error.toApiFailure())
    }
    return if (response.isSuccessful) {
        MutationResult.Success(Unit)
    } else {
        MutationResult.Failure(response.toApiFailure())
    }
}

fun Response<*>.toApiFailure(): ApiFailure.Http {
    val rawProblem = runCatching { errorBody()?.use { it.string() } }.getOrNull()
    return ApiFailure.Http(
        status = code(),
        problem = rawProblem?.let(ApiJson::problem),
        retryAfterSeconds = headers()["Retry-After"]?.toLongOrNull(),
    )
}

fun ApiFailure.isAuthenticationFailure(): Boolean =
    this is ApiFailure.Http && status == 401

fun ApiFailure.isOfflineFailure(): Boolean = this is ApiFailure.Connection

fun <T> ApiCallResult<T>.toDataState(): DataState<T> = when (this) {
    is ApiCallResult.Success -> DataState.Data(value, DataOrigin.NETWORK, etag)
    is ApiCallResult.Failure -> if (failure is ApiFailure.Connection) {
        DataState.Offline(null, failure)
    } else {
        DataState.Error(failure)
    }
    is ApiCallResult.NotModified -> DataState.Error(
        ApiFailure.InvalidResponse(
            ProtocolException("Server returned 304 without a cache-backed request"),
        ),
    )
}

fun <T> ApiCallResult<T>.toMutationResult(): MutationResult<T> = when (this) {
    is ApiCallResult.Success -> MutationResult.Success(value)
    is ApiCallResult.Failure -> MutationResult.Failure(failure)
    is ApiCallResult.NotModified -> MutationResult.Failure(
        ApiFailure.InvalidResponse(ProtocolException("Mutation returned 304")),
    )
}

object CacheKeys {
    fun key(namespace: String, vararg components: String?): String {
        require(namespace.matches(Regex("^[a-z_]+:$")))
        val digest = MessageDigest.getInstance("SHA-256")
        components.forEach { component ->
            val bytes = component.orEmpty().toByteArray(Charsets.UTF_8)
            digest.update((bytes.size ushr 24).toByte())
            digest.update((bytes.size ushr 16).toByte())
            digest.update((bytes.size ushr 8).toByte())
            digest.update(bytes.size.toByte())
            digest.update(bytes)
        }
        return namespace + digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}

object IdempotencyKeys {
    fun newKey(): String = UUID.randomUUID().toString()

    fun requireValid(value: String): String {
        require(value.length in 16..128 && value.matches(Regex("^[A-Za-z0-9._~-]+$")))
        return value
    }
}

private fun Throwable.rethrowCancellation() {
    if (this is CancellationException) throw this
}

private fun Throwable.toApiFailure(): ApiFailure {
    val classified = classifyConnectionFailure(this)
    return if (classified is ConnectionFailure.InvalidPayload) {
        ApiFailure.InvalidResponse(this)
    } else {
        ApiFailure.Connection(classified)
    }
}
