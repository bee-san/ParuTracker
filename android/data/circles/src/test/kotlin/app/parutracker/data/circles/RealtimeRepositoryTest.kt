package app.parutracker.data.circles

import app.parutracker.core.database.entity.ResponseCacheEntity
import app.parutracker.core.network.ServerClient
import app.parutracker.core.network.ServerClientFactory
import app.parutracker.data.auth.ActiveServerSession
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.random.Random

class RealtimeRepositoryTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun reconnectUsesResumeCursorAndSuppressesReplayedEvent() = runBlocking {
        val firstSocket = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(EVENT_ONE)
                webSocket.close(1012, "restart")
            }
        }
        val secondSocket = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(EVENT_ONE)
                webSocket.send(EVENT_TWO)
                webSocket.close(1000, "done")
            }
        }
        server.enqueue(
            MockResponse()
                .setHeader("Sec-WebSocket-Protocol", ServerClient.REALTIME_SUBPROTOCOL)
                .withWebSocketUpgrade(firstSocket),
        )
        server.enqueue(
            MockResponse()
                .setHeader("Sec-WebSocket-Protocol", ServerClient.REALTIME_SUBPROTOCOL)
                .withWebSocketUpgrade(secondSocket),
        )
        val cache = FakeResponseCacheDao()
        cache.upsert(ResponseCacheEntity(SCOPE, "latest:test", "\"old\"", "{}", 1))
        val repository = RealtimeRepository(
            FakeSessionStore(session(server)),
            FakeTokenStore(mutableMapOf(SCOPE to "socket-token")),
            ServerClientFactory(),
            cache,
            RealtimeBackoff(Random(0)),
        )

        val eventIds = withTimeout(8_000) {
            repository.events(CIRCLE_ID)
                .filterIsInstance<RealtimeState.Event>()
                .map { it.value.eventId }
                .take(2)
                .toList()
        }

        assertEquals(listOf("evt_1", "evt_2"), eventIds)
        val firstRequest = server.takeRequest()
        val secondRequest = server.takeRequest()
        assertEquals("Bearer socket-token", firstRequest.getHeader("Authorization"))
        assertEquals(
            ServerClient.REALTIME_SUBPROTOCOL,
            firstRequest.getHeader("Sec-WebSocket-Protocol"),
        )
        assertTrue(secondRequest.path.orEmpty().contains("since_event_id=evt_1"))
        assertTrue(cache.entries.isEmpty())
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
        val EVENT_ONE = """
            {
              "event_id":"evt_1",
              "type":"sharing.changed",
              "circle_id":"$CIRCLE_ID",
              "member_id":"$USER_ID",
              "occurred_at":"2026-07-21T12:00:00Z",
              "payload":{"sharing_enabled":true}
            }
        """.trimIndent()
        val EVENT_TWO = """
            {
              "event_id":"evt_2",
              "type":"resync_required",
              "circle_id":"$CIRCLE_ID",
              "member_id":"$USER_ID",
              "occurred_at":"2026-07-21T12:00:01Z",
              "payload":{"reason":"buffer_overflow"}
            }
        """.trimIndent()
    }
}
