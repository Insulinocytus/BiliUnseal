# 调研 #5：6.10.0 中定向伪装的改写点

对象：国际版 `com.bilibili.app.in` 6.10.0（versionCode 9220200），OnePlus CPH2653 / Android 16 / LSPosed 2.2.2（API 102）。
方法：`adb pull` 全部 split（`base.apk`、`split_config.arm64_v8a.apk`、`split_config.xxxhdpi.apk`），用 jadx 1.5.7 反编译 `classes*.dex`；再用一次性 libxposed 探针（不入库）在真机上挂住候选点、读取真实值，并实际改写一次验证。反编译产物和探针在仓库外（`~/.cache/biliunseal-spec4/`）。

下文类名都是 6.10.0 的实际名字。`defpackage.xxx` 是混淆名，**只用于定位说明，不得硬编码**；其中真名（`kntr.*`、`com.bilibili.*`、`com.bapis.*`）可直接引用。

## 结论摘要

| 改写点 | 位置 | 能拿到 | 定位方式 | 6.10.0 是否唯一 |
|---|---|---|---|---|
| gRPC 两个二进制头（实际生效） | `defpackage.ou30.f(String key, byte[] value)`（`kntr.base.moss.MossInterceptor$e` 的唯一具体子类） | 服务名、方法名、header key、header 字节 | 真名 `MossInterceptor$e/$d` 反射推出，无需 DexKit；备选 DexKit 锚点 `"moss-common-headers"` | 是 |
| gRPC 旧链路（protobuf-lite） | `defpackage.bmm`（io.grpc 拦截器）/ `defpackage.id40.d()、e()` | 旧链路仅见于流式调用；拿不到方法名只能在 `bmm.a(MethodDescriptor,…)` 取 | 真名 `com.bapis.bilibili.metadata.device.Device`；`bmm` 需 DexKit（`"x-bili-device-bin"` 在 `bmm`/`cmm`/`tzs` 三处出现） | 见下 |
| REST（OkHttp/Retrofit） | `defpackage.i4s.signQuery(Map<String,String>)`，及其覆写 `xm4`、`nn11` | 参数 Map（可变）；URL 经 `i4s.intercept(okhttp3.o)` 的 ThreadLocal 取 | DexKit：字符串 `"DefaultRequestIntercept"` | 是 |
| REST（ktor 新栈） | `kntr.base.http.params.interceptor.CommonParamsPluginKt.b(Set, o0w0, boolean)` | 参数构建器；无 URL | 真名类，方法名混淆 | 是；**但白名单内没有请求走它**，见 §2 |

三个关键事实：

1. gRPC 的 `mobi_app` 在 `x-bili-device-bin` 的**字段 4**、`x-bili-metadata-bin` 的**字段 2**。
2. 6.10.0 的 gRPC 一元调用**只走 kntr 新链路**（`KDevice`/`KMetadata`）。开关 `kntr.moss.metadata.use_kntr_device_metadata` 当前为 `true`，但代码里它只决定 `app_id` 和 `channel` 的来源，并不切换链路，所以旧链路并不是备选实现。
3. 空间（投稿列表）**只走 REST**；历史记录列表**走 gRPC**。

## 1. gRPC

### 1.1 调用链

所有一元 gRPC 调用的汇合点是同一条链（`MossServiceImp` 已移除 legacy 一元引擎，`engine()` 里写着 `moss legacy unary engine removed; only STREAM is supported`）：

```
XxxMoss.executeXxx / xxx()                        // com.bapis.* 生成代码
 → com.bilibili.lib.moss.api.MossServiceImp.asyncUnaryCall / blockingUnaryCall(MethodDescriptor, req, handler, MossHttpRule)
 → com.bilibili.lib.moss.api.KMossServiceImp       // 转 KMethodDescriptor(defpackage.xic0)
 → defpackage.hz70.a(zjc0, xic0, byte[], lz70, ojc0)   // 实现：kntr.base.moss.ignet.impl.grpc.GrpcEngine.a
 → GrpcEngine 新建 defpackage.ou30（请求上下文），协程里依次跑 MossInterceptor 链
 → defpackage.olm（getName()=="moss-common-headers"）.b(MossInterceptor$b, ContinuationImpl)
     → ou30.e(String key, String value)         // ASCII 头
     → ou30.f(String key, byte[] value)         // 二进制头：x-bili-device-bin / x-bili-metadata-bin / x-bili-network-bin / x-bili-restriction-bin / x-bili-locale-bin / x-bili-fawkes-req-bin
 → ignet 原生栈
```

