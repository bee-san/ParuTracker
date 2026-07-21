package app.parutracker.service

import android.app.Application
import android.app.Notification
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TrackingNotificationTest {
    @Test
    fun foregroundNotificationShowsQueueSyncAndOpenPauseActions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notification = TrackingNotifications.service(
            context,
            TrackingNotificationState(
                tracking = PersistentTrackingState(
                    trackingEnabled = true,
                    serviceStatus = TrackingServiceStatus.RECORDING,
                    lastFix = LastLocationFix(
                        Instant.parse("2026-07-21T12:00:00Z"),
                        5f,
                        "gps",
                    ),
                ),
                pendingCount = 7,
                syncState = SyncNotificationState.RUNNING,
            ),
        )

        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        val text = requireNotNull(
            notification.extras.getCharSequence(Notification.EXTRA_TEXT),
        )
        assertTrue(text.contains("7 queued"))
        assertTrue(
            text.contains("sync running"),
        )
        assertEquals(listOf("Open", "Pause"), notification.actions.map { it.title.toString() })
        assertEquals(
            TrackingService.ACTION_PAUSE,
            shadowOf(notification.actions[1].actionIntent).savedIntent.action,
        )
    }
}
