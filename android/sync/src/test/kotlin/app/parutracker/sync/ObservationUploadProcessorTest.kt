package app.parutracker.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.parutracker.core.database.ParuTrackerDatabase
import app.parutracker.core.database.entity.ObservationEntity
import app.parutracker.core.database.entity.UploadState
import app.parutracker.core.network.ServerClientFactory
import app.parutracker.data.auth.ActiveServerSession
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.data.auth.EnrollmentRepository
import app.parutracker.data.auth.ScopedSessionStatus
import app.parutracker.data.auth.ScopedSessionStatusStore
import app.parutracker.data.auth.ScopedTokenStore
import app.parutracker.data.auth.SessionLifecycleManager
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class ObservationUploadProcessorTest {
    private lateinit var database: ParuTrackerDatabase
    private lateinit var server: MockWebServer
    private lateinit var sessionStore: FakeSessionStore
    private lateinit var statusStore: FakeStatusStore
    private lateinit var processor: ObservationUploadProcessor

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ParuTrackerDatabase::class.java,
        ).allowMainThreadQueries().build()
        server = MockWebServer()
        server.start()
        val scope = server.url("/").toString().trimEnd('/')
        sessionStore = FakeSessionStore(
            ActiveServerSession(
                serverScope = scope,
                baseUrl = scope,
                allowInsecureHttp = true,
                userId = USER_ID,
                deviceId = DEVICE_ID,
                clientInstanceId = CLIENT_ID,
                authFailed = false,
            ),
        )
        val tokenStore = FakeTokenStore(scope, TOKEN)
        statusStore = FakeStatusStore()
        val enrollmentRepository = EnrollmentRepository(
            ServerClientFactory(),
            tokenStore,
            sessionStore,
            SessionLifecycleManager(
                tokenStore = tokenStore,
                sessionStore = sessionStore,
                statusStore = statusStore,
                database = database,
                hooks = emptySet(),
            ),
        )
        processor = ObservationUploadProcessor(
            enrollmentRepository,
            ServerClientFactory(),
            database.observationDao(),
            Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC),
        )
    }

    @After
    fun tearDown() {
        database.close()
        server.shutdown()
    }

    @Test
    fun partialResponsePurgesAcceptedAndDuplicateAndRetainsRejected() = runBlocking {
        val accepted = observation(IDS[0], 1)
        val duplicate = observation(IDS[1], 2)
        val rejected = observation(IDS[2], 3)
        for (observation in listOf(accepted, duplicate, rejected)) {
            database.observationDao().insert(observation)
        }
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "accepted_ids":["${accepted.id}"],
                  "duplicate_ids":["${duplicate.id}"],
                  "rejected":[{"id":"${rejected.id}","code":"duplicate_sequence","message":"used"}],
                  "server_time":"2026-07-21T12:00:00Z",
                  "next_cursor":null
                }
                """.trimIndent(),
            ),
        )

        assertEquals(UploadStepResult.Uploaded, processor.uploadNextBatch())

        val dao = database.observationDao()
        assertNull(dao.findById(scope(), accepted.id))
        assertNull(dao.findById(scope(), duplicate.id))
        assertEquals(UploadState.REJECTED, dao.findById(scope(), rejected.id)?.uploadState)
        val request = server.takeRequest()
        assertEquals("Bearer $TOKEN", request.getHeader("Authorization"))
        assertEquals("gzip", request.getHeader("Content-Encoding"))
        assertEquals(
            Instant.parse("2026-07-21T12:00:00Z"),
            statusStore.get(scope()).lastSuccessfulSync,
        )
    }

    @Test
    fun retryableHttpFailurePersistsAttemptMetadata() = runBlocking {
        val queued = observation(IDS[0], 1)
        database.observationDao().insert(queued)
        server.enqueue(MockResponse().setResponseCode(503))

        assertEquals(UploadStepResult.Retry, processor.uploadNextBatch())

        val retained = database.observationDao().findById(scope(), queued.id)
        assertEquals(1, retained?.attemptCount)
        assertEquals(NOW, retained?.lastAttemptAtMs)
        assertEquals(NOW + 30_000, retained?.nextAttemptAtMs)
        assertEquals("http_503", retained?.lastErrorCode)
    }

    @Test
    fun unauthorizedResponseStopsRetriesAndMarksSession() = runBlocking {
        database.observationDao().insert(observation(IDS[0], 1))
        server.enqueue(MockResponse().setResponseCode(401))

        assertEquals(UploadStepResult.AuthenticationFailed, processor.uploadNextBatch())
        assertTrue(requireNotNull(sessionStore.current()).authFailed)
    }

    @Test
    fun retryMetadataUsesCappedExponentialBackoff() {
        assertEquals(30_000, RetryMetadata.delayMillis(1))
        assertEquals(60_000, RetryMetadata.delayMillis(2))
        assertEquals(21_600_000, RetryMetadata.delayMillis(50))
    }

    private fun observation(id: String, sequence: Long) = ObservationEntity(
        serverScope = scope(),
        id = id,
        clientInstanceId = CLIENT_ID,
        sequenceNumber = sequence,
        capturedAtMs = NOW - 1_000,
        latitude = 48.0,
        longitude = 2.0,
        accuracyMetres = 5.0,
        isMock = false,
        provider = "gps",
        createdAtMs = NOW - 1_000,
    )

    private fun scope() = server.url("/").toString().trimEnd('/')

    private class FakeTokenStore(scope: String, token: String) : ScopedTokenStore {
        private val values = mutableMapOf(scope to token)
        override fun put(serverScope: String, token: String) {
            values[serverScope] = token
        }
        override fun get(serverScope: String): String? = values[serverScope]
        override fun remove(serverScope: String) {
            values.remove(serverScope)
        }
    }

    private class FakeSessionStore(
        private var session: ActiveServerSession?,
    ) : ActiveSessionStore {
        override fun current(): ActiveServerSession? = session
        override fun clientInstanceId(): String = CLIENT_ID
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

    private class FakeStatusStore : ScopedSessionStatusStore {
        private val values = mutableMapOf<String, ScopedSessionStatus>()

        override fun get(serverScope: String): ScopedSessionStatus =
            values[serverScope] ?: ScopedSessionStatus()

        override fun recordServerInfo(
            serverScope: String,
            version: String,
            mapStyleUrl: String?,
            geocoderAttribution: String?,
        ) {
            values[serverScope] = get(serverScope).copy(
                serverVersion = version,
                mapStyleUrl = mapStyleUrl,
                geocoderAttribution = geocoderAttribution,
            )
        }

        override fun recordServerVersion(serverScope: String, version: String) {
            values[serverScope] = get(serverScope).copy(serverVersion = version)
        }

        override fun recordSuccessfulSync(serverScope: String, completedAt: Instant) {
            values[serverScope] = get(serverScope).copy(lastSuccessfulSync = completedAt)
        }

        override fun remove(serverScope: String) {
            values.remove(serverScope)
        }
    }

    private companion object {
        const val NOW = 1_753_099_200_000L
        const val CLIENT_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1201"
        const val USER_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1202"
        const val DEVICE_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1203"
        const val TOKEN = "ptd_7MT9pH2nR4vK8xQ3cD6sW1yF5aJ0uB2e"
        val IDS = listOf(
            "018f5f8c-7f3b-7d1a-9a31-2b9979af1220",
            "018f5f8c-7f3b-7d1a-9a31-2b9979af1221",
            "018f5f8c-7f3b-7d1a-9a31-2b9979af1222",
        )
    }
}
