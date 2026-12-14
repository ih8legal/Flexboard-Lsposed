package dev.jz6.flexboard.xposed.hook

import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import dev.jz6.flexboard.xposed.Logger
import dev.jz6.flexboard.xposed.SwipeAction

/**
 * What a swipe does once it has been decided, done through the public `InputConnection` API.
 *
 * Nothing here touches Gboard's classes, which is deliberate: these actions are the part that has
 * to keep working whatever Gboard renames. Only *when* to run them depends on its internals.
 */
object ImeActions {
    /** Set when the keyboard service starts. Every action needs its current input connection. */
    @Volatile
    var ime: InputMethodService? = null

    private var lastDeleted: String? = null
    private var lastDeletedAt = 0L

    /** Words a swipe deleted stay restorable for this long, then are forgotten. */
    private const val RESTORE_WINDOW_MS = 120_000L

    /** How far past the cursor to look when deleting forward. Words longer than this are cut. */
    private const val LOOKAHEAD = 64

    /** Called with the text Gboard's own scrub delete just removed. */
    fun rememberDeleted(text: CharSequence?) {
        if (text.isNullOrEmpty()) return
        lastDeleted = text.toString()
        lastDeletedAt = SystemClock.uptimeMillis()
    }

    /**
     * Runs [action] once. [direction] is -1 for a left swipe and +1 for a right swipe, and is what
     * the direction-aware actions follow.
     */
    fun perform(action: SwipeAction, direction: Int) {
        val connection = ime?.currentInputConnection ?: return
        try {
            // These go through Gboard's own pick, which makes its own edits, so they run outside
            // a batch edit of ours.
            when {
                action == SwipeAction.SUGGEST -> return pick(connection, 0)
                action == SwipeAction.CYCLE -> return pick(connection, 1)
                action == SwipeAction.CYCLE_BACK -> return pick(connection, -1)
                // A second space swipe turns the space into a period and starts the punctuation chain.
                action == SwipeAction.INSERT_SPACE && periodAfterSpace() && spaceToPeriod(connection) -> return
            }
            connection.beginBatchEdit()
            try {
                run(connection, action, direction)
            } finally {
                connection.endBatchEdit()
            }
        } catch (throwable: Throwable) {
            Logger.warn("swipe action ${action.id} failed", throwable)
        }
    }

    /** Whether a second swiped space becomes a period. Set once the module starts. */
    @Volatile
    var periodAfterSpace: () -> Boolean = { false }

    /** The marks the swipes step through. The first is what the second space swipe inserts. */
    private val PUNCTUATION = listOf(".", ",", "?", "!", ":", ";", "...")

    /** Index into [PUNCTUATION] of the mark we last put before the cursor, or -1. */
    @Volatile
    private var punctuation = -1

    /** Whether the text before the cursor is still the mark and space we inserted last. */
    fun punctuationActive(): Boolean {
        val ic = ime?.currentInputConnection ?: return false
        return activePunctuation(ic) != null
    }

    private fun activePunctuation(ic: InputConnection): Int? {
        val index = punctuation
        if (index < 0) return null
        val tail = PUNCTUATION[index] + " "
        if (ic.getTextBeforeCursor(tail.length, 0)?.toString() == tail) return index
        punctuation = -1
        return null
    }

    /** Swaps the mark for the next ([delta] 1) or previous (-1) one. False when no chain is live. */
    fun cyclePunctuation(delta: Int): Boolean {
        val ic = ime?.currentInputConnection ?: return false
        val index = activePunctuation(ic) ?: return false
        val next = (index + delta).mod(PUNCTUATION.size)
        replaceTail(ic, PUNCTUATION[index].length + 1, PUNCTUATION[next] + " ")
        punctuation = next
        Logger.info("punctuation: '${PUNCTUATION[index]}' -> '${PUNCTUATION[next]}'")
        return true
    }

