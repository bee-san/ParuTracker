package app.parutracker.data.tracking

import androidx.room.withTransaction
import app.parutracker.core.database.ParuTrackerDatabase
import app.parutracker.core.database.dao.ObservationDao
import app.parutracker.core.database.entity.ObservationEntity
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.flow.Flow
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class ObservationDraft(
    val id: String = UUID.randomUUID().toString(),
    val capturedAt: Instant,
    val latitude: Double,
    val longitude: Double,
    val accuracyMetres: Double,
    val altitudeMetres: Double? = null,
    val verticalAccuracyMetres: Double? = null,
    val speedMetresPerSecond: Double? = null,
    val bearingDegrees: Double? = null,
    val bearingAccuracyDegrees: Double? = null,
    val activityType: String? = null,
    val activityConfidence: Double? = null,
    val activitySource: String? = null,
    val batteryPercent: Int? = null,
    val isCharging: Boolean? = null,
    val isMock: Boolean,
    val provider: String,
    val clientTimezone: String? = null,
    val metadata: Map<String, Any> = emptyMap(),
)

@Singleton
class ObservationRepository @Inject constructor(
    private val database: ParuTrackerDatabase,
    private val observationDao: ObservationDao,
    private val uploadTrigger: OutboxUploadTrigger,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val metadataAdapter = Moshi.Builder().build().adapter<Map<String, Any>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java),
    )

    suspend fun enqueue(
        serverScope: String,
        clientInstanceId: String,
        draft: ObservationDraft,
    ): ObservationEntity {
        validate(serverScope, clientInstanceId, draft)
        val observation = database.withTransaction {
            val now = clock.millis()
            val queuedNextSequence = observationDao.maxSequence(serverScope, clientInstanceId)
                .let { maximum ->
                    check(maximum < Long.MAX_VALUE) { "Observation sequence overflow" }
                    maximum + 1
                }
            val sequence = ObservationSequenceStore.reserve(
                database = database.openHelper.writableDatabase,
                serverScope = serverScope,
                clientInstanceId = clientInstanceId,
                queuedNextSequence = queuedNextSequence,
                nowMs = now,
            )
            val entity = ObservationEntity(
                serverScope = serverScope,
                id = draft.id,
                clientInstanceId = clientInstanceId,
                sequenceNumber = sequence,
                capturedAtMs = draft.capturedAt.toEpochMilli(),
                latitude = draft.latitude,
                longitude = draft.longitude,
                accuracyMetres = draft.accuracyMetres,
                altitudeMetres = draft.altitudeMetres,
                verticalAccuracyMetres = draft.verticalAccuracyMetres,
                speedMetresPerSecond = draft.speedMetresPerSecond,
                bearingDegrees = draft.bearingDegrees,
                bearingAccuracyDegrees = draft.bearingAccuracyDegrees,
                activityType = draft.activityType,
                activityConfidence = draft.activityConfidence,
                activitySource = draft.activitySource,
                batteryPercent = draft.batteryPercent,
                isCharging = draft.isCharging,
                isMock = draft.isMock,
                provider = draft.provider,
                clientTimezone = draft.clientTimezone,
                metadataJson = draft.metadata.takeIf(Map<*, *>::isNotEmpty)
                    ?.let(metadataAdapter::toJson),
                createdAtMs = now,
            )
            observationDao.insert(entity)
            entity
        }
        uploadTrigger.schedule()
        return observation
    }

    fun observePendingCount(serverScope: String): Flow<Int> =
        observationDao.observePendingCount(serverScope)

    private fun validate(
        serverScope: String,
        clientInstanceId: String,
        draft: ObservationDraft,
    ) {
        require(serverScope.isNotBlank())
        require(runCatching { UUID.fromString(draft.id) }.isSuccess) { "id must be a UUID" }
        require(runCatching { UUID.fromString(clientInstanceId) }.isSuccess) {
            "clientInstanceId must be a UUID"
        }
        require(draft.latitude.isFinite() && draft.latitude in -90.0..90.0)
        require(draft.longitude.isFinite() && draft.longitude in -180.0..180.0)
        require(draft.accuracyMetres.isFinite() && draft.accuracyMetres in 0.0..100_000.0)
        checkOptionalRange(draft.altitudeMetres, -12_000.0, 100_000.0, "altitudeMetres")
        checkOptionalRange(
            draft.verticalAccuracyMetres,
            0.0,
            100_000.0,
            "verticalAccuracyMetres",
        )
        checkOptionalRange(draft.speedMetresPerSecond, 0.0, 1_000.0, "speedMetresPerSecond")
        checkOptionalRange(draft.bearingDegrees, 0.0, 360.0, "bearingDegrees", upperExclusive = true)
        checkOptionalRange(draft.bearingAccuracyDegrees, 0.0, 180.0, "bearingAccuracyDegrees")
        checkOptionalRange(draft.activityConfidence, 0.0, 1.0, "activityConfidence")
        require(draft.batteryPercent == null || draft.batteryPercent in 0..100)
        require(draft.provider in PROVIDERS)
        require(
            draft.activityType == null ||
                draft.activityType in ACTIVITY_TYPES,
        )
        require(
            draft.activitySource == null ||
                draft.activitySource in ACTIVITY_SOURCES,
        )
        require(
            listOf(draft.activityType, draft.activitySource, draft.activityConfidence)
                .all { it == null } ||
                listOf(draft.activityType, draft.activitySource, draft.activityConfidence)
                    .all { it != null },
        ) { "Activity evidence must be complete or absent" }
        draft.clientTimezone?.let { ZoneId.of(it) }
        require(draft.metadata.size <= 20)
        draft.metadata.forEach { (key, value) ->
            require(METADATA_KEY.matches(key))
            require(
                value is Boolean ||
                    value is String && value.length <= 256 ||
                    value is Number && value.toDouble().isFinite() &&
                    value.toDouble() in -1_000_000_000.0..1_000_000_000.0,
            ) { "Unsupported metadata value for $key" }
        }
    }

    private fun checkOptionalRange(
        value: Double?,
        minimum: Double,
        maximum: Double,
        name: String,
        upperExclusive: Boolean = false,
    ) {
        if (value == null) return
        require(value.isFinite()) { "$name must be finite" }
        require(value >= minimum && if (upperExclusive) value < maximum else value <= maximum) {
            "$name is outside the API range"
        }
    }

    private companion object {
        val METADATA_KEY = Regex("^[a-z][a-z0-9_]{0,31}$")
        val PROVIDERS = setOf("fused", "gps", "network", "passive", "simulated", "other")
        val ACTIVITY_TYPES =
            setOf("still", "walking", "running", "on_bicycle", "in_vehicle", "unknown")
        val ACTIVITY_SOURCES = setOf("client_activity_recognition", "provider_speed")
    }
}

interface OutboxUploadTrigger {
    fun schedule()
}
