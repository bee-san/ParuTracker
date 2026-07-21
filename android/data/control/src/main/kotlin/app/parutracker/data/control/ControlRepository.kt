package app.parutracker.data.control

import app.parutracker.core.database.ParuTrackerDatabase
import app.parutracker.core.network.ApiCallResult
import app.parutracker.core.network.ApiFailure
import app.parutracker.core.network.AuthenticatedApi
import app.parutracker.core.network.ConnectionFailure
import app.parutracker.core.network.DataState
import app.parutracker.core.network.IdempotencyKeys
import app.parutracker.core.network.MutationResult
import app.parutracker.core.network.ServerClientFactory
import app.parutracker.core.network.classifyConnectionFailure
import app.parutracker.core.network.dto.CreateExportRequestDto
import app.parutracker.core.network.dto.ExecuteDeletionRequestDto
import app.parutracker.core.network.dto.UpdateMeRequestDto
import app.parutracker.core.network.isAuthenticationFailure
import app.parutracker.core.network.model.DeletionJob
import app.parutracker.core.network.model.DeletionPreview
import app.parutracker.core.network.model.DeletionScope
import app.parutracker.core.network.model.ExportDataset
import app.parutracker.core.network.model.ExportFormat
import app.parutracker.core.network.model.ExportJob
import app.parutracker.core.network.model.Identity
import app.parutracker.core.network.model.RegisteredDevice
import app.parutracker.core.network.model.toDto
import app.parutracker.core.network.model.toModel
import app.parutracker.core.network.performApiCall
import app.parutracker.core.network.performEmptyApiCall
import app.parutracker.core.network.toApiFailure
import app.parutracker.core.network.toDataState
import app.parutracker.core.network.toMutationResult
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.data.auth.SessionLifecycleManager
import app.parutracker.data.auth.SessionScopeExitReason
import app.parutracker.data.auth.ScopedSessionStatus
import app.parutracker.data.auth.ScopedSessionStatusStore
import app.parutracker.data.auth.ScopedTokenStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okhttp3.ResponseBody
import java.io.Closeable
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

class ExportDownload(
    val body: ResponseBody,
    val status: Int,
    val contentType: String,
    val contentDisposition: String?,
    val digest: String?,
    val contentRange: String?,
) : Closeable {
    override fun close() {
        body.close()
    }
}

