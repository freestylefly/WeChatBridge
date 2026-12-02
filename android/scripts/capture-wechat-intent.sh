#!/usr/bin/env bash
# 真机验收用：只读地记录别的 App 发给微信流的 Intent（action / MIME / data / 来源），
# 以及微信流发出去的分享。不点击、不改设置。用法：bash scripts/capture-wechat-intent.sh [设备序列号]
set -euo pipefail
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
SERIAL="${1:-470419f0}"
"$ADB" -s "$SERIAL" logcat -c
echo "开始记录（Ctrl-C 结束）…"
"$ADB" -s "$SERIAL" logcat -v time ActivityTaskManager:I ActivityManager:I AndroidRuntime:E '*:S' \
  | grep --line-buffered -E 'wechatbridge|FATAL|AndroidRuntime' \
  | sed -E 's/(dat=content:\/\/[^/ ]+)\/[^ }]*/\1\/…/g'
