package app.parutracker.service

import app.parutracker.location.api.ActivityObservation
import app.parutracker.location.api.DetectedActivity
import app.parutracker.location.api.LocationRequestPolicy
import java.time.Duration
import java.time.Instant

enum class SamplingProfile {
    BALANCED,
    HIGH_DETAIL,
}

enum class MotionMode {
    UNKNOWN,
    STILL,
    WALKING,
    VEHICLE,
}

data class AdaptiveSamplingConfig(
    val balancedUnknown: LocationRequestPolicy = LocationRequestPolicy(60_000, 25f, false),
    val balancedStill: LocationRequestPolicy = LocationRequestPolicy(180_000, 100f, false),
    val balancedWalking: LocationRequestPolicy = LocationRequestPolicy(25_000, 15f, true),
    val balancedVehicle: LocationRequestPolicy = LocationRequestPolicy(15_000, 30f, true),
    val highDetailUnknown: LocationRequestPolicy = LocationRequestPolicy(10_000, 10f, true),
    val highDetailWalking: LocationRequestPolicy = LocationRequestPolicy(10_000, 7.5f, true),
    val highDetailVehicle: LocationRequestPolicy = LocationRequestPolicy(5_000, 20f, true),
    val highDetailTimeout: Duration = Duration.ofMinutes(30),
    val motionConfirmations: Int = 2,
    val stillConfirmations: Int = 3,
    val minimumActivityConfidence: Int = 60,
) {
    init {
        require(!highDetailTimeout.isZero && !highDetailTimeout.isNegative)
        require(motionConfirmations >= 2)
        require(stillConfirmations >= motionConfirmations)
        require(minimumActivityConfidence in 0..100)
    }
}

data class SamplingSnapshot(
    val profile: SamplingProfile,
    val motionMode: MotionMode,
    val requestPolicy: LocationRequestPolicy,
    val highDetailUntil: Instant?,
)

data class SamplingUpdate(
    val snapshot: SamplingSnapshot,
    val policyChanged: Boolean,
    val freshFixRequested: Boolean,
    val highDetailTimedOut: Boolean = false,
)

