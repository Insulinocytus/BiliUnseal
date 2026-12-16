# 请求头字节样本

来源：国际版 6.10.0（versionCode 9220200）真机（OnePlus CPH2653）上，在 `kntr.base.moss` 的 `ou30.f(String, byte[])` 处用一次性 LSPosed 探针抓取的 `View/View` 调用实际头字节（#5，调研文档 `docs/research/0005-rewrite-points-6.10.0.md`）。

脱敏：`access_key`（metadata 字段 1）、`buvid`、`fp`/`fp_local`/`fp_remote`、`guest_id` 已替换为等长假值；其余字段（`mobi_app`、`build`、`channel`、品牌、型号、版本号等）保持真实，字段顺序和长度前缀与真机一致（metadata 字段 1 长 220，长度前缀为两字节 `dc 01`）。

- `x-bili-device-bin.android_i.hex`、`x-bili-metadata-bin.android_i.hex`：宿主原始输出（十六进制文本，一行）。
- `*.android_hd.hex`：只把 `mobi_app` 改成 `android_hd` 后的期望输出（由原样本按字段号替换生成，不是抓取值）。
- `rest-common-params.properties`：REST 签名前公共参数的真机观测值（不含 `access_key`、`buvid` 等）。