- 二进制头由 `olm` 持有的 `bec0`（`wap0` 子类）列表产生：`defpackage.tzs`（key `x-bili-device-bin`，`KDevice`）、`defpackage.mxr`（key `x-bili-metadata-bin`，`KMetadata`），均经 `kotlinx.serialization.protobuf.ProtoBuf` 编码。工厂分别是 `defpackage.uzs.provideDeviceMetadata`、`defpackage.nxr`。
- 探针在 `ou30.f` 实测，每次调用顺序为 `x-bili-locale-bin`、`device`、`metadata`、`network`、`restriction`、`fawkes-req`。
- **`ou30.f` 的 `this` 带服务名和方法名**：`ou30 → MossInterceptor$d → MossInterceptor$e`，`$e` 有字段 `a: zjc0`（host/port/callOptions）和 `b: xic0`（即 `KMethodDescriptor`）。`xic0` 字段 `a=packageName`、`b=serviceName`、`c=methodName`，`toString()` 为 `KMethodDescriptor(packageName=…, serviceName=…, methodName=…, reqClass=…`。

实测例（探针原始输出）：

| 请求 | packageName | serviceName | methodName |
|---|---|---|---|
| 稿件页 | `bilibili.app.viewunite.v1` | `View` | `View` |
| 稿件页（要排除） | `bilibili.app.viewunite.v1` | `View` | `ViewProgress` |
| 取流 | `bilibili.app.playerunite.v1` | `Player` | `PlayViewUnite` |
| 评论 | `bilibili.main.community.reply.v1` | `Reply` | `MainList` |
| 评论（v2 包） | `bilibili.main.community.reply.v2` | `Reply` | `SubjectDescription` |
| 历史记录 | `bilibili.app.interface.v1` | `History` | `HistoryTabV2`、`CursorV2` |
| 弹幕 | `bilibili.community.service.dm.v1` | `DM` | `DmView`、`DmSegMobile` |
| 在线人数 | `bilibili.app.playeronline.v1` | `PlayerOnline` | `PlayerOnline` |
| 登录无关的杂项 | `bilibili.app.interface.v1` | `Teenagers` | `ModeStatus` |

注意：白名单里写的「服务名 `history`」在 6.10.0 对应的是 `packageName=bilibili.app.interface.v1` 且 `serviceName=History`，**不能只按包名前缀匹配 `bilibili.app.interface.v1`**（它还含 `Teenagers` 等不该改的服务）。`bilibili.app.playurl*`（老形态）在本次所有场景中未出现，只在静态代码里有；`bilibili.app.view.v1` 同样未观察到运行时调用；实现上它和 viewunite 一样排除 `ViewProgress`、`AIRelateAsync`（会让服务端裁掉弹幕池），其余方法放行。

### 1.2 能不能挂在没混淆的真名入口

| 候选 | 结论 |
|---|---|
| `com.bilibili.lib.moss.api.MossServiceImp.asyncUnaryCall/blockingUnaryCall`、`KMossServiceImp` | 有服务名和方法名（`MethodDescriptor.c` 是全名），**但此时头还没生成**；GrpcEngine 之后切到协程线程（`e5f.d(f.a(unt.a), …)`），也无法用 ThreadLocal 传递。不可用 |
| `com.bilibili.rpc.ignet.RpcEngine`（`asyncUnaryCall(long, String, Map<String,String>, byte[], int, RpcStreamObserver, Map, Collection)`） | 有方法路径，参数里只有 `Map<String,String>`；二进制头是否经过它**未验证** [INFERENCE：应在原生层]。不推荐 |
| `KDevice` / `KMetadata`（`com.bapis.bilibili.metadata.*`） | 构造时没有请求上下文，拿不到服务名/方法名。不可用 |
| `Device$b.setMobiApp`（lite） | 6.10.0 的一元调用不再经过它；只有 `id40.d()`（旧链路）使用，且无请求上下文。不可用 |
| **`ou30.f(String, byte[])`** | 有 `this`（含 `xic0`）、有 key、有字节，且改完直接生效。**选它** |

