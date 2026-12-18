package dev.utmity.titanime

/**
 * Toggle-lock state machine for physical modifiers, independent of Android.
 *
 * Press tracking and locking are separate states: a lock belongs to a
 * modifier group (left and right Shift operate the same lock), while a press
 * belongs to one physical key. A modifier tapped alone (Down, then Up with
 * no other key activity in between) toggles its lock on the Up. Holding a
 * modifier while pressing another key is an ordinary chord and never
 * changes the lock, including when the modifier was already locked.
 * Fn, Meta and Caps Lock are never lock targets.
 */
internal class ModifierLockPolicy {
    enum class Modifier(val settingKey: String, val label: String) {
        SHIFT("lock_shift", "Shift"),
        ALT("lock_alt", "Alt"),
        SYM("lock_sym", "SYM"),
        CTRL("lock_ctrl", "Ctrl")
    }

    data class PhysicalKey(val deviceId: Int, val keyCode: Int, val scanCode: Int)

    private data class Press(
        val modifier: Modifier,
        val downTime: Long,
        var used: Boolean
    )

    private val pressed = mutableMapOf<PhysicalKey, Press>()
    private val locked = mutableSetOf<Modifier>()

    fun isLocked(modifier: Modifier): Boolean = modifier in locked

    fun anyLocked(): Boolean = locked.isNotEmpty()

    fun lockedModifiers(): List<Modifier> = Modifier.entries.filter { it in locked }

    /**
     * Record one physical Down. [modifier] is non-null only for an enabled,
     * recognized Titan modifier in an eligible field; every other Down still
     * counts as activity that disqualifies a pending tap. [anotherModifierHeld]
     * comes from the raw meta state after excluding the current group, so a
     * chord whose other modifier was already held before this Down (and whose
     * Down this service may never have seen) cannot become a tap either.
     */
    fun onDown(
        key: PhysicalKey,
        downTime: Long,
        repeatCount: Int,
        modifier: Modifier?,
        anotherModifierHeld: Boolean = false
    ) {
        val previous = pressed[key]
        if (previous?.downTime == downTime) return // own repeat or duplicate
        if (repeatCount == 0) pressed.remove(key) // replace a stale, unmatched Down
        val overlaps = pressed.isNotEmpty()
        for (press in pressed.values) press.used = true
        // Other-key repeats count as activity; an orphan modifier repeat never
        // creates a new candidate.
        if (repeatCount == 0 && modifier != null) {
            pressed[key] = Press(modifier, downTime, overlaps || anotherModifierHeld)
        }
    }

    /** Future gesture input: a recognized swipe also disqualifies a tap. */
    fun onOtherAction() {
        for (press in pressed.values) press.used = true
    }

    /**
     * Resolve one physical Up. Returns true only when a lock actually
     * toggled, so the caller can refresh the lock badge; it never means the
     * physical Up should be consumed.
     */
    fun onUp(key: PhysicalKey, downTime: Long, canceled: Boolean): Boolean {
        val press = pressed[key] ?: return false
        if (press.downTime != downTime) return false
        pressed.remove(key)
        if (canceled || press.used) return false
        if (!locked.remove(press.modifier)) locked.add(press.modifier)
        return true
    }

    /** Drop locks and pending tap candidates. Delivery records for keys
     * already sent to the app live elsewhere and keep their own lifetime. */
    fun clear() {
        pressed.clear()
        locked.clear()
    }
}
