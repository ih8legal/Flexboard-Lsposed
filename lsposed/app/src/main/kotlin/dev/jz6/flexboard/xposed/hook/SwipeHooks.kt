package dev.jz6.flexboard.xposed.hook

import android.content.res.Resources
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.view.MotionEvent
import android.view.View
import dev.jz6.flexboard.xposed.Logger
import dev.jz6.flexboard.xposed.MAX_WORDS_UNLIMITED
import dev.jz6.flexboard.xposed.Settings
import dev.jz6.flexboard.xposed.SwipeAction
import dev.jz6.flexboard.xposed.discovery.Targets
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * Swipe left and right anywhere on the keyboard, with a choice of what each does.
 *
 * ## What Gboard already has
 *
 * Gboard ships a word-scrub engine, `ScrubMotionEventHandler`: swipe on the backspace key and it
 * deletes words, drag back and it restores them. Everything about it — thresholds, direction, the
 * progressive count — is key-agnostic once a gesture has started. The only thing tying it to
 * backspace is one comparison in its entry point, `g(MotionEvent)`, between the key under the
 * finger and the key the handler was configured for. The Morphe patches removed that comparison
 * by rewriting the method. This does it without touching the method:
 *
 *  1. For the length of one `ACTION_DOWN` inside the delete handler's `g`, the key-data accessor
 *     (`ActionDef.b()`) answers with a stand-in carrying the backspace keycode. The comparison then
 *     passes for whichever key was touched. The real answer is read first, so a gesture that
 *     really did start on backspace is remembered as one.
 *  2. After `g` returns, the tracking rectangle is stretched to the whole keyboard so the gesture
 *     is not cancelled by drifting off the row it started on.
 *  3. The engine reports progress by handing a signed word count to its event sender,
 *     `q(KeyData, long)`. Left is negative, right positive. That call is the seam: a count Gboard
 *     should act on goes through (capped), and one the user mapped to something else is run
 *     through [ImeActions] and forwarded as zero, so Gboard's own state machine still sees a
 *     complete, finished scrub and never gets stuck waiting for one.
 *
 * ## What is found by reflection and why that is safe
 *
 * Only the engine's entry point and the deleted-text getter need DexKit. Everything else is read
 * off classes whose names Gboard cannot rename (they are attached by name from layout XML) and
 * then picked out by *shape*: the one private `(X, long)` method, the one field of a given type,
 * the one constructor taking four arguments. Anything that does not match raises and leaves the
 * whole swipe group uninstalled, which is the same keyboard Gboard ships.
 */
object SwipeHooks {
    private const val ENGINE =
        "com.google.android.libraries.inputmethod.motioneventhandler.scrubmove.ScrubMotionEventHandler"
    private const val DELETE_HANDLER =
        "com.google.android.libraries.inputmethod.motioneventhandler.scrubmove.ScrubDeleteMotionEventHandler"
    private const val ACTION_DEF = "com.google.android.libraries.inputmethod.metadata.ActionDef"
    private const val SOFT_KEYBOARD_VIEW =
        "com.google.android.libraries.inputmethod.widgets.SoftKeyboardView"

    /** `KeyEvent.KEYCODE_DEL`, which is also what the delete handler is configured to start on. */
    private const val KEYCODE_DEL = 67

    /** `KeyEvent.KEYCODE_SPACE`. The spacebar is reserved for Gboard's own cursor drag. */
    private const val KEYCODE_SPACE = 62

    private const val PUNCT_UNKNOWN = 0
    private const val PUNCT_HANDLED = 1
    private const val PUNCT_NOT_NEEDED = 2

    /** How far past the keyboard's edges a swipe may drift before it counts as leaving. */
    private const val SLACK_DP = 48

    /** Marker values used once to learn which field of the key-data class holds which argument. */
    private const val PROBE_CODE = 0x5A5A
    private const val PROBE_LAST = 0x3C3C

