#!/bin/bash
# 真机调试与验收。环境变量：ANDROID_SERIAL 选设备；OUT 截图目录（默认 build/device）。
set -euo pipefail
ADB=${ADB:-$(command -v adb.exe || command -v adb)}
OUT=${OUT:-$(git -C "$(dirname "$0")" rev-parse --show-toplevel)/build/device}
HOST=com.bilibili.app.in
MODULE=me.forever17.biliunseal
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
  dump)
    # 界面有动画或视频时 uiautomator 会失败；先删旧文件，避免读到上一次的界面
    for _ in 1 2 3; do
      x=$(sh_ 'rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; cat /sdcard/ui.xml 2>/dev/null' || true)
      if [ -n "$x" ]; then printf '%s\n' "$x"; exit; fi
    done
    echo "uiautomator 连续 3 次读不到界面，改用 shot 看截图" >&2; exit 1 ;;
  texts) "$0" dump | grep -o -E '(text|content-desc)="[^"]+"' | sort -u | head -"${2:-60}" ;;
  tap) sh_ input tap "$2" "$3" ;;
  tap-text)
    b=$("$0" dump | tr '>' '\n' | grep -E "(text|content-desc)=\"($2)\"" \
      | grep -oE 'bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | head -1 | tr -c '0-9\n' ' ' || true)
    [ -n "$b" ] || { echo "界面上没有匹配的文字：$2" >&2; exit 1; }
    read -r x1 y1 x2 y2 <<<"$b"
    "$0" tap $(( (x1 + x2) / 2 )) $(( (y1 + y2) / 2 )) ;;
  key) sh_ input keyevent "$2" ;;
  log-mark) l=$(lsposed_log); sh_ "su -c 'wc -l < $l'" > "$MARK" ;;
  log) l=$(lsposed_log); sh_ "su -c 'cat $l'" | tail -n +$(( $(cat "$MARK" 2>/dev/null || echo 0) + 1 )) | grep -a -E "${2:-BiliUnseal}" ;;
  probe)
    "$0" log 'PROBE ' | sed 's/.*PROBE //' | sort -u \
      || { echo "没有探测记录：确认装的是 -Pprobe 构建，且 log-mark 之后操作过页面" >&2; exit 1; } ;;
  install)
    apk=${2:-app/build/outputs/apk/release/app-release.apk}
    # 不经过 a()：后台函数的 $! 是子 shell，超时后杀不到 adb
    "$ADB" ${ANDROID_SERIAL:+-s "$ANDROID_SERIAL"} install -r "$(winpath "$apk")" >"$OUT/install.log" 2>&1 & pid=$!
    hinted=
    for ((i = 0; i < 60; i++)); do
      kill -0 $pid 2>/dev/null || break
      if [ -z "$hinted" ] && sh_ dumpsys window | grep mCurrentFocus | grep -q PlayProtect; then
        hinted=1
        echo "Play Protect 弹窗挡住了安装，在手机上选择，或另开终端执行：$0 tap-text \"Don.*t send\"（不上传 APK）" >&2
      fi
      sleep 2
    done
    if kill -0 $pid 2>/dev/null; then kill $pid; echo "安装超过 2 分钟未完成，已中止" >&2; exit 1; fi
    wait $pid || { cat "$OUT/install.log" >&2; exit 1; }
    want=$(shasum -a 256 "$apk" | cut -d' ' -f1)
    got=$(sh_ "sha256sum \$(pm path $MODULE | sed 's/^package://')" | cut -d' ' -f1)
    [ "$want" = "$got" ] || { echo "手机上的 APK 与 $apk 不一致" >&2; exit 1; }
    echo "已安装 ${apk}，重启国际版后生效" ;;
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
  tap-text <正则>    点击文字或描述完整匹配的第一个控件
  log-mark           记下 LSPosed 模块日志当前行数
  log [正则]         显示 log-mark 之后匹配的模块日志行（默认 BiliUnseal）
  probe              显示 log-mark 之后页面实际调用的接口及是否改写（需 -Pprobe 构建）
  install [apk]      覆盖安装模块并核对哈希
  lsposed            打开 LSPosed 管理器并截图；日志里没有「hook 安装成功」时用来检查模块是否启用
  pull-apk <目录>    拉取宿主全部 split APK 并打印版本
EOF
     exit 1 ;;
esac
