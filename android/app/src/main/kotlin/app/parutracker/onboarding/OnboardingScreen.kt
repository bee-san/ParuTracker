package app.parutracker.onboarding

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import app.parutracker.core.designsystem.SectionHeading
import app.parutracker.core.model.EnrollmentAction
import app.parutracker.core.model.EnrollmentError
import app.parutracker.core.model.EnrollmentStage
import app.parutracker.core.model.EnrollmentState
import app.parutracker.core.model.LocationGrant
import app.parutracker.core.model.PermissionGrant
import app.parutracker.core.model.PermissionFlowState
import app.parutracker.core.model.PermissionStep
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingScreen(
    enrollment: EnrollmentState,
    permissions: PermissionFlowState,
    onEnrollmentAction: (EnrollmentAction) -> Unit,
    onPermissionsObserved: (app.parutracker.core.model.PermissionSnapshot) -> Unit,
    onSkipPermission: () -> Unit,
    onContinueViewOnly: () -> Unit,
    onFinished: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as Activity
    val lifecycleOwner = LocalLifecycleOwner.current
    val permissionHistory = remember(context) { PermissionRequestHistory(context) }
    var qrFeedback by rememberSaveable { mutableStateOf<String?>(null) }
    var qrFeedbackIsError by rememberSaveable { mutableStateOf(false) }
    var foregroundLocationDemo by rememberSaveable {
        mutableStateOf(ForegroundLocationDemoState.IDLE)
    }
    val foregroundLocationProbe = remember(context) {
        ForegroundLocationProbe(context) { result ->
            val event = when (result) {
                ForegroundLocationProbe.Result.OBSERVED ->
                    ForegroundLocationDemoEvent.LOCATION_OBSERVED
                ForegroundLocationProbe.Result.PERMISSION_MISSING ->
                    ForegroundLocationDemoEvent.PERMISSION_MISSING
                ForegroundLocationProbe.Result.PROVIDER_UNAVAILABLE ->
                    ForegroundLocationDemoEvent.PROVIDER_UNAVAILABLE
                ForegroundLocationProbe.Result.TIMED_OUT ->
                    ForegroundLocationDemoEvent.TIMED_OUT
                ForegroundLocationProbe.Result.FAILED ->
                    ForegroundLocationDemoEvent.FAILED
            }
            foregroundLocationDemo = ForegroundLocationDemoReducer.reduce(
                foregroundLocationDemo,
                event,
            )
        }
    }

    fun refreshPermissions() {
        onPermissionsObserved(
            readPermissionSnapshot(
                context,
                permissions.config.activityRecognitionAvailable,
                permissionHistory,
            ),
        )
    }

    val settingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { refreshPermissions() }
    val qrScannerLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        when (val parsed = EnrollmentQrPayloadParser.parse(result.contents)) {
            is EnrollmentQrParseResult.Valid -> {
                onEnrollmentAction(EnrollmentAction.ServerChanged(parsed.payload.serverUrl))
                onEnrollmentAction(EnrollmentAction.CodeChanged(parsed.payload.enrollmentCode))
                qrFeedbackIsError = false
                qrFeedback = if (parsed.payload.requiresInsecureHttpApproval) {
                    "QR code loaded. Review and approve insecure HTTP before connecting."
                } else {
                    "QR code loaded. Test the server connection to continue."
                }
            }
            is EnrollmentQrParseResult.Invalid -> {
                if (result.contents != null) {
                    qrFeedbackIsError = true
                    qrFeedback = parsed.error.userMessage()
                }
            }
        }
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            qrScannerLauncher.launch(enrollmentScanOptions())
        } else {
            qrFeedbackIsError = true
            qrFeedback = "Camera access is required to scan an enrollment QR code."
        }
    }
    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { refreshPermissions() }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { refreshPermissions() }

    fun scanEnrollmentQr() {
        when {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA,
            ) == PackageManager.PERMISSION_GRANTED -> {
                qrScannerLauncher.launch(enrollmentScanOptions())
            }
            permissionHistory.wasRequested(Manifest.permission.CAMERA) &&
                !ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.CAMERA,
                ) -> {
                qrFeedbackIsError = true
                qrFeedback = "Camera access is blocked. Enable it in app settings, then scan again."
                settingsLauncher.launch(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        "package:${activity.packageName}".toUri(),
                    ),
                )
            }
            else -> {
                permissionHistory.markRequested(Manifest.permission.CAMERA)
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> refreshPermissions()
                Lifecycle.Event.ON_PAUSE -> {
                    if (foregroundLocationDemo == ForegroundLocationDemoState.CAPTURING) {
                        foregroundLocationProbe.cancel()
                        foregroundLocationDemo = ForegroundLocationDemoReducer.reduce(
                            foregroundLocationDemo,
                            ForegroundLocationDemoEvent.FAILED,
                        )
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(foregroundLocationProbe, permissions.currentStep) {
        if (permissions.currentStep != PermissionStep.BACKGROUND_LOCATION) {
            foregroundLocationProbe.cancel()
        }
        onDispose { foregroundLocationProbe.cancel() }
    }

    val canGoBack = enrollment.stage !in setOf(
        EnrollmentStage.WELCOME,
        EnrollmentStage.COMPLETE,
    )
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ParuTracker") },
                navigationIcon = {
                    if (canGoBack && enrollment.stage != EnrollmentStage.PERMISSIONS) {
                        IconButton(onClick = { onEnrollmentAction(EnrollmentAction.Back) }) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back",
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            when (enrollment.stage) {
                EnrollmentStage.WELCOME -> WelcomeStep(
                    onBegin = { onEnrollmentAction(EnrollmentAction.Begin) },
                )
                EnrollmentStage.SERVER -> ServerStep(
                    state = enrollment,
                    dispatch = onEnrollmentAction,
                    onScanQr = ::scanEnrollmentQr,
                    qrFeedback = qrFeedback,
                    qrFeedbackIsError = qrFeedbackIsError,
                )
                EnrollmentStage.CREDENTIALS -> CredentialsStep(enrollment, onEnrollmentAction)
                EnrollmentStage.PERMISSIONS -> PermissionStep(
                    state = permissions,
                    foregroundLocationDemo = foregroundLocationDemo,
                    requestCurrent = {
                        if (
                            permissions.currentStep == PermissionStep.BACKGROUND_LOCATION &&
                            !ForegroundLocationDemoReducer.canOpenBackgroundLocationSettings(
                                foregroundLocationDemo,
                            )
                        ) {
                            foregroundLocationDemo = ForegroundLocationDemoReducer.reduce(
                                foregroundLocationDemo,
                                ForegroundLocationDemoEvent.START,
                            )
                            foregroundLocationProbe.start()
                        } else if (permissions.currentPermissionBlocked()) {
                            settingsLauncher.launch(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    "package:${activity.packageName}".toUri(),
                                ),
                            )
                        } else {
                            when (permissions.currentStep) {
                                PermissionStep.FOREGROUND_LOCATION -> locationLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_COARSE_LOCATION,
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                    ).also { permissionHistory.markRequested(*it) },
                                )
                                PermissionStep.NOTIFICATIONS -> {
                                    permissionHistory.markRequested(
                                        Manifest.permission.POST_NOTIFICATIONS,
                                    )
                                    permissionLauncher.launch(
                                        Manifest.permission.POST_NOTIFICATIONS,
                                    )
                                }
                                PermissionStep.ACTIVITY_RECOGNITION -> {
                                    permissionHistory.markRequested(
                                        Manifest.permission.ACTIVITY_RECOGNITION,
                                    )
                                    permissionLauncher.launch(
                                        Manifest.permission.ACTIVITY_RECOGNITION,
                                    )
                                }
                                PermissionStep.BACKGROUND_LOCATION -> {
                                    permissionHistory.markRequested(
                                        Manifest.permission.ACCESS_BACKGROUND_LOCATION,
                                    )
                                    settingsLauncher.launch(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            "package:${activity.packageName}".toUri(),
                                        ),
                                    )
                                }
                                PermissionStep.COMPLETE -> onFinished()
                            }
                        }
                    },
                    onSkip = onSkipPermission,
                    onViewOnly = onContinueViewOnly,
                    onFinished = onFinished,
                )
                EnrollmentStage.COMPLETE -> Unit
            }
        }
    }
}

