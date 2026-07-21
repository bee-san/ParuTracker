package app.parutracker.sync

import app.parutracker.core.database.dao.ObservationDao
import app.parutracker.core.database.dao.RejectedObservation
import app.parutracker.core.database.entity.ObservationEntity
import app.parutracker.core.network.ServerClientFactory
import app.parutracker.core.network.dto.LocationSampleDto
import app.parutracker.core.network.dto.SampleActivityDto
import app.parutracker.core.network.dto.SampleBatchRequestDto
import app.parutracker.core.network.model.toModel
import app.parutracker.data.auth.EnrollmentRepository
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.CancellationException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

sealed interface UploadStepResult {
    data object QueueEmpty : UploadStepResult
    data object Uploaded : UploadStepResult
    data object Retry : UploadStepResult
    data object AuthenticationFailed : UploadStepResult
    data object PermanentFailure : UploadStepResult
}

@Singleton
class ObservationUploadProcessor @Inject constructor(
    private val enrollmentRepository: EnrollmentRepository,
    private val clientFactory: ServerClientFactory,
    private val observationDao: ObservationDao,
    private val clock: Clock,
) {
    private val metadataAdapter = Moshi.Builder().build().adapter<Map<String, Any>>(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java),
    ).failOnUnknown()

    suspend fun uploadNextBatch(): UploadStepResult {
        val authenticated = enrollmentRepository.activeSessionWithToken()
            ?: return UploadStepResult.AuthenticationFailed
        val session = authenticated.session
        val now = clock.millis()
        val batch = observationDao.pendingBatch(session.serverScope, now)
        if (batch.isEmpty()) {
            return if (observationDao.pendingCount(session.serverScope) == 0) {
                UploadStepResult.QueueEmpty
            } else {
                UploadStepResult.Retry
            }
        }
        val ids = batch.map { it.id }
        val nextAttempt = now + RetryMetadata.delayMillis(
            batch.maxOf(ObservationEntity::attemptCount) + 1,
        )
        check(
            observationDao.recordAttempt(
                serverScope = session.serverScope,
                ids = ids,
                attemptedAtMs = now,
                nextAttemptAtMs = nextAttempt,
                errorCode = null,
                errorMessage = null,
            ) == ids.size,
        )

        val response = try {
            val api = clientFactory.createAuthenticatedClient(
                normalizedServerUrl = session.baseUrl,
                allowInsecureHttp = session.allowInsecureHttp,
                token = authenticated.token,
            ).samplesApi ?: error("Authenticated client has no samples API")
            api.upload(
                idempotencyKey = idempotencyKey(session.serverScope, ids),
                request = SampleBatchRequestDto(batch.map(::toDto)),
            )
        } catch (error: Exception) {
            error.rethrowIfCancellation()
            observationDao.recordFailure(
                session.serverScope,
                ids,
                "transport_error",
                error.javaClass.simpleName.take(128),
            )
            return UploadStepResult.Retry
        }
        if (!response.isSuccessful) {
            val code = response.code()
            observationDao.recordFailure(
                session.serverScope,
                ids,
                "http_$code",
                null,
            )
            return when {
                code == 401 -> {
                    enrollmentRepository.markAuthenticationFailed(session.serverScope)
                    UploadStepResult.AuthenticationFailed
                }
                code == 408 || code == 429 || code >= 500 -> UploadStepResult.Retry
                else -> UploadStepResult.PermanentFailure
            }
        }

        val outcome = try {
            response.body()?.toModel() ?: error("Successful response had no body")
        } catch (error: Exception) {
            error.rethrowIfCancellation()
            observationDao.recordFailure(
                session.serverScope,
                ids,
                "invalid_response",
                error.javaClass.simpleName.take(128),
            )
            return UploadStepResult.Retry
        }
        try {
            observationDao.applyServerResponse(
                serverScope = session.serverScope,
                requestedIds = ids.toSet(),
                acknowledgedIds = outcome.acceptedIds + outcome.duplicateIds,
                rejected = outcome.rejected.map {
                    RejectedObservation(it.id, it.code, it.message)
                },
            )
        } catch (error: Exception) {
            error.rethrowIfCancellation()
            observationDao.recordFailure(
                session.serverScope,
                ids,
                "response_transaction_failed",
                error.javaClass.simpleName.take(128),
            )
            return UploadStepResult.Retry
        }
        try {
            enrollmentRepository.recordSuccessfulSync(
                session.serverScope,
                outcome.serverTime,
            )
        } catch (error: Exception) {
            error.rethrowIfCancellation()
        }
        return UploadStepResult.Uploaded
    }

    private fun toDto(entity: ObservationEntity): LocationSampleDto {
        val metadata = entity.metadataJson?.let {
            metadataAdapter.fromJson(it) ?: error("Observation metadata was null JSON")
        }
        val activity = entity.activityType?.let { type ->
            SampleActivityDto(
                type = type,
                confidence = requireNotNull(entity.activityConfidence),
                source = requireNotNull(entity.activitySource),
            )
        }
        return LocationSampleDto(
            id = entity.id,
            sequenceNumber = entity.sequenceNumber,
            capturedAt = Instant.ofEpochMilli(entity.capturedAtMs).toString(),
            latitude = entity.latitude,
            longitude = entity.longitude,
            accuracyMetres = entity.accuracyMetres,
            altitudeMetres = entity.altitudeMetres,
            verticalAccuracyMetres = entity.verticalAccuracyMetres,
            speedMetresPerSecond = entity.speedMetresPerSecond,
            bearingDegrees = entity.bearingDegrees,
            bearingAccuracyDegrees = entity.bearingAccuracyDegrees,
            activity = activity,
            batteryPercent = entity.batteryPercent,
            isCharging = entity.isCharging,
            isMock = entity.isMock,
            provider = entity.provider,
            clientTimezone = entity.clientTimezone,
            metadata = metadata,
        )
    }

    private fun idempotencyKey(serverScope: String, ids: List<String>): String =
        MessageDigest.getInstance("SHA-256")
            .digest(
                buildString {
                    append(serverScope)
                    ids.forEach {
                        append('\n')
                        append(it)
                    }
                }.toByteArray(StandardCharsets.UTF_8),
            )
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

object RetryMetadata {
    private const val INITIAL_DELAY_MILLIS = 30_000L
    private const val MAX_DELAY_MILLIS = 6 * 60 * 60 * 1_000L

    fun delayMillis(attempt: Int): Long {
        val exponent = (attempt - 1).coerceIn(0, 20)
        return (INITIAL_DELAY_MILLIS shl exponent).coerceAtMost(MAX_DELAY_MILLIS)
    }
}

private fun Exception.rethrowIfCancellation() {
    if (this is CancellationException) throw this
}
