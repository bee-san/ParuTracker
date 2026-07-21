package app.parutracker.data.auth

import app.parutracker.core.database.ParuTrackerDatabase
import app.parutracker.core.model.ServerUrlNormalizer
import app.parutracker.core.model.ServerUrlResult
import app.parutracker.core.network.ConnectionFailure
import app.parutracker.core.network.ServerClientFactory
import app.parutracker.core.network.classifyConnectionFailure
import app.parutracker.core.network.dto.EnrollmentExchangeRequestDto
import app.parutracker.core.network.model.EnrolledDevice
import app.parutracker.core.network.model.ServerInfo
import app.parutracker.core.network.model.toModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

sealed interface EnrollmentResult {
    data class Success(
        val session: ActiveServerSession,
        val server: ServerInfo,
        val cleanupIssues: Set<SessionCleanupIssue> = emptySet(),
    ) : EnrollmentResult

    data class InvalidServer(val reason: String) : EnrollmentResult
    data class Connection(val failure: ConnectionFailure) : EnrollmentResult
    data class HttpFailure(val status: Int) : EnrollmentResult
    data class InvalidInput(val reason: String) : EnrollmentResult
    data object IncompatibleServer : EnrollmentResult
    data object ServerDisallowsHttp : EnrollmentResult
}

sealed interface ServerConnectionResult {
    data class Success(
        val normalizedUrl: String,
        val server: ServerInfo,
    ) : ServerConnectionResult

    data class InvalidServer(val reason: String) : ServerConnectionResult
    data class Connection(val failure: ConnectionFailure) : ServerConnectionResult
    data class HttpFailure(val status: Int) : ServerConnectionResult
    data object IncompatibleServer : ServerConnectionResult
    data object ServerDisallowsHttp : ServerConnectionResult
}

