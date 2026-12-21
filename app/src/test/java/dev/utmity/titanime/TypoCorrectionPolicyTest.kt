package dev.utmity.titanime

import org.junit.Assert.*
import org.junit.Test

class TypoCorrectionPolicyTest {
    @Test fun vowelInsertionRepairsImpossibleCluster() {
        assertEquals("katakana", TypoCorrectionPolicy.corrections("ktakana").first())
        assertEquals("arigato", TypoCorrectionPolicy.corrections("arigto").first())
        assertEquals("akari", TypoCorrectionPolicy.corrections("akri").first())
    }

    @Test fun vowelInsertionAfterTrailingConsonant() {
        val corrections = TypoCorrectionPolicy.corrections("sush")
        assertTrue("sushi" in corrections)
        assertTrue(corrections.indexOf("sushi") <= 1)
    }

    @Test fun validClustersAreNotRepaired() {
        // ん before a consonant, っ doubling and sh/ch digraphs are romaji.
        assertFalse("kanaji" in TypoCorrectionPolicy.corrections("kanji", 50))
        assertFalse("katata" in TypoCorrectionPolicy.corrections("katta", 50))
        assertFalse("susuhi" in TypoCorrectionPolicy.corrections("sushi", 50))
        assertEquals(0, TypoCorrectionPolicy.penalty("kanji"))
        assertEquals(0, TypoCorrectionPolicy.penalty("katta"))
        assertEquals(0, TypoCorrectionPolicy.penalty("konnichiha"))
    }

    @Test fun droppedConsonantInsertion() {
        assertEquals("kanji", TypoCorrectionPolicy.corrections("kaji").first())
        assertEquals("hon", TypoCorrectionPolicy.corrections("ho").first())
        assertEquals("sushi", TypoCorrectionPolicy.corrections("susi").first())
        assertTrue("katta" in TypoCorrectionPolicy.corrections("kata"))
        assertTrue("kyoto" in TypoCorrectionPolicy.corrections("koto"))
    }

    @Test fun adjacentKeySubstitution() {
        // m and n are neighbours on the bottom row.
        assertTrue("katakana" in TypoCorrectionPolicy.corrections("katakama", 50))
        // A substitution that repairs a broken cluster ranks near the top.
        assertTrue("sushi" in TypoCorrectionPolicy.corrections("suxhi"))
    }

    @Test fun suspiciousGate() {
        assertTrue(TypoCorrectionPolicy.isSuspicious("ktakana"))
        assertTrue(TypoCorrectionPolicy.isSuspicious("sush"))
        assertTrue(TypoCorrectionPolicy.isSuspicious("susi"))
        assertFalse(TypoCorrectionPolicy.isSuspicious("katakana"))
        assertFalse(TypoCorrectionPolicy.isSuspicious("sushi"))
        assertFalse(TypoCorrectionPolicy.isSuspicious("kanji"))
    }

    @Test fun displayGateOpensWhenMozcHasNoKanjiCandidate() {
        // Plausible romaji from a dropped ん: structural gate stays shut,
        // but kana/ASCII-only candidates mean Mozc is stuck too.
        assertFalse(TypoCorrectionPolicy.isSuspicious("kaji"))
        assertTrue(TypoCorrectionPolicy.shouldDisplay("kaji", listOf("かじ", "カジ", "kaji")))
        assertTrue(TypoCorrectionPolicy.shouldDisplay("katakama", listOf("かたかま")))
        // A kanji candidate means conversion is working; stay quiet.
        assertFalse(TypoCorrectionPolicy.shouldDisplay("kanji", listOf("漢字", "かんじ")))
        assertFalse(TypoCorrectionPolicy.shouldDisplay("sushi", listOf("寿司")))
        // Short readings and broken structure keep the old behaviour.
        assertFalse(TypoCorrectionPolicy.shouldDisplay("ho", listOf("ほ")))
        assertTrue(TypoCorrectionPolicy.shouldDisplay("ktakana", listOf("片仮名")))
    }

    @Test fun inputGuardsAndResultShape() {
        assertEquals(emptyList<String>(), TypoCorrectionPolicy.corrections("かな"))
        assertEquals(emptyList<String>(), TypoCorrectionPolicy.corrections("a"))
        assertEquals(emptyList<String>(), TypoCorrectionPolicy.corrections(""))
        assertEquals(emptyList<String>(), TypoCorrectionPolicy.corrections("kata", 0))
        assertEquals("katakana", TypoCorrectionPolicy.corrections("KTAKANA").first())
        val corrections = TypoCorrectionPolicy.corrections("ktakana", 5)
        assertEquals(5, corrections.size)
        assertEquals(corrections.distinct(), corrections)
        assertFalse("ktakana" in corrections)
    }
}
