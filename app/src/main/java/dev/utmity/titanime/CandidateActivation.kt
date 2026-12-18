package dev.utmity.titanime

/**
 * How activating one candidate is carried out, in either the collapsed or
 * expanded form of the unified list.
 *
 * A tap commits only the chosen part, never the whole composition and
 * never a mere highlight: Mozc's SUBMIT_CANDIDATE selects the candidate
 * and commits the segments from the head up to the focused one, leaving
 * the remaining segments uncommitted so they can still be changed.
 * Before conversion starts the candidates are predictions, and the same
 * command submits the suggestion. Only an explicit commit request (Enter in
 * the list) highlights the chosen candidate and then commits the whole
 * composition.
 */
internal object CandidateActivation {
    enum class Action { SUBMIT, SUBMIT_SEGMENT, HIGHLIGHT_AND_COMMIT }

    fun action(converted: Boolean, explicitCommit: Boolean): Action = when {
        !converted -> Action.SUBMIT
        explicitCommit -> Action.HIGHLIGHT_AND_COMMIT
        else -> Action.SUBMIT_SEGMENT
    }

    /**
     * Whether Enter commits the typed reading (hiragana) instead of the
     * focused candidate. Prediction candidates are only suggestions: the
     * first one is often a kanji the user never asked for, so an Enter
     * pressed without explicitly selecting a candidate must not submit it.
     * Once conversion has started, or the user has moved the selection
     * themselves, Enter commits the selected candidate as before. The
     * reading default can be turned off in settings to restore the old
     * "Enter submits the first prediction" behavior.
     */
    fun enterCommitsReading(
        converted: Boolean,
        explicitSelection: Boolean,
        readingDefault: Boolean
    ): Boolean = readingDefault && !converted && !explicitSelection
}
