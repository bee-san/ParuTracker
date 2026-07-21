package app.parutracker.feature.diagnostics

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.parutracker.service.LastLocationFix
import app.parutracker.service.TrackingServiceStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

enum class ForegroundLocationAccess {
    PRECISE,
    APPROXIMATE,
    DENIED,
}

enum class PermissionAccess {
    ALLOWED,
    DENIED,
    NOT_REQUIRED,
}

enum class NotificationAccess {
    ALLOWED,
    RUNTIME_PERMISSION_DENIED,
    DISABLED,
}

enum class BatteryOptimizationState {
    OPTIMIZED,
    EXEMPT,
    UNKNOWN,
}

enum class ProviderState {
    CHECKING,
    AVAILABLE,
    DISABLED,
    PERMISSION_MISSING,
    ERROR,
}

enum class SyncState {
    IDLE,
    QUEUED,
    RUNNING,
    FAILED,
}

enum class ServerReachability {
    NOT_CONFIGURED,
    CHECKING,
    REACHABLE,
    UNREACHABLE,
    REJECTED,
    INCOMPATIBLE,
}

data class PermissionDiagnostics(
    val foregroundLocation: ForegroundLocationAccess,
    val backgroundLocation: PermissionAccess,
    val notifications: NotificationAccess,
    val activityRecognition: PermissionAccess,
)

data class DiagnosticsState(
    val permissions: PermissionDiagnostics,
    val batteryOptimization: BatteryOptimizationState,
    val providerName: String,
    val providerState: ProviderState = ProviderState.CHECKING,
    val serviceStatus: TrackingServiceStatus = TrackingServiceStatus.PAUSED,
    val lastFix: LastLocationFix? = null,
    val pendingQueue: Int? = null,
    val syncState: SyncState = SyncState.IDLE,
    val lastSuccessfulSync: Instant? = null,
    val serverUrl: String? = null,
    val serverReachability: ServerReachability = ServerReachability.NOT_CONFIGURED,
    val appVersion: String,
    val flavor: String,
    val serverVersion: String? = null,
)

@Singleton
class DiagnosticsSnapshotReader @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun permissions(): PermissionDiagnostics = permissionDiagnostics(
        sdkInt = Build.VERSION.SDK_INT,
        fineLocationGranted = granted(Manifest.permission.ACCESS_FINE_LOCATION),
        coarseLocationGranted = granted(Manifest.permission.ACCESS_COARSE_LOCATION),
        backgroundLocationGranted = granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
        notificationPermissionGranted = Build.VERSION.SDK_INT < 33 ||
            granted(Manifest.permission.POST_NOTIFICATIONS),
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled(),
        activityRecognitionGranted = Build.VERSION.SDK_INT < 29 ||
            granted(Manifest.permission.ACTIVITY_RECOGNITION),
    )

    fun batteryOptimization(): BatteryOptimizationState {
        val manager = context.getSystemService(PowerManager::class.java)
            ?: return BatteryOptimizationState.UNKNOWN
        return if (manager.isIgnoringBatteryOptimizations(context.packageName)) {
            BatteryOptimizationState.EXEMPT
        } else {
            BatteryOptimizationState.OPTIMIZED
        }
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

internal fun permissionDiagnostics(
    sdkInt: Int,
    fineLocationGranted: Boolean,
    coarseLocationGranted: Boolean,
    backgroundLocationGranted: Boolean,
    notificationPermissionGranted: Boolean,
    notificationsEnabled: Boolean,
    activityRecognitionGranted: Boolean,
): PermissionDiagnostics = PermissionDiagnostics(
    foregroundLocation = when {
        fineLocationGranted -> ForegroundLocationAccess.PRECISE
        coarseLocationGranted -> ForegroundLocationAccess.APPROXIMATE
        else -> ForegroundLocationAccess.DENIED
    },
    backgroundLocation = when {
        sdkInt < 29 -> PermissionAccess.NOT_REQUIRED
        backgroundLocationGranted -> PermissionAccess.ALLOWED
        else -> PermissionAccess.DENIED
    },
    notifications = when {
        sdkInt >= 33 && !notificationPermissionGranted ->
            NotificationAccess.RUNTIME_PERMISSION_DENIED
        !notificationsEnabled -> NotificationAccess.DISABLED
        else -> NotificationAccess.ALLOWED
    },
    activityRecognition = when {
        sdkInt < 29 -> PermissionAccess.NOT_REQUIRED
        activityRecognitionGranted -> PermissionAccess.ALLOWED
        else -> PermissionAccess.DENIED
    },
)
