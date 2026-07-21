package app.parutracker.location.gms

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.parutracker.location.api.ActivityEngine
import app.parutracker.location.api.ActivityObservation
import app.parutracker.location.api.DetectedActivity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityRecognitionResult
import com.google.android.gms.location.DetectedActivity as GmsDetectedActivity
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import java.time.Instant

class GmsActivityEngine(private val context: Context) : ActivityEngine {
    override val available: Boolean
        get() = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) ==
            ConnectionResult.SUCCESS

    @SuppressLint("MissingPermission")
    override fun observe(): Flow<ActivityObservation> {
        if (!available || !hasPermission()) return emptyFlow()
        return callbackFlow {

            val pendingIntent = receiverPendingIntent(context)
            val forwardingJob = launch {
                ActivityRecognitionReceiver.observations.collect(::trySend)
            }
            ActivityRecognition.getClient(context)
                .requestActivityUpdates(ACTIVITY_INTERVAL_MILLIS, pendingIntent)
                .addOnFailureListener(::close)

            awaitClose {
                forwardingJob.cancel()
                ActivityRecognition.getClient(context).removeActivityUpdates(pendingIntent)
            }
        }
    }

    private fun hasPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACTIVITY_RECOGNITION,
            ) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val ACTIVITY_INTERVAL_MILLIS = 10_000L

        fun receiverPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, ActivityRecognitionReceiver::class.java)
            val mutabilityFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
            return PendingIntent.getBroadcast(
                context,
                0,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or mutabilityFlag,
            )
        }
    }
}

class ActivityRecognitionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent == null || !ActivityRecognitionResult.hasResult(intent)) return
        val result = ActivityRecognitionResult.extractResult(intent) ?: return
        val detected = result.mostProbableActivity
        observations.tryEmit(
            ActivityObservation(
                activity = detected.toDomainActivity(),
                confidence = detected.confidence,
                capturedAt = Instant.ofEpochMilli(result.time),
                source = "gms",
            ),
        )
    }

    private fun GmsDetectedActivity.toDomainActivity(): DetectedActivity = when (type) {
        GmsDetectedActivity.STILL -> DetectedActivity.STILL
        GmsDetectedActivity.WALKING -> DetectedActivity.WALKING
        GmsDetectedActivity.RUNNING -> DetectedActivity.RUNNING
        GmsDetectedActivity.ON_BICYCLE -> DetectedActivity.ON_BICYCLE
        GmsDetectedActivity.IN_VEHICLE -> DetectedActivity.IN_VEHICLE
        else -> DetectedActivity.UNKNOWN
    }

    companion object {
        internal val observations = MutableSharedFlow<ActivityObservation>(
            extraBufferCapacity = 16,
        )
    }
}
