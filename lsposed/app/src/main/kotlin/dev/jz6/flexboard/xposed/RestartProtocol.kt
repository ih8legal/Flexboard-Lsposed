package dev.jz6.flexboard.xposed

/**
 * The wire format between the settings app and the receiver inside Gboard, for restarting Gboard
 * so the settings marked "(restart)" are read again.
 *
 * Ported in shape from the Play Store adblock module's restart button: a protected broadcast with
 * a deadline and a callback. It is cut down for a keyboard, which has no purchase flows or install
 * sessions to protect, and which the system starts again by itself.
 */
object RestartProtocol {
    const val GBOARD_PACKAGE = "com.google.android.inputmethod.latin"
    const val ACTION = "dev.jz6.flexboard.xposed.action.RESTART_GBOARD"

    /** Declared by this app with signature protection, so only this app can send the broadcast. */
    const val PERMISSION = "dev.jz6.flexboard.xposed.permission.RESTART_GBOARD"

    const val EXTRA_CALLBACK = "restart_callback"

    /**
     * `SystemClock.elapsedRealtime()` after which the request is ignored, so a late broadcast
     * cannot restart the keyboard after the user has stopped waiting.
     */
    const val EXTRA_DEADLINE = "restart_deadline"

    const val RESULT_FAILED = 0
    const val RESULT_UNSET = 1
    const val RESULT_READY = 3

    /** Gives the reply time to reach the settings app before the process ends. */
    const val KILL_DELAY_MS = 150L
}
