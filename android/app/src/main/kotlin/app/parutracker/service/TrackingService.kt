package app.parutracker.service

import android.Manifest
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.data.tracking.ObservationRepository
import app.parutracker.location.api.ActivityEngine
import app.parutracker.location.api.ActivityObservation
import app.parutracker.location.api.LocationAvailability
import app.parutracker.location.api.LocationEngine
import app.parutracker.location.api.LocationEngineException
import app.parutracker.location.api.LocationRequestPolicy
import app.parutracker.sync.UploadScheduler
import dagger.hilt.android.AndroidEntryPoint
import java.time.Instant
import java.util.Locale
import java.util.concurrent.CancellationException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class TrackingCommand {
    USER_START,
    RECOVER,
    PAUSE,
    INVALID;

    companion object {
        fun fromAction(action: String?): TrackingCommand = when (action) {
            TrackingService.ACTION_START -> USER_START
            TrackingService.ACTION_RECOVER, null -> RECOVER
            TrackingService.ACTION_PAUSE -> PAUSE
            else -> INVALID
        }
    }
}

enum class CaptureAvailabilityAction {
    CAPTURE,
    WAIT_FOR_PROVIDER,
    STOP_FOR_PERMISSION,
}

object CaptureAvailabilityPolicy {
    fun evaluate(availability: LocationAvailability): CaptureAvailabilityAction =
        when (availability) {
            LocationAvailability.AVAILABLE -> CaptureAvailabilityAction.CAPTURE
            LocationAvailability.PROVIDER_DISABLED ->
                CaptureAvailabilityAction.WAIT_FOR_PROVIDER
            LocationAvailability.PERMISSION_MISSING ->
                CaptureAvailabilityAction.STOP_FOR_PERMISSION
        }
}

private class ObservationWriteException(cause: Throwable) :
    IllegalStateException("Unable to persist accepted location", cause)

@AndroidEntryPoint
class TrackingService : Service() {
    @Inject lateinit var locationEngine: LocationEngine
    @Inject lateinit var activityEngine: ActivityEngine
    @Inject lateinit var observationPersister: ObservationPersister
    @Inject lateinit var observationRepository: ObservationRepository
    @Inject lateinit var activeSessionStore: ActiveSessionStore
    @Inject lateinit var trackingStateStore: TrackingStateStore

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val requestPolicy = MutableStateFlow(INITIAL_POLICY)

    private var commandJob: Job? = null
    private var availabilityJob: Job? = null
    private var captureJob: Job? = null
    private var activityJob: Job? = null
    private var profileJob: Job? = null
    private var timeoutJob: Job? = null
    private var notificationJob: Job? = null
    private var samplingMachine: AdaptiveSamplingStateMachine? = null
    @Volatile private var latestActivity: ActivityObservation? = null
    @Volatile private var captureDesired = false

