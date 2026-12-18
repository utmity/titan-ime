package dev.utmity.titanime

import android.view.InputDevice
import android.view.KeyEvent

/**
 * Decides whether a raw DPAD key arriving at the IME is the keyboard-surface
 * assistant's own injection and must be consumed instead of routed.
 *
 * On-device diagnosis (2026-12-18): with Cursor Assistant on, swiping the
 * key surface delivers GenericMotion (source 1048584) and, in parallel,
 * DPAD key events (scanCode == keyCode, source 257, same device as the
 * physical keys, meta 0 even under an IME-internal Shift latch) through the
 * IME key route. This service's own synthetic DPAD pairs go straight to the
 * app via sendKeyEvent and never come back, so a DPAD key carrying that
 * injection signature while swipe owns the surface is the OS injection.
 * Left alone it moves the cursor without the locked modifiers and past
 * text boundaries, where the app reads it as focus navigation and the
 * cursor vanishes.
 *
 * The signature matters (audit C1, 2026-12-18): raw DPAD also arrives from
 * external keyboards (arrow keys, evdev scan codes such as 105/106, never
 * scanCode == keyCode for DPAD codes 19-22), gamepads and accessibility
 * services (different sources, scanCode 0 or hardware codes). Those must
 * reach the app, including long-press repeats, so outside an active
 * gesture only signature-carrying keys are consumed. During a gesture the
 * surface is owned outright and any DPAD is consumed, which also covers
 * an injection whose signature ever differs from the observed one while
 * motion is arriving; the motion-less fallback route relies on the
 * signature alone, as observed on device.
 *
 * Direct fields (password, numeric, ...) never consume: swipe does not
 * act there, so DPAD keeps its normal app/OS routing.
 *
 * The Titan 2 Elite has no physical DPAD keys, and no Fn combination
 * produces a raw DPAD code in this codebase: Fn editing bindings and the
 * twelve-key keymap translate letter keys, candidate navigation uses
 * Fn+J/K (or H/L). Raw DPAD is only consumed internally for candidate /
 * panel / segment movement while composing or a panel is open, so:
 *
 * - In plain-text state (no preedit, no panel, no conversion highlight)
 *   signature-carrying DPAD is consumed whenever swipe owns the surface.
 *   This also catches the leading injected Down that arrives before the
 *   first motion of a gesture (observed ahead of SW start in the probe
 *   history), and the motion-less fallback replay keys.
 * - While composing or a panel is open, signature-carrying DPAD is
 *   consumed only during a gesture or within [WINDOW_AFTER_MS] after the
 *   latest key-surface motion, so candidate/panel navigation keeps
 *   working outside a swipe. [WINDOW_BEFORE_MS] covers injected keys
 *   timestamped slightly before the motion that was processed first
 *   (dt down to -19 ms seen).
 * - Fn-held keys are never consumed, preserving any Fn route.
 */
internal object InjectedDpadPolicy {
    const val WINDOW_BEFORE_MS = 100L
    const val WINDOW_AFTER_MS = 500L

    fun isDpad(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
        keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
        keyCode == KeyEvent.KEYCODE_DPAD_UP ||
        keyCode == KeyEvent.KEYCODE_DPAD_DOWN

    /**
     * The assistant's injection signature as observed on device:
     * scanCode == keyCode with the plain keyboard source (257). Hardware
     * arrow keys report evdev scan codes, and virtual/accessibility
     * injection reports scanCode 0 or a non-keyboard source.
     */
    fun looksInjected(keyCode: Int, scanCode: Int, source: Int): Boolean =
        isDpad(keyCode) && scanCode == keyCode &&
            source == InputDevice.SOURCE_KEYBOARD

    /**
     * [sinceMotionMs] is eventTime minus the latest key-surface motion
     * time, or null if no motion has been seen yet.
     */
    fun consume(
        keyCode: Int,
        swipeOwnsSurface: Boolean,
        fnHeld: Boolean,
        directField: Boolean,
        looksInjected: Boolean,
        plainTextState: Boolean,
        duringSwipe: Boolean,
        sinceMotionMs: Long?,
    ): Boolean {
        if (!isDpad(keyCode) || !swipeOwnsSurface || fnHeld || directField) return false
        if (duringSwipe) return true
        if (!looksInjected) return false
        if (plainTextState) return true
        return sinceMotionMs != null &&
            sinceMotionMs in -WINDOW_BEFORE_MS..WINDOW_AFTER_MS
    }
}
