package dev.jz6.flexboard.xposed

import android.util.Log

object Logger {
    const val TAG = "Flexboard"

    fun info(msg: String) {
        module?.log(Log.INFO, TAG, msg)
    }

    fun warn(msg: String, t: Throwable? = null) = log(Log.WARN, msg, t)

    fun error(msg: String, t: Throwable? = null) = log(Log.ERROR, msg, t)

    fun debug(msg: () -> String) {
        if (BuildConfig.DEBUG) module?.log(Log.DEBUG, TAG, msg())
    }

    private fun log(level: Int, msg: String, t: Throwable?) {
        val m = module ?: return
        if (t != null) m.log(level, TAG, msg, t) else m.log(level, TAG, msg)
    }
}
