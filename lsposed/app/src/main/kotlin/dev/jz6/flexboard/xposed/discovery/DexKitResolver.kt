package dev.jz6.flexboard.xposed.discovery

import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData

/**
 * Finds Gboard's obfuscated members by what they do, not what they are called.
 *
 * Gboard is minified by R8, which renames on every release, so a letter written down here would
 * silently point at a different member after an update. Each anchor below is one the stock code
 * cannot lose without losing the feature itself — a flag name Gboard's own flag system looks up by
 * string, a trace label, a caller whose job is fixed — and each was checked to be unique in
 * Gboard 18.0.3.954559732.
 */
object DexKitResolver {
    private const val LATIN_IME = "com.google.android.apps.inputmethod.libs.latin5.LatinIme"

    /** Declared by the flag holder whose class initializer also builds a long-valued flag. */
    private const val HAPTIC_FLAG = "vibration_effect_min_sdk"

    /** Names a holder that builds boolean flags. */
    private const val RAMBLER_FLAG = "enable_agentic_dictation"

    /** Gboard's own trace label in the scrub engine's entry point. */
    private const val SCRUB_HANDLE_ANCHOR = "ScrubMotionEventHandler.handle"

    /** Only the key-release effect calls the vibration mode selector and carries this label. */
    private const val KEY_RELEASE_ANCHOR = "PressEffectPlayerImpl.performKeyReleaseEffect"

    private const val PRIME_KEYBOARD = "com.google.android.libraries.inputmethod.keyboard.impl.PrimeKeyboard"

    private val nativeLoadFailure: String? by lazy {
        try {
            System.loadLibrary("dexkit")
            null
        } catch (error: UnsatisfiedLinkError) {
            "libdexkit.so failed to load: ${error.message}"
        }
    }

    fun nativeLoadFailed(): Boolean = nativeLoadFailure != null

    fun resolve(apkPaths: List<String>): Targets {
        nativeLoadFailure?.let { return merge(null, listOf(it)) }
        var merged: Targets? = null
        val errors = ArrayList<String>()
        for (path in apkPaths.distinct()) {
            try {
                DexKitBridge.create(path).use { bridge ->
                    merged = merge(merged, emptyList(), resolve(bridge))
                }
            } catch (exception: Exception) {
                errors += "$path: ${exception.javaClass.simpleName}: ${exception.message}"
            }
        }
        return merge(merged, errors)
    }

    /**
     * Keeps the first non-null target for each slot across APKs, then reports what is still
     * missing. [errors] are APK-level failures (DexKit could not open a file) and are kept as is.
     */
    private fun merge(base: Targets?, errors: List<String>, next: Targets? = null): Targets {
        val longFactory = base?.longFlagFactory ?: next?.longFlagFactory
        val boolFactory = base?.boolFlagFactory ?: next?.boolFlagFactory
        val vibration = base?.vibrationMode ?: next?.vibrationMode
        val scrub = base?.scrubHandle ?: next?.scrubHandle
        val taken = base?.takeDeletedText ?: next?.takeDeletedText
        val strip = base?.candidateStrip ?: next?.candidateStrip
        val select = base?.selectCandidate ?: next?.selectCandidate
        // The suggestion targets are not listed as failures: only swipe up needs them, and a
        // missing one must not stop the other targets from being cached.
        val failures =
            buildList {
                addAll(errors)
                if (longFactory == null) add("long flag factory (haptics, Rambler)")
                if (boolFactory == null) add("boolean flag factory (Rambler)")
                if (vibration == null) add("vibration mode selector")
                if (scrub == null) add("scrub engine entry point (swipes)")
                if (taken == null) add("deleted-text getter (restore)")
            }
        return Targets(longFactory, boolFactory, vibration, scrub, taken, failures, strip, select)
    }

    private fun resolve(bridge: DexKitBridge): Targets {
        val longFactory = resolveLongFlagFactory(bridge)
        val boolFactory = resolveBoolFlagFactory(bridge, longFactory)
        val strip = resolveCandidateStrip(bridge)
        return Targets(
            longFactory?.toRef(),
            boolFactory?.toRef(),
            resolveVibrationMode(bridge)?.toRef(),
            resolveScrubHandle(bridge)?.toRef(),
            resolveTakeDeletedText(bridge)?.toRef(),
            emptyList(),
            strip?.toRef(),
            strip?.let { resolveSelectCandidate(bridge, it) }?.toRef(),
        )
    }

