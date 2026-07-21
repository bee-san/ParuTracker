package app.parutracker.location.gms

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import app.parutracker.location.api.LocationAvailability
import app.parutracker.location.api.LocationEngine
import app.parutracker.location.api.LocationEngineException
import app.parutracker.location.api.LocationObservation
import app.parutracker.location.api.LocationRequestPolicy
import app.parutracker.location.platform.AndroidLocationObservationMapper
import app.parutracker.location.platform.PlatformLocationEngine
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll

class GmsLocationEngine(
    context: Context,
    private val platformFallback: LocationEngine = PlatformLocationEngine(context),
    private val googleServicesAvailable: () -> Boolean = {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) ==
            ConnectionResult.SUCCESS
    },
) : LocationEngine {
    private val context = context.applicationContext
    private val client: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(this.context)
    override val providerName: String = "Google fused location"

    override fun availability(): Flow<LocationAvailability> = platformFallback.availability()

    @SuppressLint("MissingPermission")
    override fun observe(policy: LocationRequestPolicy): Flow<LocationObservation> {
        if (!googleServicesAvailable()) return platformFallback.observe(policy)
        return observeFused(policy).catch { error ->
            if (error is LocationEngineException.PermissionMissing) throw error
            emitAll(platformFallback.observe(policy))
        }
    }

    @SuppressLint("MissingPermission")
    private fun observeFused(policy: LocationRequestPolicy): Flow<LocationObservation> =
        callbackFlow {
        if (!hasLocationPermission()) throw LocationEngineException.PermissionMissing()
        val request = LocationRequest.Builder(
            if (policy.highAccuracy) {
                Priority.PRIORITY_HIGH_ACCURACY
            } else {
                Priority.PRIORITY_BALANCED_POWER_ACCURACY
            },
            policy.intervalMillis,
        )
            .setMinUpdateIntervalMillis((policy.intervalMillis / 2).coerceAtLeast(1_000))
            .setMinUpdateDistanceMeters(policy.minimumDistanceMetres)
            .setMaxUpdateAgeMillis(if (policy.requireFreshFix) 0 else policy.intervalMillis)
            .setWaitForAccurateLocation(policy.requireFreshFix && policy.highAccuracy)
            .build()
        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.locations.forEach { location ->
                    AndroidLocationObservationMapper.map(location, providerName)?.let(::trySend)
                }
            }
        }
        try {
            client.requestLocationUpdates(request, callback, context.mainLooper)
                .addOnFailureListener(::close)
        } catch (error: SecurityException) {
            close(LocationEngineException.PermissionMissing(error))
        }
        awaitClose { runCatching { client.removeLocationUpdates(callback) } }
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
    }
}
