package me.forever17.biliunseal

import android.content.Context
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import java.lang.reflect.Field
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.luckypray.dexkit.DexKitBridge

private const val TAG = "BiliUnseal"
private const val HOST = "com.bilibili.app.in"
private const val REPEAT_DELAY_MS = 6000L

// 宿主 REST 公共参数注入类 i4s 的 TAG，类名混淆但这个字符串 6.10.0 全 APK 唯一，见 docs/research/0005
private const val REST_ANCHOR = "DefaultRequestIntercept"

// 宿主里 KMethodDescriptor 的 toString 开头，混淆后类名会变，但这段文本来自 data class 的 toString，6.10.0 实测稳定
private val METHOD_DESCRIPTOR_TEXT = Regex("^KMethodDescriptor\\(packageName=([^,]*), serviceName=([^,]*), methodName=([^,]*),")

/**
 * 定向伪装的 hook 接线：只对白名单内的请求改写身份，决策在 [TargetedSpoof]。
 * 日志走 libxposed 的 log()，写进 LSPosed 模块日志；但它在宿主启动期仍会丢条目，所以首次改写日志要延迟重记，见 [logOnce]。
 * 所有 hook 回调都不让异常传给宿主：算改写时出错就按原参数放行。
 */
class ModuleMain : XposedModule() {
    private lateinit var processName: String
    @Volatile
    private var hostVersion = "unknown"

    /** 已记过日志的事件，每个进程每个事件只记一次；事件键由改写点和类别、异常类名组成，数量有限 */
    private val logged = HashSet<String>()

    /** 延迟重记用的单线程 daemon 调度器，第一次需要时才创建 */
    private val repeater by lazy {
        Executors.newSingleThreadScheduledExecutor { Thread(it, "BiliUnseal-log").apply { isDaemon = true } }
    }

    /** 持有 KMethodDescriptor 的字段，第一次解析成功后缓存 */
    @Volatile
    private var descriptorField: Field? = null

    /** 当前线程正在处理的 OkHttp 请求对象：公共参数注入和签名在同一线程同步执行，签名处只拿得到参数，要靠它取 URL */
    private val restRequest = ThreadLocal<Any>()

