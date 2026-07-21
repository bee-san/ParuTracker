package app.parutracker.data.control

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.parutracker.core.database.ParuTrackerDatabase
import app.parutracker.core.database.entity.ResponseCacheEntity
import app.parutracker.core.network.ApiFailure
import app.parutracker.core.network.MutationResult
import app.parutracker.core.network.ServerClientFactory
import app.parutracker.core.network.model.DeletionScope
import app.parutracker.core.network.model.ExportDataset
import app.parutracker.core.network.model.ExportFormat
import app.parutracker.data.auth.ActiveServerSession
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.data.auth.ScopedSessionStatus
import app.parutracker.data.auth.ScopedSessionStatusStore
import app.parutracker.data.auth.ScopedTokenStore
import app.parutracker.data.auth.SessionLifecycleManager
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ControlRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var database: ParuTrackerDatabase
    private lateinit var sessions: FakeSessions
    private lateinit var tokens: FakeTokens
    private lateinit var lifecycle: SessionLifecycleManager
    private lateinit var repository: ControlRepository

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            ParuTrackerDatabase::class.java,
        ).allowMainThreadQueries().build()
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
        tokens = FakeTokens().apply { put(SCOPE, "control-token") }
        lifecycle = SessionLifecycleManager(
            tokenStore = tokens,
            sessionStore = sessions,
            statusStore = FakeStatusStore(),
            database = database,
            hooks = emptySet(),
        )
        repository = ControlRepository(
            sessions,
            tokens,
            ServerClientFactory(),
            database,
            lifecycle,
        )
    }

    @After
    fun tearDown() {
        database.close()
        server.shutdown()
    }

    @Test
    fun unauthorizedControlFailurePreservesProblemAndMarksSession() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setHeader("Content-Type", "application/problem+json")
                .setBody(PROBLEM_JSON),
        )

        val result = repository.previewDeletion(DeletionScope.AllLocationData)

        assertTrue(result is MutationResult.Failure)
        val failure = (result as MutationResult.Failure).failure as ApiFailure.Http
        assertEquals(401, failure.status)
        assertEquals("invalid_token", failure.problem?.code)
        assertTrue(sessions.authenticationFailed)
        assertEquals("Bearer control-token", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun deletionExecutionUsesDeleteBodyAndClearsOnlyActiveServerCache() = runBlocking {
        database.responseCacheDao().upsert(
            ResponseCacheEntity(SCOPE, "timeline:a", "\"a\"", "{}", 1),
        )
        database.responseCacheDao().upsert(
            ResponseCacheEntity("scope-b", "timeline:b", "\"b\"", "{}", 1),
        )
        server.enqueue(MockResponse().setResponseCode(202).setBody(DELETION_JOB_JSON))

        val result = repository.executeDeletion(
            previewToken = "preview_token_12345678901234567890",
            scope = DeletionScope.AllLocationData,
            idempotencyKey = "deletion-key-123456",
        )

        assertTrue(result is MutationResult.Success)
        assertNull(database.responseCacheDao().get(SCOPE, "timeline:a"))
        assertEquals(
            "{}",
            database.responseCacheDao().get("scope-b", "timeline:b")?.payloadJson,
        )
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/me/location-data", request.path)
        assertEquals("deletion-key-123456", request.getHeader("Idempotency-Key"))
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"confirmation\":\"DELETE\""))
        assertTrue(body.contains("\"scope\":\"all_location_data\""))
    }

    @Test
    fun rangedExportDownloadReturnsOwnedStreamingBody() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Type", "application/octet-stream")
                .setHeader("Content-Range", "bytes 0-2/10")
                .setHeader("Digest", "sha-256=:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=:")
                .setBody("abc"),
        )

        val result = repository.downloadExport(EXPORT_ID, "bytes=0-2")

        assertTrue(result is MutationResult.Success)
        val download = (result as MutationResult.Success).value
        download.use {
            assertEquals(206, it.status)
            assertEquals("abc", it.body.string())
        }
        val request = server.takeRequest()
        assertEquals("bytes=0-2", request.getHeader("Range"))
        assertEquals("Bearer control-token", request.getHeader("Authorization"))
    }

    @Test
    fun exportRequestPollsUntilArtifactIsDownloadReady() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).setBody(exportJobJson("queued", 0)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(exportJobJson("running", 60)))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                exportJobJson("completed", 100, includeArtifact = true),
            ),
        )
        val coordinator = coordinator()

        val state = coordinator.requestExport(
            ExportRequest(
                format = ExportFormat.GEOJSON,
                datasets = setOf(ExportDataset.RAW_SAMPLES),
            ),
        )

        assertTrue(state is ExportOperationState.DownloadReady)
        val ready = state as ExportOperationState.DownloadReady
        assertEquals("paru-export.geojson", ready.artifact.filename)
        assertEquals(100, ready.job.progressPercent)
        assertEquals("/api/v1/exports", server.takeRequest().path)
        assertEquals("/api/v1/exports/$EXPORT_ID", server.takeRequest().path)
        assertEquals("/api/v1/exports/$EXPORT_ID", server.takeRequest().path)
    }

    @Test
    fun exportCancellationDoesNotWaitBehindStatusPolling() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).setBody(exportJobJson("queued", 0)))
        server.enqueue(MockResponse().setResponseCode(204))
        val coordinator = DataControlCoordinator(
            repository = repository,
            sessionLifecycle = lifecycle,
            clock = FIXED_CLOCK,
            pollIntervalMillis = 60_000,
        )
        val polling = launch {
            coordinator.requestExport(
                ExportRequest(
                    format = ExportFormat.GEOJSON,
                    datasets = setOf(ExportDataset.RAW_SAMPLES),
                ),
            )
        }
        coordinator.exportState.first { it is ExportOperationState.Processing }

        val state = withTimeout(1_000) { coordinator.cancelExport() }

        assertTrue(state is ExportOperationState.Canceled)
        polling.cancelAndJoin()
        assertEquals("POST", server.takeRequest().method)
        assertEquals("DELETE", server.takeRequest().method)
    }

    @Test
    fun exportCanBeCanceledBeforeCreationReturnsAJobId() = runBlocking {
        server.enqueue(
            MockResponse()
                .setSocketPolicy(SocketPolicy.NO_RESPONSE),
        )
        val coordinator = coordinator()
        val creating = launch {
            coordinator.requestExport(
                ExportRequest(
                    format = ExportFormat.GEOJSON,
                    datasets = setOf(ExportDataset.RAW_SAMPLES),
                ),
            )
        }
        coordinator.exportState.first { it is ExportOperationState.Requesting }
        assertEquals("POST", server.takeRequest(5, TimeUnit.SECONDS)?.method)

        val state = withTimeout(1_000) { coordinator.cancelExport() }

        assertTrue(state is ExportOperationState.Canceled)
        assertNull((state as ExportOperationState.Canceled).job)
        creating.cancelAndJoin()
    }

    @Test
    fun deletionRequiresExactConfirmationThenReportsRebuildProgress() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(DELETION_PREVIEW_JSON))
        val coordinator = coordinator()
        val preview = coordinator.previewDeletion(DeletionScope.AllLocationData)
        assertTrue(preview is DeletionOperationState.AwaitingConfirmation)
        assertEquals(1, server.requestCount)

        val rejected = coordinator.confirmDeletion("delete")
        assertTrue(rejected is DeletionOperationState.AwaitingConfirmation)
        assertTrue((rejected as DeletionOperationState.AwaitingConfirmation).confirmationRejected)
        assertEquals(1, server.requestCount)

        server.enqueue(MockResponse().setResponseCode(202).setBody(DELETION_JOB_JSON))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                deletionJobJson("rebuilding", 75, completed = false),
            ),
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                deletionJobJson("completed", 100, completed = true),
            ),
        )

        val completed = coordinator.confirmDeletion("DELETE")

        assertTrue(completed is DeletionOperationState.Completed)
        assertEquals(100, (completed as DeletionOperationState.Completed).job.progressPercent)
        assertEquals(
            "/api/v1/me/location-data/deletion-preview",
            server.takeRequest().path,
        )
        val execute = server.takeRequest()
        assertEquals("DELETE", execute.method)
        assertTrue(execute.body.readUtf8().contains("\"confirmation\":\"DELETE\""))
    }

    @Test
    fun revokingCurrentDeviceClearsCredentialSessionAndScopedCache() = runBlocking {
        database.responseCacheDao().upsert(
            ResponseCacheEntity(SCOPE, "timeline:a", "\"a\"", "{}", 1),
        )
        server.enqueue(MockResponse().setResponseCode(204))

        val result = repository.revokeDevice(DEVICE_ID, "revoke-device-1234")

        assertTrue(result is MutationResult.Success)
        assertNull(tokens.get(SCOPE))
        assertNull(sessions.current())
        assertNull(database.responseCacheDao().get(SCOPE, "timeline:a"))
    }

    private fun coordinator() = DataControlCoordinator(
        repository = repository,
        sessionLifecycle = lifecycle,
        clock = FIXED_CLOCK,
        pollIntervalMillis = 0,
    )

    private fun exportJobJson(
        status: String,
        progress: Int,
        includeArtifact: Boolean = false,
    ): String {
        val artifact = if (includeArtifact) {
            """
            {
              "download_path":"/api/v1/exports/$EXPORT_ID/download",
              "content_type":"application/geo+json",
              "filename":"paru-export.geojson",
              "size_bytes":3,
              "sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
              "expires_at":"2026-07-22T12:00:00Z"
            }
            """.trimIndent()
        } else {
            "null"
        }
        return """
            {
              "id":"$EXPORT_ID",
              "status":"$status",
              "format":"geojson",
              "datasets":["raw_samples"],
              "progress_percent":$progress,
              "created_at":"2026-07-21T12:00:00Z",
              "updated_at":"2026-07-21T12:00:00Z",
              "artifact":$artifact,
              "error":null
            }
        """.trimIndent()
    }

    private fun deletionJobJson(status: String, progress: Int, completed: Boolean): String =
        """
            {
              "id":"018f5f8c-7f3b-7d1a-9a31-2b9979af1270",
              "scope":{"scope":"all_location_data"},
              "status":"$status",
              "progress_percent":$progress,
              "deleted_counts":{
                "raw_samples":42,
                "tracks":3,
                "track_segments":4,
                "visits":2,
                "places":1,
                "activity_corrections":1
              },
              "created_at":"2026-07-21T12:00:00Z",
              "updated_at":"2026-07-21T12:01:00Z",
              "completed_at":${if (completed) "\"2026-07-21T12:01:00Z\"" else "null"},
              "error":null
            }
        """.trimIndent()

    private class FakeSessions(
        private var session: ActiveServerSession?,
    ) : ActiveSessionStore {
        var authenticationFailed = false
            private set
        override fun current() = session
        override fun clientInstanceId() = CLIENT_ID
        override fun activate(session: ActiveServerSession) {
            this.session = session
            authenticationFailed = false
        }
        override fun markAuthFailed(serverScope: String) {
            if (session?.serverScope == serverScope) {
                authenticationFailed = true
                session = session?.copy(authFailed = true)
            }
        }
        override fun clear() {
            session = null
        }
    }

    private class FakeTokens : ScopedTokenStore {
        private val values = mutableMapOf<String, String>()
        override fun put(serverScope: String, token: String) {
            values[serverScope] = token
        }
        override fun get(serverScope: String) = values[serverScope]
        override fun remove(serverScope: String) {
            values.remove(serverScope)
        }
    }

    private class FakeStatusStore : ScopedSessionStatusStore {
        override fun get(serverScope: String) = ScopedSessionStatus()
        override fun recordServerInfo(
            serverScope: String,
            version: String,
            mapStyleUrl: String?,
            geocoderAttribution: String?,
        ) = Unit
        override fun recordServerVersion(serverScope: String, version: String) = Unit
        override fun recordSuccessfulSync(serverScope: String, completedAt: Instant) = Unit
        override fun remove(serverScope: String) = Unit
    }

    private companion object {
        const val SCOPE = "scope-a"
        const val USER_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1202"
        const val DEVICE_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1203"
        const val CLIENT_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1201"
        const val EXPORT_ID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1260"
        val FIXED_CLOCK: Clock = Clock.fixed(
            Instant.parse("2026-07-21T12:00:00Z"),
            ZoneOffset.UTC,
        )
        val PROBLEM_JSON = """
            {
              "type":"/problems/invalid_token",
              "title":"Unauthorized",
              "status":401,
              "detail":"The token is invalid.",
              "code":"invalid_token",
              "request_id":"018f5f8c-7f3b-7d1a-9a31-2b9979af1299"
            }
        """.trimIndent()
        val DELETION_JOB_JSON = """
            {
              "id":"018f5f8c-7f3b-7d1a-9a31-2b9979af1270",
              "scope":{"scope":"all_location_data"},
              "status":"queued",
              "progress_percent":0,
              "deleted_counts":{
                "raw_samples":0,
                "tracks":0,
                "track_segments":0,
                "visits":0,
                "places":0,
                "activity_corrections":0
              },
              "created_at":"2026-07-21T12:00:00Z",
              "updated_at":"2026-07-21T12:00:00Z",
              "completed_at":null,
              "error":null
            }
        """.trimIndent()
        val DELETION_PREVIEW_JSON = """
            {
              "preview_token":"preview_token_123456789012345678901234567890",
              "scope":{"scope":"all_location_data"},
              "counts":{
                "raw_samples":42,
                "tracks":3,
                "track_segments":4,
                "visits":2,
                "places":1,
                "activity_corrections":1
              },
              "rebuild_required":true,
              "expires_at":"2026-07-21T12:10:00Z",
              "warnings":["Affected tracks will be rebuilt."]
            }
        """.trimIndent()
    }
}
