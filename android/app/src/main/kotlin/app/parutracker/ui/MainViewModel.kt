package app.parutracker.ui

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.parutracker.BuildConfig
import app.parutracker.core.model.EnrollmentAction
import app.parutracker.core.model.EnrollmentReducer
import app.parutracker.core.model.EnrollmentStage
import app.parutracker.core.model.EnrollmentState
import app.parutracker.core.model.MainSection
import app.parutracker.core.model.NavigationAction
import app.parutracker.core.model.NavigationReducer
import app.parutracker.core.model.NavigationState
import app.parutracker.core.model.PermissionAction
import app.parutracker.core.model.PermissionFlowConfig
import app.parutracker.core.model.PermissionFlowState
import app.parutracker.core.model.PermissionReducer
import app.parutracker.core.model.PermissionSnapshot
import app.parutracker.core.network.DataState
import app.parutracker.core.network.MutationResult
import app.parutracker.data.auth.ActiveSessionStore
import app.parutracker.platform.FlavorCapabilities
import app.parutracker.service.TrackingService
import app.parutracker.service.TrackingStateStore
import app.parutracker.data.auth.EnrollmentRepository
import app.parutracker.data.auth.EnrollmentResult
import app.parutracker.data.auth.ServerConnectionResult
import app.parutracker.data.circles.CirclesRepository
import app.parutracker.data.control.ControlRepository
import app.parutracker.core.network.ConnectionFailure
import app.parutracker.feature.timeline.TimelineMember
import app.parutracker.sync.UploadScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MainUiState(
    val onboardingComplete: Boolean = false,
    val enrollment: EnrollmentState = EnrollmentState(),
    val permissions: PermissionFlowState,
    val navigation: NavigationState = NavigationState(),
    val providerName: String,
    val trackingEnabled: Boolean = false,
    val sharingEnabled: Boolean = false,
    val sharingControlAvailable: Boolean = false,
    val sharingUpdatePending: Boolean = false,
    val mapStyleUrl: String? = null,
    val geocoderAttribution: String? = null,
    val timelineMembers: List<TimelineMember> = emptyList(),
    val timelineTimezone: ZoneId = ZoneId.systemDefault(),
)

