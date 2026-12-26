#!/bin/bash
# 真机调试与验收。环境变量：ANDROID_SERIAL 选设备；OUT 截图目录（默认 build/device）。
set -euo pipefail
ADB=${ADB:-$(command -v adb.exe || command -v adb)}
OUT=${OUT:-$(git -C "$(dirname "$0")" rev-parse --show-toplevel)/build/device}
HOST=com.bilibili.app.in
MARK=$OUT/.logmark
a() { "$ADB" ${ANDROID_SERIAL:+-s "$ANDROID_SERIAL"} "$@"; }
sh_() { a shell "$@" | tr -d '\r'; }
# WSL 下的 adb.exe 只认 Windows 路径
winpath() { [[ $ADB == *.exe ]] && wslpath -w "$1" || echo "$1"; }
lsposed_log() { sh_ "su -c 'ls -t /data/adb/lspd/log/modules_*.log | head -1'"; }
mkdir -p "$OUT"

case "${1:-}" in
  shot) a exec-out screencap -p > "$OUT/$2.png"; echo "$OUT/$2.png" ;;
  stop) sh_ am force-stop $HOST ;;
  open) sh_ am start -a android.intent.action.VIEW -d "$2" $HOST >/dev/null ;;
  launch) sh_ monkey -p $HOST -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 ;;
  dump) sh_ uiautomator dump /sdcard/ui.xml >/dev/null; a exec-out cat /sdcard/ui.xml | tr -d '\r' ;;
  texts) "$0" dump | grep -o -E '(text|content-desc)="[^"]+"' | sort -u | head -"${2:-60}" ;;
  tap) sh_ input tap "$2" "$3" ;;
  key) sh_ input keyevent "$2" ;;
  log-mark) l=$(lsposed_log); sh_ "su -c 'wc -l < $l'" > "$MARK" ;;
  log) l=$(lsposed_log); sh_ "su -c 'cat $l'" | tail -n +$(( $(cat "$MARK" 2>/dev/null || echo 0) + 1 )) | grep -a -E "${2:-BiliUnseal}" ;;
  install)
    a install -r "$(winpath "${2:-app/build/outputs/apk/release/app-release.apk}")" | tail -1
    # 覆盖安装后 LSPosed 会把模块置为禁用；管理器界面不暴露无障碍树，只能看截图后用 tap 点开关
    "$0" lsposed ;;
  lsposed)
    sh_ am start -a android.intent.action.MAIN -c org.lsposed.manager.LAUNCH_MANAGER -n com.android.shell/.BugreportWarningActivity >/dev/null || true
    sleep 3; "$0" shot lsposed ;;
  pull-apk)
    mkdir -p "$2"
    for p in $(sh_ pm path $HOST | sed 's/^package://'); do a pull "$p" "$(winpath "$2")/" >/dev/null; done
    sh_ "dumpsys package $HOST | grep -m2 -E 'versionName|versionCode'" ;;
  *) cat <<'EOF'
用法: dev.sh <命令>
  shot <名字>       截图到 $OUT/<名字>.png
  stop | launch      强制停止 / 启动国际版
  open <uri>         打开深链接，如 bilibili://video/<BV号>、bilibili://following/detail/<动态id>
  dump | texts [n]   uiautomator 界面树 / 其中的文字
  tap <x> <y> | key <keycode>
  log-mark           记下 LSPosed 模块日志当前行数
  log [正则]         显示 log-mark 之后匹配的模块日志行（默认 BiliUnseal）
  install [apk]      覆盖安装模块并打开 LSPosed 管理器截图（需手动 tap 重新启用）
  lsposed            打开 LSPosed 管理器并截图
  pull-apk <目录>    拉取宿主全部 split APK 并打印版本
EOF
     exit 1 ;;
esac
