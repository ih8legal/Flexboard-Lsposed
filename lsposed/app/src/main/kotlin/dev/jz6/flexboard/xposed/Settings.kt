package dev.jz6.flexboard.xposed

import android.content.SharedPreferences

/**
 * What a swipe does. The ids are what is stored, so they must never be renamed.
 *
 * Direction-aware actions read the swipe's direction: "Move cursor by word" moves left on a left
 * swipe and right on a right swipe.
 */
enum class SwipeAction(
    val id: String,
    val label: String,
    val summary: String,
) {
    DELETE_WORD(
        "delete_word",
        "Delete word",
        "Left: Gboard's own word delete, drag back to restore. Right: delete the next word.",
    ),
    RESTORE_DELETED(
        "restore",
        "Restore deleted words",
        "Put back the words the last delete swipe removed.",
    ),
    INSERT_SPACE(
        "insert_space",
        "Insert space",
        "Types a space. With the switch below on, swiping again enters the main suggestion, and keeps going.",
    ),
    SUGGEST(
        "suggest",
        "Insert suggestion",
        "Enters the suggestion strip's main suggestion. Swipe again for the next one.",
    ),
    CYCLE(
        "cycle",
        "Cycle suggestions forward",
        "Replaces the word just entered with the next suggestion from the strip, and wraps around.",
    ),
    CYCLE_BACK(
        "cycle_back",
        "Cycle suggestions backward",
        "Like cycling forward, but steps to the previous suggestion. Pairs with a forward gesture to step back.",
    ),
    DELETE_CHAR("delete_char", "Delete character", "Left: backspace. Right: forward delete."),
    MOVE_WORD("move_word", "Move cursor by word", "Moves in the direction of the swipe."),
    MOVE_CHAR("move_char", "Move cursor by character", "Moves in the direction of the swipe."),
    SELECT_WORD("select_word", "Select by word", "Extends the selection in the swipe direction."),
    SELECT_CHAR(
        "select_char",
        "Select by character",
        "Extends the selection in the swipe direction.",
    ),
    NONE("none", "Do nothing", "The swipe is ignored.");

    companion object {
        fun fromId(id: String?, fallback: SwipeAction): SwipeAction =
            entries.firstOrNull { it.id == id } ?: fallback
    }
}

/** Keys and defaults. The settings screen and the hooks both read these, so they cannot drift. */
object Keys {
    const val GROUP = "flexboard"

    const val SWIPE = "swipe_enabled"
    const val SWIPE_LEFT = "swipe_left_action"
    const val SWIPE_RIGHT = "swipe_right_action"
    const val SWIPE_MAX_WORDS = "swipe_max_words"
    const val SWIPE_HOLD_MS = "swipe_hold_ms"
    const val SWIPE_DISTANCE = "swipe_distance_pct"
    const val DELETE_PUNCT_FIRST = "swipe_delete_punct_first"
    const val DISABLE_GLIDE = "swipe_disable_glide"
    const val SWIPE_UP_ACTION = "swipe_up_action"
    const val SWIPE_DOWN_ACTION = "swipe_down_action"
    const val PERIOD_AFTER_SPACE = "swipe_period_after_space"

    /** The old on/off switch for swipe up. Read once, so a user who had it on keeps swipe up. */
    const val LEGACY_SWIPE_UP = "swipe_up_cycle"
    const val HAPTICS = "haptics_primitives"
    const val VIBRATION_SLIDER = "vibration_slider"
    const val SUGGESTED = "suggested_settings"
    const val RAMBLER = "rambler"
}

/** The top of the word-cap slider, meaning "no limit". */
const val MAX_WORDS_UNLIMITED = 10

object Defaults {
    const val SWIPE = true
    val SWIPE_LEFT = SwipeAction.DELETE_WORD
    val SWIPE_RIGHT = SwipeAction.RESTORE_DELETED
    const val SWIPE_MAX_WORDS = 1
    const val SWIPE_HOLD_MS = 0
    const val SWIPE_DISTANCE = 100
    const val DELETE_PUNCT_FIRST = false
    const val DISABLE_GLIDE = true

