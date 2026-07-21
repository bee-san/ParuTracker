package app.parutracker.service

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val Context.trackingStateDataStore by preferencesDataStore(name = "tracking_state")

enum class TrackingServiceStatus {
    PAUSED,
    STARTING,
    RECORDING,
    WAITING_FOR_PROVIDER,
    BLOCKED_PERMISSION,
    ERROR,
}

data class LastLocationFix(
    val capturedAt: Instant,
    val accuracyMetres: Float,
    val provider: String,
)

data class TrackingError(
    val code: String,
    val message: String?,
    val occurredAt: Instant,
)

data class PersistentTrackingState(
    val trackingEnabled: Boolean = false,
    val selectedProfile: SamplingProfile = SamplingProfile.BALANCED,
    val highDetailUntil: Instant? = null,
    val serviceStatus: TrackingServiceStatus = TrackingServiceStatus.PAUSED,
    val lastFix: LastLocationFix? = null,
    val lastError: TrackingError? = null,
    val updatedAt: Instant? = null,
)

@Singleton
class TrackingStateStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val clock: Clock,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(context.trackingStateDataStore, Clock.systemUTC())

    val state: Flow<PersistentTrackingState> = dataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map(::toState)
        .distinctUntilChanged()

    val trackingEnabled: Flow<Boolean> =
        state.map { value -> value.trackingEnabled }.distinctUntilChanged()
    val selectedProfile: Flow<SamplingProfile> =
        state.map { value -> value.selectedProfile }.distinctUntilChanged()
    val serviceStatus: Flow<TrackingServiceStatus> =
        state.map { value -> value.serviceStatus }.distinctUntilChanged()
    val lastFix: Flow<LastLocationFix?> =
        state.map { value -> value.lastFix }.distinctUntilChanged()
    val lastError: Flow<TrackingError?> =
        state.map { value -> value.lastError }.distinctUntilChanged()

    suspend fun enableTracking() {
        update {
            it[Keys.TRACKING_ENABLED] = true
            it[Keys.SERVICE_STATUS] = TrackingServiceStatus.STARTING.name
        }
    }

    suspend fun pauseTracking() {
        update {
            it[Keys.TRACKING_ENABLED] = false
            it[Keys.SERVICE_STATUS] = TrackingServiceStatus.PAUSED.name
        }
    }

    suspend fun selectProfile(profile: SamplingProfile) {
        update {
            it[Keys.SELECTED_PROFILE] = profile.name
            if (profile == SamplingProfile.HIGH_DETAIL) {
                it[Keys.HIGH_DETAIL_UNTIL] =
                    clock.instant().plus(DEFAULT_HIGH_DETAIL_TIMEOUT).toEpochMilli()
            } else {
                it.remove(Keys.HIGH_DETAIL_UNTIL)
            }
        }
    }

    suspend fun expireHighDetail() {
        update {
            it[Keys.SELECTED_PROFILE] = SamplingProfile.BALANCED.name
            it.remove(Keys.HIGH_DETAIL_UNTIL)
        }
    }

    suspend fun recordStatus(status: TrackingServiceStatus) {
        update { it[Keys.SERVICE_STATUS] = status.name }
    }

    suspend fun recordFix(fix: LastLocationFix) {
        require(fix.accuracyMetres.isFinite() && fix.accuracyMetres >= 0f)
        require(fix.provider.isNotBlank())
        update {
            it[Keys.SERVICE_STATUS] = TrackingServiceStatus.RECORDING.name
            it[Keys.LAST_FIX_AT] = fix.capturedAt.toEpochMilli()
            it[Keys.LAST_FIX_ACCURACY] = fix.accuracyMetres
            it[Keys.LAST_FIX_PROVIDER] = fix.provider.take(MAX_VALUE_LENGTH)
        }
    }

    suspend fun recordError(
        code: String,
        message: String?,
        status: TrackingServiceStatus = TrackingServiceStatus.ERROR,
    ) {
        require(ERROR_CODE.matches(code))
        update {
            it[Keys.SERVICE_STATUS] = status.name
            it[Keys.LAST_ERROR_CODE] = code
            message?.take(MAX_VALUE_LENGTH)?.let { value ->
                it[Keys.LAST_ERROR_MESSAGE] = value
            } ?: it.remove(Keys.LAST_ERROR_MESSAGE)
            it[Keys.LAST_ERROR_AT] = clock.millis()
        }
    }

    private suspend fun update(transform: (MutablePreferences) -> Unit) {
        dataStore.edit {
            transform(it)
            it[Keys.UPDATED_AT] = clock.millis()
        }
    }

    private fun toState(preferences: Preferences): PersistentTrackingState {
        val profile = preferences[Keys.SELECTED_PROFILE]
            ?.let { value -> enumValues<SamplingProfile>().firstOrNull { it.name == value } }
            ?: SamplingProfile.BALANCED
        val status = preferences[Keys.SERVICE_STATUS]
            ?.let { value -> enumValues<TrackingServiceStatus>().firstOrNull { it.name == value } }
            ?: TrackingServiceStatus.PAUSED
        val lastFix = preferences[Keys.LAST_FIX_AT]?.let { capturedAt ->
            val accuracy = preferences[Keys.LAST_FIX_ACCURACY] ?: return@let null
            val provider = preferences[Keys.LAST_FIX_PROVIDER] ?: return@let null
            LastLocationFix(Instant.ofEpochMilli(capturedAt), accuracy, provider)
        }
        val lastError = preferences[Keys.LAST_ERROR_CODE]?.let { code ->
            val occurredAt = preferences[Keys.LAST_ERROR_AT] ?: return@let null
            TrackingError(
                code = code,
                message = preferences[Keys.LAST_ERROR_MESSAGE],
                occurredAt = Instant.ofEpochMilli(occurredAt),
            )
        }
        return PersistentTrackingState(
            trackingEnabled = preferences[Keys.TRACKING_ENABLED] ?: false,
            selectedProfile = profile,
            highDetailUntil = preferences[Keys.HIGH_DETAIL_UNTIL]?.let(Instant::ofEpochMilli),
            serviceStatus = status,
            lastFix = lastFix,
            lastError = lastError,
            updatedAt = preferences[Keys.UPDATED_AT]?.let(Instant::ofEpochMilli),
        )
    }

    companion object {
        private val DEFAULT_HIGH_DETAIL_TIMEOUT: Duration = Duration.ofMinutes(30)
        private val ERROR_CODE = Regex("^[a-z][a-z0-9_]{0,63}$")
        private const val MAX_VALUE_LENGTH = 256

        fun create(context: Context): TrackingStateStore =
            TrackingStateStore(context.applicationContext.trackingStateDataStore, Clock.systemUTC())
    }

    private object Keys {
        val TRACKING_ENABLED = booleanPreferencesKey("tracking_enabled")
        val SELECTED_PROFILE = stringPreferencesKey("selected_profile")
        val HIGH_DETAIL_UNTIL = longPreferencesKey("high_detail_until")
        val SERVICE_STATUS = stringPreferencesKey("service_status")
        val LAST_FIX_AT = longPreferencesKey("last_fix_at")
        val LAST_FIX_ACCURACY = floatPreferencesKey("last_fix_accuracy_metres")
        val LAST_FIX_PROVIDER = stringPreferencesKey("last_fix_provider")
        val LAST_ERROR_CODE = stringPreferencesKey("last_error_code")
        val LAST_ERROR_MESSAGE = stringPreferencesKey("last_error_message")
        val LAST_ERROR_AT = longPreferencesKey("last_error_at")
        val UPDATED_AT = longPreferencesKey("updated_at")
    }
}
