package dev.jz6.flexboard.xposed.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.ResultReceiver
import android.os.SystemClock
import dev.jz6.flexboard.xposed.RestartProtocol

/** What came of a restart request. */
enum class RestartOutcome(val message: String) {
    RESTARTED("Gboard restarted. It starts again the next time you tap a text field."),
    NOT_RUNNING("Gboard was not running, so there was nothing to restart. Settings apply when it starts."),
    FAILED("Gboard refused the request. Try again."),
    NO_REPLY("No answer from Gboard. Check that the module is enabled for it in LSPosed."),
}

/**
 * Asks the receiver inside Gboard to end its process. Everything is answered on the main thread,
 * exactly once, and never later than [TIMEOUT_MS].
 */
class GboardRestarter(private val context: Context) {
    fun restart(onResult: (RestartOutcome) -> Unit) {
        val handler = Handler(Looper.getMainLooper())
        var done = false

        fun finish(outcome: RestartOutcome) {
            if (done) return
            done = true
            onResult(outcome)
        }

        val callback =
            object : ResultReceiver(handler) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    finish(if (resultCode == RestartProtocol.RESULT_READY) RestartOutcome.RESTARTED else RestartOutcome.FAILED)
                }
            }
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        handler.postDelayed({ finish(RestartOutcome.NO_REPLY) }, TIMEOUT_MS)
        context.sendOrderedBroadcast(
            Intent(RestartProtocol.ACTION)
                .setPackage(RestartProtocol.GBOARD_PACKAGE)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                .putExtra(RestartProtocol.EXTRA_CALLBACK, callback.platformCopy())
                .putExtra(RestartProtocol.EXTRA_DEADLINE, deadline),
            null,
            object : BroadcastReceiver() {
                override fun onReceive(receiverContext: Context, intent: Intent) {
                    // The broadcast is over. A live receiver has already replied by now or does so
                    // within moments; silence after that means nothing was listening.
                    handler.postDelayed({ finish(RestartOutcome.NOT_RUNNING) }, GRACE_MS)
                }
            },
            handler,
            RestartProtocol.RESULT_UNSET,
            null,
            null,
        )
    }

    /** A plain `ResultReceiver`, which Gboard's process can unparcel without this app's classes. */
    private fun ResultReceiver.platformCopy(): ResultReceiver {
        val parcel = Parcel.obtain()
        return try {
            writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            ResultReceiver.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 8_000L
        const val GRACE_MS = 1_500L
    }
}
