package dev.utmity.titanime

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sin

class HaasSegmentPolicyTest {
    private fun tone(seconds: Double, amplitude: Int = 6000): ShortArray {
        val count = (16_000 * seconds).toInt()
        return ShortArray(count) { (amplitude * sin(it * 0.35)).toInt().toShort() }
    }

    private fun silence(seconds: Double) = ShortArray((16_000 * seconds).toInt())

    @Test fun trimsLeadingAndTrailingSilence() {
        val audio = silence(2.0) + tone(1.0) + silence(2.0)
        val segments = HaasSegmentPolicy.segments(audio)
        assertEquals(1, segments.size)
        // 1s of voice plus at most the 0.3s edge on each side.
        assertTrue(segments[0].size in 16_000..(16_000 * 17 / 10))
    }

    @Test fun pureSilenceYieldsNoSegment() {
        assertTrue(HaasSegmentPolicy.segments(silence(3.0)).isEmpty())
        assertTrue(HaasSegmentPolicy.segments(ShortArray(0)).isEmpty())
    }

    @Test fun shortUtteranceSurvives() {
        val segments = HaasSegmentPolicy.segments(silence(0.5) + tone(0.4) + silence(0.5))
        assertEquals(1, segments.size)
    }

    @Test fun longPauseAfterSixSecondsSplits() {
        val audio = tone(7.0) + silence(1.5) + tone(1.0) + silence(0.5)
        val segments = HaasSegmentPolicy.segments(audio)
        assertEquals(2, segments.size)
    }

    @Test fun segmentLengthIsCapped() {
        val segments = HaasSegmentPolicy.segments(tone(30.0))
        assertTrue(segments.isNotEmpty())
        assertTrue(segments.all { it.size <= 16_000 * 24 })
    }
}
