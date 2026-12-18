package dev.utmity.titanime

import android.view.InputDevice
import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InjectedDpadPolicyTest {
    private fun consume(
        keyCode: Int = KeyEvent.KEYCODE_DPAD_RIGHT,
        owns: Boolean = true,
        fn: Boolean = false,
        direct: Boolean = false,
        injected: Boolean = true,
        plain: Boolean = true,
        during: Boolean = false,
        sinceMotion: Long? = null,
    ) = InjectedDpadPolicy.consume(
        keyCode, owns, fn, direct, injected, plain, during, sinceMotion)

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

    @Test fun directFieldNeverConsumes() {
        // Password/numeric fields: DPAD keeps normal app/OS routing even
        // for signature-carrying keys and during a gesture (audit C1).
        assertFalse(consume(direct = true))
        assertFalse(consume(direct = true, during = true, sinceMotion = 0))
        assertFalse(consume(direct = true, plain = false, sinceMotion = 0))
    }

    @Test fun externalKeyboardArrowsPassThroughInPlainText() {
        // No injection signature: first press and long-press repeats alike
        // reach the app (repeats are only eaten when the first press was
        // consumed, which never happens for these).
        assertFalse(consume(injected = false))
        assertFalse(consume(injected = false, sinceMotion = 10_000))
        assertFalse(consume(injected = false, sinceMotion = null))
    }

    @Test fun externalArrowsPassThroughNearSwipeWhileComposing() {
        assertFalse(consume(injected = false, plain = false, sinceMotion = 0))
        assertFalse(consume(injected = false, plain = false, sinceMotion = 500))
    }

    @Test fun gestureOwnsSurfaceRegardlessOfSignature() {
        // While motion is arriving, any DPAD is consumed so an injection
        // with a differing signature cannot move the cursor in parallel.
        assertTrue(consume(injected = false, during = true))
        assertTrue(consume(injected = false, plain = false, during = true))
    }

    @Test fun injectionSignatureMatchesObservedAssistantKeys() {
        for (code in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) {
            assertTrue(InjectedDpadPolicy.looksInjected(
                code, scanCode = code, source = InputDevice.SOURCE_KEYBOARD))
        }
    }

    @Test fun hardwareAndVirtualDpadDoNotLookInjected() {
        // External keyboard arrow: evdev scan code, keyboard source.
        assertFalse(InjectedDpadPolicy.looksInjected(
            KeyEvent.KEYCODE_DPAD_RIGHT, scanCode = 106,
            source = InputDevice.SOURCE_KEYBOARD))
        assertFalse(InjectedDpadPolicy.looksInjected(
            KeyEvent.KEYCODE_DPAD_LEFT, scanCode = 105,
            source = InputDevice.SOURCE_KEYBOARD))
        // Virtual/accessibility injection: no scan code.
        assertFalse(InjectedDpadPolicy.looksInjected(
            KeyEvent.KEYCODE_DPAD_RIGHT, scanCode = 0,
            source = InputDevice.SOURCE_KEYBOARD))
        // Gamepad DPAD: different source even if codes coincide.
        assertFalse(InjectedDpadPolicy.looksInjected(
            KeyEvent.KEYCODE_DPAD_RIGHT, scanCode = KeyEvent.KEYCODE_DPAD_RIGHT,
            source = InputDevice.SOURCE_DPAD))
        // Non-DPAD keys never match.
        assertFalse(InjectedDpadPolicy.looksInjected(
            KeyEvent.KEYCODE_J, scanCode = KeyEvent.KEYCODE_J,
            source = InputDevice.SOURCE_KEYBOARD))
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
