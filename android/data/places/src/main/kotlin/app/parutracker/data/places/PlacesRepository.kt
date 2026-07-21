package app.parutracker.data.places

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
import app.parutracker.core.network.dto.CreatePlaceRequestDto
import app.parutracker.core.network.dto.PlaceListDto
import app.parutracker.core.network.dto.PositionDto
import app.parutracker.core.network.dto.UpdatePlaceRequestDto
import app.parutracker.core.network.isAuthenticationFailure
import app.parutracker.core.network.model.Place
import app.parutracker.core.network.model.PlaceCategory
import app.parutracker.core.network.model.PlacePage
import app.parutracker.core.network.model.Position
import app.parutracker.core.network.model.Visit
import app.parutracker.core.network.model.VisitStatus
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
import javax.inject.Inject
import javax.inject.Singleton

data class PlacePatch(
    val name: String? = null,
    val category: PlaceCategory? = null,
    val center: Position? = null,
    val radiusMetres: Double? = null,
) {
    init {
        require(name != null || category != null || center != null || radiusMetres != null)
    }
}

sealed interface NullablePatch<out T> {
    data object Unchanged : NullablePatch<Nothing>
    data object Clear : NullablePatch<Nothing>
    data class Set<T>(val value: T) : NullablePatch<T>
}

data class VisitReview(
    val status: VisitStatus? = null,
    val name: NullablePatch<String> = NullablePatch.Unchanged,
    val placeId: NullablePatch<String> = NullablePatch.Unchanged,
    val applyPlaceToSimilarVisits: Boolean? = null,
) {
    init {
        require(
            status != null ||
                name !is NullablePatch.Unchanged ||
                placeId !is NullablePatch.Unchanged ||
                applyPlaceToSimilarVisits != null,
        )
    }
}

