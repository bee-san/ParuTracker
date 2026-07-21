package app.parutracker.data.auth

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SessionStatusStoreTest {
    private lateinit var context: Context
    private lateinit var store: PreferencesScopedSessionStatusStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("scoped_session_status", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        store = PreferencesScopedSessionStatusStore(context)
    }

    @Test
    fun serverConfigurationAndLastSyncSurviveStoreRecreation() {
        val syncTime = Instant.parse("2026-07-21T12:34:56Z")
        store.recordServerInfo(
            serverScope = SERVER_SCOPE,
            version = "1.2.3",
            mapStyleUrl = "https://tiles.example/style.json",
            geocoderAttribution = "Tiles by Example",
        )
        store.recordSuccessfulSync(SERVER_SCOPE, syncTime)

        val restored = PreferencesScopedSessionStatusStore(context).get(SERVER_SCOPE)

        assertEquals("1.2.3", restored.serverVersion)
        assertEquals("https://tiles.example/style.json", restored.mapStyleUrl)
        assertEquals("Tiles by Example", restored.geocoderAttribution)
        assertEquals(syncTime, restored.lastSuccessfulSync)
        val storedKeys = context.getSharedPreferences(
            "scoped_session_status",
            Context.MODE_PRIVATE,
        ).all.keys
        assertFalse(storedKeys.any { it.contains(SERVER_SCOPE) })
    }

    @Test
    fun reenrollmentClearsStaleOptionalServerConfiguration() {
        store.recordServerInfo(
            SERVER_SCOPE,
            "1.2.3",
            "https://tiles.example/style.json",
            "Tiles by Example",
        )

        store.recordServerInfo(SERVER_SCOPE, "1.2.4", null, null)

        val status = store.get(SERVER_SCOPE)
        assertEquals("1.2.4", status.serverVersion)
        assertNull(status.mapStyleUrl)
        assertNull(status.geocoderAttribution)
    }

    private companion object {
        const val SERVER_SCOPE = "https://paru.example"
    }
}
