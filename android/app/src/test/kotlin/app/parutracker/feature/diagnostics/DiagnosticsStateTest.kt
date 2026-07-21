package app.parutracker.feature.diagnostics

import androidx.work.WorkInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticsStateTest {
    @Test
    fun permissionSnapshotDistinguishesPreciseApproximateAndNotificationStates() {
        val precise = permissionDiagnostics(
            sdkInt = 36,
            fineLocationGranted = true,
            coarseLocationGranted = true,
            backgroundLocationGranted = true,
            notificationPermissionGranted = true,
            notificationsEnabled = true,
            activityRecognitionGranted = true,
        )
        val approximate = permissionDiagnostics(
            sdkInt = 36,
            fineLocationGranted = false,
            coarseLocationGranted = true,
            backgroundLocationGranted = false,
            notificationPermissionGranted = false,
            notificationsEnabled = true,
            activityRecognitionGranted = false,
        )
        val notificationsDisabled = permissionDiagnostics(
            sdkInt = 32,
            fineLocationGranted = false,
            coarseLocationGranted = false,
            backgroundLocationGranted = false,
            notificationPermissionGranted = true,
            notificationsEnabled = false,
            activityRecognitionGranted = false,
        )

        assertEquals(ForegroundLocationAccess.PRECISE, precise.foregroundLocation)
        assertEquals(PermissionAccess.ALLOWED, precise.backgroundLocation)
        assertEquals(ForegroundLocationAccess.APPROXIMATE, approximate.foregroundLocation)
        assertEquals(PermissionAccess.DENIED, approximate.backgroundLocation)
        assertEquals(
            NotificationAccess.RUNTIME_PERMISSION_DENIED,
            approximate.notifications,
        )
        assertEquals(NotificationAccess.DISABLED, notificationsDisabled.notifications)
    }

    @Test
    fun preAndroidTenDoesNotRequireBackgroundOrActivityPermissions() {
        val permissions = permissionDiagnostics(
            sdkInt = 28,
            fineLocationGranted = false,
            coarseLocationGranted = false,
            backgroundLocationGranted = false,
            notificationPermissionGranted = true,
            notificationsEnabled = true,
            activityRecognitionGranted = false,
        )

        assertEquals(PermissionAccess.NOT_REQUIRED, permissions.backgroundLocation)
        assertEquals(PermissionAccess.NOT_REQUIRED, permissions.activityRecognition)
    }

    @Test
    fun syncStatePrioritizesRunningQueuedAndPendingFailure() {
        assertEquals(
            SyncState.RUNNING,
            listOf(WorkInfo.State.FAILED, WorkInfo.State.RUNNING).toSyncState(3),
        )
        assertEquals(
            SyncState.QUEUED,
            listOf(WorkInfo.State.ENQUEUED).toSyncState(3),
        )
        assertEquals(
            SyncState.FAILED,
            listOf(WorkInfo.State.FAILED).toSyncState(3),
        )
        assertEquals(
            SyncState.IDLE,
            listOf(WorkInfo.State.FAILED).toSyncState(0),
        )
    }
}