    /**
     * Off by default. A swipe up on a key is also Gboard's flick-up symbol, so claiming it is a
     * trade the user makes on purpose.
     */
    val SWIPE_UP = SwipeAction.NONE
    val SWIPE_DOWN = SwipeAction.NONE
    const val PERIOD_AFTER_SPACE = true
    const val HAPTICS = true
    const val VIBRATION_SLIDER = true
    const val SUGGESTED = true
    const val RAMBLER = true
}

/**
 * A live view over the preferences. In Gboard these are the framework's remote preferences, so a
 * change made in the settings app is visible on the next gesture without restarting the keyboard.
 */
class Settings(private val prefs: () -> SharedPreferences?) {
    private fun bool(key: String, default: Boolean): Boolean =
        try {
            prefs()?.getBoolean(key, default) ?: default
        } catch (_: Exception) {
            default
        }

    private fun int(key: String, default: Int): Int =
        try {
            prefs()?.getInt(key, default) ?: default
        } catch (_: Exception) {
            default
        }

    private fun str(key: String): String? =
        try {
            prefs()?.getString(key, null)
        } catch (_: Exception) {
            null
        }

    val swipe get() = bool(Keys.SWIPE, Defaults.SWIPE)
    val swipeLeft get() = SwipeAction.fromId(str(Keys.SWIPE_LEFT), Defaults.SWIPE_LEFT)
    val swipeRight get() = SwipeAction.fromId(str(Keys.SWIPE_RIGHT), Defaults.SWIPE_RIGHT)
    val maxWords get() = int(Keys.SWIPE_MAX_WORDS, Defaults.SWIPE_MAX_WORDS).coerceIn(1, MAX_WORDS_UNLIMITED)
    /** How far a swipe must travel, as a fraction of Gboard's own distance. Below 1 is more sensitive. */
    val swipeDistanceScale: Float get() = int(Keys.SWIPE_DISTANCE, Defaults.SWIPE_DISTANCE).coerceIn(40, 150) / 100f
    val deletePunctuationFirst get() = bool(Keys.DELETE_PUNCT_FIRST, Defaults.DELETE_PUNCT_FIRST)
    val holdMs get() = int(Keys.SWIPE_HOLD_MS, Defaults.SWIPE_HOLD_MS).coerceIn(0, 1000)
    val disableGlide get() = bool(Keys.DISABLE_GLIDE, Defaults.DISABLE_GLIDE)
    val swipeUp: SwipeAction
        get() {
            val stored = str(Keys.SWIPE_UP_ACTION)
            if (stored != null) return SwipeAction.fromId(stored, Defaults.SWIPE_UP)
            return if (bool(Keys.LEGACY_SWIPE_UP, false)) SwipeAction.CYCLE else Defaults.SWIPE_UP
        }
    val swipeDown get() = SwipeAction.fromId(str(Keys.SWIPE_DOWN_ACTION), Defaults.SWIPE_DOWN)
    val periodAfterSpace get() = bool(Keys.PERIOD_AFTER_SPACE, Defaults.PERIOD_AFTER_SPACE)

    /**
     * Whether swipe up and down step through punctuation after a swiped period. It needs a swipe
     * set to Insert space and the period switch, and turns on the vertical gestures by itself.
     */
    val punctuationCycle: Boolean
        get() =
            periodAfterSpace &&
                (swipeLeft == SwipeAction.INSERT_SPACE || swipeRight == SwipeAction.INSERT_SPACE)
    val haptics get() = bool(Keys.HAPTICS, Defaults.HAPTICS)
    val vibrationSlider get() = bool(Keys.VIBRATION_SLIDER, Defaults.VIBRATION_SLIDER)
    val suggested get() = bool(Keys.SUGGESTED, Defaults.SUGGESTED)
    val rambler get() = bool(Keys.RAMBLER, Defaults.RAMBLER)
}
