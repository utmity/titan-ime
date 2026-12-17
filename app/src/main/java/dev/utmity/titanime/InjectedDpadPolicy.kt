package dev.utmity.titanime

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
 * app via sendKeyEvent and never come back, so a DPAD key seen here while
 * swipe owns the surface is the OS injection. Left alone it moves the
 * cursor without the locked modifiers and past text boundaries, where the
 * app reads it as focus navigation and the cursor vanishes.
 *
 * The Titan 2 Elite has no physical DPAD keys, and no Fn combination
 * produces a raw DPAD code in this codebase: Fn editing bindings and the
 * twelve-key keymap translate letter keys, candidate navigation uses
 * Fn+J/K (or H/L). Raw DPAD is only consumed internally for candidate /
 * panel / segment movement while composing or a panel is open, so:
 *
 * - In plain-text state (no preedit, no panel, no conversion highlight)
 *   raw DPAD has no IME-internal use and would only be delivered to the
 *   app; consume it whenever swipe owns the surface. This also catches
 *   the leading injected Down that arrives before the first motion of a
 *   gesture (observed ahead of SW start in the probe history).
 * - While composing or a panel is open, consume only during a gesture or
 *   within [WINDOW_AFTER_MS] after the latest key-surface motion, so an
 *   external keyboard's DPAD keeps its candidate/panel role outside a
 *   swipe. [WINDOW_BEFORE_MS] covers injected keys timestamped slightly
 *   before the motion that was processed first (dt down to -19 ms seen).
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
     * [sinceMotionMs] is eventTime minus the latest key-surface motion
     * time, or null if no motion has been seen yet.
     */
    fun consume(
        keyCode: Int,
        swipeOwnsSurface: Boolean,
        fnHeld: Boolean,
        plainTextState: Boolean,
        duringSwipe: Boolean,
        sinceMotionMs: Long?,
    ): Boolean {
        if (!isDpad(keyCode) || !swipeOwnsSurface || fnHeld) return false
        if (plainTextState || duringSwipe) return true
        return sinceMotionMs != null &&
            sinceMotionMs in -WINDOW_BEFORE_MS..WINDOW_AFTER_MS
    }
}
