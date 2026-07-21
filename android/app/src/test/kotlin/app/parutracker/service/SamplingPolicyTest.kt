package app.parutracker.service

import app.parutracker.location.api.ActivityObservation
import app.parutracker.location.api.DetectedActivity
import java.time.Duration
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SamplingPolicyTest {
    private val start = Instant.parse("2026-07-21T12:00:00Z")

    @Test
    fun walkingAndVehicleRequireHysteresisAndRequestFreshFix() {
        val machine = AdaptiveSamplingStateMachine(startedAt = start)

        assertFalse(machine.onActivity(activity(DetectedActivity.WALKING, 0)).policyChanged)
        val walking = machine.onActivity(activity(DetectedActivity.WALKING, 10))
        assertEquals(MotionMode.WALKING, walking.snapshot.motionMode)
        assertEquals(25_000, walking.snapshot.requestPolicy.intervalMillis)
        assertTrue(walking.freshFixRequested)
        assertTrue(walking.snapshot.requestPolicy.requireFreshFix)

        assertFalse(machine.onActivity(activity(DetectedActivity.IN_VEHICLE, 20)).policyChanged)
        val vehicle = machine.onActivity(activity(DetectedActivity.IN_VEHICLE, 30))
        assertEquals(MotionMode.VEHICLE, vehicle.snapshot.motionMode)
        assertEquals(15_000, vehicle.snapshot.requestPolicy.intervalMillis)
        assertTrue(vehicle.freshFixRequested)
    }

    @Test
    fun contradictoryEvidenceResetsCandidateAndStillRelaxesOnlyAfterConfirmation() {
        val machine = AdaptiveSamplingStateMachine(startedAt = start)
        machine.onActivity(activity(DetectedActivity.WALKING, 0))
        machine.onActivity(activity(DetectedActivity.STILL, 10))
        assertFalse(machine.onActivity(activity(DetectedActivity.WALKING, 20)).policyChanged)
        assertEquals(MotionMode.UNKNOWN, machine.snapshot().motionMode)
        machine.onActivity(activity(DetectedActivity.WALKING, 30))
        assertEquals(MotionMode.WALKING, machine.snapshot().motionMode)

        machine.onActivity(activity(DetectedActivity.STILL, 40))
        machine.onActivity(activity(DetectedActivity.STILL, 50))
        assertEquals(MotionMode.WALKING, machine.snapshot().motionMode)
        val still = machine.onActivity(activity(DetectedActivity.STILL, 60))

        assertEquals(MotionMode.STILL, still.snapshot.motionMode)
        assertEquals(180_000, still.snapshot.requestPolicy.intervalMillis)
        assertEquals(100f, still.snapshot.requestPolicy.minimumDistanceMetres)
        assertFalse(still.freshFixRequested)
        assertFalse(still.snapshot.requestPolicy.requireFreshFix)
    }

    @Test
    fun speedCanTuneCadenceWithoutCreatingAnActivityResult() {
        val machine = AdaptiveSamplingStateMachine(startedAt = start)

        machine.onSpeed(8f, start)
        val vehicle = machine.onSpeed(8f, start.plusSeconds(10))

        assertEquals(MotionMode.VEHICLE, vehicle.snapshot.motionMode)
        assertTrue(vehicle.freshFixRequested)
    }

    @Test
    fun highDetailUsesTighterPoliciesAndReturnsToBalancedAtDeadline() {
        val config = AdaptiveSamplingConfig(highDetailTimeout = Duration.ofMinutes(5))
        val machine = AdaptiveSamplingStateMachine(
            config = config,
            initialProfile = SamplingProfile.HIGH_DETAIL,
            startedAt = start,
        )
        machine.onActivity(activity(DetectedActivity.WALKING, 0))
        val walking = machine.onActivity(activity(DetectedActivity.WALKING, 10))
        assertEquals(10_000, walking.snapshot.requestPolicy.intervalMillis)
        assertEquals(7.5f, walking.snapshot.requestPolicy.minimumDistanceMetres)

        val before = machine.onTick(start.plus(Duration.ofMinutes(5)).minusMillis(1))
        assertEquals(SamplingProfile.HIGH_DETAIL, before.snapshot.profile)
        val expired = machine.onTick(start.plus(Duration.ofMinutes(5)))

        assertTrue(expired.highDetailTimedOut)
        assertEquals(SamplingProfile.BALANCED, expired.snapshot.profile)
        assertEquals(25_000, expired.snapshot.requestPolicy.intervalMillis)
    }

    @Test
    fun expiredPersistedHighDetailProfileStartsBalanced() {
        val machine = AdaptiveSamplingStateMachine(
            initialProfile = SamplingProfile.HIGH_DETAIL,
            startedAt = start,
            highDetailUntil = start,
        )

        assertEquals(SamplingProfile.BALANCED, machine.snapshot().profile)
        assertEquals(60_000, machine.snapshot().requestPolicy.intervalMillis)
    }

    @Test
    fun defaultPoliciesStayInsideDocumentedBounds() {
        val config = AdaptiveSamplingConfig()
        val policies = listOf(
            config.balancedUnknown,
            config.balancedStill,
            config.balancedWalking,
            config.balancedVehicle,
            config.highDetailUnknown,
            config.highDetailWalking,
            config.highDetailVehicle,
        )

        assertTrue(policies.all { it.intervalMillis in 5_000..180_000 })
        assertTrue(policies.all { it.minimumDistanceMetres in 7.5f..100f })
    }

    private fun activity(type: DetectedActivity, seconds: Long) = ActivityObservation(
        activity = type,
        confidence = 90,
        capturedAt = start.plusSeconds(seconds),
        source = "gms",
    )
}
