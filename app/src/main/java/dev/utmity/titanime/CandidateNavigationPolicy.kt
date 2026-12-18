package dev.utmity.titanime

import android.view.KeyEvent

internal enum class CandidateStep { PREVIOUS, NEXT }

internal object CandidateNavigationPolicy {
    fun step(keyCode: Int, fnHeld: Boolean, shift: Boolean, alternative: Boolean,
        ctrl: Boolean = false, alt: Boolean = false, meta: Boolean = false, sym: Boolean = false): CandidateStep? {
        if (shift || ctrl || alt || meta || sym) return null
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) return CandidateStep.PREVIOUS
        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return CandidateStep.NEXT
        if (!fnHeld) return null
        val previous = if (alternative) KeyEvent.KEYCODE_H else KeyEvent.KEYCODE_K
        val next = if (alternative) KeyEvent.KEYCODE_L else KeyEvent.KEYCODE_J
        return when (keyCode) {
            previous -> CandidateStep.PREVIOUS
            next -> CandidateStep.NEXT
            else -> null
        }
    }

    fun count(nativeCandidates: Int, hasRawCandidate: Boolean) =
        nativeCandidates + if (hasRawCandidate) 1 else 0

    fun openIndex(focusedIndex: Int?, step: CandidateStep, total: Int): Int {
        if (total <= 0) return 0
        if (focusedIndex == null) {
            return if (step == CandidateStep.NEXT) 0 else total - 1
        }
        val base = focusedIndex.coerceIn(0, total - 1)
        val delta = if (step == CandidateStep.NEXT) 1 else -1
        return Math.floorMod(base + delta, total)
    }
}
