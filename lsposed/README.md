# Flexboard for LSPosed

The Flexboard Gboard tweaks as an LSPosed module. Nothing is re-signed or repackaged: it runs
inside your normal Gboard, and a settings app turns each feature on or off.

Built and checked against Gboard `18.0.3.954559732-release-arm64-v8a`.

## Install

1. Build it: the `LSPosed module` workflow builds a debug APK on every push and uploads it as the
   `flexboard-lsposed` artifact. Install that APK.
2. In LSPosed, enable **Flexboard (LSPosed)** and tick **Gboard** in its scope.
3. Force-stop Gboard, then open **Flexboard** to change settings.

### Signing

Builds are signed with a shared key taken from the repository secrets `KEYSTORE_BASE64`,
`KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`, so any build installs over the previous one.
Without the secrets (a fresh clone, a fork pull request) the default debug key is used. Switching a
device from the default key to the shared key changes the signature once: uninstall the old build,
install the new one, and re-enable the module and its Gboard scope in LSPosed.

## Features

| Setting | What it does |
|---|---|
| Hot reload | A card at the top of the settings app opens a sheet of the processes the framework loaded this module into. Reloading swaps this build's code into the running Gboard and reinstalls the hooks, with no restart. Needs libxposed API 102 (module `minApiVersion=102`). Carries the objects only Gboard can recreate across the swap, and skips Gboard's own startup prefs. `autoHotReload=true` also lets the framework reload on update. Ported from PixelInjector, which credits 5ec1cff/MyInjector for the flow |
| Swipe anywhere | Gboard's own word-scrub gesture, from any key rather than only backspace |
| Swipe left / right | Pick the action for each direction (below) |
| Swipe up | Its own action, off by default, from any key except the spacebar (reserved for Gboard's cursor drag). It claims the gesture, so while it is set the module turns Gboard's flick keys off at start |
| Swipe down | Same as swipe up (any key but the spacebar, same action list), independent of it. Restart Gboard after changing |
| Period and punctuation after a swiped space | With a swipe set to Insert space: the first swipe types a space, the next turns it into ". ". Right after that, swipe down steps to the next mark (`. , ? ! : ; ...`) and swipe up to the previous one, on any key but the spacebar. Needs a restart, and turns off Gboard's flick keys so swipe up reaches every key. On by default |
| Swipe distance | How far a swipe must travel before Gboard treats it as a swipe rather than a key press, 40% to 150% of Gboard's own distance. Lower is more sensitive. Scales Gboard's single start distance for the delete scrub (so also left and right) and the swipe up and down distance. Live, no restart. The spacebar drag is untouched |
| Delete punctuation first | A swipe left that would delete a word instead removes only the mark ending the text (`. , ? ! : ; …`, and the space after it); the next swipe takes the word. Off by default |
| Words per swipe | Cap on how many words one swipe handles, 1 to no limit |
| Hold delay | How long a press must be held before a swipe starts (restart) |
| Turn off glide typing | A leftward drag is also a glide, so the two conflict (restart) |
| Modern keypress haptics | Android haptic primitives instead of a plain buzz |
| Vibration slider everywhere | Shows Gboard's own strength slider on every device |
| Suggested settings | Seeds flick keys, number long-press, suggestion strip, grammar check, smart replies on, offensive-word blocking and word suggestions off. Only settings you never touched are written (restart) |
| Enable Rambler | Offers Rambler in Voice settings; not switched on for you |

### Swipe actions

Delete word (Gboard's own, drag back to restore; rightwards it deletes the next word), restore
deleted words, insert space, insert suggestion, cycle suggestions, delete character, move cursor by word or character, select by word or character,
or do nothing. A swipe that really starts on the backspace key always behaves as Gboard's stock
delete swipe.

### Suggestion actions, and what is guessed

**Insert suggestion** enters the strip's main suggestion through Gboard's own pick method, the same
call a tap makes. **Cycle suggestions** then replaces that text with the next candidate from the
same list, wrapping around; with nothing to cycle it makes a first pick. A typical setup: swipe right
set to Insert space, swipe up set to Cycle suggestions. Type a word, swipe right for the space,
swipe right again for the main suggestion, again for the next one, and swipe up to cycle.

Which candidate is the main one (assumed: the highlighted one, else the first) and what a pick leaves
in the editor (assumed: the text, plus at most one space) were read from the code, not observed. If
the text before the cursor is not what was expected, the cycle restarts instead of editing blindly.
Lines are logged to logcat under the tag `Flexboard`, which is the quickest way to see what a swipe
did.

**Cycle suggestions forward / backward** are separate actions, so one gesture can step on and
another step back (for example up and down). Going back with nothing being cycled starts at the last
suggestion.

Only candidates that read as words are used: emoji and punctuation entries on the strip are skipped,
so they can no longer be picked as the main suggestion. The main suggestion is logged on every strip update.

The settings screen has a text field, "Try the keyboard", for testing swipes without leaving the app.

## How it survives Gboard updates

Gboard is minified and renames its internals every release. Nothing here names an obfuscated
member. DexKit finds each target by what it does (a flag name Gboard looks up by string, a trace
label, who calls whom), and the result is cached per Gboard build so only the first start after an
update pays for the search. A target that cannot be found disables only its own feature.

The swipe, haptic and Rambler hooks also check the value they expect to replace, so a Gboard that
changed what it ships is left alone rather than overridden blind.

## Not ported

- **Toolbar** (Bigger Toolbar, Text Action Buttons, Toolbar Hotkeys): these edit Gboard's resources,
  which is a different problem at runtime.
- **Swipe up to undo autocorrect**: replaced here by swipe up cycling suggestions (above).
- **Install as Gboard Clone, Bypass Signature, Hidden Features, Crash reporter**: they exist only
  because the Morphe build is re-signed, which this is not.

## Status

It compiles in CI. It has **not** been run on a device: nothing here has been seen working in
Gboard yet, so treat the first install as a test.
