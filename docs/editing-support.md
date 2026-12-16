Current toolbar controls, including removal of history search, are documented in [compact-toolbar.md](compact-toolbar.md). The implementation history below predates that update.

# Physical editing and input support

## Routing

The default ordinary-editing layout is Fn+H/L/K/J (left/right/up/down). Settings
can disable it or select Fn+A/D/W/S. During Mozc conversion, existing segment
bindings win; no navigation translation runs. Fn+U/O still shrinks/extends a
segment. Password and TYPE_NULL/direct fields retain application key handling,
including Termux Ctrl/Alt/Meta. No terminal package check was added.

Within reading composition, plain horizontal movement uses Mozc without commit.
Shift+Fn+horizontal extends a range while preserving its anchor using an available
full ExtractedText snapshot and ICU character boundaries (UTF-16 offsets). This
does not split surrogate pairs or combining sequences. If a usable snapshot is
unavailable, a paired arrow Down/Up is sent to the editor. Ordinary arrows and
multiline movement are delegated to the editor that owns line layout.

Ctrl+Fn+left/right requests word movement. Vertical/word movement finalizes a
pending composition before delegating. Optional Fn+Backspace requests Ctrl+Backspace
(default off). App support determines word deletion and word/vertical selection;
the IME does not approximate screen geometry or guarantee these operations in
every editor. Right Shift remapped to Ctrl remains Ctrl. Synthetic pairs strip
Fn and retain Ctrl/Shift; physical consumed-key lifetime accounting is unchanged.

## Keyboard-surface swipe

Tracing a finger across the physical key surface moves the cursor in plain
text input. The Titan 2 Elite reports the gesture to the IME as generic
motion events (about 100 coordinate units per key pitch on both axes), so no
key events are consumed by the swipe itself. The axis locks once one direction
clearly dominates; after that only the locked axis counts and the remainder
carries over, so reversing first cancels the remainder before stepping back.
Per-sample and per-gesture caps drop excess movement instead of queueing it.

Shift (held or toggle-locked) extends the selection horizontally. SYM makes
horizontal movement word-wise and vertical movement paragraph-wise, with a
double step distance and lower caps. The swipe does not run during
composition/conversion or while candidates are shown, in the twelve-key
layout, or in password fields.

Settings (QWERTY page) control the feature:

- Enable/disable (default on).
- Sensitivity, 50–200% in 10% steps (default 100%). 100% is one cursor step
  per half key pitch (50 units); higher percentages step over shorter
  distances. The earlier high/standard/low values migrate to 140/100/70%.
- Acceleration: none/weak/standard/strong (default standard). Slow tracing
  stays 1:1 at the sensitivity distance; faster flicks amplify movement up
  to a maximum gain of 1/1.6/2.2/3 respectively, based on smoothed speed.
  SYM receives only half the amplification. A pause forgets the speed, so a
  resumed gesture does not inherit the previous flick's gain.
- An observation-only probe line (default on for device checks) shows the
  motion events reaching the IME under the candidate bar; it changes no
  input behaviour and can be turned off once the gesture is confirmed.

## Candidate navigation and kana conversion

The horizontal candidate strip has been removed. The candidate grid is now the
only list; it is shown when there is at least one candidate (or the raw-romaji
row) and the toolbar is visible: prediction and collapsed conversion show the
same grid clipped to one row, and conversion start or the toolbar expand button
shows the full three-row grid. The toolbar buttons that used to share the strip row (mode,
expand, voice, IME switcher, menu) remain in their own row directly above the
list; other panels stay below it.

With a non-empty composition and at least two candidates, Fn+J (next), Fn+K
(previous), Down or Up moves the list selection one step from the focused
candidate. When the segment profile is J/K and a segment is highlighted,
movement switches to Fn+H/L exactly like the expanded list. Without a
composition, or with fewer than two candidates, these keys keep their existing
cursor/editor meaning. Movement wraps and counts the raw-romaji row as the final
candidate. While the list is collapsed, moving beyond the visible row scrolls
the selected row into view instead of expanding the list automatically.

The full list opens automatically on the output that starts conversion (Space
transitions the reading to a highlighted segment with at least two candidates),
selecting Mozc's focused candidate. Further Space presses keep native candidate
routing while the list stays expanded and its selection follows the focused
candidate. Enter commits. Ending or cancelling conversion collapses the list
back to one row. Esc/Back, the close button and the expand toggle collapse the
list to one row and keep the conversion; with no list expanded, Esc keeps its
existing Mozc routing (back to reading). While the list is collapsed, Enter
commits the selected cell and the same navigation keys move the selection.
Collapsing the list manually during conversion suppresses auto-expansion for
the rest of that conversion; only a fresh conversion start auto-expands again.
Since the collapsed list remains visible, Fn+J/K scroll the selected row rather
than re-expanding it; the expand button is the explicit way back to three rows.
Esc/Back dismissal is checked before input-connection, shortcut and voice
handling, and repeats/Up of a dismissing press are consumed.

