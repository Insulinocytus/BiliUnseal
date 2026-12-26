package me.forever17.biliunseal

/** 定向伪装的请求类别，每类在每个进程首次被改写时记一行日志；[grpcMobiApp] 是该类 gRPC 请求换用的客户端身份 */
enum class SpoofCategory(val label: String, val grpcMobiApp: String = "android_hd") {
    VIEW_PLAY("稿件页/取流"),
    COMMENT("评论"),
    SPACE("空间"),
    HISTORY("历史记录"),
    // 不用 android_hd：它会让动态列表丢掉「投稿了文章」类动态，见 docs/research/0005-rewrite-points-6.10.0.md §10
    DYNAMIC("动态", "android"),
}

/** 一次改写：请求所属的 [category] 和改写后的 [value] */
class Rewrite<T>(val category: SpoofCategory, val value: T)

/**
 * 定向伪装决策：纯 Kotlin，不依赖 Android 和 Xposed，是唯一的单测接缝。
 * 不在白名单内的请求、不相关的头、无法识别的字节一律返回 null，表示无需改写。
 * 白名单项都加在这里。
 */
object TargetedSpoof {
    const val FROM_MOBI_APP = "android_i"

    private const val MOBI_APP = "mobi_app"

    /**
     * REST 公共参数里被改写的项和伪装值；和 gRPC 的取值（[SpoofCategory.grpcMobiApp]）分开定，见 docs/research/0005-rewrite-points-6.10.0.md §2.2、§9。
     * 不改 `build`：国际版和粉版的 build 同一套编号，报过旧的值会让部分 UP 主的空间返回「APP版本过低」
     */
    val REST_OVERRIDES = mapOf(MOBI_APP to "android", "channel" to "master")

    /** 在 view 族的所有服务里都要排除的方法：放行会让服务端裁掉弹幕池 */
    private val DANMAKU_TRIMMING_METHODS = setOf("ViewProgress", "AIRelateAsync")

    /** Dynamic 服务里国际版身份下会漏掉隐藏动态的方法：详情、空间动态、转发列表，以及关注页的全部、视频和单个 UP 主动态 */
    private val DYNAMIC_METHODS = setOf(
        "DynDetail", "DynSpace", "RepostList",
        "DynAll", "DynVideo", "DynAllPersonal", "DynVideoPersonal",
    )

    private const val DEVICE_KEY = "x-bili-device-bin"
    private const val METADATA_KEY = "x-bili-metadata-bin"

    // Device.mobi_app = 4，Metadata.mobi_app = 2，见 docs/research/0005-rewrite-points-6.10.0.md
    private const val DEVICE_MOBI_APP_FIELD = 4
    private const val METADATA_MOBI_APP_FIELD = 2

    /** [key] 是否是需要改写的 gRPC 二进制头；用来在解析服务名之前快速跳过无关的头 */
    fun isGrpcSpoofKey(key: String) = key == DEVICE_KEY || key == METADATA_KEY

    /**
     * gRPC 请求所属的伪装类别，不在白名单内返回 null。
     * [service] 是带包名的完整服务名，如 `bilibili.app.viewunite.v1.View`；[method] 是方法名，如 `View`
     */
    private fun grpcCategory(service: String, method: String): SpoofCategory? = when {
        // 只放 View
        service.startsWith("bilibili.app.viewunite.") -> SpoofCategory.VIEW_PLAY.takeIf { method == "View" }
        // 老形态的 view.v1 放行，但同样排除 DANMAKU_TRIMMING_METHODS
        service.startsWith("bilibili.app.view.v1.") -> SpoofCategory.VIEW_PLAY.takeIf { method !in DANMAKU_TRIMMING_METHODS }
        // 取流整族放行，否则隐藏稿件的播放器会加载失败
        service.startsWith("bilibili.app.playurl.") || service.startsWith("bilibili.app.playerunite.") -> SpoofCategory.VIEW_PLAY
        // 评论整个服务放行（v1、v2 两个包）；带点的前缀避免误中 reply 开头的其他包
        service.startsWith("bilibili.main.community.reply.") -> SpoofCategory.COMMENT
        // 6.10.0 的空间只走 REST，gRPC 的空间服务按 spec 一并放行
        service.startsWith("bilibili.app.space.") -> SpoofCategory.SPACE
        // 历史精确匹配：同包还有 Teenagers 等不该改的服务
        service == "bilibili.app.interface.v1.History" -> SpoofCategory.HISTORY
        service == "bilibili.app.dynamic.v2.Dynamic" -> SpoofCategory.DYNAMIC.takeIf { method in DYNAMIC_METHODS }
        // 6.11.0 的动态详情页实际走 Opus 服务
        service == "bilibili.app.dynamic.v2.Opus" -> SpoofCategory.DYNAMIC.takeIf { method == "OpusDetail" }
        else -> null
    }

    /** REST 请求所属的伪装类别，不在白名单内返回 null。只看 [url] 的路径，query 里出现同样的文本不算 */
    private fun restCategory(url: String): SpoofCategory? {
        val path = url.substringBefore('?').substringBefore('#')
        return when {
            path.contains("/x/v2/reply") -> SpoofCategory.COMMENT
            path.contains("/x/v2/space") -> SpoofCategory.SPACE
            // 6.11.0 的空间动态页走 REST，不走 gRPC 的 DynSpace
            path.contains("/x/v2/dynamic/dyn/space") -> SpoofCategory.DYNAMIC
            else -> null
        }
    }

