package dev.utmity.titanime

import android.text.InputType
import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SymEnterNewlinePolicyTest {
    private val multiline = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
    private val singleLine = InputType.TYPE_CLASS_TEXT

    @Test fun symEnterInMultilineFieldInsertsNewline() {
        assertTrue(SymEnterNewlinePolicy.matches(KeyEvent.KEYCODE_ENTER, true, multiline))
        assertTrue(SymEnterNewlinePolicy.matches(KeyEvent.KEYCODE_NUMPAD_ENTER, true, multiline))
    }

    @Test fun plainEnterKeepsOrdinaryBehaviour() {
        assertFalse(SymEnterNewlinePolicy.matches(KeyEvent.KEYCODE_ENTER, false, multiline))
    }

    @Test fun singleLineAndNonTextFieldsAreExcluded() {
        assertFalse(SymEnterNewlinePolicy.matches(KeyEvent.KEYCODE_ENTER, true, singleLine))
        assertFalse(SymEnterNewlinePolicy.matches(
            KeyEvent.KEYCODE_ENTER, true,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
    }

    @Test fun otherKeysAreNotAffected() {
        assertFalse(SymEnterNewlinePolicy.matches(KeyEvent.KEYCODE_SPACE, true, multiline))
    }
}
