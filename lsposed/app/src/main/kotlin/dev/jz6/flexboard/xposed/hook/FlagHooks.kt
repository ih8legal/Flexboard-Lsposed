package dev.jz6.flexboard.xposed.hook

import dev.jz6.flexboard.xposed.Logger
import dev.jz6.flexboard.xposed.Settings
import dev.jz6.flexboard.xposed.discovery.Targets
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule

/**
 * Modern keypress haptics, Rambler, and the vibration slider.
 *
 * ## Why these are hooks on a factory and not edits to a literal
 *
 * Gboard declares each server-controlled flag as `name, default` handed to a small static factory
 * while a holder class initializes. The Morphe patches rewrote the default literal inside that
 * initializer. At runtime the same effect is one hook on the factory: when the flag's name goes by,
 * hand it a different default. That also removes the hardest part of the old patches, which was
 * proving that a constant shared between two flags could be changed without changing both.
 *
 * Each hook checks the default it expects to replace, as the patches did. A default that is no
 * longer the stock one means Gboard has changed what it ships, and overriding it would be a guess.
 */
object FlagHooks {
    private const val HAPTIC_FLAG = "vibration_effect_min_sdk"

    /** Ships as an API level no device will report, which is a disabled feature as a number. */
    private const val HAPTIC_STOCK = 1024L

    /** `VibrationEffect.Composition.addPrimitive` is API 30, so this is a floor, not a lowering. */
    private const val HAPTIC_ENABLED = 30L

    private const val AD_ACTIVATION_FLAG = "ad_activation_type"
    private const val AD_ACTIVATION_STOCK = 1L

    /** The activation mode the agentic-dictation gate compares against. */
    private const val AD_ACTIVATION_AGENTIC = 2L

    /**
     * Rambler's flags that ship off. Three more in the family already ship on, and forcing a flag
     * that is already on would only claim credit for nothing.
     */
    private val ramblerFlags =
        setOf(
            "enable_agentic_dictation",
            "enable_rambler_al_toolbar",
            "enable_rambler_toolbar_at_cursor_position",
        )

    fun install(
        module: XposedModule,
        classLoader: ClassLoader,
        targets: Targets,
        settings: Settings,
    ): List<String> {
        val installed = ArrayList<String>()

        targets.longFlagFactory?.let { ref ->
            val method = ref.resolve(classLoader)
            module
                .hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val name = chain.getArg(0) as? String
                    val default = chain.getArg(1) as? Long
                    val replacement: Long? =
                        when {
                            name == HAPTIC_FLAG && default == HAPTIC_STOCK && settings.haptics ->
                                HAPTIC_ENABLED
                            name == AD_ACTIVATION_FLAG && default == AD_ACTIVATION_STOCK && settings.rambler ->
                                AD_ACTIVATION_AGENTIC
                            else -> null
                        }
                    if (replacement == null) {
                        chain.proceed()
                    } else {
                        val arguments = chain.args.toTypedArray()
                        arguments[1] = replacement
                        chain.proceed(arguments)
                    }
                }
            installed += "flags-long"
        }

        targets.boolFlagFactory?.let { ref ->
            val method = ref.resolve(classLoader)
            module
                .hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val name = chain.getArg(0) as? String
                    val default = chain.getArg(1) as? Boolean
                    if (name != null && name in ramblerFlags && default == false && settings.rambler) {
                        val arguments = chain.args.toTypedArray()
                        arguments[1] = true
                        chain.proceed(arguments)
                    } else {
                        chain.proceed()
                    }
                }
            installed += "flags-bool"
        }

        return installed
    }

    /**
     * Forces Gboard's vibration mode selector to 1, "Gboard owns vibration", so its own strength
     * slider and toggle show on every device instead of deferring to the system haptics page.
     *
     * Only the selector is overridden. The check that the keypress toggle is on is a different
     * method and is left alone, so this never turns the vibrator on behind the user's back.
     */
    fun installVibrationSlider(
        module: XposedModule,
        classLoader: ClassLoader,
        targets: Targets,
        settings: Settings,
    ): Boolean {
        val ref = targets.vibrationMode ?: return false
        val method = ref.resolve(classLoader)
        module
            .hook(method)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                if (settings.vibrationSlider) {
                    MODE_GBOARD_OWNS_VIBRATION
                } else {
                    chain.proceed()
                }
            }
        Logger.debug { "vibration slider hook on ${ref.className}.${ref.methodName}" }
        return true
    }

    /** The mode selector returns 1 (Gboard owns it), 2 (the system does) or 3 (none). */
    private const val MODE_GBOARD_OWNS_VIBRATION = 1
}
