package app.parutracker.data.places

import app.parutracker.core.database.dao.ResponseCacheDao
import app.parutracker.core.database.entity.ResponseCacheEntity
import app.parutracker.core.network.MutationResult
import app.parutracker.core.network.DataState
import app.parutracker.core.network.ServerClientFactory
import app.parutracker.core.network.model.PlaceCategory
import app.parutracker.core.network.model.Position
import app.parutracker.core.network.model.VisitStatus
import app.parutracker.data.auth.ActiveServerSession
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.data.auth.ScopedTokenStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class PlacesRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var cache: FakeCache
    private lateinit var sessions: FakeSessions
    private lateinit var repository: PlacesRepository

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        cache = FakeCache()
        sessions = FakeSessions(
            ActiveServerSession(
                SCOPE,
                server.url("/").toString(),
                true,
                USER_ID,
                DEVICE_ID,
                CLIENT_ID,
                false,
            ),
        )
        repository = PlacesRepository(
            sessions,
            FakeTokens(),
            ServerClientFactory(),
            cache,
            Clock.fixed(Instant.parse("2026-07-21T12:30:00Z"), ZoneOffset.UTC),
        )
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    @Test
    fun createAndReviewUseAuthIdempotencyAndExplicitNullMergePatch() = runBlocking {
        cache.upsert(ResponseCacheEntity(SCOPE, "timeline:test", "\"old\"", "{}", 1))
        server.enqueue(MockResponse().setResponseCode(201).setBody(PLACE_JSON))
        server.enqueue(MockResponse().setResponseCode(200).setBody(VISIT_JSON))

        val place = repository.createPlace(
            name = "Home",
            category = PlaceCategory.HOME,
            center = Position(48.8, 2.3),
            radiusMetres = 65.0,
            idempotencyKey = "place-create-key-1234",
        )
        val visit = repository.reviewVisit(
            VISIT_ID,
            VisitReview(
                status = VisitStatus.CONFIRMED,
                name = NullablePatch.Set("Cafe"),
                placeId = NullablePatch.Clear,
                applyPlaceToSimilarVisits = true,
            ),
        )

        assertTrue(place is MutationResult.Success)
        assertTrue(visit is MutationResult.Success)
        assertTrue(cache.entries.isEmpty())

        val createRequest = server.takeRequest()
        assertEquals("Bearer places-token", createRequest.getHeader("Authorization"))
        assertEquals("place-create-key-1234", createRequest.getHeader("Idempotency-Key"))
        assertEquals("/api/v1/places", createRequest.path)

        val reviewRequest = server.takeRequest()
        assertTrue(
            reviewRequest.getHeader("Content-Type")
                .orEmpty()
                .startsWith("application/merge-patch+json"),
        )
        val body = reviewRequest.body.readUtf8()
        assertTrue(body.contains("\"place_id\":null"))
        assertTrue(body.contains("\"name\":\"Cafe\""))
        assertTrue(body.contains("\"apply_place_to_similar_visits\":true"))
    }

    @Test
    fun offlineCacheIsNotReusedAfterAccountChangesOnSameServer() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setHeader("ETag", "\"places\"").setBody(
                """{"data":[$PLACE_JSON],"pagination":{"has_more":false,"next_cursor":null}}""",
            ),
        )
        assertTrue(repository.places().toList().last() is DataState.Data)

        sessions.activate(
            requireNotNull(sessions.current()).copy(
                userId = "018f5f8c-7f3b-7d1a-9a31-2b9979af1204",
            ),
        )
        server.shutdown()

        val offline = repository.places().toList().last()

        assertTrue(offline is DataState.Offline && offline.cachedValue == null)
    }

    private class FakeCache : ResponseCacheDao {
        val entries = mutableMapOf<Pair<String, String>, ResponseCacheEntity>()
        override suspend fun get(serverScope: String, cacheKey: String) =
            entries[serverScope to cacheKey]
        override fun observe(serverScope: String, cacheKey: String): Flow<ResponseCacheEntity?> =
            flowOf(entries[serverScope to cacheKey])
        override suspend fun upsert(entry: ResponseCacheEntity) {
            entries[entry.serverScope to entry.cacheKey] = entry
        }
        override suspend fun delete(serverScope: String, cacheKey: String) {
            entries.remove(serverScope to cacheKey)
        }
        override suspend fun deletePrefix(serverScope: String, prefix: String) {
            entries.keys.removeAll { it.first == serverScope && it.second.startsWith(prefix) }
        }
        override suspend fun clearServer(serverScope: String) {
            entries.keys.removeAll { it.first == serverScope }
        }
    }

    private class FakeSessions(
        private var session: ActiveServerSession?,
    ) : ActiveSessionStore {
        override fun current() = session
        override fun clientInstanceId() = CLIENT_ID
        override fun activate(session: ActiveServerSession) {
            this.session = session
        }
        override fun markAuthFailed(serverScope: String) {
            if (session?.serverScope == serverScope) session = session?.copy(authFailed = true)
        }
        override fun clear() {
            session = null
        }
    }

    private class FakeTokens : ScopedTokenStore {
        override fun put(serverScope: String, token: String) = Unit
        override fun get(serverScope: String) = if (serverScope == SCOPE) "places-token" else null
        override fun remove(serverScope: String) = Unit
    }

    private companion object {
        const val SCOPE = "scope-a"
        const val USER_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1202"
        const val DEVICE_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1203"
        const val CLIENT_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1201"
        const val PLACE_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1240"
        const val VISIT_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1250"
        val PLACE_JSON = """
            {
              "id":"$PLACE_ID",
              "name":"Home",
              "category":"home",
              "center":{"latitude":48.8,"longitude":2.3},
              "radius_m":65.0,
              "source":"manual",
              "visit_count":0,
              "first_seen_at":null,
              "last_seen_at":null,
              "manually_edited_at":"2026-07-21T12:00:00Z",
              "created_at":"2026-07-21T12:00:00Z",
              "updated_at":"2026-07-21T12:00:00Z"
            }
        """.trimIndent()
        val VISIT_JSON = """
            {
              "id":"$VISIT_ID",
              "user_id":"$USER_ID",
              "place_id":null,
              "started_at":"2026-07-21T08:00:00Z",
              "ended_at":"2026-07-21T09:00:00Z",
              "duration_s":3600,
              "center":{"latitude":48.8,"longitude":2.3},
              "radius_m":25.0,
              "status":"confirmed",
              "confidence":0.9,
              "confidence_factors":[],
              "name":"Cafe",
              "manual_override":true,
              "algorithm_version":"stay-v1",
              "updated_at":"2026-07-21T12:00:00Z"
            }
        """.trimIndent()
    }
}
