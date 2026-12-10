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
 * Cycles through the suggestion strip's candidates, one per call.
 *
 * ## How
 *
 * The strip controller is handed every new candidate list; a hook on that setter keeps the latest
 * one and which candidate Gboard highlighted. The first call picks the candidate after the
 * highlighted one through Gboard's own pick method, which is exactly what tapping it does, so
 * Gboard's decoder and its learning see a real selection. Later calls within the same word step
 * on through the *same* list by replacing the text just inserted, using the input connection: by
 * then the strip shows predictions for the next word, so it can no longer be the source.
 *
 * ## What is guessed
 *
 * Which candidate is the autocorrect (taken to be the highlighted one), and that a pick leaves
 * the text followed by at most one space. Both were read from the code, not observed. When the
 * text before the cursor is not what a pick should have left, the cycle is dropped and the next
 * call starts again from the strip, so a wrong guess costs one swipe, not the user's text.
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

    private fun textOf(candidate: Any): String = text.get(candidate)?.toString().orEmpty()

    fun remember(list: List<*>?, highlighted: Any?) {
        val usable = list?.filterNotNull()?.filter { textOf(it).isNotBlank() }.orEmpty()
        if (usable.isNotEmpty()) snapshot = Snapshot(usable, highlighted)
    }

    /** One step. Runs on the main thread, inside the touch handler. */
    fun step(ime: Any, connection: InputConnection) {
        val active = cycle
        if (active != null && continueCycle(active, connection)) return
        cycle = null
        start(ime)
    }

    private fun start(ime: Any) {
        val shot = snapshot ?: return
        val all = shot.candidates
        val from = all.indexOfFirst { it === shot.highlighted }.let { if (it < 0) -1 else it }
        // Strip order, starting after the highlighted candidate and wrapping.
        val ordered = List(all.size) { all[(from + 1 + it).mod(all.size)] }
        val texts = ordered.map(::textOf)
        val first = ordered.first()
        select.invoke(ime, first, true)
        snapshot = null
        // Whether the pick left a trailing space is read from the editor on the next step.
        if (texts.size > 1) cycle = Cycle(texts, 0)
    }

    private fun continueCycle(c: Cycle, connection: InputConnection): Boolean {
        val current = c.texts[c.index]
        val before = connection.getTextBeforeCursor(current.length + 2, 0)?.toString() ?: return false
        val trailing =
            when {
                before.endsWith("$current ") -> " "
                before.endsWith(current) -> ""
                else -> return false
            }
        c.index = (c.index + 1) % c.texts.size
        val next = c.texts[c.index]
        connection.beginBatchEdit()
        try {
            connection.finishComposingText()
            connection.deleteSurroundingText(current.length + trailing.length, 0)
            connection.commitText(next + trailing, 1)
        } finally {
            connection.endBatchEdit()
        }
        return true
    }

    companion object {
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
            module
                .hook(strip)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    cycler.remember(chain.getArg(0) as? List<*>, chain.getArg(1))
                    result
                }
            return cycler
        }
    }
}
