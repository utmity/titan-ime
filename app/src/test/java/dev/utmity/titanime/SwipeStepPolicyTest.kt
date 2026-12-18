package dev.utmity.titanime

import dev.utmity.titanime.SwipeStepPolicy.Axis
import dev.utmity.titanime.SwipeStepPolicy.Steps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeStepPolicyTest {
    // Standard sensitivity: half a key pitch (50 units) per step.
    private fun policy() = SwipeStepPolicy(start = 40f, step = 50f)

    @Test fun belowStartThresholdEmitsNothing() {
        val policy = policy()
        assertNull(policy.add(20f, 0f))
        assertNull(policy.add(15f, 0f))
        assertFalse(policy.accepted)
    }

    @Test fun accumulatedDistanceSteps() {
        val policy = policy()
        assertNull(policy.add(30f, 0f))
        assertEquals(Steps(Axis.X, 1), policy.add(30f, 0f))
        assertTrue(policy.accepted)
    }

    @Test fun diagonalWaitsForDominantAxis() {
        val policy = policy()
        // 45/45 is past the start threshold but neither axis dominates.
        assertNull(policy.add(45f, 45f))
        assertFalse(policy.accepted)
        // More horizontal movement locks X; the vertical part is discarded.
        assertEquals(Steps(Axis.X, 1), policy.add(30f, 0f))
    }

    @Test fun verticalAxisLocksAndIgnoresHorizontal() {
        val policy = policy()
        assertEquals(Steps(Axis.Y, 1), policy.add(0f, 60f))
        assertNull(policy.add(200f, 0f))
        assertEquals(Steps(Axis.Y, 1), policy.add(0f, 50f))
    }

    @Test fun remainderCarriesOver() {
        val policy = policy()
        assertEquals(Steps(Axis.X, 1), policy.add(90f, 0f))
        // 40 remainder + 20 = one more step.
        assertEquals(Steps(Axis.X, 1), policy.add(20f, 0f))
    }

    @Test fun reversalCancelsRemainderFirst() {
        val policy = policy()
        assertEquals(Steps(Axis.X, 1), policy.add(90f, 0f))
        // -30 only eats into the +40 remainder.
        assertNull(policy.add(-30f, 0f))
        // -70 more: remainder +10 - 70 = -60, one step back.
        assertEquals(Steps(Axis.X, -1), policy.add(-70f, 0f))
    }

    @Test fun perSampleCapDropsExcess() {
        val policy = policy()
        // 400 units would be 8 steps; capped at 4, excess dropped.
        assertEquals(Steps(Axis.X, 4), policy.add(400f, 0f))
        assertNull(policy.add(10f, 0f))
    }

    @Test fun perGestureCapStopsEmitting() {
        val policy = SwipeStepPolicy(start = 40f, step = 50f,
            capPerSample = 4, capPerGesture = 6)
        assertEquals(Steps(Axis.X, 4), policy.add(200f, 0f))
        assertEquals(Steps(Axis.X, 2), policy.add(200f, 0f))
        assertNull(policy.add(200f, 0f))
    }

    @Test fun wildDeltaIsClamped() {
        val policy = policy()
        // A 10000-unit jump is clamped to 400 before stepping (cap 4).
        assertEquals(Steps(Axis.X, 4), policy.add(10000f, 0f))
    }

    @Test fun nonFiniteDeltaIgnored() {
        val policy = policy()
        assertNull(policy.add(Float.NaN, 0f))
        assertNull(policy.add(0f, Float.POSITIVE_INFINITY))
        assertFalse(policy.accepted)
    }

    @Test fun resetClearsAxisAndRemainder() {
        val policy = policy()
        assertEquals(Steps(Axis.X, 1), policy.add(90f, 0f))
        policy.reset()
        assertFalse(policy.accepted)
        // Vertical movement can lock a fresh axis after reset.
        assertEquals(Steps(Axis.Y, -1), policy.add(0f, -60f))
    }

    // Velocity amplification: max gain 3, primed at t=0.
    private fun velocityPolicy(maxGain: Float = 3f) =
        SwipeStepPolicy(start = 40f, step = 50f, maxVelocityGain = maxGain)
            .also { it.prime(0L) }

    @Test fun fastFlickMovesFurtherThanSameDistanceSlow() {
        // 50 units in 16ms is a flick: gain 3, three steps.
        assertEquals(Steps(Axis.X, 3), velocityPolicy().add(50f, 0f, 16L))
        // The same 50 units over 200ms is deliberate tracing: 1:1.
        assertEquals(Steps(Axis.X, 1), velocityPolicy().add(50f, 0f, 200L))
    }

    @Test fun mediumSpeedGetsPartialGain() {
        // 50 units in 50ms = 1000 units/sec, gain 2.2, two steps.
        assertEquals(Steps(Axis.X, 2), velocityPolicy().add(50f, 0f, 50L))
    }

    @Test fun velocityGainIsCappedBySetting() {
        assertEquals(Steps(Axis.X, 2), velocityPolicy(2f).add(50f, 0f, 16L))
        assertEquals(Steps(Axis.X, 1), velocityPolicy(1f).add(50f, 0f, 16L))
    }

    @Test fun pauseForgetsSpeed() {
        val policy = velocityPolicy()
        assertEquals(Steps(Axis.X, 3), policy.add(50f, 0f, 16L))
        // 300ms later the flick's gain no longer applies.
        assertEquals(Steps(Axis.X, 1), policy.add(50f, 0f, 316L))
    }

    @Test fun speedIsSmoothedNotInstant() {
        val policy = velocityPolicy()
        assertNull(policy.add(25f, 0f, 100L))
        // One fast sample after slow tracing only partly raises the gain:
        // smoothed speed gives one step, instant speed would give two.
        assertEquals(Steps(Axis.X, 1), policy.add(25f, 0f, 116L))
    }

    @Test fun noTimestampKeepsLegacyBehaviour() {
        val policy = SwipeStepPolicy(start = 40f, step = 50f, maxVelocityGain = 3f)
        assertEquals(Steps(Axis.X, 1), policy.add(90f, 0f))
    }

    @Test fun sensitivityPercentMigrationAndClamp() {
        assertEquals(140, SwipeStepPolicy.sensitivityPercent("high"))
        assertEquals(100, SwipeStepPolicy.sensitivityPercent("standard"))
        assertEquals(70, SwipeStepPolicy.sensitivityPercent("low"))
        assertEquals(120, SwipeStepPolicy.sensitivityPercent("120"))
        assertEquals(120, SwipeStepPolicy.sensitivityPercent("123"))
        assertEquals(50, SwipeStepPolicy.sensitivityPercent("10"))
        assertEquals(200, SwipeStepPolicy.sensitivityPercent("999"))
        assertEquals(100, SwipeStepPolicy.sensitivityPercent("bogus"))
        assertEquals(100, SwipeStepPolicy.sensitivityPercent(null))
    }

    @Test fun stepForSensitivityPercent() {
        assertEquals(50f, SwipeStepPolicy.stepForSensitivity(100), 0.01f)
        assertEquals(25f, SwipeStepPolicy.stepForSensitivity(200), 0.01f)
        assertEquals(100f, SwipeStepPolicy.stepForSensitivity(50), 0.01f)
    }

    @Test fun accelerationGainLevels() {
        assertEquals(1f, SwipeStepPolicy.accelerationGain("none"), 0.01f)
        assertEquals(1.6f, SwipeStepPolicy.accelerationGain("weak"), 0.01f)
        assertEquals(2.2f, SwipeStepPolicy.accelerationGain("standard"), 0.01f)
        assertEquals(3f, SwipeStepPolicy.accelerationGain("strong"), 0.01f)
        assertEquals(2.2f, SwipeStepPolicy.accelerationGain(null), 0.01f)
    }
}
