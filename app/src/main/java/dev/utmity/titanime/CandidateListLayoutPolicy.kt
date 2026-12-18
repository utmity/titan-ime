package dev.utmity.titanime

/**
 * One candidate list with two heights. The same grid is rendered either
 * clipped to a single row inside the toolbar row (prediction and collapsed
 * conversion) or at the
 * full three-row height (opened conversion). The policy keeps the
 * collapsed/expanded/hidden decision out of the Android view code.
 */
internal object CandidateListLayoutPolicy {
    const val EXPANDED_ROWS = 3

    enum class Layout { HIDDEN, COLLAPSED, EXPANDED }

    data class State(
        val layout: Layout,
        val expandToggleVisible: Boolean,
        val footerVisible: Boolean,
        val conversion: Boolean
    ) {
        val visible: Boolean get() = layout != Layout.HIDDEN
        val visibleRows: Int
            get() = when (layout) {
                Layout.HIDDEN -> 0
                Layout.COLLAPSED -> 1
                Layout.EXPANDED -> EXPANDED_ROWS
            }
    }

    /**
     * A candidate list exists whenever there is at least one native candidate
     * or the raw-romaji row. It is hidden only for direct fields or when there
     * is nothing to list. The panel name "candidates" is the expanded state;
     * every other panel (menu/history/...) leaves the list collapsed so the
     * other panel keeps its own presentation underneath.
     */
    fun decide(
        directField: Boolean,
        panel: String,
        conversion: Boolean,
        candidateCount: Int,
        rawCandidate: Boolean
    ): State {
        if (directField) return State(Layout.HIDDEN, expandToggleVisible = false, footerVisible = false, conversion = conversion)
        val total = candidateCount.coerceAtLeast(0) + if (rawCandidate) 1 else 0
        if (total <= 0) return State(Layout.HIDDEN, expandToggleVisible = false, footerVisible = false, conversion = conversion)
        val expanded = panel == "candidates"
        return State(
            layout = if (expanded) Layout.EXPANDED else Layout.COLLAPSED,
            expandToggleVisible = expanded || total >= 2,
            footerVisible = expanded,
            conversion = conversion
        )
    }
}