    private fun replaceTail(ic: InputConnection, remove: Int, with: String) {
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            ic.deleteSurroundingText(remove, 0)
            ic.commitText(with, 1)
        } finally {
            ic.endBatchEdit()
        }
    }

    /** Turns "word " into "word. ". False, and nothing changed, when it is not that shape. */
    private fun spaceToPeriod(ic: InputConnection): Boolean {
        val before = ic.getTextBeforeCursor(2, 0)?.toString().orEmpty()
        if (before.length < 2 || !before.last().isWhitespace()) return false
        if (!before[0].isLetterOrDigit() && before[0] != ')' && before[0] != '"') return false
        replaceTail(ic, 1, PUNCTUATION[0] + " ")
        punctuation = 0
        return true
    }

    private const val MARKS = ".,?!:;\u2026"

    /**
     * Removes the mark ending the text before the cursor, with any whitespace after it, and
     * nothing else. False, and nothing touched, when the text does not end that way.
     */
    fun deleteTrailingPunctuation(): Boolean {
        val ic = ime?.currentInputConnection ?: return false
        val before = ic.getTextBeforeCursor(16, 0)?.toString() ?: return false
        val trimmed = before.trimEnd()
        val marks = trimmed.takeLastWhile { it in MARKS }
        if (marks.isEmpty()) return false
        val remove = marks.length + (before.length - trimmed.length)
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            ic.deleteSurroundingText(remove, 0)
        } finally {
            ic.endBatchEdit()
        }
        punctuation = -1
        Logger.info("swipe delete: removed '${before.takeLast(remove)}' only")
        return true
    }

    private fun endsWithWhitespace(ic: InputConnection): Boolean =
        ic.getTextBeforeCursor(1, 0)?.lastOrNull()?.isWhitespace() == true

    /** [step] is 0 for the main suggestion, 1 to cycle forward, -1 to cycle backward. */
    private fun pick(ic: InputConnection, step: Int) {
        val cycler = SuggestionCycler.current
        val service = ime
        if (cycler == null || service == null) {
            Logger.warn("suggestion action unavailable: cycler=${cycler != null} ime=${service != null}")
            return
        }
        if (step == 0) cycler.pickMain(service, ic) else cycler.step(service, ic, step)
    }

    private fun run(ic: InputConnection, action: SwipeAction, direction: Int) {
        when (action) {
            SwipeAction.NONE, SwipeAction.SUGGEST, SwipeAction.CYCLE, SwipeAction.CYCLE_BACK -> Unit
            SwipeAction.RESTORE_DELETED -> restore(ic)
            SwipeAction.INSERT_SPACE -> insertRawSpace(ic)
            SwipeAction.DELETE_CHAR ->
                key(ic, if (direction < 0) KeyEvent.KEYCODE_DEL else KeyEvent.KEYCODE_FORWARD_DEL, 0)
            // Gboard's own engine does the left one; this is the fallback and the right-hand side.
            SwipeAction.DELETE_WORD ->
                if (direction < 0) deleteWordBefore(ic) else deleteWordAfter(ic)
            SwipeAction.MOVE_CHAR -> key(ic, arrow(direction), 0)
            SwipeAction.MOVE_WORD -> key(ic, arrow(direction), CTRL)
            SwipeAction.SELECT_CHAR -> key(ic, arrow(direction), SHIFT)
            SwipeAction.SELECT_WORD -> key(ic, arrow(direction), SHIFT or CTRL)
        }
    }

    /**
     * A space typed straight into the editor, with no autocorrect.
     *
     * The composing word is finished first, as typed. Committing text while a word is still being
     * composed would replace the word with the space.
     */
    fun insertRawSpace(ic: InputConnection) {
        ic.finishComposingText()
        ic.commitText(" ", 1)
    }

    private fun restore(ic: InputConnection) {
        val text = lastDeleted ?: return
        if (SystemClock.uptimeMillis() - lastDeletedAt > RESTORE_WINDOW_MS) {
            lastDeleted = null
            return
        }
        lastDeleted = null
        ic.commitText(text, 1)
    }

    private fun deleteWordAfter(ic: InputConnection) {
        val after = ic.getTextAfterCursor(LOOKAHEAD, 0)?.toString() ?: return
        var end = 0
        while (end < after.length && after[end].isWhitespace()) end++
        while (end < after.length && !after[end].isWhitespace()) end++
        if (end > 0) ic.deleteSurroundingText(0, end)
    }

    private fun deleteWordBefore(ic: InputConnection) {
        val before = ic.getTextBeforeCursor(LOOKAHEAD, 0)?.toString() ?: return
        var start = before.length
        while (start > 0 && before[start - 1].isWhitespace()) start--
        while (start > 0 && !before[start - 1].isWhitespace()) start--
        val count = before.length - start
        if (count > 0) ic.deleteSurroundingText(count, 0)
    }

    private fun arrow(direction: Int) =
        if (direction < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT

    private const val CTRL = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
    private const val SHIFT = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON

    private fun key(ic: InputConnection, code: Int, meta: Int) {
        val now = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta))
    }
}