@Singleton
class EnrollmentRepository @Inject constructor(
    private val clientFactory: ServerClientFactory,
    private val tokenStore: ScopedTokenStore,
    private val sessionStore: ActiveSessionStore,
    private val sessionLifecycle: SessionLifecycleManager,
) {
    constructor(
        clientFactory: ServerClientFactory,
        tokenStore: ScopedTokenStore,
        sessionStore: ActiveSessionStore,
        database: ParuTrackerDatabase,
    ) : this(
        clientFactory = clientFactory,
        tokenStore = tokenStore,
        sessionStore = sessionStore,
        sessionLifecycle = SessionLifecycleManager(
            tokenStore = tokenStore,
            sessionStore = sessionStore,
            statusStore = NonPersistingSessionStatusStore,
            database = database,
            hooks = emptySet(),
        ),
    )

    private val enrollmentMutex = Mutex()

    suspend fun checkServer(
        serverInput: String,
        allowInsecureHttp: Boolean,
    ): ServerConnectionResult {
        val normalized = when (
            val result = ServerUrlNormalizer.normalize(serverInput, allowInsecureHttp)
        ) {
            is ServerUrlResult.Valid -> result
            is ServerUrlResult.Invalid -> return ServerConnectionResult.InvalidServer(
                result.reason.name,
            )
        }
        val client = try {
            clientFactory.createEnrollmentClient(normalized.url, normalized.insecure)
        } catch (error: Exception) {
            error.rethrowIfCancellation()
            return ServerConnectionResult.Connection(classifyConnectionFailure(error))
        }
        val serverInfo = try {
            val response = client.enrollmentApi.serverInfo()
            if (!response.isSuccessful) {
                return ServerConnectionResult.HttpFailure(response.code())
            }
            response.body()?.toModel()
                ?: return ServerConnectionResult.Connection(
                    ConnectionFailure.InvalidPayload(
                        IllegalStateException("Empty server info"),
                    ),
                )
        } catch (error: Exception) {
            error.rethrowIfCancellation()
            return ServerConnectionResult.Connection(classifyConnectionFailure(error))
        }
        if (!serverInfo.supportsV1) return ServerConnectionResult.IncompatibleServer
        if (normalized.insecure && !serverInfo.allowsInsecureHttp) {
            return ServerConnectionResult.ServerDisallowsHttp
        }
        return ServerConnectionResult.Success(normalized.url, serverInfo)
    }

    suspend fun enroll(
        serverInput: String,
        allowInsecureHttp: Boolean,
        code: String,
        deviceName: String,
        appVersion: String,
    ): EnrollmentResult = enrollmentMutex.withLock {
        val normalized = when (
            val result = ServerUrlNormalizer.normalize(serverInput, allowInsecureHttp)
        ) {
            is ServerUrlResult.Valid -> result
            is ServerUrlResult.Invalid -> return@withLock EnrollmentResult.InvalidServer(
                result.reason.name,
            )
        }
        if (code.isBlank() || code.length !in 8..128 || !ENROLLMENT_CODE.matches(code)) {
            return@withLock EnrollmentResult.InvalidInput("invalid_enrollment_code")
        }
        if (deviceName.isBlank() || deviceName.length > 80) {
            return@withLock EnrollmentResult.InvalidInput("invalid_device_name")
        }
        if (appVersion.isBlank() || appVersion.length > 64) {
            return@withLock EnrollmentResult.InvalidInput("invalid_app_version")
        }

        val client = try {
            clientFactory.createEnrollmentClient(normalized.url, normalized.insecure)
        } catch (error: Exception) {
            error.rethrowIfCancellation()
            return@withLock EnrollmentResult.Connection(classifyConnectionFailure(error))
        }
        val serverInfo = try {
            val response = client.enrollmentApi.serverInfo()
            if (!response.isSuccessful) {
                return@withLock EnrollmentResult.HttpFailure(response.code())
            }
            response.body()?.toModel()
                ?: return@withLock EnrollmentResult.Connection(
                    ConnectionFailure.InvalidPayload(IllegalStateException("Empty server info")),
                )
        } catch (error: Exception) {
            error.rethrowIfCancellation()
            return@withLock EnrollmentResult.Connection(classifyConnectionFailure(error))
        }
        if (!serverInfo.supportsV1) return@withLock EnrollmentResult.IncompatibleServer
        if (normalized.insecure && !serverInfo.allowsInsecureHttp) {
            return@withLock EnrollmentResult.ServerDisallowsHttp
        }

        val enrolled = exchange(
            client = client,
            code = code,
            deviceName = deviceName,
            appVersion = appVersion,
            clientInstanceId = clientInstanceId(),
        )
        if (enrolled !is ExchangeResult.Success) {
            return@withLock when (enrolled) {
                is ExchangeResult.Connection -> EnrollmentResult.Connection(enrolled.failure)
                is ExchangeResult.Http -> EnrollmentResult.HttpFailure(enrolled.status)
                is ExchangeResult.Success -> error("unreachable")
            }
        }
        if (!enrolled.device.server.supportsV1) {
            return@withLock EnrollmentResult.IncompatibleServer
        }

        val session = ActiveServerSession(
            serverScope = normalized.url,
            baseUrl = normalized.url,
            allowInsecureHttp = normalized.insecure,
            userId = enrolled.device.userId,
            deviceId = enrolled.device.deviceId,
            clientInstanceId = clientInstanceId(),
            authFailed = false,
        )
        val activation = sessionLifecycle.activate(
            session = session,
            token = enrolled.device.token,
            serverVersion = enrolled.device.server.version,
            mapStyleUrl = enrolled.mapStyleUrl,
            geocoderAttribution = enrolled.geocoderAttribution,
        )
        EnrollmentResult.Success(
            session = session,
            server = enrolled.device.server,
            cleanupIssues = activation.cleanupIssues,
        )
    }

    fun activeSessionWithToken(): AuthenticatedSession? {
        val session = sessionStore.current() ?: return null
        if (session.authFailed) return null
        val token = tokenStore.get(session.serverScope) ?: return null
        return AuthenticatedSession(session, token)
    }

    fun activeSessionStatus(): ScopedSessionStatus? {
        val session = sessionStore.current() ?: return null
        return sessionLifecycle.status(session.serverScope)
    }

    suspend fun recordSuccessfulSync(serverScope: String, completedAt: java.time.Instant): Boolean =
        sessionLifecycle.recordSuccessfulSync(serverScope, completedAt)

    fun markAuthenticationFailed(serverScope: String) {
        sessionStore.markAuthFailed(serverScope)
    }

    suspend fun disconnect(): SessionResetResult =
        sessionLifecycle.clearCurrent(SessionScopeExitReason.DISCONNECT)

    suspend fun changeServer(): SessionResetResult =
        sessionLifecycle.clearCurrent(SessionScopeExitReason.CHANGE_SERVER)

    private fun clientInstanceId(): String = sessionStore.clientInstanceId()

    private suspend fun exchange(
        client: app.parutracker.core.network.ServerClient,
        code: String,
        deviceName: String,
        appVersion: String,
        clientInstanceId: String,
    ): ExchangeResult = try {
        val response = client.enrollmentApi.exchange(
            EnrollmentExchangeRequestDto(
                code = code,
                deviceName = deviceName,
                appVersion = appVersion,
                clientInstanceId = clientInstanceId,
            ),
        )
        if (!response.isSuccessful) {
            ExchangeResult.Http(response.code())
        } else {
            val body = response.body()
                ?: return ExchangeResult.Connection(
                    ConnectionFailure.InvalidPayload(IllegalStateException("Empty enrollment")),
                )
            ExchangeResult.Success(
                device = body.toModel(),
                mapStyleUrl = body.server.capabilities.mapStyleUrl,
                geocoderAttribution = body.server.capabilities.geocoderAttribution,
            )
        }
    } catch (error: Exception) {
        error.rethrowIfCancellation()
        ExchangeResult.Connection(classifyConnectionFailure(error))
    }

    private sealed interface ExchangeResult {
        data class Success(
            val device: EnrolledDevice,
            val mapStyleUrl: String?,
            val geocoderAttribution: String?,
        ) : ExchangeResult
        data class Http(val status: Int) : ExchangeResult
        data class Connection(val failure: ConnectionFailure) : ExchangeResult
    }

    private companion object {
        val ENROLLMENT_CODE = Regex("^[A-Za-z0-9_-]+(?:-[A-Za-z0-9_-]+)*$")
    }
}

data class AuthenticatedSession(
    val session: ActiveServerSession,
    val token: String,
)

private fun Exception.rethrowIfCancellation() {
    if (this is CancellationException) throw this
}

private object NonPersistingSessionStatusStore : ScopedSessionStatusStore {
    override fun get(serverScope: String): ScopedSessionStatus = ScopedSessionStatus()
    override fun recordServerInfo(
        serverScope: String,
        version: String,
        mapStyleUrl: String?,
        geocoderAttribution: String?,
    ) = Unit
    override fun recordServerVersion(serverScope: String, version: String) = Unit
    override fun recordSuccessfulSync(serverScope: String, completedAt: java.time.Instant) = Unit
    override fun remove(serverScope: String) = Unit
}