`ou30` 的混淆名不用硬编码：

- `kntr.base.moss.MossInterceptor$e`（真名）有一个无参抽象方法返回具体类型 `ou30`（6.10.0 的名字是 `a()`，也不要硬编码，按「无参、返回值是 `$e` 的子类」找）。探针实测 `ou30.superclass == kntr.base.moss.MossInterceptor$d`。
- 在 `ou30` 里按参数签名 `(String, byte[])` 找方法（6.10.0 为 `f`），`(String, String)` 的是 `e`。
- `xic0` 字段：在 `$e` 的声明字段中取类型不是 `String`/`byte[]`/基本类型、且 `toString()` 以 `KMethodDescriptor(` 开头的那个（6.10.0 为 `b`）；服务名/方法名可按 `toString()` 解析，或按类型取 `xic0` 的前三个 `String` 字段。`"KMethodDescriptor(packageName="` 这个字符串在 6.10.0 只出现在 `xic0`。
- 备选 DexKit 路径：字符串 `"moss-common-headers"` 精确匹配只命中 `defpackage.olm`（整个 APK 的 dex 里只有 `classes13.dex` 含该字符串；实现 `MossInterceptor` 的 15 个类中只有它返回该名字）。`olm.b(…)` 里调用的 `(String, byte[])` 方法就是 `ou30.f`。

DexKit 锚点唯一性：`"moss-common-headers"` **唯一**；`kntr.base.moss.MossInterceptor` 实现类 15 个，单靠接口**不唯一**，必须配合 `getName()` 返回值。

### 1.3 protobuf 字段号

来源：`Device`/`Metadata`（lite）的 `*_FIELD_NUMBER` 常量，与 `KDevice`/`KMetadata` 的 `@ProtoNumber` 一致，并与真机抓到的字节对照过。

`Device`（`x-bili-device-bin`）：

| 字段号 | 名 | 类型 | 真机值（节选） |
|---|---|---|---|
| 1 | app_id | varint | 14 |
| 2 | build | varint | 9220200 |
| 3 | buvid | string | `XU…`（37 字符） |
| **4** | **mobi_app** | string | `android_i` |
| 5 | platform | string | `android` |
| 6 | device | string | 空，不输出 |
| 7 | channel | string | `pink_overseas` |
| 8 | brand | string | `OnePlus` |
| 9 | model | string | `CPH2653` |
| 10 | osver | string | `16` |
| 11 / 12 / 14 | fp_local / fp_remote / fp | string | 64 位 hex |
| 13 | version_name | string | `6.10.0` |
| 15 | fts | varint | |
| 16 | guest_id | string | |

`Metadata`（`x-bili-metadata-bin`）：

| 字段号 | 名 | 真机值 |
|---|---|---|
| 1 | access_key | 220 字符（长度前缀是两字节 `dc 01`） |
| **2** | **mobi_app** | `android_i` |
| 3 | device | 空，不输出 |
| 4 | build | 9220200 |
| 5 | channel | `pink_overseas` |
| 6 | buvid | `XU…` |
| 7 | platform | `android` |

字段按编号升序输出（`KDevice` 的 `@ProtoNumber` 并不按声明顺序，但字节里是升序），空字符串字段不输出。头的值就是消息本身，没有外层长度前缀；改写 `mobi_app` 后整体长度 +1（`android_i`→`android_hd`，9→10），两条头都是 332→333、302→303，这次的 `mobi_app` 长度前缀仍是单字节。多字节长度前缀的样本边界情况来自 metadata 字段 1（220）：解析器必须按 varint 读长度并跳过，不能假设单字节。

### 1.4 新旧两条元数据链路

