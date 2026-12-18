package dev.utmity.titanime

import dev.utmity.titanime.SwipeStepPolicy.Axis
import org.junit.Assert.assertEquals
import org.junit.Test

class SwipeBoundaryPolicyTest {
    private fun allowed(
        axis: Axis, count: Int, shift: Boolean = false,
        before: String = "", selected: String = "", after: String = "",
    ) = SwipeBoundaryPolicy.allowedSteps(axis, count, shift, before, selected, after)

    @Test fun leftAtTextStartDispatchesNothing() {
        assertEquals(0, allowed(Axis.X, -3, before = "", after = "abc"))
    }

    @Test fun rightAtTextEndDispatchesNothing() {
        assertEquals(0, allowed(Axis.X, 3, before = "abc", after = ""))
    }

    @Test fun horizontalBatchClampsToRemainingCharacters() {
        assertEquals(-2, allowed(Axis.X, -4, before = "ab", after = "cdef"))
        assertEquals(2, allowed(Axis.X, 4, before = "abcd", after = "ef"))
        assertEquals(-1, allowed(Axis.X, -4, before = "a", after = ""))
    }

    @Test fun horizontalWithinTextPassesThrough() {
        assertEquals(-2, allowed(Axis.X, -2, before = "abcd", after = "ef"))
        assertEquals(2, allowed(Axis.X, 2, before = "ab", after = "cdef"))
    }

    @Test fun plainMovementCollapsesSelectionFirst() {
        // One press collapses to the selection edge, the rest walk text.
        assertEquals(-3, allowed(Axis.X, -4, before = "ab", selected = "XYZ", after = ""))
        assertEquals(3, allowed(Axis.X, 4, before = "", selected = "XYZ", after = "ab"))
        // Selection touching the boundary still allows the collapsing press.
        assertEquals(-1, allowed(Axis.X, -4, before = "", selected = "XYZ", after = ""))
        assertEquals(1, allowed(Axis.X, 4, before = "", selected = "XYZ", after = ""))
    }

    @Test fun shiftExtensionStopsAtBoundary() {
        assertEquals(0, allowed(Axis.X, 2, shift = true,
            before = "ab", selected = "XYZ", after = ""))
        assertEquals(1, allowed(Axis.X, 3, shift = true,
            before = "ab", selected = "XYZ", after = "q"))
        // Head travels back across the selection, then the text before it.
        assertEquals(-4, allowed(Axis.X, -6, shift = true,
            before = "a", selected = "XYZ", after = ""))
        assertEquals(0, allowed(Axis.X, -2, shift = true,
            before = "", selected = "", after = "abc"))
    }

    @Test fun upOnFirstLineDispatchesNothing() {
        assertEquals(0, allowed(Axis.Y, -2, before = "abc", after = "\ndef"))
        assertEquals(0, allowed(Axis.Y, -2, before = "", after = "abc"))
    }

    @Test fun downOnLastLineDispatchesNothing() {
        assertEquals(0, allowed(Axis.Y, 2, before = "abc\n", after = "def"))
        assertEquals(0, allowed(Axis.Y, 2, before = "abc", after = ""))
    }

    @Test fun verticalBatchClampsToRemainingLines() {
        assertEquals(-2, allowed(Axis.Y, -4, before = "a\nb\nc", after = "\nd"))
        assertEquals(2, allowed(Axis.Y, 4, before = "a\n", after = "b\nc\nd"))
        assertEquals(-1, allowed(Axis.Y, -1, before = "a\nb", after = ""))
    }

    @Test fun shiftVerticalCountsSelectionLinesForHead() {
        // Head at selection end is on the third line: two lines above it.
        assertEquals(-2, allowed(Axis.Y, -4, shift = true,
            before = "a\n", selected = "b\nc", after = ""))
        assertEquals(0, allowed(Axis.Y, 2, shift = true,
            before = "a\n", selected = "b", after = "c"))
    }

    @Test fun graphemeClustersCountOnce() {
        // Combining dakuten and a surrogate pair are single steps.
        assertEquals(-2, allowed(Axis.X, -4, before = "か\u3099😀", after = ""))
        assertEquals(1, allowed(Axis.X, 4, before = "", after = "か\u3099"))
    }

    @Test fun zeroCountStaysZero() {
        assertEquals(0, allowed(Axis.X, 0, before = "ab", after = "cd"))
        assertEquals(0, allowed(Axis.Y, 0, before = "a\n", after = "\nb"))
    }
}