@Singleton
class PlacesRepository @Inject constructor(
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

    fun places(
        category: PlaceCategory? = null,
        cursor: String? = null,
        limit: Int? = null,
    ): Flow<DataState<PlacePage>> = flow {
        emit(DataState.Loading)
        val endpoint = when (val resolved = resolveEndpoint()) {
            is EndpointResolution.Failure -> {
                emit(DataState.Error(resolved.failure))
                return@flow
            }
            is EndpointResolution.Success -> resolved.endpoint
        }
        val key = CacheKeys.key(
            PLACES_PREFIX,
            endpoint.userId,
            category?.wireValue,
            cursor,
            limit?.toString(),
        )
        val cached = loadPlacesCache(endpoint.serverScope, key)
        val result = performApiCall(
            {
                endpoint.api.places(
                    cursor,
                    limit,
                    category?.wireValue,
                    cached?.entity?.etag,
                )
            },
            { dto -> dto to dto.toModel() },
        )
        when (result) {
            is ApiCallResult.Success -> {
                val (dto, model) = result.value
                val cachedAt = clock.millis()
                cacheDao.upsert(
                    ResponseCacheEntity(
                        endpoint.serverScope,
                        key,
                        result.etag,
                        ApiJson.encode(dto, PlaceListDto::class.java),
                        cachedAt,
                    ),
                )
                emit(DataState.Data(model, DataOrigin.NETWORK, result.etag, cachedAt))
            }
            is ApiCallResult.NotModified -> {
                if (cached == null) {
                    emit(
                        DataState.Error(
                            ApiFailure.InvalidResponse(
                                IllegalStateException("Places response was 304 without cache"),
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
                            cached?.model,
                            failure,
                            cached?.entity?.cachedAtMs,
                        ),
                    )
                } else {
                    emit(DataState.Error(failure))
                }
            }
        }
    }

    fun place(placeId: String): Flow<DataState<Place>> = read { endpoint ->
        performApiCall({ endpoint.api.place(placeId) }, { it.toModel() })
    }

    fun visit(visitId: String): Flow<DataState<Visit>> = read { endpoint ->
        performApiCall({ endpoint.api.visit(visitId) }, { it.toModel() })
    }

    suspend fun createPlace(
        name: String,
        category: PlaceCategory,
        center: Position,
        radiusMetres: Double,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<Place> = mutate { endpoint ->
        performApiCall(
            {
                endpoint.api.createPlace(
                    IdempotencyKeys.requireValid(idempotencyKey),
                    CreatePlaceRequestDto(
                        name,
                        category.wireValue,
                        center.toDto(),
                        radiusMetres,
                    ),
                )
            },
            { it.toModel() },
        )
    }

    suspend fun updatePlace(
        placeId: String,
        patch: PlacePatch,
    ): MutationResult<Place> = mutate { endpoint ->
        performApiCall(
            {
                endpoint.api.updatePlace(
                    placeId,
                    UpdatePlaceRequestDto(
                        name = patch.name,
                        category = patch.category?.wireValue,
                        center = patch.center?.toDto(),
                        radiusMetres = patch.radiusMetres,
                    ),
                )
            },
            { it.toModel() },
        )
    }

    suspend fun deletePlace(
        placeId: String,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<Unit> {
        val endpoint = when (val resolved = resolveEndpoint()) {
            is EndpointResolution.Failure -> return MutationResult.Failure(resolved.failure)
            is EndpointResolution.Success -> resolved.endpoint
        }
        val result = performEmptyApiCall {
            endpoint.api.deletePlace(placeId, IdempotencyKeys.requireValid(idempotencyKey))
        }
        if (result is MutationResult.Failure) {
            handleAuthenticationFailure(endpoint.serverScope, result.failure)
        } else {
            invalidate(endpoint.serverScope)
        }
        return result
    }

    suspend fun reviewVisit(
        visitId: String,
        review: VisitReview,
    ): MutationResult<Visit> = mutate { endpoint ->
        val fields = linkedMapOf<String, Any?>()
        review.status?.let { fields["status"] = it.wireValue }
        when (val name = review.name) {
            NullablePatch.Unchanged -> Unit
            NullablePatch.Clear -> fields["name"] = null
            is NullablePatch.Set -> fields["name"] = name.value
        }
        when (val placeId = review.placeId) {
            NullablePatch.Unchanged -> Unit
            NullablePatch.Clear -> fields["place_id"] = null
            is NullablePatch.Set -> fields["place_id"] = placeId.value
        }
        review.applyPlaceToSimilarVisits?.let {
            fields["apply_place_to_similar_visits"] = it
        }
        performApiCall(
            { endpoint.api.reviewVisit(visitId, ApiJson.mergePatchBody(fields)) },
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
        if (mutation is MutationResult.Success) {
            invalidate(endpoint.serverScope)
        }
        return mutation
    }

    private suspend fun invalidate(serverScope: String) {
        cacheDao.deletePrefix(serverScope, PLACES_PREFIX)
        cacheDao.deletePrefix(serverScope, TIMELINE_PREFIX)
    }

    private suspend fun loadPlacesCache(
        serverScope: String,
        key: String,
    ): CachedPlaces? {
        val entity = cacheDao.get(serverScope, key) ?: return null
        return runCatching {
            val dto = ApiJson.decode(entity.payloadJson, PlaceListDto::class.java)
            CachedPlaces(entity, dto.toModel())
        }.getOrElse {
            cacheDao.delete(serverScope, key)
            null
        }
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
                    session.serverScope,
                    session.userId,
                    checkNotNull(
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

    private fun Position.toDto() = PositionDto(latitude, longitude)

    private data class Endpoint(
        val serverScope: String,
        val userId: String,
        val api: AuthenticatedApi,
    )

    private sealed interface EndpointResolution {
        data class Success(val endpoint: Endpoint) : EndpointResolution
        data class Failure(val failure: ApiFailure) : EndpointResolution
    }

    private data class CachedPlaces(
        val entity: ResponseCacheEntity,
        val model: PlacePage,
    )

    private companion object {
        const val PLACES_PREFIX = "places:"
        const val TIMELINE_PREFIX = "timeline:"
    }
}
