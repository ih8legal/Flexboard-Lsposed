package dev.jz6.flexboard.xposed

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import dev.jz6.flexboard.xposed.discovery.DexKitResolver
import dev.jz6.flexboard.xposed.discovery.TargetCache
import dev.jz6.flexboard.xposed.discovery.Targets
import dev.jz6.flexboard.xposed.hook.FlagHooks
import dev.jz6.flexboard.xposed.hook.GboardPrefs
import dev.jz6.flexboard.xposed.hook.RestartReceiver
import dev.jz6.flexboard.xposed.hook.SwipeHooks
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

internal var module: FlexboardModule? = null

/**
 * Entry point. Runs inside Gboard.
 *
 * Hooks are installed from `Application.attach`, right after it returns: late enough that the
 * application's own `ApplicationInfo` and class loader exist, early enough that nothing in Gboard
 * has yet read a preference or initialised a flag holder.
 */
class FlexboardModule : XposedModule() {
    private var processName: String = ""

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        module = this
        processName = param.processName
        if (processName != BuildConfig.TARGET_PACKAGE) return
        Logger.info("loaded in $processName")
    }

    @SuppressLint("DiscouragedPrivateApi")
    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName != BuildConfig.TARGET_PACKAGE ||
            processName != BuildConfig.TARGET_PACKAGE ||
            !param.isFirstPackage
        ) {
            return
        }
        try {
            val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            attach.isAccessible = true
            val bootstrap = Bootstrap(this, param.classLoader)
            hook(attach)
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain -> bootstrap.intercept(chain) }
        } catch (exception: Exception) {
            Logger.error("bootstrap hook installation failed", exception)
        }
    }

    private class Bootstrap(
        private val module: FlexboardModule,
        private val classLoader: ClassLoader,
    ) {
        @Volatile
        private var installed = false

        fun intercept(chain: XposedInterface.Chain): Any? {
            val result = chain.proceed()
            if (installed) return result
            synchronized(this) {
                if (installed) return result
                installed = true
            }
            (chain.thisObject as? Application)?.let { module.install(it, classLoader) }
            return result
        }
    }

    private fun install(application: Application, classLoader: ClassLoader) {
        try {
            val prefs: SharedPreferences? =
                try {
                    getRemotePreferences(Keys.GROUP)
                } catch (exception: Exception) {
                    Logger.warn("remote preferences unavailable; using defaults", exception)
                    null
                }
            val settings = Settings { prefs }

            // Gboard's own settings first: they must be in place before the first keyboard is built.
            GboardPrefs.apply(application, settings)
            try {
                RestartReceiver.register(application)
            } catch (throwable: Throwable) {
                Logger.warn("restart receiver unavailable", throwable)
            }

            val targets = resolveTargets(application)
            if (!targets.complete) {
                Logger.warn("some targets unresolved: ${targets.failures.joinToString("; ")}")
            }

            val active = ArrayList<String>()
            runGroup("flags", active) { FlagHooks.install(this, classLoader, targets, settings) }
            runGroup("vibration", active) {
                if (FlagHooks.installVibrationSlider(this, classLoader, targets, settings)) {
                    listOf("vibration")
                } else {
                    emptyList()
                }
            }
            runGroup("swipe", active) { SwipeHooks.install(this, classLoader, targets, settings) }
            Logger.info("hooks installed: ${active.joinToString(",", "[", "]")}")
        } catch (throwable: Throwable) {
            Logger.error("installation failed", throwable)
        }
    }

    /** One feature group failing must not take the others down with it. */
    private fun runGroup(name: String, into: MutableList<String>, block: () -> List<String>) {
        try {
            into += block().map { "$name:$it" }
        } catch (throwable: Throwable) {
            Logger.error("hook group '$name' not installed", throwable)
        }
    }

    private fun resolveTargets(application: Application): Targets {
        val info = application.packageManager.getPackageInfo(application.packageName, 0)
        val key =
            TargetCache.Key(
                gboardVersionCode = info.longVersionCode,
                gboardLastUpdate = info.lastUpdateTime,
                moduleVersionCode = BuildConfig.VERSION_CODE.toLong(),
            )
        // Device-protected storage, so a start before first unlock can still read the cache.
        val dataDir = application.applicationInfo.deviceProtectedDataDir
        TargetCache.load(dataDir, key)?.let {
            Logger.info("targets from cache for ${info.versionName} (${info.longVersionCode})")
            return it
        }
        val paths =
            buildList {
                add(application.applicationInfo.sourceDir)
                application.applicationInfo.splitSourceDirs?.let(::addAll)
            }
        val resolved = DexKitResolver.resolve(paths)
        TargetCache.store(dataDir, key, resolved)
        Logger.info("targets resolved by DexKit for ${info.versionName} (${info.longVersionCode})")
        return resolved
    }
}