@Composable
private fun WelcomeStep(onBegin: () -> Unit) {
    Icon(
        imageVector = Icons.Rounded.Route,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
    )
    Text(
        text = "ParuTracker",
        style = MaterialTheme.typography.displaySmall,
        fontWeight = FontWeight.Bold,
    )
    Text(
        text = "Private location history and sharing on a server you control.",
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(12.dp))
    Button(onClick = onBegin, modifier = Modifier.fillMaxWidth()) {
        Text("Set up this device")
    }
    Text(
        text = "Sharing and recording stay off until you enable them.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ServerStep(
    state: EnrollmentState,
    dispatch: (EnrollmentAction) -> Unit,
    onScanQr: () -> Unit,
    qrFeedback: String?,
    qrFeedbackIsError: Boolean,
) {
    SectionHeading(
        title = "Connect to your server",
        supportingText = "Enter the address provided by your ParuTracker operator.",
    )
    OutlinedTextField(
        value = state.serverInput,
        onValueChange = { dispatch(EnrollmentAction.ServerChanged(it)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Server URL") },
        placeholder = { Text("https://tracker.example.com") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        isError = state.validationError in setOf(
            EnrollmentError.INVALID_SERVER,
            EnrollmentError.INSECURE_SERVER,
        ),
        supportingText = {
            when (state.validationError) {
                EnrollmentError.INVALID_SERVER -> Text("Enter a valid HTTP or HTTPS server URL.")
                EnrollmentError.INSECURE_SERVER -> Text("HTTP requires explicit approval below.")
                EnrollmentError.CERTIFICATE_REJECTED -> Text("The server certificate could not be verified.")
                EnrollmentError.SERVER_UNREACHABLE -> Text("The server could not be reached or returned invalid data.")
                EnrollmentError.INCOMPATIBLE_SERVER -> Text("This server does not support the ParuTracker v1 API.")
                EnrollmentError.SERVER_DISALLOWS_HTTP -> Text("This server does not permit insecure HTTP enrollment.")
                else -> Text("HTTPS is recommended, including behind Tailscale Serve.")
            }
        },
    )
    Row(modifier = Modifier.fillMaxWidth()) {
        Checkbox(
            checked = state.allowInsecureHttp,
            onCheckedChange = { dispatch(EnrollmentAction.AllowInsecureChanged(it)) },
        )
        Column(modifier = Modifier.padding(top = 10.dp)) {
            Text("Allow insecure HTTP")
            Text(
                "Only use on a trusted private network.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
    OutlinedButton(
        onClick = onScanQr,
        modifier = Modifier.fillMaxWidth(),
        enabled = !state.isSubmitting,
    ) {
        Icon(Icons.Rounded.QrCodeScanner, contentDescription = null)
        Text("Scan enrollment QR", modifier = Modifier.padding(start = 8.dp))
    }
    qrFeedback?.let {
        Text(
            text = it,
            style = MaterialTheme.typography.bodySmall,
            color = if (qrFeedbackIsError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
    Button(
        onClick = { dispatch(EnrollmentAction.SubmitServer) },
        modifier = Modifier.fillMaxWidth(),
        enabled = !state.isSubmitting,
    ) {
        if (state.isSubmitting) {
            CircularProgressIndicator()
        } else {
            Icon(Icons.Rounded.Cloud, contentDescription = null)
            Text("Test connection", modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun CredentialsStep(
    state: EnrollmentState,
    dispatch: (EnrollmentAction) -> Unit,
) {
    SectionHeading(
        title = "Enroll this device",
        supportingText = listOfNotNull(
            state.normalizedServerUrl,
            state.serverVersion?.let { "Server $it" },
        ).joinToString(" · "),
    )
    OutlinedTextField(
        value = state.enrollmentCode,
        onValueChange = { dispatch(EnrollmentAction.CodeChanged(it)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("One-time code") },
        singleLine = true,
        isError = state.validationError == EnrollmentError.MISSING_CODE,
        supportingText = {
            when (state.validationError) {
                EnrollmentError.INVALID_CODE -> Text("Enter the complete one-time code.")
                EnrollmentError.ENROLLMENT_REJECTED -> Text("The code was rejected, expired, or already used.")
                else -> Unit
            }
        },
    )
    OutlinedTextField(
        value = state.deviceName,
        onValueChange = { dispatch(EnrollmentAction.DeviceNameChanged(it)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("Device name") },
        placeholder = { Text("Personal phone") },
        singleLine = true,
        isError = state.validationError == EnrollmentError.MISSING_DEVICE_NAME,
    )
    Text(
        text = "The code is exchanged once. Device credentials will be kept in Android secure storage.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(
        onClick = { dispatch(EnrollmentAction.SubmitCredentials) },
        modifier = Modifier.fillMaxWidth(),
        enabled = !state.isSubmitting,
    ) {
        if (state.isSubmitting) {
            CircularProgressIndicator()
        } else {
            Icon(Icons.Rounded.Security, contentDescription = null)
            Text("Enroll device", modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun PermissionStep(
    state: PermissionFlowState,
    foregroundLocationDemo: ForegroundLocationDemoState,
    requestCurrent: () -> Unit,
    onSkip: () -> Unit,
    onViewOnly: () -> Unit,
    onFinished: () -> Unit,
) {
    val content = when (state.currentStep) {
        PermissionStep.FOREGROUND_LOCATION -> Triple(
            "Location while using the app",
            "Precise location records useful paths. Approximate location is supported with reduced accuracy.",
            Icons.Rounded.LocationOn,
        )
        PermissionStep.NOTIFICATIONS -> Triple(
            "Tracking notification",
            "Android requires a visible notification while continuous recording is active.",
            Icons.Rounded.Notifications,
        )
        PermissionStep.ACTIVITY_RECOGNITION -> Triple(
            "Motion recognition",
            "Optional motion signals improve walking and driving labels. You can continue without them.",
            Icons.Rounded.Route,
        )
        PermissionStep.BACKGROUND_LOCATION -> Triple(
            "Background location",
            "Choose Allow all the time in Android settings so recording can continue when ParuTracker is minimized.",
            Icons.Rounded.Security,
        )
        PermissionStep.COMPLETE -> Triple(
            "Device ready",
            if (state.viewOnly) {
                "You can browse shared information. Recording remains off."
            } else {
                "Permissions are staged. Recording still remains off until you start it."
            },
            Icons.Rounded.CheckCircle,
        )
    }
    Icon(
        imageVector = content.third,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
    )
    SectionHeading(title = content.first, supportingText = content.second)

    if (state.currentStep == PermissionStep.COMPLETE) {
        Button(onClick = onFinished, modifier = Modifier.fillMaxWidth()) {
            Text("Open ParuTracker")
        }
    } else {
        if (state.currentStep == PermissionStep.BACKGROUND_LOCATION) {
            Text(
                text = foregroundLocationDemo.supportingMessage(),
                style = MaterialTheme.typography.bodySmall,
                color = if (foregroundLocationDemo.isFailure()) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        Button(
            onClick = requestCurrent,
            modifier = Modifier.fillMaxWidth(),
            enabled = foregroundLocationDemo != ForegroundLocationDemoState.CAPTURING,
        ) {
            if (
                state.currentStep == PermissionStep.BACKGROUND_LOCATION &&
                foregroundLocationDemo == ForegroundLocationDemoState.CAPTURING
            ) {
                CircularProgressIndicator()
            } else {
                Text(
                    when {
                        state.currentStep == PermissionStep.BACKGROUND_LOCATION &&
                            ForegroundLocationDemoReducer.canOpenBackgroundLocationSettings(
                                foregroundLocationDemo,
                            ) -> "Open Android settings"
                        state.currentStep == PermissionStep.BACKGROUND_LOCATION ->
                            "Test foreground location"
                        state.currentPermissionBlocked() -> "Open app settings"
                        else -> "Allow"
                    },
                )
            }
        }
        if (state.currentStep != PermissionStep.FOREGROUND_LOCATION) {
            OutlinedButton(onClick = onSkip, modifier = Modifier.fillMaxWidth()) {
                Text("Not now")
            }
        }
        TextButton(onClick = onViewOnly, modifier = Modifier.fillMaxWidth()) {
            Text("Continue in view-only mode")
        }
    }
}

private fun PermissionFlowState.currentPermissionBlocked(): Boolean = when (currentStep) {
    PermissionStep.FOREGROUND_LOCATION -> snapshot.foregroundLocation == LocationGrant.BLOCKED
    PermissionStep.NOTIFICATIONS -> snapshot.notifications == PermissionGrant.BLOCKED
    PermissionStep.ACTIVITY_RECOGNITION ->
        snapshot.activityRecognition == PermissionGrant.BLOCKED
    PermissionStep.BACKGROUND_LOCATION -> snapshot.backgroundLocation == PermissionGrant.BLOCKED
    PermissionStep.COMPLETE -> false
}

private fun enrollmentScanOptions(): ScanOptions = ScanOptions()
    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
    .setPrompt("Scan a ParuTracker enrollment QR code")
    .setBeepEnabled(false)
    .setOrientationLocked(false)

private fun EnrollmentQrPayloadError.userMessage(): String = when (this) {
    EnrollmentQrPayloadError.EMPTY -> "No QR code content was found."
    EnrollmentQrPayloadError.TOO_LARGE -> "This QR code is too large to be an enrollment code."
    EnrollmentQrPayloadError.INVALID_FORMAT -> "This is not a ParuTracker enrollment QR code."
    EnrollmentQrPayloadError.INVALID_SERVER -> "The QR code contains an invalid server address."
    EnrollmentQrPayloadError.INVALID_CODE -> "The QR code contains an invalid enrollment code."
}

private fun ForegroundLocationDemoState.supportingMessage(): String = when (this) {
    ForegroundLocationDemoState.IDLE ->
        "First confirm that ParuTracker can receive a location while this screen is open."
    ForegroundLocationDemoState.CAPTURING -> "Waiting for a foreground location..."
    ForegroundLocationDemoState.OBSERVED ->
        "Foreground location received. You can now continue to Android settings."
    ForegroundLocationDemoState.PERMISSION_MISSING ->
        "Foreground location permission is no longer available. Restore it and try again."
    ForegroundLocationDemoState.PROVIDER_UNAVAILABLE ->
        "Turn on device location, then try the foreground test again."
    ForegroundLocationDemoState.TIMED_OUT ->
        "No location was received. Move where the device has a clearer signal and try again."
    ForegroundLocationDemoState.FAILED ->
        "The foreground location test failed. Check device location and try again."
}

private fun ForegroundLocationDemoState.isFailure(): Boolean = this in setOf(
    ForegroundLocationDemoState.PERMISSION_MISSING,
    ForegroundLocationDemoState.PROVIDER_UNAVAILABLE,
    ForegroundLocationDemoState.TIMED_OUT,
    ForegroundLocationDemoState.FAILED,
)
