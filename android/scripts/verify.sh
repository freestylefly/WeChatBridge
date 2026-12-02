#!/usr/bin/env bash
# 一键验证：:core 单测 + :app debug 构建 + 合并后的 Manifest 不含 INTERNET 权限。
# 可选 --release：再构建 release APK（R8）并跑 lintRelease，用 aapt2 检查 APK 权限只在白名单内：
# POST_NOTIFICATIONS（收集 / 快捷投递通知），SYSTEM_ALERT_WINDOW + FOREGROUND_SERVICE +
# FOREGROUND_SERVICE_SPECIAL_USE（悬浮球，第九批有意加入），外加 AndroidX 自动加的本应用 signature 级
# DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION。INTERNET 等其余权限一律不允许。
# 其余参数原样传给 gradlew（例如 --offline）。
set -euo pipefail

RELEASE=0
GRADLE_ARGS=()
for arg in "$@"; do
    if [[ "$arg" == "--release" ]]; then
        RELEASE=1
    else
        GRADLE_ARGS+=("$arg")
    fi
done

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

JDK21_DEFAULT="/Library/Java/JavaVirtualMachines/zulu-21.jdk/Contents/Home"
if [[ -n "${WECHATBRIDGE_JAVA_HOME:-}" ]]; then
    export JAVA_HOME="$WECHATBRIDGE_JAVA_HOME"
elif [[ -d "$JDK21_DEFAULT" ]]; then
    export JAVA_HOME="$JDK21_DEFAULT"
elif [[ -x /usr/libexec/java_home ]] && /usr/libexec/java_home -v 21 >/dev/null 2>&1; then
    export JAVA_HOME="$(/usr/libexec/java_home -v 21)"
fi
echo "JAVA_HOME=${JAVA_HOME:-<unset>}"

# :core 是纯 JVM 模块，lint 不检查它在 Android 上缺哪些 Java API。
# Stream.toList()（Java 16）在 Android 13 上不存在，会 NoSuchMethodError 闪退。
if grep -rnE '(stream|Stream|Files\.(list|walk)).*[)}]\.toList\(\)' core/src/main app/src/main; then
    echo "FAIL: 用 .collect(Collectors.toList()) 代替 java.util.stream.Stream.toList()" >&2
    exit 1
fi

./gradlew --no-daemon :core:test :app:testDebugUnitTest :app:assembleDebug ${GRADLE_ARGS[@]+"${GRADLE_ARGS[@]}"}

MERGED="app/build/intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml"
if [[ ! -f "$MERGED" ]]; then
    MERGED="$(find app/build/intermediates -path '*debug*' -name AndroidManifest.xml -path '*merged_manifest*' | head -n 1)"
fi
if [[ -z "$MERGED" || ! -f "$MERGED" ]]; then
    echo "FAIL: 找不到合并后的 Manifest" >&2
    exit 1
fi
if grep -q 'android.permission.INTERNET' "$MERGED"; then
    echo "FAIL: 合并后的 Manifest 含 INTERNET 权限：$MERGED" >&2
    grep -n 'android.permission.INTERNET' "$MERGED" >&2
    exit 1
fi
echo "OK: 合并后的 Manifest 不含 INTERNET（${MERGED}）"
echo "OK: :core:test 与 :app:assembleDebug 通过"

if [[ "$RELEASE" -eq 1 ]]; then
    ./gradlew --no-daemon :app:assembleRelease :app:lintRelease ${GRADLE_ARGS[@]+"${GRADLE_ARGS[@]}"}

    APK="$(find app/build/outputs/apk/release -name '*.apk' | head -n 1)"
    if [[ -z "$APK" ]]; then
        echo "FAIL: 找不到 release APK" >&2
        exit 1
    fi

    SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    if [[ -z "$SDK" && -f local.properties ]]; then
        SDK="$(sed -n 's/^sdk\.dir=//p' local.properties | head -n 1)"
    fi
    [[ -z "$SDK" ]] && SDK="$HOME/Library/Android/sdk"
    AAPT2="$(ls -d "$SDK"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -n 1)"
    if [[ -z "$AAPT2" || ! -x "$AAPT2" ]]; then
        echo "FAIL: 找不到 build-tools/aapt2（SDK=$SDK）" >&2
        exit 1
    fi

    DUMP="$("$AAPT2" dump permissions "$APK")"
    PKG="$(printf '%s\n' "$DUMP" | sed -n 's/^package: //p' | head -n 1)"
    # 悬浮球（第九批）有意加入后三项；仍然不允许 INTERNET。
    ALLOWED=(
        "android.permission.POST_NOTIFICATIONS"
        "android.permission.SYSTEM_ALERT_WINDOW"
        "android.permission.FOREGROUND_SERVICE"
        "android.permission.FOREGROUND_SERVICE_SPECIAL_USE"
        "$PKG.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
    )
    BAD=0
    while IFS= read -r perm; do
        [[ -z "$perm" ]] && continue
        ok=0
        for a in "${ALLOWED[@]}"; do [[ "$perm" == "$a" ]] && ok=1; done
        if [[ "$ok" -eq 0 ]]; then
            echo "FAIL: release APK 含不允许的权限：$perm" >&2
            BAD=1
        fi
    done < <(printf '%s\n' "$DUMP" | sed -n "s/^uses-permission: name='\([^']*\)'.*/\1/p")
    if [[ "$BAD" -ne 0 ]]; then
        printf '%s\n' "$DUMP" >&2
        exit 1
    fi
    echo "OK: release APK 权限只有 POST_NOTIFICATIONS、SYSTEM_ALERT_WINDOW、FOREGROUND_SERVICE、FOREGROUND_SERVICE_SPECIAL_USE（悬浮球）及本应用内部的 DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION，无 INTERNET（${APK}）"
    echo "OK: :app:assembleRelease 与 :app:lintRelease 通过"
fi
