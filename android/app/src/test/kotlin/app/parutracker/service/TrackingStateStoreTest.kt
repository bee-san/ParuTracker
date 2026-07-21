package app.parutracker.service

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrackingStateStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private lateinit var scope: CoroutineScope
    private lateinit var store: TrackingStateStore
    private val now = Instant.parse("2026-07-21T12:00:00Z")

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val file = File(temporaryFolder.root, "tracking.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
        store = TrackingStateStore(
            dataStore = dataStore,
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun persistsOptInProfileStatusFixAndError() = runBlocking {
        store.enableTracking()
        store.selectProfile(SamplingProfile.HIGH_DETAIL)
        store.recordFix(
            LastLocationFix(
                capturedAt = now.minusSeconds(5),
                accuracyMetres = 7.5f,
                provider = "gps",
            ),
        )
        store.recordError(
            code = "location_provider_disabled",
            message = "Location services are turned off.",
            status = TrackingServiceStatus.WAITING_FOR_PROVIDER,
        )

        val state = store.state.first()

        assertTrue(state.trackingEnabled)
        assertEquals(SamplingProfile.HIGH_DETAIL, state.selectedProfile)
        assertEquals(now.plusSeconds(30 * 60), state.highDetailUntil)
        assertEquals(TrackingServiceStatus.WAITING_FOR_PROVIDER, state.serviceStatus)
        assertEquals(7.5f, requireNotNull(state.lastFix).accuracyMetres)
        assertEquals("location_provider_disabled", requireNotNull(state.lastError).code)
        assertNotNull(state.updatedAt)
    }

    @Test
    fun pauseDurablyClearsOptInWithoutDiscardingDiagnostics() = runBlocking {
        store.enableTracking()
        store.recordError("capture_pipeline_failed", "IOException")
        store.pauseTracking()

        val state = store.state.first()

        assertFalse(state.trackingEnabled)
        assertEquals(TrackingServiceStatus.PAUSED, state.serviceStatus)
        assertEquals("capture_pipeline_failed", state.lastError?.code)
        assertFalse(store.trackingEnabled.first())
    }
}
