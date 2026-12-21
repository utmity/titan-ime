package dev.utmity.titanime

import org.junit.Assert.*
import org.junit.Test

class VoiceCandidateRerankPolicyTest {
    @Test fun noContextOrSingleCandidateKeepsRecognizerOrder() {
        val candidates = listOf("雨です", "晴れです")
        assertEquals(candidates, VoiceCandidateRerankPolicy.rerank(candidates, ""))
        assertEquals(candidates, VoiceCandidateRerankPolicy.rerank(candidates, "  "))
        assertEquals(listOf("雨です"), VoiceCandidateRerankPolicy.rerank(listOf("雨です"), "今日は"))
        assertEquals(emptyList<String>(), VoiceCandidateRerankPolicy.rerank(emptyList(), "今日は"))
    }

    @Test fun wordAlreadyInContextIsPromoted() {
        // 東京 and 天気 already appear in the context; 東響 does not.
        assertEquals(
            listOf("東京の天気です", "東響の天気です"),
            VoiceCandidateRerankPolicy.rerank(listOf("東響の天気です", "東京の天気です"), "東京の天気は")
        )
    }

    @Test fun duplicatedParticleAfterParticleIsDemoted() {
        assertEquals(
            listOf("東京へ行きます", "は東京へ行きます"),
            VoiceCandidateRerankPolicy.rerank(listOf("は東京へ行きます", "東京へ行きます"), "私は")
        )
    }

    @Test fun closingPunctuationAfterSentenceEndIsDemoted() {
        assertEquals(
            listOf("明日も晴れます", "、明日も晴れます"),
            VoiceCandidateRerankPolicy.rerank(listOf("、明日も晴れます", "明日も晴れます"), "今日は晴れです。")
        )
    }

    @Test fun conjunctionAfterSentenceEndIsPromoted() {
        // しかし must not be misread as the particle しか.
        assertEquals(
            listOf("しかし明日は晴れます", "は明日晴れます"),
            VoiceCandidateRerankPolicy.rerank(listOf("は明日晴れます", "しかし明日は晴れます"), "雨です。")
        )
    }

    @Test fun counterAfterDigitIsPromoted() {
        assertEquals(
            listOf("円です", "です"),
            VoiceCandidateRerankPolicy.rerank(listOf("です", "円です"), "値段は3")
        )
    }

    @Test fun echoOfCommittedTailIsDemoted() {
        assertEquals(
            listOf("ございます", "ありがとう"),
            VoiceCandidateRerankPolicy.rerank(listOf("ありがとう", "ございます"), "ありがとう")
        )
    }

    @Test fun weakSignalDoesNotOverturnRecognizerOrder() {
        // Both continuations are equally natural after 今日は; the
        // recognizer's own order stands.
        val candidates = listOf("雨です", "晴れです")
        assertEquals(candidates, VoiceCandidateRerankPolicy.rerank(candidates, "今日は"))
        val natural = listOf("東京へ行きます", "は東京へ行きます")
        assertEquals(natural, VoiceCandidateRerankPolicy.rerank(natural, "私は"))
    }

    @Test fun blankHypothesisSinksAndDuplicatesAreKept() {
        assertEquals(
            listOf("雨です", ""),
            VoiceCandidateRerankPolicy.rerank(listOf("", "雨です"), "今日は")
        )
        assertEquals(2, VoiceCandidateRerankPolicy.rerank(listOf("雨です", "雨です"), "今日は").size)
    }
}
