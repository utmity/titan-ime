package dev.utmity.titanime

import android.text.InputType
import android.view.KeyEvent

/**
 * SYM+Enter inserts a literal newline instead of delivering the Enter key,
 * for chat fields where Enter means send. Only multiline text fields are
 * eligible; single-line fields keep the ordinary Enter behaviour.
 */
internal object SymEnterNewlinePolicy {
    fun matches(keyCode: Int, symPressed: Boolean, inputType: Int): Boolean {
        if (keyCode != KeyEvent.KEYCODE_ENTER && keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER) return false
        if (!symPressed) return false
        if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        return inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
    }
}
