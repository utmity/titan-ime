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
}
