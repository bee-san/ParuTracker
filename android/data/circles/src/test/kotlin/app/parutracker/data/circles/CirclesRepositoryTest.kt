package app.parutracker.data.circles

import app.parutracker.core.database.entity.ResponseCacheEntity
import app.parutracker.core.network.DataOrigin
import app.parutracker.core.network.DataState
import app.parutracker.core.network.MutationResult
import app.parutracker.core.network.ServerClientFactory
import app.parutracker.data.auth.ActiveServerSession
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

class CirclesRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var cache: FakeResponseCacheDao
    private lateinit var repository: CirclesRepository

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        cache = FakeResponseCacheDao()
        repository = CirclesRepository(
            sessionStore = FakeSessionStore(session(server)),
            tokenStore = FakeTokenStore(mutableMapOf(SCOPE to "circle-token")),
            clientFactory = ServerClientFactory(),
            cacheDao = cache,
            clock = Clock.fixed(Instant.parse("2026-07-21T12:30:00Z"), ZoneOffset.UTC),
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun mutationsSendContractHeadersAndInvalidateSharedCaches() = runBlocking {
        cache.upsert(
            ResponseCacheEntity(SCOPE, "timeline:test", "\"old\"", "{}", 1),
        )
        server.enqueue(MockResponse().setResponseCode(201).setBody(CIRCLE_JSON))
        server.enqueue(MockResponse().setResponseCode(200).setBody(MEMBER_SHARING_JSON))

        val created = repository.createCircle(
            "Household",
            idempotencyKey = "circle-create-key-1234",
        )
        val sharing = repository.setSharing(CIRCLE_ID, true)

        assertTrue(created is MutationResult.Success)
        assertTrue(sharing is MutationResult.Success)
        assertTrue(cache.entries.isEmpty())

        val createRequest = server.takeRequest()
        assertEquals("Bearer circle-token", createRequest.getHeader("Authorization"))
        assertEquals("circle-create-key-1234", createRequest.getHeader("Idempotency-Key"))
        assertEquals("/api/v1/circles", createRequest.path)

        val sharingRequest = server.takeRequest()
        assertTrue(
            sharingRequest.getHeader("Content-Type")
                .orEmpty()
                .startsWith("application/merge-patch+json"),
        )
        assertEquals(
            """{"sharing_enabled":true}""",
            sharingRequest.body.readUtf8(),
        )
    }

    @Test
    fun latestRevalidatesExactCachedPayload() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("ETag", "\"latest-v1\"")
                .setBody(LATEST_JSON),
        )
        server.enqueue(MockResponse().setResponseCode(304).setHeader("ETag", "\"latest-v1\""))

        val network = repository.latest(CIRCLE_ID).toList().last()
        val cached = repository.latest(CIRCLE_ID).toList().last()

        assertTrue(network is DataState.Data && network.origin == DataOrigin.NETWORK)
        assertTrue(cached is DataState.Data && cached.origin == DataOrigin.CACHE)
        server.takeRequest()
        assertEquals("\"latest-v1\"", server.takeRequest().getHeader("If-None-Match"))
    }

    private fun session(server: MockWebServer) = ActiveServerSession(
        serverScope = SCOPE,
        baseUrl = server.url("/").toString(),
        allowInsecureHttp = true,
        userId = USER_ID,
        deviceId = DEVICE_ID,
        clientInstanceId = FakeSessionStore.CLIENT_ID,
        authFailed = false,
    )

    private companion object {
        const val SCOPE = "scope-a"
        const val USER_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1202"
        const val DEVICE_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1203"
        const val CIRCLE_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1210"
        val MEMBER_JSON = """
            {
              "user":{"id":"$USER_ID","display_name":"Alex"},
              "role":"owner",
              "sharing_enabled":false,
              "sharing_started_at":null,
              "joined_at":"2026-07-01T08:00:00Z"
            }
        """.trimIndent()
        val MEMBER_SHARING_JSON = MEMBER_JSON
            .replace("\"sharing_enabled\":false", "\"sharing_enabled\":true")
            .replace("\"sharing_started_at\":null", "\"sharing_started_at\":\"2026-07-21T12:00:00Z\"")
        val CIRCLE_JSON = """
            {
              "id":"$CIRCLE_ID",
              "name":"Household",
              "created_by":"$USER_ID",
              "created_at":"2026-07-01T08:00:00Z",
              "membership":$MEMBER_JSON,
              "member_count":1
            }
        """.trimIndent()
        val LATEST_JSON = """
            {
              "circle_id":"$CIRCLE_ID",
              "generated_at":"2026-07-21T12:00:00Z",
              "data":[
                {
                  "member":{"id":"$USER_ID","display_name":"Alex"},
                  "sharing_enabled":false,
                  "location":null
                }
              ]
            }
        """.trimIndent()
    }
}
