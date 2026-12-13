package dev.jz6.flexboard.xposed.hook

import android.view.inputmethod.InputConnection
import dev.jz6.flexboard.xposed.Logger
import dev.jz6.flexboard.xposed.discovery.Targets
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Enters and cycles the suggestion strip's candidates.
 *
 * ## How
 *
 * The strip controller is handed every new candidate list; a hook on that setter keeps the latest
 * one and which candidate Gboard highlighted. Entering a suggestion goes through Gboard's own
 * pick method, which is exactly what tapping it does, so Gboard's decoder and its learning see a
 * real selection. Cycling then steps on through the *same* list by replacing the text just
 * entered, using the input connection: by then the strip shows predictions for the next word, so
 * it can no longer be the source.
 *
 * ## What is guessed
 *
 * Which candidate is the main one (taken to be the highlighted one, else the first), and that a
 * pick leaves the text followed by at most one space. Both were read from the code, not observed.
 * When the text before the cursor is not what a pick should have left, the cycle is dropped and
 * the next call starts again from the strip, so a wrong guess costs one swipe, not the user's text.
 */
class SuggestionCycler private constructor(
    private val select: Method,
    private val text: Field,
) {
    private class Snapshot(val candidates: List<Any>, val highlighted: Any?)

    private class Cycle(val texts: List<String>, var index: Int)

    @Volatile
    private var snapshot: Snapshot? = null
    private var cycle: Cycle? = null

    /**
     * The object [select] belongs to. It is *not* the `InputMethodService`: Gboard's service
     * (`LatinIME`) holds a separate engine object (`LatinIme`) that carries the pick method, so
     * the service handed to the swipe actions is the wrong receiver. It is captured as the engine
     * is constructed, and again whenever Gboard makes a pick itself.
     */
    @Volatile
    private var engine: Any? = null

    private fun textOf(candidate: Any): String = text.get(candidate)?.toString().orEmpty()

    private fun isWord(value: String): Boolean = value.any { it.isLetterOrDigit() }

    fun remember(list: List<*>?, highlighted: Any?) {
        // Only candidates that read as words. Emoji (and punctuation-only entries) share the strip
        // with the words, and one of them used to win as "the main suggestion". A call whose list
        // holds no word at all, such as an emoji-only update, leaves the last real list in place.
        val usable = list?.filterNotNull()?.filter { isWord(textOf(it)) }.orEmpty()
        if (usable.isNotEmpty()) {
            val main = highlighted?.takeIf { h -> usable.any { it === h } }
            snapshot = Snapshot(usable, main)
            Logger.info(
                "suggestions: ${usable.map(::textOf)} main=${main?.let(::textOf)} " +
                    "(strip had ${list?.size ?: 0})",
            )
        }
    }

    /** Enters the main suggestion, then lets [step] cycle through the others. */
    fun pickMain(ime: Any, connection: InputConnection) {
        val shot = snapshot
        if (shot == null) {
            Logger.info("suggestion: none available yet")
            return
        }
        val all = shot.candidates
        val main = all.indexOfFirst { it === shot.highlighted }.let { if (it < 0) 0 else it }
        enter(ime, rotated(all, main), "main")
    }

    /**
     * Completes the word being typed. Prefers what Gboard highlighted when that differs from the
     * typed word (its own correction), else the first suggestion that extends the typed word.
     * False, and nothing entered, when the word is already complete or nothing fits.
     */
    fun pickCompletion(ime: Any, connection: InputConnection): Boolean {
        val shot = snapshot ?: return false
        val typed = wordBeforeCursor(connection)
        if (typed.isEmpty()) return false
        val all = shot.candidates
        val choice =
            shot.highlighted?.takeIf { !textOf(it).equals(typed, ignoreCase = true) }
                ?: all.firstOrNull {
                    val t = textOf(it)
                    t.length > typed.length && t.startsWith(typed, ignoreCase = true)
                }
        if (choice == null) {
            Logger.info("suggestion (complete): '$typed' needs no completion in ${all.map(::textOf)}")
            return false
        }
        enter(ime, rotated(all, all.indexOfFirst { it === choice }), "complete")
        return true
    }

    /**
     * One cycling step: the next suggestion ([delta] = 1) or the previous one (-1), or a first
     * pick if nothing is being cycled. Going back from nothing starts at the last suggestion.
     */
    fun step(ime: Any, connection: InputConnection, delta: Int = 1) {
        val active = cycle
        if (active != null && continueCycle(active, connection, delta)) return
        cycle = null
        val shot = snapshot
        if (shot == null) {
            Logger.info("suggestion: none available yet")
            return
        }
        val all = shot.candidates
        val from = all.indexOfFirst { it === shot.highlighted }.let { if (it < 0) 0 else it }
        var ordered = rotated(all, from)
        // A candidate that is just the word as typed changes nothing, so start past it.
        val typed = wordBeforeCursor(connection)
        while (ordered.size > 1 && textOf(ordered.first()) == typed) ordered = ordered.drop(1) + ordered.first()
        enter(ime, ordered, "cycle", if (delta < 0) ordered.size - 1 else 0)
    }

    private fun rotated(all: List<Any>, start: Int): List<Any> =
        List(all.size) { all[(start + it).mod(all.size)] }

    private fun wordBeforeCursor(connection: InputConnection): String {
        val before = connection.getTextBeforeCursor(40, 0)?.toString().orEmpty()
        return before.takeLastWhile { !it.isWhitespace() }
    }

    private fun enter(ime: Any, ordered: List<Any>, why: String, at: Int = 0) {
        val texts = ordered.map(::textOf)
        val target = engine
        if (target == null) {
            Logger.warn("suggestion: Gboard's engine object not captured yet")
            return
        }
        select.invoke(target, ordered[at], true)
        snapshot = null
        Logger.info("suggestion ($why): entered '${texts[at]}' of $texts")
        // Whether the pick left a trailing space is read from the editor on the next step.
        cycle = if (texts.size > 1) Cycle(texts, at) else null
    }

    private fun continueCycle(c: Cycle, connection: InputConnection, delta: Int): Boolean {
        val current = c.texts[c.index]
        val before = connection.getTextBeforeCursor(current.length + 2, 0)?.toString() ?: return false
        val trailing =
            when {
                before.endsWith("$current ") -> " "
                before.endsWith(current) -> ""
                else -> return false
            }
        c.index = (c.index + delta).mod(c.texts.size)
        val next = c.texts[c.index]
        connection.beginBatchEdit()
        try {
            connection.finishComposingText()
            connection.deleteSurroundingText(current.length + trailing.length, 0)
            connection.commitText(next + trailing, 1)
        } finally {
            connection.endBatchEdit()
        }
        Logger.info("suggestion (cycle): '$current' -> '$next'")
        return true
    }

    /** Gboard's engine object, carried across a hot reload because only Gboard's code creates it. */
    fun engineForReload(): Any? = engine

    fun restoreEngine(saved: Any?) {
        if (saved != null && engine == null) engine = saved
    }

    companion object {
        private val KEYBOARD_OVERRIDES =
            listOf(
                "com.google.android.apps.inputmethod.latin.keyboard.LatinPrimeKeyboard",
                "com.google.android.apps.inputmethod.latin.keyboard.PageablePrimeKeyboard",
                "com.google.android.apps.inputmethod.latin.keyboard.LatinDigitsKeyboard",
                "com.google.android.apps.inputmethod.latin.keyboard.LatinSymbolsKeyboard",
                "com.google.android.apps.inputmethod.latin.keyboard.AccessoryKeyboard",
            )

        /** The installed cycler, for the swipe actions. Null until the strip hook is in. */
        @Volatile
        var current: SuggestionCycler? = null
            private set

        /**
         * Installs the strip hook and builds a cycler, or returns null and says why. Everything is
         * read by shape: the candidate's text is the string field holding text across the list.
         */
        fun install(
            module: XposedModule,
            classLoader: ClassLoader,
            targets: Targets,
        ): SuggestionCycler? {
            val stripRef = targets.candidateStrip
            val selectRef = targets.selectCandidate
            if (stripRef == null || selectRef == null) {
                Logger.warn("swipe up: suggestion targets not resolved")
                return null
            }
            val strip = stripRef.resolve(classLoader)
            val select = selectRef.resolve(classLoader)
            val candidateType = strip.parameterTypes[1]
            val text =
                candidateType.declaredFields
                    .filter { !Modifier.isStatic(it.modifiers) && it.type == CharSequence::class.java }
                    .firstOrNull()
                    ?.apply { isAccessible = true }
                    ?: error("candidate type has no text field")
            val cycler = SuggestionCycler(select, text)
            // The base method and every keyboard that overrides it (letters, digits, symbols, ...).
            // The overrides have the same name and signature; each is found by name, so a class
            // missing from this Gboard build is just skipped.
            val targets = LinkedHashSet<Method>()
            targets += strip
            for (name in KEYBOARD_OVERRIDES) {
                try {
                    val method = classLoader.loadClass(name).getDeclaredMethod(strip.name, *strip.parameterTypes)
                    if (!Modifier.isAbstract(method.modifiers)) targets += method
                } catch (_: ClassNotFoundException) {
                } catch (_: NoSuchMethodException) {
                }
            }
            for (method in targets) {
                module
                    .hook(method)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val result = chain.proceed()
                        cycler.remember(chain.getArg(0) as? List<*>, chain.getArg(1))
                        result
                    }
            }
            // Capture the engine object the pick method must be called on.
            val capture: (Any?) -> Unit = { if (it != null && select.declaringClass.isInstance(it)) cycler.engine = it }
            for (constructor in select.declaringClass.declaredConstructors) {
                module
                    .hook(constructor)
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val result = chain.proceed()
                        capture(chain.thisObject)
                        result
                    }
            }
            module
                .hook(select)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    capture(chain.thisObject)
                    chain.proceed()
                }
            Logger.info("suggestions: hooked ${targets.size} candidate setters, pick ${select.name}")
            current = cycler
            return cycler
        }
    }
}
