package dev.utmity.titanime

import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InjectedDpadPolicyTest {
    private fun consume(
        keyCode: Int = KeyEvent.KEYCODE_DPAD_RIGHT,
        owns: Boolean = true,
        fn: Boolean = false,
        plain: Boolean = true,
        during: Boolean = false,
        sinceMotion: Long? = null,
    ) = InjectedDpadPolicy.consume(keyCode, owns, fn, plain, during, sinceMotion)

    @Test fun plainTextStateConsumesAllDpadDirections() {
        for (code in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) {
            assertTrue(consume(keyCode = code))
        }
    }

    @Test fun leadingKeyBeforeFirstMotionIsConsumedInPlainText() {
        // Observed ahead of SW start: no motion seen yet for this gesture.
        assertTrue(consume(sinceMotion = null))
        assertTrue(consume(sinceMotion = -10))
    }

    @Test fun featureOffOrOutsideQwertyPassesThrough() {
        assertFalse(consume(owns = false))
        assertFalse(consume(owns = false, during = true, sinceMotion = 0))
    }

    @Test fun fnHeldKeysAreNeverConsumed() {
        assertFalse(consume(fn = true))
        assertFalse(consume(fn = true, during = true, sinceMotion = 0))
    }

    @Test fun nonDpadKeysAreNotAffected() {
        assertFalse(consume(keyCode = KeyEvent.KEYCODE_J, during = true, sinceMotion = 0))
        assertFalse(consume(keyCode = KeyEvent.KEYCODE_ENTER))
    }

    @Test fun composingStateConsumesOnlyDuringOrNearSwipe() {
        assertTrue(consume(plain = false, during = true))
        assertTrue(consume(plain = false, sinceMotion = 0))
        assertTrue(consume(plain = false, sinceMotion = -19))
        assertTrue(consume(plain = false, sinceMotion = 500))
        assertFalse(consume(plain = false, sinceMotion = 501))
        assertFalse(consume(plain = false, sinceMotion = -101))
        assertFalse(consume(plain = false, sinceMotion = null))
    }
}
