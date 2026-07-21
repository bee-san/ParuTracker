package app.parutracker.service

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import app.parutracker.core.database.entity.ObservationEntity
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.data.tracking.BatterySnapshot
import app.parutracker.data.tracking.ObservationDraftMapper
import app.parutracker.data.tracking.ObservationRepository
import app.parutracker.location.api.ActivityObservation
import app.parutracker.location.api.LocationObservation
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

class CapturePersistenceException(message: String) : IllegalStateException(message)

@Singleton
class BatterySnapshotReader @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    fun current(): BatterySnapshot? {
        val battery = context.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
        ) ?: return null
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null
        val status = battery.getIntExtra(
            BatteryManager.EXTRA_STATUS,
            BatteryManager.BATTERY_STATUS_UNKNOWN,
        )
        val plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        return BatterySnapshot(
            percent = ((level.toDouble() / scale) * 100).toInt().coerceIn(0, 100),
            isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL ||
                plugged != 0,
        )
    }
}

@Singleton
class ObservationPersister @Inject constructor(
    private val activeSessionStore: ActiveSessionStore,
    private val observationRepository: ObservationRepository,
    private val mapper: ObservationDraftMapper,
    private val batteryReader: BatterySnapshotReader,
) {
    suspend fun persist(
        location: LocationObservation,
        activity: ActivityObservation?,
    ): ObservationEntity {
        val session = activeSessionStore.current()
            ?: throw CapturePersistenceException("No active enrolled server")
        val draft = mapper.map(
            location = location,
            activity = activity,
            battery = batteryReader.current(),
            timezone = ZoneId.systemDefault(),
        )
        return observationRepository.enqueue(
            serverScope = session.serverScope,
            clientInstanceId = session.clientInstanceId,
            draft = draft,
        )
    }
}
