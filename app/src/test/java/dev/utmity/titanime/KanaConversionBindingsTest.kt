package dev.utmity.titanime

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KanaConversionBindingsTest {
    private val letters = listOf(KeyEvent.KEYCODE_F, KeyEvent.KEYCODE_Z, KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_C, KeyEvent.KEYCODE_Q)

    @Test fun symDigitPositionsMapToF6ThroughF10() {
        assertEquals(KanaConversion.HIRAGANA, KanaConversionBindings.resolve(KeyEvent.KEYCODE_F, false, false, sym = true))
        assertEquals(KanaConversion.FULLWIDTH_KATAKANA, KanaConversionBindings.resolve(KeyEvent.KEYCODE_Z, false, false, sym = true))
        assertEquals(KanaConversion.HALFWIDTH_KATAKANA, KanaConversionBindings.resolve(KeyEvent.KEYCODE_X, false, false, sym = true))
        assertEquals(KanaConversion.FULLWIDTH_ROMAJI, KanaConversionBindings.resolve(KeyEvent.KEYCODE_C, false, false, sym = true))
        assertEquals(KanaConversion.HALFWIDTH_ROMAJI, KanaConversionBindings.resolve(KeyEvent.KEYCODE_Q, false, false, sym = true))
    }

    @Test fun symIsRequiredAndPlainLettersAreIgnored() {
        for (keyCode in letters) {
            assertNull(KanaConversionBindings.resolve(keyCode, false, false))
            assertNull(KanaConversionBindings.resolve(keyCode, false, false, sym = false))
        }
    }

    @Test fun symWithFnOrShiftIsRejected() {
        for (keyCode in letters) {
            assertNull(KanaConversionBindings.resolve(keyCode, false, true, sym = true))
            assertNull(KanaConversionBindings.resolve(keyCode, true, false, sym = true))
        }
    }

    @Test fun otherModifiersAndKeysAreIgnored() {
        for (keyCode in letters) {
            assertNull(KanaConversionBindings.resolve(keyCode, false, false, ctrl = true, sym = true))
            assertNull(KanaConversionBindings.resolve(keyCode, false, false, alt = true, sym = true))
            assertNull(KanaConversionBindings.resolve(keyCode, false, false, meta = true, sym = true))
        }
        assertNull(KanaConversionBindings.resolve(KeyEvent.KEYCODE_Y, false, false, sym = true))
        assertNull(KanaConversionBindings.resolve(KeyEvent.KEYCODE_U, false, false, sym = true))
        assertNull(KanaConversionBindings.resolve(KeyEvent.KEYCODE_I, false, false, sym = true))
        assertNull(KanaConversionBindings.resolve(KeyEvent.KEYCODE_O, false, false, sym = true))
        assertNull(KanaConversionBindings.resolve(KeyEvent.KEYCODE_P, false, false, sym = true))
        assertNull(KanaConversionBindings.resolve(KeyEvent.KEYCODE_D, false, false, sym = true))
        assertNull(KanaConversionBindings.resolve(KeyEvent.KEYCODE_DPAD_UP, false, false, sym = true))
    }
}
