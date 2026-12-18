package dev.utmity.titanime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateListLayoutPolicyTest {
    private fun decide(
        directField: Boolean = false,
        panel: String = "",
        conversion: Boolean = false,
        candidateCount: Int = 2,
        rawCandidate: Boolean = false
    ) = CandidateListLayoutPolicy.decide(directField, panel, conversion, candidateCount, rawCandidate)

    @Test fun directFieldHasNoList() {
        val state = decide(directField = true, candidateCount = 8, rawCandidate = true)
        assertEquals(CandidateListLayoutPolicy.Layout.HIDDEN, state.layout)
        assertFalse(state.visible)
        assertEquals(0, state.visibleRows)
        assertFalse(state.expandToggleVisible)
    }

    @Test fun noCandidatesAndNoRawRowHideTheList() {
        assertEquals(CandidateListLayoutPolicy.Layout.HIDDEN, decide(candidateCount = 0).layout)
        assertEquals(CandidateListLayoutPolicy.Layout.HIDDEN,
            decide(candidateCount = 0, panel = "candidates", conversion = true).layout)
    }

    @Test fun predictionStartsCollapsedToASingleRow() {
        val state = decide(conversion = false, candidateCount = 8)
        assertEquals(CandidateListLayoutPolicy.Layout.COLLAPSED, state.layout)
        assertEquals(1, state.visibleRows)
        assertTrue(state.visible)
        assertFalse(state.footerVisible)
    }

    @Test fun aCollapsedConversionStaysCollapsed() {
        val state = decide(conversion = true, candidateCount = 8)
        assertEquals(CandidateListLayoutPolicy.Layout.COLLAPSED, state.layout)
        assertEquals(1, state.visibleRows)
        assertTrue(state.conversion)
    }

    @Test fun theCandidatesPanelIsTheExpandedForm() {
        val state = decide(panel = "candidates", conversion = true, candidateCount = 8)
        assertEquals(CandidateListLayoutPolicy.Layout.EXPANDED, state.layout)
        assertEquals(CandidateListLayoutPolicy.EXPANDED_ROWS, state.visibleRows)
        assertTrue(state.expandToggleVisible)
        assertTrue(state.footerVisible)
    }

    @Test fun otherPanelsLeaveTheCandidateListCollapsed() {
        assertEquals(CandidateListLayoutPolicy.Layout.COLLAPSED, decide(panel = "menu", candidateCount = 8).layout)
        assertEquals(CandidateListLayoutPolicy.Layout.COLLAPSED, decide(panel = "history", candidateCount = 8).layout)
        assertEquals(CandidateListLayoutPolicy.Layout.COLLAPSED, decide(panel = "transform", candidateCount = 8).layout)
    }

    @Test fun rawRomajiCountsAsAListItem() {
        val rawOnly = decide(candidateCount = 0, rawCandidate = true)
        assertEquals(CandidateListLayoutPolicy.Layout.COLLAPSED, rawOnly.layout)
        assertFalse(rawOnly.expandToggleVisible)
        assertFalse(rawOnly.footerVisible)

        val nativeAndRaw = decide(candidateCount = 1, rawCandidate = true)
        assertEquals(CandidateListLayoutPolicy.Layout.COLLAPSED, nativeAndRaw.layout)
        assertTrue(nativeAndRaw.expandToggleVisible)
    }

    @Test fun conversionStateIsCarriedForFooterHinting() {
        assertTrue(decide(conversion = true, candidateCount = 8).conversion)
        assertFalse(decide(conversion = false, candidateCount = 8).conversion)
    }
}
