package dev.jz6.flexboard.xposed.ui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.TextViewCompat
import com.google.android.material.R as M
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.appbar.MaterialToolbar
import dev.jz6.flexboard.xposed.Defaults
import dev.jz6.flexboard.xposed.FlexboardApp
import dev.jz6.flexboard.xposed.Keys
import dev.jz6.flexboard.xposed.MAX_WORDS_UNLIMITED
import dev.jz6.flexboard.xposed.SwipeAction
import io.github.libxposed.service.HookedTarget

/**
 * The settings screen, in Material 3: a top app bar, a status card, and one filled card per group.
 *
 * Built in code because the screen is a dozen controls with no navigation. Every change is written
 * to the remote preferences straight away; the hooks read them on the next gesture, so most
 * settings need no restart. The ones read when Gboard builds its keyboard say so.
 */
class MainActivity : AppCompatActivity() {
    private val app get() = application as FlexboardApp
    private lateinit var content: LinearLayout

    /** Built once, so what was typed in it survives the screen being redrawn. */
    private val testCard by lazy { buildTestCard() }
    private val refresh: () -> Unit = { runOnUiThread { render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val toolbar = MaterialToolbar(this).apply { title = getString(dev.jz6.flexboard.xposed.R.string.app_name) }
        content =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val side = dp(16)
                setPadding(side, dp(8), side, dp(24))
            }
        val scroll =
            ScrollView(this).apply {
                isFillViewport = true
                clipToPadding = false
                addView(content, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(MaterialColors.getColor(this, M.attr.colorSurface))
                addView(toolbar, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                // Edge to edge is forced at this target; keep the content clear of the bars.
                setOnApplyWindowInsetsListener { view, insets ->
                    val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    // The keyboard is shown here too, for the test field; keep content above it.
                    val keyboard = insets.getInsets(WindowInsets.Type.ime())
                    view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
                    WindowInsets.CONSUMED
                }
            }
        setContentView(root)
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

        statusCard(prefs != null)
        hotReloadCard(prefs != null)
        content.addView(testCard, cardParams(top = 16))

        section("Swipe") { card ->
            toggle(
                card, prefs, Keys.SWIPE, Defaults.SWIPE,
                "Swipe anywhere",
                "Run Gboard's word-scrub gesture from any key, not just backspace. Off leaves Gboard stock.",
            )
            val all = SwipeAction.entries
            // Up has no direction, so only the actions that make sense without one.
            val up =
                listOf(
                    SwipeAction.NONE, SwipeAction.CYCLE, SwipeAction.CYCLE_BACK, SwipeAction.SUGGEST,
                    SwipeAction.INSERT_SPACE,
                    SwipeAction.DELETE_WORD, SwipeAction.RESTORE_DELETED,
                )
            actionPicker(card, prefs, Keys.SWIPE_LEFT, Defaults.SWIPE_LEFT, "Swipe left", all)
            actionPicker(card, prefs, Keys.SWIPE_RIGHT, Defaults.SWIPE_RIGHT, "Swipe right", all)
            actionPicker(
                card, prefs, Keys.SWIPE_UP_ACTION, Defaults.SWIPE_UP,
                "Swipe up (restart; turns off flick keys)", up,
            )
            actionPicker(card, prefs, Keys.SWIPE_DOWN_ACTION, Defaults.SWIPE_DOWN, "Swipe down (restart)", up)
            val spaceUsed =
                prefs != null &&
                    listOf(
                        Keys.SWIPE_LEFT to Defaults.SWIPE_LEFT,
                        Keys.SWIPE_RIGHT to Defaults.SWIPE_RIGHT,
                        Keys.SWIPE_UP_ACTION to Defaults.SWIPE_UP,
                        Keys.SWIPE_DOWN_ACTION to Defaults.SWIPE_DOWN,
                    ).any { (key, default) ->
                        SwipeAction.fromId(prefs.getString(key, null), default) == SwipeAction.INSERT_SPACE
                    }
            toggle(
                card, prefs, Keys.PERIOD_AFTER_SPACE, Defaults.PERIOD_AFTER_SPACE,
                "Period and punctuation after a swiped space (restart)",
                "With a swipe set to Insert space: the first swipe types a space, the next turns it into a period. " +
                    "Then swipe down for the next mark (. , ? ! : ; ...) and swipe up for the previous one, on any " +
                    "key but the spacebar. Turns off Gboard's flick keys so swipe up can reach every key.",
                enabled = spaceUsed,
            )
            slider(
                card, prefs, Keys.SWIPE_MAX_WORDS, Defaults.SWIPE_MAX_WORDS, 1, MAX_WORDS_UNLIMITED,
                "Words per swipe",
            ) { if (it >= MAX_WORDS_UNLIMITED) "No limit" else it.toString() }
            slider(
                card, prefs, Keys.SWIPE_DISTANCE, Defaults.SWIPE_DISTANCE, 40, 150,
                "Swipe distance", step = 5,
            ) { if (it == 100) "Gboard\u2019s default" else "$it% of default" }
            toggle(
                card, prefs, Keys.DELETE_PUNCT_FIRST, Defaults.DELETE_PUNCT_FIRST,
                "Delete punctuation first",
                "When a swipe left would delete a word but a period, comma or other mark ends the text, that " +
                    "swipe removes only the mark. The next one takes the word.",
            )
            slider(card, prefs, Keys.SWIPE_HOLD_MS, Defaults.SWIPE_HOLD_MS, 0, 400, "Hold delay (restart)", step = 10) {
                "$it ms"
            }
            toggle(
                card, prefs, Keys.DISABLE_GLIDE, Defaults.DISABLE_GLIDE,
                "Turn off glide typing (restart)",
                "A leftward drag is also a glide, so the two conflict. Written to Gboard's own setting at start.",
            )
        }

        section("Haptics") { card ->
            toggle(
                card, prefs, Keys.HAPTICS, Defaults.HAPTICS,
                "Modern keypress haptics",
                "Android's haptic primitives instead of a plain buzz. Changes what the strength slider means, from milliseconds to intensity.",
            )
            toggle(
                card, prefs, Keys.VIBRATION_SLIDER, Defaults.VIBRATION_SLIDER,
                "Vibration slider everywhere",
                "Show Gboard's own strength slider on every device.",
            )
        }

        section("Gboard") { card ->
            toggle(
                card, prefs, Keys.SUGGESTED, Defaults.SUGGESTED,
                "Suggested settings (restart)",
                "Turns on flick keys, number long-press, suggestion strip, grammar check and smart replies, and turns off offensive-word blocking and word suggestions. Only settings you never touched are written.",
            )
            toggle(
                card, prefs, Keys.RAMBLER, Defaults.RAMBLER,
                "Enable Rambler",
                "Offers Google Rambler (agentic dictation) as a choice in Voice settings. It is not turned on for you.",
            )
        }
    }

    /** A text field to try the keyboard in without leaving the app. */
    private fun buildTestCard(): MaterialCardView {
        val card = MaterialCardView(this, null, M.attr.materialCardViewFilledStyle)
        val box = column(dp(16))
        box.addView(text("Try the keyboard", M.attr.textAppearanceTitleMedium, onSurface()))
        box.addView(
            text(
                "Type a few words here, then try your swipes. Needs Gboard as the active keyboard.",
                M.attr.textAppearanceBodyMedium, onSurfaceVariant(),
            ),
        )
        val layout =
            TextInputLayout(this, null, M.attr.textInputOutlinedStyle).apply {
                hint = "Type here"
                endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
            }
        val field =
            TextInputEditText(layout.context).apply {
                minLines = 4
                gravity = Gravity.TOP or Gravity.START
                inputType =
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
        // Same rule as the dropdown: a TextInputLayout needs LinearLayout params.
        layout.addView(
            field,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        box.addView(layout, rowParams(top = 12))
        card.addView(box)
        return card
    }

    private fun statusCard(connected: Boolean) {
        val card =
            MaterialCardView(this, null, M.attr.materialCardViewFilledStyle).apply {
                setCardBackgroundColor(
                    MaterialColors.getColor(
                        this, if (connected) M.attr.colorSecondaryContainer else M.attr.colorErrorContainer,
                    ),
                )
            }
        val onColor =
            MaterialColors.getColor(
                card, if (connected) M.attr.colorOnSecondaryContainer else M.attr.colorOnErrorContainer,
            )
        val box = column(dp(16))
        box.addView(
            text(
                if (connected) "Connected" else "Not connected",
                M.attr.textAppearanceTitleMedium, onColor,
            ),
        )
        box.addView(
            text(
                if (connected) {
                    "${app.frameworkName ?: "LSPosed"}. Changes apply to Gboard live. Settings marked (restart) are read at start: Hot reload below re-reads the hook ones, and Gboard\u2019s own (flick keys, glide typing, Suggested) need Gboard force-stopped."
                } else {
                    "Enable this module for Gboard in LSPosed, then reopen this screen. Changes cannot be saved until it is connected."
                },
                M.attr.textAppearanceBodyMedium, onColor,
            ),
        )
        card.addView(box)
        content.addView(card, cardParams(top = 8))
    }

    private fun hotReloadCard(connected: Boolean) {
        val card = MaterialCardView(this, null, M.attr.materialCardViewFilledStyle)
        val box = column(dp(16))
        box.addView(text("Hot reload", M.attr.textAppearanceTitleMedium, onSurface()))
        box.addView(
            text(
                "Loads this build into Gboard without restarting it. Hooks are swapped live. " +
                    "Settings Gboard reads only at start, such as flick keys, still need Gboard restarted.",
                M.attr.textAppearanceBodyMedium, onSurfaceVariant(),
            ),
        )
        val button =
            MaterialButton(this).apply {
                text = "Hot reload\u2026"
                isEnabled = connected
                setOnClickListener { showHotReloadSheet() }
            }
        box.addView(
            button,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(12) },
        )
        card.addView(box)
        content.addView(card, cardParams(top = 8))
    }

    /** The label of the app a process belongs to, or the process name when it has none. */
    private fun labelOf(processName: String): String =
        try {
            val info = packageManager.getApplicationInfo(processName.substringBefore(':'), 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            processName
        }

    private fun statusText(row: ReloadRow): String =
        when (row.status) {
            ReloadStatus.WAITING -> "Waiting"
            ReloadStatus.RELOADING -> "Reloading\u2026"
            ReloadStatus.SUCCEEDED -> "Reloaded"
            ReloadStatus.FAILED -> "Failed"
            ReloadStatus.UNSUPPORTED -> "Not supported by this process"
            ReloadStatus.IN_PROGRESS -> "Another reload is running"
            ReloadStatus.PROCESS_DIED -> "Process died"
            ReloadStatus.TIMED_OUT -> "Timed out"
        } + (row.message?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")

    /** Bottom sheet: pick the processes the framework loaded this module into, then reload them. */
    private fun showHotReloadSheet() {
        val service = app.xposedService() ?: return
        val dialog = BottomSheetDialog(this)
        val root = column(dp(24))
        dialog.setContentView(ScrollView(this).apply { addView(root) })
        var targets: List<HookedTarget>? = null
        val picked = HashSet<Int>()
        var reloader: HotReloader? = null
        lateinit var draw: () -> Unit

        fun load() {
            targets = null
            draw()
            Thread {
                val list =
                    try {
                        service.runningTargets.sortedBy { it.processName }
                    } catch (throwable: Throwable) {
                        emptyList()
                    }
                runOnUiThread {
                    targets = list
                    picked.clear()
                    // Out-of-date processes first, as the framework marks them; otherwise all.
                    picked += list.filter { it.state == HookedTarget.State.STALE }.ifEmpty { list }.map { it.pid }
                    draw()
                }
            }.start()
        }

        draw = {
            root.removeAllViews()
            root.addView(text("Hot reload", M.attr.textAppearanceHeadlineSmall, onSurface()))
            root.addView(
                text("Processes where the framework loaded this module", M.attr.textAppearanceBodyMedium, onSurfaceVariant()),
            )
            val run = reloader
            val list = targets
            val actions = LinearLayout(this).apply { gravity = Gravity.END }
            when {
                run != null -> {
                    run.rows.forEach { row ->
                        val line = column(dp(8))
                        line.addView(text(labelOf(row.target.processName), M.attr.textAppearanceTitleSmall, onSurface()))
                        line.addView(text(statusText(row), M.attr.textAppearanceBodySmall, onSurfaceVariant()))
                        root.addView(line)
                    }
                    actions.addView(
                        MaterialButton(this).apply {
                            text = if (run.done) "Done" else "Working\u2026"
                            isEnabled = run.done
                            setOnClickListener { dialog.dismiss() }
                        },
                    )
                }

                list == null -> {
                    root.addView(text("Looking for processes\u2026", M.attr.textAppearanceBodyMedium, onSurfaceVariant()))
                }

                list.isEmpty() -> {
                    root.addView(
                        text(
                            "The framework has not loaded this module into any process yet. " +
                                "Switch to Gboard once, then refresh.",
                            M.attr.textAppearanceBodyMedium, onSurfaceVariant(),
                        ),
                    )
                    actions.addView(
                        MaterialButton(this, null, M.attr.materialButtonOutlinedStyle).apply {
                            text = "Refresh"
                            setOnClickListener { load() }
                        },
                    )
                }

                else -> {
                    list.forEach { target ->
                        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
                        row.addView(
                            MaterialCheckBox(this).apply {
                                isChecked = target.pid in picked
                                setOnCheckedChangeListener { _, on ->
                                    if (on) picked += target.pid else picked -= target.pid
                                    draw()
                                }
                            },
                        )
                        val labels = column(dp(4))
                        labels.addView(text(labelOf(target.processName), M.attr.textAppearanceTitleSmall, onSurface()))
                        labels.addView(
                            text(
                                "${target.processName}\npid=${target.pid} uid=${target.uid} ${target.state.name.lowercase()}",
                                M.attr.textAppearanceBodySmall, onSurfaceVariant(),
                            ).apply { typeface = Typeface.MONOSPACE },
                        )
                        row.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        row.setOnClickListener { picked.toggle(target.pid); draw() }
                        root.addView(row)
                    }
                    actions.addView(
                        MaterialButton(this, null, M.attr.materialButtonOutlinedStyle).apply {
                            text = "Cancel"
                            setOnClickListener { dialog.dismiss() }
                        },
                    )
                    actions.addView(
                        MaterialButton(this).apply {
                            text = "Hot reload ${picked.size}"
                            isEnabled = picked.isNotEmpty()
                            setOnClickListener {
                                val chosen = list.filter { it.pid in picked }
                                reloader = HotReloader(service, chosen) { draw() }.also { it.start() }
                            }
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                            .apply { marginStart = dp(8) },
                    )
                }
            }
            root.addView(
                actions,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(16) },
            )
        }
        dialog.show()
        load()
    }

    private fun MutableSet<Int>.toggle(value: Int) = if (!add(value)) remove(value) else false

    private fun section(title: String, body: (LinearLayout) -> Unit) {
        content.addView(
            text(title, M.attr.textAppearanceTitleSmall, MaterialColors.getColor(content, M.attr.colorPrimary)).apply {
                setPadding(dp(8), 0, 0, 0)
            },
            cardParams(top = 24),
        )
        val card = MaterialCardView(this, null, M.attr.materialCardViewFilledStyle)
        val box = column(dp(16))
        body(box)
        card.addView(box)
        content.addView(card, cardParams(top = 8))
    }

    private fun toggle(
        parent: LinearLayout,
        prefs: SharedPreferences?,
        key: String,
        default: Boolean,
        label: String,
        summary: String,
        enabled: Boolean = true,
    ) {
        val row =
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
            }
        val texts = column(0)
        texts.addView(text(label, M.attr.textAppearanceBodyLarge, onSurface()))
        texts.addView(text(summary, M.attr.textAppearanceBodyMedium, onSurfaceVariant()))
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val switch =
            MaterialSwitch(this).apply {
                isEnabled = prefs != null && enabled
                isChecked = prefs?.getBoolean(key, default) ?: default
                setOnCheckedChangeListener { _, checked -> prefs?.edit()?.putBoolean(key, checked)?.apply() }
            }
        row.addView(
            switch,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = dp(16) },
        )
        if (!(prefs != null && enabled)) texts.alpha = 0.5f
        row.setOnClickListener { if (switch.isEnabled) switch.toggle() }
        parent.addView(row, rowParams())
    }

    private fun actionPicker(
        parent: LinearLayout,
        prefs: SharedPreferences?,
        key: String,
        default: SwipeAction,
        label: String,
        actions: List<SwipeAction>,
    ) {
        val current = SwipeAction.fromId(prefs?.getString(key, null), default)
        val layout =
            TextInputLayout(this, null, M.attr.textInputFilledExposedDropdownMenuStyle).apply {
                hint = label
                isEnabled = prefs != null
                helperText = current.summary
            }
        val field =
            MaterialAutoCompleteTextView(layout.context).apply {
                inputType = 0
                setAdapter(
                    android.widget.ArrayAdapter(
                        layout.context,
                        android.R.layout.simple_list_item_1,
                        actions.map { it.label },
                    ),
                )
                setText(current.label, false)
                setOnItemClickListener { _, _, position, _ ->
                    val picked = actions[position]
                    layout.helperText = picked.summary
                    prefs?.edit()?.putString(key, picked.id)?.apply()
                    // The autocorrect switch below depends on what is picked.
                    post { render() }
                }
            }
        // TextInputLayout is a LinearLayout and hands these params to its input frame, so they must be
        // LinearLayout params; plain ViewGroup params crash its measure pass.
        layout.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        parent.addView(layout, rowParams(top = 8))
    }

    private fun slider(
        parent: LinearLayout,
        prefs: SharedPreferences?,
        key: String,
        default: Int,
        min: Int,
        max: Int,
        label: String,
        step: Int = 1,
        format: (Int) -> String,
    ) {
        val value = (prefs?.getInt(key, default) ?: default).coerceIn(min, max)
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val valueText = text(format(value), M.attr.textAppearanceLabelLarge, onSurfaceVariant())
        header.addView(
            text(label, M.attr.textAppearanceBodyLarge, onSurface()),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        header.addView(valueText)
        parent.addView(header, rowParams(top = 12))
        parent.addView(
            Slider(this).apply {
                valueFrom = min.toFloat()
                valueTo = max.toFloat()
                stepSize = step.toFloat()
                this.value = value.toFloat()
                isEnabled = prefs != null
                addOnChangeListener { _, v, _ -> valueText.text = format(v.toInt()) }
                addOnSliderTouchListener(
                    object : Slider.OnSliderTouchListener {
                        override fun onStartTrackingTouch(slider: Slider) = Unit

                        override fun onStopTrackingTouch(slider: Slider) {
                            prefs?.edit()?.putInt(key, slider.value.toInt())?.apply()
                        }
                    },
                )
            },
            rowParams(),
        )
    }

    private fun text(value: String, appearanceAttr: Int, color: Int) =
        TextView(this).apply {
            text = value
            val resolved = android.util.TypedValue()
            if (context.theme.resolveAttribute(appearanceAttr, resolved, true)) {
                TextViewCompat.setTextAppearance(this, resolved.resourceId)
            }
            setTextColor(color)
        }

    private fun onSurface() = MaterialColors.getColor(content, M.attr.colorOnSurface)

    private fun onSurfaceVariant() = MaterialColors.getColor(content, M.attr.colorOnSurfaceVariant)

    private fun column(padding: Int) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
        }

    private fun cardParams(top: Int) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(top) }

    private fun rowParams(top: Int = 4) = cardParams(top)

    private fun Context.dpOf(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun dp(value: Int) = dpOf(value)
}
