package io.github.NotWayOut.MIUINavBar

import io.github.NotWayOut.MIUINavBar.config.readConfigBoolean
import android.util.Log
import io.github.NotWayOut.MIUINavBar.config.KEY_HOME_HANDLE_ANIM
import io.github.NotWayOut.MIUINavBar.config.PREFS_GROUP
import io.github.NotWayOut.MIUINavBar.hook.HomeHandleHooker
import io.github.libxposed.api.XposedInterface.API_102
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

/** 模块入口，由 META-INF/xposed/java_init.list 注册。 */
class MainHook : XposedModule() {

    companion object {
        const val TAG = "HyperNavBar"
        private const val SYSTEM_UI = "com.android.systemui"
    }

    private var isSystemUiProcess = false

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        isSystemUiProcess = !param.isSystemServer && param.processName == SYSTEM_UI
        if (!isSystemUiProcess && apiVersion >= API_102) {
            // API 102 detach keeps the module out of unrelated processes.
            detach()
        }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!isSystemUiProcess || param.packageName != SYSTEM_UI) return
        log(Log.INFO, TAG, "SystemUI is ready (Xposed API $apiVersion)")

        runCatching {
            val prefs = getRemotePreferences(PREFS_GROUP)
            if (!readConfigBoolean(prefs, KEY_HOME_HANDLE_ANIM)) {
                log(Log.INFO, TAG, "Home handle animation is disabled")
                return@runCatching
            }

            HomeHandleHooker(this, param.classLoader, prefs).hook()
            log(Log.INFO, TAG, "HomeHandleHooker hooked")
        }.onFailure {
            log(Log.ERROR, TAG, "Failed to hook home handle", it)
        }
    }
}
