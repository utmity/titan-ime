package dev.utmity.titanime

import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.Output
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.Preedit
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.SessionCommand
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCandidateWindow.CandidateWord
import org.mozc.android.inputmethod.japanese.protobuf.ProtoCommands.KeyEvent as MozcKey

private const val KEYBOARD_SURFACE_SOURCE = 1048584
private const val SWIPE_TIMEOUT_MS = 250L
private const val SWIPE_MAX_EXTRACTED = 16384
private const val SWIPE_BOUNDARY_PROBE = 4096
// Retained probe diagnostic lines shown under the toolbar row, and how
// long after keyboard-surface motion a key event still counts as possibly
// OS-injected for the probe history.
private const val PROBE_HISTORY_LINES = 8
private const val PROBE_KEY_WINDOW_MS = 500L
private const val DPAD_FALLBACK_QUIET_MS = 2000L

/** Physical routing belongs here; Japanese composition and conversion belong to Mozc. */
class TitanImeService : InputMethodService() {
    private val preferences by lazy { ImePreferences(this) }
    // Derived from ImePreferences, the single settings cache. Recomputed only
    // inside its change callback, which runs after the snapshot is updated,
    // so this can never be rebuilt from stale values. Every other setting is
    // read straight from ImePreferences at the point of use (a field read,
    // not a store access), keeping exactly one cache in the process.
    private var shortcutProfile = ShortcutProfile(null, null, null)
    private val rawRomaji = RawRomajiTrace()
    private var toolbarRow: LinearLayout? = null
    private var toolbarSpacer: View? = null
    private fun onPreferencesChanged(key: String?) {
        if (key == null || key == "input_mode") {
            val selected = preferences.inputMode
            if (selected != inputMode) changeInputMode(selected, persist = false)
        }
        if (inputMode == InputMode.QWERTY && japanese != preferences.japanese && (key == null || key == "japanese")) {
            if (currentInputStarted && !directField) currentInputConnection?.let { commitComposition(it) }
            japanese = preferences.japanese
            if (currentInputStarted) publishInputMode()
            refreshStrip()
        }
        if (key == null || key.startsWith("shortcut_") ||
            key in setOf("toggle", "clipboard_key", "transform_key"))
            shortcutProfile = preferences.shortcuts()
        if (key == null || key == "toolbar_mode") refreshStrip()
        if (key == null || key.startsWith("lock_")) {
            modifierLock.clear()
            refreshStrip(updateVisibility = false)
        }
        if (key == null || key == "swipe_enabled" || key == "swipe_sensitivity" ||
            key == "swipe_acceleration") resetSwipe()
        if (key == null || key == "swipe_probe") {
            if (!preferences.swipeProbe) clearProbeHistory()
            refreshStrip(updateVisibility = false)
        }
    }
    private var engine: MozcEngine? = null
    private var inputMode = InputMode.QWERTY
    private val numericCycle = TwelveKeyNumericCycle()
    private var japanese = false
    private var directField = false
    private var selectedReading: Pair<Int, Int>? = null
    private var compositionStart = -1
    private var preedit = ""
    private var output = Output.getDefaultInstance()
    // One candidate list: the same grid is shown one row high (collapsed) or
    // at the full three-row height (expanded). The toolbar buttons sit in their
    // own row directly above it.
    private var candidateListHost: LinearLayout? = null
    private var candidateFooter: TextView? = null
    private var menuButton: TextView? = null
    private var imeSwitcherButton: TextView? = null
    private var customImeSwitcherVisible = false
    private var modeButton: TextView? = null
    private var lockBadge: TextView? = null
    // Keyboard-surface swipe probe (observation only, see probeMotion):
    // latest event summary shown under the toolbar row. Removed once the
    // on-device event route is known.
    private var probeLabel: TextView? = null
    // Diagnostic history, newest last: a single transient line was
    // unreadable on device, and a boundary swipe throws focus (and the
    // IME window) away before the line can be read. The history lives in
    // service memory only and is deliberately not cleared on window
    // hidden / input finished, so it can be read when the IME next opens.
    private val probeHistory = ArrayDeque<String>()
    private val probeHistoryKeys = ArrayDeque<String>()
    private val probeHistoryCounts = mutableMapOf<String, Int>()
    private val probeHistorySeqs = mutableMapOf<String, Int>()
    private var probeSeq = 0
    // Event time of the latest keyboard-surface motion, for attributing
    // key events that arrive during a swipe or just after it ends.
    private var lastSwipeMotionAt = 0L
    private var dpadFallbackWordCount = 0
    private var probeDownX = 0f
    private var probeDownY = 0f
    private var probeMoveCount = 0
    // Keyboard-surface swipe state. One gesture at a time: modifiers are
    // snapshotted when the gesture starts and fixed until ACTION_UP (or a
    // no-input timeout, if an Up is ever lost). heldModifierKeys tracks the
    // physical modifier keys because MotionEvent meta does not carry them.
    private val heldModifierKeys = mutableSetOf<Int>()
    private var swipePolicy: SwipeStepPolicy? = null
    private var swipeRejected = false
    private var swipeShift = false
    private var swipeSym = false
    private var swipeCtrl = false
    private var swipeAlt = false
    private var swipeAccepted = false
    private var swipeLastX = 0f
    private var swipeLastY = 0f
    private var swipeLastEventTime = 0L
    private var swipeGeneration = -1L
    private val modifierLock = ModifierLockPolicy()
    // App-delivery route for presses whose locked meta was injected with
    // sendKeyEvent: the matching repeats and Up must follow the same route
    // with the same added bits, even if the latch changes mid-press. Entries
    // outlive a latch clear; a stale generation only consumes its own
    // repeats/Up and never sends into the new editor.
    private data class InjectedPress(val bits: Int, val generation: Long, val downTime: Long)
    private val injectedKeys = mutableMapOf<Long, InjectedPress>()
    private var microphoneButton: android.widget.ImageButton? = null
    private var expandButton: TextView? = null
    private var expandedIndex = 0
    // The preedit for which the user explicitly moved the candidate
    // selection (Fn+J/K navigation). Enter on a mere prediction commits
    // the hiragana reading unless this matches the current preedit, so
    // typing more (which changes the preedit) clears the explicit choice.
    private var candidateSelectionExplicitFor: String? = null
    private fun candidateSelectionExplicit(): Boolean =
        preedit.isNotEmpty() && candidateSelectionExplicitFor == preedit
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private var supportPanel: LinearLayout? = null
    // Unified candidate grid: one reusable ScrollView whose cells are pooled.
    // The grid is rebuilt only when the candidate set changes; moving the
    // selection restyles two cells and scrolls the selected row into view.
    private var candidateGridScroll: android.widget.ScrollView? = null
    private var candidateGridRows: LinearLayout? = null
    private val candidateCellPool = mutableListOf<TextView>()
    private val candidateRowPool = mutableListOf<LinearLayout>()
    private var candidateGridKey: String? = null
    private var candidateGridSelected = -1
    private var candidateCellRippleRes = 0
    private val candidateCellClickListener = View.OnClickListener { view ->
        (view.tag as? Int)?.let { submitExpanded(it) }
    }
    private val voice by lazy { VoiceInput(this) }
    private var voiceStatus = ""
    private var inlineVisible = false
    private var transformIndex = 0
    private var currentClipboard: CurrentClipboard = CurrentClipboard.Empty
    private var historyRows: List<ClipboardPanel.Row> = emptyList()
    // Set when the candidate panel is closed by the user during an active
    // conversion. A fresh conversion start (non-conversion -> conversion)
    // resets it; further Space presses in the same conversion must not auto-open.
    private var conversionPanelDismissed = false
    private var panel = ""
        set(value) {
            if (field == "candidates" && value != "candidates" && output.preedit.hasHighlightedPosition())
                conversionPanelDismissed = true
            field = value
            if (value != "history") {
                currentClipboard = CurrentClipboard.Empty
                historyRows = emptyList()
            }
        }
    private var historyIndex = 0
    private var inlineBatch: InlineBatch<View>? = null
    private var autofillRow: LinearLayout? = null
    private val history by lazy { ClipboardHistory(this) }
    private val clipboard by lazy { getSystemService(android.content.ClipboardManager::class.java) }
    private val clipListener = android.content.ClipboardManager.OnPrimaryClipChangedListener {
        if (currentInputStarted && !directField) {
            val captureAllowed = history.enabled && currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0
            if (captureAllowed || panel == "history") {
                val snapshot = ClipboardTextReader.read(clipboard)
                if (captureAllowed) (snapshot as? CurrentClipboard.Text)?.let { history.capture(it.value, it.sensitive) }
                if (panel == "history") {
                    currentClipboard = snapshot
                    historyIndex = 0
                    renderPanel()
                }
            }
        }
    }
    private val titanFnDevices = mutableSetOf<Int>()
    // True only if every Down in this physical press was consumed. If any
    // repeat reached the app, the matching Up must also reach it.
    // Keys are packed into a Long so the per-keystroke path does not allocate
    // a Pair for every Down/Up.
    private val consumedKeys = mutableMapOf<Long, Boolean>()
    // Esc/Back presses that closed a panel: their repeats and matching Up are
    // consumed too, so one held/duplicated dismiss key cannot reach Mozc or the app.
    private val panelDismissedKeys = mutableSetOf<Long>()
    // OS-injected DPAD presses consumed on Down (packed key -> downTime):
    // their repeats and matching Up are consumed too, even if the swipe
    // window has passed by then. See InjectedDpadPolicy.
    private val consumedInjectedDpad = mutableMapOf<Long, Long>()
    private fun packedKey(deviceId: Int, keyCode: Int) =
        (deviceId.toLong() shl 32) or (keyCode.toLong() and 0xFFFF_FFFFL)

    private fun modifierOf(keyCode: Int): ModifierLockPolicy.Modifier? = when (keyCode) {
        KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> ModifierLockPolicy.Modifier.SHIFT
        KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> ModifierLockPolicy.Modifier.ALT
        KeyEvent.KEYCODE_SYM -> ModifierLockPolicy.Modifier.SYM
        KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> ModifierLockPolicy.Modifier.CTRL
        else -> null
    }

    private fun ModifierLockPolicy.Modifier.metaBit(): Int = when (this) {
        ModifierLockPolicy.Modifier.SHIFT -> KeyEvent.META_SHIFT_ON
        ModifierLockPolicy.Modifier.ALT -> KeyEvent.META_ALT_ON
        ModifierLockPolicy.Modifier.SYM -> KeyEvent.META_SYM_ON
        ModifierLockPolicy.Modifier.CTRL -> KeyEvent.META_CTRL_ON
    }

    private fun ModifierLockPolicy.Modifier.physicallyHeld(event: KeyEvent): Boolean = when (this) {
        ModifierLockPolicy.Modifier.SHIFT -> event.isShiftPressed
        ModifierLockPolicy.Modifier.ALT -> event.isAltPressed
        ModifierLockPolicy.Modifier.SYM -> event.isSymPressed
        ModifierLockPolicy.Modifier.CTRL -> event.isCtrlPressed
    }

    private fun KeyEvent.withMeta(meta: Int, flags: Int = this.flags): KeyEvent {
        val normalized = KeyEvent.normalizeMetaState(meta)
        if (normalized == metaState && flags == this.flags) return this
        return KeyEvent(downTime, eventTime, action, keyCode, repeatCount,
            normalized, deviceId, scanCode, flags, source)
    }

    private fun KeyEvent.lockPhysicalKey() =
        ModifierLockPolicy.PhysicalKey(deviceId, keyCode, scanCode)

    // Locking is a QWERTY physical-keyboard feature: direct fields (password,
    // number, etc.) and the twelve-key modes keep their existing routing.
    private fun lockEligible(): Boolean =
        !directField && inputMode == InputMode.QWERTY && currentInputStarted

    private fun noteModifierDown(event: KeyEvent) {
        if (isTitanFn(event)) titanFnDevices.add(event.deviceId)
        if (event.keyCode == KeyEvent.KEYCODE_SHIFT_LEFT || event.keyCode == KeyEvent.KEYCODE_SHIFT_RIGHT ||
            event.keyCode == KeyEvent.KEYCODE_SYM ||
            event.keyCode == KeyEvent.KEYCODE_CTRL_LEFT || event.keyCode == KeyEvent.KEYCODE_CTRL_RIGHT ||
            event.keyCode == KeyEvent.KEYCODE_ALT_LEFT || event.keyCode == KeyEvent.KEYCODE_ALT_RIGHT)
            heldModifierKeys.add(event.keyCode)
        val fnHeld = event.isFunctionPressed || event.deviceId in titanFnDevices
        val modifier = modifierOf(event.keyCode)?.takeIf {
            lockEligible() && PhysicalKeyboardPolicy.isTitanKeyboard(event.device) &&
                preferences.modifierLockEnabled(it)
        }
        val anotherHeld = modifier != null && (fnHeld || event.isMetaPressed ||
            ModifierLockPolicy.Modifier.entries.any {
                it != modifier && it.physicallyHeld(event)
            })
        modifierLock.onDown(event.lockPhysicalKey(), event.downTime,
            event.repeatCount, modifier, anotherHeld)
    }

    /** Locked meta bits that are not already physically present on [raw]. */
    private fun addedLockBits(raw: KeyEvent): Int {
        if (!modifierLock.anyLocked() || !lockEligible() ||
            !PhysicalKeyboardPolicy.isTitanKeyboard(raw.device) ||
            KeyEvent.isModifierKey(raw.keyCode) || isTitanFn(raw) ||
            raw.keyCode == KeyEvent.KEYCODE_SYM || raw.keyCode == KeyEvent.KEYCODE_FUNCTION ||
            raw.keyCode == KeyEvent.KEYCODE_ESCAPE || raw.keyCode == KeyEvent.KEYCODE_BACK) return 0
        var bits = 0
        for (modifier in ModifierLockPolicy.Modifier.entries) {
            if (modifierLock.isLocked(modifier) && !modifier.physicallyHeld(raw))
                bits = bits or modifier.metaBit()
        }
        return bits
    }

    /**
     * Hand a key the IME did not consume to the app. Returning false lets the
     * OS deliver the original physical event, whose meta cannot be rewritten,
     * so a locked key is instead sent explicitly with its synthesized meta
     * and the original Down (and, via [injectedKeys], its repeats and Up) is
     * consumed. Without added bits this is exactly the previous behaviour.
     */
    private fun deliverToApp(keyCode: Int, raw: KeyEvent, effective: KeyEvent, addedBits: Int): Boolean {
        var bits = addedBits
        // Locked SYM must not turn a single-line Enter into a SYM+Enter chord
        // for the app; multiline fields already handled it as a newline.
        if ((keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) &&
            !raw.isSymPressed) bits = bits and KeyEvent.META_SYM_ON.inv()
        if (bits == 0 || raw.repeatCount != 0) return super.onKeyDown(keyCode, raw)
        val ic = currentInputConnection ?: return super.onKeyDown(keyCode, raw)
        val sent = ic.sendKeyEvent(effective.withMeta(raw.metaState or bits,
            raw.flags or KeyEvent.FLAG_SOFT_KEYBOARD))
        if (!sent) return super.onKeyDown(keyCode, raw)
        injectedKeys[packedKey(raw.deviceId, keyCode)] =
            InjectedPress(bits, inputGeneration, raw.downTime)
        return true
    }

