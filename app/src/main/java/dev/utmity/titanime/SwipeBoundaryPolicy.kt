package dev.utmity.titanime

/**
 * Clamps swipe steps so synthetic DPAD presses never push past the text
 * boundary. At the first/last character (or line), an app may interpret a
 * further DPAD press as focus navigation and drop focus from the editor,
 * making the cursor vanish (on-device report, 2026-12-17). DPAD dispatch
 * is asynchronous, so a batch cannot re-read the selection between presses;
 * instead the batch size is capped by the distance to the boundary read
 * once before dispatch.
 *
 * Inputs describe the editor around the selection: [before] is the text
 * before the selection start, [selected] the selected text (empty for a
 * collapsed cursor), and [after] the text after the selection end. The
 * selection head is taken to be the selection end, matching the existing
 * Shift+horizontal setSelection route. Truncated before/after text (from
 * a bounded cursor probe) only ever under-counts the remaining distance,
 * which clamps conservatively and never overshoots.
 */
internal object SwipeBoundaryPolicy {

    /**
     * Returns [count] reduced in magnitude so the movement stays inside
     * the text. Zero means the cursor/selection head is already at the
     * boundary in that direction and nothing must be dispatched.
     */
    fun allowedSteps(
        axis: SwipeStepPolicy.Axis,
        count: Int,
        shift: Boolean,
        before: String,
        selected: String,
        after: String,
    ): Int {
        if (count == 0) return 0
        val remaining = when (axis) {
            SwipeStepPolicy.Axis.X -> if (count > 0) {
                // Right: plain movement first collapses a selection to its
                // end (one press), then walks the text after it. Shift
                // extension moves the head through the text after it.
                graphemeCount(after) + if (!shift && selected.isNotEmpty()) 1 else 0
            } else {
                if (shift) {
                    // Head travels back across the selection, then the
                    // text before it.
                    graphemeCount(selected) + graphemeCount(before)
                } else {
                    graphemeCount(before) + if (selected.isNotEmpty()) 1 else 0
                }
            }
            SwipeStepPolicy.Axis.Y -> if (count > 0) {
                // Down: logical lines below. Wrapped visual lines only add
                // more room, so counting newlines never overshoots.
                after.count { it == '\n' }
            } else {
                // Up: logical lines above. For Shift the head sits at the
                // selection end, so newlines inside the selection count;
                // plain movement stays conservative and counts only the
                // lines above the selection start.
                if (shift) (before + selected).count { it == '\n' }
                else before.count { it == '\n' }
            }
        }
        val allowed = minOf(kotlin.math.abs(count), remaining)
        return if (count > 0) allowed else -allowed
    }

    private fun graphemeCount(text: String): Int {
        if (text.isEmpty()) return 0
        val boundaries = java.text.BreakIterator.getCharacterInstance()
        boundaries.setText(text)
        var count = 0
        var boundary = boundaries.first()
        while (boundary != java.text.BreakIterator.DONE) {
            boundary = boundaries.next()
            if (boundary != java.text.BreakIterator.DONE) count++
        }
        return count
    }
}
