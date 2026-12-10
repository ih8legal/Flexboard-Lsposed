package dev.jz6.flexboard.xposed.ui

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import dev.jz6.flexboard.xposed.Defaults
import dev.jz6.flexboard.xposed.FlexboardApp
import dev.jz6.flexboard.xposed.Keys
import dev.jz6.flexboard.xposed.MAX_WORDS_UNLIMITED
import dev.jz6.flexboard.xposed.SwipeAction

/**
 * The settings screen: one switch per feature, and a picker for what each swipe direction does.
 *
 * Built from plain views on purpose. The screen has a dozen controls and no navigation, so a UI
 * toolkit would be most of the module's size and none of its value. Every change is written to the
 * remote preferences straight away; the hooks read them on the next gesture, so most settings
 * need no restart. The two that are read when Gboard builds its keyboard say so.
 */
class MainActivity : Activity() {
    private val app get() = application as FlexboardApp
    private lateinit var content: LinearLayout
    private val refresh: () -> Unit = { runOnUiThread { render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Flexboard"
        content =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val pad = dp(16)
                setPadding(pad, pad, pad, pad)
            }
        setContentView(
            ScrollView(this).apply {
                isFillViewport = true
                addView(content, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            },
        )
        render()
    }

    override fun onStart() {
        super.onStart()
        app.addConnectionListener(refresh)
        render()
    }

    override fun onStop() {
        app.removeConnectionListener(refresh)
        super.onStop()
    }

    private fun render() {
        content.removeAllViews()
        val prefs = app.remotePreferences()

        heading("Flexboard", big = true)
        val status =
            if (prefs == null) {
                "Not connected to LSPosed. Enable this module for Gboard in LSPosed, then reopen " +
                    "this screen. Changes cannot be saved until it is connected."
            } else {
                "Connected to ${app.frameworkName ?: "LSPosed"}. Changes apply to Gboard live; " +
                    "force-stop Gboard to apply the two marked (restart)."
            }
        note(status)

        heading("Swipe")
        toggle(
            prefs,
            Keys.SWIPE,
            Defaults.SWIPE,
            "Swipe anywhere",
            "Run Gboard's word-scrub gesture from any key, not just backspace. Off leaves Gboard stock.",
        )
        actionPicker(prefs, Keys.SWIPE_LEFT, Defaults.SWIPE_LEFT, "Swipe left")
        actionPicker(prefs, Keys.SWIPE_RIGHT, Defaults.SWIPE_RIGHT, "Swipe right")
        slider(
            prefs,
            Keys.SWIPE_MAX_WORDS,
            Defaults.SWIPE_MAX_WORDS,
            1,
            MAX_WORDS_UNLIMITED,
            "Words per swipe",
        ) { if (it >= MAX_WORDS_UNLIMITED) "no limit" else it.toString() }
        slider(prefs, Keys.SWIPE_HOLD_MS, Defaults.SWIPE_HOLD_MS, 0, 400, "Hold delay (restart)") { "$it ms" }
        toggle(
            prefs,
            Keys.DISABLE_GLIDE,
            Defaults.DISABLE_GLIDE,
            "Turn off glide typing (restart)",
            "A leftward drag is also a glide, so the two conflict. Written to Gboard's own setting at start.",
        )

        heading("Haptics")
        toggle(
            prefs,
            Keys.HAPTICS,
            Defaults.HAPTICS,
            "Modern keypress haptics",
            "Android's haptic primitives instead of a plain buzz. Changes what the strength slider means, from milliseconds to intensity.",
        )
        toggle(
            prefs,
            Keys.VIBRATION_SLIDER,
            Defaults.VIBRATION_SLIDER,
            "Vibration slider everywhere",
            "Show Gboard's own strength slider on every device.",
        )

        heading("Gboard")
        toggle(
            prefs,
            Keys.SUGGESTED,
            Defaults.SUGGESTED,
            "Suggested settings (restart)",
            "Turns on flick keys, number long-press, suggestion strip, grammar check and smart replies, and turns off offensive-word blocking and word suggestions. Only settings you never touched are written.",
        )
        toggle(
            prefs,
            Keys.RAMBLER,
            Defaults.RAMBLER,
            "Enable Rambler",
            "Offers Google Rambler (agentic dictation) as a choice in Voice settings. It is not turned on for you.",
        )
    }

    private fun toggle(
        prefs: SharedPreferences?,
        key: String,
        default: Boolean,
        label: String,
        summary: String,
    ) {
        val row =
            Switch(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                isEnabled = prefs != null
                isChecked = prefs?.getBoolean(key, default) ?: default
                setOnCheckedChangeListener { _, checked -> prefs?.edit()?.putBoolean(key, checked)?.apply() }
            }
        content.addView(row, matchWrap(top = 12))
        note(summary)
    }

    private fun actionPicker(
        prefs: SharedPreferences?,
        key: String,
        default: SwipeAction,
        label: String,
    ) {
        val actions = SwipeAction.entries
        val current = SwipeAction.fromId(prefs?.getString(key, null), default)
        content.addView(
            TextView(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            },
            matchWrap(top = 12),
        )
        val summary = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }
        val spinner =
            Spinner(this).apply {
                adapter =
                    ArrayAdapter(
                        this@MainActivity,
                        android.R.layout.simple_spinner_dropdown_item,
                        actions.map { it.label },
                    )
                setSelection(actions.indexOf(current))
                isEnabled = prefs != null
                onItemSelectedListener =
                    object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                            val picked = actions[position]
                            summary.text = picked.summary
                            if (prefs != null && picked != SwipeAction.fromId(prefs.getString(key, null), default)) {
                                prefs.edit().putString(key, picked.id).apply()
                            }
                        }

                        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                    }
            }
        summary.text = current.summary
        content.addView(spinner, matchWrap())
        content.addView(summary, matchWrap())
    }

    private fun slider(
        prefs: SharedPreferences?,
        key: String,
        default: Int,
        min: Int,
        max: Int,
        label: String,
        format: (Int) -> String,
    ) {
        val value = (prefs?.getInt(key, default) ?: default).coerceIn(min, max)
        val title =
            TextView(this).apply {
                text = "$label: ${format(value)}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            }
        content.addView(title, matchWrap(top = 12))
        content.addView(
            SeekBar(this).apply {
                this.max = max - min
                progress = value - min
                isEnabled = prefs != null
                setOnSeekBarChangeListener(
                    object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                            title.text = "$label: ${format(progress + min)}"
                        }

                        override fun onStartTrackingTouch(bar: SeekBar?) = Unit

                        override fun onStopTrackingTouch(bar: SeekBar?) {
                            prefs?.edit()?.putInt(key, (bar?.progress ?: 0) + min)?.apply()
                        }
                    },
                )
            },
            matchWrap(),
        )
    }

    private fun heading(text: String, big: Boolean = false) {
        content.addView(
            TextView(this).apply {
                this.text = text
                setTypeface(typeface, Typeface.BOLD)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (big) 28f else 20f)
            },
            matchWrap(top = if (big) 0 else 28),
        )
    }

    private fun note(text: String) {
        content.addView(
            TextView(this).apply {
                this.text = text
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                alpha = 0.75f
            },
            matchWrap(top = 2),
        )
    }

    private fun matchWrap(top: Int = 0) =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(top) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
