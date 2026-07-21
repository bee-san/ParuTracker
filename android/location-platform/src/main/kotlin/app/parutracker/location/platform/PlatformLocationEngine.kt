package app.parutracker.location.platform

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.parutracker.location.api.ActivityEngine
import app.parutracker.location.api.ActivityObservation
import app.parutracker.location.api.LocationAvailability
import app.parutracker.location.api.LocationEngine
import app.parutracker.location.api.LocationEngineException
import app.parutracker.location.api.LocationObservation
import app.parutracker.location.api.LocationRequestPolicy
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow

class PlatformLocationEngine(context: Context) : LocationEngine {
    private val context = context.applicationContext
    private val manager = context.getSystemService(LocationManager::class.java)

    override val providerName: String = "Android platform location"

    override fun availability(): Flow<LocationAvailability> = callbackFlow {
        fun publishAvailability() {
            trySend(currentAvailability())
        }

        val providerReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = publishAvailability()
        }
        val appOps = context.getSystemService(AppOpsManager::class.java)
        val permissionsListener = AppOpsManager.OnOpChangedListener { _, packageName ->
            if (packageName == context.packageName) publishAvailability()
        }
        ContextCompat.registerReceiver(
            context,
            providerReceiver,
            IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        appOps.startWatchingMode(
            AppOpsManager.OPSTR_FINE_LOCATION,
            context.packageName,
            permissionsListener,
        )
        appOps.startWatchingMode(
            AppOpsManager.OPSTR_COARSE_LOCATION,
            context.packageName,
            permissionsListener,
        )
        publishAvailability()
        awaitClose {
            runCatching { context.unregisterReceiver(providerReceiver) }
            appOps.stopWatchingMode(permissionsListener)
        }
    }

    @SuppressLint("MissingPermission")
    override fun observe(policy: LocationRequestPolicy): Flow<LocationObservation> = callbackFlow {
        if (!hasLocationPermission()) throw LocationEngineException.PermissionMissing()
        val provider = when {
            policy.highAccuracy && manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ->
                LocationManager.GPS_PROVIDER
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ->
                LocationManager.NETWORK_PROVIDER
            manager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> throw LocationEngineException.ProviderDisabled()
        }
        val requestStartedAtNanos = SystemClock.elapsedRealtimeNanos()
        val listener = object : LocationListener {
            override fun onLocationChanged(location: android.location.Location) {
                if (
                    policy.requireFreshFix &&
                    location.elapsedRealtimeNanos < requestStartedAtNanos
                ) {
                    return
                }
                AndroidLocationObservationMapper.map(location, providerName)?.let(::trySend)
            }

            override fun onProviderDisabled(provider: String) {
                close(LocationEngineException.ProviderDisabled())
            }

            @Deprecated("Deprecated in Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        try {
            manager.requestLocationUpdates(
                provider,
                policy.intervalMillis,
                policy.minimumDistanceMetres,
                listener,
                context.mainLooper,
            )
        } catch (error: SecurityException) {
            close(LocationEngineException.PermissionMissing(error))
        }
        awaitClose { runCatching { manager.removeUpdates(listener) } }
    }

    private fun currentAvailability(): LocationAvailability = when {
        !hasLocationPermission() -> LocationAvailability.PERMISSION_MISSING
        !manager.isLocationEnabled -> LocationAvailability.PROVIDER_DISABLED
        !manager.isProviderEnabled(LocationManager.GPS_PROVIDER) &&
            !manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) ->
            LocationAvailability.PROVIDER_DISABLED
        else -> LocationAvailability.AVAILABLE
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
}

object PlatformActivityEngine : ActivityEngine {
    override val available: Boolean = false
    override fun observe(): Flow<ActivityObservation> = emptyFlow()
}
