package dev.utmity.titanime

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CandidateNavigationPolicyTest {
    @Test fun defaultMappingUsesJAndK() {
        assertEquals(CandidateStep.NEXT, CandidateNavigationPolicy.step(KeyEvent.KEYCODE_J, true, false, false))
        assertEquals(CandidateStep.PREVIOUS, CandidateNavigationPolicy.step(KeyEvent.KEYCODE_K, true, false, false))
        assertNull(CandidateNavigationPolicy.step(KeyEvent.KEYCODE_H, true, false, false))
        assertNull(CandidateNavigationPolicy.step(KeyEvent.KEYCODE_L, true, false, false))
    }

    @Test fun jkSegmentProfileSwapsToHAndL() {
        assertEquals(CandidateStep.PREVIOUS, CandidateNavigationPolicy.step(KeyEvent.KEYCODE_H, true, false, true))
        assertEquals(CandidateStep.NEXT, CandidateNavigationPolicy.step(KeyEvent.KEYCODE_L, true, false, true))
        assertNull(CandidateNavigationPolicy.step(KeyEvent.KEYCODE_J, true, false, true))
        assertNull(CandidateNavigationPolicy.step(KeyEvent.KEYCODE_K, true, false, true))
    }

    @Test fun dpadWorksWithoutFnAndShiftKeepsSelection() {
        assertEquals(CandidateStep.PREVIOUS, CandidateNavigationPolicy.step(KeyEvent.KEYCODE_DPAD_UP, false, false, false))
        assertEquals(CandidateStep.NEXT, CandidateNavigationPolicy.step(KeyEvent.KEYCODE_DPAD_DOWN, false, false, false))
        assertNull(CandidateNavigationPolicy.step(KeyEvent.KEYCODE_DPAD_UP, true, true, false))
        assertNull(CandidateNavigationPolicy.step(KeyEvent.KEYCODE_DPAD_DOWN, true, true, false))
    }

    @Test fun otherModifiersAndPlainKeysAreIgnored() {
        for (keyCode in listOf(KeyEvent.KEYCODE_J, KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_DPAD_DOWN)) {
            assertNull(CandidateNavigationPolicy.step(keyCode, true, false, false, ctrl = true))
            assertNull(CandidateNavigationPolicy.step(keyCode, true, false, false, alt = true))
            assertNull(CandidateNavigationPolicy.step(keyCode, true, false, false, meta = true))
            assertNull(CandidateNavigationPolicy.step(keyCode, true, false, false, sym = true))
        }
        assertNull(CandidateNavigationPolicy.step(KeyEvent.KEYCODE_J, false, false, false))
        assertNull(CandidateNavigationPolicy.step(KeyEvent.KEYCODE_K, false, false, false))
    }

    @Test fun rawRowIsAnExtraCountedCandidate() {
        assertEquals(3, CandidateNavigationPolicy.count(2, true))
        assertEquals(2, CandidateNavigationPolicy.count(2, false))
        assertEquals(0, CandidateNavigationPolicy.count(0, false))
    }

    @Test fun selectionMovesAndWraps() {
        assertEquals(1, CandidateNavigationPolicy.openIndex(0, CandidateStep.NEXT, 3))
        assertEquals(0, CandidateNavigationPolicy.openIndex(2, CandidateStep.NEXT, 3))
        assertEquals(2, CandidateNavigationPolicy.openIndex(0, CandidateStep.PREVIOUS, 3))
        assertEquals(0, CandidateNavigationPolicy.openIndex(0, CandidateStep.NEXT, 1))
    }

    @Test fun missingFocusStartsAtTheNaturalEdge() {
        assertEquals(0, CandidateNavigationPolicy.openIndex(null, CandidateStep.NEXT, 4))
        assertEquals(3, CandidateNavigationPolicy.openIndex(null, CandidateStep.PREVIOUS, 4))
        assertEquals(0, CandidateNavigationPolicy.openIndex(null, CandidateStep.NEXT, 0))
    }
}
