package me.forever17.biliunseal

import java.io.ByteArrayOutputStream
import java.util.Properties
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class TargetedSpoofTest {
    private val device = "x-bili-device-bin"
    private val metadata = "x-bili-metadata-bin"
    private val viewUnite = "bilibili.app.viewunite.v1.View"
    private val playerUnite = "bilibili.app.playerunite.v1.Player"

    private fun sample(name: String): ByteArray {
        val hex = javaClass.getResource("/headers/$name.hex")!!.readText().trim()
        return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    // 真机观测的 REST 公共参数，再加两个无关参数，用来确认其余参数逐项不变
    private val commonParams = javaClass.getResourceAsStream("/headers/rest-common-params.properties")!!.use { stream ->
        val props = Properties().apply { load(stream) }
        props.stringPropertyNames().associateWith { props.getProperty(it) }
    } + mapOf("access_key" to "k", "oid" to "123")

    private val spoofedParams = commonParams + mapOf("mobi_app" to "android", "channel" to "master")

    // 无需改写时返回原值，测试里统一按"原样返回"断言
    private fun rewrite(service: String, method: String, key: String, value: ByteArray) =
        TargetedSpoof.rewriteGrpcHeader(service, method, key, value)?.value ?: value

    private fun rewriteRest(url: String, params: Map<String, String>) =
        TargetedSpoof.rewriteRestParams(url, params)?.value ?: params

    // 手工编码 protobuf，期望值不经过被测实现
    private fun varint(n: Int) = ByteArrayOutputStream().apply {
        var v = n
        while (v >= 0x80) { write((v and 0x7f) or 0x80); v = v ushr 7 }
        write(v)
    }.toByteArray()

    private fun str(field: Int, value: String) = value.toByteArray().let {
        varint(field shl 3 or 2) + varint(it.size) + it
    }

    private fun num(field: Int, value: Int) = varint(field shl 3) + varint(value)

    private fun bytes(field: Int, size: Int) = varint(field shl 3 or 2) + varint(size) + ByteArray(size) { 'x'.code.toByte() }

    @Test
    fun 稿件页View改写两个头() {
        assertArrayEquals(
            sample("x-bili-device-bin.android_hd"),
            rewrite(viewUnite, "View", device, sample("x-bili-device-bin.android_i")),
        )
        assertArrayEquals(
            sample("x-bili-metadata-bin.android_hd"),
            rewrite(viewUnite, "View", metadata, sample("x-bili-metadata-bin.android_i")),
        )
    }

    @Test
    fun 取流族整族放行不限方法() {
        val src = sample("x-bili-device-bin.android_i")
        val want = sample("x-bili-device-bin.android_hd")
        for ((service, method) in listOf(
            playerUnite to "PlayViewUnite",
            playerUnite to "Anything",
            "bilibili.app.playurl.v1.PlayURL" to "PlayView",
            "bilibili.app.view.v1.View" to "View",
        )) {
            assertArrayEquals("$service/$method", want, rewrite(service, method, device, src))
        }
    }

    @Test
    fun view族都排除ViewProgress和AIRelateAsync() {
        val src = sample("x-bili-device-bin.android_i")
        for (service in listOf(viewUnite, "bilibili.app.view.v1.View")) {
            for (method in listOf("ViewProgress", "AIRelateAsync")) {
                assertSame("$service/$method", src, rewrite(service, method, device, src))
            }
        }
    }

    @Test
    fun viewunite只放View方法() {
        val src = sample("x-bili-device-bin.android_i")
        assertSame(src, rewrite(viewUnite, "Anything", device, src))
    }

    @Test
    fun 改写结果带上请求类别() {
        val src = sample("x-bili-device-bin.android_i")
        for ((service, method, category) in listOf(
            Triple(viewUnite, "View", SpoofCategory.VIEW_PLAY),
            Triple(playerUnite, "PlayViewUnite", SpoofCategory.VIEW_PLAY),
            Triple("bilibili.main.community.reply.v1.Reply", "MainList", SpoofCategory.COMMENT),
            Triple("bilibili.app.space.v1.Space", "SearchArchive", SpoofCategory.SPACE),
            Triple("bilibili.app.interface.v1.History", "CursorV2", SpoofCategory.HISTORY),
            Triple("bilibili.app.dynamic.v2.Dynamic", "DynDetail", SpoofCategory.DYNAMIC),
        )) {
            assertEquals("$service/$method", category, TargetedSpoof.rewriteGrpcHeader(service, method, device, src)?.category)
        }
        assertEquals(SpoofCategory.SPACE, TargetedSpoof.rewriteRestParams("https://app.bilibili.com/x/v2/space", commonParams)?.category)
        assertEquals(SpoofCategory.COMMENT, TargetedSpoof.rewriteRestParams("https://api.bilibili.com/x/v2/reply/add", commonParams)?.category)
    }

    @Test
    fun 无需改写时没有结果() {
        val src = sample("x-bili-device-bin.android_i")
        assertNull(TargetedSpoof.rewriteGrpcHeader("bilibili.app.card.v1.Card", "Index", device, src))
        assertNull(TargetedSpoof.rewriteGrpcHeader(viewUnite, "View", "x-bili-network-bin", src))
        assertNull(TargetedSpoof.rewriteGrpcHeader(viewUnite, "View", device, sample("x-bili-device-bin.android_hd")))
        assertNull(TargetedSpoof.rewriteRestParams("https://app.bilibili.com/x/v2/feed/index", commonParams))
    }

    @Test
    fun 白名单外的服务原样返回() {
        val src = sample("x-bili-metadata-bin.android_i")
        for ((service, method) in listOf(
            "bilibili.app.interface.v1.Teenagers" to "ModeStatus",
            "bilibili.community.service.dm.v1.DM" to "DmSegMobile",
            // 前缀相近但不是取流族
            "bilibili.app.playeronline.v1.PlayerOnline" to "PlayerOnline",
        )) {
            assertSame("$service/$method", src, rewrite(service, method, metadata, src))
        }
    }

    @Test
    fun 无关的头key原样返回() {
        val src = sample("x-bili-device-bin.android_i")
        for (key in listOf("x-bili-network-bin", "x-bili-locale-bin", "x-bili-fawkes-req-bin")) {
            assertSame(key, src, rewrite(viewUnite, "View", key, src))
        }
    }

    @Test
    fun mobi_app缺失或不是android_i时原样返回() {
        val noMobi = str(1, "a") + str(5, "android")
        assertSame(noMobi, rewrite(viewUnite, "View", device, noMobi))
        val hd = sample("x-bili-device-bin.android_hd")
        assertSame(hd, rewrite(viewUnite, "View", device, hd))
        val other = str(4, "android")
        assertSame(other, rewrite(viewUnite, "View", device, other))
        // 字段号不对：device 头里 2 号字段是 build，metadata 头里 2 号才是 mobi_app
        val misplaced = str(2, "android_i")
        assertSame(misplaced, rewrite(viewUnite, "View", device, misplaced))
    }

    @Test
    fun 同号字段重复时按protobuf取最后一个() {
        val firstNotFrom = str(4, "android") + str(4, "android_i")
        assertArrayEquals(
            str(4, "android") + str(4, "android_hd"),
            rewrite(viewUnite, "View", device, firstNotFrom),
        )
        val lastNotFrom = str(4, "android_i") + str(4, "android")
        assertSame(lastNotFrom, rewrite(viewUnite, "View", device, lastNotFrom))
    }

    @Test
    fun 字段号0是畸形数据() {
        val zero = str(0, "x") + str(4, "android_i")
        assertSame(zero, rewrite(viewUnite, "View", device, zero))
    }

    @Test
    fun 新值的长度前缀需要多字节时编码正确() {
        for (size in listOf(127, 128, 16383, 16384)) {
            val before = str(1, "a")
            val after = num(6, 1)
            val to = "y".repeat(size)
            assertArrayEquals(
                "size=$size",
                before + str(4, to) + after,
                TargetedSpoof.replaceString(before + str(4, "android_i") + after, 4, "android_i", to),
            )
        }
    }

    @Test
    fun 前面字段的长度前缀是多字节时仍定位正确() {
        for (size in listOf(127, 128, 300, 16384, 70000)) {
            val before = bytes(1, size) + num(3, 300) + bytes(9, 2)
            val after = str(5, "android_i") + num(6, 1)
            val src = before + str(4, "android_i") + after
            val want = before + str(4, "android_hd") + after
            assertArrayEquals("size=$size", want, rewrite(viewUnite, "View", device, src))
        }
    }

    @Test
    fun 定长字段和负数varint也能跳过() {
        val fixed64 = varint(7 shl 3 or 1) + ByteArray(8) { 1 }
        val fixed32 = varint(8 shl 3 or 5) + ByteArray(4) { 2 }
        val negative = varint(9 shl 3) + ByteArray(9) { 0xff.toByte() } + byteArrayOf(1)
        val head = fixed64 + fixed32 + negative
        assertArrayEquals(
            head + str(2, "android_hd"),
            rewrite(playerUnite, "PlayViewUnite", metadata, head + str(2, "android_i")),
        )
    }

    @Test
    fun 评论服务整个放行() {
        val src = sample("x-bili-device-bin.android_i")
        val want = sample("x-bili-device-bin.android_hd")
        for ((service, method) in listOf(
            "bilibili.main.community.reply.v1.Reply" to "MainList",
            "bilibili.main.community.reply.v1.Reply" to "DetailList",
            "bilibili.main.community.reply.v2.Reply" to "SubjectDescription",
        )) {
            assertArrayEquals("$service/$method", want, rewrite(service, method, device, src))
        }
        val meta = sample("x-bili-metadata-bin.android_i")
        assertArrayEquals(
            sample("x-bili-metadata-bin.android_hd"),
            rewrite("bilibili.main.community.reply.v1.Reply", "MainList", metadata, meta),
        )
        // 包名只是前缀相近，不是评论服务
        assertSame(src, rewrite("bilibili.main.community.replyx.v1.Reply", "MainList", device, src))
    }

    @Test
    fun 空间和历史记录gRPC放行() {
        val src = sample("x-bili-device-bin.android_i")
        val want = sample("x-bili-device-bin.android_hd")
        for ((service, method) in listOf(
            "bilibili.app.space.v1.Space" to "SearchArchive",
            "bilibili.app.interface.v1.History" to "HistoryTabV2",
            "bilibili.app.interface.v1.History" to "CursorV2",
        )) {
            assertArrayEquals("$service/$method", want, rewrite(service, method, device, src))
        }
        assertArrayEquals(
            sample("x-bili-metadata-bin.android_hd"),
            rewrite("bilibili.app.interface.v1.History", "CursorV2", metadata, sample("x-bili-metadata-bin.android_i")),
        )
    }

    @Test
    fun 动态只放行会漏掉隐藏动态的方法且伪装成粉版() {
        val dynamic = "bilibili.app.dynamic.v2.Dynamic"
        val src = str(1, "a") + str(4, "android_i") + num(6, 1)
        val want = str(1, "a") + str(4, "android") + num(6, 1)
        for (method in listOf(
            "DynDetail", "DynSpace", "RepostList",
            "DynAll", "DynVideo", "DynAllPersonal", "DynVideoPersonal",
        )) {
            assertArrayEquals(method, want, rewrite(dynamic, method, device, src))
        }
        for (method in listOf("LikeList", "DynSearch", "DynTab")) {
            assertSame(method, src, rewrite(dynamic, method, device, src))
        }
        assertArrayEquals(str(2, "android") + num(4, 1), rewrite(dynamic, "DynAll", metadata, str(2, "android_i") + num(4, 1)))
        // 动态详情页走同包的 Opus 服务，只放行详情
        val opus = "bilibili.app.dynamic.v2.Opus"
        assertArrayEquals(want, rewrite(opus, "OpusDetail", device, src))
        assertSame(src, rewrite(opus, "OpusSpaceFlow", device, src))
        assertSame(src, rewrite(dynamic, "OpusDetail", device, src))
    }

    @Test
    fun REST空间动态请求只改mobi_app和channel() {
        val url = "https://api.bilibili.com/x/v2/dynamic/dyn/space"
        assertEquals(spoofedParams, rewriteRest(url, commonParams))
        assertEquals(SpoofCategory.DYNAMIC, TargetedSpoof.rewriteRestParams(url, commonParams)?.category)
        val other = "https://api.bilibili.com/x/v2/dynamic/like"
        assertSame(commonParams, rewriteRest(other, commonParams))
    }

    @Test
    fun 首页推荐等gRPC原样返回() {
        val src = sample("x-bili-device-bin.android_i")
        for ((service, method) in listOf(
            "bilibili.app.card.v1.Card" to "Index",
            "bilibili.app.show.v1.Popular" to "Index",
            // 同包的无关服务和名字相近的服务，历史只认 History 本身
            "bilibili.app.interface.v1.Teenagers" to "ModeStatus",
            "bilibili.app.interface.v1.Search" to "SearchAll",
            "bilibili.app.interface.v1.HistoryExt" to "Anything",
            "bilibili.app.interface.v2.History" to "HistoryTabV2",
            // 包名只是前缀相近，不是空间服务
            "bilibili.app.spacex.v1.Space" to "Anything",
        )) {
            assertSame("$service/$method", src, rewrite(service, method, device, src))
        }
    }

    @Test
    fun REST空间请求只改mobi_app和channel() {
        for (url in listOf(
            "https://app.bilibili.com/x/v2/space",
            "https://app.bilibili.com/x/v2/space/archive/cursor?vmid=546195",
        )) {
            assertEquals(url, spoofedParams, rewriteRest(url, commonParams))
        }
    }

    @Test
    fun REST首页推荐和网页动态接口等原样返回() {
        for (url in listOf(
            "https://app.bilibili.com/x/v2/feed/index",
            "https://api.bilibili.com/x/polymer/web-dynamic/v1/feed/all",
            "https://app.bilibili.com/x/v2/history/report",
            "https://app.bilibili.com/x/resource/ip?from=/x/v2/space",
        )) {
            assertSame(url, commonParams, rewriteRest(url, commonParams))
        }
    }

    @Test
    fun REST评论请求只改mobi_app和channel() {
        for (url in listOf(
            "https://api.bilibili.com/x/v2/reply/add",
            "https://app.bilibili.com/x/v2/reply?oid=1&type=1",
            "https://api.bilibili.com/x/v2/reply/reply/cursor",
        )) {
            assertEquals(url, spoofedParams, rewriteRest(url, commonParams))
        }
    }

    @Test
    fun REST白名单外的URL原样返回() {
        for (url in listOf(
            "https://passport.bilibili.com/x/passport-login/oauth2/login",
            "https://app.bilibili.com/x/v2/account/mine",
            "https://app.bilibili.com/x/v2/feed/index",
            // 路径之外的位置出现 /x/v2/reply 不算
            "https://passport.bilibili.com/x/passport-login/oauth2/login?from=/x/v2/reply",
            "",
        )) {
            assertSame(url, commonParams, rewriteRest(url, commonParams))
        }
    }

    @Test
    fun REST身份不是android_i时原样返回() {
        val url = "https://api.bilibili.com/x/v2/reply/add"
        val android = commonParams + ("mobi_app" to "android")
        assertSame(android, rewriteRest(url, android))
        val noMobi = commonParams - "mobi_app"
        assertSame(noMobi, rewriteRest(url, noMobi))
    }

    @Test
    fun 损坏的头原样返回且不抛异常() {
        val truncated = sample("x-bili-device-bin.android_i").copyOf(20)
        assertSame(truncated, rewrite(viewUnite, "View", device, truncated))
        val badLength = varint(4 shl 3 or 2) + varint(500) + byteArrayOf(1, 2)
        assertSame(badLength, rewrite(viewUnite, "View", device, badLength))
        val group = varint(1 shl 3 or 3) + str(4, "android_i")
        assertSame(group, rewrite(viewUnite, "View", device, group))
        val empty = ByteArray(0)
        assertSame(empty, rewrite(viewUnite, "View", device, empty))
    }
}
