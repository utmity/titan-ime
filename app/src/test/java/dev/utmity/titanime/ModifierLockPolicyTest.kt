package dev.utmity.titanime

import dev.utmity.titanime.ModifierLockPolicy.Modifier
import dev.utmity.titanime.ModifierLockPolicy.PhysicalKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModifierLockPolicyTest {
    private val shift = PhysicalKey(1, 59, 42)
    private val rightShift = PhysicalKey(1, 60, 54)
    private val alt = PhysicalKey(1, 57, 56)
    private val letter = PhysicalKey(1, 29, 30)

    private fun ModifierLockPolicy.tap(key: PhysicalKey, modifier: Modifier?, at: Long): Boolean {
        onDown(key, at, 0, modifier)
        return onUp(key, at, canceled = false)
    }

    @Test fun tapLocksAndSecondTapUnlocks() {
        val policy = ModifierLockPolicy()
        assertTrue(policy.tap(shift, Modifier.SHIFT, 100))
        assertTrue(policy.isLocked(Modifier.SHIFT))
        assertTrue(policy.tap(shift, Modifier.SHIFT, 200))
        assertFalse(policy.isLocked(Modifier.SHIFT))
    }

    @Test fun chordDoesNotLock() {
        val policy = ModifierLockPolicy()
        policy.onDown(shift, 100, 0, Modifier.SHIFT)
        policy.onDown(letter, 110, 0, null)
        assertFalse(policy.onUp(shift, 100, canceled = false))
        assertFalse(policy.isLocked(Modifier.SHIFT))
    }

    @Test fun ownRepeatsStillCountAsTap() {
        val policy = ModifierLockPolicy()
        policy.onDown(shift, 100, 0, Modifier.SHIFT)
        policy.onDown(shift, 100, 1, Modifier.SHIFT)
        policy.onDown(shift, 100, 2, Modifier.SHIFT)
        assertTrue(policy.onUp(shift, 100, canceled = false))
        assertTrue(policy.isLocked(Modifier.SHIFT))
    }

    @Test fun orphanRepeatNeverCreatesCandidate() {
        val policy = ModifierLockPolicy()
        policy.onDown(shift, 100, 3, Modifier.SHIFT)
        assertFalse(policy.onUp(shift, 100, canceled = false))
        assertFalse(policy.isLocked(Modifier.SHIFT))
    }

    @Test fun otherKeyRepeatDisqualifiesTap() {
        val policy = ModifierLockPolicy()
        policy.onDown(shift, 100, 0, Modifier.SHIFT)
        policy.onDown(letter, 90, 5, null)
        assertFalse(policy.onUp(shift, 100, canceled = false))
        assertFalse(policy.isLocked(Modifier.SHIFT))
    }

    @Test fun chordWhileLockedKeepsLock() {
        val policy = ModifierLockPolicy()
        policy.tap(shift, Modifier.SHIFT, 100)
        policy.onDown(shift, 200, 0, Modifier.SHIFT)
        policy.onDown(letter, 210, 0, null)
        assertFalse(policy.onUp(shift, 200, canceled = false))
        assertTrue(policy.isLocked(Modifier.SHIFT))
    }

    @Test fun locksAreIndependent() {
        val policy = ModifierLockPolicy()
        policy.tap(shift, Modifier.SHIFT, 100)
        policy.tap(alt, Modifier.ALT, 200)
        assertEquals(listOf(Modifier.SHIFT, Modifier.ALT), policy.lockedModifiers())
        policy.tap(shift, Modifier.SHIFT, 300)
        assertFalse(policy.isLocked(Modifier.SHIFT))
        assertTrue(policy.isLocked(Modifier.ALT))
    }

    @Test fun overlappingModifiersBothBecomeChords() {
        val policy = ModifierLockPolicy()
        policy.onDown(shift, 100, 0, Modifier.SHIFT)
        policy.onDown(alt, 110, 0, Modifier.ALT)
        assertFalse(policy.onUp(shift, 100, canceled = false))
        assertFalse(policy.onUp(alt, 110, canceled = false))
        assertFalse(policy.anyLocked())
    }

    @Test fun disabledModifierOrFnDownDisqualifiesTap() {
        val policy = ModifierLockPolicy()
        policy.onDown(shift, 100, 0, Modifier.SHIFT)
        // A disabled modifier or Fn arrives with modifier == null.
        policy.onDown(alt, 110, 0, null)
        assertFalse(policy.onUp(shift, 100, canceled = false))
        assertFalse(policy.isLocked(Modifier.SHIFT))
    }

    @Test fun anotherModifierAlreadyHeldDisqualifiesTap() {
        val policy = ModifierLockPolicy()
        policy.onDown(shift, 100, 0, Modifier.SHIFT, anotherModifierHeld = true)
        assertFalse(policy.onUp(shift, 100, canceled = false))
        assertFalse(policy.isLocked(Modifier.SHIFT))
    }

    @Test fun canceledUpDoesNotToggle() {
        val policy = ModifierLockPolicy()
        policy.onDown(shift, 100, 0, Modifier.SHIFT)
        assertFalse(policy.onUp(shift, 100, canceled = true))
        assertFalse(policy.isLocked(Modifier.SHIFT))
    }

    @Test fun staleUpDoesNotRemoveNewPress() {
        val policy = ModifierLockPolicy()
        policy.onDown(shift, 200, 0, Modifier.SHIFT)
        assertFalse(policy.onUp(shift, 100, canceled = false))
        assertTrue(policy.onUp(shift, 200, canceled = false))
        assertTrue(policy.isLocked(Modifier.SHIFT))
    }

    @Test fun leftAndRightShareOneLock() {
        val policy = ModifierLockPolicy()
        policy.tap(shift, Modifier.SHIFT, 100)
        policy.tap(rightShift, Modifier.SHIFT, 200)
        assertFalse(policy.isLocked(Modifier.SHIFT))
    }

    @Test fun clearDropsLockAndPendingTap() {
        val policy = ModifierLockPolicy()
        policy.tap(shift, Modifier.SHIFT, 100)
        policy.onDown(alt, 200, 0, Modifier.ALT)
        policy.clear()
        assertFalse(policy.anyLocked())
        assertFalse(policy.onUp(alt, 200, canceled = false))
        assertFalse(policy.isLocked(Modifier.ALT))
    }

    @Test fun otherActionDisqualifiesTap() {
        val policy = ModifierLockPolicy()
        policy.onDown(shift, 100, 0, Modifier.SHIFT)
        policy.onOtherAction()
        assertFalse(policy.onUp(shift, 100, canceled = false))
        assertFalse(policy.isLocked(Modifier.SHIFT))
    }
}