    /** 每个请求类里持有 URL 的字段，未找到的类也缓存（空值），避免每个请求都重新扫描 */
    private val urlFields = ConcurrentHashMap<Class<*>, Optional<Field>>()

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.processName
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        if (!param.isFirstPackage || param.packageName != HOST) return
        hostVersion = queryHostVersion()
        val cl = param.defaultClassLoader
        install("gRPC 头") { hookGrpcHeaders(cl) }
        install("REST 公共参数") { hookRestParams(cl, param.applicationInfo.sourceDir) }
        log(Log.INFO, TAG, "[$processName] 旧链路（protobuf-lite Device/Metadata）未挂：6.10.0 中开关只影响 app_id/channel 的来源，宿主 $hostVersion")
    }

    /** 安装一个改写点并记结果；失效只跳过这一处，宿主和其他改写点照常运行 */
    private inline fun install(name: String, hookPoint: () -> String) {
        try {
            val point = hookPoint()
            log(Log.INFO, TAG, "[$processName] hook 安装成功：$name $point，宿主 $hostVersion")
        } catch (t: Throwable) {
            log(Log.ERROR, TAG, "[$processName] hook 安装失败，跳过：$name，宿主 $hostVersion", t)
        }
    }

    private fun queryHostVersion(): String = try {
        val thread = Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null)
        val context = thread.javaClass.getMethod("getSystemContext").invoke(thread) as Context
        val info = context.packageManager.getPackageInfo(HOST, 0)
        "${info.versionName} (${info.longVersionCode})"
    } catch (t: Throwable) {
        "unknown ($t)"
    }

    /**
     * 挂在 `kntr.base.moss.MossInterceptor$e` 唯一具体子类的 `(String, byte[])` 方法上，即写二进制头的地方。
     * `$e` 是真名，具体子类和方法名是混淆的，所以按形状推出，不硬编码。返回挂上的位置，形状不符时抛异常
     */
    private fun hookGrpcHeaders(cl: ClassLoader): String {
        val interceptorBase = cl.loadClass("kntr.base.moss.MossInterceptor\$e")
        val requestClass = interceptorBase.declaredMethods
            .single { it.parameterCount == 0 && it.returnType != interceptorBase && interceptorBase.isAssignableFrom(it.returnType) }
            .returnType
        val setHeader = requestClass.declaredMethods
            .single { it.parameterTypes.contentEquals(arrayOf(String::class.java, ByteArray::class.java)) }
        val descriptorCandidates = interceptorBase.declaredFields
            .filter { !it.type.isPrimitive && it.type != String::class.java && it.type != ByteArray::class.java }
            .onEach { it.isAccessible = true }
        check(descriptorCandidates.isNotEmpty()) { "${interceptorBase.name} 没有可能持有 KMethodDescriptor 的字段" }
        hook(setHeader).intercept { chain ->
            proceedRewritten(chain, "gRPC 头改写") { rewriteHeader(chain, descriptorCandidates) }
        }
        return "${requestClass.name}.${setHeader.name}"
    }

    private fun rewriteHeader(chain: XposedInterface.Chain, descriptorCandidates: List<Field>): Array<Any?>? {
        val key = chain.getArg(0) as String
        if (!TargetedSpoof.isGrpcSpoofKey(key)) return null
        val value = chain.getArg(1) as ByteArray
        val request = chain.thisObject!!
        val match = descriptorField?.let { METHOD_DESCRIPTOR_TEXT.find(it.get(request)?.toString().orEmpty()) }
            ?: findDescriptor(request, descriptorCandidates)
        if (match == null) {
            logOnce("descriptor-shape", Log.ERROR) { "找不到 KMethodDescriptor，跳过 gRPC 定向伪装，宿主 $hostVersion" }
            return null
        }
        val service = "${match.groupValues[1]}.${match.groupValues[2]}"
        val method = match.groupValues[3]
        val rewrite = TargetedSpoof.rewriteGrpcHeader(service, method, key, value)
        if (BuildConfig.PROBE) logProbe("gRPC $service/$method", rewrite?.category)
        if (rewrite == null) return null
        logOnce("rewrite:${rewrite.category}", Log.INFO) {
            "首次改写 ${rewrite.category.label}：$service/$method $key mobi_app ${TargetedSpoof.FROM_MOBI_APP} -> ${rewrite.category.grpcMobiApp}"
        }
        return arrayOf(key, rewrite.value)
    }

    /**
     * i4s 没有真名，用字符串锚点 [REST_ANCHOR] 经 DexKit 定位，再按形状取方法：
     * 公共参数注入后、签名前的 `signQuery(Map)`（改写点），以及同类里入参和返回值同型的 `intercept`（用来记下当前请求的 URL）。
     * 账号注入（xm4、nn11 覆写了 signQuery）不在 i4s 里，不会被挂。返回挂上的位置，找不到或形状不符时抛异常
     */
    private fun hookRestParams(cl: ClassLoader, apkPath: String): String {
        val start = System.nanoTime()
        System.loadLibrary("dexkit")
        val interceptorClass = DexKitBridge.create(apkPath).use { bridge ->
            bridge.findClass { matcher { usingStrings(REST_ANCHOR) } }.single().getInstance(cl)
        }
        val signQuery = interceptorClass.declaredMethods.single {
            it.parameterTypes.contentEquals(arrayOf(Map::class.java)) && it.returnType.name == "com.bilibili.nativelibrary.SignedQuery"
        }
        val intercept = interceptorClass.declaredMethods.single {
            !it.isBridge && !it.isSynthetic && it.parameterCount == 1 && it.returnType == it.parameterTypes[0]
        }
        hook(intercept).intercept { chain ->
            // 可重入：签名处读的是最内层请求，退出时要还原外层的值而不是清空
            val outer = restRequest.get()
            restRequest.set(guarded("REST 请求对象") { chain.getArg(0) })
            try {
                chain.proceed()
            } finally {
                if (outer == null) restRequest.remove() else restRequest.set(outer)
            }
        }
        hook(signQuery).intercept { chain -> proceedRewritten(chain, "REST 参数改写") { rewriteSignQuery(chain) } }
        return "${interceptorClass.name}.${signQuery.name}（DexKit 定位 ${(System.nanoTime() - start) / 1_000_000} ms）"
    }

    private fun rewriteSignQuery(chain: XposedInterface.Chain): Array<Any?>? {
        // 不是经 intercept 进来的签名（没有请求对象）拿不到 URL，无法套用白名单
        val request = restRequest.get() ?: return null
        @Suppress("UNCHECKED_CAST")
        val params = chain.getArg(0) as Map<String, String>
        val url = urlOf(request)
        if (url == null) {
            logOnce("rest-url-shape", Log.ERROR) { "找不到请求 URL，跳过 REST 定向伪装，宿主 $hostVersion" }
            return null
        }
        val rewrite = TargetedSpoof.rewriteRestParams(url, params)
        if (BuildConfig.PROBE) logProbe("REST ${url.substringBefore('?')}", rewrite?.category)
        if (rewrite == null) return null
        logOnce("rest-rewrite:${rewrite.category}", Log.INFO) {
            "首次改写 ${rewrite.category.label} REST：${url.substringBefore('?')} " +
                TargetedSpoof.REST_OVERRIDES.keys.joinToString(" ") { "$it ${params[it]} -> ${rewrite.value[it]}" }
        }
        return arrayOf(rewrite.value)
    }

    /**
     * hook 回调的外壳：[rewrite] 给出新参数就用它 proceed，给出 null 或出错都按原参数 proceed。
     * proceed 在 try 之外，宿主自己抛的异常不会被当成改写失败而重复调用
     */
    private inline fun proceedRewritten(chain: XposedInterface.Chain, point: String, rewrite: () -> Array<Any?>?): Any? {
        val args = guarded(point, rewrite)
        return if (args == null) chain.proceed() else chain.proceed(args)
    }

    /** 执行 [block]，出错时记一条日志并返回 null；事件键用 [point] 加异常类名，不带异常消息，避免条目无限增长 */
    private inline fun <T : Any> guarded(point: String, block: () -> T?): T? = try {
        block()
    } catch (t: Throwable) {
        logOnce("$point:${t.javaClass.name}", Log.ERROR) { "$point 出错，已按原值放行，宿主 $hostVersion：$t" }
        null
    }

    /** 请求对象的 URL：对象里 toString 以 http 开头的那个字段（okhttp3 的 HttpUrl），类名和字段名都是混淆的 */
    private fun urlOf(request: Any): String? =
        urlFields.computeIfAbsent(request.javaClass) { Optional.ofNullable(findUrlField(request)) }
            .orElse(null)?.get(request)?.toString()

    private fun findUrlField(request: Any): Field? {
        for (field in request.javaClass.declaredFields) {
            if (field.type.isPrimitive || field.type == String::class.java) continue
            field.isAccessible = true
            if (field.get(request)?.toString()?.startsWith("http") == true) return field
        }
        return null
    }

    private fun findDescriptor(request: Any, candidates: List<Field>): MatchResult? {
        for (field in candidates) {
            val match = METHOD_DESCRIPTOR_TEXT.find(field.get(request)?.toString() ?: continue) ?: continue
            descriptorField = field
            return match
        }
        return null
    }

    /** 探测版专用：每个请求记一行，供 `dev.sh probe` 查看页面实际调用的接口；[category] 为 null 表示没有改写 */
    private fun logProbe(request: String, category: SpoofCategory?) =
        log(Log.INFO, TAG, "[$processName] PROBE $request -> ${category?.label ?: "未改写"}")

    /**
     * 每个进程每个 [event] 只记一次。实测宿主启动期里首条日志约一半会丢（2026-12-17 CPH2653，8 次首次改写里 4 次 LSPosed 模块日志只剩延迟那条）。
     * 丢的那条在日志行的序号（如 `…-4`）上断号，说明 log() 已执行、行是在 LSPosed 日志链路下游丢的；
     * 原因未查明 [INFERENCE：模块日志行同时出现在 logcat 的 LSPosedFramework 标签下，受 OPlus LOG_FLOWCTRL 限制]，模块侧没有能修的办法，
     * 所以延迟 [REPEAT_DELAY_MS] 后原样再记一遍，保证事件留得下来
     */
    private inline fun logOnce(event: String, priority: Int, message: () -> String) {
        if (!synchronized(logged) { logged.add(event) }) return
        val text = "[$processName] ${message()}"
        log(priority, TAG, text)
        repeater.schedule({ log(priority, TAG, "$text（延迟重记）") }, REPEAT_DELAY_MS, TimeUnit.MILLISECONDS)
    }
}
