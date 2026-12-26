---
name: release
description: 发版 BiliUnseal：升版本、打 tag，并在 Forgejo 和 GitHub 两边发 Release。用于用户说「发版」「release」或适配新宿主版本后要发布时。
---

# 发版

一次发版 = 同一个 tag、同一份说明、同一个 APK，**同时**出现在 Forgejo 和 GitHub 两边。Forgejo 是主仓（remote `origin`），GitHub 是镜像（remote `github`）。

Forgejo 的推送镜像每 8 小时才同步一次 GitHub，而且只同步 ref，不同步 Release。所以两边都由你推送、都由你发 Release。

## 1. 升版本并提交

- `app/build.gradle.kts`：`versionName` 设为宿主版本（如 `6.11.0`，`dev.sh pull-apk` 会打印宿主版本），`versionCode` 加 1。宿主版本没变、只改模块时，加第四位修订号，从 1 递增（如 `6.11.0.1`）；不要原地替换已发布的版本。
- 签名用 `~/.config/android/release.p12`，密码来自 fnox 的 `ANDROID_KEYSTORE_PASSWORD`。本机没有 keystore 时恢复：`fnox get ANDROID_KEYSTORE_B64 | base64 -d > ~/.config/android/release.p12`。
- 用 eval `commit` 提交，subject 形如 `build: 适配国际版 <版本>，versionName 改为 <版本>`；只改模块时用 `build: versionName 改为 <版本>`。
- 提交后跑 `fnox exec -- ./gradlew :app:testDebugUnitTest :app:assembleRelease`。APK 在 `app/build/outputs/apk/release/app-release.apk`。失败就修复、提交、重新构建。

完成标准：工作区干净，HEAD 含版本提交，测试通过，APK 在 HEAD 提交之后构建，且同目录 `output-metadata.json` 的 `versionName` 恰为 `<版本>`（带 `-probe` 的是探测版）。

## 2. 打 tag 并推两边

tag 是 `v<versionName>`，轻量 tag，打在 HEAD 上：

```sh
git tag v$V
git push origin main v$V
git push github main v$V
```

完成标准：`git ls-remote origin` 和 `git ls-remote github` 都有 `refs/tags/v$V`，且都指向同一提交。

## 3. 写 Release 说明

照上一个版本的格式写：一句话概述、`## 内容`、`## 安装`。上一个版本的说明从 Forgejo 取：`curl … $API/releases/tags/<上一个 tag> | jq -r .body`。

说明只写本次实测过的事实。没验证过的兼容性（例如「旧宿主版本仍可用」）不写。

## 4. 两边发 Release

```sh
export FORGEJO_TOKEN=$(fnox get FORGEJO_TOKEN)
API=https://git.forever17.me/api/v1/repos/insulin/BiliUnseal
APK=$(mktemp -d)/BiliUnseal-v$V.apk
cp app/build/outputs/apk/release/app-release.apk "$APK"

# Forgejo
id=$(curl -sS --fail-with-body -H "Authorization: token $FORGEJO_TOKEN" -H 'Content-Type: application/json' \
  -X POST $API/releases -d "$(jq -n --arg t v$V --arg b "$BODY" '{tag_name:$t, name:$t, body:$b}')" | jq .id)
curl -sS --fail-with-body -H "Authorization: token $FORGEJO_TOKEN" \
  -X POST "$API/releases/$id/assets?name=BiliUnseal-v$V.apk" -F attachment=@"$APK"

# GitHub
gh release create v$V -R Insulinocytus/BiliUnseal --verify-tag --title v$V --notes "$BODY" --latest "$APK"
```

附件名固定为 `BiliUnseal-v<版本>.apk`。GitHub 用文件名作附件名，所以先复制改名再上传。

完成标准：两边 Release 都存在，说明相同，附件同名；两边附件的 sha256 都等于本地 APK 的 sha256。最后向用户报两个 Release 链接。

## 补发

某个 tag 只在 Forgejo 有 Release 时，从 Forgejo 取说明和附件（`browser_download_url`）原样发到 GitHub，不要重新构建。旧版本补发时用 `--latest=false`。