| | 新链路（kntr） | 旧链路（protobuf-lite） |
|---|---|---|
| 类 | `KDevice`、`KMetadata`（`com.bapis.bilibili.metadata`，真名）；`tzs`、`mxr`（编码）；`olm`、`ou30.f`（挂头） | `Device`、`Metadata`（`com.bapis.bilibili.metadata`，真名）；`id40.d()`、`id40.e()`（构造）；`bmm`（io.grpc 拦截器，`bmm$a.e` 调 `fVar.f(…, id40.d()/e())`）、`cmm`（OkHttp 拦截器，`aVarG.a("x-bili-device-bin", base64(id40.d()))`） |
| 一元调用 | **走**（全部 `ENGINE gRPC` 都在这里） | 不走 |
| 谁在用 | `MossServiceImp` 一元调用、`GetTicket`（`pmh1.a` 用 `tzs`，失败才退到 `id40.d()`） | 6.10.0 只观察到 `bilibili.broadcast.v1.BroadcastTunnel/CreateTunnel`（`nfh` 里 io.grpc 通道工厂 `[bmm, ga40, quw0, …]`，用于流式调用） |
| 改写点 | `ou30.f` | `id40.d()/e()` 返回值（无请求上下文）；要方法名需在 `bmm.a(io.grpc.MethodDescriptor, …)` 取 |

开关：`kntr.moss.metadata.use_kntr_device_metadata`，读取接口 `defpackage.tec0.b(String key, boolean default)`（真机探针对同一个 key 分别传 `true`/`false` 默认值，均返回 `true`，所以服务端已下发 `true`，不是默认值）。代码 `tzs.b()` 与 `qc6.a(mr70)`：

```java
int i = tec0.b("kntr.moss.metadata.use_kntr_device_metadata", true) ? appId /*kntr*/ : appId2 /*meta*/;
return flag ? channel /*kntr*/ : channel2 /*meta*/;   // qc6.a
```

即这个开关只在「用 kntr 来源还是旧 `meta` 来源」之间选 **app_id 与 channel 的值**，`mobi_app` 在两种取值下都来自 `hw50.getMobiApp()`，**一元调用的头始终由 `tzs`/`mxr` 生成**。所以：

- 开关翻转不会让一元调用换到 `Device`/`Metadata`，改写 `ou30.f` 的 `mobi_app`（字段 4/2）两种取值下都有效，规格里「两条链路都要做」在一元范围内由同一个改写点覆盖。
- 旧链路只对流式调用有意义，6.10.0 白名单里没有流式服务，所以**建议不为旧链路单独挂点**，只在文档/日志里说明。若以后要加，挂 `id40.d()/e()` 返回值前先确认拿得到方法名（`bmm.a` 有 `MethodDescriptor`，但 `e` 执行在回调里，需要自己传递）。

**决定：与 spec #4 原文不一致，不挂旧链路。** spec「新旧两条元数据链路都覆盖」的前提是开关会在两条链路之间切换，6.10.0 的代码和真机探针都不支持这个前提（见上）。落实为：

- 不挂任何旧链路 hook（`id40.d()/e()`、`bmm`、`cmm`）。
- 模块在每个进程的安装日志里写明一行「旧链路未挂：6.10.0 中开关只影响 app_id/channel 的来源」，让维护者看到这是有意为之，不是漏装。
- 以后宿主若让开关真正切换一元链路，按上面的方法补挂，并重新验证。

### 1.3.1 真机验证

用探针在 `ou30.f` 对白名单请求把字段 4/2 的 `android_i` 改成 `android_hd`（按字段号定位、varint 读长度），并在宿主冷启动后用 `bilibili://video/BV16eCRzSEyL` 打开：

- 探针日志（`~/.cache/biliunseal-spec4/` 下记录）：`REWRITE bilibili.app.playerunite.v1|PlayViewUnite x-bili-device-bin changed=true len 332->333`、`… x-bili-metadata-bin … 302->303`，`bilibili.app.viewunite.v1|View` 同样两条。
- 同一次 uiautomator 文本为「简介」「评论」，详情页加载；探针不改写的对照轮次同一视频显示「视频不见了哦」（对照轮次日志里没有 `View` 请求，见局限）。截图在 `~/.cache/biliunseal-spec4/shots/`（`trial1.png` 改写、`trial3.png` 未改写、`hidden1.png`/`hidden2.png` 早期基线）。
- 这同时回答了 spec 未验证风险 2：登录态没动（仍是国际版 access_key + `android_i` 的 REST/其他 gRPC 请求），服务端没有因 device-bin/metadata-bin 的 `mobi_app` 变成 `android_hd` 而拒绝 `PlayViewUnite`/`View`。
- 局限：只测了这一个稿件、两个方法；弹幕、评论楼中楼、空间、历史未做改写验证（那是 #8）。另外，宿主在连续冷启动里有时**完全不发 `View`/`PlayViewUnite` 请求**就给出页面状态（改写开/关都出现过），原因未查明 [INFERENCE：宿主本地缓存]。#8 的真机验收必须以日志里「该请求确实发出并被改写」为准，而不是只看界面。

