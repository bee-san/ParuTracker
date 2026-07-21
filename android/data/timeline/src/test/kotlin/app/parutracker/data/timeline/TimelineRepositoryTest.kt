package app.parutracker.data.timeline

import app.parutracker.core.database.dao.ResponseCacheDao
import app.parutracker.core.database.entity.ResponseCacheEntity
import app.parutracker.core.network.DataOrigin
import app.parutracker.core.network.DataState
import app.parutracker.core.network.MutationResult
import app.parutracker.core.network.ServerClientFactory
import app.parutracker.core.network.model.DerivedActivity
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
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class TimelineRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var cache: FakeResponseCacheDao
    private lateinit var sessions: FakeSessionStore
    private lateinit var repository: TimelineRepository

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        cache = FakeResponseCacheDao()
        sessions = FakeSessionStore(
            ActiveServerSession(
                serverScope = "scope-a",
                baseUrl = server.url("/").toString(),
                allowInsecureHttp = true,
                userId = USER_ID,
                deviceId = DEVICE_ID,
                clientInstanceId = CLIENT_ID,
                authFailed = false,
            ),
        )
        repository = TimelineRepository(
            sessions,
            FakeTokenStore(mapOf("scope-a" to "timeline-token")),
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
    fun timelineUsesEtagThenFallsBackToScopedCacheOffline() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", "\"timeline-v1\"")
                .setBody(TIMELINE_JSON),
        )

        val first = repository.day(
            USER_ID,
            LocalDate.parse("2026-07-21"),
            ZoneId.of("Europe/Paris"),
        ).toList().last()

        assertTrue(first is DataState.Data && first.origin == DataOrigin.NETWORK)
        val firstRequest = server.takeRequest()
        assertEquals("Bearer timeline-token", firstRequest.getHeader("Authorization"))
        assertEquals(null, firstRequest.getHeader("If-None-Match"))

        server.enqueue(MockResponse().setResponseCode(304).setHeader("ETag", "\"timeline-v1\""))
        val revalidated = repository.day(
            USER_ID,
            LocalDate.parse("2026-07-21"),
            ZoneId.of("Europe/Paris"),
        ).toList().last()

        assertTrue(revalidated is DataState.Data && revalidated.origin == DataOrigin.CACHE)
        assertEquals("\"timeline-v1\"", server.takeRequest().getHeader("If-None-Match"))

        server.shutdown()
        val offline = repository.day(
            USER_ID,
            LocalDate.parse("2026-07-21"),
            ZoneId.of("Europe/Paris"),
        ).toList().last()

        assertTrue(offline is DataState.Offline && offline.cachedValue != null)
        assertTrue(cache.entries.keys.all { it.first == "scope-a" })
    }

    @Test
    fun activityCorrectionAndReversionUseExactPatchAndDeleteContracts() = runBlocking {
        cache.upsert(ResponseCacheEntity("scope-a", "timeline:old", "\"old\"", "{}", 1))
        server.enqueue(MockResponse().setResponseCode(200).setBody(CORRECTED_SEGMENT_JSON))
        server.enqueue(MockResponse().setResponseCode(200).setBody(DERIVED_SEGMENT_JSON))

        val corrected = repository.correctActivity(SEGMENT_ID, DerivedActivity.WALKING)
        val reverted = repository.revertActivity(
            SEGMENT_ID,
            idempotencyKey = "correction-key-12345",
        )

        assertTrue(corrected is MutationResult.Success)
        assertTrue(reverted is MutationResult.Success)
        assertTrue(cache.entries.isEmpty())
        val patch = server.takeRequest()
        assertEquals("PATCH", patch.method)
        assertTrue(
            patch.getHeader("Content-Type")
                .orEmpty()
                .startsWith("application/merge-patch+json"),
        )
        assertEquals("""{"activity":"walking"}""", patch.body.readUtf8())
        val delete = server.takeRequest()
        assertEquals("DELETE", delete.method)
        assertEquals("correction-key-12345", delete.getHeader("Idempotency-Key"))
    }

    private class FakeResponseCacheDao : ResponseCacheDao {
        val entries = mutableMapOf<Pair<String, String>, ResponseCacheEntity>()

        override suspend fun get(serverScope: String, cacheKey: String) =
            entries[serverScope to cacheKey]

        override fun observe(
            serverScope: String,
            cacheKey: String,
        ): Flow<ResponseCacheEntity?> = flowOf(entries[serverScope to cacheKey])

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

    private class FakeSessionStore(
        private var session: ActiveServerSession?,
    ) : ActiveSessionStore {
        override fun current() = session
        override fun clientInstanceId() = CLIENT_ID
        override fun activate(session: ActiveServerSession) {
            this.session = session
        }
        override fun markAuthFailed(serverScope: String) {
            session = session?.takeIf { it.serverScope == serverScope }?.copy(authFailed = true)
        }
        override fun clear() {
            session = null
        }
    }

    private class FakeTokenStore(
        private val tokens: Map<String, String>,
    ) : ScopedTokenStore {
        override fun put(serverScope: String, token: String) = Unit
        override fun get(serverScope: String) = tokens[serverScope]
        override fun remove(serverScope: String) = Unit
    }

    private companion object {
        const val USER_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1202"
        const val DEVICE_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1203"
        const val CLIENT_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1201"
        const val TRACK_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1230"
        const val SEGMENT_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1231"
        val TIMELINE_JSON = """
            {
              "user_id":"$USER_ID",
              "date":"2026-07-21",
              "timezone":"Europe/Paris",
              "day_started_at":"2026-07-20T22:00:00Z",
              "day_ended_at":"2026-07-21T22:00:00Z",
              "summary":{
                "distance_m":0.0,
                "moving_duration_s":0,
                "stationary_duration_s":0,
                "confirmed_place_count":0
              },
              "bounds":null,
              "data":[],
              "pagination":{"has_more":false,"next_cursor":null}
            }
        """.trimIndent()
        val CORRECTED_SEGMENT_JSON = """
            {
              "id":"$SEGMENT_ID",
              "track_id":"$TRACK_ID",
              "started_at":"2026-07-21T08:00:00Z",
              "ended_at":"2026-07-21T09:00:00Z",
              "distance_m":1000.0,
              "duration_s":3600,
              "activity":{
                "type":"walking",
                "confidence":1.0,
                "source":"manual",
                "corrected":true
              },
              "algorithm_version":"activity-v1"
            }
        """.trimIndent()
        val DERIVED_SEGMENT_JSON = CORRECTED_SEGMENT_JSON
            .replace("\"confidence\":1.0", "\"confidence\":0.8")
            .replace("\"source\":\"manual\"", "\"source\":\"server_inferred\"")
            .replace("\"corrected\":true", "\"corrected\":false")
    }
}
