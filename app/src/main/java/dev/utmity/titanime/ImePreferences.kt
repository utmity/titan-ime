package dev.utmity.titanime

import android.content.Context
import android.content.SharedPreferences
import android.view.KeyEvent

/**
 * Settings access backed by an in-memory snapshot.
 *
 * The physical-key hot path reads several of these values on every keystroke,
 * and repeated SharedPreferences lookups are not free. Values are loaded from
 * the store once, served from fields afterwards, and kept current through the
 * store's own change listener, so writes made through any ImePreferences
 * instance over the same store — the settings UI, the IME service, or tests
 * writing the store directly — are reflected without re-reading the store per
 * key. Setters persist exactly as before; keys, defaults and file are unchanged.
 */
internal class ImePreferences(context: Context) {
    val store = context.getSharedPreferences("ime_settings", Context.MODE_PRIVATE)

    private var loaded = false
    private var cachedVoiceLanguage = "auto"
    private var cachedTransformKey = "t"
    private var cachedEditing = true
    private var cachedClipboardKey = "v"
    private var cachedEditingLayout = "hjkl"
    private var cachedTwelveKeySwapCursorAxes = false
    private var cachedWordDelete = false
    private var cachedAltText = true
    private var cachedPrediction = true
    private var cachedEnterCommitsReading = true
    private var cachedCorrection = true
    private var cachedLearning = true
    private var cachedSwipeProbe = true
    private var cachedSwipeEnabled = true
    private var cachedSwipeSensitivity = "standard"
    private var cachedSwipeAcceleration = "standard"
    private var cachedToggle = "fn"
    private var cachedSegments = "hl"
    private var cachedInputMode = InputMode.QWERTY
    private var cachedLastTwelveKeyMode = InputMode.KANA
    private var cachedJapanese = false
    private var cachedToolbarMode = "always"
    private var cachedShortcutQwertyLanguage: String? = null
    private var cachedShortcutLanguage: String? = null
    private var cachedShortcutHistory: String? = null
    private var cachedShortcutTransform: String? = null
    private var cachedSegmentBindings: SegmentBindings? = null
    private val cachedModifierLocks = mutableSetOf<ModifierLockPolicy.Modifier>()

