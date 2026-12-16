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
 *
 * When sample timestamps are supplied, fast movement is amplified: the
 * smoothed speed scales each delta by a gain between 1 and
 * [maxVelocityGain], so a quick flick covers more steps than the same
 * distance traced slowly, while slow precise movement stays 1:1. Samples
 * without a timestamp (or with [maxVelocityGain] 1) behave exactly as the
 * plain distance accumulator.
 */
internal class SwipeStepPolicy(
    private val start: Float,
    private val step: Float,
    private val capPerSample: Int = 4,
    private val capPerGesture: Int = 24,
    private val maxVelocityGain: Float = 1f
) {
    enum class Axis { X, Y }
    data class Steps(val axis: Axis, val count: Int)

    private var axis: Axis? = null
    private var pendingX = 0f
    private var pendingY = 0f
    private var residual = 0f
    private var used = 0
    private var lastEventTimeMs: Long? = null
    private var smoothedSpeed = 0f
    private var hasSpeed = false

    /** True once the axis has locked, i.e. this gesture counts as a swipe. */
    val accepted: Boolean get() = axis != null

    init {
        require(start.isFinite() && start > 0f && step.isFinite() && step > 0f)
        require(capPerSample > 0 && capPerGesture > 0)
        require(maxVelocityGain.isFinite() && maxVelocityGain >= 1f)
    }

    fun reset() {
        axis = null
        pendingX = 0f
        pendingY = 0f
        residual = 0f
        used = 0
        lastEventTimeMs = null
        smoothedSpeed = 0f
        hasSpeed = false
    }

    /**
     * Anchor the velocity clock at gesture start, so the first delta is
     * already timed instead of always counting as slow.
     */
    fun prime(eventTimeMs: Long) {
        if (eventTimeMs >= 0) lastEventTimeMs = eventTimeMs
    }

    fun add(dx: Float, dy: Float, eventTimeMs: Long = -1L): Steps? {
        if (!dx.isFinite() || !dy.isFinite() || used >= capPerGesture) return null
        val clampedX = dx.coerceIn(-MAX_DELTA, MAX_DELTA)
        val clampedY = dy.coerceIn(-MAX_DELTA, MAX_DELTA)
        val gain = velocityGain(clampedX, clampedY, eventTimeMs)
        val scaledX = clampedX * gain
        val scaledY = clampedY * gain
        val selected = axis
        if (selected == null) {
            pendingX += scaledX
            pendingY += scaledY
            val ax = kotlin.math.abs(pendingX)
            val ay = kotlin.math.abs(pendingY)
            axis = when {
                ax >= start && ax >= ay * AXIS_DOMINANCE -> Axis.X
                ay >= start && ay >= ax * AXIS_DOMINANCE -> Axis.Y
                else -> return null
            }
            residual = if (axis == Axis.X) pendingX else pendingY
        } else {
            residual += if (selected == Axis.X) scaledX else scaledY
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

    /**
     * Gain for this sample from the smoothed speed. Speeds at or below
     * [SLOW_SPEED] units/sec (about 2.5 key pitches/sec, deliberate
     * tracing) stay 1:1; [FAST_SPEED] (15 pitches/sec, a flick) and above
     * reach [maxVelocityGain]; in between the gain ramps linearly. A pause
     * longer than [PAUSE_MS] forgets the speed so a resumed gesture does
     * not inherit the previous flick's gain.
     */
    private fun velocityGain(dx: Float, dy: Float, eventTimeMs: Long): Float {
        if (eventTimeMs < 0 || maxVelocityGain <= 1f) return 1f
        val last = lastEventTimeMs
        lastEventTimeMs = eventTimeMs
        if (last == null) return 1f
        val dt = eventTimeMs - last
        if (dt <= 0) return gainForSpeed()
        if (dt > PAUSE_MS) {
            hasSpeed = false
            smoothedSpeed = 0f
            return 1f
        }
        val instant = kotlin.math.hypot(dx, dy) * 1000f / dt
        smoothedSpeed = if (hasSpeed)
            smoothedSpeed + SPEED_SMOOTHING * (instant - smoothedSpeed)
        else instant
        hasSpeed = true
        return gainForSpeed()
    }

    private fun gainForSpeed(): Float {
        if (!hasSpeed || smoothedSpeed <= SLOW_SPEED) return 1f
        val t = ((smoothedSpeed - SLOW_SPEED) / (FAST_SPEED - SLOW_SPEED))
            .coerceIn(0f, 1f)
        return 1f + (maxVelocityGain - 1f) * t
    }

    companion object {
        private const val AXIS_DOMINANCE = 1.35f
        // One sample spanning more than four key pitches is a jump (finger
        // repositioning, sensor glitch), not a swipe increment.
        private const val MAX_DELTA = 400f
        private const val SLOW_SPEED = 250f
        private const val FAST_SPEED = 1500f
        private const val PAUSE_MS = 250L
        private const val SPEED_SMOOTHING = 0.5f

        /** Sensitivity setting range, percent of the standard step. */
        const val SENSITIVITY_MIN_PERCENT = 50
        const val SENSITIVITY_MAX_PERCENT = 200
        const val SENSITIVITY_STEP_PERCENT = 10

        /**
         * Parse the stored sensitivity. Current values are a percent
         * ("50".."200"); the earlier three-step values migrate to the
         * nearest percent (high 35 units/step ≈ 140%, low 75 ≈ 70%).
         * Anything unrecognised falls back to 100%.
         */
        fun sensitivityPercent(raw: String?): Int {
            val percent = when (raw) {
                "high" -> 140
                "low" -> 70
                "standard", null -> 100
                else -> raw.toIntOrNull() ?: 100
            }
            val snapped = (percent + SENSITIVITY_STEP_PERCENT / 2) /
                SENSITIVITY_STEP_PERCENT * SENSITIVITY_STEP_PERCENT
            return snapped.coerceIn(SENSITIVITY_MIN_PERCENT, SENSITIVITY_MAX_PERCENT)
        }

        /** Step distance for a sensitivity percent: 100% is half a key. */
        fun stepForSensitivity(percent: Int): Float = 5000f / percent

        /** Maximum velocity gain for the acceleration setting. */
        fun accelerationGain(raw: String?): Float = when (raw) {
            "none" -> 1f
            "weak" -> 1.6f
            "strong" -> 3f
            else -> 2.2f // "standard" and anything unrecognised
        }
    }
}
