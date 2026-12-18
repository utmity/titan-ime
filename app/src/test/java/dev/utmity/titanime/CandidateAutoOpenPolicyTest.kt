package dev.utmity.titanime

import org.junit.Assert.assertEquals
import org.junit.Test

class CandidateAutoOpenPolicyTest {
    private fun decide(
        directField: Boolean = false,
        panel: String = "",
        wasConversion: Boolean = false,
        conversion: Boolean = false,
        candidateCount: Int = 2,
        conversionPanelDismissed: Boolean = false
    ) = CandidateAutoOpenPolicy.decide(directField, panel, wasConversion, conversion,
        candidateCount, conversionPanelDismissed)

    @Test fun freshConversionStartOpensWithAtLeastTwoCandidates() {
        assertEquals(CandidateAutoOpenPolicy.Action.OPEN,
            decide(wasConversion = false, conversion = true, candidateCount = 2))
        assertEquals(CandidateAutoOpenPolicy.Action.OPEN,
            decide(wasConversion = false, conversion = true, candidateCount = 8))
    }

    @Test fun predictionOnlyNeverAutoOpens() {
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(wasConversion = false, conversion = false, candidateCount = 8))
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(wasConversion = true, conversion = false, candidateCount = 8))
    }

    @Test fun furtherOutputsInSameConversionDoNotReopen() {
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(wasConversion = true, conversion = true, panel = "", candidateCount = 8))
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(wasConversion = true, conversion = true, panel = "candidates", candidateCount = 8))
    }

    @Test fun fewerThanTwoCandidatesDoesNotOpen() {
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(wasConversion = false, conversion = true, candidateCount = 0))
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(wasConversion = false, conversion = true, candidateCount = 1))
    }

    @Test fun manualCloseSuppressesReopen() {
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(wasConversion = false, conversion = true, conversionPanelDismissed = true))
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(wasConversion = true, conversion = true, conversionPanelDismissed = true))
    }

    @Test fun conversionEndClosesCandidatePanel() {
        assertEquals(CandidateAutoOpenPolicy.Action.CLOSE,
            decide(panel = "candidates", wasConversion = true, conversion = false, candidateCount = 1))
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(panel = "candidates", wasConversion = false, conversion = false, candidateCount = 2))
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(panel = "menu", wasConversion = true, conversion = false))
    }

    @Test fun directFieldAndOtherPanelsBlockAutoOpen() {
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(directField = true, wasConversion = false, conversion = true, candidateCount = 8))
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(panel = "menu", wasConversion = false, conversion = true, candidateCount = 8))
        assertEquals(CandidateAutoOpenPolicy.Action.NONE,
            decide(panel = "history", wasConversion = false, conversion = true, candidateCount = 8))
    }
}
