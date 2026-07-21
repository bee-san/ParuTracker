package app.parutracker.onboarding

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import app.parutracker.core.model.LocationGrant
import app.parutracker.core.model.PermissionGrant
import app.parutracker.core.model.PermissionSnapshot

fun readPermissionSnapshot(
    context: Context,
    activityRecognitionAvailable: Boolean,
    history: PermissionRequestHistory = PermissionRequestHistory(context),
): PermissionSnapshot {
    fun granted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            permission,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun deniedState(permission: String): PermissionGrant = when {
        !history.wasRequested(permission) -> PermissionGrant.NOT_REQUESTED
        context is Activity &&
            ActivityCompat.shouldShowRequestPermissionRationale(context, permission) ->
            PermissionGrant.DENIED
        else -> PermissionGrant.BLOCKED
    }

    val location = when {
        granted(Manifest.permission.ACCESS_FINE_LOCATION) -> LocationGrant.PRECISE
        granted(Manifest.permission.ACCESS_COARSE_LOCATION) -> LocationGrant.APPROXIMATE
        !history.wasRequested(Manifest.permission.ACCESS_FINE_LOCATION) &&
            !history.wasRequested(Manifest.permission.ACCESS_COARSE_LOCATION) ->
            LocationGrant.NOT_REQUESTED
        context is Activity && (
            ActivityCompat.shouldShowRequestPermissionRationale(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) ||
                ActivityCompat.shouldShowRequestPermissionRationale(
                    context,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
            ) -> LocationGrant.DENIED
        else -> LocationGrant.BLOCKED
    }
    val notifications = if (
        Build.VERSION.SDK_INT < 33 ||
        granted(Manifest.permission.POST_NOTIFICATIONS)
    ) {
        PermissionGrant.GRANTED
    } else {
        deniedState(Manifest.permission.POST_NOTIFICATIONS)
    }
    val activity = if (
        !activityRecognitionAvailable ||
        Build.VERSION.SDK_INT < 29 ||
        granted(Manifest.permission.ACTIVITY_RECOGNITION)
    ) {
        PermissionGrant.GRANTED
    } else {
        deniedState(Manifest.permission.ACTIVITY_RECOGNITION)
    }
    val background = if (
        Build.VERSION.SDK_INT < 29 ||
        granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    ) {
        PermissionGrant.GRANTED
    } else {
        deniedState(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }
    return PermissionSnapshot(
        sdkInt = Build.VERSION.SDK_INT,
        foregroundLocation = location,
        notifications = notifications,
        activityRecognition = activity,
        backgroundLocation = background,
    )
}

@SuppressLint("ApplySharedPref", "UseKtx")
class PermissionRequestHistory(context: Context) {
    private val preferences = context.getSharedPreferences(
        "permission_request_history",
        Context.MODE_PRIVATE,
    )

    fun markRequested(vararg permissions: String) {
        val editor = preferences.edit()
        permissions.forEach { editor.putBoolean(it, true) }
        check(editor.commit()) { "Unable to persist permission request history" }
    }

    fun wasRequested(permission: String): Boolean =
        preferences.getBoolean(permission, false)
}
