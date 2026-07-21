package app.parutracker.service

import android.Manifest
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class RecoveryPrerequisites(
    val optedIn: Boolean,
    val sdkInt: Int,
    val foregroundLocationGranted: Boolean,
    val backgroundLocationGranted: Boolean,
    val notificationsGranted: Boolean,
    val backgroundRestricted: Boolean,
)

enum class RecoveryBlockReason {
    NOT_OPTED_IN,
    LOCATION_PERMISSION,
    BACKGROUND_LOCATION_PERMISSION,
    NOTIFICATION_PERMISSION,
    BACKGROUND_RESTRICTED,
}

sealed interface RecoveryDecision {
    data object AutoStart : RecoveryDecision
    data class NeedsUser(val reason: RecoveryBlockReason) : RecoveryDecision
    data object Ignore : RecoveryDecision
}

object TrackingRecoveryPolicy {
    fun evaluate(prerequisites: RecoveryPrerequisites): RecoveryDecision {
        if (!prerequisites.optedIn) return RecoveryDecision.Ignore
        if (!prerequisites.foregroundLocationGranted) {
            return RecoveryDecision.NeedsUser(RecoveryBlockReason.LOCATION_PERMISSION)
        }
        if (prerequisites.sdkInt >= Build.VERSION_CODES.Q &&
            !prerequisites.backgroundLocationGranted
        ) {
            return RecoveryDecision.NeedsUser(
                RecoveryBlockReason.BACKGROUND_LOCATION_PERMISSION,
            )
        }
        if (prerequisites.sdkInt >= Build.VERSION_CODES.TIRAMISU &&
            !prerequisites.notificationsGranted
        ) {
            return RecoveryDecision.NeedsUser(RecoveryBlockReason.NOTIFICATION_PERMISSION)
        }
        if (prerequisites.backgroundRestricted) {
            return RecoveryDecision.NeedsUser(RecoveryBlockReason.BACKGROUND_RESTRICTED)
        }
        return RecoveryDecision.AutoStart
    }

    fun read(context: Context, optedIn: Boolean): RecoveryPrerequisites =
        RecoveryPrerequisites(
            optedIn = optedIn,
            sdkInt = Build.VERSION.SDK_INT,
            foregroundLocationGranted = hasPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) || hasPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION),
            backgroundLocationGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                hasPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION),
            notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                hasPermission(context, Manifest.permission.POST_NOTIFICATIONS),
            backgroundRestricted = context.getSystemService(ActivityManager::class.java)
                .isBackgroundRestricted,
        )

    private fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
}

class TrackingRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action !in RECOVERY_ACTIONS) return
        val pendingResult = goAsync()
        RecoveryScope.launch {
            try {
                val stateStore = TrackingStateStore.create(context)
                val state = stateStore.state.first()
                when (
                    val decision = TrackingRecoveryPolicy.evaluate(
                        TrackingRecoveryPolicy.read(context, state.trackingEnabled),
                    )
                ) {
                    RecoveryDecision.AutoStart -> {
                        runCatching { TrackingService.recover(context) }
                            .onFailure { error ->
                                stateStore.recordError(
                                    code = "automatic_recovery_failed",
                                    message = error.javaClass.simpleName,
                                )
                                TrackingNotifications.showResume(
                                    context,
                                    "Open ParuTracker to resume location recording.",
                                    canResumeDirectly = true,
                                )
                            }
                    }
                    RecoveryDecision.Ignore -> Unit
                    is RecoveryDecision.NeedsUser -> {
                        val status = if (
                            decision.reason == RecoveryBlockReason.LOCATION_PERMISSION ||
                            decision.reason ==
                            RecoveryBlockReason.BACKGROUND_LOCATION_PERMISSION
                        ) {
                            TrackingServiceStatus.BLOCKED_PERMISSION
                        } else {
                            TrackingServiceStatus.ERROR
                        }
                        stateStore.recordError(
                            code = decision.reason.errorCode,
                            message = decision.reason.message,
                            status = status,
                        )
                        TrackingNotifications.showResume(
                            context,
                            decision.reason.message,
                            canResumeDirectly = false,
                        )
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
            } finally {
                pendingResult.finish()
            }
        }
    }

    private val RecoveryBlockReason.errorCode: String
        get() = when (this) {
            RecoveryBlockReason.NOT_OPTED_IN -> "tracking_not_enabled"
            RecoveryBlockReason.LOCATION_PERMISSION -> "location_permission_missing"
            RecoveryBlockReason.BACKGROUND_LOCATION_PERMISSION ->
                "background_location_permission_missing"
            RecoveryBlockReason.NOTIFICATION_PERMISSION -> "notification_permission_missing"
            RecoveryBlockReason.BACKGROUND_RESTRICTED -> "background_start_restricted"
        }

    private val RecoveryBlockReason.message: String
        get() = when (this) {
            RecoveryBlockReason.NOT_OPTED_IN -> "Tracking is paused."
            RecoveryBlockReason.LOCATION_PERMISSION ->
                "Open ParuTracker and restore location permission to resume recording."
            RecoveryBlockReason.BACKGROUND_LOCATION_PERMISSION ->
                "Open ParuTracker and allow background location to resume after restart."
            RecoveryBlockReason.NOTIFICATION_PERMISSION ->
                "Open ParuTracker and allow notifications to resume visible recording."
            RecoveryBlockReason.BACKGROUND_RESTRICTED ->
                "Android blocked automatic recovery. Open ParuTracker to resume recording."
        }

    private companion object {
        val RECOVERY_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
        val RecoveryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
