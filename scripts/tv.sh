#!/usr/bin/env bash
# 真机测试用：tv.sh install|allow|proxy|import|speed|report <设备> [地址]
set -euo pipefail
cd "$(dirname "$0")/.."
command=${1:?install / allow / proxy / import / speed / report}
device=${2:?设备，例如 192.168.1.20:5555}
app=net.meowx.tv
tv() { "${ADB:-adb}" -s "$device" "$@"; }
case $command in
    install) tv install -r app/build/outputs/apk/release/app-release.apk ;;
    allow) tv shell appops set $app ACTIVATE_VPN allow ;;
    # 本机代理模式要自动设系统代理时用
    proxy) tv shell pm grant $app android.permission.WRITE_SECURE_SETTINGS ;;
    # 要在电视上按一下「导入」。adb shell 会把参数再交给电视上的 sh 解析一次，地址里的 & 要包起来
    import) tv shell am start -n $app/.MainActivity --es url "'${3:?订阅地址}'" ;;
    # 改用自己的测速文件。要公网地址：局域网不进隧道，测出来的是直连
    speed) tv shell am start -n $app/.MainActivity --es speed "'${3:?测速文件地址，明文 HTTP}'" ;;
    report)
        out="report-$(tv shell getprop ro.product.model | tr -dc 'A-Za-z0-9_-')-$(date +%m%d-%H%M).txt"
        {
            for key in ro.product.manufacturer ro.product.model ro.build.version.release ro.build.version.sdk ro.product.cpu.abilist ro.board.platform ro.config.low_ram; do
                echo "$key = $(tv shell getprop $key | tr -d '\r')"
            done
            echo; echo "== 处理器"; tv shell cat /proc/cpuinfo
            echo; echo "== 内存"; tv shell head -5 /proc/meminfo
            echo; echo "== 内核进程"; tv shell dumpsys meminfo $app:core
            # 有的老系统 dumpsys 全报 0，直接读 /proc
            echo "（下面的 VmRSS 含约 50 MB 与别的 App 共用的系统库，实际占用以「保活记录」里的峰值为准）"
            pid=$( { tv shell ps -A; tv shell ps; } 2>/dev/null | tr -d '\r' | awk -v n="$app:core" '$NF == n { print $2; exit }')
            [ -n "$pid" ] && tv shell cat /proc/$pid/status | grep -E 'VmHWM|VmRSS|VmSwap|Threads'
            echo; echo "== 被系统杀掉的记录"; tv shell "logcat -d -b events | grep -E 'am_(kill|proc_died|low_memory)' | grep $app" || true
            echo; echo "== 日志"; tv shell "logcat -d -s MeowXTV:V AndroidRuntime:E DEBUG:E" | tail -300
        } >"$out" 2>&1
        echo "$out" ;;
    *) echo "不认识：$command" >&2; exit 1 ;;
esac
