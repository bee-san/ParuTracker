package app.parutracker.data.circles

import app.parutracker.core.database.dao.ResponseCacheDao
import app.parutracker.core.database.entity.ResponseCacheEntity
import app.parutracker.core.network.ApiCallResult
import app.parutracker.core.network.ApiFailure
import app.parutracker.core.network.ApiJson
import app.parutracker.core.network.AuthenticatedApi
import app.parutracker.core.network.CacheKeys
import app.parutracker.core.network.ConnectionFailure
import app.parutracker.core.network.DataOrigin
import app.parutracker.core.network.DataState
import app.parutracker.core.network.IdempotencyKeys
import app.parutracker.core.network.MutationResult
import app.parutracker.core.network.ServerClientFactory
import app.parutracker.core.network.classifyConnectionFailure
import app.parutracker.core.network.dto.CreateCircleRequestDto
import app.parutracker.core.network.dto.CreateInvitationRequestDto
import app.parutracker.core.network.dto.InvitationTokenRequestDto
import app.parutracker.core.network.dto.JoinCircleRequestDto
import app.parutracker.core.network.dto.LatestMembersResponseDto
import app.parutracker.core.network.dto.UpdateCircleMemberRequestDto
import app.parutracker.core.network.dto.UpdateCircleRequestDto
import app.parutracker.core.network.dto.UpdateSharingRequestDto
import app.parutracker.core.network.isAuthenticationFailure
import app.parutracker.core.network.model.Circle
import app.parutracker.core.network.model.CircleMember
import app.parutracker.core.network.model.CircleMemberPage
import app.parutracker.core.network.model.CirclePage
import app.parutracker.core.network.model.CircleRole
import app.parutracker.core.network.model.CreatedInvitation
import app.parutracker.core.network.model.Invitation
import app.parutracker.core.network.model.InvitationPage
import app.parutracker.core.network.model.InvitationPreview
import app.parutracker.core.network.model.LatestMembers
import app.parutracker.core.network.model.toModel
import app.parutracker.core.network.performApiCall
import app.parutracker.core.network.performEmptyApiCall
import app.parutracker.core.network.toDataState
import app.parutracker.core.network.toMutationResult
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.data.auth.ScopedTokenStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.time.Clock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class CirclesRepository @Inject constructor(
    private val sessionStore: ActiveSessionStore,
    private val tokenStore: ScopedTokenStore,
    private val clientFactory: ServerClientFactory,
    private val cacheDao: ResponseCacheDao,
) {
    private var clock: Clock = Clock.systemUTC()

    internal constructor(
        sessionStore: ActiveSessionStore,
        tokenStore: ScopedTokenStore,
        clientFactory: ServerClientFactory,
        cacheDao: ResponseCacheDao,
        clock: Clock,
    ) : this(sessionStore, tokenStore, clientFactory, cacheDao) {
        this.clock = clock
    }

    fun circles(cursor: String? = null, limit: Int? = null): Flow<DataState<CirclePage>> =
        read { endpoint ->
            performApiCall(
                { endpoint.api.circles(cursor, limit) },
                { it.toModel() },
            )
        }

    fun circle(circleId: String): Flow<DataState<Circle>> = read { endpoint ->
        performApiCall({ endpoint.api.circle(circleId) }, { it.toModel() })
    }

    fun members(
        circleId: String,
        cursor: String? = null,
        limit: Int? = null,
    ): Flow<DataState<CircleMemberPage>> = read { endpoint ->
        performApiCall(
            { endpoint.api.circleMembers(circleId, cursor, limit) },
            { it.toModel() },
        )
    }

    fun invitations(
        circleId: String,
        cursor: String? = null,
        limit: Int? = null,
    ): Flow<DataState<InvitationPage>> = read { endpoint ->
        performApiCall(
            { endpoint.api.circleInvitations(circleId, cursor, limit) },
            { it.toModel() },
        )
    }

    fun invitation(
        circleId: String,
        invitationId: String,
    ): Flow<DataState<Invitation>> = read { endpoint ->
        performApiCall(
            { endpoint.api.circleInvitation(circleId, invitationId) },
            { it.toModel() },
        )
    }

    fun latest(circleId: String): Flow<DataState<LatestMembers>> = flow {
        emit(DataState.Loading)
        val endpoint = when (val resolved = resolveEndpoint()) {
            is EndpointResolution.Failure -> {
                emit(DataState.Error(resolved.failure))
                return@flow
            }
            is EndpointResolution.Success -> resolved.endpoint
        }
        val cacheKey = CacheKeys.key(LATEST_PREFIX, endpoint.userId, circleId)
        val cached = loadLatestCache(endpoint.serverScope, cacheKey)
        val result = performApiCall(
            { endpoint.api.latestCircleMembers(circleId, cached?.entity?.etag) },
            { dto -> dto to dto.toModel() },
        )
        when (result) {
            is ApiCallResult.Success -> {
                val (dto, model) = result.value
                val cachedAt = clock.millis()
                cacheDao.upsert(
                    ResponseCacheEntity(
                        serverScope = endpoint.serverScope,
                        cacheKey = cacheKey,
                        etag = result.etag,
                        payloadJson = ApiJson.encode(dto, LatestMembersResponseDto::class.java),
                        cachedAtMs = cachedAt,
                    ),
                )
                emit(DataState.Data(model, DataOrigin.NETWORK, result.etag, cachedAt))
            }
            is ApiCallResult.NotModified -> {
                if (cached == null) {
                    emit(
                        DataState.Error(
                            ApiFailure.InvalidResponse(
                                IllegalStateException("Latest response was 304 without cached data"),
                            ),
                        ),
                    )
                } else {
                    emit(
                        DataState.Data(
                            cached.model,
                            DataOrigin.CACHE,
                            result.etag ?: cached.entity.etag,
                            cached.entity.cachedAtMs,
                        ),
                    )
                }
            }
            is ApiCallResult.Failure -> {
                val failure = result.failure
                handleAuthenticationFailure(endpoint.serverScope, failure)
                if (failure is ApiFailure.Connection) {
                    emit(
                        DataState.Offline(
                            cachedValue = cached?.model,
                            failure = failure,
                            cachedAtMillis = cached?.entity?.cachedAtMs,
                        ),
                    )
                } else {
                    emit(DataState.Error(failure))
                }
            }
        }
    }

    suspend fun createCircle(
        name: String,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<Circle> = mutate(invalidate = true) { endpoint ->
        performApiCall(
            {
                endpoint.api.createCircle(
                    IdempotencyKeys.requireValid(idempotencyKey),
                    CreateCircleRequestDto(name),
                )
            },
            { it.toModel() },
        )
    }

    suspend fun updateCircle(circleId: String, name: String): MutationResult<Circle> =
        mutate(invalidate = true) { endpoint ->
            performApiCall(
                { endpoint.api.updateCircle(circleId, UpdateCircleRequestDto(name)) },
                { it.toModel() },
            )
        }

    suspend fun deleteCircle(
        circleId: String,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<Unit> = mutateEmpty(invalidate = true) { endpoint ->
        endpoint.api.deleteCircle(circleId, IdempotencyKeys.requireValid(idempotencyKey))
    }

    suspend fun updateMemberRole(
        circleId: String,
        userId: String,
        role: CircleRole,
    ): MutationResult<CircleMember> = mutate(invalidate = true) { endpoint ->
        performApiCall(
            {
                endpoint.api.updateCircleMember(
                    circleId,
                    userId,
                    UpdateCircleMemberRequestDto(role.wireValue),
                )
            },
            { it.toModel() },
        )
    }

    suspend fun removeMember(
        circleId: String,
        userId: String,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<Unit> = mutateEmpty(invalidate = true) { endpoint ->
        endpoint.api.removeCircleMember(
            circleId,
            userId,
            IdempotencyKeys.requireValid(idempotencyKey),
        )
    }

    suspend fun createInvitation(
        circleId: String,
        expiresAt: Instant,
        maxUses: Int,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<CreatedInvitation> = mutate(invalidate = false) { endpoint ->
        performApiCall(
            {
                endpoint.api.createCircleInvitation(
                    circleId,
                    IdempotencyKeys.requireValid(idempotencyKey),
                    CreateInvitationRequestDto(expiresAt.toString(), maxUses),
                )
            },
            { it.toModel() },
        )
    }

    suspend fun revokeInvitation(
        circleId: String,
        invitationId: String,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<Unit> = mutateEmpty(invalidate = false) { endpoint ->
        endpoint.api.revokeCircleInvitation(
            circleId,
            invitationId,
            IdempotencyKeys.requireValid(idempotencyKey),
        )
    }

    suspend fun previewInvitation(token: String): MutationResult<InvitationPreview> =
        mutate(invalidate = false) { endpoint ->
            performApiCall(
                { endpoint.api.previewInvitation(InvitationTokenRequestDto(token)) },
                { it.toModel() },
            )
        }

    suspend fun joinCircle(
        token: String,
        sharingEnabled: Boolean,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<Circle> = mutate(invalidate = true) { endpoint ->
        performApiCall(
            {
                endpoint.api.joinCircle(
                    IdempotencyKeys.requireValid(idempotencyKey),
                    JoinCircleRequestDto(token, sharingEnabled),
                )
            },
            { it.toModel() },
        )
    }

    suspend fun leaveCircle(
        circleId: String,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<Unit> = mutateEmpty(invalidate = true) { endpoint ->
        endpoint.api.leaveCircle(circleId, IdempotencyKeys.requireValid(idempotencyKey))
    }

    suspend fun setSharing(
        circleId: String,
        enabled: Boolean,
    ): MutationResult<CircleMember> = mutate(invalidate = true) { endpoint ->
        performApiCall(
            { endpoint.api.updateCircleSharing(circleId, UpdateSharingRequestDto(enabled)) },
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
        invalidate: Boolean,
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
        if (invalidate && mutation is MutationResult.Success) {
            invalidateSharedHistory(endpoint.serverScope)
        }
        return mutation
    }

    private suspend fun mutateEmpty(
        invalidate: Boolean,
        call: suspend (Endpoint) -> retrofit2.Response<Unit>,
    ): MutationResult<Unit> {
        val endpoint = when (val resolved = resolveEndpoint()) {
            is EndpointResolution.Failure -> return MutationResult.Failure(resolved.failure)
            is EndpointResolution.Success -> resolved.endpoint
        }
        val result = performEmptyApiCall { call(endpoint) }
        if (result is MutationResult.Failure) {
            handleAuthenticationFailure(endpoint.serverScope, result.failure)
        } else if (invalidate) {
            invalidateSharedHistory(endpoint.serverScope)
        }
        return result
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
            val api = checkNotNull(
                clientFactory.createAuthenticatedClient(
                    session.baseUrl,
                    session.allowInsecureHttp,
                    token,
                ).authenticatedApi,
            )
            EndpointResolution.Success(Endpoint(session.serverScope, session.userId, api))
        } catch (error: Throwable) {
            val classified = classifyConnectionFailure(error)
            EndpointResolution.Failure(
                if (classified is ConnectionFailure.InvalidPayload) {
                    ApiFailure.InvalidResponse(error)
                } else {
                    ApiFailure.Connection(classified)
                },
            )
        }
    }

    private fun handleAuthenticationFailure(serverScope: String, failure: ApiFailure) {
        if (failure.isAuthenticationFailure()) {
            sessionStore.markAuthFailed(serverScope)
        }
    }

    private suspend fun loadLatestCache(
        serverScope: String,
        cacheKey: String,
    ): CachedLatest? {
        val entity = cacheDao.get(serverScope, cacheKey) ?: return null
        return runCatching {
            val dto = ApiJson.decode(entity.payloadJson, LatestMembersResponseDto::class.java)
            CachedLatest(entity, dto.toModel())
        }.getOrElse {
            cacheDao.delete(serverScope, cacheKey)
            null
        }
    }

    private suspend fun invalidateSharedHistory(serverScope: String) {
        INVALIDATED_PREFIXES.forEach { cacheDao.deletePrefix(serverScope, it) }
    }

    private data class Endpoint(
        val serverScope: String,
        val userId: String,
        val api: AuthenticatedApi,
    )

    private sealed interface EndpointResolution {
        data class Success(val endpoint: Endpoint) : EndpointResolution
        data class Failure(val failure: ApiFailure) : EndpointResolution
    }

    private data class CachedLatest(
        val entity: ResponseCacheEntity,
        val model: LatestMembers,
    )

    private companion object {
        const val LATEST_PREFIX = "latest:"
        val INVALIDATED_PREFIXES = listOf(
            LATEST_PREFIX,
            "timeline:",
            "tracks:",
            "track:",
            "geojson:",
        )
    }
}
