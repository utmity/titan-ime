package dev.utmity.titanime

/**
 * Distance accumulator for keyboard-surface swipes, independent of Android.
 *
 * Deltas arrive in the surface's own coordinate units (on the Titan 2 Elite
 * one key pitch is about 100 units on both axes). The axis is undecided
 * until the accumulated movement passes [start] with one axis dominant by
 * [AXIS_DOMINANCE]; after that only the locked axis counts, the remainder
 * carries over between samples, and reversing direction first cancels the
 * remainder before stepping back. Caps keep one wild sample or one long
 * gesture from queueing unbounded cursor movement: excess is dropped, not
 * deferred.
 */
internal class SwipeStepPolicy(
    private val start: Float,
    private val step: Float,
    private val capPerSample: Int = 4,
    private val capPerGesture: Int = 24
) {
    enum class Axis { X, Y }
    data class Steps(val axis: Axis, val count: Int)

    private var axis: Axis? = null
    private var pendingX = 0f
    private var pendingY = 0f
    private var residual = 0f
    private var used = 0

    /** True once the axis has locked, i.e. this gesture counts as a swipe. */
    val accepted: Boolean get() = axis != null

    init {
        require(start.isFinite() && start > 0f && step.isFinite() && step > 0f)
        require(capPerSample > 0 && capPerGesture > 0)
    }

    fun reset() {
        axis = null
        pendingX = 0f
        pendingY = 0f
        residual = 0f
        used = 0
    }

    fun add(dx: Float, dy: Float): Steps? {
        if (!dx.isFinite() || !dy.isFinite() || used >= capPerGesture) return null
        val clampedX = dx.coerceIn(-MAX_DELTA, MAX_DELTA)
        val clampedY = dy.coerceIn(-MAX_DELTA, MAX_DELTA)
        val selected = axis
        if (selected == null) {
            pendingX += clampedX
            pendingY += clampedY
            val ax = kotlin.math.abs(pendingX)
            val ay = kotlin.math.abs(pendingY)
            axis = when {
                ax >= start && ax >= ay * AXIS_DOMINANCE -> Axis.X
                ay >= start && ay >= ax * AXIS_DOMINANCE -> Axis.Y
                else -> return null
            }
            residual = if (axis == Axis.X) pendingX else pendingY
        } else {
            residual += if (selected == Axis.X) clampedX else clampedY
        }
        val full = (residual / step).toInt()
        if (full == 0) return null
        val budget = minOf(capPerSample, capPerGesture - used)
        val count = full.coerceIn(-budget, budget)
        // Drop whatever the caps cut instead of carrying it into later
        // samples; only the sub-step remainder survives.
        residual %= step
        used += kotlin.math.abs(count)
        return Steps(axis!!, count)
    }

    private companion object {
        const val AXIS_DOMINANCE = 1.35f
        // One sample spanning more than four key pitches is a jump (finger
        // repositioning, sensor glitch), not a swipe increment.
        const val MAX_DELTA = 400f
    }
}