    /**
     * The `(String, long)` flag factory, read out of the class initializer that declares the
     * haptic flag. That initializer also calls the boolean and string factories, which is why the
     * parameter list, not a name, picks it out.
     */
    private fun resolveLongFlagFactory(bridge: DexKitBridge): MethodData? {
        val holder =
            bridge
                .findMethod { matcher { usingStrings = listOf(HAPTIC_FLAG) } }
                .singleOrNull { it.methodName == "<clinit>" }
                ?: return null
        return holder.invokes
            .filter { it.paramTypeNames == listOf("java.lang.String", "long") && !it.isConstructor }
            .distinctBy { it.identity() }
            .singleOrNull()
    }

    /**
     * The `(String, boolean)` factory: same class as the long one, found from the Rambler flag's
     * holder so the two are tied together rather than guessed from a shared name.
     */
    private fun resolveBoolFlagFactory(bridge: DexKitBridge, longFactory: MethodData?): MethodData? {
        longFactory ?: return null
        val holder =
            bridge
                .findMethod { matcher { usingStrings = listOf(RAMBLER_FLAG) } }
                .singleOrNull { it.methodName == "<clinit>" }
                ?: return null
        return holder.invokes
            .filter {
                it.paramTypeNames == listOf("java.lang.String", "boolean") &&
                    it.declaredClassName == longFactory.declaredClassName &&
                    it.returnTypeName == longFactory.returnTypeName &&
                    !it.isConstructor
            }.distinctBy { it.identity() }
            .singleOrNull()
    }

    private fun resolveVibrationMode(bridge: DexKitBridge): MethodData? {
        val caller =
            bridge
                .findMethod { matcher { usingStrings = listOf(KEY_RELEASE_ANCHOR) } }
                .singleOrNull()
                ?: return null
        return caller.invokes
            .filter {
                it.paramTypeNames == listOf("android.content.Context") &&
                    it.returnTypeName == "int" &&
                    !it.isConstructor
            }.distinctBy { it.identity() }
            .singleOrNull()
    }

    private fun resolveScrubHandle(bridge: DexKitBridge): MethodData? =
        bridge
            .findMethod { matcher { usingStrings = listOf(SCRUB_HANDLE_ANCHOR) } }
            .filter { it.paramTypeNames == listOf("android.view.MotionEvent") }
            .singleOrNull()

    /**
     * `Lomu;->a(I)CharSequence`: the one call in the IME's event dispatcher that takes an int and
     * returns text. It performs a scrub delete and hands back what it removed, which is the only
     * place that text is available.
     */
    private fun resolveTakeDeletedText(bridge: DexKitBridge): MethodData? {
        val ime = bridge.getClassData(LATIN_IME) ?: return null
        return ime.methods
            .flatMap { it.invokes }
            .filter {
                it.paramTypeNames == listOf("int") &&
                    it.returnTypeName == "java.lang.CharSequence" &&
                    !it.isConstructor
            }.distinctBy { it.identity() }
            .singleOrNull()
    }

    /**
     * The keyboard layer's candidate setter, `PrimeKeyboard.c(List, Candidate, boolean)`.
     *
     * Every update to the suggestion strip passes through it: the IME hands candidates to the
     * keyboard manager, which hands them to the active keyboard. The class has a name Gboard
     * cannot rename (layout XML refers to it); only the method is picked by shape, as the one
     * `(List, X, boolean) -> void` on it. A candidate setter that sits further in, on the toolbar's
     * controller, was tried first and is fed only by the toolbar, so it never saw the strip.
     */
    private fun resolveCandidateStrip(bridge: DexKitBridge): MethodData? =
        bridge
            .getClassData(PRIME_KEYBOARD)
            ?.methods
            ?.filter {
                it.paramTypeNames.size == 3 &&
                    it.paramTypeNames[0] == "java.util.List" &&
                    it.paramTypeNames[2] == "boolean" &&
                    it.returnTypeName == "void" &&
                    !it.isConstructor &&
                    !java.lang.reflect.Modifier.isStatic(it.modifiers)
            }?.singleOrNull()

    /**
     * `LatinIme.t(Candidate, boolean)`. Of the IME's `(Candidate, boolean)` methods it is the one
     * doing the most, because it branches on the candidate's kind; the others only forward to the
     * decoder.
     */
    private fun resolveSelectCandidate(bridge: DexKitBridge, strip: MethodData): MethodData? {
        val candidate = strip.paramTypeNames[1]
        val ime = bridge.getClassData(LATIN_IME) ?: return null
        return ime.methods
            .filter {
                it.paramTypeNames == listOf(candidate, "boolean") &&
                    it.returnTypeName == "void" &&
                    !it.isConstructor
            }.maxByOrNull { it.invokes.size }
    }

    private fun MethodData.identity() = "$declaredClassName.$methodName$paramTypeNames:$returnTypeName"

    private fun MethodData.toRef() =
        MethodRef(declaredClassName, methodName, returnTypeName, paramTypeNames)
}