## 2. REST

### 2.1 两套 REST 栈

| 栈 | 公共参数注入 | 签名 | 观察到的请求 |
|---|---|---|---|
| OkHttp/Retrofit（**白名单内所有请求**） | `defpackage.i4s.intercept(okhttp3.o)` → `addCommonParamToUrl`/`addCommonParamToBodyResult` → `i4s.addCommonParam(Map<String,String>)` | 同一方法里紧接 `signQuery(map)` → `com.bilibili.nativelibrary.LibBili.h(map)`（native 签名） | `app.bilibili.com/x/v2/space`、`/x/v2/space/archive/cursor`、`/x/v2/history/report`、`/x/report/heartbeat/mobile`、`/x/resource/*` 等 |
| ktor 新栈 | `kntr.base.http.params.interceptor.CommonParamsPluginKt.b(Set<m720>, o0w0, boolean)`，由 `commonParamsPlugin`（`createClientPlugin("CommonParamsPlugin", …)`）的 `$1$2`/`xlq0.a` 调用 | 同一方法里算 `ts` 和 `sign` | `x/resource/peak/download`、`x/v2/history/shadow`、`dataflow.biliapi.com/log/pbmobile/realtime`；探针挂住 `b` 和 `xlq0.a` 都**没有触发** |

`kn.new.interceptor` 当前 `true`、`kn.new.net.param` 当前 `false`（`tec0.b` 探针读出；`kn.new.net.param` 对 `true`/`false` 默认值都返回 `false`）。`kn.new.net.param=false` 时 ktor 请求的公共参数没有走 `CommonParamsPluginKt.b`，可见 ktor 栈目前主要靠请求自带或不加签；白名单里的 `/x/v2/space*` 和 `/x/v2/reply*` 的 Retrofit 接口（`AuthorSpaceService`、`SpaceApi`、`BiliCommentApiService`、`CommentApiService`）都在 OkHttp 栈。

### 2.2 改写点：`i4s.signQuery(Map<String,String>)`

- 此处公共参数已写入（`addCommonParam` 之后），签名尚未计算（`signQuery` 内部才调 `LibBili.h`），**正好是「注入之后、签名之前」**。Map 是 `HashMap`，可直接 `put`。
- `i4s.signQuery` 被未覆写它的子类继承：探针实测 `app.bilibili.com/x/v2/space` 的实现是 `pie0`，`/x/v2/space/archive/cursor` 是 `re41`，直播是 `rnf0`，都是 `extends i4s`，挂 `i4s.signQuery` 即覆盖。`xm4`（passport，`appkey=ae57252b…`）和 `nn11` 覆写了 `signQuery`，**不在白名单，不要挂**（BiliTamer §60 同理：`xm4.addCommonParam` 才是账号相关的注入）。`nn11` 把 Map 复制成 `TreeMap` 再签名，即使以后要用也要在它自己的覆写里改。
- **URL**：`signQuery` 的参数只有 Map，没有 URL。同一线程内先经 `i4s.intercept(okhttp3.o)`（真名不可用，混淆类 `o` 的字段 `a` 是 `okhttp3.i`/`HttpUrl`），所以要同时挂 `intercept`，用 `ThreadLocal<String>` 存 URL，并在 `finally` 清除。探针这样做过，`REST-SIGN` 日志里 `url=` 都对。`i4s.intercept` 里 `addCommonParam…` 与 `signQuery` 同一线程同步执行。
- 观察到的值（真机，签名前）：`mobi_app=android_i`、`build=9220200`、`channel=pink_overseas`、`appkey=bb3101000e232e27`、`platform=android`；`access_key` 已在 Map 里（登录态）。规格要改的是 `mobi_app=android`、`build=2001100`、`channel=master`（`build` 已放弃，见 §9），**这次没有真正改写 REST 并验证服务端**，只验证了位置和取值读写点。
- 签名时 `appkey` 参与：`i4s.getAppKey()` 返回 `e5a1.e()`，改 `mobi_app` 不会改 `appkey`；**不要**为了「一致」去改 `appkey`/`access_key`。