    /**
     * 白名单请求的公共参数 [params] 按 [REST_OVERRIDES] 改写，其余参数不变。
     * 不在白名单内、或 `mobi_app` 不是 [FROM_MOBI_APP]（已被改过或缺失）时返回 null
     */
    fun rewriteRestParams(url: String, params: Map<String, String>): Rewrite<Map<String, String>>? {
        val category = restCategory(url) ?: return null
        if (params[MOBI_APP] != FROM_MOBI_APP) return null
        return Rewrite(category, params + REST_OVERRIDES)
    }

    /** 把白名单请求的 [key] 头里的 `mobi_app` 从 [FROM_MOBI_APP] 改成所属类别的 [SpoofCategory.grpcMobiApp]；无需改写（含字节无法识别）时返回 null */
    fun rewriteGrpcHeader(service: String, method: String, key: String, value: ByteArray): Rewrite<ByteArray>? {
        val field = when (key) {
            DEVICE_KEY -> DEVICE_MOBI_APP_FIELD
            METADATA_KEY -> METADATA_MOBI_APP_FIELD
            else -> return null
        }
        val category = grpcCategory(service, method) ?: return null
        val replaced = replaceString(value, field, FROM_MOBI_APP, category.grpcMobiApp)
        return if (replaced === value) null else Rewrite(category, replaced)
    }

    /**
     * 在 protobuf 消息 [src] 的顶层字段里找字段号为 [field] 的字段，值恰为 [from] 时换成 [to]。
     * 同号字段重复时 protobuf 取最后一个，所以只看、只改最后一个。
     * 按字段结构逐个跳过，长度前缀按 varint 读；遇到截断、越界、group、字段号 0 等无法解析的字节，或字段不存在、值不符，返回 [src]。
     */
    internal fun replaceString(src: ByteArray, field: Int, from: String, to: String): ByteArray {
        var pos = 0
        // 最后一个 [field] 字段的长度前缀起点、值起点和值终点
        var lenStart = -1
        var valueStart = -1
        var valueEnd = -1
        while (pos < src.size) {
            val tagEnd = varintEnd(src, pos)
            val tag = decodeVarint32(src, pos, tagEnd)
            if (tag < 0 || tag ushr 3 == 0) return src
            pos = tagEnd
            when (tag and 7) {
                0 -> pos = varintEnd(src, pos)
                1 -> pos += 8
                5 -> pos += 4
                2 -> {
                    val lenEnd = varintEnd(src, pos)
                    val len = decodeVarint32(src, pos, lenEnd)
                    if (len < 0 || len > src.size - lenEnd) return src
                    if (tag ushr 3 == field) {
                        lenStart = pos
                        valueStart = lenEnd
                        valueEnd = lenEnd + len
                    }
                    pos = lenEnd + len
                }
                else -> return src
            }
            if (pos < 0 || pos > src.size) return src
        }
        if (lenStart < 0 || !matches(src, valueStart, valueEnd - valueStart, from)) return src
        return splice(src, lenStart, valueEnd, to)
    }

    /** [pos] 处 varint 之后的位置，最长 10 字节；截断或过长返回 -1 */
    private fun varintEnd(b: ByteArray, pos: Int): Int {
        for (i in 0 until 10) {
            if (pos + i >= b.size) return -1
            if (b[pos + i] >= 0) return pos + i + 1
        }
        return -1
    }

    /** 解码 [start, end) 的 varint；[end] 为 -1（截断）或值超出 Int 非负范围时返回 -1 */
    private fun decodeVarint32(b: ByteArray, start: Int, end: Int): Int {
        if (end < 0 || end - start > 5) return -1
        var result = 0L
        for (i in start until end) result = result or ((b[i].toInt() and 0x7f).toLong() shl 7 * (i - start))
        return if (result <= Int.MAX_VALUE) result.toInt() else -1
    }

    private fun matches(b: ByteArray, start: Int, len: Int, s: String): Boolean {
        if (len != s.length) return false
        for (i in 0 until len) if (b[start + i].toInt() != s[i].code) return false
        return true
    }

    /** 把 [src] 中 [lenStart, end) 的长度前缀和值换成 [to]（仅 ASCII）的 varint 长度前缀和值，其余字节原样保留 */
    private fun splice(src: ByteArray, lenStart: Int, end: Int, to: String): ByteArray {
        val prefixSize = (38 - Integer.numberOfLeadingZeros(to.length or 1)) / 7
        val out = ByteArray(lenStart + prefixSize + to.length + (src.size - end))
        System.arraycopy(src, 0, out, 0, lenStart)
        var p = lenStart
        var len = to.length
        while (len >= 0x80) {
            out[p++] = (len and 0x7f or 0x80).toByte()
            len = len ushr 7
        }
        out[p++] = len.toByte()
        for (c in to) out[p++] = c.code.toByte()
        System.arraycopy(src, end, out, p, src.size - end)
        return out
    }
}
