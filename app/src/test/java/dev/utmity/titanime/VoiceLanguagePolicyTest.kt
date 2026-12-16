package dev.utmity.titanime

import org.junit.Assert.*
import org.junit.Test

class VoiceLanguagePolicyTest {
    @Test fun preferredAndDeviceLanguage() {
        assertEquals("ja-JP", VoiceLanguagePolicy.primary("ja", "en-GB"))
        assertEquals("en-US", VoiceLanguagePolicy.primary("en", "ja-JP"))
        assertEquals("en-GB", VoiceLanguagePolicy.primary("auto", "en-GB"))
    }
    @Test fun unsupportedSwitchRetriesOnlyOnce() {
        for (error in listOf(5, 12, 13)) {
            assertTrue(VoiceLanguagePolicy.retryWithoutSwitch(true, error))
            assertFalse(VoiceLanguagePolicy.retryWithoutSwitch(false, error))
        }
        for (error in listOf(1, 2, 6, 7, 9)) assertFalse(VoiceLanguagePolicy.retryWithoutSwitch(true, error))
    }
    @Test fun everyKnownErrorCodeHasGuidance() {
        for (error in 1..14) assertTrue("error $error", VoiceLanguagePolicy.describeError(error).isNotBlank())
        assertEquals("音声が検出されませんでした", VoiceLanguagePolicy.describeError(6))
        assertEquals("音声を認識できませんでした", VoiceLanguagePolicy.describeError(7))
        assertEquals("リクエストが多すぎます。しばらく待って再試行してください", VoiceLanguagePolicy.describeError(10))
        assertEquals("不明なエラー", VoiceLanguagePolicy.describeError(999))
        assertNotEquals(VoiceLanguagePolicy.describeError(6), VoiceLanguagePolicy.describeError(999))
    }
    @Test fun languageTagsUsedByPolicyMatchDetectionAllowList() {
        assertEquals("ja-JP", VoiceLanguagePolicy.JAPANESE)
        assertEquals("en-US", VoiceLanguagePolicy.ENGLISH)
        assertEquals(VoiceLanguagePolicy.JAPANESE, VoiceLanguagePolicy.primary("ja", "en-GB"))
        assertEquals(VoiceLanguagePolicy.ENGLISH, VoiceLanguagePolicy.primary("en", "ja-JP"))
    }
}
