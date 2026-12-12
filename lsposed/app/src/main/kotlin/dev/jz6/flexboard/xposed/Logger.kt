package dev.jz6.flexboard.xposed

import android.util.Log

object Logger {
    const val TAG = "Flexboard"

    // Every line also goes to logcat under the same tag. LSPosed's own log rotates and is hard to
    // reach, while `logcat -s Flexboard` works from a recording or adb.
    fun info(msg: String) {
        Log.i(TAG, msg)
        module?.log(Log.INFO, TAG, msg)
    }

    fun warn(msg: String, t: Throwable? = null) = log(Log.WARN, msg, t)

    fun error(msg: String, t: Throwable? = null) = log(Log.ERROR, msg, t)

    fun debug(msg: () -> String) {
        if (BuildConfig.DEBUG) module?.log(Log.DEBUG, TAG, msg())
    }

    private fun log(level: Int, msg: String, t: Throwable?) {
        if (t != null) Log.println(level, TAG, "$msg\n${Log.getStackTraceString(t)}") else Log.println(level, TAG, msg)
        val m = module ?: return
        if (t != null) m.log(level, TAG, msg, t) else m.log(level, TAG, msg)
    }
}