@Singleton
class ControlRepository @Inject constructor(
    private val sessionStore: ActiveSessionStore,
    private val tokenStore: ScopedTokenStore,
    private val clientFactory: ServerClientFactory,
    private val database: ParuTrackerDatabase,
    private val sessionLifecycle: SessionLifecycleManager,
) {
    constructor(
        sessionStore: ActiveSessionStore,
        tokenStore: ScopedTokenStore,
        clientFactory: ServerClientFactory,
        database: ParuTrackerDatabase,
    ) : this(
        sessionStore = sessionStore,
        tokenStore = tokenStore,
        clientFactory = clientFactory,
        database = database,
        sessionLifecycle = SessionLifecycleManager(
            tokenStore = tokenStore,
            sessionStore = sessionStore,
            statusStore = NonPersistingControlSessionStatusStore,
            database = database,
            hooks = emptySet(),
        ),
    )

    fun me(): Flow<DataState<Identity>> = read { endpoint ->
        performApiCall({ endpoint.api.me() }, { it.toModel() })
    }

    fun devices(): Flow<DataState<List<RegisteredDevice>>> = read { endpoint ->
        performApiCall({ endpoint.api.devices() }, { it.toModel() })
    }

    fun export(exportId: String): Flow<DataState<ExportJob>> = read { endpoint ->
        performApiCall({ endpoint.api.export(exportId) }, { it.toModel() })
    }

    fun deletion(deletionId: String): Flow<DataState<DeletionJob>> = read { endpoint ->
        performApiCall({ endpoint.api.locationDataDeletion(deletionId) }, { it.toModel() })
    }

    suspend fun updateMe(
        displayName: String? = null,
        timezone: ZoneId? = null,
    ): MutationResult<Identity> {
        require(displayName != null || timezone != null)
        return mutate(clearCaches = true) { endpoint ->
            performApiCall(
                {
                    endpoint.api.updateMe(
                        UpdateMeRequestDto(displayName, timezone?.id),
                    )
                },
                { it.toModel() },
            )
        }
    }

    suspend fun revokeDevice(
        deviceId: String,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<Unit> {
        val endpoint = when (val resolved = resolveEndpoint()) {
            is EndpointResolution.Failure -> return MutationResult.Failure(resolved.failure)
            is EndpointResolution.Success -> resolved.endpoint
        }
        val result = performEmptyApiCall {
            endpoint.api.revokeDevice(
                deviceId,
                IdempotencyKeys.requireValid(idempotencyKey),
            )
        }
        if (result is MutationResult.Failure) {
            handleAuthenticationFailure(endpoint.serverScope, result.failure)
        } else if (deviceId == endpoint.currentDeviceId) {
            sessionLifecycle.clearCurrent(
                reason = SessionScopeExitReason.CURRENT_DEVICE_REVOKED,
                expectedServerScope = endpoint.serverScope,
            )
        }
        return result
    }

    suspend fun createExport(
        format: ExportFormat,
        datasets: Set<ExportDataset>,
        from: Instant? = null,
        to: Instant? = null,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<ExportJob> {
        require(datasets.isNotEmpty())
        require((from == null) == (to == null))
        require(from == null || requireNotNull(to).isAfter(from))
        return mutate(clearCaches = false) { endpoint ->
            performApiCall(
                {
                    endpoint.api.createExport(
                        IdempotencyKeys.requireValid(idempotencyKey),
                        CreateExportRequestDto(
                            format.wireValue,
                            datasets.map(ExportDataset::wireValue).sorted(),
                            from?.toString(),
                            to?.toString(),
                        ),
                    )
                },
                { it.toModel() },
            )
        }
    }

    suspend fun cancelExport(
        exportId: String,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<Unit> {
        val endpoint = when (val resolved = resolveEndpoint()) {
            is EndpointResolution.Failure -> return MutationResult.Failure(resolved.failure)
            is EndpointResolution.Success -> resolved.endpoint
        }
        val result = performEmptyApiCall {
            endpoint.api.cancelExport(
                exportId,
                IdempotencyKeys.requireValid(idempotencyKey),
            )
        }
        if (result is MutationResult.Failure) {
            handleAuthenticationFailure(endpoint.serverScope, result.failure)
        }
        return result
    }

    suspend fun downloadExport(
        exportId: String,
        range: String? = null,
    ): MutationResult<ExportDownload> {
        require(range == null || range.length <= 64 && RANGE.matches(range))
        val endpoint = when (val resolved = resolveEndpoint()) {
            is EndpointResolution.Failure -> return MutationResult.Failure(resolved.failure)
            is EndpointResolution.Success -> resolved.endpoint
        }
        val response = try {
            endpoint.api.downloadExport(exportId, range)
        } catch (error: Throwable) {
            error.rethrowCancellation()
            return MutationResult.Failure(error.toApiFailure())
        }
        if (!response.isSuccessful) {
            val failure = response.toApiFailure()
            handleAuthenticationFailure(endpoint.serverScope, failure)
            return MutationResult.Failure(failure)
        }
        if (response.code() !in setOf(200, 206)) {
            response.body()?.close()
            return MutationResult.Failure(
                ApiFailure.InvalidResponse(
                    IllegalStateException("Unexpected export download status ${response.code()}"),
                ),
            )
        }
        val body = response.body()
            ?: return MutationResult.Failure(
                ApiFailure.InvalidResponse(
                    IllegalStateException("Export download had no response body"),
                ),
            )
        val contentType = response.headers()["Content-Type"]?.substringBefore(';')
        val validContentType = when (response.code()) {
            200 -> contentType in DOWNLOAD_CONTENT_TYPES
            206 -> contentType == "application/octet-stream"
            else -> false
        }
        if (!validContentType) {
            body.close()
            return MutationResult.Failure(
                ApiFailure.InvalidResponse(
                    IllegalStateException("Unexpected export content type"),
                ),
            )
        }
        if (response.code() == 206 && response.headers()["Content-Range"].isNullOrBlank()) {
            body.close()
            return MutationResult.Failure(
                ApiFailure.InvalidResponse(
                    IllegalStateException("Partial export response omitted Content-Range"),
                ),
            )
        }
        return MutationResult.Success(
            ExportDownload(
                body = body,
                status = response.code(),
                contentType = checkNotNull(contentType),
                contentDisposition = response.headers()["Content-Disposition"],
                digest = response.headers()["Digest"],
                contentRange = response.headers()["Content-Range"],
            ),
        )
    }

    suspend fun previewDeletion(scope: DeletionScope): MutationResult<DeletionPreview> =
        mutate(clearCaches = false) { endpoint ->
            performApiCall(
                { endpoint.api.previewLocationDataDeletion(scope.toDto()) },
                { it.toModel() },
            )
        }

    suspend fun executeDeletion(
        previewToken: String,
        scope: DeletionScope,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<DeletionJob> = mutate(clearCaches = true) { endpoint ->
        performApiCall(
            {
                endpoint.api.executeLocationDataDeletion(
                    IdempotencyKeys.requireValid(idempotencyKey),
                    ExecuteDeletionRequestDto(
                        previewToken = previewToken,
                        scope = scope.toDto(),
                        confirmation = "DELETE",
                    ),
                )
            },
            { it.toModel() },
        )
    }

    private fun <T> read(
        call: suspend (Endpoint) -> ApiCallResult<T>,
    ): Flow<DataState<T>> = flow {
        emit(DataState.Loading)
        val endpoint = when (val resolved = resolveEndpoint()) {
            is EndpointResolution.Failure -> {
                emit(DataState.Error(resolved.failure))
                return@flow
            }
            is EndpointResolution.Success -> resolved.endpoint
        }
        val result = call(endpoint)
        if (result is ApiCallResult.Failure) {
            handleAuthenticationFailure(endpoint.serverScope, result.failure)
        }
        emit(result.toDataState())
    }

    private suspend fun <T> mutate(
        clearCaches: Boolean,
        call: suspend (Endpoint) -> ApiCallResult<T>,
    ): MutationResult<T> {
        val endpoint = when (val resolved = resolveEndpoint()) {
            is EndpointResolution.Failure -> return MutationResult.Failure(resolved.failure)
            is EndpointResolution.Success -> resolved.endpoint
        }
        val result = call(endpoint)
        if (result is ApiCallResult.Failure) {
            handleAuthenticationFailure(endpoint.serverScope, result.failure)
        }
        val mutation = result.toMutationResult()
        if (clearCaches && mutation is MutationResult.Success) {
            database.clearServerCaches(endpoint.serverScope)
        }
        return mutation
    }

    private fun resolveEndpoint(): EndpointResolution {
        val session = sessionStore.current()
            ?: return EndpointResolution.Failure(ApiFailure.NoActiveSession)
        if (session.authFailed) {
            return EndpointResolution.Failure(ApiFailure.SessionAuthenticationFailed)
        }
        val token = tokenStore.get(session.serverScope)
            ?: return EndpointResolution.Failure(ApiFailure.MissingScopedToken)
        return try {
            EndpointResolution.Success(
                Endpoint(
                    serverScope = session.serverScope,
                    currentDeviceId = session.deviceId,
                    api = checkNotNull(
                        clientFactory.createAuthenticatedClient(
                            session.baseUrl,
                            session.allowInsecureHttp,
                            token,
                        ).authenticatedApi,
                    ),
                ),
            )
        } catch (error: Throwable) {
            val failure = classifyConnectionFailure(error)
            EndpointResolution.Failure(
                if (failure is ConnectionFailure.InvalidPayload) {
                    ApiFailure.InvalidResponse(error)
                } else {
                    ApiFailure.Connection(failure)
                },
            )
        }
    }

    private fun handleAuthenticationFailure(serverScope: String, failure: ApiFailure) {
        if (failure.isAuthenticationFailure()) {
            sessionStore.markAuthFailed(serverScope)
        }
    }

    private data class Endpoint(
        val serverScope: String,
        val currentDeviceId: String,
        val api: AuthenticatedApi,
    )

    private sealed interface EndpointResolution {
        data class Success(val endpoint: Endpoint) : EndpointResolution
        data class Failure(val failure: ApiFailure) : EndpointResolution
    }

    private companion object {
        val RANGE = Regex("^bytes=[0-9]+-[0-9]*$")
        val DOWNLOAD_CONTENT_TYPES = setOf(
            "application/geo+json",
            "application/gpx+xml",
            "application/json",
            "application/zip",
            "application/octet-stream",
        )
    }
}

private fun Throwable.toApiFailure(): ApiFailure {
    val failure = classifyConnectionFailure(this)
    return if (failure is ConnectionFailure.InvalidPayload) {
        ApiFailure.InvalidResponse(this)
    } else {
        ApiFailure.Connection(failure)
    }
}

private fun Throwable.rethrowCancellation() {
    if (this is CancellationException) throw this
}

private object NonPersistingControlSessionStatusStore : ScopedSessionStatusStore {
    override fun get(serverScope: String): ScopedSessionStatus = ScopedSessionStatus()
    override fun recordServerInfo(
        serverScope: String,
        version: String,
        mapStyleUrl: String?,
        geocoderAttribution: String?,
    ) = Unit
    override fun recordServerVersion(serverScope: String, version: String) = Unit
    override fun recordSuccessfulSync(serverScope: String, completedAt: Instant) = Unit
    override fun remove(serverScope: String) = Unit
}
