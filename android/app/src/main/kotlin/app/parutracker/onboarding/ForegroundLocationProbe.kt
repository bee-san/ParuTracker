package app.parutracker.onboarding

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

internal class ForegroundLocationProbe(
    context: Context,
    private val onResult: (Result) -> Unit,
) {
    enum class Result {
        OBSERVED,
        PERMISSION_MISSING,
        PROVIDER_UNAVAILABLE,
        TIMED_OUT,
        FAILED,
    }

    private val appContext = context.applicationContext
    private val locationManager =
        appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val handler = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<LocationListener>()
    private var completed = true
    private var attemptId = 0
    private var timeout: Runnable? = null

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun start() {
        cancel()
        if (!hasForegroundLocationPermission()) {
            onResult(Result.PERMISSION_MISSING)
            return
        }

        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
        ).filter { provider ->
            runCatching { locationManager.isProviderEnabled(provider) }.getOrDefault(false)
        }
        if (providers.isEmpty()) {
            onResult(Result.PROVIDER_UNAVAILABLE)
            return
        }

        val currentAttempt = ++attemptId
        completed = false
        timeout = Runnable { finish(currentAttempt, Result.TIMED_OUT) }
            .also { handler.postDelayed(it, CAPTURE_TIMEOUT_MILLIS) }
        var requestsStarted = 0
        providers.forEach { provider ->
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    finish(currentAttempt, Result.OBSERVED)
                }

                @Deprecated("Deprecated in Android")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

                override fun onProviderEnabled(provider: String) = Unit

                override fun onProviderDisabled(provider: String) = Unit
            }
            val started = runCatching {
                locationManager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            }.isSuccess
            if (started) {
                listeners += listener
                requestsStarted += 1
            }
        }
        if (requestsStarted == 0) {
            finish(
                currentAttempt,
                if (hasForegroundLocationPermission()) {
                    Result.FAILED
                } else {
                    Result.PERMISSION_MISSING
                },
            )
        }
    }

    fun cancel() {
        attemptId += 1
        completed = true
        clearRequests()
    }

    private fun finish(expectedAttempt: Int, result: Result) {
        if (completed || expectedAttempt != attemptId) return
        completed = true
        clearRequests()
        onResult(result)
    }

    private fun clearRequests() {
        timeout?.let(handler::removeCallbacks)
        timeout = null
        listeners.forEach { listener ->
            runCatching { locationManager.removeUpdates(listener) }
        }
        listeners.clear()
    }

    private fun hasForegroundLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val CAPTURE_TIMEOUT_MILLIS = 20_000L
    }
}
