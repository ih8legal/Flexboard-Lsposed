package dev.jz6.flexboard.xposed.ui

import android.os.Handler
import android.os.Looper
import io.github.libxposed.service.HookedTarget
import io.github.libxposed.service.XposedService

/** How one process got on. Mirrors the framework's own result names, plus two of ours. */
enum class ReloadStatus { WAITING, RELOADING, SUCCEEDED, FAILED, UNSUPPORTED, IN_PROGRESS, PROCESS_DIED, TIMED_OUT }

class ReloadRow(
    val target: HookedTarget,
    var status: ReloadStatus = ReloadStatus.WAITING,
    var message: String? = null,
)

/**
 * Hot reloads the module into the chosen processes, one at a time, through the framework service:
 * the framework swaps in this build's code and the module reinstalls its hooks without the
 * process restarting. Ported in shape from PixelInjector's reload runner, without coroutines.
 *
 * Everything runs on the main thread. Each process gets [TIMEOUT_MS], because a module that
 * re-resolves its targets after an update can take a few seconds.
 */
class HotReloader(
    private val service: XposedService,
    targets: List<HookedTarget>,
    private val onChange: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    val rows: List<ReloadRow> = targets.map { ReloadRow(it) }

    var done = false
        private set

    fun start() = next(0)

    private fun next(index: Int) {
        if (index >= rows.size) {
            done = true
            onChange()
            return
        }
        val row = rows[index]
        row.status = ReloadStatus.RELOADING
        onChange()
        var answered = false
        val timeout =
            Runnable {
                if (answered) return@Runnable
                answered = true
                row.status = ReloadStatus.TIMED_OUT
                row.message = "No answer in ${TIMEOUT_MS / 1000} s"
                next(index + 1)
            }
        handler.postDelayed(timeout, TIMEOUT_MS)
        try {
            service.hotReloadModule(row.target, null) { _, result ->
                handler.post {
                    if (answered) return@post
                    answered = true
                    handler.removeCallbacks(timeout)
                    row.status =
                        runCatching { ReloadStatus.valueOf(result.status().name) }.getOrDefault(ReloadStatus.FAILED)
                    row.message = result.message()
                    next(index + 1)
                }
            }
        } catch (throwable: Throwable) {
            if (!answered) {
                answered = true
                handler.removeCallbacks(timeout)
                row.status = ReloadStatus.FAILED
                row.message = throwable.message ?: throwable.javaClass.simpleName
                next(index + 1)
            }
        }
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
    }
}
