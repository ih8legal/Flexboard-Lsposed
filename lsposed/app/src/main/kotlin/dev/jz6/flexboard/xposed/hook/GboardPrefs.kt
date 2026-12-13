package dev.jz6.flexboard.xposed.hook

import android.content.Context
import android.content.SharedPreferences
import dev.jz6.flexboard.xposed.Logger
import dev.jz6.flexboard.xposed.Settings
import dev.jz6.flexboard.xposed.SwipeAction

/**
 * Writes Gboard's own settings before the keyboard reads them.
 *
 * A Gboard preference key is just the string stored under a string resource, and the file
 * underneath is an ordinary `SharedPreferences`, so none of this needs Gboard's obfuscated store.
 * The keys below are those string values, read straight out of the stock `resources.arsc` of
 * 18.0.3; the resource *names* are obfuscated, which is why nothing here goes through an id.
 *
 * Gboard keeps these in device-protected storage so the keyboard works before first unlock, so the
 * file is opened the way Gboard opens it. See [open].
 */
object GboardPrefs {
    /** `enable_scrub_delete`: the layout attaches the scrub handler only while this is true. */
    private const val SCRUB_DELETE = "enable_scrub_delete"

    /** `enable_gesture_input` is glide typing. A leftward drag is also a glide, so they conflict. */
    private const val GLIDE_TYPING = "enable_gesture_input"

    /** `pref_enable_flick_symbols`: swipe up or down on a key types its secondary symbol. */
    private const val FLICK_SYMBOLS = "pref_enable_flick_symbols"

    private val suggested: List<Pair<String, Boolean>> =
        listOf(
            "pref_enable_flick_symbols" to true,
            "enable_secondary_digits" to true,
            "block_offensive_words" to false,
            "show_suggestions" to false,
            "show_suggestion_strip" to true,
            "pref_key_enable_grammar_checker" to true,
            "enable_smart_reply" to true,
        )

    /**
     * Applies whatever the settings ask for. Runs once at Application start, before the first
     * keyboard is built, and never throws: a preference not written is one the user can still set
     * by hand, and this runs where a crash would take the keyboard down with nothing left to type
     * a bug report with.
     */
    fun apply(context: Context, settings: Settings) {
        try {
            val prefs = open(context)
            val editor = prefs.edit()
            var wrote = false

            if (settings.swipe) {
                // The widened swipe needs the handler attached. Forced on every start, because a
                // consumer caches the value and only refreshes it when the keyboard is shown.
                editor.putBoolean(SCRUB_DELETE, true)
                wrote = true
                if (settings.disableGlide) {
                    editor.putBoolean(GLIDE_TYPING, false)
                }
            }

            if (settings.suggested) {
                // Defaults, not forces: only a key the user never set is written, so turning one
                // off in Gboard's own settings sticks.
                for ((key, value) in suggested) {
                    if (!prefs.contains(key)) {
                        editor.putBoolean(key, value)
                        wrote = true
                    }
                }
            }

            if (settings.swipeUp != SwipeAction.NONE || settings.punctuationCycle) {
                // A swipe up on a key is also Gboard's flick-up symbol. With flick keys on, Gboard
                // takes the gesture first, so swipe up would only ever reach keys without one.
                editor.putBoolean(FLICK_SYMBOLS, false)
                wrote = true
            }

            if (wrote) editor.apply()
        } catch (throwable: Throwable) {
            Logger.warn("could not write Gboard preferences", throwable)
        }
    }

    /**
     * Gboard's default preference file. Its store does this first: take the application context,
     * move it to device-protected storage if it is not there, then
     * `getDefaultSharedPreferences`. That is `<package>_preferences` under `/data/user_de`, a
     * different file from the one an ordinary context opens.
     */
    private fun open(context: Context): SharedPreferences {
        val application = context.applicationContext ?: context
        val storage =
            if (application.isDeviceProtectedStorage) {
                application
            } else {
                application.createDeviceProtectedStorageContext()
            }
        return storage.getSharedPreferences(storage.packageName + "_preferences", Context.MODE_PRIVATE)
    }
}
