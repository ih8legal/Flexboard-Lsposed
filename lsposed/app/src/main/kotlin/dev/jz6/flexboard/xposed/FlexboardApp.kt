package dev.jz6.flexboard.xposed

import android.app.Application
import android.content.SharedPreferences
import android.util.Log
import com.google.android.material.color.DynamicColors
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The settings app's side of the module. Runs in the module's own process, not in Gboard.
 *
 * LSPosed binds a service to every module app; its remote preferences are how settings reach the
 * hooks inside Gboard. Until the framework has bound, there is nothing to write to, so the screen
 * shows that instead of pretending a change was saved.
 */
class FlexboardApp :
    Application(),
    XposedServiceHelper.OnServiceListener {
    @Volatile
    private var service: XposedService? = null

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    val connected: Boolean get() = service != null

    /** The bound framework service, or null while not connected. */
    fun xposedService(): XposedService? = service

    val frameworkName: String?
        get() =
            try {
                service?.let { "${it.frameworkName} ${it.frameworkVersion}" }
            } catch (_: RuntimeException) {
                null
            }

    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
        XposedServiceHelper.registerListener(this)
    }

    override fun onServiceBind(service: XposedService) {
        this.service = service
        listeners.forEach { it() }
    }

    override fun onServiceDied(service: XposedService) {
        if (this.service === service) this.service = null
        listeners.forEach { it() }
    }

    /** The shared preferences the hooks read, or null while the framework is not connected. */
    fun remotePreferences(): SharedPreferences? =
        try {
            service?.getRemotePreferences(Keys.GROUP)
        } catch (exception: RuntimeException) {
            Log.w("Flexboard", "remote preferences unavailable", exception)
            null
        }

    fun addConnectionListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeConnectionListener(listener: () -> Unit) {
        listeners -= listener
    }
}
