package app.parutracker.data.timeline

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
import app.parutracker.core.network.dto.ActivityCorrectionRequestDto
import app.parutracker.core.network.dto.TimelineResponseDto
import app.parutracker.core.network.dto.TrackDetailDto
import app.parutracker.core.network.dto.TrackFeatureCollectionDto
import app.parutracker.core.network.dto.TrackListDto
import app.parutracker.core.network.isAuthenticationFailure
import app.parutracker.core.network.model.DerivedActivity
import app.parutracker.core.network.model.TimelineDay
import app.parutracker.core.network.model.TrackDetail
import app.parutracker.core.network.model.TrackFeatureCollection
import app.parutracker.core.network.model.TrackPage
import app.parutracker.core.network.model.TrackSegment
import app.parutracker.core.network.model.toModel
import app.parutracker.core.network.performApiCall
import app.parutracker.core.network.toMutationResult
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.data.auth.ScopedTokenStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import retrofit2.Response
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TimelineRepository @Inject constructor(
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

    fun day(
        userId: String,
        date: LocalDate,
        timezone: ZoneId,
        cursor: String? = null,
        limit: Int? = null,
    ): Flow<DataState<TimelineDay>> = cachedRead(
        namespace = TIMELINE_PREFIX,
        components = arrayOf(userId, date.toString(), timezone.id, cursor, limit?.toString()),
        dtoType = TimelineResponseDto::class.java,
        call = { api, etag ->
            api.timeline(userId, date.toString(), timezone.id, cursor, limit, etag)
        },
        mapper = { it.toModel() },
    )

    fun tracks(
        userId: String,
        from: Instant,
        to: Instant,
        cursor: String? = null,
        limit: Int? = null,
    ): Flow<DataState<TrackPage>> = cachedRead(
        namespace = TRACKS_PREFIX,
        components = arrayOf(userId, from.toString(), to.toString(), cursor, limit?.toString()),
        dtoType = TrackListDto::class.java,
        call = { api, etag ->
            api.tracks(userId, from.toString(), to.toString(), cursor, limit, etag)
        },
        mapper = { it.toModel() },
    )

    fun track(trackId: String): Flow<DataState<TrackDetail>> = cachedRead(
        namespace = TRACK_PREFIX,
        components = arrayOf<String?>(trackId),
        dtoType = TrackDetailDto::class.java,
        call = { api, etag -> api.track(trackId, etag) },
        mapper = { it.toModel() },
    )

    fun geoJson(
        trackId: String,
        maxPoints: Int? = null,
    ): Flow<DataState<TrackFeatureCollection>> = cachedRead(
        namespace = GEOJSON_PREFIX,
        components = arrayOf(trackId, maxPoints?.toString()),
        dtoType = TrackFeatureCollectionDto::class.java,
        call = { api, etag -> api.trackGeoJson(trackId, maxPoints, etag) },
        mapper = { it.toModel() },
    )

    suspend fun correctActivity(
        segmentId: String,
        activity: DerivedActivity,
    ): MutationResult<TrackSegment> = mutate { endpoint ->
        performApiCall(
            {
                endpoint.api.correctTrackSegmentActivity(
                    segmentId,
                    ActivityCorrectionRequestDto(activity.wireValue),
                )
            },
            { it.toModel() },
        )
    }

    suspend fun revertActivity(
        segmentId: String,
        idempotencyKey: String = IdempotencyKeys.newKey(),
    ): MutationResult<TrackSegment> = mutate { endpoint ->
        performApiCall(
            {
                endpoint.api.revertTrackSegmentActivity(
                    segmentId,
                    IdempotencyKeys.requireValid(idempotencyKey),
                )
            },
            { it.toModel() },
        )
    }

    private fun <D : Any, T> cachedRead(
        namespace: String,
        components: Array<String?>,
        dtoType: Class<D>,
        call: suspend (AuthenticatedApi, String?) -> Response<D>,
        mapper: (D) -> T,
    ): Flow<DataState<T>> = flow {
        emit(DataState.Loading)
        val endpoint = when (val resolved = resolveEndpoint()) {
            is EndpointResolution.Failure -> {
                emit(DataState.Error(resolved.failure))
                return@flow
            }
            is EndpointResolution.Success -> resolved.endpoint
        }
        val cacheKey = CacheKeys.key(namespace, endpoint.userId, *components)
        val cached = loadCache(endpoint.serverScope, cacheKey, dtoType, mapper)
        val result = performApiCall(
            { call(endpoint.api, cached?.entity?.etag) },
            { dto -> dto to mapper(dto) },
        )
        when (result) {
            is ApiCallResult.Success -> {
                val (dto, model) = result.value
                val cachedAt = clock.millis()
                cacheDao.upsert(
                    ResponseCacheEntity(
                        endpoint.serverScope,
                        cacheKey,
                        result.etag,
                        ApiJson.encode(dto, dtoType),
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
                                IllegalStateException("304 response had no validated cache entry"),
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

    private suspend fun <D : Any, T> loadCache(
        serverScope: String,
        cacheKey: String,
        dtoType: Class<D>,
        mapper: (D) -> T,
    ): CachedValue<T>? {
        val entity = cacheDao.get(serverScope, cacheKey) ?: return null
        return runCatching {
            CachedValue(entity, mapper(ApiJson.decode(entity.payloadJson, dtoType)))
        }.getOrElse {
            cacheDao.delete(serverScope, cacheKey)
            null
        }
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
            INVALIDATED_PREFIXES.forEach { cacheDao.deletePrefix(endpoint.serverScope, it) }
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

    private data class Endpoint(
        val serverScope: String,
        val userId: String,
        val api: AuthenticatedApi,
    )

    private sealed interface EndpointResolution {
        data class Success(val endpoint: Endpoint) : EndpointResolution
        data class Failure(val failure: ApiFailure) : EndpointResolution
    }

    private data class CachedValue<T>(
        val entity: ResponseCacheEntity,
        val model: T,
    )

    private companion object {
        const val TIMELINE_PREFIX = "timeline:"
        const val TRACKS_PREFIX = "tracks:"
        const val TRACK_PREFIX = "track:"
        const val GEOJSON_PREFIX = "geojson:"
        val INVALIDATED_PREFIXES =
            listOf(TIMELINE_PREFIX, TRACKS_PREFIX, TRACK_PREFIX, GEOJSON_PREFIX)
    }
}
