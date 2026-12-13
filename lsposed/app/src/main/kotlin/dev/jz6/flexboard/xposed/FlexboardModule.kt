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
import dev.jz6.flexboard.xposed.hook.ImeActions
import dev.jz6.flexboard.xposed.hook.SuggestionCycler
import dev.jz6.flexboard.xposed.hook.SwipeHooks
import android.inputmethodservice.InputMethodService
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

internal var module: FlexboardModule? = null

private const val SAVED_LOADER = "loader"
private const val SAVED_IME = "ime"
private const val SAVED_ENGINE = "engine"

/**
 * Entry point. Runs inside Gboard.
 *
 * Hooks are installed from `Application.attach`, right after it returns: late enough that the
 * application's own `ApplicationInfo` and class loader exist, early enough that nothing in Gboard
 * has yet read a preference or initialised a flag holder.
 */
class FlexboardModule : XposedModule() {
    private var processName: String = ""

    /** Gboard's class loader, kept so a hot reload can install again without a new Application. */
    @Volatile
    private var gboardLoader: ClassLoader? = null

    @Volatile
    private var installInProgress = false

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
        gboardLoader = param.classLoader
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

    /**
     * Called before the framework swaps this module's code for a newer build. Keeps what only
     * Gboard can recreate: the objects the actions run on, which are captured by hooks that will
     * not fire again until Gboard builds them anew. A false return leaves the old code running.
     */
    override fun onHotReloading(param: HotReloadingParam): Boolean {
        val loader = gboardLoader
        if (installInProgress || loader == null) {
            Logger.warn("hot reload rejected: installing=$installInProgress loader=${loader != null}")
            return false
        }
        Logger.info("hot reload: accepted, saving state")
        param.setSavedInstanceState(
            hashMapOf<String, Any?>(
                SAVED_LOADER to loader,
                SAVED_IME to ImeActions.ime,
                SAVED_ENGINE to SuggestionCycler.current?.engineForReload(),
            ),
        )
        return true
    }

    /** Called in the new code: removes the old hooks, then installs the new ones. */
    override fun onHotReloaded(param: HotReloadedParam) {
        module = this
        Logger.info("hot reload: new code running, removing ${param.oldHookHandles.size} old hooks")
        processName = param.processName
        val stuck = param.oldHookHandles.count { !unhookQuietly(it) }
        if (stuck > 0) {
            Logger.error("hot reload aborted: $stuck old hooks could not be removed")
            return
        }
        val saved = param.savedInstanceState as? Map<*, *>
        val loader = saved?.get(SAVED_LOADER) as? ClassLoader
        val application = runningApplication()
        if (loader == null || application == null) {
            Logger.error("hot reload aborted: loader=${loader != null} application=${application != null}")
            return
        }
        gboardLoader = loader
        Logger.info("hot reload: installing ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        install(application, loader, saved)
    }

    private fun unhookQuietly(handle: HookHandle): Boolean =
        try {
            handle.unhook()
            true
        } catch (throwable: Throwable) {
            Logger.error("could not remove an old hook", throwable)
            false
        }

    @SuppressLint("PrivateApi")
    private fun runningApplication(): Application? =
        try {
            Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null) as? Application
        } catch (throwable: Throwable) {
            Logger.error("no running application", throwable)
            null
        }

    private fun install(application: Application, classLoader: ClassLoader, saved: Map<*, *>? = null) {
        installInProgress = true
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
            // A hot reload is not a start, and must not overwrite what the user changed since.
            if (saved == null) GboardPrefs.apply(application, settings)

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
            if (saved != null) {
                (saved[SAVED_IME] as? InputMethodService)?.let { ImeActions.ime = it }
                SuggestionCycler.current?.restoreEngine(saved[SAVED_ENGINE])
            }
            Logger.info("hooks installed: ${active.joinToString(",", "[", "]")}")
        } catch (throwable: Throwable) {
            Logger.error("installation failed", throwable)
        } finally {
            installInProgress = false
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
