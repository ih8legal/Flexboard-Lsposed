package dev.jz6.flexboard.xposed.hook

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.ResultReceiver
import android.os.SystemClock
import dev.jz6.flexboard.xposed.Logger
import dev.jz6.flexboard.xposed.RestartProtocol

/**
 * Lives in Gboard's process and ends it when the settings app asks. The system starts the keyboard
 * again the next time a text field is focused, and the module's hooks load with it.
 *
 * Only the settings app can send the request: the receiver demands the signature permission this
 * module declares, and the request also carries a deadline so a stale one is dropped.
 */
object RestartReceiver {
    fun register(application: Application) {
        // Gboard runs helper processes too. Only the keyboard's own is restarted.
        if (Application.getProcessName() != application.packageName) return
        val handler = Handler(Looper.getMainLooper())
        val receiver =
            object : BroadcastReceiver() {
                @Suppress("DEPRECATION")
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action != RestartProtocol.ACTION) return
                    val deadline = intent.getLongExtra(RestartProtocol.EXTRA_DEADLINE, 0L)
                    val callback = intent.getParcelableExtra(RestartProtocol.EXTRA_CALLBACK) as? ResultReceiver
                    if (SystemClock.elapsedRealtime() > deadline) {
                        Logger.info("restart refused: request expired")
                        callback?.send(RestartProtocol.RESULT_FAILED, Bundle.EMPTY)
                        return
                    }
                    Logger.info("restart requested, ending the Gboard process")
                    callback?.send(RestartProtocol.RESULT_READY, Bundle.EMPTY)
                    handler.postDelayed({ Process.killProcess(Process.myPid()) }, RestartProtocol.KILL_DELAY_MS)
                }
            }
        val filter = IntentFilter(RestartProtocol.ACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            application.registerReceiver(
                receiver, filter, RestartProtocol.PERMISSION, handler, Context.RECEIVER_EXPORTED,
            )
        } else {
            application.registerReceiver(receiver, filter, RestartProtocol.PERMISSION, handler)
        }
        Logger.info("restart receiver registered")
    }
}
