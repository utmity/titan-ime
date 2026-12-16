package dev.utmity.titanime

/**
 * Decides whether producing a new Mozc output should open or close the
 * expanded candidate panel. Kept pure so the transition rules (fresh
 * conversion start, manual-close suppression, conversion end) are testable
 * without Android views or a native engine.
 */
internal object CandidateAutoOpenPolicy {
    enum class Action { NONE, OPEN, CLOSE }

    fun decide(
        directField: Boolean,
        panel: String,
        wasConversion: Boolean,
        conversion: Boolean,
        candidateCount: Int,
        conversionPanelDismissed: Boolean
    ): Action {
        if (directField) return Action.NONE
        if (panel == "candidates" && wasConversion && !conversion) return Action.CLOSE
        if (panel.isNotEmpty()) return Action.NONE
        if (!conversion || wasConversion || conversionPanelDismissed) return Action.NONE
        if (candidateCount < 2) return Action.NONE
        return Action.OPEN
    }
}