    // Held in a field on purpose: SharedPreferences keeps only a weak
    // reference to listeners, so registration alone would not keep it alive.
    private val cacheListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        onStoreChanged(key)
        // Notify only after the snapshot above has absorbed the change, so a
        // consumer reacting here can never read a stale cached value. This is
        // the single ordering guarantee for settings propagation: consumers
        // must use this callback instead of registering their own store
        // listener, whose invocation order relative to this one is undefined.
        changeListener?.invoke(key)
    }

    /** Called with the changed key (null after a clear) once the in-memory
     * snapshot already reflects it. */
    var changeListener: ((String?) -> Unit)? = null

    init {
        store.registerOnSharedPreferenceChangeListener(cacheListener)
    }

    private fun reload() {
        cachedVoiceLanguage = store.getString("voice_language", "auto") ?: "auto"
        cachedTransformKey = store.getString("transform_key", "t") ?: "t"
        cachedEditing = store.getBoolean("editing", true)
        cachedClipboardKey = store.getString("clipboard_key", "v") ?: "v"
        cachedEditingLayout = store.getString("editing_layout", "hjkl") ?: "hjkl"
        cachedTwelveKeySwapCursorAxes = store.getBoolean("twelve_key_swap_cursor_axes", false)
        cachedWordDelete = store.getBoolean("word_delete", false)
        cachedAltText = store.getBoolean("alt_text", true)
        cachedPrediction = store.getBoolean("prediction", true)
        cachedEnterCommitsReading = store.getBoolean("enter_commits_reading", true)
        cachedCorrection = store.getBoolean("correction", true)
        cachedLearning = store.getBoolean("learning", true)
        cachedSwipeProbe = store.getBoolean("swipe_probe", false)
        cachedSwipeEnabled = store.getBoolean("swipe_enabled", true)
        cachedSwipeSensitivity = store.getString("swipe_sensitivity", "standard") ?: "standard"
        cachedSwipeAcceleration = store.getString("swipe_acceleration", "standard") ?: "standard"
        cachedToggle = store.getString("toggle", "fn") ?: "fn"
        cachedSegments = store.getString("segments", "hl") ?: "hl"
        cachedInputMode = InputMode.restore(store.getString("input_mode", null))
        cachedLastTwelveKeyMode = InputMode.restoreTwelveKey(store.getString("last_twelve_key_mode", null), cachedInputMode)
        cachedShortcutQwertyLanguage = store.getString("shortcut_qwerty_language", null)
        cachedJapanese = store.getBoolean("japanese", false)
        cachedToolbarMode = store.getString("toolbar_mode", "always") ?: "always"
        cachedShortcutLanguage = store.getString("shortcut_language", null)
        cachedShortcutHistory = store.getString("shortcut_history", null)
        cachedShortcutTransform = store.getString("shortcut_transform", null)
        cachedSegmentBindings = null
        cachedModifierLocks.clear()
        for (modifier in ModifierLockPolicy.Modifier.entries) reloadModifierLock(modifier)
        loaded = true
    }

    private fun ensureLoaded() {
        if (!loaded) reload()
    }

    private fun onStoreChanged(key: String?) {
        if (!loaded) return
        when (key) {
            null -> reload()
            "voice_language" -> cachedVoiceLanguage = store.getString(key, "auto") ?: "auto"
            "transform_key" -> cachedTransformKey = store.getString(key, "t") ?: "t"
            "editing" -> cachedEditing = store.getBoolean(key, true)
            "clipboard_key" -> cachedClipboardKey = store.getString(key, "v") ?: "v"
            "editing_layout" -> cachedEditingLayout = store.getString(key, "hjkl") ?: "hjkl"
            "twelve_key_swap_cursor_axes" -> cachedTwelveKeySwapCursorAxes = store.getBoolean(key, false)
            "word_delete" -> cachedWordDelete = store.getBoolean(key, false)
            "alt_text" -> cachedAltText = store.getBoolean(key, true)
            "prediction" -> cachedPrediction = store.getBoolean(key, true)
            "enter_commits_reading" -> cachedEnterCommitsReading = store.getBoolean(key, true)
            "correction" -> cachedCorrection = store.getBoolean(key, true)
            "learning" -> cachedLearning = store.getBoolean(key, true)
            "swipe_probe" -> cachedSwipeProbe = store.getBoolean(key, false)
            "swipe_enabled" -> cachedSwipeEnabled = store.getBoolean(key, true)
            "swipe_sensitivity" -> cachedSwipeSensitivity = store.getString(key, "standard") ?: "standard"
            "swipe_acceleration" -> cachedSwipeAcceleration = store.getString(key, "standard") ?: "standard"
            "toggle" -> cachedToggle = store.getString(key, "fn") ?: "fn"
            "segments" -> {
                cachedSegments = store.getString(key, "hl") ?: "hl"
                cachedSegmentBindings = null
            }
            "input_mode" -> {
                cachedInputMode = InputMode.restore(store.getString(key, null))
                if (!store.contains("last_twelve_key_mode"))
                    cachedLastTwelveKeyMode = InputMode.restoreTwelveKey(null, cachedInputMode)
            }
            "last_twelve_key_mode" -> cachedLastTwelveKeyMode = InputMode.restoreTwelveKey(store.getString(key, null), cachedInputMode)
            "shortcut_qwerty_language" -> cachedShortcutQwertyLanguage = store.getString(key, null)
            "japanese" -> cachedJapanese = store.getBoolean(key, false)
            "toolbar_mode" -> cachedToolbarMode = store.getString(key, "always") ?: "always"
            "shortcut_language" -> cachedShortcutLanguage = store.getString(key, null)
            "shortcut_history" -> cachedShortcutHistory = store.getString(key, null)
            "shortcut_transform" -> cachedShortcutTransform = store.getString(key, null)
            else -> ModifierLockPolicy.Modifier.entries
                .firstOrNull { it.settingKey == key }?.let { reloadModifierLock(it) }
        }
    }

    private fun reloadModifierLock(modifier: ModifierLockPolicy.Modifier) {
        if (store.getBoolean(modifier.settingKey, true)) cachedModifierLocks.add(modifier)
        else cachedModifierLocks.remove(modifier)
    }

    fun modifierLockEnabled(modifier: ModifierLockPolicy.Modifier): Boolean {
        ensureLoaded()
        return modifier in cachedModifierLocks
    }

    fun setModifierLockEnabled(modifier: ModifierLockPolicy.Modifier, enabled: Boolean) {
        ensureLoaded()
        if (enabled) cachedModifierLocks.add(modifier) else cachedModifierLocks.remove(modifier)
        store.edit().putBoolean(modifier.settingKey, enabled).apply()
    }

    var voiceLanguage: String
        get() { ensureLoaded(); return cachedVoiceLanguage }
        set(value) { cachedVoiceLanguage = value; store.edit().putString("voice_language", value).apply() }
    var transformKey: String
        get() { ensureLoaded(); return cachedTransformKey }
        set(value) { cachedTransformKey = value; store.edit().putString("transform_key", value).apply() }
    var editing: Boolean
        get() { ensureLoaded(); return cachedEditing }
        set(value) { cachedEditing = value; store.edit().putBoolean("editing", value).apply() }
    var clipboardKey: String
        get() { ensureLoaded(); return cachedClipboardKey }
        set(value) { cachedClipboardKey = value; store.edit().putString("clipboard_key", value).apply() }
    var editingLayout: String
        get() { ensureLoaded(); return cachedEditingLayout }
        set(value) { cachedEditingLayout = value; store.edit().putString("editing_layout", value).apply() }
    var twelveKeySwapCursorAxes: Boolean
        get() { ensureLoaded(); return cachedTwelveKeySwapCursorAxes }
        set(value) { cachedTwelveKeySwapCursorAxes = value; store.edit().putBoolean("twelve_key_swap_cursor_axes", value).apply() }
    var wordDelete: Boolean
        get() { ensureLoaded(); return cachedWordDelete }
        set(value) { cachedWordDelete = value; store.edit().putBoolean("word_delete", value).apply() }
    var altText: Boolean
        get() { ensureLoaded(); return cachedAltText }
        set(value) { cachedAltText = value; store.edit().putBoolean("alt_text", value).apply() }
    var prediction: Boolean
        get() { ensureLoaded(); return cachedPrediction }
        set(value) { cachedPrediction = value; store.edit().putBoolean("prediction", value).apply() }
    // Enter while only prediction candidates are showing commits the typed
    // hiragana reading instead of the first prediction. Default on; turning
    // it off restores submitting the focused prediction with Enter.
    var enterCommitsReading: Boolean
        get() { ensureLoaded(); return cachedEnterCommitsReading }
        set(value) { cachedEnterCommitsReading = value; store.edit().putBoolean("enter_commits_reading", value).apply() }
    var correction: Boolean
        get() { ensureLoaded(); return cachedCorrection }
        set(value) { cachedCorrection = value; store.edit().putBoolean("correction", value).apply() }
    var learning: Boolean
        get() { ensureLoaded(); return cachedLearning }
        set(value) { cachedLearning = value; store.edit().putBoolean("learning", value).apply() }
    // Keyboard-surface swipe probe (observation only). Default on for the
    // on-device check; remove with the probe once the event route is known.
    var swipeProbe: Boolean
        get() { ensureLoaded(); return cachedSwipeProbe }
        set(value) { cachedSwipeProbe = value; store.edit().putBoolean("swipe_probe", value).apply() }
    // Keyboard-surface swipe cursor movement. Default on for the on-device
    // check. Sensitivity is stored under the original key as a percent
    // string ("50".."200"); the earlier "high"/"standard"/"low" values
    // migrate on read (see SwipeStepPolicy.sensitivityPercent).
    var swipeEnabled: Boolean
        get() { ensureLoaded(); return cachedSwipeEnabled }
        set(value) { cachedSwipeEnabled = value; store.edit().putBoolean("swipe_enabled", value).apply() }
    val swipeSensitivityPercent: Int
        get() { ensureLoaded(); return SwipeStepPolicy.sensitivityPercent(cachedSwipeSensitivity) }
    fun setSwipeSensitivityPercent(percent: Int) {
        val snapped = SwipeStepPolicy.sensitivityPercent(percent.toString())
        cachedSwipeSensitivity = snapped.toString()
        store.edit().putString("swipe_sensitivity", cachedSwipeSensitivity).apply()
    }
    // Velocity amplification for fast swipes: "none" / "weak" / "standard"
    // / "strong", mapped to a maximum gain by SwipeStepPolicy.
    var swipeAcceleration: String
        get() { ensureLoaded(); return cachedSwipeAcceleration }
        set(value) { cachedSwipeAcceleration = value; store.edit().putString("swipe_acceleration", value).apply() }
    val swipeAccelerationGain: Float
        get() { ensureLoaded(); return SwipeStepPolicy.accelerationGain(cachedSwipeAcceleration) }
    var toggle: String
        get() { ensureLoaded(); return cachedToggle }
        set(value) { cachedToggle = value; store.edit().putString("toggle", value).apply() }
    var segments: String
        get() { ensureLoaded(); return cachedSegments }
        set(value) { cachedSegments = value; cachedSegmentBindings = null; store.edit().putString("segments", value).apply() }
    var inputMode: InputMode
        get() { ensureLoaded(); return cachedInputMode }
        set(value) {
            ensureLoaded()
            if (cachedInputMode == value) return
            if (value != InputMode.QWERTY) cachedLastTwelveKeyMode = value
            cachedInputMode = value
            // Persist together so returning to QWERTY never loses the last
            // twelve-key submode, even across a service/process restart.
            store.edit().putString("input_mode", value.name)
                .putString("last_twelve_key_mode", cachedLastTwelveKeyMode.name).apply()
        }
    val lastTwelveKeyMode: InputMode
        get() { ensureLoaded(); return cachedLastTwelveKeyMode }
    var japanese: Boolean
        get() { ensureLoaded(); return cachedJapanese }
        set(value) { cachedJapanese = value; store.edit().putBoolean("japanese", value).apply() }
    var toolbarMode: String
        get() { ensureLoaded(); return cachedToolbarMode }
        set(value) {
            require(value in setOf("always", "compose", "conversion"))
            cachedToolbarMode = value
            store.edit().putString("toolbar_mode", value).apply()
        }

    fun shortcut(action: String): ShortcutBinding? {
        require(action in setOf("language", "history", "transform", "qwerty_language"))
        ensureLoaded()
        val saved = when (action) {
            "language" -> cachedShortcutLanguage
            "history" -> cachedShortcutHistory
            "transform" -> cachedShortcutTransform
            else -> cachedShortcutQwertyLanguage
        }
        if (saved == "off") return null
        if (saved != null) return ShortcutBinding.decode(saved)
        // Preserve existing profiles until the user explicitly records a new key.
        return when (action) {
            "language" -> when (cachedToggle) {
                "sym" -> ShortcutBinding(KeyEvent.KEYCODE_SPACE, ShortcutBinding.SYM)
                "alt" -> ShortcutBinding(KeyEvent.KEYCODE_SPACE, ShortcutBinding.ALT)
                else -> ShortcutBinding(KeyEvent.KEYCODE_SPACE, ShortcutBinding.FN)
            }
            "history" -> when (cachedClipboardKey) {
                "off" -> null
                "b" -> ShortcutBinding(KeyEvent.KEYCODE_B, ShortcutBinding.FN)
                else -> ShortcutBinding(KeyEvent.KEYCODE_V, ShortcutBinding.FN)
            }
            "qwerty_language" -> {
                val binding = ShortcutBinding(KeyEvent.KEYCODE_SPACE, ShortcutBinding.FN or ShortcutBinding.SHIFT)
                // Do not steal a chord already customized by an existing user.
                if (listOf("language", "history", "transform").any { shortcut(it) == binding }) null else binding
            }
            else -> when (cachedTransformKey) {
                "off" -> null
                "g" -> ShortcutBinding(KeyEvent.KEYCODE_G, ShortcutBinding.FN)
                else -> ShortcutBinding(KeyEvent.KEYCODE_T, ShortcutBinding.FN)
            }
        }
    }

    fun setShortcut(action: String, binding: ShortcutBinding?) {
        require(action in setOf("language", "history", "transform", "qwerty_language"))
        require(binding == null || !binding.reserved())
        val encoded = binding?.encode() ?: "off"
        ensureLoaded()
        when (action) {
            "language" -> cachedShortcutLanguage = encoded
            "history" -> cachedShortcutHistory = encoded
            "transform" -> cachedShortcutTransform = encoded
            else -> cachedShortcutQwertyLanguage = encoded
        }
        store.edit().putString("shortcut_$action", encoded).apply()
    }

    fun shortcuts() = ShortcutProfile(shortcut("language"), shortcut("history"), shortcut("transform"), shortcut("qwerty_language"))

    fun matchesToggle(event: KeyEvent, fn: Boolean): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_SPACE || event.isShiftPressed || event.isCtrlPressed || event.isMetaPressed) return false
        return when (toggle) {
            "sym" -> event.isSymPressed && !fn && !event.isAltPressed
            "alt" -> event.isAltPressed && !fn && !event.isSymPressed
            else -> fn && !event.isAltPressed && !event.isSymPressed
        }
    }
    fun segmentBindings(): SegmentBindings {
        ensureLoaded()
        cachedSegmentBindings?.let { return it }
        val built = if (cachedSegments != "jk") SegmentBindings()
        else SegmentBindings(listOf(
            SegmentBinding(KeyEvent.KEYCODE_J, false, SegmentAction.PREVIOUS),
            SegmentBinding(KeyEvent.KEYCODE_K, false, SegmentAction.NEXT),
            SegmentBinding(KeyEvent.KEYCODE_U, false, SegmentAction.SHRINK),
            SegmentBinding(KeyEvent.KEYCODE_O, false, SegmentAction.EXPAND)))
        cachedSegmentBindings = built
        return built
    }
}
