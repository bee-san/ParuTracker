package app.parutracker.onboarding

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.FeatureInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.journeyapps.barcodescanner.CaptureActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OnboardingManifestTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val packageManager = context.packageManager

    @Test
    fun cameraScannerIsDeclaredWithoutRequiringCameraHardware() {
        val packageInfo = packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_CONFIGURATIONS,
        )
        val permissions = packageInfo.requestedPermissions.orEmpty().toSet()
        val cameraFeature = packageInfo.reqFeatures.orEmpty().first {
            it.name == PackageManager.FEATURE_CAMERA_ANY
        }

        assertTrue(Manifest.permission.CAMERA in permissions)
        assertFalse(cameraFeature.flags and FeatureInfo.FLAG_REQUIRED != 0)
        assertFalse(
            packageManager.getActivityInfo(
                ComponentName(context, CaptureActivity::class.java),
                PackageManager.GET_META_DATA,
            ).exported,
        )
    }
}
