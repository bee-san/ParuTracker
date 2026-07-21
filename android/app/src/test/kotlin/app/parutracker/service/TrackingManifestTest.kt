package app.parutracker.service

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import app.parutracker.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TrackingManifestTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val packageManager = context.packageManager

    @Test
    fun serviceIsPrivateAndDeclaresLocationForegroundType() {
        val info = packageManager.getServiceInfo(
            ComponentName(context, TrackingService::class.java),
            PackageManager.GET_META_DATA,
        )

        assertFalse(info.exported)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            info.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
        )
        assertTrue(info.flags and ServiceInfo.FLAG_STOP_WITH_TASK == 0)
    }

    @Test
    fun recoveryReceiverAndBootPermissionAreDeclared() {
        val receiver = packageManager.getReceiverInfo(
            ComponentName(context, TrackingRecoveryReceiver::class.java),
            PackageManager.GET_META_DATA,
        )
        val permissions = packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        ).requestedPermissions.orEmpty().toSet()
        val bootReceivers = packageManager.queryBroadcastReceivers(
            Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(context.packageName),
            0,
        )

        assertFalse(receiver.exported)
        assertTrue(receiver.enabled)
        assertTrue(Manifest.permission.RECEIVE_BOOT_COMPLETED in permissions)
        assertTrue(
            bootReceivers.any {
                it.activityInfo.name == TrackingRecoveryReceiver::class.java.name
            },
        )
    }

    @Test
    fun activityRecognitionPermissionExistsOnlyInGmsFlavor() {
        val permissions = packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        ).requestedPermissions.orEmpty().toSet()

        assertEquals(
            BuildConfig.FLAVOR == "gms",
            Manifest.permission.ACTIVITY_RECOGNITION in permissions,
        )
    }

    @Test
    fun manifestAllowsExplicitlyConsentedDynamicCleartextServers() {
        val applicationInfo = packageManager.getApplicationInfo(
            context.packageName,
            PackageManager.GET_META_DATA,
        )

        assertTrue(
            applicationInfo.flags and
                android.content.pm.ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC != 0,
        )
    }
}