定位 `i4s`：DexKit 字符串 `"DefaultRequestIntercept"`（`i4s` 的 `TAG`，整个 APK 只命中 `defpackage.i4s`）；它的 `signQuery(Map)→com.bilibili.nativelibrary.SignedQuery` 用返回类型 `SignedQuery`（真名）和参数 `Map` 定位。`SignedQuery signQuery(Map)` 的声明在 6.10.0 共 3 个类：`i4s`、`xm4`、`nn11`，所以必须先锁定 `i4s`，再取它的方法。

### 2.3 关于锚点 `"CommonParamsPlugin"` 和 `provideMobiApp`

- `"CommonParamsPlugin"` 精确字符串只命中 `kntr.base.http.params.interceptor.CommonParamsPluginKt`（真名类，且类名本身可直接 `Class.forName`，不需要 DexKit）。它是 **ktor 栈**，不是 6.10.0 白名单请求走的栈。
- `provideMobiApp` 只在 `defpackage.hc3`（`static m720 provideMobiApp(we60)`，gripper 的 `@ToSet @Producer`）里声明，生产者是 `defpackage.oc3`。它是向 ktor 公共参数集合提供 `mobi_app` 的入口，**这是账号/全局参数的提供点，且改它会影响整个 ktor 栈，不适合做定向伪装**。
- 因此 spec 里这两个 REST 锚点在 6.10.0 对白名单没有用处；REST 改写用 §2.2。

## 3. 空间和历史记录走什么协议

| 功能 | 协议 | 证据 |
|---|---|---|
| 空间（投稿列表） | **只走 REST**（OkHttp 栈） | 打开 `bilibili://space/546195`：`https://app.bilibili.com/x/v2/space`（`pie0`）、`/x/v2/space/archive/cursor`（`re41`）；没有任何 `bilibili.app.space` 的 gRPC 调用，且该字符串不出现在任何 dex 中 |
| 历史记录列表 | **走 gRPC**：`bilibili.app.interface.v1.History` 的 `HistoryTabV2`、`CursorV2` | 打开 `bilibili://user_center/history`：两个 `ENGINE gRPC` 调用；另有 REST `x/v2/history/report`（上报，OkHttp 栈）和 `x/v2/history/shadow`（设置，ktor 栈），不是列表 |
| 评论 | gRPC `bilibili.main.community.reply.v1.Reply/MainList`、`v2.Reply/SubjectDescription` | 视频页评论 tab。REST 的 `/x/v2/reply/*` 在 6.10.0 只有写操作（`add/del/hate/action/top/…`，`BiliCommentApiService`/`CommentApiService`），列表读取不走 REST |

spec #4 的白名单表里历史记录只写 gRPC，REST 一栏是 `-`，与这里一致。`/x/v2/history/report` 是上报、`/x/v2/history/shadow` 是设置，都不读列表，所以**不加入 REST 白名单**。

## 4. 各改写点的定位方式和唯一性

