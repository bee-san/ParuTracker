package app.parutracker.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import app.parutracker.MainActivity
import app.parutracker.R
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class SyncNotificationState(val label: String) {
    IDLE("sync idle"),
    QUEUED("sync queued"),
    RUNNING("sync running"),
    FAILED("sync needs attention"),
}

data class TrackingNotificationState(
    val tracking: PersistentTrackingState,
    val pendingCount: Int,
    val syncState: SyncNotificationState,
)

object TrackingNotifications {
    const val SERVICE_NOTIFICATION_ID = 1001
    private const val RESUME_NOTIFICATION_ID = 1002
    private const val SERVICE_CHANNEL_ID = "tracking"
    private const val ALERT_CHANNEL_ID = "tracking_alerts"

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                SERVICE_CHANNEL_ID,
                "Location recording",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Shows location recording and offline queue status"
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                ALERT_CHANNEL_ID,
                "Tracking recovery",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Shows when tracking needs to be resumed"
            },
        )
    }

    fun service(context: Context, state: TrackingNotificationState): Notification {
        val openIntent = openPendingIntent(context)
        val pauseIntent = PendingIntent.getService(
            context,
            101,
            Intent(context, TrackingService::class.java).setAction(TrackingService.ACTION_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, SERVICE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_location)
            .setContentTitle("ParuTracker is recording")
            .setContentText(serviceText(state))
            .setContentIntent(openIntent)
            .addAction(R.drawable.ic_stat_location, "Open", openIntent)
            .addAction(R.drawable.ic_stat_location, "Pause", pauseIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
    }

    fun starting(context: Context): Notification = service(
        context,
        TrackingNotificationState(
            tracking = PersistentTrackingState(
                trackingEnabled = true,
                serviceStatus = TrackingServiceStatus.STARTING,
            ),
            pendingCount = 0,
            syncState = SyncNotificationState.IDLE,
        ),
    )

    fun showResume(
        context: Context,
        message: String,
        canResumeDirectly: Boolean,
    ) {
        createChannels(context)
        val openIntent = openPendingIntent(context)
        val builder = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_location)
            .setContentTitle("Tracking needs to resume")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(openIntent)
            .addAction(R.drawable.ic_stat_location, "Open", openIntent)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        if (canResumeDirectly) {
            val resumeIntent = PendingIntent.getService(
                context,
                102,
                Intent(context, TrackingService::class.java)
                    .setAction(TrackingService.ACTION_RECOVER),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(R.drawable.ic_stat_location, "Resume", resumeIntent)
        }
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                .notify(RESUME_NOTIFICATION_ID, builder.build())
        }
    }

    fun cancelResume(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(RESUME_NOTIFICATION_ID)
    }

    private fun serviceText(state: TrackingNotificationState): String {
        val status = when (state.tracking.serviceStatus) {
            TrackingServiceStatus.PAUSED -> "Paused"
            TrackingServiceStatus.STARTING -> "Starting"
            TrackingServiceStatus.RECORDING -> state.tracking.lastFix?.let { fix ->
                val time = FIX_TIME_FORMATTER
                    .withZone(ZoneId.systemDefault())
                    .format(fix.capturedAt)
                "Last fix $time"
            } ?: "Recording"
            TrackingServiceStatus.WAITING_FOR_PROVIDER -> "Waiting for location"
            TrackingServiceStatus.BLOCKED_PERMISSION -> "Location permission needed"
            TrackingServiceStatus.ERROR -> "Capture needs attention"
        }
        return "$status | ${state.pendingCount.coerceAtLeast(0)} queued | ${state.syncState.label}"
    }

    private fun openPendingIntent(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        100,
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private val FIX_TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm")
}