class AdaptiveSamplingStateMachine(
    private val config: AdaptiveSamplingConfig = AdaptiveSamplingConfig(),
    initialProfile: SamplingProfile = SamplingProfile.BALANCED,
    startedAt: Instant = Instant.EPOCH,
    highDetailUntil: Instant? = null,
) {
    private var profile = initialProfile
    private var motionMode = MotionMode.UNKNOWN
    private var expiry = highDetailUntil
    private var candidate: MotionMode? = null
    private var candidateCount = 0
    private var lastActivityAt: Instant? = null
    private var lastSpeedAt: Instant? = null
    private var requestPolicy: LocationRequestPolicy

    init {
        if (profile == SamplingProfile.HIGH_DETAIL) {
            expiry = expiry ?: startedAt.plus(config.highDetailTimeout)
            if (!requireNotNull(expiry).isAfter(startedAt)) {
                profile = SamplingProfile.BALANCED
                expiry = null
            }
        } else {
            expiry = null
        }
        requestPolicy = policyFor(profile, motionMode).copy(requireFreshFix = true)
    }

    @Synchronized
    fun snapshot(): SamplingSnapshot =
        SamplingSnapshot(profile, motionMode, requestPolicy, expiry)

    @Synchronized
    fun selectProfile(
        selectedProfile: SamplingProfile,
        now: Instant,
        highDetailUntil: Instant? = null,
    ): SamplingUpdate {
        val oldPolicy = requestPolicy
        var timedOut = false
        profile = selectedProfile
        expiry = if (selectedProfile == SamplingProfile.HIGH_DETAIL) {
            (highDetailUntil ?: now.plus(config.highDetailTimeout)).also {
                if (!it.isAfter(now)) {
                    profile = SamplingProfile.BALANCED
                    timedOut = true
                }
            }.takeIf { profile == SamplingProfile.HIGH_DETAIL }
        } else {
            null
        }
        val fresh = profile == SamplingProfile.HIGH_DETAIL &&
            oldPolicy != policyFor(profile, motionMode)
        requestPolicy = policyFor(profile, motionMode).copy(requireFreshFix = fresh)
        return update(
            oldPolicy = oldPolicy,
            freshFix = fresh,
            timedOut = timedOut,
        )
    }

    @Synchronized
    fun onActivity(observation: ActivityObservation): SamplingUpdate {
        val timeoutUpdate = applyTimeout(observation.capturedAt)
        if (
            observation.confidence < config.minimumActivityConfidence ||
            observation.capturedAt.isBefore(lastActivityAt ?: Instant.MIN)
        ) {
            return timeoutUpdate
        }
        lastActivityAt = observation.capturedAt
        val candidateMode = when (observation.activity) {
            DetectedActivity.STILL -> MotionMode.STILL
            DetectedActivity.WALKING,
            DetectedActivity.RUNNING,
            DetectedActivity.ON_BICYCLE,
            -> MotionMode.WALKING
            DetectedActivity.IN_VEHICLE -> MotionMode.VEHICLE
            DetectedActivity.UNKNOWN -> MotionMode.UNKNOWN
        }
        return applyEvidence(candidateMode, observation.capturedAt, timeoutUpdate)
    }

    @Synchronized
    fun onSpeed(speedMetresPerSecond: Float?, observedAt: Instant): SamplingUpdate {
        val timeoutUpdate = applyTimeout(observedAt)
        if (
            speedMetresPerSecond == null ||
            !speedMetresPerSecond.isFinite() ||
            speedMetresPerSecond < 0f ||
            observedAt.isBefore(lastSpeedAt ?: Instant.MIN)
        ) {
            return timeoutUpdate
        }
        lastSpeedAt = observedAt
        val candidateMode = when {
            speedMetresPerSecond < 0.5f -> MotionMode.STILL
            speedMetresPerSecond <= 3.0f -> MotionMode.WALKING
            speedMetresPerSecond >= 6.0f -> MotionMode.VEHICLE
            else -> MotionMode.UNKNOWN
        }
        return applyEvidence(candidateMode, observedAt, timeoutUpdate)
    }

    @Synchronized
    fun onTick(now: Instant): SamplingUpdate = applyTimeout(now)

    private fun applyEvidence(
        evidence: MotionMode,
        observedAt: Instant,
        timeoutUpdate: SamplingUpdate,
    ): SamplingUpdate {
        if (evidence == MotionMode.UNKNOWN) {
            candidate = null
            candidateCount = 0
            return timeoutUpdate
        }
        if (evidence == motionMode) {
            candidate = null
            candidateCount = 0
            return timeoutUpdate
        }
        if (candidate == evidence) {
            candidateCount += 1
        } else {
            candidate = evidence
            candidateCount = 1
        }
        val confirmations = if (evidence == MotionMode.STILL) {
            config.stillConfirmations
        } else {
            config.motionConfirmations
        }
        if (candidateCount < confirmations) return timeoutUpdate

        val oldPolicy = requestPolicy
        motionMode = evidence
        candidate = null
        candidateCount = 0
        val fresh = motionMode != MotionMode.STILL
        requestPolicy = policyFor(profile, motionMode).copy(requireFreshFix = fresh)
        return update(
            oldPolicy = oldPolicy,
            freshFix = fresh,
            timedOut = timeoutUpdate.highDetailTimedOut,
        )
    }

    private fun applyTimeout(now: Instant): SamplingUpdate {
        val oldPolicy = requestPolicy
        val timedOut = profile == SamplingProfile.HIGH_DETAIL &&
            expiry?.let { !it.isAfter(now) } == true
        if (timedOut) {
            profile = SamplingProfile.BALANCED
            expiry = null
            requestPolicy = policyFor(profile, motionMode)
        }
        return update(oldPolicy, freshFix = false, timedOut = timedOut)
    }

    private fun update(
        oldPolicy: LocationRequestPolicy,
        freshFix: Boolean,
        timedOut: Boolean,
    ) = SamplingUpdate(
        snapshot = SamplingSnapshot(profile, motionMode, requestPolicy, expiry),
        policyChanged = oldPolicy != requestPolicy,
        freshFixRequested = freshFix,
        highDetailTimedOut = timedOut,
    )

    private fun policyFor(
        selectedProfile: SamplingProfile,
        mode: MotionMode,
    ): LocationRequestPolicy = when (selectedProfile) {
        SamplingProfile.BALANCED -> when (mode) {
            MotionMode.UNKNOWN -> config.balancedUnknown
            MotionMode.STILL -> config.balancedStill
            MotionMode.WALKING -> config.balancedWalking
            MotionMode.VEHICLE -> config.balancedVehicle
        }
        SamplingProfile.HIGH_DETAIL -> when (mode) {
            MotionMode.UNKNOWN -> config.highDetailUnknown
            MotionMode.STILL -> config.balancedStill
            MotionMode.WALKING -> config.highDetailWalking
            MotionMode.VEHICLE -> config.highDetailVehicle
        }
    }
}