    private var traceRevision = 0L
    private var writingBatch = false
    private var inputGeneration = 0L
    private var imeWindowVisible = false
    private var lastCompositionWriteAccepted = false
    private var initialKeyHandoff: InitialKeyHandoff? = null
    private fun clearPressedKeys() {
        val carried = initialKeyHandoff?.takeIf { it.live(android.os.SystemClock.uptimeMillis()) }
            ?.physicalKey?.let { key ->
                val packed = packedKey(key.first, key.second)
                consumedKeys[packed]?.let { packed to it }
            }
        consumedKeys.clear()
        panelDismissedKeys.clear()
        consumedInjectedDpad.clear()
        heldModifierKeys.clear()
        carried?.let { consumedKeys[it.first] = it.second }
    }
    // Trace messages are built lazily: with logging disabled (the normal
    // case) a keystroke must not pay for string templates it never emits.
    private inline fun traceLifecycle(message: () -> String) {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            android.util.Log.isLoggable("TitanLifecycle", android.util.Log.DEBUG)) {
            android.util.Log.d("TitanLifecycle", "generation=$inputGeneration started=$currentInputStarted connected=${currentInputConnection != null} direct=$directField view=$isInputViewShown decor=${window?.window?.decorView?.isShown} preeditLength=${preedit.length} ${message()}")
        }
    }
    private inline fun traceState(message: () -> String) {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            !directField && android.util.Log.isLoggable("TitanState", android.util.Log.DEBUG)) {
            android.util.Log.d("TitanState", "rev=$traceRevision batch=$writingBatch preedit=${preedit.length} start=$compositionStart conversion=${output.preedit.hasHighlightedPosition()} ${message()}")
        }
    }

    override fun onCreate() {
        super.onCreate()
        clipboard.addPrimaryClipChangedListener(clipListener)
        inputMode = preferences.inputMode
        japanese = inputMode.japanese(preferences.japanese)
        shortcutProfile = preferences.shortcuts()
        preferences.changeListener = { key -> onPreferencesChanged(key) }
        try {
            engine = MozcEngine(this)
        }
        catch (error: Exception) { android.util.Log.e("TitanImeProbe", "Mozc initialization failed", error) }
        catch (error: LinkageError) { android.util.Log.e("TitanImeProbe", "Mozc native library unavailable", error) }
    }

    private fun isTitanFn(event: KeyEvent) = event.keyCode == 403 && event.scanCode == 251

    override fun onDestroy() {
        InputModeStatus.active = null
        voice.cancel()
        preferences.changeListener = null
        clipboard.removePrimaryClipChangedListener(clipListener)
        super.onDestroy()
    }

    @android.annotation.TargetApi(30)
    override fun onCreateInlineSuggestionsRequest(uiExtras: android.os.Bundle): android.view.inputmethod.InlineSuggestionsRequest? {
        // Remote provider views are independent of direct key routing. No secret
        // is read through InputConnection or copied into the IME's own data model.
        if (!androidx.autofill.inline.UiVersions.getVersions(uiExtras).contains(androidx.autofill.inline.UiVersions.INLINE_UI_VERSION_1)) return null
        val height = (48 * resources.displayMetrics.density).toInt()
        val styles = androidx.autofill.inline.UiVersions.newStylesBuilder()
            .addStyle(androidx.autofill.inline.v1.InlineSuggestionUi.newStyleBuilder().build()).build()
        val spec = android.widget.inline.InlinePresentationSpec.Builder(android.util.Size(0, height),
            android.util.Size(resources.displayMetrics.widthPixels, height)).setStyle(styles).build()
        return android.view.inputmethod.InlineSuggestionsRequest.Builder(listOf(spec)).setMaxSuggestionCount(3).build()
    }

    @android.annotation.TargetApi(30)
    override fun onInlineSuggestionsResponse(response: android.view.inputmethod.InlineSuggestionsResponse): Boolean {
        inlineBatch?.cancel()
        inlineBatch = null
        autofillRow?.removeAllViews()
        inlineVisible = false
        if (response.inlineSuggestions.isEmpty()) { refreshStrip(); return false }
        if (autofillRow == null) setInputView(onCreateInputView())
        val row = autofillRow ?: return false
        val suggestions = response.inlineSuggestions.take(3)
        val batch = InlineBatch<View>(suggestions.size)
        inlineBatch = batch
        fun accept(index: Int, content: View?) {
            if (inlineBatch !== batch || autofillRow !== row || !currentInputStarted || !batch.complete(index, content)) return
            // Insert newly completed views in provider order without detaching
            // already-live remote surfaces.
            batch.ordered().forEachIndexed { position, view ->
                if (view.parent == null) row.addView(view, position)
            }
            inlineVisible = row.childCount > 0
            if (inlineVisible) {
                requestShowSelf(0)
                refreshStrip(updateVisibility = false)
            } else if (batch.finished()) refreshStrip()
        }
        suggestions.forEachIndexed { index, suggestion ->
            val size = suggestion.info.inlinePresentationSpec.minSize
            try {
                suggestion.inflate(this, android.util.Size(-2, size.height), mainExecutor) { content -> accept(index, content) }
            } catch (_: RuntimeException) {
                // A failed provider presentation must not crash physical input.
                accept(index, null)
            }
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (consumeInjectedDpadUp(keyCode, event)) return true
        probeKey("UP", keyCode, event)
        traceLifecycle { "keyUp press=${event.downTime} repeat=${event.repeatCount}" }
        if (isTitanFn(event)) titanFnDevices.remove(event.deviceId)
        heldModifierKeys.remove(event.keyCode)
        if (modifierLock.onUp(event.lockPhysicalKey(), event.downTime, event.isCanceled))
            refreshStrip(updateVisibility = false)
        val packed = packedKey(event.deviceId, keyCode)
        injectedKeys[packed]?.takeIf { it.downTime == event.downTime }?.let { injected ->
            injectedKeys.remove(packed)
            if (injected.generation == inputGeneration) {
                currentInputConnection?.sendKeyEvent(event.withMeta(
                    event.metaState or injected.bits,
                    event.flags or KeyEvent.FLAG_SOFT_KEYBOARD))
            }
            return true
        }
        val dismissed = panelDismissedKeys.remove(packed)
        if (consumedKeys.remove(packed) == true || dismissed) return true
        // If the Down never reached this service (or the panel opened between
        // Down and Up), still let Esc/Back dismiss an open panel on Up.
        if ((keyCode == KeyEvent.KEYCODE_ESCAPE || keyCode == KeyEvent.KEYCODE_BACK) && panel.isNotEmpty()) {
            voice.cancel(); panel = ""; renderPanel(); return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onFinishInput() {
        InputModeStatus.active = null
        traceLifecycle { "finishInput" }
        voice.cancel(); inlineVisible = false
        panel = ""; inlineBatch?.cancel(); inlineBatch = null; supportPanel?.removeAllViews(); autofillRow?.removeAllViews()
        traceState { "finishInput" }
        currentInputConnection?.let { finishNumeric(it) }
        engine?.close()
        engine?.sync()
        numericCycle.reset()
        rawRomaji.invalidate()
        preedit = ""
        compositionStart = -1
        selectedReading = null
        output = Output.getDefaultInstance()
        conversionPanelDismissed = false
        titanFnDevices.clear()
        modifierLock.clear()
        resetSwipe()
        clearPressedKeys()
        // Do not enqueue a hide here: it can arrive after the next editor starts
        // and finish that editor's new composing span. The system owns teardown.
        refreshStrip(updateVisibility = false)
        super.onFinishInput()
    }

    override fun onEvaluateFullscreenMode() = false
    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        traceLifecycle { "startInputView restarting=$restarting" }
        super.onStartInputView(info, restarting)
        updateCaptionBar()
        if (panel == "history") renderPanel() // A shortcut can open it before the view is created.
        refreshStrip()
    }
    override fun onFinishInputView(finishingInput: Boolean) {
        traceLifecycle { "finishInputView finishing=$finishingInput" }
        super.onFinishInputView(finishingInput)
    }
    override fun onWindowShown() {
        imeWindowVisible = true
        super.onWindowShown()
        updateCaptionBar()
        window?.window?.let { imeWindow ->
            imeWindow.navigationBarColor = android.graphics.Color.WHITE
            if (android.os.Build.VERSION.SDK_INT >= 29) imeWindow.isNavigationBarContrastEnforced = false
            imeWindow.decorView.systemUiVisibility = imeWindow.decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        traceLifecycle { "windowShown" }
        refreshStrip()
    }
    private fun updateCaptionBar() {
        // Android 16 supplies the public custom-switcher callback. Keep older
        // devices and password/direct fields on their existing system controls.
        if (android.os.Build.VERSION.SDK_INT < 36) return
        val controller = window?.window?.decorView?.windowInsetsController ?: return
        if (directField) controller.show(android.view.WindowInsets.Type.captionBar())
        else controller.hide(android.view.WindowInsets.Type.captionBar())
    }
    override fun onCustomImeSwitcherButtonRequestedVisible(visible: Boolean) {
        customImeSwitcherVisible = visible
        imeSwitcherButton?.visibility = if (visible) View.VISIBLE else View.GONE
    }
    override fun onWindowHidden() {
        if (panel == "history") {
            panel = "" // Stop holding/refreshing an ephemeral clip when its panel is no longer visible.
            renderPanel()
        }
        if (voice.active) voiceStatus = "画面が閉じられたため中止しました"
        voice.cancel()
        modifierLock.clear()
        resetSwipe()
        imeWindowVisible = false
        inlineBatch?.cancel(); inlineBatch = null; inlineVisible = false
        autofillRow?.removeAllViews()
        refreshStrip(updateVisibility = false)
        super.onWindowHidden()
        traceLifecycle { "windowHidden" }
    }
    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return !directField || inlineVisible
    }

    // A compact input view is used instead of the candidates-only window, which
    // this device clips to the navigation bar when no software input view exists.
    // Observation-only root for the keyboard-surface swipe probe: dispatch
    // is logged, then the event continues exactly as before. Never consume
    // differently here; candidate taps and toolbar buttons depend on it.
    private inner class ProbeInputRoot : LinearLayout(this@TitanImeService) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            probeMotion("T", event)
            return super.dispatchTouchEvent(event)
        }
        override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
            probeMotion("G", event)
            // A consumed keyboard-surface swipe must not also reach the app
            // as OS scrolling; everything else keeps its previous route.
            if (handleSwipeMotion(event)) return true
            return super.dispatchGenericMotionEvent(event)
        }
    }

    override fun onCreateInputView(): View = ProbeInputRoot().apply {
        inlineBatch?.cancel(); inlineBatch = null; inlineVisible = false
        // The candidate grid views belong to the previous view hierarchy.
        candidateListHost = null
        candidateFooter = null
        lockBadge = null
        probeLabel = null
        candidateGridScroll = null
        candidateGridRows = null
        candidateCellPool.clear()
        candidateRowPool.clear()
        candidateGridKey = null
        candidateGridSelected = -1
        expandedIndex = 0
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(android.graphics.Color.WHITE)
        // Some hardware-keyboard devices report zero bottom inset for the IME
        // even while its navigation buttons overlap the candidate window.
        val navigationClearance = (32 * resources.displayMetrics.density).toInt()
        val bar = LinearLayout(this@TitanImeService).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            modeButton = panelButton("あ") { advanceInputMode() }.apply {
                gravity = android.view.Gravity.CENTER
                setOnLongClickListener {
                    if (inputMode == InputMode.QWERTY) { toggleLanguage(); true } else false
                }
            }
            addView(modeButton, LinearLayout.LayoutParams(dp(48), -1))
            lockBadge = TextView(this@TitanImeService).apply {
                textSize = 12f
                setTextColor(0xff202124.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = android.view.Gravity.CENTER
                setPadding(dp(4), dp(4), dp(4), dp(4))
                visibility = View.GONE
            }
            addView(lockBadge, LinearLayout.LayoutParams(-2, -1))
            // The unified candidate list shares this row, where the strip
            // used to be: collapsed it is one row high, expanded it grows
            // the row to the full grid height. No extra row is added.
            addView(ensureCandidateGrid(), LinearLayout.LayoutParams(0, dp(52), 1f))
            expandButton = panelButton("⌃") { toggleCandidates() }.apply { gravity = android.view.Gravity.CENTER }
            addView(expandButton, LinearLayout.LayoutParams(dp(48), -1))
            microphoneButton = android.widget.ImageButton(this@TitanImeService).apply {
                setImageResource(R.drawable.ic_voice)
                setBackgroundColor(android.graphics.Color.WHITE)
                contentDescription = "音声入力"
                isFocusable = false
                setPadding(dp(12), dp(12), dp(12), dp(12))
                setOnClickListener {
                    if (voice.active) { voice.cancel(); panel = ""; renderPanel() }
                    else { panel = "voice"; renderPanel(); startVoice() }
                }
            }
            addView(microphoneButton, LinearLayout.LayoutParams(dp(48), -1))
            imeSwitcherButton = panelButton("⌨") {
                getSystemService(android.view.inputmethod.InputMethodManager::class.java).showInputMethodPicker()
            }.apply {
                contentDescription = "入力方法を切り替える"
                gravity = android.view.Gravity.CENTER
                visibility = if (customImeSwitcherVisible) View.VISIBLE else View.GONE
            }
            addView(imeSwitcherButton, LinearLayout.LayoutParams(dp(48), -1))
            menuButton = panelButton("…") { voice.cancel(); panel = if (panel == "menu") "" else "menu"; renderPanel() }.apply {
                contentDescription = "入力メニュー"
                gravity = android.view.Gravity.CENTER
            }
            addView(menuButton, LinearLayout.LayoutParams(dp(48), -1))
        }
        toolbarRow = bar
        addView(bar, LinearLayout.LayoutParams(-1, -2))
        probeLabel = TextView(this@TitanImeService).apply {
            textSize = 11f
            setTextColor(0xff5f6368.toInt())
            typeface = android.graphics.Typeface.MONOSPACE
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(2), dp(12), dp(2))
            maxLines = PROBE_HISTORY_LINES
            ellipsize = android.text.TextUtils.TruncateAt.END
            text = probeHistoryText()
            visibility = if (preferences.swipeProbe) View.VISIBLE else View.GONE
        }
        addView(probeLabel, LinearLayout.LayoutParams(-1, -2))
        // Below the toolbar row only the expanded-state footer remains; the
        // grid itself lives inside the toolbar row.
        candidateListHost = LinearLayout(this@TitanImeService).apply {
            orientation = LinearLayout.VERTICAL
            val footer = TextView(this@TitanImeService).apply {
                textSize = 12f
                setTextColor(0xff5f6368.toInt())
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(4), dp(12), dp(4))
                minimumHeight = dp(32)
            }
            candidateFooter = footer
            addView(footer, LinearLayout.LayoutParams(-1, -2))
        }
        addView(candidateListHost, LinearLayout.LayoutParams(-1, -2))
        autofillRow = LinearLayout(this@TitanImeService)
        addView(HorizontalScrollView(this@TitanImeService).apply { addView(autofillRow) })
        supportPanel = LinearLayout(this@TitanImeService).apply { orientation = LinearLayout.VERTICAL }
        addView(supportPanel, LinearLayout.LayoutParams(-1, -2))
        val spacer = View(this@TitanImeService)
        toolbarSpacer = spacer
        addView(spacer, LinearLayout.LayoutParams(-1, navigationClearance))
        setOnApplyWindowInsetsListener { _, insets ->
            val bottom = if (android.os.Build.VERSION.SDK_INT >= 30)
                insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
            else insets.systemWindowInsetBottom
            // Do not infer support from an absent caption source. Only remove
            // the legacy clearance when a real IME caption reports hidden.
            val captionHidden = android.os.Build.VERSION.SDK_INT >= 36 &&
                insets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.captionBar()).bottom > 0 &&
                !insets.isVisible(android.view.WindowInsets.Type.captionBar())
            val height = if (captionHidden) bottom else maxOf(bottom, navigationClearance)
            if (spacer.layoutParams.height != height) {
                spacer.layoutParams = LinearLayout.LayoutParams(-1, height)
            }
            insets
        }
        refreshStrip(updateVisibility = false)
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        inputGeneration++
        lastCompositionWriteAccepted = false
        traceLifecycle { "startInput restarting=$restarting package=${attribute?.packageName} type=${attribute?.inputType} field=${attribute?.fieldId} initialSelection=${attribute?.initialSelStart},${attribute?.initialSelEnd}" }
        voice.cancel(); inlineVisible = false
        panel = ""; inlineBatch?.cancel(); inlineBatch = null; supportPanel?.removeAllViews(); autofillRow?.removeAllViews()
        super.onStartInput(attribute, restarting)
        engine?.setLearning(preferences.learning)
        inputMode = preferences.inputMode
        startModeSession()
        numericCycle.reset()
        rawRomaji.invalidate()
        preedit = ""
        compositionStart = -1
        selectedReading = null
        output = Output.getDefaultInstance()
        conversionPanelDismissed = false
        titanFnDevices.clear()
        modifierLock.clear()
        resetSwipe()
        clearPressedKeys()
        val type = attribute?.inputType ?: 0
        val variation = type and InputType.TYPE_MASK_VARIATION
        directField = (type and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT ||
            variation in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        restoreInitialKey(attribute, restarting)
        // FILTER editors may be passive type-to-search proxies. Do not inherit
        // an old search window when entering a fresh empty filtering connection.
        // An explicit app show request or subsequent composition may show it again.
        if (!restarting && variation == InputType.TYPE_TEXT_VARIATION_FILTER &&
            attribute?.initialSelStart == 0 && attribute.initialSelEnd == 0) requestHideSelf(0)
        traceState { "startInput restarting=$restarting type=$type package=${attribute?.packageName} japanese=$japanese" }
        // A launcher may keep an invisible text editor focused on its home
        // screen. A connection alone is not a request to show the IME window.
        publishInputMode()
        refreshStrip()
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            attribute?.packageName == "dev.utmity.titanime.harness") {
            sendBroadcast(android.content.Intent("dev.utmity.titanime.INPUT_READY")
                .setPackage("dev.utmity.titanime.harness").putExtra("japanese", japanese)
                .putExtra("input_mode", inputMode.name)
                .putExtra("twelve_key_swap_cursor_axes", preferences.twelveKeySwapCursorAxes))
        }
    }

    private fun restoreInitialKey(info: EditorInfo?, restarting: Boolean) {
        val receipt = initialKeyHandoff ?: return
        if (info == null || directField || !japanese || !receipt.live(android.os.SystemClock.uptimeMillis()) || info.packageName != receipt.packageName) {
            initialKeyHandoff = null; return
        }
        if (!restarting) {
            if (receipt.targetField == null && info.fieldId != receipt.sourceField && info.initialSelStart == 0 && info.initialSelEnd == 0) {
                receipt.targetField = info.fieldId
                traceLifecycle { "firstKey targetArmed" }
            } else initialKeyHandoff = null
            return
        }
        // The observed proxy->real editor transition first starts an empty field,
        // then restarts it after copying our emitted first letter. Require both.
        initialKeyHandoff = null
        if (receipt.targetField != info.fieldId || info.initialSelStart != 1 || info.initialSelEnd != 1) return
        val ic = currentInputConnection ?: return
        val snapshot = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) ?: return
        if (snapshot.partialStartOffset >= 0 || !receipt.matchesText(snapshot.text?.toString() ?: "", snapshot.startOffset, snapshot.selectionStart, snapshot.selectionEnd)) return
        if (!ic.setComposingRegion(0, 1)) return
        compositionStart = 0
        rawRomaji.append(receipt.letter, newComposition = true)
        engine?.key(MozcKey.newBuilder().setKeyCode(receipt.letter.code).build())?.let { applyOutput(ic, it) }
        traceLifecycle { "firstKey restoredFromOwnWrite" }
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int,
        newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (voice.active && (oldSelStart != newSelStart || oldSelEnd != newSelEnd)) { voice.cancel(); voiceStatus = "カーソル移動で中止しました"; renderPanel() }
        traceState { "selection old=$oldSelStart,$oldSelEnd new=$newSelStart,$newSelEnd composing=$candidatesStart,$candidatesEnd" }
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            !directField && currentInputEditorInfo?.packageName == "dev.utmity.titanime.harness") {
            android.util.Log.i("TitanImeProbe", "selection=$oldSelStart,$oldSelEnd->$newSelStart,$newSelEnd composing=$candidatesStart,$candidatesEnd length=${preedit.length}")
        }
        if (preedit.isEmpty()) return
        val ic = currentInputConnection ?: return
        if (!synchronizeEditor(ic)) return
        if (candidatesStart >= 0 && candidatesEnd - candidatesStart == preedit.length &&
            newSelStart != newSelEnd && newSelStart in candidatesStart..candidatesEnd &&
            newSelEnd in candidatesStart..candidatesEnd && !output.preedit.hasHighlightedPosition()) {
            compositionStart = candidatesStart
            rawRomaji.invalidate()
            selectedReading = minOf(newSelStart, newSelEnd) - candidatesStart to
                maxOf(newSelStart, newSelEnd) - candidatesStart
            return
        }
        selectedReading = null
        if (candidatesStart >= 0 && newSelStart == newSelEnd &&
            newSelStart in candidatesStart..candidatesEnd) {
            // Android reports UTF-16 offsets; Mozc uses Unicode character positions.
            // Ignore obsolete range notifications from an earlier batched update.
            if (candidatesEnd - candidatesStart != preedit.length) return
            compositionStart = candidatesStart
            val offset = newSelStart - candidatesStart
            val expected = preedit.offsetByCodePoints(0, output.preedit.cursor.coerceIn(0, preedit.codePointCount(0, preedit.length)))
            if (offset == expected) return
            rawRomaji.invalidate()
            if (!output.preedit.hasHighlightedPosition()) {
                engine?.moveCursor(preedit.codePointCount(0, offset))?.let { applyOutput(ic, it) }
            } else {
                // MOVE_CURSOR is composition-only upstream. Preserve conversion and
                // select the segment touched, rather than resetting the session.
                val segments = output.preedit.segmentList
                var end = 0
                val target = segments.indexOfFirst { end += it.value.length; offset < end }
                    .let { if (it < 0) segments.lastIndex else it }
                val focused = segments.indexOfFirst { it.annotation == Preedit.Segment.Annotation.HIGHLIGHT }
                if (focused >= 0 && target >= 0) {
                    repeat(kotlin.math.abs(target - focused)) {
                        moveSegment(if (target < focused) MozcKey.SpecialKey.LEFT else MozcKey.SpecialKey.RIGHT)
                    }
                }
                val caret = preedit.offsetByCodePoints(0, output.preedit.cursor.coerceIn(0, preedit.codePointCount(0, preedit.length)))
                ic.setSelection(compositionStart + caret, compositionStart + caret)
            }
            return
        }
        // Outside the composing range, or selection during conversion: preserve the
        // visible text and the editor's selection, then discard only the session state.
        ic.finishComposingText()
        engine?.start()
        rawRomaji.invalidate()
        preedit = ""
        compositionStart = -1
        selectedReading = null
        output = Output.getDefaultInstance()
        conversionPanelDismissed = false
        refreshStrip()
    }

    private fun moveSegment(key: MozcKey.SpecialKey, shift: Boolean = false) {
        val ic = currentInputConnection ?: return
        if (!synchronizeEditor(ic)) return
        if (!output.preedit.hasHighlightedPosition()) return
        val event = MozcKey.newBuilder().setSpecialKey(key)
        if (shift) event.addModifierKeys(MozcKey.ModifierKey.SHIFT)
        engine?.key(event.build())?.let { applyOutput(ic, it) }
    }

    // --- Keyboard-surface swipe probe (observation only) ---
    // Records event routing metadata only: no text, candidates or composed
    // content. The summary goes to the strip label and Logcat so the route
    // (touch / generic motion / DPAD key / nothing) can be read on device.

    private fun probeHistoryText(): String =
        if (probeHistory.isEmpty()) "probe: (no event yet)"
        else probeHistory.joinToString("\n")

    private fun clearProbeHistory() {
        probeHistory.clear()
        probeHistoryKeys.clear()
        probeHistoryCounts.clear()
        probeHistorySeqs.clear()
        probeSeq = 0
    }

    // Append one diagnostic line to the retained history. Consecutive
    // lines sharing a collapse key fold into a repeat count instead of
    // evicting the lines that matter. The key is coarser than the summary
    // where the summary carries varying values: alternating K consumed
    // DOWN/UP pairs (dt differing per event) flooded all eight retained
    // lines on device and pushed the SW decision lines out, so they share
    // one key per key code. With replaceOnCollapse the retained line shows
    // the latest summary (SW steps values), otherwise the first.
    private fun probeRecord(
        summary: String,
        collapseKey: String = summary,
        replaceOnCollapse: Boolean = false,
    ) {
        if (!preferences.swipeProbe) return
        android.util.Log.i("TitanImeProbe", "swipe $summary")
        // Collapse by key anywhere in the retained history, not only
        // consecutively: alternating K consumed lines for different DPAD
        // codes (19/21/22) each broke the other's run and filled all
        // eight lines on device, evicting every SW decision line. A
        // repeated key updates its line in place and moves it to the
        // bottom, so each kind of line survives exactly once.
        val existing = probeHistoryKeys.indexOf(collapseKey)
        if (existing >= 0) {
            val count = (probeHistoryCounts[collapseKey] ?: 1) + 1
            probeHistoryCounts[collapseKey] = count
            val seq = probeHistorySeqs[collapseKey] ?: ++probeSeq
            val display = if (replaceOnCollapse) summary
                else probeHistory.elementAt(existing)
                    .substringAfter(' ').replace(Regex(" x\\d+$"), "")
            probeHistory.removeAt(existing)
            probeHistoryKeys.removeAt(existing)
            probeHistory.addLast("#$seq $display x$count")
            probeHistoryKeys.addLast(collapseKey)
        } else {
            probeSeq++
            probeHistorySeqs[collapseKey] = probeSeq
            probeHistoryCounts[collapseKey] = 1
            probeHistory.addLast("#$probeSeq $summary")
            probeHistoryKeys.addLast(collapseKey)
            while (probeHistory.size > PROBE_HISTORY_LINES) {
                probeHistory.removeFirst()
                val evicted = probeHistoryKeys.removeFirst()
                probeHistoryCounts.remove(evicted)
                probeHistorySeqs.remove(evicted)
            }
        }
        // Update the label directly: refreshStrip would re-render the
        // candidate list on every event. Visibility is refreshStrip's job,
        // except that a hidden toolbar must not hide the probe readout.
        probeLabel?.let { label ->
            label.text = probeHistoryText()
            label.visibility = View.VISIBLE
        }
        if (toolbarRow?.visibility != View.VISIBLE) refreshStrip(updateVisibility = false)
    }

    private fun probeMotion(kind: String, event: MotionEvent) {
        if (!preferences.swipeProbe) return
        val action = MotionEvent.actionToString(event.actionMasked)
        if (kind == "T") {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                probeDownX = event.x
                probeDownY = event.y
                probeMoveCount = 0
            }
            if (event.actionMasked == MotionEvent.ACTION_MOVE) probeMoveCount++
            // Raw touch/motion stays in Logcat only: recording every MOVE
            // would evict the decision lines from the retained history.
            android.util.Log.i("TitanImeProbe", "T $action n=$probeMoveCount" +
                " src=${event.source} dev=${event.deviceId}" +
                " tool=${event.getToolType(0)} ptr=${event.pointerCount}" +
                " x=${event.x.toInt()} y=${event.y.toInt()}" +
                " dx=${(event.x - probeDownX).toInt()} dy=${(event.y - probeDownY).toInt()}" +
                " meta=${event.metaState}")
        } else {
            android.util.Log.i("TitanImeProbe", "G $action src=${event.source}" +
                " dev=${event.deviceId}" +
                " h=${event.getAxisValue(MotionEvent.AXIS_HSCROLL)}" +
                " v=${event.getAxisValue(MotionEvent.AXIS_VSCROLL)}" +
                " x=${event.x.toInt()} y=${event.y.toInt()} meta=${event.metaState}")
            // Retain motion arrival itself, aggregated per source/action:
            // on device the history showed only K consumed lines with
            // dt=-1 (no keyboard-surface motion ever seen), so whether
            // GenericMotion reaches this view at all, and with which
            // source, must be readable without Logcat.
            probeRecord("G motion $action src=${event.source} dev=${event.deviceId}" +
                " x=${event.x.toInt()} y=${event.y.toInt()} meta=${event.metaState}",
                collapseKey = "G motion src=${event.source} $action",
                replaceOnCollapse = true)
        }
    }

    private fun probeKey(action: String, keyCode: Int, event: KeyEvent) {
        // Never record in direct fields (password etc.), even with the
        // probe on: key codes there are credential material (audit C2).
        if (!preferences.swipeProbe || event.repeatCount > 0 || directField) return
        // Only keys during a swipe or within PROBE_KEY_WINDOW_MS after the
        // latest keyboard-surface motion: those are the candidates for OS
        // injection arriving over the key route. Ordinary typing must not
        // fill the history. This service's own synthetic DPAD pairs go to
        // the app via sendKeyEvent and do not come back through here.
        val duringSwipe = swipePolicy != null || swipeRejected
        val sinceMotion = if (lastSwipeMotionAt == 0L) -1L
            else event.eventTime - lastSwipeMotionAt
        if (!duringSwipe && sinceMotion !in 0..PROBE_KEY_WINDOW_MS) return
        // Only DPAD codes are diagnostic here; every other key is masked
        // so the retained history and Logcat cannot be read back as typed
        // content (audit C2).
        val dpad = InjectedDpadPolicy.isDpad(keyCode)
        val codeLabel = if (dpad) keyCode.toString() else "other"
        val scanLabel = if (dpad) event.scanCode.toString() else "other"
        probeRecord("K $action code=$codeLabel scan=$scanLabel meta=${event.metaState}" +
            " rep=${event.repeatCount} src=${event.source} dev=${event.deviceId}" +
            " sw=$duringSwipe dt=$sinceMotion",
            collapseKey = "K code=$codeLabel")
    }

    // Consume the keyboard-surface assistant's injected DPAD keys before
    // any other key routing: left alone they move the cursor without the
    // locked modifiers and past text boundaries (focus loss), and the
    // generic non-modifier path in onKeyDown would also resetSwipe() and
    // kill the gesture they belong to. This service's own swipe steps are
    // dispatched via sendKeyEvent straight to the app and never re-enter
    // here, so consuming here cannot eat them. Conditions live in
    // InjectedDpadPolicy; swipe off / twelve-key never owns the surface
    // and passes through unchanged.
    private fun consumeInjectedDpadDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!InjectedDpadPolicy.isDpad(keyCode)) return false
        val packed = packedKey(event.deviceId, keyCode)
        val repeatOfConsumed = consumedInjectedDpad[packed] == event.downTime
        val sinceMotion = if (lastSwipeMotionAt == 0L) null
            else event.eventTime - lastSwipeMotionAt
        val consume = repeatOfConsumed || InjectedDpadPolicy.consume(
            keyCode = keyCode,
            swipeOwnsSurface = swipeOwnsSurface(),
            fnHeld = event.isFunctionPressed || event.deviceId in titanFnDevices,
            directField = directField,
            looksInjected = InjectedDpadPolicy.looksInjected(
                keyCode, event.scanCode, event.source),
            plainTextState = preedit.isEmpty() && panel.isEmpty() && !voice.active &&
                !output.preedit.hasHighlightedPosition(),
            duringSwipe = swipePolicy != null || swipeRejected,
            sinceMotionMs = sinceMotion)
        if (!consume) return false
        consumedInjectedDpad[packed] = event.downTime
        maybeDpadFallbackStep(keyCode, event, sinceMotion)
        probeRecord("K consumed DOWN code=$keyCode scan=${event.scanCode}" +
            " meta=${event.metaState} rep=${event.repeatCount} src=${event.source}" +
            " dev=${event.deviceId} dt=${sinceMotion ?: -1}",
            collapseKey = "K consumed code=$keyCode")
        return true
    }

    // Fallback movement when the assistant's GenericMotion never reaches
    // this view: on device (2026-12-18) the history showed only K
    // consumed lines with dt=-1, i.e. lastSwipeMotionAt was still 0 and
    // no keyboard-surface motion had ever arrived, while the injected
    // DPAD keys arrived reliably. Consuming those keys without acting
    // left the cursor dead. When no motion has been seen recently, each
    // injected DPAD press is therefore replayed as one IME-controlled
    // step through the same boundary-clamped route as a motion step, so
    // boundary and Shift-selection semantics still hold. When motion is
    // arriving (seen within the window) this stays off and the motion
    // route alone moves the cursor, avoiding double movement.
    private fun maybeDpadFallbackStep(keyCode: Int, event: KeyEvent, sinceMotion: Long?) {
        if (event.repeatCount > 0) return
        if (sinceMotion != null && sinceMotion in -PROBE_KEY_WINDOW_MS..DPAD_FALLBACK_QUIET_MS) return
        if (!swipeEligible()) return
        swipeShift = KeyEvent.KEYCODE_SHIFT_LEFT in heldModifierKeys ||
            KeyEvent.KEYCODE_SHIFT_RIGHT in heldModifierKeys ||
            modifierLock.isLocked(ModifierLockPolicy.Modifier.SHIFT)
        swipeSym = KeyEvent.KEYCODE_SYM in heldModifierKeys ||
            modifierLock.isLocked(ModifierLockPolicy.Modifier.SYM)
        swipeCtrl = KeyEvent.KEYCODE_CTRL_LEFT in heldModifierKeys ||
            KeyEvent.KEYCODE_CTRL_RIGHT in heldModifierKeys ||
            modifierLock.isLocked(ModifierLockPolicy.Modifier.CTRL)
        swipeAlt = false
        if (swipeShift && (swipeSym || swipeCtrl)) return
        val steps = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> SwipeStepPolicy.Steps(SwipeStepPolicy.Axis.X, -1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> SwipeStepPolicy.Steps(SwipeStepPolicy.Axis.X, 1)
            KeyEvent.KEYCODE_DPAD_UP -> SwipeStepPolicy.Steps(SwipeStepPolicy.Axis.Y, -1)
            KeyEvent.KEYCODE_DPAD_DOWN -> SwipeStepPolicy.Steps(SwipeStepPolicy.Axis.Y, 1)
            else -> return
        }
        // Word/paragraph steps are much larger than character steps, and
        // the assistant injects many DPAD presses per gesture, so replay
        // only every fourth press on that route.
        if (swipeSym || swipeCtrl) {
            dpadFallbackWordCount++
            if (dpadFallbackWordCount % 4 != 1) return
        } else dpadFallbackWordCount = 0
        probeSwipe("SW dpad-fallback code=$keyCode shift=$swipeShift" +
            " sym=$swipeSym ctrl=$swipeCtrl sinceMotion=${sinceMotion ?: -1}",
            collapseKey = "SW dpad-fallback code=$keyCode", replaceOnCollapse = true)
        executeSwipeSteps(steps)
    }

    // Matching Up of a consumed injected press. Consumed unconditionally
    // (downTime must match), so a press eaten on Down cannot leave a stray
    // Up for the app even if the feature was toggled mid-press.
    private fun consumeInjectedDpadUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!InjectedDpadPolicy.isDpad(keyCode)) return false
        val packed = packedKey(event.deviceId, keyCode)
        if (consumedInjectedDpad[packed] != event.downTime) return false
        consumedInjectedDpad.remove(packed)
        probeRecord("K consumed UP code=$keyCode scan=${event.scanCode}" +
            " meta=${event.metaState} src=${event.source} dev=${event.deviceId}",
            collapseKey = "K consumed code=$keyCode")
        return true
    }

    // Swipe/Enter decision diagnostics, inside the existing probe setting.
    // Lengths and flags only, never text: one on-device swipe at a text
    // boundary must show whether this service dispatched anything (and
    // with which modifier snapshot). Movement that still happens with
    // allowed=0, with no K consumed line beside it, would mean the OS
    // assistant is also moving the cursor over a route other than the
    // injected DPAD keys consumed in consumeInjectedDpadDown.
    private fun probeSwipe(
        summary: String,
        collapseKey: String = summary,
        replaceOnCollapse: Boolean = false,
    ) {
        probeRecord(summary, collapseKey, replaceOnCollapse)
    }

    private fun probeEnter(route: String) {
        if (!preferences.swipeProbe) return
        probeRecord("ENTER route=$route reading=${enterCommitsReading()}" +
            " conv=${output.preedit.hasHighlightedPosition()}" +
            " explicit=${candidateSelectionExplicit()} panel=$panel idx=$expandedIndex" +
            " preedit=${preedit.length}")
    }

    // --- Keyboard-surface swipe cursor movement ---
    // On-device (2026-12-17): swiping the key surface arrives here as
    // GenericMotion ACTION_MOVE / ACTION_UP with source 1048584 (vendor
    // source) on the physical keyboard's device, coordinates changing by
    // about 100 units per key pitch on both axes. Plain text only: composing,
    // candidate, panel, voice, twelve-key and direct fields keep their
    // existing routing and the event is not consumed there.

    private fun resetSwipe() {
        swipePolicy = null
        swipeRejected = false
        swipeAccepted = false
        swipeShift = false
        swipeSym = false
        swipeCtrl = false
        swipeAlt = false
        swipeGeneration = -1L
    }

    private fun swipeEligible(): Boolean =
        preferences.swipeEnabled && !directField && inputMode == InputMode.QWERTY &&
            currentInputStarted && preedit.isEmpty() && panel.isEmpty() && !voice.active &&
            !output.preedit.hasHighlightedPosition()

    // While swipe is enabled in a QWERTY field this service owns the key
    // surface for DPAD consumption, except in direct fields (password
    // etc.) where swipe never acts and DPAD keeps its normal app/OS
    // routing (audit C1). With the feature off, or outside QWERTY,
    // routing is unchanged.
    private fun swipeOwnsSurface(): Boolean =
        preferences.swipeEnabled && !directField && inputMode == InputMode.QWERTY &&
            currentInputStarted

    // Motion is still swallowed in direct fields (and other ineligible
    // states) so the gesture cannot fall through to OS scrolling/focus
    // navigation past a text boundary; only DPAD routing differs there.
    private fun swipeMotionOwned(): Boolean =
        preferences.swipeEnabled && inputMode == InputMode.QWERTY && currentInputStarted

    private fun handleSwipeMotion(event: MotionEvent): Boolean {
        if (event.source != KEYBOARD_SURFACE_SOURCE) {
            probeSwipe("SW drop src=${event.source}" +
                " action=${MotionEvent.actionToString(event.actionMasked)}",
                collapseKey = "SW drop src=${event.source}",
                replaceOnCollapse = true)
            return false
        }
        lastSwipeMotionAt = event.eventTime
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            val wasActive = swipePolicy != null
            resetSwipe()
            // The decision lines stay in the retained probe history; the
            // gesture-end G line recorded by probeMotion brackets them.
            return wasActive && swipeEligible() || swipeMotionOwned()
        }
        if (action != MotionEvent.ACTION_MOVE && action != MotionEvent.ACTION_DOWN) {
            probeSwipe("SW drop action=${MotionEvent.actionToString(action)}" +
                " src=${event.source}",
                collapseKey = "SW drop action", replaceOnCollapse = true)
            return false
        }
        if (!swipeEligible()) {
            probeSwipe("SW ineligible en=${preferences.swipeEnabled} direct=$directField" +
                " mode=$inputMode started=$currentInputStarted preedit=${preedit.length}" +
                " panel=$panel voice=${voice.active}" +
                " hl=${output.preedit.hasHighlightedPosition()}" +
                " lockCtrl=${modifierLock.isLocked(ModifierLockPolicy.Modifier.CTRL)}",
                collapseKey = "SW ineligible", replaceOnCollapse = true)
            resetSwipe()
            return swipeMotionOwned()
        }
        val timedOut = swipeLastEventTime != 0L &&
            event.eventTime - swipeLastEventTime > SWIPE_TIMEOUT_MS
        if (swipePolicy == null && !swipeRejected || timedOut ||
            swipeGeneration != inputGeneration) {
            // Gesture start (or a lost Up): snapshot modifiers and fix them
            // for the whole gesture. Physical hold and toggle-lock both count.
            resetSwipe()
            swipeShift = KeyEvent.KEYCODE_SHIFT_LEFT in heldModifierKeys ||
                KeyEvent.KEYCODE_SHIFT_RIGHT in heldModifierKeys ||
                event.metaState and (KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON or
                    KeyEvent.META_SHIFT_RIGHT_ON) != 0 ||
                modifierLock.isLocked(ModifierLockPolicy.Modifier.SHIFT)
            swipeSym = KeyEvent.KEYCODE_SYM in heldModifierKeys ||
                event.metaState and KeyEvent.META_SYM_ON != 0 ||
                modifierLock.isLocked(ModifierLockPolicy.Modifier.SYM)
            // Ctrl+direction is word movement in the Fn editing bindings,
            // so Ctrl+swipe takes the same word/paragraph semantics as
            // SYM+swipe instead of silently ignoring the lock. Alt has no
            // swipe semantics yet and is only recorded.
            swipeCtrl = KeyEvent.KEYCODE_CTRL_LEFT in heldModifierKeys ||
                KeyEvent.KEYCODE_CTRL_RIGHT in heldModifierKeys ||
                event.metaState and (KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or
                    KeyEvent.META_CTRL_RIGHT_ON) != 0 ||
                modifierLock.isLocked(ModifierLockPolicy.Modifier.CTRL)
            swipeAlt = KeyEvent.KEYCODE_ALT_LEFT in heldModifierKeys ||
                KeyEvent.KEYCODE_ALT_RIGHT in heldModifierKeys ||
                event.metaState and (KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON or
                    KeyEvent.META_ALT_RIGHT_ON) != 0 ||
                modifierLock.isLocked(ModifierLockPolicy.Modifier.ALT)
            probeSwipe("SW start shift=$swipeShift sym=$swipeSym ctrl=$swipeCtrl" +
                " alt=$swipeAlt" +
                " lockShift=${modifierLock.isLocked(ModifierLockPolicy.Modifier.SHIFT)}" +
                " lockSym=${modifierLock.isLocked(ModifierLockPolicy.Modifier.SYM)}" +
                " lockCtrl=${modifierLock.isLocked(ModifierLockPolicy.Modifier.CTRL)}" +
                " lockAlt=${modifierLock.isLocked(ModifierLockPolicy.Modifier.ALT)}" +
                " held=$heldModifierKeys meta=${event.metaState}" +
                " dt=${if (swipeLastEventTime == 0L) -1 else event.eventTime - swipeLastEventTime}")
            if (swipeShift && (swipeSym || swipeCtrl)) {
                // Word/paragraph selection semantics are undefined in v1.
                // Consume without acting: leaving it to the OS moved the
                // cursor without the locked modifiers and past boundaries.
                swipeRejected = true
                swipeLastEventTime = event.eventTime
                return true
            }
            val step = SwipeStepPolicy.stepForSensitivity(
                preferences.swipeSensitivityPercent)
            val gain = preferences.swipeAccelerationGain
            // Word/paragraph swipe (SYM or Ctrl) keeps its restraint:
            // double step, lower caps, and only half the velocity gain.
            swipePolicy = if (swipeSym || swipeCtrl)
                SwipeStepPolicy(start = step * 1.6f, step = step * 2f,
                    capPerSample = 2, capPerGesture = 12,
                    maxVelocityGain = 1f + (gain - 1f) / 2f)
            else
                SwipeStepPolicy(start = step * 0.8f, step = step,
                    maxVelocityGain = gain)
            swipePolicy?.prime(event.eventTime)
            swipeGeneration = inputGeneration
            swipeLastX = event.x
            swipeLastY = event.y
            swipeLastEventTime = event.eventTime
            return true
        }
        if (swipeRejected) {
            swipeLastEventTime = event.eventTime
            return true
        }
        val policy = swipePolicy ?: return false
        val dx = event.x - swipeLastX
        val dy = event.y - swipeLastY
        swipeLastX = event.x
        swipeLastY = event.y
        swipeLastEventTime = event.eventTime
        val steps = policy.add(dx, dy, event.eventTime)
        if (steps != null) {
            if (!swipeAccepted) {
                swipeAccepted = true
                // The held modifier was used as a chord: releasing it after
                // the swipe must not toggle its lock.
                modifierLock.onOtherAction()
            }
            if (swipeGeneration == inputGeneration) executeSwipeSteps(steps)
            else resetSwipe()
        }
        return true
    }

    private fun executeSwipeSteps(steps: SwipeStepPolicy.Steps) {
        val ic = currentInputConnection ?: return
        if (swipeSym || swipeCtrl) {
            moveByWordOrParagraph(ic, steps)
            return
        }
        // Never dispatch past the text boundary when the boundary can be
        // read: at the first/last character or line the app may read a
        // DPAD press as focus navigation and drop focus from the editor
        // (cursor vanishes). The batch is clamped by the remaining
        // distance read once, because dispatch is asynchronous and the
        // selection does not update between presses in the same batch.
        //
        // When the editor cannot be read at all, dispatch anyway: the
        // previous no-dispatch choice made swipe silently dead in such
        // editors once the OS injection was consumed (2026-12-18, cursor
        // did not move at all), and an unreadable editor is
        // indistinguishable from one that reports empty text around a
        // non-empty document. The boundary risk returns only there.
        val boundary = swipeBoundaryTexts(ic)
        if (boundary == null) {
            val sent = dispatchSwipeDpad(ic, steps.axis, steps.count)
            probeSwipeSteps(steps, "none", -1, -1, -1, steps.count, "dpad-fallback", sent)
            return
        }
        val count = SwipeBoundaryPolicy.allowedSteps(
            steps.axis, steps.count, swipeShift,
            boundary.before, boundary.selected, boundary.after)
        if (count == 0) {
            probeSwipeSteps(steps, boundary.source, boundary.before.length,
                boundary.selected.length, boundary.after.length, 0, "none", true)
            return
        }
        // With a verified snapshot, move by setSelection: it does not
        // depend on the editor honouring synthetic DPAD events, which was
        // never actually proven on device (all observed movement before
        // the injection block was the OS assistant's own DPAD). Shift
        // horizontal keeps its existing grapheme-anchor route.
        val text = boundary.text
        if (text != null) {
            val ok = if (swipeShift && steps.axis == SwipeStepPolicy.Axis.X)
                extendSelectionHorizontally(ic, count)
            else {
                val (selStart, selEnd) = swipeSelectionTarget(boundary, steps.axis, count)
                ic.setSelection(boundary.startOffset + selStart,
                    boundary.startOffset + selEnd)
            }
            if (ok) {
                probeSwipeSteps(steps, boundary.source, boundary.before.length,
                    boundary.selected.length, boundary.after.length, count,
                    "setSelection", true)
                return
            }
        }
        val sent = dispatchSwipeDpad(ic, steps.axis, count)
        probeSwipeSteps(steps, boundary.source, boundary.before.length,
            boundary.selected.length, boundary.after.length, count, "dpad", sent)
    }

    private fun probeSwipeSteps(
        steps: SwipeStepPolicy.Steps, source: String,
        before: Int, selected: Int, after: Int,
        allowed: Int, route: String, ok: Boolean,
    ) {
        probeSwipe("SW steps axis=${steps.axis} req=${steps.count}" +
            " shift=$swipeShift sym=$swipeSym ctrl=$swipeCtrl src=$source" +
            " before=$before sel=$selected after=$after allowed=$allowed" +
            " route=$route ok=$ok",
            collapseKey = "SW steps axis=${steps.axis} shift=$swipeShift" +
                " sym=$swipeSym ctrl=$swipeCtrl src=$source route=$route",
            replaceOnCollapse = true)
    }

    /**
     * Synthetic DPAD pairs, constructed exactly like EditingBindings.send
     * (the Fn+direction route): no FLAG_SOFT_KEYBOARD, default device and
     * source. The earlier swipe dispatch added the soft-keyboard flag and
     * an explicit source, a combination no other route here uses and one
     * an editor may legitimately ignore. Pairs go straight to the app and
     * are never entered in injectedKeys, which tracks physical presses.
     */
    private fun dispatchSwipeDpad(
        ic: InputConnection, axis: SwipeStepPolicy.Axis, count: Int,
    ): Boolean {
        val keyCode = when (axis) {
            SwipeStepPolicy.Axis.X ->
                if (count > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
            SwipeStepPolicy.Axis.Y ->
                if (count > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
        }
        val meta = if (swipeShift) KeyEvent.META_SHIFT_ON else 0
        val now = android.os.SystemClock.uptimeMillis()
        var sent = true
        repeat(kotlin.math.abs(count)) {
            val down = ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN,
                keyCode, 0, meta))
            val up = ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP,
                keyCode, 0, meta))
            sent = sent && down && up
        }
        return sent
    }

    /**
     * Selection (start, end) after [count] clamped plain/Shift steps over
     * a verified snapshot. Plain horizontal first collapses a selection
     * to the edge in the movement direction (one step, matching
     * SwipeBoundaryPolicy's accounting), then walks graphemes. Vertical
     * steps are logical lines keeping the character column, clamped to
     * the target line; wrapped visual lines are the editor's business and
     * DPAD remains the fallback when no snapshot exists.
     */
    private fun swipeSelectionTarget(
        boundary: BoundaryTexts, axis: SwipeStepPolicy.Axis, count: Int,
    ): Pair<Int, Int> {
        val text = boundary.text ?: return boundary.selStart to boundary.selEnd
        if (swipeShift) {
            val head = when (axis) {
                SwipeStepPolicy.Axis.X -> graphemeMove(text, boundary.selEnd, count)
                SwipeStepPolicy.Axis.Y -> lineMove(text, boundary.selEnd, count)
            }
            return minOf(boundary.selStart, head) to maxOf(boundary.selStart, head)
        }
        val pos = when (axis) {
            SwipeStepPolicy.Axis.X -> {
                val base = if (count > 0) boundary.selEnd else boundary.selStart
                val walk = kotlin.math.abs(count) -
                    if (boundary.selected.isNotEmpty()) 1 else 0
                graphemeMove(text, base, if (count > 0) walk else -walk)
            }
            SwipeStepPolicy.Axis.Y ->
                lineMove(text, if (count > 0) boundary.selEnd else boundary.selStart, count)
        }
        return pos to pos
    }

    private fun graphemeMove(text: String, pos: Int, count: Int): Int {
        val boundaries = android.icu.text.BreakIterator.getCharacterInstance()
        boundaries.setText(text)
        var head = pos.coerceIn(0, text.length)
        repeat(kotlin.math.abs(count)) {
            val next = if (count > 0) boundaries.following(head)
                else boundaries.preceding(head)
            if (next == android.icu.text.BreakIterator.DONE) return@repeat
            head = next
        }
        return head
    }

    private fun lineMove(text: String, pos: Int, count: Int): Int {
        var head = pos.coerceIn(0, text.length)
        val column = head - (text.lastIndexOf('\n', head - 1) + 1)
        repeat(kotlin.math.abs(count)) {
            head = if (count > 0) {
                val lineEnd = text.indexOf('\n', head)
                if (lineEnd < 0) return@repeat
                val nextStart = lineEnd + 1
                val nextEnd = text.indexOf('\n', nextStart)
                    .let { if (it < 0) text.length else it }
                minOf(nextStart + column, nextEnd)
            } else {
                val lineStart = text.lastIndexOf('\n', head - 1) + 1
                if (lineStart == 0) return@repeat
                val prevEnd = lineStart - 1
                val prevStart = if (prevEnd == 0) 0
                    else text.lastIndexOf('\n', prevEnd - 1) + 1
                minOf(prevStart + column, prevEnd)
            }
        }
        return head
    }

    /**
     * Text around the selection for boundary clamping, as
     * (before selection start, selected, after selection end). Prefers a
     * verified full extracted-text snapshot, the same standard as the SYM
     * route, which also enables setSelection movement. When that cannot
     * be trusted (partial extraction, offset, oversized text), falls back
     * to a bounded before/after-cursor probe: truncation only
     * under-counts the remaining distance, so clamping stays conservative
     * and long documents keep working. Returns null when neither route
     * can read the editor, including a probe that reports empty text on
     * every side: that is what an editor without extracted-text support
     * returns around a non-empty document, and treating it as a real
     * boundary clamped every swipe to zero steps.
     */
    private data class BoundaryTexts(
        val before: String, val selected: String, val after: String,
        val source: String,
        val text: String? = null,
        val selStart: Int = -1, val selEnd: Int = -1,
        val startOffset: Int = 0,
    )

    private fun swipeBoundaryTexts(ic: InputConnection): BoundaryTexts? {
        val snapshot = ic.getExtractedText(
            android.view.inputmethod.ExtractedTextRequest(), 0)
        val text = snapshot?.text?.toString()
        if (snapshot != null && text != null && snapshot.startOffset == 0 &&
            snapshot.partialStartOffset < 0 && text.length <= SWIPE_MAX_EXTRACTED &&
            snapshot.selectionStart in 0..text.length &&
            snapshot.selectionEnd in 0..text.length) {
            val lo = minOf(snapshot.selectionStart, snapshot.selectionEnd)
            val hi = maxOf(snapshot.selectionStart, snapshot.selectionEnd)
            return BoundaryTexts(text.substring(0, lo), text.substring(lo, hi),
                text.substring(hi), "snapshot", text, lo, hi, snapshot.startOffset)
        }
        val before = ic.getTextBeforeCursor(SWIPE_BOUNDARY_PROBE, 0)?.toString()
            ?: return null
        val after = ic.getTextAfterCursor(SWIPE_BOUNDARY_PROBE, 0)?.toString()
            ?: return null
        val selected = ic.getSelectedText(0)?.toString() ?: ""
        if (before.isEmpty() && after.isEmpty() && selected.isEmpty()) return null
        return BoundaryTexts(before, selected, after, "probe")
    }

    /**
     * Shift+horizontal swipe: extend the selection head by grapheme steps,
     * keeping the anchor, mirroring EditingBindings.send — TextView
     * selection extension can depend on a Shift span in its Editable rather
     * than only a synthetic event's metaState. Returns false when no
     * trustworthy snapshot exists, leaving the DPAD route as fallback.
     */
    private fun extendSelectionHorizontally(ic: InputConnection, count: Int): Boolean {
        val snapshot = ic.getExtractedText(
            android.view.inputmethod.ExtractedTextRequest(), 0) ?: return false
        val text = snapshot.text?.toString() ?: return false
        if (snapshot.partialStartOffset >= 0 || text.length > SWIPE_MAX_EXTRACTED ||
            snapshot.selectionStart !in 0..text.length ||
            snapshot.selectionEnd !in 0..text.length) return false
        val boundaries = android.icu.text.BreakIterator.getCharacterInstance()
        boundaries.setText(text)
        var head = snapshot.selectionEnd
        repeat(kotlin.math.abs(count)) {
            val next = if (count > 0) boundaries.following(head) else boundaries.preceding(head)
            if (next == android.icu.text.BreakIterator.DONE) return@repeat
            head = next
        }
        return ic.setSelection(snapshot.startOffset + snapshot.selectionStart,
            snapshot.startOffset + head)
    }

    /**
     * Word/paragraph swipe (SYM or Ctrl): word movement horizontally,
     * paragraph movement vertically, via one verified extracted-text
     * snapshot per batch. Any snapshot that cannot be trusted (partial,
     * offset, oversized, inconsistent selection) means no movement at
     * all; there is no DPAD fallback for the same batch. The probe line
     * records whether the snapshot was usable (ok=), so a dead word swipe
     * in an editor without extracted text is visible as such.
     */
    private fun moveByWordOrParagraph(ic: InputConnection, steps: SwipeStepPolicy.Steps) {
        val ok = moveByWordOrParagraphInner(ic, steps)
        probeSwipe("SW steps axis=${steps.axis} req=${steps.count}" +
            " shift=$swipeShift sym=$swipeSym ctrl=$swipeCtrl src=word" +
            " route=setSelection ok=$ok",
            collapseKey = "SW steps axis=${steps.axis} shift=$swipeShift" +
                " sym=$swipeSym ctrl=$swipeCtrl src=word route=setSelection",
            replaceOnCollapse = true)
    }

    private fun moveByWordOrParagraphInner(
        ic: InputConnection, steps: SwipeStepPolicy.Steps,
    ): Boolean {
        val snapshot = ic.getExtractedText(
            android.view.inputmethod.ExtractedTextRequest(), 0) ?: return false
        val text = snapshot.text?.toString() ?: return false
        if (snapshot.startOffset != 0 || snapshot.partialStartOffset >= 0 ||
            text.length > SWIPE_MAX_EXTRACTED) return false
        val selStart = snapshot.selectionStart
        val selEnd = snapshot.selectionEnd
        if (selStart !in 0..text.length || selEnd !in 0..text.length) return false
        var pos = if (steps.count > 0) maxOf(selStart, selEnd) else minOf(selStart, selEnd)
        repeat(kotlin.math.abs(steps.count)) {
            pos = when (steps.axis) {
                SwipeStepPolicy.Axis.X ->
                    if (steps.count > 0) nextWordStart(text, pos) else previousWordStart(text, pos)
                SwipeStepPolicy.Axis.Y ->
                    if (steps.count > 0) nextParagraphStart(text, pos)
                    else previousParagraphStart(text, pos)
            }
        }
        if (pos == selStart && pos == selEnd) return true
        return ic.setSelection(pos, pos)
    }

    private fun wordBoundaries(text: String): List<Int> {
        val iterator = android.icu.text.BreakIterator.getWordInstance(java.util.Locale.JAPANESE)
        iterator.setText(text)
        val boundaries = mutableListOf<Int>()
        var boundary = iterator.first()
        while (boundary != android.icu.text.BreakIterator.DONE) {
            boundaries.add(boundary)
            boundary = iterator.next()
        }
        return boundaries
    }

    private fun startsWord(text: String, boundaries: List<Int>, index: Int): Boolean {
        val start = boundaries[index]
        val end = boundaries.getOrNull(index + 1) ?: return false
        return (start until end).any { Character.isLetterOrDigit(text[it]) }
    }

    private fun nextWordStart(text: String, pos: Int): Int {
        val boundaries = wordBoundaries(text)
        for (index in boundaries.indices) {
            if (boundaries[index] > pos && startsWord(text, boundaries, index))
                return boundaries[index]
        }
        return text.length
    }

    private fun previousWordStart(text: String, pos: Int): Int {
        val boundaries = wordBoundaries(text)
        for (index in boundaries.indices.reversed()) {
            if (boundaries[index] < pos && startsWord(text, boundaries, index))
                return boundaries[index]
        }
        return 0
    }

    private fun nextParagraphStart(text: String, pos: Int): Int {
        val newline = text.indexOf('\n', pos)
        return if (newline < 0) text.length else newline + 1
    }

    private fun previousParagraphStart(text: String, pos: Int): Int {
        if (pos <= 0) return 0
        // At a paragraph start, step to the previous paragraph's start;
        // inside one, to its own start.
        val end = if (text[pos - 1] == '\n') pos - 1 else pos
        if (end <= 0) return 0
        return text.lastIndexOf('\n', end - 1) + 1
    }

    private fun refreshStrip(updateVisibility: Boolean = true) {
        val toolbarNeeded = when (preferences.toolbarMode) {
            "compose" -> preedit.isNotEmpty()
            "conversion" -> output.preedit.hasHighlightedPosition()
            else -> true
        } || panel.isNotEmpty() || inlineVisible || voice.active || modifierLock.anyLocked() ||
            preferences.swipeProbe
        toolbarRow?.visibility = if (toolbarNeeded) View.VISIBLE else View.GONE
        toolbarSpacer?.visibility = if (toolbarNeeded) View.VISIBLE else View.GONE
        menuButton?.visibility = if (!directField || inlineVisible) View.VISIBLE else View.GONE
        modeButton?.apply {
            text = if (inputMode == InputMode.QWERTY) { if (japanese) "Qあ" else "QA" } else inputMode.badge
            contentDescription = "${inputMode.status(japanese)}・QWERTYとガラケー入力を切替" +
                if (inputMode == InputMode.QWERTY) "・長押しで日英切替" else ""
            visibility = if (directField) View.GONE else View.VISIBLE
        }
        lockBadge?.apply {
            val locked = modifierLock.lockedModifiers()
            visibility = if (locked.isEmpty() || directField) View.GONE else View.VISIBLE
            val label = locked.joinToString("・") { it.label }
            if (text.toString() != label) text = label
            contentDescription = if (locked.isEmpty()) null
                else "修飾キーロック中：$label"
        }
        probeLabel?.apply {
            visibility = if (preferences.swipeProbe) View.VISIBLE else View.GONE
            val label = probeHistoryText()
            if (text.toString() != label) text = label
        }
        updateVoiceButton()
        renderCandidateList(syncSelection = true)
        if (panel == "candidates") {
            if (preedit.isEmpty()) panel = ""
            renderPanel()
        }
        if (updateVisibility) {
            if (!directField && toolbarNeeded && (preedit.isNotEmpty() || panel.isNotEmpty() || inlineVisible || voice.active)) {
                // The input-view flag can remain true after the IME window was
                // hidden. It is not evidence that candidates are on screen.
                if (!imeWindowVisible || !isInputViewShown || window?.window?.decorView?.isShown != true) requestShowSelf(0)
            } else if ((directField && !inlineVisible || !toolbarNeeded && preedit.isEmpty()) && isInputViewShown)
                requestHideSelf(0)
        }
    }

    private fun rawCandidate(): String? =
        if (!directField && japanese && preedit.isNotEmpty()) rawRomaji.candidate else null

    /**
     * Render the single candidate list. The collapsed form is the same grid
     * clipped to one row; the selected row is scrolled into view, so moving
     * the selection never silently expands the list. Only the height and the
     * panel state differ between the two forms.
     */
    private fun renderCandidateList(syncSelection: Boolean) {
        val host = candidateListHost ?: return
        val candidates = CandidatePresentation.expanded(output)
        val raw = rawCandidate()
        val state = CandidateListLayoutPolicy.decide(directField, panel,
            output.preedit.hasHighlightedPosition(), candidates.size, raw != null)
        val scroll = ensureCandidateGrid()
        if (!state.visible) {
            host.visibility = View.GONE
            scroll.visibility = View.GONE
            updateExpandButton(state)
            return
        }
        host.visibility = if (toolbarRow?.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        scroll.visibility = View.VISIBLE
        val height = if (state.layout == CandidateListLayoutPolicy.Layout.EXPANDED) dp(168)
            else dp(52 * state.visibleRows)
        if (scroll.layoutParams?.height != height) {
            scroll.layoutParams = LinearLayout.LayoutParams(0, height, 1f)
            scroll.requestLayout()
        }
        val total = candidates.size + if (raw == null) 0 else 1
        if (syncSelection) {
            val focused = candidates.indexOfFirst { it.id == CandidatePresentation.focusedId(output) }
            if (focused >= 0) expandedIndex = focused
        }
        expandedIndex = expandedIndex.coerceIn(0, maxOf(0, total - 1))
        candidateFooter?.visibility = if (state.footerVisible) View.VISIBLE else View.GONE
        candidateFooter?.text = candidateFooterText(total)
        buildCandidateGrid(candidates, raw, total)
        updateCandidateGridSelection()
        updateExpandButton(state)
    }

    private fun candidateFooterText(total: Int): String {
        val keys = if (preferences.segments == "jk" && output.preedit.hasHighlightedPosition()) "Fn+H/L" else "Fn+K/J"
        if (enterCommitsReading()) return "Enterでひらがな確定・${keys}で候補選択"
        return "${expandedIndex + 1}/$total ・ ${keys}で選択・Enterで確定"
    }

    /** Enter right now would commit the typed reading, not a candidate:
     * prediction state, no explicit selection, setting enabled. */
    private fun enterCommitsReading(): Boolean = japanese && selectedReading == null &&
        CandidateActivation.enterCommitsReading(
            converted = output.preedit.hasHighlightedPosition(),
            explicitSelection = candidateSelectionExplicit(),
            readingDefault = preferences.enterCommitsReading
        )

    private fun updateExpandButton(state: CandidateListLayoutPolicy.State) {
        expandButton?.apply {
            visibility = if (state.expandToggleVisible && toolbarRow?.visibility == View.VISIBLE) View.VISIBLE else View.GONE
            text = if (state.layout == CandidateListLayoutPolicy.Layout.EXPANDED) "⌄" else "⌃"
            contentDescription = if (state.layout == CandidateListLayoutPolicy.Layout.EXPANDED) "候補一覧を閉じる" else "候補一覧を開く"
        }
    }

    private fun gridColumns(): Int =
        CandidateGrid.columnsForWidth((resources.displayMetrics.widthPixels / resources.displayMetrics.density).toInt())

    private fun ensureCandidateGrid(): android.widget.ScrollView {
        candidateGridScroll?.let { return it }
        val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = android.widget.ScrollView(this).apply {
            addView(rows, android.view.ViewGroup.LayoutParams(-1, -2))
            setVerticalFadingEdgeEnabled(true)
            setFadingEdgeLength(dp(24))
        }
        candidateGridRows = rows
        candidateGridScroll = scroll
        return scroll
    }

    private fun obtainCandidateCell(index: Int): TextView {
        if (index < candidateCellPool.size) return candidateCellPool[index]
        if (candidateCellRippleRes == 0) {
            val value = android.util.TypedValue()
            if (theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true))
                candidateCellRippleRes = value.resourceId
        }
        val cell = TextView(this).apply {
            textSize = 16f
            setTextColor(0xff202124.toInt())
            gravity = android.view.Gravity.CENTER
            setPadding(dp(8), dp(4), dp(8), dp(4))
            // Long candidates wrap to a second line inside the fixed-height
            // cell instead of pushing the grid wider; beyond that, ellipsize.
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener(candidateCellClickListener)
        }
        candidateCellPool += cell
        return cell
    }

    private fun styleCandidateCell(cell: TextView, selected: Boolean) {
        if (selected) {
            cell.setBackgroundColor(0xffeeeeee.toInt())
            cell.setTypeface(cell.typeface, android.graphics.Typeface.BOLD)
        } else {
            if (candidateCellRippleRes != 0) cell.setBackgroundResource(candidateCellRippleRes)
            else cell.background = null
            cell.setTypeface(null, android.graphics.Typeface.NORMAL)
        }
    }

    /** Assemble the grid for the current candidate set. Rebuilt only when
     * the set (ids, values, raw row, column count) actually changes, so
     * selection movement and ordinary panel re-renders never regenerate
     * views — even for 169 candidates the cells are created once and pooled. */
    private fun buildCandidateGrid(candidates: List<CandidateWord>, raw: String?, total: Int) {
        val rows = candidateGridRows ?: return
        val columns = gridColumns()
        val key = buildString {
            append(columns); append('|'); append(raw ?: "")
            for (candidate in candidates) { append('|'); append(candidate.id); append(':'); append(candidate.value) }
        }
        if (key == candidateGridKey) return
        candidateGridKey = key
        candidateGridSelected = -1
        // Detach every pooled cell and row first so both can be re-parented.
        for (rowLayout in candidateRowPool) rowLayout.removeAllViews()
        rows.removeAllViews()
        var cellIndex = 0
        for (r in 0 until CandidateGrid.rowsFor(total, columns)) {
            val rowLayout = if (r < candidateRowPool.size) candidateRowPool[r]
                else LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    .also { candidateRowPool += it }
            for (col in 0 until columns) {
                val index = r * columns + col
                if (index >= total) {
                    // Keep the last row's columns aligned with the rows above.
                    rowLayout.addView(View(this@TitanImeService), LinearLayout.LayoutParams(0, dp(52), 1f))
                    continue
                }
                val cell = obtainCandidateCell(cellIndex++)
                cell.tag = index
                if (index < candidates.size) {
                    cell.text = candidates[index].value
                    cell.contentDescription = candidates[index].value + " 候補"
                } else {
                    cell.text = "abc: $raw"
                    cell.contentDescription = "入力したローマ字で確定: $raw"
                }
                styleCandidateCell(cell, false)
                rowLayout.addView(cell, LinearLayout.LayoutParams(0, dp(52), 1f))
            }
            rows.addView(rowLayout, LinearLayout.LayoutParams(-1, -2))
        }
    }

    /** Restyle the previously selected and newly selected cells (two views,
     * not a rebuild) and scroll the selected row into the grid's viewport. */
    private fun updateCandidateGridSelection() {
        candidateCellPool.getOrNull(candidateGridSelected)?.let { styleCandidateCell(it, false) }
        // While Enter would commit the hiragana reading, no prediction is
        // selected; styling the first one would claim otherwise.
        val selected = if (enterCommitsReading()) -1 else expandedIndex
        candidateCellPool.getOrNull(selected)?.let { styleCandidateCell(it, true) }
        candidateGridSelected = selected
        if (selected < 0) return
        val scroll = candidateGridScroll ?: return
        val rows = candidateGridRows ?: return
        val rowView = rows.getChildAt(CandidateGrid.rowOf(expandedIndex, gridColumns())) ?: return
        scroll.post {
            if (candidateGridScroll === scroll) {
                // No slack in the one-row form: the selected row must be fully
                // visible rather than clipped by a margin.
                val margin = if (scroll.height <= dp(52)) 0 else dp(4)
                val target = CandidateGrid.revealOffset(rowView.top, rowView.height,
                    scroll.height, scroll.scrollY, margin)
                if (target != scroll.scrollY) scroll.smoothScrollTo(0, target)
            }
        }
    }

    /** Replace the complete composing span without altering Mozc candidate IDs. */
    private fun commitRawRomaji() {
        val raw = rawRomaji.candidate ?: return
        if (!japanese || directField || preedit.isEmpty()) return
        val ic = currentInputConnection ?: return
        if (!synchronizeEditor(ic)) return
        writingBatch = true
        ic.beginBatchEdit()
        try {
            if (!ic.commitText(raw, 1)) return
            ic.finishComposingText()
            engine?.start()
            rawRomaji.invalidate()
            preedit = ""
            compositionStart = -1
            selectedReading = null
            output = Output.getDefaultInstance()
            conversionPanelDismissed = false
        } finally { ic.endBatchEdit(); writingBatch = false }
        panel = ""
        renderPanel()
        refreshStrip()
    }

    private fun panelButton(label: String, action: () -> Unit) = TextView(this).apply {
        text = label; textSize = 16f; setTextColor(0xff202124.toInt())
        contentDescription = label
        setPadding(dp(12), dp(8), dp(12), dp(8))
        minimumHeight = dp(48)
        gravity = android.view.Gravity.CENTER_VERTICAL
        isClickable = true
        val value = android.util.TypedValue()
        if (theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)) setBackgroundResource(value.resourceId)
        setOnClickListener { action() }
    }

    private fun updateVoiceButton() {
        microphoneButton?.apply {
            visibility = if (directField) View.GONE else View.VISIBLE
            setImageResource(if (voice.active) R.drawable.ic_voice_stop else R.drawable.ic_voice)
            contentDescription = if (voice.active) "音声入力を中止" else "音声入力"
        }
    }
    private fun finishNumeric(ic: InputConnection) {
        if (numericCycle.key == null) return
        ic.finishComposingText()
        numericCycle.reset()
    }

    private fun publishInputMode() {
        InputModeStatus.active = if (directField) "直接入力欄" else inputMode.status(japanese)
    }

    private fun startModeSession() {
        engine?.close()
        engine?.setTwelveKeyInput(inputMode.usesTwelveKeyTable)
        engine?.setTwelveKeyAscii(inputMode == InputMode.ENGLISH)
        engine?.start()
        japanese = inputMode.japanese(preferences.japanese)
    }

    private fun changeInputMode(selected: InputMode, persist: Boolean = true) {
        if (selected == inputMode) return
        modifierLock.clear()
        resetSwipe()
        voice.cancel()
        currentInputConnection?.let { ic ->
            if (inputMode.usesTwelveKeyTable || inputMode == InputMode.QWERTY) commitComposition(ic)
            else finishNumeric(ic)
        }
        // Change the field before persisting: the preference callback then
        // observes the already-applied selection and cannot commit twice.
        inputMode = selected
        if (persist) preferences.inputMode = selected
        if (currentInputStarted) startModeSession()
        preedit = ""
        output = Output.getDefaultInstance()
        conversionPanelDismissed = false
        compositionStart = -1
        selectedReading = null
        rawRomaji.invalidate()
        numericCycle.reset()
        if (currentInputStarted) publishInputMode()
        panel = ""; renderPanel(); refreshStrip()
    }

    private fun advanceInputMode(withinTwelveKey: Boolean = false) {
        if (directField || engine == null || !currentInputStarted) return
        changeInputMode(if (withinTwelveKey) inputMode.nextTwelveKey() else inputMode.toggleFamily(preferences.lastTwelveKeyMode))
    }

    private fun toggleLanguage() {
        if (inputMode != InputMode.QWERTY || directField || engine == null) return
        val ic = currentInputConnection ?: return
        voice.cancel()
        if (japanese) commitComposition(ic)
        modifierLock.clear()
        resetSwipe()
        japanese = !japanese; preferences.japanese = japanese
        publishInputMode()
        panel = ""; renderPanel(); refreshStrip()
    }
    private fun toggleCandidates() {
        if (directField) return
        if (panel == "candidates") { panel = ""; renderPanel(); refreshStrip(updateVisibility = false); return }
        val candidates = CandidatePresentation.expanded(output)
        val raw = rawCandidate()
        val total = candidates.size + if (raw == null) 0 else 1
        if (total < 2) return
        val index = expandedIndex
        voice.cancel()
        panel = "candidates"; renderPanel(); refreshStrip(updateVisibility = false)
        expandedIndex = index.coerceIn(0, total - 1)
        renderCandidateList(syncSelection = false)
    }
    /** Used only when the list is hidden by the toolbar-display setting:
     * Fn+J/K still opens the expanded list, as before the unified layout. */
    private fun openCandidates(step: CandidateStep) {
        if (directField || preedit.isEmpty()) return
        val candidates = CandidatePresentation.expanded(output)
        if (candidates.size < 2) return
        val raw = rawCandidate()
        val total = CandidateNavigationPolicy.count(candidates.size, raw != null)
        val focused = candidates.indexOfFirst { it.id == CandidatePresentation.focusedId(output) }
            .takeIf { it >= 0 }
        voice.cancel()
        panel = "candidates"
        renderPanel()
        refreshStrip(updateVisibility = false)
        expandedIndex = CandidateNavigationPolicy.openIndex(
            if (enterCommitsReading()) null else focused, step, total)
        candidateSelectionExplicitFor = preedit
        renderCandidateList(syncSelection = false)
    }
    private fun kanaConversionKey(conversion: KanaConversion): MozcKey.SpecialKey = when (conversion) {
        KanaConversion.HIRAGANA -> MozcKey.SpecialKey.F6
        KanaConversion.FULLWIDTH_KATAKANA -> MozcKey.SpecialKey.F7
        KanaConversion.HALFWIDTH_KATAKANA -> MozcKey.SpecialKey.F8
        KanaConversion.FULLWIDTH_ROMAJI -> MozcKey.SpecialKey.F9
        KanaConversion.HALFWIDTH_ROMAJI -> MozcKey.SpecialKey.F10
    }
    private fun submitExpanded(index: Int, explicitCommit: Boolean = false) {
        if (directField) return
        val native = CandidatePresentation.expanded(output)
        if (index == native.size && rawRomaji.candidate != null && preedit.isNotEmpty()) {
            commitRawRomaji()
            return
        }
        val ic = currentInputConnection ?: return
        if (!synchronizeEditor(ic)) return
        val candidate = native.getOrNull(index) ?: return
        val action = CandidateActivation.action(output.preedit.hasHighlightedPosition(), explicitCommit)
        panel = ""; renderPanel()
        val result = engine?.command(if (action == CandidateActivation.Action.HIGHLIGHT_AND_COMMIT) SessionCommand.CommandType.HIGHLIGHT_CANDIDATE else SessionCommand.CommandType.SUBMIT_CANDIDATE, candidate.id) ?: return
        applyOutput(ic, result)
        if (action == CandidateActivation.Action.HIGHLIGHT_AND_COMMIT) engine?.key(MozcKey.newBuilder().setSpecialKey(MozcKey.SpecialKey.ENTER).build())?.let { applyOutput(ic, it) }
    }

    private fun startVoice() {
        if (directField || !currentInputStarted) return
        if (preedit.isNotEmpty()) { notice("未確定文字列を確定してから音声入力を開始してください"); return }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            startActivity(android.content.Intent(this, MicrophonePermissionActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val connection = currentInputConnection ?: return
        val generation = inputGeneration
        voice.start(VoiceLanguagePolicy.primary(preferences.voiceLanguage, java.util.Locale.getDefault().toLanguageTag()), { message -> voiceStatus = message; if (panel == "voice") renderPanel() }, { text ->
            if (currentInputStarted && inputGeneration == generation && currentInputConnection === connection && !directField && imeWindowVisible) {
                connection.commitText(text, 1)
            }
            panel = ""; voiceStatus = ""; renderPanel()
        })
    }

    private fun notice(message: String) = android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    private fun openTransforms() {
        if (directField) return
        if (preedit.isNotEmpty()) { notice("未確定文字列を確定してから選択してください"); return }
        if (currentInputConnection?.getSelectedText(0).isNullOrEmpty()) { notice("変換する文字を選択してください"); return }
        panel = "transform"; transformIndex = 0; renderPanel(); requestShowSelf(0)
    }
    private fun transformSelection() {
        if (directField || preedit.isNotEmpty()) return
        val ic = currentInputConnection ?: return
        val snapshot = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) ?: return
        if (snapshot.partialStartOffset >= 0 || snapshot.startOffset != 0) { notice("選択範囲を取得できません"); return }
        val text = snapshot.text?.toString() ?: return
        val a = minOf(snapshot.selectionStart, snapshot.selectionEnd)
        val b = maxOf(snapshot.selectionStart, snapshot.selectionEnd)
        if (a < 0 || b > text.length || a == b || b - a > 10000) return
        val boundaries = android.icu.text.BreakIterator.getCharacterInstance().apply { setText(text) }
        if (!boundaries.isBoundary(a) || !boundaries.isBoundary(b)) {
            notice("文字の途中を分断する選択範囲は変換できません"); return
        }
        val selected = text.substring(a, b)
        if (ic.getSelectedText(0)?.toString() != selected) return
        val replacement = SelectionTransforms.apply(selected, transformIndex)
        if (replacement != selected) {
            ic.beginBatchEdit()
            try { ic.commitText(replacement, 1) } finally { ic.endBatchEdit() }
        }
        panel = ""; renderPanel()
    }

    private fun openHistory() {
        if (directField || !currentInputStarted || currentInputConnection == null) return
        panel = "history"
        currentClipboard = ClipboardTextReader.read(clipboard)
        historyIndex = 0; renderPanel(); requestShowSelf(0)
    }
    private fun pasteHistory() {
        if (directField || !currentInputStarted) return
        val entry = historyRows.getOrNull(historyIndex) ?: return
        if (!entry.current && !history.enabled) return
        if (entry.current) {
            // Never paste a different/currently masked clip under a stale row.
            val fresh = ClipboardTextReader.read(clipboard)
            if (fresh != CurrentClipboard.Text(entry.text, entry.sensitive)) {
                currentClipboard = fresh; historyIndex = 0; renderPanel()
                notice("クリップボードが変わりました。内容を確認して選び直してください")
                return
            }
        }
        val ic = currentInputConnection ?: return
        // Pasting is an explicit edit. Finalize the current composition once,
        // rather than replacing it with a stale native session after the paste.
        finishNumeric(ic)
        commitComposition(ic)
        ic.commitText(entry.text, 1)
        panel = ""; renderPanel()
    }
    private fun editorAction(id: Int) {
        val ic = currentInputConnection ?: return
        finishForAppKey(ic)
        if (!ic.performContextMenuAction(id)) android.widget.Toast.makeText(this, "入力先がこの操作に対応していません", android.widget.Toast.LENGTH_SHORT).show()
        panel = ""; renderPanel()
    }
    private fun renderPanel() {
        updateVoiceButton()
        // Closing/opening the panel changes the candidate list height, so the
        // list is refreshed here as well as in refreshStrip.
        renderCandidateList(syncSelection = false)
        val view = supportPanel ?: return
        view.removeAllViews()
        if (panel.isEmpty()) return
        var menuRow: LinearLayout? = null
        fun item(label: String, action: () -> Unit) {
            val button = panelButton(label, action)
            if (panel == "menu") {
                if (menuRow == null || menuRow!!.childCount == 2) {
                    menuRow = LinearLayout(this).apply { setBackgroundColor(0xfff5f5f5.toInt()) }
                    view.addView(menuRow)
                }
                menuRow!!.addView(button, LinearLayout.LayoutParams(0, -2, 1f))
            } else view.addView(button)
        }
        if (panel == "menu") {
            if (!directField && preedit.isNotEmpty() && !output.preedit.hasHighlightedPosition()) {
                item("そのまま：$preedit") {
                    currentInputConnection?.let { commitComposition(it) }
                    panel = ""; renderPanel()
                }
            }
            if (!directField) {
                item("クリップボード履歴") { openHistory() }
                item("文字変換") { openTransforms() }
            }
            item("自動入力（入力先へ要求）") {
                if (!directField) currentInputConnection?.let { finishForAppKey(it) }
                val accepted = currentInputConnection?.performContextMenuAction(android.R.id.autofill) == true
                notice(if (accepted) "入力先へ要求しました。候補の提供はアプリ・自動入力サービスに依存します" else "候補を要求できません。入力先とAndroidの自動入力設定を確認してください")
            }
            item("入力方法を切り替える") { getSystemService(android.view.inputmethod.InputMethodManager::class.java).showInputMethodPicker() }
            if (!directField) {
                menuRow = null // Always start the paired actions on the same row.
                item("↶ Undo") { editorAction(android.R.id.undo) }
                item("↷ Redo") { editorAction(android.R.id.redo) }
            }
            if (!directField && output.preedit.hasHighlightedPosition()) item("読みに戻す") {
                val ic = currentInputConnection
                if (ic != null && synchronizeEditor(ic)) engine?.key(MozcKey.newBuilder().setSpecialKey(MozcKey.SpecialKey.ESCAPE).build())?.let { applyOutput(ic, it) }
                panel = ""; renderPanel()
            }
            item("Titan IME設定") { startActivity(android.content.Intent(this, SettingsActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        } else if (panel == "voice" && !directField) {
            item("認識サービスへ音声が送信される場合があります。Titanは音声を保存しません") { }
            item(voiceStatus.ifEmpty { "音声入力" }) { }
            if (!voice.active) {
                item("再度開始") { startVoice() }
            }
            item("キャンセル") { voice.cancel(); panel = ""; renderPanel() }
        } else if (panel == "transform" && !directField) {
            SelectionTransforms.labels.forEachIndexed { index, label ->
                item((if (index == transformIndex) "▶ " else "") + label) { transformIndex = index; transformSelection() }
            }
        } else if (panel == "clear") {
            item("全履歴を削除する（ピン留めも含む）") { history.clear(); openHistory() }
        } else if (panel == "history") {
            // Only the explicitly opened panel holds the ephemeral current clip.
            val saved = if (history.enabled) history.entries().map { ClipboardPanel.Saved(it.text, it.pinned) } else emptyList()
            historyRows = ClipboardPanel.rows(currentClipboard, saved)
            when (currentClipboard) {
                CurrentClipboard.Unavailable -> item("現在のクリップボードを取得できません") { }
                CurrentClipboard.Unsupported -> item("現在のクリップボードは対応する単一テキストではありません") { }
                CurrentClipboard.Empty -> item("現在のクリップボードにテキストがありません") { }
                is CurrentClipboard.Text -> Unit
            }
            historyIndex = historyIndex.coerceIn(0, maxOf(0, historyRows.lastIndex))
            historyRows.drop((historyIndex / 4) * 4).take(4).forEachIndexed { offset, entry ->
                val index = (historyIndex / 4) * 4 + offset
                val button = panelButton((if (index == historyIndex) "▶ " else "") + entry.label()) {
                    historyIndex = index; pasteHistory()
                }.apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                view.addView(button)
            }
            if (!history.enabled) item("履歴保存はオフです。現在のコピーは保存せず貼り付けられます") { }
            else {
                val selected = historyRows.getOrNull(historyIndex)
                val row = LinearLayout(this)
                row.addView(panelButton("ピン切替") {
                    selected?.takeIf { it.stored && !it.sensitive }?.let { history.pin(it.text) }; renderPanel()
                }.apply { isEnabled = selected?.let { it.stored && !it.sensitive } == true })
                row.addView(panelButton("保存分を削除") {
                    selected?.takeIf { it.stored }?.let { history.delete(it.text) }; renderPanel()
                }.apply { isEnabled = selected?.stored == true })
                row.addView(panelButton("全削除…") { panel = "clear"; renderPanel() })
                view.addView(row)
                if (historyRows.isEmpty()) item("履歴なし") { }
            }
        }

        item("閉じる") { voice.cancel(); panel = ""; renderPanel() }
    }

    private fun handlePanel(event: KeyEvent, fn: Boolean): Boolean {
        val candidates = CandidatePresentation.expanded(output)
        val raw = rawCandidate()
        val total = candidates.size + if (raw == null) 0 else 1
        val layout = CandidateListLayoutPolicy.decide(directField, panel,
            output.preedit.hasHighlightedPosition(), candidates.size, raw != null)
        // Collapsed candidates are not a named panel, but they are still a
        // list: the same keys navigate it and Enter commits the selected cell.
        // Only an actually visible collapsed list is handled here so the
        // toolbar-hidden modes keep their previous "navigation opens it" path.
        val candidateActive = when (layout.layout) {
            CandidateListLayoutPolicy.Layout.EXPANDED -> panel == "candidates"
            CandidateListLayoutPolicy.Layout.COLLAPSED -> panel.isEmpty() && candidateGridScroll?.visibility == View.VISIBLE && toolbarRow?.visibility == View.VISIBLE
            CandidateListLayoutPolicy.Layout.HIDDEN -> false
        }
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE || event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (panel.isNotEmpty()) { voice.cancel(); panel = ""; renderPanel(); return true }
            return false
        }
        if (directField) return false
        if (!candidateActive && panel.isEmpty()) return false
        if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) {
            if (panel.isNotEmpty()) { panel = ""; renderPanel() }
            return false // Preserve existing app shortcut / Titan Alt-text routing.
        }
        if (candidateActive) {
            if (total == 0) { if (panel == "candidates") { panel = ""; renderPanel() }; return false }
            val alternative = preferences.segments == "jk" && output.preedit.hasHighlightedPosition()
            val step = CandidateNavigationPolicy.step(event.keyCode, fn, event.isShiftPressed, alternative)
            when {
                event.keyCode == KeyEvent.KEYCODE_ENTER -> {
                    probeEnter("panel")
                    // A prediction the user never selected must not be
                    // submitted by Enter; commit the hiragana reading.
                    if (enterCommitsReading()) {
                        panel = ""; renderPanel()
                        currentInputConnection?.let { commitComposition(it) }
                    } else submitExpanded(expandedIndex, explicitCommit = true)
                    return true
                }
                step != null -> {
                    if (total < 2) return false
                    expandedIndex = CandidateNavigationPolicy.openIndex(
                        if (enterCommitsReading()) null else expandedIndex, step, total)
                    candidateSelectionExplicitFor = preedit
                    // Keep the current height: a collapsed list scrolls to the
                    // selected row instead of expanding on selection movement.
                    renderCandidateList(syncSelection = false)
                    return true
                }
                else -> return false // Space/segment operations retain native routing.
            }
        }
        if (panel == "transform") {
            when (EditingBindings.direction(event, fn, true) ?: event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> transformIndex = (transformIndex + 8) % 9
                KeyEvent.KEYCODE_DPAD_DOWN -> transformIndex = (transformIndex + 1) % 9
                KeyEvent.KEYCODE_ENTER -> { transformSelection(); return true }
                else -> return true
            }
            renderPanel(); return true
        }
        if (panel != "history") return false
        val direction = EditingBindings.direction(event, fn, true) ?: event.keyCode
        when (direction) {
            KeyEvent.KEYCODE_DPAD_UP -> historyIndex--
            KeyEvent.KEYCODE_DPAD_DOWN -> historyIndex++
            KeyEvent.KEYCODE_ENTER -> { pasteHistory(); return true }
            else -> { panel = ""; renderPanel(); return false }
        }
        renderPanel(); return true
    }

    private fun deleteSelectedReading(ic: InputConnection) {
        val (start, end) = selectedReading ?: return
        selectedReading = null
        rawRomaji.invalidate()
        val mozc = engine ?: return
        var result = mozc.moveCursor(preedit.codePointCount(0, end))
        repeat(preedit.codePointCount(start, end)) {
            result = mozc.key(MozcKey.newBuilder().setSpecialKey(MozcKey.SpecialKey.BACKSPACE).build())
        }
        applyOutput(ic, result)
    }

    private fun applyOutput(ic: InputConnection, result: Output) {
        val wasConversion = output.preedit.hasHighlightedPosition()
        val wasEmpty = preedit.isEmpty()
        traceRevision++
        traceState { "output consumed=${result.consumed} result=${result.hasResult()} next=${result.preedit.segmentList.sumOf { it.value.length }} window=${result.candidateWindow.candidateCount} all=${result.allCandidateWords.candidatesCount}" }
        selectedReading = null
        writingBatch = true
        ic.beginBatchEdit()
        try {
            if (result.hasResult()) {
                ic.commitText(result.result.value, 1)
                compositionStart = -1
            }
            if (compositionStart < 0) {
                ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)?.let {
                    compositionStart = it.startOffset + minOf(it.selectionStart, it.selectionEnd)
                }
            }
            val next = result.preedit.segmentList.joinToString("") { it.value }
            if (next.isNotEmpty()) {
                val styled = android.text.SpannableString(next)
                var offset = 0
                for (segment in result.preedit.segmentList) {
                    if (segment.annotation == Preedit.Segment.Annotation.HIGHLIGHT) {
                        // The editor owns its colors (including dark themes).
                        // Mark the focused segment without painting behind its text.
                        styled.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                            offset, offset + segment.value.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        styled.setSpan(android.text.style.UnderlineSpan(),
                            offset, offset + segment.value.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    offset += segment.value.length
                }
                lastCompositionWriteAccepted = ic.setComposingText(styled, 1)
                traceState { "setComposing next=${next.length}" }
                preedit = next
                output = result
                if (compositionStart >= 0) {
                    val cursor = next.offsetByCodePoints(0, result.preedit.cursor.coerceIn(0, next.codePointCount(0, next.length)))
                    // Keep text and caret in one batch so an intermediate end
                    // selection cannot move the Mozc cursor back to the end.
                    // Do not read a potentially stale editor snapshot here.
                    if (cursor != next.length) ic.setSelection(compositionStart + cursor, compositionStart + cursor)
                }
            }
            else {
                if (preedit.isNotEmpty() && !result.hasResult()) ic.setComposingText("", 1)
                ic.finishComposingText()
                compositionStart = -1
            }
            preedit = next
            output = result
            if (wasEmpty && next.isNotEmpty()) expandedIndex = 0
            if (result.hasResult() || next.isEmpty()) rawRomaji.invalidate()
        } finally { ic.endBatchEdit(); writingBatch = false; traceState { "endBatch" } }
        updateCandidatesPanelAfterOutput(wasConversion)
        refreshStrip()
    }

    /**
     * Opening the panel happens once, on the output that starts conversion,
     * not in refreshStrip: refreshStrip runs for unrelated UI updates and would
     * otherwise reopen a manually closed panel or reset the selection on every
     * output. The panel stays open and refreshStrip's existing panel branch
     * follows Mozc's focused candidate for subsequent Space presses.
     */
    private fun updateCandidatesPanelAfterOutput(wasConversion: Boolean) {
        val conversion = output.preedit.hasHighlightedPosition()
        if (!conversion) conversionPanelDismissed = false
        val candidates = CandidatePresentation.expanded(output)
        when (CandidateAutoOpenPolicy.decide(
            directField = directField,
            panel = panel,
            wasConversion = wasConversion,
            conversion = conversion,
            candidateCount = candidates.size,
            conversionPanelDismissed = conversionPanelDismissed
        )) {
            CandidateAutoOpenPolicy.Action.OPEN -> {
                expandedIndex = candidates.indexOfFirst {
                    it.id == CandidatePresentation.focusedId(output)
                }.coerceAtLeast(0)
                panel = "candidates"
            }
            CandidateAutoOpenPolicy.Action.CLOSE -> { panel = ""; renderPanel() }
            CandidateAutoOpenPolicy.Action.NONE -> Unit
        }
    }

    /** An editor may normalize setComposingText without changing selection or
     * dropping its composing range. Compare actual text, not just range length.
     * Missing/partial snapshots are unknown, never evidence to erase text. */
    private fun synchronizeEditor(ic: InputConnection): Boolean {
        // Editors may publish their snapshot only when endBatchEdit completes.
        // An intermediate snapshot is not evidence of external normalization.
        if (writingBatch) return true
        if (preedit.isEmpty() || compositionStart < 0) return true
        val snapshot = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) ?: return true
        val text = snapshot.text ?: return true
        val start = compositionStart - snapshot.startOffset
        val end = start + preedit.length
        traceState { "snapshot length=${text.length} offset=${snapshot.startOffset} selection=${snapshot.selectionStart},${snapshot.selectionEnd} range=$start,$end match=${start >= 0 && end <= text.length && text.subSequence(start, end).toString() == preedit}" }
        if (start < 0 || end > text.length) return true
        if (text.subSequence(start, end).toString() == preedit) return true
        traceState { "reset reason=snapshotMismatch finishComposing" }
        rawRomaji.invalidate()
        // Retain the host's authoritative text/selection, discard stale engine
        // candidates, and start the next keystroke as a new composition.
        ic.finishComposingText()
        preedit = ""
        compositionStart = -1
        selectedReading = null
        output = Output.getDefaultInstance()
        conversionPanelDismissed = false
        engine?.start()
        refreshStrip()
        return false
    }

    private fun commitComposition(ic: InputConnection) {
        if (!synchronizeEditor(ic)) return
        if (preedit.isEmpty()) return
        // Ask Mozc to resolve pending romaji (notably final n) before kana commitment.
        // An already converted candidate must retain the user's selected spelling.
        if (!output.preedit.hasHighlightedPosition() &&
            !(inputMode == InputMode.ENGLISH)) {
            engine?.key(MozcKey.newBuilder().setSpecialKey(MozcKey.SpecialKey.F6).build())
        }
        engine?.command(SessionCommand.CommandType.SUBMIT)?.let { applyOutput(ic, it) }
    }

    private fun finishForAppKey(ic: InputConnection) {
        if (selectedReading == null) { commitComposition(ic); return }
        rawRomaji.invalidate()
        // Copy/cut must retain the editor selection rather than collapse it when
        // committing Mozc's result. Preserve the selected visible reading in place.
        ic.finishComposingText()
        engine?.start()
        preedit = ""
        compositionStart = -1
        selectedReading = null
        output = Output.getDefaultInstance()
        conversionPanelDismissed = false
        refreshStrip()
    }

    /**
     * Keep this path independent of normal QWERTY routing. Twelve-key modes map
     * physical letters to Mozc's existing twelve-key digit and symbol table.
     */
    private fun handleTwelveKey(ic: InputConnection, keyCode: Int, event: KeyEvent, fnHeld: Boolean): Boolean {
        if (inputMode == InputMode.QWERTY || directField || engine == null ||
            event.isCtrlPressed || event.isAltPressed || event.isMetaPressed ||
            event.isShiftPressed || event.isSymPressed || fnHeld) return false

        val numeric = inputMode == InputMode.NUMBER_HALF || inputMode == InputMode.NUMBER_FULL
        if (numeric && keyCode == KeyEvent.KEYCODE_DEL && numericCycle.key != null) {
            ic.setComposingText("", 1)
            ic.finishComposingText()
            numericCycle.reset()
            return true
        }
        val action = TwelveKeyKeymap.translate(keyCode, preferences.twelveKeySwapCursorAxes)
        if (action == null) {
            if (numeric) finishNumeric(ic)
            return false
        }
        if (action == TwelveKeyKeymap.Action.NextMode) {
            if (event.repeatCount == 0) advanceInputMode(withinTwelveKey = true)
            return true
        }
        // Physical long-press repeats are not deliberate keypad taps.
        if (event.repeatCount != 0) return true
        rawRomaji.invalidate()
        if (numeric) {
            when (action) {
                TwelveKeyKeymap.Action.NextMode -> return true // handled above
                is TwelveKeyKeymap.Action.Character -> {
                    val key = action.value
                    if (inputMode == InputMode.NUMBER_HALF) {
                        finishNumeric(ic)
                        ic.commitText(key.toString(), 1)
                    } else {
                        val active = numericCycle.key == key &&
                            numericCycle.current?.let {
                                ic.getTextBeforeCursor(it.length, 0)?.toString() == it
                            } == true
                        if (!active) finishNumeric(ic)
                        val value = numericCycle.advance(key)
                        ic.setComposingText(value, 1)
                    }
                }
                is TwelveKeyKeymap.Action.Navigate -> {
                    finishNumeric(ic)
                    EditingBindings.send(ic, action.keyCode, event)
                }
            }
            return true
        }
        when (action) {
            TwelveKeyKeymap.Action.NextMode -> return true // handled above
            is TwelveKeyKeymap.Action.Character -> {
                // Replace an editor selection through Mozc first. Writing only
                // to InputConnection would leave the native reading unchanged.
                deleteSelectedReading(ic)
                val result = engine!!.key(MozcKey.newBuilder().setKeyCode(action.value.code).build())
                applyOutput(ic, result)
            }
            is TwelveKeyKeymap.Action.Navigate -> {
                // Reuse the physical DPAD path: reading selection/cursor,
                // same-row delimiter, candidates and conversion segments all
                // keep the existing Mozc behavior. DPAD keys never remap here.
                val navigation = KeyEvent(event.downTime, event.eventTime, event.action,
                    action.keyCode, event.repeatCount, event.metaState,
                    event.deviceId, event.scanCode, event.flags, event.source)
                if (!handleKey(action.keyCode, navigation)) {
                    EditingBindings.send(ic, action.keyCode, navigation)
                }
            }
        }
        return true
    }

    /**
     * Esc/Back dismissal runs before voice handling, shortcut routing, the
     * input-connection check and handlePanel. A panel close must not depend on
     * an active InputConnection or be intercepted by an earlier shortcut, and
     * repeats of the same press are consumed so Esc does not then cancel the
     * kept conversion through Mozc routing.
     */
    private fun handlePanelDismissKey(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_ESCAPE && event.keyCode != KeyEvent.KEYCODE_BACK) return false
        val packed = packedKey(event.deviceId, event.keyCode)
        if (event.repeatCount > 0 && packed in panelDismissedKeys) return true
        if (event.repeatCount == 0) panelDismissedKeys.remove(packed)
        if (panel.isEmpty()) return false
        panelDismissedKeys.add(packed)
        voice.cancel()
        panel = ""
        renderPanel()
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // First: OS-injected DPAD from the key-surface assistant. Must run
        // before probeKey (it records its own K consumed line), before the
        // resetSwipe below (the injection must not kill its own gesture),
        // and before panel/candidate/shortcut routing.
        if (consumeInjectedDpadDown(keyCode, event)) return true
        probeKey("DOWN", keyCode, event)
        if (!KeyEvent.isModifierKey(keyCode) && keyCode != KeyEvent.KEYCODE_SYM &&
            !isTitanFn(event)) resetSwipe()
        traceLifecycle { "keyDown press=${event.downTime} repeat=${event.repeatCount}" }
        noteModifierDown(event)
        val packed = packedKey(event.deviceId, keyCode)
        if (event.repeatCount == 0) injectedKeys.remove(packed) // expire a stale route
        else injectedKeys[packed]?.takeIf { it.downTime == event.downTime }?.let { injected ->
            if (injected.generation == inputGeneration) {
                currentInputConnection?.sendKeyEvent(event.withMeta(
                    event.metaState or injected.bits,
                    event.flags or KeyEvent.FLAG_SOFT_KEYBOARD))
            }
            consumedKeys[packed] = true
            return true
        }
        val consumed = if (handlePanelDismissKey(event)) true else {
            if (voice.active) { voice.cancel(); voiceStatus = ""; panel = ""; renderPanel() }
            handleKey(keyCode, event)
        }
        traceLifecycle { "keyHandled press=${event.downTime} consumed=$consumed" }
        val key = packedKey(event.deviceId, keyCode)
        consumedKeys[key] = if (event.repeatCount == 0) consumed
            else consumed && consumedKeys[key] != false
        return consumed
    }

    private fun handleKey(keyCode: Int, raw: KeyEvent): Boolean {
        if (isTitanFn(raw)) titanFnDevices.add(raw.deviceId)
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
            !directField && currentInputEditorInfo?.packageName == "dev.utmity.titanime.harness") {
            android.util.Log.i("TitanImeProbe", "key=$keyCode meta=${raw.metaState} japanese=$japanese connected=${currentInputConnection != null}")
        }
        if (handlePanelDismissKey(raw)) return true
        val ic = currentInputConnection ?: return super.onKeyDown(keyCode, raw)
        traceState { "key kind=${when(keyCode) { KeyEvent.KEYCODE_SPACE -> "space"; KeyEvent.KEYCODE_ENTER -> "enter"; else -> "other" }} japanese=$japanese" }
        synchronizeEditor(ic)
        val fnHeld = raw.isFunctionPressed || raw.deviceId in titanFnDevices
        // Leave Android's IME switching chord to the OS, even if an older
        // preference bound it to an application shortcut. The OS chord and
        // registered physical shortcuts are matched on the raw event first,
        // so a latch can never steal or break a physical combination.
        if (SystemImeShortcut.matches(raw, fnHeld)) {
            if (!directField) {
                if (inputMode == InputMode.NUMBER_FULL) finishNumeric(ic)
                else finishForAppKey(ic)
            }
            return super.onKeyDown(keyCode, raw)
        }
        if (inputMode == InputMode.QWERTY && !directField && shortcutProfile.qwertyLanguage?.matches(raw, fnHeld) == true) {
            if (raw.repeatCount == 0) toggleLanguage()
            return true
        }
        if (!directField && shortcutProfile.language?.matches(raw, fnHeld) == true) {
            if (raw.repeatCount == 0 && engine != null && !directField) {
                advanceInputMode()
            }
            return true
        }
        // Modifiers alone have no text to commit. Pass their real Down and Up to
        // the app; never synthesize an early Up while the physical key is held.
        if (KeyEvent.isModifierKey(keyCode) || isTitanFn(raw) || keyCode == KeyEvent.KEYCODE_SYM ||
            keyCode == KeyEvent.KEYCODE_FUNCTION) return super.onKeyDown(keyCode, raw)
        // From here the effective event carries any locked meta on top of the
        // physical meta; with no latch it is the raw event itself.
        val addedBits = addedLockBits(raw)
        val event = if (addedBits == 0) raw else raw.withMeta(raw.metaState or addedBits)
        if (addedBits != 0 && !directField) {
            if (inputMode == InputMode.QWERTY && shortcutProfile.qwertyLanguage?.matches(event, fnHeld) == true) {
                if (raw.repeatCount == 0) toggleLanguage()
                return true
            }
            if (shortcutProfile.language?.matches(event, fnHeld) == true) {
                if (raw.repeatCount == 0 && engine != null) advanceInputMode()
                return true
            }
        }
        // SYM+Enter inserts a literal newline in multiline fields, so chat
        // apps do not treat it as send. Composition is committed first.
        if (SymEnterNewlinePolicy.matches(keyCode, event.isSymPressed,
                currentInputEditorInfo?.inputType ?: 0)) {
            if (preedit.isNotEmpty()) commitComposition(ic)
            ic.commitText("\n", 1)
            return true
        }
        if (!directField && (shortcutProfile.history?.matches(raw, fnHeld) == true ||
                shortcutProfile.history?.matches(event, fnHeld) == true)) {
            if (event.repeatCount == 0) { if (panel == "history") { panel = ""; renderPanel() } else openHistory() }
            return true
        }
        if (!directField && (shortcutProfile.transform?.matches(raw, fnHeld) == true ||
                shortcutProfile.transform?.matches(event, fnHeld) == true)) {
            if (event.repeatCount == 0) { if (panel == "transform") { panel = ""; renderPanel() } else openTransforms() }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_P && handleTwelveKey(ic, keyCode, event, fnHeld)) return true
        if (handlePanel(event, fnHeld)) return true
        if (!directField && panel.isEmpty() && preedit.isNotEmpty() && engine != null) {
            val conversion = KanaConversionBindings.resolve(event.keyCode, event.isShiftPressed, fnHeld,
                event.isCtrlPressed, event.isAltPressed, event.isMetaPressed, event.isSymPressed)
            if (conversion != null) {
                applyOutput(ic, engine!!.key(MozcKey.newBuilder()
                    .setSpecialKey(kanaConversionKey(conversion)).build()))
                return true
            }
            val alternative = preferences.segments == "jk" && output.preedit.hasHighlightedPosition()
            val step = CandidateNavigationPolicy.step(event.keyCode, fnHeld, event.isShiftPressed, alternative,
                event.isCtrlPressed, event.isAltPressed, event.isMetaPressed, event.isSymPressed)
            if (step != null && CandidatePresentation.expanded(output).size >= 2) {
                openCandidates(step)
                return true
            }
        }
        if (handleTwelveKey(ic, keyCode, event, fnHeld)) return true
        if (!directField && panel.isEmpty() && fnHeld && preferences.wordDelete && keyCode == KeyEvent.KEYCODE_DEL &&
            !event.isAltPressed && !event.isMetaPressed && !output.preedit.hasHighlightedPosition()) {
            finishForAppKey(ic)
            val ctrl = KeyEvent(event.downTime, event.eventTime, event.action, event.keyCode, event.repeatCount,
                event.metaState or KeyEvent.META_CTRL_ON)
            EditingBindings.send(ic, KeyEvent.KEYCODE_DEL, ctrl)
            return true
        }
        val navigation = EditingBindings.direction(event, fnHeld, preferences.editing, preferences.editingLayout)
        if (navigation != null && !directField && !output.preedit.hasHighlightedPosition()) {
            rawRomaji.invalidate()
            if (preedit.isNotEmpty() && !event.isCtrlPressed && !event.isShiftPressed &&
                navigation in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT)) {
                engine?.key(MozcKey.newBuilder().setSpecialKey(if (navigation == KeyEvent.KEYCODE_DPAD_LEFT)
                    MozcKey.SpecialKey.LEFT else MozcKey.SpecialKey.RIGHT).build())?.let { applyOutput(ic, it) }
            } else {
                if (preedit.isNotEmpty() && (event.isCtrlPressed || navigation in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN))) finishForAppKey(ic)
                EditingBindings.send(ic, navigation, event)
            }
            return true
        }
        // altText() consults the input device; it can only produce a value
        // while Alt is held, so plain keys skip that lookup entirely.
        val altText = if (event.isAltPressed) PhysicalKeyboardPolicy.altText(event, fnHeld, preferences.altText) else null
        if (event.isCtrlPressed || event.isMetaPressed || (event.isAltPressed && altText == null)) {
            if (japanese && !directField) finishForAppKey(ic)
            return deliverToApp(keyCode, raw, event, addedBits)
        }
        if (japanese && !directField && engine != null && selectedReading != null) {
            val character = event.unicodeChar
            val modified = event.isAltPressed || event.isSymPressed || event.isFunctionPressed || event.deviceId in titanFnDevices
            val replacement = !event.isCtrlPressed && !event.isMetaPressed && character in 33..126 &&
                (!modified || altText != null || !character.toChar().isLetterOrDigit())
            if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL || replacement) {
                deleteSelectedReading(ic)
                if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL) return true
            } else if (!event.isShiftPressed && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                val range = selectedReading!!
                val offset = if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) range.first else range.second
                selectedReading = null
                engine?.moveCursor(preedit.codePointCount(0, offset))?.let { applyOutput(ic, it) }
                return true
            }
        }
        if (japanese && !directField && output.preedit.hasHighlightedPosition()) {
            val action = preferences.segmentBindings().resolve(event, event.isFunctionPressed || event.deviceId in titanFnDevices)
            if (action != null) {
                moveSegment(if (action == SegmentAction.PREVIOUS || action == SegmentAction.SHRINK)
                    MozcKey.SpecialKey.LEFT else MozcKey.SpecialKey.RIGHT,
                    action == SegmentAction.SHRINK || action == SegmentAction.EXPAND)
                return true
            }
        }
        if (altText != null) {
            rawRomaji.invalidate()
            if (japanese && !directField && engine != null && !altText.toChar().isDigit()) {
                applyOutput(ic, engine!!.key(MozcKey.newBuilder().setKeyCode(altText).build()))
            } else {
                if (japanese && !directField) commitComposition(ic)
                ic.commitText(altText.toChar().toString(), 1)
            }
            return true
        }
        if (japanese && !directField && engine != null) {
            val character = event.unicodeChar
            if (!event.isCtrlPressed && !event.isMetaPressed &&
                character in 33..126 && !character.toChar().isLetterOrDigit()) {
                // Use the character actually delivered by Android; never invent a
                // symbol mapping for an Fn/Sym letter whose character is still a letter.
                rawRomaji.invalidate()
                val result = engine!!.key(MozcKey.newBuilder().setKeyCode(character).build())
                applyOutput(ic, result)
                return result.consumed
            }
        }
        if (event.isSymPressed || event.isFunctionPressed || event.deviceId in titanFnDevices) {
            if (japanese && preedit.isNotEmpty()) finishForAppKey(ic)
            return deliverToApp(keyCode, raw, event, addedBits)
        }
        if (!japanese || directField || engine == null) return deliverToApp(keyCode, raw, event, addedBits)
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (output.preedit.hasHighlightedPosition()) {
                moveSegment(if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) MozcKey.SpecialKey.LEFT else MozcKey.SpecialKey.RIGHT,
                    event.isShiftPressed)
                return true
            }
            if (preedit.isNotEmpty() && !event.isShiftPressed) {
                rawRomaji.invalidate()
                val result = engine!!.key(MozcKey.newBuilder().setSpecialKey(
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) MozcKey.SpecialKey.LEFT else MozcKey.SpecialKey.RIGHT).build())
                applyOutput(ic, result)
                return result.consumed
            }
        }
        val special = when (keyCode) {
            KeyEvent.KEYCODE_DEL -> MozcKey.SpecialKey.BACKSPACE
            KeyEvent.KEYCODE_FORWARD_DEL -> MozcKey.SpecialKey.DEL
            KeyEvent.KEYCODE_SPACE -> MozcKey.SpecialKey.SPACE
            KeyEvent.KEYCODE_ENTER -> MozcKey.SpecialKey.ENTER
            KeyEvent.KEYCODE_ESCAPE -> MozcKey.SpecialKey.ESCAPE
            KeyEvent.KEYCODE_DPAD_DOWN -> MozcKey.SpecialKey.DOWN
            KeyEvent.KEYCODE_DPAD_UP -> MozcKey.SpecialKey.UP
            else -> null
        }
        if (special != null) {
            if (preedit.isEmpty()) return deliverToApp(keyCode, raw, event, addedBits)
            if (keyCode != KeyEvent.KEYCODE_SPACE && keyCode != KeyEvent.KEYCODE_ENTER)
                rawRomaji.invalidate()
            if (keyCode == KeyEvent.KEYCODE_ENTER) {
                probeEnter("mozc")
                commitComposition(ic)
                return true
            }
            val key = MozcKey.newBuilder().setSpecialKey(special)
            if (event.isShiftPressed) key.addModifierKeys(MozcKey.ModifierKey.SHIFT)
            val result = engine!!.key(key.build())
            applyOutput(ic, result)
            return result.consumed
        }
        val unicode = event.unicodeChar
        if (unicode in 1..127) {
            val c = unicode.toChar()
            if (!c.isDigit()) {
                val info = currentInputEditorInfo
                val source = if (preedit.isEmpty() && c in 'a'..'z' && event.repeatCount == 0 &&
                    !event.isShiftPressed && !imeWindowVisible && info != null &&
                    info.inputType and InputType.TYPE_MASK_VARIATION == InputType.TYPE_TEXT_VARIATION_FILTER)
                    ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) else null
                val eligible = source != null && source.text?.isEmpty() == true && source.startOffset == 0 &&
                    source.selectionStart == 0 && source.selectionEnd == 0 && source.partialStartOffset < 0
                initialKeyHandoff = null
                rawRomaji.append(c, newComposition = preedit.isEmpty())
                val result = engine!!.key(MozcKey.newBuilder().setKeyCode(c.lowercaseChar().code).build())
                applyOutput(ic, result)
                if (eligible && lastCompositionWriteAccepted && result.consumed && !result.hasResult() && preedit == c.toString()) {
                    initialKeyHandoff = InitialKeyHandoff(info!!.packageName, info.fieldId, c,
                        android.os.SystemClock.uptimeMillis(), event.deviceId to event.keyCode)
                    traceLifecycle { "firstKey receiptCreated" }
                }
                return result.consumed
            }
            if (preedit.isNotEmpty()) {
                commitComposition(ic)
                return deliverToApp(keyCode, raw, event, addedBits)
            }
        }
        return deliverToApp(keyCode, raw, event, addedBits)
    }
}