    fun install(
        module: XposedModule,
        classLoader: ClassLoader,
        targets: Targets,
        settings: Settings,
    ): List<String> {
        val scrubHandle = targets.scrubHandle ?: error("scrub engine entry point not resolved")
        val shape = Shape.read(classLoader, scrubHandle.resolve(classLoader))
        val state = GestureState()
        val installed = ArrayList<String>()
        val cycler =
            try {
                SuggestionCycler.install(module, classLoader, targets)
            } catch (throwable: Throwable) {
                Logger.warn("swipe up unavailable", throwable)
                null
            }
        if (cycler != null) installed += "suggestions"
        ImeActions.periodAfterSpace = { settings.periodAfterSpace }
        Logger.info(
            "swipe up: takeover route ${if (shape.route != null) "found" else "MISSING"}, " +
                "suggestions ${if (cycler != null) "ready" else "UNAVAILABLE"}",
        )

        // The keyboard service. Every non-Gboard action goes through its input connection.
        val onCreate = InputMethodService::class.java.getDeclaredMethod("onCreate")
        module
            .hook(onCreate)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                (chain.thisObject as? InputMethodService)?.let { ImeActions.ime = it }
                result
            }
        installed += "ime"

        // Hold delay. The engine's four-argument constructor takes it as a plain `long`, so it is
        // replaced for the delete handler only; the spacebar cursor drag and the inline suggestion
        // scrub keep Gboard's own values.
        module
            .hook(shape.engineConstructor)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                if (settings.swipe && shape.deleteHandler.isInstance(chain.thisObject)) {
                    val arguments = chain.args.toTypedArray()
                    arguments[3] = settings.holdMs.toLong()
                    chain.proceed(arguments)
                } else {
                    chain.proceed()
                }
            }
        installed += "hold-delay"

        // Sensitivity. The engine compares every movement against one distance; scaling it down
        // makes a shorter swipe count, so fewer swipes end as a key press. Only the delete
        // handler is scaled: the spacebar drag keeps Gboard's own feel.
        shape.distance?.let { method ->
            module
                .hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    if (result is Float && shape.deleteHandler.isInstance(chain.thisObject)) {
                        result * settings.swipeDistanceScale
                    } else {
                        result
                    }
                }
            installed += "sensitivity"
        }

        // The gate. See the class comment, step 1.
        module
            .hook(shape.keyDataAccessor)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val real = chain.proceed()
                if (state.inGate.get() == true) {
                    // One use per gesture start. Anything else asking while the flag is up is not
                    // the comparison being widened.
                    state.inGate.set(false)
                    val realCode = real?.let { shape.keyData.code(it) } ?: -1
                    state.startKeyCode = realCode
                    state.startedOnBackspace = realCode == KEYCODE_DEL
                    // The spacebar keeps Gboard's cursor drag, so it is never widened.
                    if (settings.swipe && realCode != KEYCODE_SPACE) {
                        shape.keyData.create(KEYCODE_DEL, null, null, 0)
                    } else {
                        real
                    }
                } else {
                    real
                }
            }
        installed += "gate"

        // The entry point: open the gate for a touch-down, then stretch the tracking rectangle.
        module
            .hook(shape.handle)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val self = chain.thisObject
                val event = chain.getArg(0) as? MotionEvent
                val upAction = settings.swipeUp
                val downAction = settings.swipeDown
                val vertical = upAction != SwipeAction.NONE || downAction != SwipeAction.NONE || settings.punctuationCycle
                val isDelete = event != null && shape.deleteHandler.isInstance(self)
                if (isDelete && event!!.actionMasked == MotionEvent.ACTION_DOWN) {
                    state.reset()
                    // Whether this touch can step through punctuation, read once so moves stay cheap.
                    state.chain = settings.punctuationCycle && ImeActions.punctuationActive()
                    state.up.scale = settings.swipeDistanceScale
                    state.down.scale = settings.swipeDistanceScale
                }
                if (vertical && shape.route != null && isDelete &&
                    // Backspace belongs to the scrub and the spacebar to the cursor drag.
                    !(
                        (state.startedOnBackspace || state.startKeyCode == KEYCODE_SPACE) &&
                            event!!.actionMasked != MotionEvent.ACTION_DOWN
                    )
                ) {
                    val ended =
                        event!!.actionMasked == MotionEvent.ACTION_UP ||
                            event.actionMasked == MotionEvent.ACTION_CANCEL
                    if (state.verticalClaimed && !ended) return@intercept null
                    val up = if (upAction != SwipeAction.NONE || state.chain) state.up.decide(event) else SwipeUpDetector.PASS
                    val down = if (downAction != SwipeAction.NONE || state.chain) state.down.decide(event) else SwipeUpDetector.PASS
                    val claimed =
                        when {
                            up == SwipeUpDetector.CLAIM -> "up" to upAction
                            down == SwipeUpDetector.CLAIM -> "down" to downAction
                            else -> null
                        }
                    if (claimed != null) {
                        // The same takeover the scrub makes for its own swipes: the key
                        // pipeline drops the finger, so the letter is not typed.
                        state.verticalClaimed = true
                        shape.takeOver(self!!)
                        Logger.info("swipe ${claimed.first}: claimed, running ${claimed.second.id}")
                        // Right after a swiped period, down and up step through punctuation instead.
                        val delta = if (claimed.first == "down") 1 else -1
                        if (!(state.chain && ImeActions.cyclePunctuation(delta))) {
                            ImeActions.perform(claimed.second, -1)
                        }
                        return@intercept null
                    }
                    if (up == SwipeUpDetector.SWALLOW || down == SwipeUpDetector.SWALLOW) return@intercept null
                    if (ended) state.verticalClaimed = false
                }
                // The gate also runs for swipe up, which needs to know which key the touch began on.
                val widen =
                    (settings.swipe || vertical) &&
                        event != null &&
                        event.actionMasked == MotionEvent.ACTION_DOWN &&
                        shape.deleteHandler.isInstance(self)
                if (!widen) {
                    chain.proceed()
                } else {
                    state.reset()
                    state.inGate.set(true)
                    val result =
                        try {
                            chain.proceed()
                        } finally {
                            state.inGate.set(false)
                        }
                    if (settings.swipe) shape.stretchTracking(self!!)
                    result
                }
            }
        installed += "handle"

        // The seam. See the class comment, step 3.
        module
            .hook(shape.sendEvent)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val self = chain.thisObject
                val event = chain.getArg(0)
                if (!settings.swipe || event == null || !shape.deleteHandler.isInstance(self)) {
                    return@intercept chain.proceed()
                }
                val count = shape.keyData.payload(event) as? Int ?: return@intercept chain.proceed()
                val forwarded = route(count, settings, state)
                if (forwarded == count) {
                    chain.proceed()
                } else {
                    val arguments = chain.args.toTypedArray()
                    arguments[0] = shape.keyData.withPayload(event, forwarded)
                    chain.proceed(arguments)
                }
            }
        installed += "dispatch"

        // What a scrub delete removed, so it can be put back by a later swipe.
        targets.takeDeletedText?.let { ref ->
            module
                .hook(ref.resolve(classLoader))
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    ImeActions.rememberDeleted(result as? CharSequence)
                    result
                }
            installed += "restore"
        }

        Logger.debug { "swipe hooks: $installed" }
        return installed
    }

    /**
     * Decides what Gboard is told for one progress event.
     *
     * [count] is the engine's running total for the gesture: negative for a left swipe, positive
     * for a right one. Returns the count to forward, which is [count] unless the action mapped to
     * that direction is one Gboard's engine does not perform itself.
     */
    private fun route(count: Int, settings: Settings, state: GestureState): Int {
        val cap = settings.maxWords
        val limit = if (cap >= MAX_WORDS_UNLIMITED) Int.MAX_VALUE else cap

        if (count < 0) {
            // A swipe that began on the delete key is the stock gesture, whatever is mapped.
            val action = if (state.startedOnBackspace) SwipeAction.DELETE_WORD else settings.swipeLeft
            if (action == SwipeAction.DELETE_WORD && settings.deletePunctuationFirst) {
                // Decided once, on the first progress of the gesture: if a mark ends the text, this
                // whole swipe removes only the mark, and the next swipe takes the word.
                if (state.punctuationFirst == PUNCT_UNKNOWN) {
                    state.punctuationFirst =
                        if (ImeActions.deleteTrailingPunctuation()) PUNCT_HANDLED else PUNCT_NOT_NEEDED
                }
                if (state.punctuationFirst == PUNCT_HANDLED) return 0
            }
            if (action == SwipeAction.DELETE_WORD) {
                return if (state.startedOnBackspace || -count <= limit) count else -limit
            }
            state.runSteps(action, -1, minOf(-count, limit))
            return 0
        }

        if (count > 0) {
            // Gboard clamps a rightward count to zero and does nothing with it, so it is never
            // forwarded; the mapped action runs here instead.
            state.runSteps(settings.swipeRight, +1, minOf(count, limit))
            return 0
        }
        return count
    }

    /**
     * Decides, per motion event, whether a swipe up has happened.
     *
     * The measure is the one the stock undo-autocorrect patch settled on from device testing: the
     * finger must rise 24dp from the lowest point it has reached, and at least twice as far as it
     * has moved sideways. One pointer is tracked; a second finger cancels the attempt.
     */
    private class SwipeUpDetector(private val upward: Boolean = true) {
        /** Multiplies the distance the finger must rise. Set at each touch-down. */
        @Volatile
        var scale = 1f

        private var tracking = false
        private var claimed = false
        private var lowestY = 0f
        private var xAtLowest = 0f

        fun decide(event: MotionEvent): Int {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    tracking = true
                    claimed = false
                    lowestY = event.y
                    xAtLowest = event.x
                    return PASS
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    tracking = false
                    return if (claimed) SWALLOW else PASS
                }
                MotionEvent.ACTION_MOVE -> {
                    if (claimed) return SWALLOW
                    if (!tracking) return PASS
                    val flick = FLICK_DP * scale * Resources.getSystem().displayMetrics.density
                    for (h in 0 until event.historySize) {
                        if (qualifies(event.getHistoricalX(h), event.getHistoricalY(h), flick)) return hit()
                    }
                    return if (qualifies(event.x, event.y, flick)) hit() else PASS
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // Let the scrub engine see the end so its own state resets.
                    tracking = false
                    claimed = false
                    return PASS
                }
                else -> return if (claimed) SWALLOW else PASS
            }
        }

        private fun hit(): Int {
            claimed = true
            tracking = false
            return CLAIM
        }

        private fun qualifies(x: Float, y: Float, flick: Float): Boolean {
            // Measured from the extreme the finger has reached the opposite way, so a drag that
            // starts the wrong way and turns round still counts from where it turned.
            val moved = if (upward) lowestY - y else y - lowestY
            if (moved < 0) {
                lowestY = y
                xAtLowest = x
                return false
            }
            val rise = moved
            return rise >= flick && CORRIDOR * Math.abs(x - xAtLowest) <= rise
        }

        companion object {
            const val PASS = 0
            const val CLAIM = 1
            const val SWALLOW = 2
            private const val FLICK_DP = 24f
            private const val CORRIDOR = 2f
        }
    }

    /** Per-gesture bookkeeping. All of it is touched on the main thread. */
    private class GestureState {
        val up = SwipeUpDetector(upward = true)
        val down = SwipeUpDetector(upward = false)

        /** Whether this touch began right after a swiped punctuation mark. Kept across [reset]. */
        @Volatile
        var chain = false

        /** Set once a vertical swipe has run, until the finger lifts. */
        @Volatile
        var verticalClaimed = false

        /** True only inside the one `ActionDef.b()` call being widened. */
        val inGate = ThreadLocal<Boolean>()

        @Volatile
        var startedOnBackspace = false

        /** The key code the current touch began on, or -1 when not known. */
        @Volatile
        var startKeyCode = -1
        private var doneLeft = 0
        private var doneRight = 0

        /** [PUNCT_UNKNOWN], [PUNCT_HANDLED] or [PUNCT_NOT_NEEDED] for the current swipe. */
        var punctuationFirst = PUNCT_UNKNOWN

        fun reset() {
            punctuationFirst = PUNCT_UNKNOWN
            verticalClaimed = false
            startKeyCode = -1
            startedOnBackspace = false
            doneLeft = 0
            doneRight = 0
        }

        /** Runs [action] until [target] steps of this direction have been done in this gesture. */
        fun runSteps(action: SwipeAction, direction: Int, target: Int) {
            if (direction < 0) {
                while (doneLeft < target) {
                    doneLeft++
                    ImeActions.perform(action, direction)
                }
            } else {
                while (doneRight < target) {
                    doneRight++
                    ImeActions.perform(action, direction)
                }
            }
        }
    }

    /** The key-data class: what the engine dispatches and what `ActionDef.b()` returns. */
    private class KeyData(
        private val constructor: Constructor<*>,
        private val codeField: Field,
        private val payloadField: Field,
        private val tailField: Field,
        private val categoryField: Field?,
    ) {
        fun code(instance: Any): Int = codeField.getInt(instance)

        fun payload(instance: Any): Any? = payloadField.get(instance)

        fun create(code: Int, category: Any?, payload: Any?, tail: Int): Any =
            constructor.newInstance(code, category, payload, tail)

        fun withPayload(instance: Any, payload: Any?): Any =
            create(
                code(instance),
                categoryField?.get(instance),
                payload,
                tailField.getInt(instance),
            )

        companion object {
            /**
             * Builds a probe instance and reads which field received which marker, so no field is
             * named. The constructor is `(int code, Category, Object payload, int tail)`.
             */
            fun read(type: Class<*>): KeyData {
                val constructor =
                    type.declaredConstructors.singleOrNull {
                        val p = it.parameterTypes
                        p.size == 4 && p[0] == Int::class.javaPrimitiveType &&
                            p[2] == Any::class.java && p[3] == Int::class.javaPrimitiveType
                    } ?: error("key data has no (int, X, Object, int) constructor")
                constructor.isAccessible = true
                val marker = Any()
                val probe = constructor.newInstance(PROBE_CODE, null, marker, PROBE_LAST)
                val fields =
                    type.declaredFields
                        .filter { !Modifier.isStatic(it.modifiers) }
                        .onEach { it.isAccessible = true }
                fun intField(value: Int) =
                    fields.singleOrNull { it.type == Int::class.javaPrimitiveType && it.getInt(probe) == value }
                        ?: error("key data field for marker $value not found")
                val payload =
                    fields.singleOrNull { it.type == Any::class.java && it.get(probe) === marker }
                        ?: error("key data payload field not found")
                val categoryType = constructor.parameterTypes[1]
                val category = fields.singleOrNull { it.type == categoryType }
                return KeyData(constructor, intField(PROBE_CODE), payload, intField(PROBE_LAST), category)
            }
        }
    }

    /** Every member the hooks touch, read once and checked. A miss throws and installs nothing. */
    private class Shape(
        val route: Field?,
        val handle: Method,
        val sendEvent: Method,
        val engineConstructor: Constructor<*>,
        val distance: Method?,
        val keyDataAccessor: Method,
        val keyData: KeyData,
        val deleteHandler: Class<*>,
        private val startView: Field,
        private val keyboard: Field,
        private val rects: List<Field>,
    ) {
        /**
         * Stretches the tracking rectangle to the whole keyboard, once a gesture has begun.
         *
         * The engine keeps its start view in a field that is set only after its gate passes, so a
         * non-null value there is how "this touch was accepted" is known without reading return
         * values. Of the engine's two rectangles the tracking one spans the keyboard's width; the
         * other is the key's own bounds.
         */
        /** The takeover: the route's only `()V` method, which the scrub calls for its own swipes. */
        fun takeOver(handler: Any) {
            val target = route!!.get(handler) ?: return
            val method =
                route.type.declaredMethods.first { it.parameterCount == 0 && it.returnType == Void.TYPE }
            method.invoke(target)
        }

        fun stretchTracking(handler: Any) {
            if (startView.get(handler) == null) return
            val view = keyboard.get(handler) as? View ?: return
            val width = view.width
            if (width <= 0) return
            val slack = (SLACK_DP * view.resources.displayMetrics.density).toInt()
            val tracking =
                rects.mapNotNull { it.get(handler) as? Rect }
                    .singleOrNull { it.left == 0 && it.right == width }
                    ?: return
            tracking.top = -slack
            tracking.bottom = view.height + slack
        }

        companion object {
            fun read(classLoader: ClassLoader, handle: Method): Shape {
                val engine = classLoader.loadClass(ENGINE)
                val deleteHandler = classLoader.loadClass(DELETE_HANDLER)
                val actionDef = classLoader.loadClass(ACTION_DEF)
                val keyboardType = classLoader.loadClass(SOFT_KEYBOARD_VIEW)
                check(handle.declaringClass == engine) { "entry point is not on the scrub engine" }

                val sendEvent =
                    engine.declaredMethods
                        .filter {
                            it.parameterCount == 2 && it.parameterTypes[1] == Long::class.javaPrimitiveType &&
                                it.returnType == Void.TYPE && !it.parameterTypes[0].isPrimitive
                        }.singleOrNull()
                        ?: error("scrub engine has no single (event, long) sender")
                sendEvent.isAccessible = true
                val keyDataType = sendEvent.parameterTypes[0]
                val keyData = KeyData.read(keyDataType)

                val keyDataAccessor =
                    actionDef.declaredMethods
                        .filter {
                            it.parameterCount == 0 && it.returnType == keyDataType &&
                                !Modifier.isStatic(it.modifiers)
                        }.singleOrNull()
                        ?: error("ActionDef has no single key-data accessor")
                keyDataAccessor.isAccessible = true

                val engineConstructor =
                    engine.declaredConstructors
                        .filter { it.parameterCount == 4 && it.parameterTypes[3] == Long::class.javaPrimitiveType }
                        .singleOrNull()
                        ?: error("scrub engine has no single four-argument constructor")
                engineConstructor.isAccessible = true

                // The distance a finger must travel before the engine calls it a swipe: the one
                // no-argument float getter. Absent only costs the sensitivity setting.
                val distance =
                    engine.declaredMethods
                        .filter {
                            it.parameterCount == 0 && it.returnType == Float::class.javaPrimitiveType &&
                                !Modifier.isStatic(it.modifiers)
                        }.singleOrNull()
                        ?.also { it.isAccessible = true }
                if (distance == null) Logger.warn("swipe distance getter not found; sensitivity unavailable")

                val instanceFields =
                    engine.declaredFields
                        .filter { !Modifier.isStatic(it.modifiers) }
                        .onEach { it.isAccessible = true }
                val startView =
                    instanceFields.singleOrNull { it.type == View::class.java }
                        ?: error("scrub engine has no single View field")
                val keyboard =
                    instanceFields.singleOrNull { it.type == keyboardType }
                        ?: error("scrub engine has no single keyboard field")
                val rects = instanceFields.filter { it.type == Rect::class.java }
                check(rects.size == 2) { "scrub engine has ${rects.size} Rect fields, expected 2" }

                // The handler's route to its manager: the one interface-typed field whose type has
                // exactly one no-argument void method. Absent means swipe up is simply unavailable.
                // The field is declared on the engine's superclass, not on the engine itself, so
                // the whole chain is searched. (Searching only the engine found nothing, which
                // silently disabled swipe up.)
                val inherited =
                    generateSequence(engine.superclass) { it.superclass }
                        .takeWhile { it != Any::class.java }
                        .flatMap { it.declaredFields.asSequence() }
                        .filter { !Modifier.isStatic(it.modifiers) }
                        .toList()
                val routeCandidates =
                    (instanceFields + inherited).filter { field ->
                        field.type.isInterface &&
                            field.type.declaredMethods.count {
                                it.parameterCount == 0 && it.returnType == Void.TYPE
                            } == 1
                    }
                // More than one is possible; the real one also has a one-argument void method (the
                // event sender), which tells it apart.
                val route =
                    (
                        routeCandidates.singleOrNull()
                            ?: routeCandidates.singleOrNull { field ->
                                field.type.declaredMethods.any {
                                    it.parameterCount == 1 && it.returnType == Void.TYPE
                                }
                            }
                    )?.also { it.isAccessible = true }
                if (route == null) Logger.warn("swipe up: ${routeCandidates.size} route candidates, none usable")

                return Shape(
                    route = route,
                    handle = handle,
                    sendEvent = sendEvent,
                    engineConstructor = engineConstructor,
                    distance = distance,
                    keyDataAccessor = keyDataAccessor,
                    keyData = keyData,
                    deleteHandler = deleteHandler,
                    startView = startView,
                    keyboard = keyboard,
                    rects = rects,
                )
            }
        }
    }
}
