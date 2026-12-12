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
| Swipe anywhere | Gboard's own word-scrub gesture, from any key rather than only backspace |
| Swipe left / right | Pick the action for each direction (below) |
| Apply autocorrect on swipe space | For the Insert space action: send the space through Gboard like a spacebar press (autocorrect applies), or a plain space |
| Swipe up cycles suggestions | **Experimental, off by default.** Swipe up on any key to insert the next suggestion from the strip; keep swiping to step through the rest |
| Words per swipe | Cap on how many words one swipe handles, 1 to no limit |
| Hold delay | How long a press must be held before a swipe starts (restart) |
| Turn off glide typing | A leftward drag is also a glide, so the two conflict (restart) |
| Modern keypress haptics | Android haptic primitives instead of a plain buzz |
| Vibration slider everywhere | Shows Gboard's own strength slider on every device |
| Suggested settings | Seeds flick keys, number long-press, suggestion strip, grammar check, smart replies on, offensive-word blocking and word suggestions off. Only settings you never touched are written (restart) |
| Enable Rambler | Offers Rambler in Voice settings; not switched on for you |

### Swipe actions

Delete word (Gboard's own, drag back to restore; rightwards it deletes the next word), restore
deleted words, insert space, delete character, move cursor by word or character, select by word or character,
or do nothing. A swipe that really starts on the backspace key always behaves as Gboard's stock
delete swipe.

### Swipe up cycling, and what is guessed

The first swipe picks the suggestion after the highlighted one through Gboard's own pick method;
later swipes replace that text with the next candidate from the same list. Which candidate is the
autocorrect (assumed: the highlighted one) and what a pick leaves in the editor (assumed: the
text, plus at most one space) were read from the code, not observed. If the text before the cursor
is not what was expected, the cycle restarts instead of editing blindly.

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