| 改写点 | 真名入口 | 是否需要 DexKit | 锚点 | 6.10.0 唯一？ |
|---|---|---|---|---|
| gRPC 头 `ou30.f` | `kntr.base.moss.MossInterceptor$e`/`$d`（真名）→ 反射推出 `ou30` 和其 `(String, byte[])` 方法 | 否（备选：`"moss-common-headers"`） | `"moss-common-headers"` | 是（唯一类 `olm`） |
| REST `i4s.signQuery` | 无真名（`i4s` 在 `defpackage`） | **是** | 字符串 `"DefaultRequestIntercept"`；方法按 `(Map)→com.bilibili.nativelibrary.SignedQuery` | 是（类唯一；方法需在该类内取，全局有 3 个） |
| REST 取 URL `i4s.intercept(okhttp3.o)` | 无 | 是（同上的类） | 同上，按「`i4s` 内唯一实现 `okhttp3` 拦截方法的 `(混淆Request)→混淆Request` 方法」 | 是 |
| ktor `CommonParamsPluginKt` | `kntr.base.http.params.interceptor.CommonParamsPluginKt` | 否 | `"CommonParamsPlugin"` | 是 |
| 旧链路 `id40.d/e` | `com.bapis.bilibili.metadata.device.Device`（真名，只能看到 `Device$b.setMobiApp`） | 是 | `bmm`/`cmm`：字符串 `"x-bili-device-bin"`、`"x-bili-restriction-bin"` 等 | **不唯一**：`"x-bili-device-bin"` 在 `bmm`、`cmm`、`tzs` 三个类里；需配合「构造 `Device` 并 `setMobiApp`」的静态 `byte[]()` 方法才唯一（6.10.0 只有 `id40.d()`） |

## 5. 对 spec 未验证风险的回答

1. 「找不到同时拿得到服务名和方法名又能改写二进制头的真名入口」：真名入口确实**都不行**（见 §1.2），但**不必引入 DexKit 也能做**，用 `MossInterceptor$e/$d` 的真名反射推出 `ou30` 即可；REST 侧必须引入 DexKit（`i4s` 没有真名）。
2. access_key 与 `android_hd`：见 §1.3.1，改写 `PlayViewUnite` 和 `View/View` 的两条头后服务端正常响应。
3. 「找真名入口」：真名里只有 `MossInterceptor`、`CommonParamsPluginKt`、`LibBili`、`SignedQuery`、`Device`/`KDevice`/`Metadata`/`KMetadata`；它们能帮助定位，不能直接当改写点。

## 6. 给 #6/#7/#8 的建议

- #6（决策模块）：`mobi_app` 字段号 Device=4、Metadata=2；按 varint 解析所有字段，不要假设单字节长度；样本见 `app/src/test/resources/headers/`。
- #7（gRPC 接线）：只挂 `ou30.f`，用真名 `MossInterceptor$e/$d` 反射推出，找不到就记错误日志并跳过；`ou30.f` 执行在协程线程，hook 里不要阻塞、不要抛异常；key 不是两个 bin 头时直接 `proceed()`。不为旧链路挂点。
- #8（REST 接线和验收）：用 DexKit 以 `"DefaultRequestIntercept"` 找 `i4s`，同时挂 `intercept(okhttp3.o)`（用 ThreadLocal 存 URL）和 `signQuery(Map)`；不挂 `xm4`/`nn11`/`hc3.provideMobiApp`/ktor。验收看日志里请求确实发出且被改写，不只看界面。

## 7. 宿主更新后如何复现本调研

1. `scripts/device/dev.sh pull-apk <目录>`：拉取全部 split 并打印版本。
2. 从 `base.apk` 解出 `classes*.dex`，逐个用 jadx（1.5.7）反编译：`JAVA_OPTS=-Xmx3g jadx -j 4 --no-res -d out<N> classes<N>.dex`。
3. 在反编译结果里 grep 锚点：`"moss-common-headers"`、`MossInterceptor`、`"DefaultRequestIntercept"`、`"x-bili-device-bin"`，对照 §4 确认唯一性。
4. 真机取值用一次性 libxposed 探针。探针要用独立包名（如 `me.forever17.biliunseal.probe`），否则它的日志会混进正式模块的 LSPosed 日志里。查看日志：`dev.sh log-mark`，操作宿主，然后 `dev.sh log <正则>`。

## 8. 6.11.0 复核（2026-12-18）

对象：6.11.0（versionCode 9240200），同一台真机。模块代码未改。

- 锚点：`"moss-common-headers"`、`"DefaultRequestIntercept"`、`"KMethodDescriptor(packageName="`、`kntr/base/moss/MossInterceptor$d` 仍只出现在 `classes13.dex`，与 6.10.0 相同。
- 混淆名变化：gRPC 改写点 `ou30.f` 改为 `o240.f`；REST 改写点 `i4s.signQuery` 改为 `m9s.signQuery`。模块按形状和字符串定位，hook 照常安装。
- 真机：用 687 期（`BV1SimZzSEVs`）验证。日志确认下列请求都被改写：`Player/PlayViewUnite`、`reply.v2.Reply/SubjectDescription`、REST `/x/v2/space`、`History/HistoryTabV2`。稿件页、评论区和 UP 主投稿列表都正常显示。
- 未复核：`kntr.moss.metadata.use_kntr_device_metadata` 的语义（§1.4）。一元调用在 6.11.0 上仍被 `o240.f` 改写，所以这项不影响现有功能。

