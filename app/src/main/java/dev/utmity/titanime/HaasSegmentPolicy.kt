package dev.utmity.titanime

import kotlin.math.sqrt

/**
 * Silence trimming and pause segmentation for Haas batch transcription,
 * ported from Haas Voice v0.3.6 `DictationSegments` (Apache-2.0, Studio
 * Yebisu). The standalone app never feeds the whole recording to the
 * engine: it cuts leading/trailing silence, splits at pauses, caps segment
 * length, and drops segments without a plausible voice run. Feeding the
 * raw recording (long silence at both ends, pauses inside) measurably
 * degrades recognition, so the IME applies the same shaping to the
 * captured PCM before transcribing segment by segment.
 *
 * Pure Kotlin over PCM16 samples so the shaping is unit-testable.
 */
internal object HaasSegmentPolicy {
    private const val RATE = 16_000
    private const val FRAME_SAMPLES = RATE / 50 // 20ms
    private const val EDGE_SAMPLES = RATE * 3 / 10 // 0.3s kept around voice
    private const val SOFT_EDGE_SAMPLES = RATE * 2 // quiet speech keeps more
    private const val PAUSE_SAMPLES = RATE * 55 / 100 // 0.55s pause splits
    private const val MIN_VOICE_SAMPLES = RATE * 8 / 100
    private const val MIN_RUN_SAMPLES = RATE * 6 / 100
    private const val MIN_SEGMENT_SAMPLES = RATE * 6 // split only after 6s
    private const val MAX_SEGMENT_SAMPLES = RATE * 24
    private const val MIN_RMS = 8.0
    private const val DEFAULT_RMS = 120.0

    /**
     * Splits [samples] into voice segments with silence trimmed. Returns an
     * empty list when no segment contains a plausible voice run (the
     * standalone app discards such audio instead of transcribing noise).
     */
    fun segments(samples: ShortArray): List<ShortArray> {
        val splitter = Splitter()
        var offset = 0
        while (offset < samples.size) {
            val count = minOf(FRAME_SAMPLES, samples.size - offset)
            splitter.append(samples, offset, count)
            offset += count
        }
        splitter.finish()
        return splitter.emitted
    }

    private class Splitter {
        val emitted = mutableListOf<ShortArray>()
        private val buffer = ShortArray(MAX_SEGMENT_SAMPLES)
        private val levels = DoubleArray(MAX_SEGMENT_SAMPLES / FRAME_SAMPLES)
        private var size = 0
        private var frameCount = 0
        private var lastVoiceEnd = 0
        private var threshold = DEFAULT_RMS
        private var peak = 0.0
        private val edge get() = if (peak < DEFAULT_RMS * 2 && threshold < DEFAULT_RMS)
            SOFT_EDGE_SAMPLES else EDGE_SAMPLES

        fun append(frame: ShortArray, offset: Int, count: Int) {
            if (size + count > buffer.size || frameCount == levels.size) finish()
            var sum = 0.0
            var sumSquares = 0.0
            for (index in offset until offset + count) {
                val sample = frame[index].toDouble()
                sum += sample
                sumSquares += sample * sample
            }
            val mean = sum / count
            val rms = sqrt((sumSquares / count - mean * mean).coerceAtLeast(0.0))
            frame.copyInto(buffer, size, offset, offset + count)
            size += count
            levels[frameCount++] = rms
            peak = maxOf(peak, rms)
            if (frameCount % 10 == 0) threshold = voiceThreshold()
            if (rms >= threshold) {
                lastVoiceEnd = size
            } else if (lastVoiceEnd >= MIN_SEGMENT_SAMPLES &&
                size - lastVoiceEnd >= maxOf(PAUSE_SAMPLES, edge)
            ) {
                finish()
            }
        }

        private fun voiceThreshold(): Double {
            val sorted = levels.copyOf(frameCount).apply { sort() }
            return (sorted[frameCount / 10] * 3.5).coerceIn(MIN_RMS, DEFAULT_RMS)
        }

        fun finish() {
            if (frameCount == 0) return
            threshold = voiceThreshold()
            var first = size
            var last = 0
            var run = 0
            var longestRun = 0
            var active = 0
            for (i in 0 until frameCount) {
                val rms = levels[i]
                if (rms < threshold) {
                    run = 0
                    continue
                }
                val start = i * FRAME_SAMPLES
                first = minOf(first, start)
                last = minOf(size, start + FRAME_SAMPLES)
                run += last - start
                active += last - start
                longestRun = maxOf(longestRun, run)
            }
            if (active >= MIN_VOICE_SAMPLES && longestRun >= MIN_RUN_SAMPLES) {
                emitted += buffer.copyOfRange(maxOf(0, first - edge), minOf(size, last + edge))
            }
            val keepFrames = minOf((size - last) / FRAME_SAMPLES, EDGE_SAMPLES / FRAME_SAMPLES)
            val keep = keepFrames * FRAME_SAMPLES
            buffer.copyInto(buffer, 0, size - keep, size)
            levels.copyInto(levels, 0, frameCount - keepFrames, frameCount)
            size = keep
            frameCount = keepFrames
            lastVoiceEnd = 0
            threshold = DEFAULT_RMS
            peak = 0.0
        }
    }
}
