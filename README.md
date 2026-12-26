# BiliUnseal

让 Bilibili 国际版（`com.bilibili.app.in`）能打开隐藏稿件、显示隐藏动态的 LSPosed 模块。

## 前提条件

- 已 root，并装有支持 libxposed API 101 及以上的 LSPosed
- 设备为 arm64-v8a，Android 12L（API 32）及以上
- 已安装国际版。模块版本号的前三位即已验证的国际版版本，其他版本不保证可用；第四位是模块自身的修订号

## 安装与使用

1. 从 Release 下载 `BiliUnseal-v<版本>.apk` 并安装。
2. 在 LSPosed 管理器中启用 BiliUnseal，作用域会自动设为国际版。
3. 强制停止国际版后重新打开，隐藏稿件和隐藏动态即可正常查看。
