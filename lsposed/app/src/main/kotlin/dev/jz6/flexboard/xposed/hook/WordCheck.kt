package dev.jz6.flexboard.xposed.hook

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import dev.jz6.flexboard.xposed.Logger

/**
 * Asks the system spell checker whether a word is a real word. Gboard lists the word you typed
 * among its suggestions whether or not it is one, so the strip cannot answer this.
 *
 * The answer is true, false, or null when it cannot be had (no spell checker enabled, or no reply
 * within [TIMEOUT_MS]). The callback runs once, on the main thread.
 */
object WordCheck {
    private const val TIMEOUT_MS = 500L

    fun check(context: Context, word: String, onResult: (Boolean?) -> Unit) {
        val handler = Handler(Looper.getMainLooper())
        var done = false
        var session: SpellCheckerSession? = null

        fun finish(result: Boolean?) {
            if (done) return
            done = true
            runCatching { session?.close() }
            onResult(result)
        }
        try {
            val manager = context.getSystemService(TextServicesManager::class.java)
            val opened =
                manager?.newSpellCheckerSession(
                    null,
                    null,
                    object : SpellCheckerSession.SpellCheckerSessionListener {
                        override fun onGetSuggestions(results: Array<SuggestionsInfo>?) {
                            val attrs = results?.firstOrNull()?.suggestionsAttributes
                            finish(
                                attrs?.let {
                                    (it and SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY) != 0 &&
                                        (it and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO) == 0
                                },
                            )
                        }

                        override fun onGetSentenceSuggestions(
                            results: Array<android.view.textservice.SentenceSuggestionsInfo>?,
                        ) = Unit
                    },
                    true,
                )
            if (opened == null) {
                Logger.info("word check: no spell checker enabled")
                finish(null)
                return
            }
            session = opened
            handler.postDelayed({ finish(null) }, TIMEOUT_MS)
            @Suppress("DEPRECATION")
            opened.getSuggestions(TextInfo(word), 0)
        } catch (throwable: Throwable) {
            Logger.warn("word check failed", throwable)
            finish(null)
        }
    }
}