    override fun onCreate() {
        super.onCreate()
        TrackingNotifications.createChannels(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        when (TrackingCommand.fromAction(intent?.action)) {
            TrackingCommand.USER_START -> startCommand(startId, userInitiated = true)
            TrackingCommand.RECOVER -> startCommand(startId, userInitiated = false)
            TrackingCommand.PAUSE -> {
                pauseCommand(startId)
                START_NOT_STICKY
            }
            TrackingCommand.INVALID -> {
                stopSelf(startId)
                START_NOT_STICKY
            }
        }

    override fun onDestroy() {
        captureDesired = false
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startCommand(startId: Int, userInitiated: Boolean): Int {
        commandJob?.cancel()
        if (!hasLocationPermission()) {
            commandJob = serviceScope.launch {
                if (userInitiated) trackingStateStore.enableTracking()
                blockWithoutCapture(
                    code = "location_permission_missing",
                    message = "Open ParuTracker and restore location permission to resume recording.",
                    status = TrackingServiceStatus.BLOCKED_PERMISSION,
                    canResumeDirectly = false,
                )
                stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this,
                TrackingNotifications.SERVICE_NOTIFICATION_ID,
                TrackingNotifications.starting(this),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                } else {
                    0
                },
            )
        } catch (error: RuntimeException) {
            commandJob = serviceScope.launch {
                if (userInitiated) trackingStateStore.enableTracking()
                blockWithoutCapture(
                    code = "foreground_service_start_failed",
                    message = error.javaClass.simpleName,
                    status = TrackingServiceStatus.ERROR,
                    canResumeDirectly = true,
                )
                stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }
        commandJob = serviceScope.launch {
            if (userInitiated) trackingStateStore.enableTracking()
            beginCapture(startId)
        }
        return START_STICKY
    }

    private fun pauseCommand(startId: Int) {
        commandJob?.cancel()
        commandJob = serviceScope.launch {
            captureDesired = false
            trackingStateStore.pauseTracking()
            stopCaptureJobs()
            ServiceCompat.stopForeground(
                this@TrackingService,
                ServiceCompat.STOP_FOREGROUND_REMOVE,
            )
            stopSelfResult(startId)
        }
    }

    private suspend fun beginCapture(startId: Int) {
        val state = trackingStateStore.state.first()
        if (!state.trackingEnabled) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return
        }
        if (activeSessionStore.current() == null) {
            blockWithoutCapture(
                code = "active_session_missing",
                message = "Open ParuTracker and enroll this device before recording.",
                status = TrackingServiceStatus.ERROR,
                canResumeDirectly = false,
            )
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelfResult(startId)
            return
        }
        if (captureDesired) return

        captureDesired = true
        val machine = AdaptiveSamplingStateMachine(
            initialProfile = state.selectedProfile,
            startedAt = Instant.now(),
            highDetailUntil = state.highDetailUntil,
        )
        samplingMachine = machine
        requestPolicy.value = machine.snapshot().requestPolicy
        if (machine.snapshot().profile != state.selectedProfile) {
            trackingStateStore.expireHighDetail()
        }
        trackingStateStore.recordStatus(TrackingServiceStatus.STARTING)
        TrackingNotifications.cancelResume(this)
        startNotificationUpdates()
        startProfileUpdates()
        startActivityUpdates()
        startAvailabilityUpdates()
    }

    private fun startAvailabilityUpdates() {
        availabilityJob?.cancel()
        availabilityJob = serviceScope.launch {
            locationEngine.availability()
                .catch { error ->
                    if (error is CancellationException) throw error
                    emit(
                        if (hasLocationPermission()) {
                            LocationAvailability.PROVIDER_DISABLED
                        } else {
                            LocationAvailability.PERMISSION_MISSING
                        },
                    )
                }
                .distinctUntilChanged()
                .collect { availability ->
                    when (CaptureAvailabilityPolicy.evaluate(availability)) {
                        CaptureAvailabilityAction.CAPTURE -> {
                            if (captureDesired && captureJob == null) {
                                trackingStateStore.recordStatus(TrackingServiceStatus.STARTING)
                                startLocationUpdates()
                            }
                        }
                        CaptureAvailabilityAction.WAIT_FOR_PROVIDER -> {
                            captureJob?.cancelAndJoin()
                            captureJob = null
                            trackingStateStore.recordError(
                                code = "location_provider_disabled",
                                message = "Location services are turned off.",
                                status = TrackingServiceStatus.WAITING_FOR_PROVIDER,
                            )
                        }
                        CaptureAvailabilityAction.STOP_FOR_PERMISSION -> {
                            captureJob?.cancelAndJoin()
                            captureJob = null
                            captureDesired = false
                            blockWithoutCapture(
                                code = "location_permission_missing",
                                message = "Open ParuTracker and restore location permission.",
                                status = TrackingServiceStatus.BLOCKED_PERMISSION,
                                canResumeDirectly = false,
                            )
                            ServiceCompat.stopForeground(
                                this@TrackingService,
                                ServiceCompat.STOP_FOREGROUND_REMOVE,
                            )
                            stopSelf()
                        }
                    }
                }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun startLocationUpdates() {
        if (captureJob != null || !captureDesired) return
        lateinit var newJob: Job
        newJob = serviceScope.launch {
            while (captureDesired && currentCoroutineContext().isActive) {
                try {
                    requestPolicy
                        .flatMapLatest(locationEngine::observe)
                        .collect { observation ->
                            try {
                                withContext(NonCancellable) {
                                    observationPersister.persist(observation, latestActivity)
                                }
                            } catch (error: CapturePersistenceException) {
                                throw error
                            } catch (error: Exception) {
                                throw ObservationWriteException(error)
                            }
                            trackingStateStore.recordFix(
                                LastLocationFix(
                                    capturedAt = observation.capturedAt,
                                    accuracyMetres = observation.accuracyMetres,
                                    provider = observation.provider,
                                ),
                            )
                            samplingMachine?.onSpeed(
                                observation.speedMetresPerSecond,
                                observation.capturedAt,
                            )?.let { applySamplingUpdate(it) }
                        }
                    delay(ENGINE_RETRY_MILLIS)
                } catch (error: LocationEngineException.PermissionMissing) {
                    captureDesired = false
                    blockWithoutCapture(
                        code = "location_permission_missing",
                        message = "Open ParuTracker and restore location permission.",
                        status = TrackingServiceStatus.BLOCKED_PERMISSION,
                        canResumeDirectly = false,
                    )
                    ServiceCompat.stopForeground(
                        this@TrackingService,
                        ServiceCompat.STOP_FOREGROUND_REMOVE,
                    )
                    stopSelf()
                    return@launch
                } catch (error: LocationEngineException.ProviderDisabled) {
                    trackingStateStore.recordError(
                        code = "location_provider_disabled",
                        message = "Location services are turned off.",
                        status = TrackingServiceStatus.WAITING_FOR_PROVIDER,
                    )
                    delay(ENGINE_RETRY_MILLIS)
                } catch (error: CapturePersistenceException) {
                    captureDesired = false
                    blockWithoutCapture(
                        code = "active_session_missing",
                        message = error.message,
                        status = TrackingServiceStatus.ERROR,
                        canResumeDirectly = false,
                    )
                    ServiceCompat.stopForeground(
                        this@TrackingService,
                        ServiceCompat.STOP_FOREGROUND_REMOVE,
                    )
                    stopSelf()
                    return@launch
                } catch (error: ObservationWriteException) {
                    captureDesired = false
                    blockWithoutCapture(
                        code = "observation_persistence_failed",
                        message = error.cause?.javaClass?.simpleName,
                        status = TrackingServiceStatus.ERROR,
                        canResumeDirectly = true,
                    )
                    ServiceCompat.stopForeground(
                        this@TrackingService,
                        ServiceCompat.STOP_FOREGROUND_REMOVE,
                    )
                    stopSelf()
                    return@launch
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    trackingStateStore.recordError(
                        code = "capture_pipeline_failed",
                        message = error.javaClass.simpleName,
                        status = TrackingServiceStatus.ERROR,
                    )
                    delay(ENGINE_RETRY_MILLIS)
                    trackingStateStore.recordStatus(TrackingServiceStatus.STARTING)
                }
            }
        }
        captureJob = newJob
        newJob.invokeOnCompletion {
            if (captureJob === newJob) captureJob = null
        }
    }

    private fun startActivityUpdates() {
        activityJob?.cancel()
        latestActivity = null
        if (!activityEngine.available) return
        activityJob = serviceScope.launch {
            activityEngine.observe()
                .catch { error ->
                    if (error is CancellationException) throw error
                    latestActivity = null
                }
                .collect { observation ->
                    if (observation.source.lowercase(Locale.US) != GMS_ACTIVITY_SOURCE) return@collect
                    if (
                        latestActivity == null ||
                        !observation.capturedAt.isBefore(requireNotNull(latestActivity).capturedAt)
                    ) {
                        latestActivity = observation
                    }
                    samplingMachine?.onActivity(observation)?.let { applySamplingUpdate(it) }
                }
        }
    }

    private fun startProfileUpdates() {
        profileJob?.cancel()
        profileJob = serviceScope.launch {
            trackingStateStore.state
                .map { it.selectedProfile to it.highDetailUntil }
                .distinctUntilChanged()
                .drop(1)
                .collect { (profile, highDetailUntil) ->
                    samplingMachine?.selectProfile(
                        selectedProfile = profile,
                        now = Instant.now(),
                        highDetailUntil = highDetailUntil,
                    )?.let { applySamplingUpdate(it) }
                }
        }
        timeoutJob?.cancel()
        timeoutJob = serviceScope.launch {
            while (currentCoroutineContext().isActive) {
                delay(PROFILE_TICK_MILLIS)
                samplingMachine?.onTick(Instant.now())?.let { applySamplingUpdate(it) }
            }
        }
    }

    private suspend fun applySamplingUpdate(update: SamplingUpdate) {
        if (update.highDetailTimedOut) trackingStateStore.expireHighDetail()
        if (update.policyChanged) requestPolicy.value = update.snapshot.requestPolicy
    }

    private fun startNotificationUpdates() {
        notificationJob?.cancel()
        val session = activeSessionStore.current() ?: return
        val workFlow = runCatching {
            WorkManager.getInstance(this)
                .observeUniqueWork(UploadScheduler.UNIQUE_WORK_NAME)
        }.getOrElse { flowOf(emptyList()) }
        notificationJob = serviceScope.launch {
            combine(
                trackingStateStore.state,
                observationRepository.observePendingCount(session.serverScope),
                workFlow,
            ) { tracking, pending, workInfos ->
                TrackingNotificationState(
                    tracking = tracking,
                    pendingCount = pending,
                    syncState = syncState(pending, workInfos),
                )
            }.collect { state ->
                getSystemService(NotificationManager::class.java).notify(
                    TrackingNotifications.SERVICE_NOTIFICATION_ID,
                    TrackingNotifications.service(this@TrackingService, state),
                )
            }
        }
    }

    private suspend fun stopCaptureJobs() {
        availabilityJob?.cancelAndJoin()
        availabilityJob = null
        captureJob?.cancelAndJoin()
        captureJob = null
        activityJob?.cancelAndJoin()
        activityJob = null
        profileJob?.cancelAndJoin()
        profileJob = null
        timeoutJob?.cancelAndJoin()
        timeoutJob = null
        notificationJob?.cancelAndJoin()
        notificationJob = null
        latestActivity = null
    }

    private suspend fun blockWithoutCapture(
        code: String,
        message: String?,
        status: TrackingServiceStatus,
        canResumeDirectly: Boolean,
    ) {
        trackingStateStore.recordError(code, message, status)
        TrackingNotifications.showResume(
            context = this,
            message = message ?: "Open ParuTracker to resume location recording.",
            canResumeDirectly = canResumeDirectly,
        )
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED

    private fun syncState(pending: Int, workInfos: List<WorkInfo>): SyncNotificationState = when {
        workInfos.any { it.state == WorkInfo.State.RUNNING } -> SyncNotificationState.RUNNING
        workInfos.any {
            it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
        } -> SyncNotificationState.QUEUED
        pending > 0 && workInfos.any {
            it.state == WorkInfo.State.FAILED || it.state == WorkInfo.State.CANCELLED
        } -> SyncNotificationState.FAILED
        else -> SyncNotificationState.IDLE
    }

    private fun WorkManager.observeUniqueWork(name: String): Flow<List<WorkInfo>> = flow {
        while (currentCoroutineContext().isActive) {
            emit(
                runCatching {
                    getWorkInfosForUniqueWork(name).get(
                        WORK_QUERY_TIMEOUT_SECONDS,
                        java.util.concurrent.TimeUnit.SECONDS,
                    )
                }
                    .getOrDefault(emptyList()),
            )
            delay(WORK_STATUS_POLL_MILLIS)
        }
    }

    companion object {
        const val ACTION_START = "app.parutracker.action.START_TRACKING"
        const val ACTION_RECOVER = "app.parutracker.action.RECOVER_TRACKING"
        const val ACTION_PAUSE = "app.parutracker.action.PAUSE_TRACKING"
        private const val GMS_ACTIVITY_SOURCE = "gms"
        private const val ENGINE_RETRY_MILLIS = 30_000L
        private const val PROFILE_TICK_MILLIS = 15_000L
        private const val WORK_STATUS_POLL_MILLIS = 10_000L
        private const val WORK_QUERY_TIMEOUT_SECONDS = 5L
        private val INITIAL_POLICY = LocationRequestPolicy(
            intervalMillis = 60_000,
            minimumDistanceMetres = 25f,
            highAccuracy = false,
            requireFreshFix = true,
        )
        private val FallbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, TrackingService::class.java).setAction(ACTION_START),
            )
        }

        fun stop(context: Context) {
            val intent = Intent(context, TrackingService::class.java).setAction(ACTION_PAUSE)
            runCatching { context.startService(intent) }
                .onFailure {
                    FallbackScope.launch {
                        TrackingStateStore.create(context).pauseTracking()
                        context.stopService(intent)
                    }
                }
        }

        internal fun recover(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, TrackingService::class.java).setAction(ACTION_RECOVER),
            )
        }
    }
}