验收用的隐藏稿件会因过审而失效。686 期（`BV16eCRzSEyL`，§1.3.1 用过）在 6.11.0 发布时，关闭模块也能打开了。验收前先关闭模块，确认该稿件确实打不开，再开启模块测试。

## 9. REST 不再改写 `build`（2026-12-25）

§2.2 里 spec #4 规定的 `build=2001100` 已放弃，REST 只改 `mobi_app=android` 和 `channel=master`，`build` 保持宿主原值。

- 现象：部分 UP 主的空间（如 `3493114834585984`）头部正常，内容区显示「APP版本过低，请升级更新后查看」。
- 原因：`2001100` 照搬自 BiliTamer，对应 2.0.1，是 HD 版的旧版本号；配上粉版的 `mobi_app=android` 就成了极旧的粉版。国际版的 `build` 和粉版是同一套编号（6.11.0 为 9240200，粉版 9.24.0 为 9240300），不需要伪装。
- 真机（6.11.0）：改后该空间正常显示。空间 `1556651916` 的投稿列表，关闭模块时最新只到 686 期，开启模块时有 687–690 期，隐藏稿件仍然可见。
- 未验证：评论 REST（`/x/v2/reply`）。评论点赞和取消在界面上正常，但日志里没有出现评论 REST 的改写记录。

## 10. 隐藏动态（2026-12-26，6.11.0）

现象：转发动态在国际版里显示「由于存在违规信息,源动态已被驳回」，网页和其他客户端身份下源动态正常。

### 各页面实际调用的接口

真机探针记录：

| 页面 | 请求 |
|---|---|
| 动态详情 | gRPC `bilibili.app.dynamic.v2.Opus/OpusDetail` |
| 空间「动态」 | REST `https://api.bilibili.com/x/v2/dynamic/dyn/space` |
| 关注页「全部」/「视频」 | gRPC `bilibili.app.dynamic.v2.Dynamic/DynAll`、`DynVideo` |
| 关注页「最常访问」的单个 UP 主 | `DynAllPersonal`、`DynVideoPersonal` |

`DynTab`、`DynAllUpdOffset`、`DynVideoUpdOffset` 也会被调用，不返回动态内容，不改写。`DynDetail`、`DynSpace`、`RepostList` 没有观察到宿主调用；它们在 `android_i` 下同样漏隐藏动态（匿名请求对照），一并放行。

详情页的「赞和转发」调用 `Dynamic/ReactionList`，只列出用户，不含源动态，不改写。

### 动态用 `android`，不用 `android_hd`

`android_hd` 能取回隐藏动态，但会让列表丢掉「投稿了文章」类动态（`DynamicItem.card_type=8`）：真机关注页和匿名 `DynSpace` 都复现。`android` 两者都保留。

匿名调用 `DynSpace` 时，任何身份都会随机返回空列表（`bili-status-code` 仍为 0），空结果不能当证据，要重试到有内容再比较。

### 找当天的样本

稿件和动态会解封，本文里的所有 ID 都只是当时的记录。每次验收现找：

1. 对同一个 UP 主，分别以 `android_i` 和 `android` 匿名调用 `Dynamic/DynSpace`，取只出现在 `android` 一侧的动态 ID。
2. 用该 ID 以两种身份调用 `Dynamic/DynDetail`：`android_i` 返回错误（当时是 `4101152`）、`android` 返回 0，才是当天有效的样本。
3. 要隐藏稿件的样本时，从第 1 步的差异里取视频动态的 BV 号，在真机上关闭模块打开 `bilibili://video/<BV号>`，确认打不开，再开启模块测试。
4. 真机上按「旧版 → 新版 → 旧版」或「关 → 开 → 关」各看一次；关注页会持续更新，只有新版里有、前后两次都没有的动态才算数。
