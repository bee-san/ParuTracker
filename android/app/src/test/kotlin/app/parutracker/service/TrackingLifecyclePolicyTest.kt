package app.parutracker.service

import android.os.Build
import app.parutracker.location.api.LocationAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackingLifecyclePolicyTest {
    @Test
    fun onlyExplicitStartCanCreateOptIn() {
        assertEquals(
            TrackingCommand.USER_START,
            TrackingCommand.fromAction(TrackingService.ACTION_START),
        )
        assertEquals(TrackingCommand.RECOVER, TrackingCommand.fromAction(null))
        assertEquals(
            TrackingCommand.RECOVER,
            TrackingCommand.fromAction(TrackingService.ACTION_RECOVER),
        )
        assertEquals(
            TrackingCommand.PAUSE,
            TrackingCommand.fromAction(TrackingService.ACTION_PAUSE),
        )
        assertEquals(TrackingCommand.INVALID, TrackingCommand.fromAction("unexpected"))
    }

    @Test
    fun recoveryIgnoresPausedStateAndAutoStartsOnlyWithRequiredGrants() {
        assertEquals(
            RecoveryDecision.Ignore,
            TrackingRecoveryPolicy.evaluate(prerequisites(optedIn = false)),
        )
        assertEquals(
            RecoveryDecision.AutoStart,
            TrackingRecoveryPolicy.evaluate(prerequisites()),
        )
    }

    @Test
    fun recoveryRequiresUserWhenBackgroundLocationOrNotificationIsMissing() {
        val background = TrackingRecoveryPolicy.evaluate(
            prerequisites(backgroundLocationGranted = false),
        )
        val notification = TrackingRecoveryPolicy.evaluate(
            prerequisites(notificationsGranted = false),
        )

        assertEquals(
            RecoveryBlockReason.BACKGROUND_LOCATION_PERMISSION,
            (background as RecoveryDecision.NeedsUser).reason,
        )
        assertEquals(
            RecoveryBlockReason.NOTIFICATION_PERMISSION,
            (notification as RecoveryDecision.NeedsUser).reason,
        )
    }

    @Test
    fun permissionLossStopsCaptureWhileProviderLossWaits() {
        assertEquals(
            CaptureAvailabilityAction.STOP_FOR_PERMISSION,
            CaptureAvailabilityPolicy.evaluate(LocationAvailability.PERMISSION_MISSING),
        )
        assertEquals(
            CaptureAvailabilityAction.WAIT_FOR_PROVIDER,
            CaptureAvailabilityPolicy.evaluate(LocationAvailability.PROVIDER_DISABLED),
        )
        assertEquals(
            CaptureAvailabilityAction.CAPTURE,
            CaptureAvailabilityPolicy.evaluate(LocationAvailability.AVAILABLE),
        )
    }

    @Test
    fun backgroundRestrictionRequiresVisibleResume() {
        val decision = TrackingRecoveryPolicy.evaluate(
            prerequisites(backgroundRestricted = true),
        )

        assertTrue(decision is RecoveryDecision.NeedsUser)
        assertEquals(
            RecoveryBlockReason.BACKGROUND_RESTRICTED,
            (decision as RecoveryDecision.NeedsUser).reason,
        )
    }

    private fun prerequisites(
        optedIn: Boolean = true,
        backgroundLocationGranted: Boolean = true,
        notificationsGranted: Boolean = true,
        backgroundRestricted: Boolean = false,
    ) = RecoveryPrerequisites(
        optedIn = optedIn,
        sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        foregroundLocationGranted = true,
        backgroundLocationGranted = backgroundLocationGranted,
        notificationsGranted = notificationsGranted,
        backgroundRestricted = backgroundRestricted,
    )
}
