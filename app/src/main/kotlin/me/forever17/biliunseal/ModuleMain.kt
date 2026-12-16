package me.forever17.biliunseal

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam

private const val TAG = "BiliUnseal"
private const val HOST = "com.bilibili.app.in"
private const val MOBI_APP_KEY = "MOBI_APP"
private const val SPOOFED_MOBI_APP = "android_hd"

/**
 * 把国际版读到的自身 meta-data `MOBI_APP` 换成 [SPOOFED_MOBI_APP]，即身份伪装。
 * 只替换交给宿主的 Bundle 副本，不改动系统缓存的对象。
 * 日志走 libxposed 的 log()：OPlus 的 LOG_FLOWCTRL 会丢弃宿主主进程启动期的 logcat，LSPosed 模块日志不受影响。
 */
class ModuleMain : XposedModule() {
    private lateinit var processName: String

    /** 已记过日志的来源，每个进程每个来源只记一次 */
    private val logged = HashSet<String>()

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.processName
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        if (!param.isFirstPackage || param.packageName != HOST) return

        // 此时宿主代码尚未运行。这份 ApplicationInfo 由 LoadedApk 持有，也是 Context.getApplicationInfo() 的返回值
        val loaded = param.applicationInfo
        spoofed(loaded.metaData, "LoadedApk")?.let { loaded.metaData = it }

        val pmClass = Class.forName("android.app.ApplicationPackageManager")
        // API 33 起 int 重载转调 flags 重载，只 hook 最终那一个，避免同一次调用伪装两遍
        val getter = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pmClass.getDeclaredMethod("getApplicationInfo", String::class.java, PackageManager.ApplicationInfoFlags::class.java)
        } else {
            pmClass.getDeclaredMethod("getApplicationInfo", String::class.java, Int::class.javaPrimitiveType)
        }
        hook(getter).intercept { chain ->
            val info = chain.proceed() as ApplicationInfo
            if (chain.getArg(0) != HOST) return@intercept info
            val metaData = spoofed(info.metaData, "PackageManager") ?: return@intercept info
            // 复制构造与原对象共享 metaData 引用，因此还要换成副本
            ApplicationInfo(info).apply { this.metaData = metaData }
        }
    }

    /** 返回 [MOBI_APP_KEY] 已换成 [SPOOFED_MOBI_APP] 的 [metaData] 副本；没有该键时返回 null。[source] 仅用于日志 */
    private fun spoofed(metaData: Bundle?, source: String): Bundle? {
        val original = metaData?.getString(MOBI_APP_KEY) ?: return null
        val copy = Bundle(metaData).apply { putString(MOBI_APP_KEY, SPOOFED_MOBI_APP) }
        if (synchronized(logged) { logged.add(source) }) {
            log(Log.INFO, TAG, "$MOBI_APP_KEY $original -> $SPOOFED_MOBI_APP via $source in $processName")
        }
        return copy
    }
}
