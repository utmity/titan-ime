package dev.utmity.titanime

import android.view.KeyEvent

internal enum class KanaConversion { HIRAGANA, FULLWIDTH_KATAKANA, HALFWIDTH_KATAKANA, FULLWIDTH_ROMAJI, HALFWIDTH_ROMAJI }

internal object KanaConversionBindings {
    fun resolve(keyCode: Int, shift: Boolean, fnHeld: Boolean,
        ctrl: Boolean = false, alt: Boolean = false, meta: Boolean = false, sym: Boolean = false): KanaConversion? {
        if (!sym || shift || fnHeld || ctrl || alt || meta) return null
        return when (keyCode) {
            KeyEvent.KEYCODE_F -> KanaConversion.HIRAGANA
            KeyEvent.KEYCODE_Z -> KanaConversion.FULLWIDTH_KATAKANA
            KeyEvent.KEYCODE_X -> KanaConversion.HALFWIDTH_KATAKANA
            KeyEvent.KEYCODE_C -> KanaConversion.FULLWIDTH_ROMAJI
            KeyEvent.KEYCODE_Q -> KanaConversion.HALFWIDTH_ROMAJI
            else -> null
        }
    }
}