@HiltViewModel
class MainViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val appStateStore: AppStateStore,
    capabilities: FlavorCapabilities,
    @ApplicationContext private val applicationContext: Context,
    private val enrollmentRepository: EnrollmentRepository,
    private val uploadScheduler: UploadScheduler,
    private val trackingStateStore: TrackingStateStore,
    private val activeSessionStore: ActiveSessionStore,
    private val controlRepository: ControlRepository,
    private val circlesRepository: CirclesRepository,
) : ViewModel() {
    private val activeSession = activeSessionStore.current()
    private val sessionStatus = enrollmentRepository.activeSessionStatus()
    private val initialSection = savedStateHandle.get<String>(KEY_SECTION)
        ?.let { route -> MainSection.entries.firstOrNull { it.route == route } }
        ?: appStateStore.mainSection()

    private val _uiState = MutableStateFlow(
        MainUiState(
            onboardingComplete = savedStateHandle[KEY_ONBOARDED]
                ?: appStateStore.onboardingComplete(),
            permissions = PermissionFlowState(
                snapshot = PermissionSnapshot(sdkInt = Build.VERSION.SDK_INT),
                config = PermissionFlowConfig(
                    activityRecognitionAvailable = capabilities.activityRecognitionAvailable,
                ),
            ),
            navigation = NavigationState().let {
                NavigationReducer.reduce(it, NavigationAction.SelectSection(initialSection))
            },
            providerName = capabilities.locationProviderName,
            mapStyleUrl = sessionStatus?.mapStyleUrl,
            geocoderAttribution = sessionStatus?.geocoderAttribution,
            timelineMembers = activeSession?.let {
                listOf(TimelineMember(it.userId, "You"))
            }.orEmpty(),
        ),
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var householdContextJob: Job? = null
    private var sharingUpdateJob: Job? = null
    private var primaryCircleId: String? = null

    init {
        viewModelScope.launch {
            trackingStateStore.trackingEnabled.collect { enabled ->
                _uiState.update { it.copy(trackingEnabled = enabled) }
            }
        }
        if (_uiState.value.onboardingComplete && activeSession != null) {
            refreshHouseholdContext()
        }
    }

    fun dispatchEnrollment(action: EnrollmentAction) {
        val reduced = EnrollmentReducer.reduce(_uiState.value.enrollment, action)
        _uiState.update { state -> state.copy(enrollment = reduced) }
        when {
            action == EnrollmentAction.SubmitServer && reduced.isSubmitting -> {
                verifyServer()
            }
            action == EnrollmentAction.SubmitCredentials && reduced.isSubmitting -> {
                submitEnrollment()
            }
        }
    }

    private fun verifyServer() {
        val enrollment = _uiState.value.enrollment
        viewModelScope.launch {
            val result = enrollmentRepository.checkServer(
                serverInput = enrollment.serverInput,
                allowInsecureHttp = enrollment.allowInsecureHttp,
            )
            dispatchEnrollment(
                when (result) {
                    is ServerConnectionResult.Success -> EnrollmentAction.ServerVerified(
                        result.server.version,
                    )
                    is ServerConnectionResult.Connection ->
                        EnrollmentAction.ServerVerificationFailed(
                            result.failure.toEnrollmentError(),
                        )
                    is ServerConnectionResult.InvalidServer ->
                        EnrollmentAction.ServerVerificationFailed(
                            app.parutracker.core.model.EnrollmentError.INVALID_SERVER,
                        )
                    is ServerConnectionResult.HttpFailure ->
                        EnrollmentAction.ServerVerificationFailed(
                            app.parutracker.core.model.EnrollmentError.SERVER_UNREACHABLE,
                        )
                    ServerConnectionResult.IncompatibleServer ->
                        EnrollmentAction.ServerVerificationFailed(
                            app.parutracker.core.model.EnrollmentError.INCOMPATIBLE_SERVER,
                        )
                    ServerConnectionResult.ServerDisallowsHttp ->
                        EnrollmentAction.ServerVerificationFailed(
                            app.parutracker.core.model.EnrollmentError.SERVER_DISALLOWS_HTTP,
                        )
                },
            )
        }
    }

    private fun submitEnrollment() {
        val enrollment = _uiState.value.enrollment
        val serverUrl = enrollment.normalizedServerUrl ?: return
        viewModelScope.launch {
            val result = enrollmentRepository.enroll(
                serverInput = serverUrl,
                allowInsecureHttp = enrollment.allowInsecureHttp,
                code = enrollment.enrollmentCode,
                deviceName = enrollment.deviceName,
                appVersion = BuildConfig.VERSION_NAME,
            )
            dispatchEnrollment(
                when (result) {
                    is EnrollmentResult.Success -> EnrollmentAction.EnrollmentSucceeded
                    is EnrollmentResult.Connection -> EnrollmentAction.EnrollmentFailed(
                        result.failure.toEnrollmentError(),
                    )
                    is EnrollmentResult.InvalidServer -> EnrollmentAction.EnrollmentFailed(
                        app.parutracker.core.model.EnrollmentError.INVALID_SERVER,
                    )
                    is EnrollmentResult.InvalidInput -> EnrollmentAction.EnrollmentFailed(
                        if (result.reason == "invalid_enrollment_code") {
                            app.parutracker.core.model.EnrollmentError.INVALID_CODE
                        } else {
                            app.parutracker.core.model.EnrollmentError.MISSING_DEVICE_NAME
                        },
                    )
                    is EnrollmentResult.HttpFailure -> EnrollmentAction.EnrollmentFailed(
                        app.parutracker.core.model.EnrollmentError.ENROLLMENT_REJECTED,
                    )
                    EnrollmentResult.IncompatibleServer -> EnrollmentAction.EnrollmentFailed(
                        app.parutracker.core.model.EnrollmentError.INCOMPATIBLE_SERVER,
                    )
                    EnrollmentResult.ServerDisallowsHttp -> EnrollmentAction.EnrollmentFailed(
                        app.parutracker.core.model.EnrollmentError.SERVER_DISALLOWS_HTTP,
                    )
                },
            )
            if (result is EnrollmentResult.Success) {
                uploadScheduler.schedule()
                applySessionMetadata()
                refreshHouseholdContext()
            }
        }
    }

    private fun ConnectionFailure.toEnrollmentError(): app.parutracker.core.model.EnrollmentError =
        when (this) {
            ConnectionFailure.CertificateRejected ->
                app.parutracker.core.model.EnrollmentError.CERTIFICATE_REJECTED
            ConnectionFailure.InsecureHttpBlocked ->
                app.parutracker.core.model.EnrollmentError.SERVER_DISALLOWS_HTTP
            ConnectionFailure.HostUnreachable,
            is ConnectionFailure.Transport,
            is ConnectionFailure.InvalidPayload,
            -> app.parutracker.core.model.EnrollmentError.SERVER_UNREACHABLE
        }

    fun observePermissions(snapshot: PermissionSnapshot) {
        _uiState.update { state ->
            state.copy(
                permissions = PermissionReducer.reduce(
                    state.permissions,
                    PermissionAction.PermissionsObserved(snapshot),
                ),
            )
        }
    }

    fun skipPermission() {
        _uiState.update { state ->
            state.copy(
                permissions = PermissionReducer.reduce(
                    state.permissions,
                    PermissionAction.SkipCurrent,
                ),
            )
        }
    }

    fun continueViewOnly() {
        _uiState.update { state ->
            state.copy(
                permissions = PermissionReducer.reduce(
                    state.permissions,
                    PermissionAction.ContinueWithoutTracking,
                ),
            )
        }
    }

    fun finishOnboarding() {
        savedStateHandle[KEY_ONBOARDED] = true
        appStateStore.setOnboardingComplete(true)
        _uiState.update {
            it.copy(
                onboardingComplete = true,
                enrollment = EnrollmentReducer.reduce(
                    it.enrollment,
                    EnrollmentAction.PermissionsFinished,
                ),
            )
        }
    }

    fun selectSection(section: MainSection) {
        savedStateHandle[KEY_SECTION] = section.route
        appStateStore.setMainSection(section)
        _uiState.update {
            it.copy(
                navigation = NavigationReducer.reduce(
                    it.navigation,
                    NavigationAction.SelectSection(section),
                ),
            )
        }
        if (section == MainSection.TIMELINE || section == MainSection.SETTINGS) {
            refreshHouseholdContext()
        }
    }

    fun openDiagnostics() {
        _uiState.update {
            it.copy(
                navigation = NavigationReducer.reduce(
                    it.navigation,
                    NavigationAction.OpenDiagnostics,
                ),
            )
        }
    }

    fun closeDiagnostics() {
        _uiState.update {
            it.copy(
                navigation = NavigationReducer.reduce(it.navigation, NavigationAction.Back),
            )
        }
    }

    fun setTrackingEnabled(enabled: Boolean) {
        val hasLocation = ContextCompat.checkSelfPermission(
            applicationContext,
            android.Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                applicationContext,
                android.Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        val shouldEnable = enabled && hasLocation
        if (shouldEnable) {
            TrackingService.start(applicationContext)
        } else {
            TrackingService.stop(applicationContext)
        }
        _uiState.update { it.copy(trackingEnabled = shouldEnable) }
    }

    fun recordSharingEnabled(enabled: Boolean) {
        _uiState.update { it.copy(sharingEnabled = enabled) }
    }

    fun requestSharingEnabled(enabled: Boolean) {
        val circleId = primaryCircleId ?: return
        if (sharingUpdateJob?.isActive == true) return
        _uiState.update { it.copy(sharingUpdatePending = true) }
        sharingUpdateJob = viewModelScope.launch {
            when (circlesRepository.setSharing(circleId, enabled)) {
                is MutationResult.Success -> {
                    _uiState.update {
                        it.copy(
                            sharingEnabled = enabled,
                            sharingUpdatePending = false,
                        )
                    }
                }
                is MutationResult.Failure -> {
                    _uiState.update { it.copy(sharingUpdatePending = false) }
                }
            }
        }
    }

    fun resetEnrollment() {
        savedStateHandle[KEY_ONBOARDED] = false
        appStateStore.setOnboardingComplete(false)
        primaryCircleId = null
        householdContextJob?.cancel()
        _uiState.update {
            it.copy(
                onboardingComplete = false,
                enrollment = EnrollmentState(stage = EnrollmentStage.SERVER),
                trackingEnabled = false,
                sharingEnabled = false,
                sharingControlAvailable = false,
                sharingUpdatePending = false,
                mapStyleUrl = null,
                geocoderAttribution = null,
                timelineMembers = emptyList(),
                timelineTimezone = ZoneId.systemDefault(),
            )
        }
    }

    private fun applySessionMetadata() {
        val status = enrollmentRepository.activeSessionStatus()
        val session = activeSessionStore.current()
        _uiState.update {
            it.copy(
                mapStyleUrl = status?.mapStyleUrl,
                geocoderAttribution = status?.geocoderAttribution,
                timelineMembers = session?.let { active ->
                    listOf(TimelineMember(active.userId, "You"))
                }.orEmpty(),
            )
        }
    }

    private fun refreshHouseholdContext() {
        if (activeSessionStore.current() == null) return
        householdContextJob?.cancel()
        householdContextJob = viewModelScope.launch {
            val members = linkedMapOf<String, TimelineMember>()
            val identity = controlRepository.me().first { it !is DataState.Loading }
                .valueOrNull()
            identity?.user?.let { user ->
                members[user.id] = TimelineMember(user.id, user.displayName)
                _uiState.update {
                    it.copy(
                        timelineMembers = members.values.toList(),
                        timelineTimezone = user.timezone,
                    )
                }
            }
            val session = activeSessionStore.current()
            if (members.isEmpty() && session != null) {
                members[session.userId] = TimelineMember(session.userId, "You")
            }

            val circles = circlesRepository.circles(limit = MAX_HOUSEHOLD_MEMBERS)
                .first { it !is DataState.Loading }
                .valueOrNull()
            val primary = circles?.data?.firstOrNull()
            primaryCircleId = primary?.id
            _uiState.update {
                it.copy(
                    sharingEnabled = primary?.membership?.sharingEnabled ?: false,
                    sharingControlAvailable = primary != null,
                )
            }
            circles?.data.orEmpty().forEach { circle ->
                val page = circlesRepository.members(
                    circleId = circle.id,
                    limit = MAX_HOUSEHOLD_MEMBERS,
                ).first { it !is DataState.Loading }.valueOrNull()
                page?.data.orEmpty().forEach { member ->
                    members[member.user.id] = TimelineMember(
                        member.user.id,
                        member.user.displayName,
                    )
                }
            }
            _uiState.update { it.copy(timelineMembers = members.values.toList()) }
        }
    }

    private companion object {
        const val KEY_ONBOARDED = "onboarded"
        const val KEY_SECTION = "main_section"
        const val MAX_HOUSEHOLD_MEMBERS = 100
    }
}

private fun <T> DataState<T>.valueOrNull(): T? = when (this) {
    is DataState.Data -> value
    is DataState.Offline -> cachedValue
    DataState.Loading,
    is DataState.Error,
    -> null
}