The toolbar-display setting still governs whether the candidate list is visible
at all: the "conversion only" mode hides the collapsed prediction list, and the
existing Fn+J/K fallback opens the expanded list in that case. The raw-romaji
row remains the final grid cell, and the `n/total` footer is shared by the
collapsed and expanded forms.

During composition or conversion, Sym+F (digit-6 position), Sym+Z (digit-7
position), Sym+X (digit-8 position), Sym+C (digit-9 position) and Sym+Q
(digit-0 position) send Mozc F6/F7/F8/F9/F10 (hiragana, fullwidth katakana,
halfwidth katakana, fullwidth romaji, halfwidth romaji). On the Titan 2 Elite,
the Alt digit layer is the left-hand cluster Q=0, W=1, E=2, R=3, S=4, D=5,
F=6, Z=7, X=8, C=9; digits are delivered as Alt+letter KCM characters, not
KEYCODE_6..0, so the chords use the matching digit positions. Sym alone is
required and Fn, Shift, Ctrl, Alt and Meta must not be held, so segment,
editing, and shortcut bindings keep precedence.

## Clipboard

Settings → clipboard history → enable saving (off by default). New one-item text
copies observed while an ordinary editor is active are saved locally. No initial
clipboard scrape, URI coercion, background polling, network or broad storage
permission. Sensitive-flag data, direct/password fields, no-personalized-learning
fields, blank text and text longer than 10,000 UTF-16 units are excluded.
Unflagged secrets cannot be reliably detected; keep saving off for those copies.

Fn+V opens the panel; settings allow Fn+B or no shortcut. Fn+J/K or Down/Up selects,
Enter pastes; tapping an item also pastes. Typing searches literal clipboard text
(ASCII physical search is supported; this panel does not run another Mozc session).
Backspace edits the query and Esc closes. No caret is moved by opening/closing.
Pasting explicitly commits any pending composition once, then inserts the entry.

Pin toggle/deletion affect the selected item. Full deletion requires a second
confirmation and includes pins. Deduplication uses exact text; pinned entries
sort first. Total capacity includes pins (10/20/50 via settings); reducing the
limit trims to it. Disabling saving retains existing data; disabled history cannot
be pasted through the panel. JSON is stored in app-private SharedPreferences,
with application backup disabled. Android may withhold clipboard access; missed
copies are not reconstructed. Pins cannot exceed the total limit.

## Menu, Undo and autofill

The compact ordinary-input bar exposes `…` in English as well as Japanese mode.
The panel includes history, standard autofill request, system IME picker,
Undo/Redo and settings. It does not modify Android's app-owned selection menu.
Opening/closing preserves composition. Undo/Redo uses performContextMenuAction
once; a rejected action shows an unsupported notice, with no fallback replay.
Physical Ctrl+Z/Ctrl+Shift+Z remains application-owned. There is no IME undo stack.

API 30+ inline suggestions use Android's InlineSuggestionsRequest and remote
InlineContentView, with AndroidX Autofill 1.1.0 V1 styles. No suggestion content is
read into text, persisted or logged. Old asynchronous callbacks are invalidated
when the editor changes. Unsupported UI versions or absent suggestions are safe.
Inline suggestions are now also requested for password/direct fields while the
normal key path remains direct. Only remote provider views are rendered; no text
is extracted. See input-extensions.md for the current scope and validation.
The standard host autofill UI can still operate independently of Titan.

The menu forwards android.R.id.autofill to the host; support is app-dependent.
Settings can open Android's autofill service selection screen, without selecting
a provider. Neither route forces a password manager vault to open. Google/Bitwarden
provider interoperability and actual inline display remain **device-unverified**.
Do not describe them as working merely because the API compiles.

## API references and dependency

- [Clipboard restrictions](https://developer.android.com/about/versions/10/privacy/changes#clipboard-data)
- [Sensitive clipboard data](https://developer.android.com/privacy-and-security/risks/secure-clipboard-handling)
- [InputConnection](https://developer.android.com/reference/android/view/inputmethod/InputConnection)
- [InlineSuggestion](https://developer.android.com/reference/android/view/inputmethod/InlineSuggestion)
- [AndroidX inline UI](https://developer.android.com/reference/androidx/autofill/inline/v1/InlineSuggestionUi)

AndroidX Autofill is Apache-2.0 licensed. The library supplies the public inline
style format; it is not a password manager and does not add network permissions.
