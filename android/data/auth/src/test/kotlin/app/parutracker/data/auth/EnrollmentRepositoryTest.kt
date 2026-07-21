package app.parutracker.data.auth

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.parutracker.core.database.ParuTrackerDatabase
import app.parutracker.core.database.entity.LatestLocationEntity
import app.parutracker.core.database.entity.ObservationEntity
import app.parutracker.core.network.ServerClientFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EnrollmentRepositoryTest {
    private lateinit var database: ParuTrackerDatabase
    private lateinit var server: MockWebServer
    private lateinit var tokens: FakeTokenStore
    private lateinit var sessions: FakeSessionStore
    private lateinit var statuses: FakeStatusStore
    private lateinit var hook: RecordingLifecycleHook

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ParuTrackerDatabase::class.java,
        ).allowMainThreadQueries().build()
        server = MockWebServer()
        server.start()
        tokens = FakeTokenStore()
        tokens.put(OLD_SERVER, OLD_DEVICE_TOKEN)
        sessions = FakeSessionStore(
            ActiveServerSession(
                serverScope = OLD_SERVER,
                baseUrl = OLD_SERVER,
                allowInsecureHttp = false,
                userId = USER_ID,
                deviceId = DEVICE_ID,
                clientInstanceId = CLIENT_ID,
                authFailed = false,
            ),
        )
        statuses = FakeStatusStore()
        statuses.recordServerInfo(OLD_SERVER, "0.9.0", "https://old.example/style.json", null)
        hook = RecordingLifecycleHook()
    }

    @After
    fun tearDown() {
        database.close()
        server.shutdown()
    }

    @Test
    fun exchangeStoresScopedTokenAndClearsOnlyOldServerCaches() = runBlocking {
        database.latestLocationDao().upsert(
            listOf(
                LatestLocationEntity(
                    serverScope = OLD_SERVER,
                    circleId = "circle",
                    memberId = "member",
                    displayName = "Member",
                    latitude = 1.0,
                    longitude = 2.0,
                    accuracyMetres = 3.0,
                    capturedAtMs = 4,
                    activityType = "walking",
                    activityConfidence = 0.8,
                    batteryPercent = 50,
                    sharingEnabled = true,
                    cachedAtMs = 5,
                ),
            ),
        )
        val queued = ObservationEntity(
            serverScope = OLD_SERVER,
            id = SAMPLE_ID,
            clientInstanceId = CLIENT_ID,
            sequenceNumber = 1,
            capturedAtMs = 1,
            latitude = 1.0,
            longitude = 2.0,
            accuracyMetres = 3.0,
            isMock = false,
            provider = "gps",
            createdAtMs = 1,
        )
        database.observationDao().insert(queued)
        server.enqueue(MockResponse().setResponseCode(200).setBody(serverInfoJson()))
        server.enqueue(MockResponse().setResponseCode(201).setBody(enrollmentJson()))
        val repository = EnrollmentRepository(
            ServerClientFactory(),
            tokens,
            sessions,
            lifecycle(),
        )

        val result = repository.enroll(
            serverInput = server.url("/").toString(),
            allowInsecureHttp = true,
            code = "PT-7M4K-9Q2X",
            deviceName = "Phone",
            appVersion = "0.1.0",
        )

        assertTrue(result is EnrollmentResult.Success)
        val active = requireNotNull(sessions.current())
        assertEquals(server.url("/").toString().trimEnd('/'), active.serverScope)
        assertEquals(DEVICE_TOKEN, tokens.get(active.serverScope))
        assertNull(tokens.get(OLD_SERVER))
        assertEquals(
            "https://tiles.example/styles/household.json",
            repository.activeSessionStatus()?.mapStyleUrl,
        )
        assertEquals(
            "Maps by Household Tiles",
            repository.activeSessionStatus()?.geocoderAttribution,
        )
        assertNull(statuses.get(OLD_SERVER).serverVersion)
        assertEquals(
            listOf(
                "leaving:$OLD_SERVER:SERVER_REPLACED",
                "activated:${active.serverScope}",
            ),
            hook.events,
        )
        assertTrue(database.latestLocationDao().observeCircle(OLD_SERVER, "circle").first().isEmpty())
        assertNotNull(database.observationDao().findById(OLD_SERVER, SAMPLE_ID))
        assertFalse(server.takeRequest().headers.names().contains("Authorization"))
        assertFalse(server.takeRequest().headers.names().contains("Authorization"))
    }

    @Test
    fun disconnectClearsOnlyActiveScopeAndNotifiesLifecycleHook() = runBlocking {
        database.latestLocationDao().upsert(
            listOf(
                LatestLocationEntity(
                    serverScope = OLD_SERVER,
                    circleId = "circle",
                    memberId = "member",
                    displayName = "Member",
                    latitude = 1.0,
                    longitude = 2.0,
                    accuracyMetres = 3.0,
                    capturedAtMs = 4,
                    activityType = "unknown",
                    activityConfidence = null,
                    batteryPercent = null,
                    sharingEnabled = false,
                    cachedAtMs = 5,
                ),
            ),
        )
        val repository = EnrollmentRepository(
            ServerClientFactory(),
            tokens,
            sessions,
            lifecycle(),
        )

        val result = repository.disconnect()

        assertTrue(result is SessionResetResult.Cleared)
        assertNull(sessions.current())
        assertNull(tokens.get(OLD_SERVER))
        assertNull(statuses.get(OLD_SERVER).serverVersion)
        assertTrue(database.latestLocationDao().observeCircle(OLD_SERVER, "circle").first().isEmpty())
        assertEquals(listOf("leaving:$OLD_SERVER:DISCONNECT"), hook.events)
    }

    @Test
    fun roomSchemaContainsNoTokenColumn() {
        val db = database.openHelper.writableDatabase
        val cursor = db.query(
            "SELECT sql FROM sqlite_master WHERE type = 'table' AND sql IS NOT NULL",
        )
        val definitions = buildString {
            while (cursor.moveToNext()) append(cursor.getString(0))
        }
        cursor.close()

        assertFalse(definitions.contains("device_token", ignoreCase = true))
        assertFalse(definitions.contains("bearer", ignoreCase = true))
    }

    private fun serverInfoJson() =
        """
        {
          "name":"ParuTracker","server_version":"1.0.0",
          "supported_api_versions":["v1"],"server_time":"2026-07-21T12:00:00Z",
          "capabilities":{"websocket":true,"exports":true,"deletion":true,
            "reverse_geocoding":false,
            "map_style_url":"https://tiles.example/styles/household.json",
            "geocoder_attribution":"Maps by Household Tiles",
            "insecure_http":true},
          "limits":{"samples_per_batch":500,"batch_compressed_bytes":2097152,
            "batch_decompressed_bytes":10485760,"history_range_days":31,
            "page_size_max":100,"geojson_points_max":10000}
        }
        """.trimIndent()

    private fun enrollmentJson() =
        """
        {
          "token_type":"Bearer","device_token":"$DEVICE_TOKEN",
          "user":{"id":"$USER_ID","display_name":"Alex","timezone":"UTC",
            "created_at":"2026-07-21T11:59:58Z"},
          "device":{"id":"$DEVICE_ID","name":"Phone","platform":"android",
            "app_version":"0.1.0","created_at":"2026-07-21T11:59:58Z",
            "last_seen_at":"2026-07-21T11:59:58Z","revoked_at":null,"is_current":true},
          "server":${serverInfoJson()}
        }
        """.trimIndent()

    private class FakeTokenStore : ScopedTokenStore {
        private val values = mutableMapOf<String, String>()
        override fun put(serverScope: String, token: String) {
            values[serverScope] = token
        }
        override fun get(serverScope: String): String? = values[serverScope]
        override fun remove(serverScope: String) {
            values.remove(serverScope)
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

        override fun recordSuccessfulSync(serverScope: String, completedAt: java.time.Instant) {
            values[serverScope] = get(serverScope).copy(lastSuccessfulSync = completedAt)
        }

        override fun remove(serverScope: String) {
            values.remove(serverScope)
        }
    }

    private class RecordingLifecycleHook : SessionScopeLifecycleHook {
        val events = mutableListOf<String>()

        override suspend fun onScopeLeaving(
            session: ActiveServerSession,
            reason: SessionScopeExitReason,
        ) {
            events += "leaving:${session.serverScope}:$reason"
        }

        override suspend fun onScopeActivated(session: ActiveServerSession) {
            events += "activated:${session.serverScope}"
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
            session = session?.takeIf { it.serverScope == serverScope }?.copy(authFailed = true)
        }
        override fun clear() {
            session = null
        }
    }

    private fun lifecycle() = SessionLifecycleManager(
        tokenStore = tokens,
        sessionStore = sessions,
        statusStore = statuses,
        database = database,
        hooks = setOf(hook),
    )

    private companion object {
        const val OLD_SERVER = "https://old.example"
        const val CLIENT_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1201"
        const val USER_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1202"
        const val DEVICE_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1203"
        const val SAMPLE_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1220"
        const val DEVICE_TOKEN = "ptd_7MT9pH2nR4vK8xQ3cD6sW1yF5aJ0uB2e"
        const val OLD_DEVICE_TOKEN = "ptd_old_7MT9pH2nR4vK8xQ3cD6sW1yF5aJ0uB2e"
    }
}
