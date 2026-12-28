#!/usr/bin/env bash
# 一键打包并验证 Android 正式签名 Release APK，自动生成 cnb.cool / GitHub Releases 通用的
# android-latest.json（含 versionCode、SHA-256、文件大小与多通道兜底链接）和 .sha256 文件。
#
# 用法：
#   bash android/scripts/pack-cnb-release.sh
#   CNB_REPO=xiangming/WeChatBridge RELEASE_NOTES="..." bash android/scripts/pack-cnb-release.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

GRADLE_FILE="$ROOT/app/build.gradle.kts"
VERSION="${VERSION:-$(sed -nE 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' "$GRADLE_FILE" | head -n 1)}"
VERSION_CODE="${VERSION_CODE:-$(sed -nE 's/^[[:space:]]*versionCode[[:space:]]*=[[:space:]]*([0-9]+).*/\1/p' "$GRADLE_FILE" | head -n 1)}"
CNB_REPO="${CNB_REPO:-xiangming-ai/WeChatBridge}"
GITHUB_REPO="${GITHUB_REPO:-freestylefly/WeChatBridge}"
LANZOU_URL="${LANZOU_URL:-https://wwbsr.lanzout.com/b0umpq8mj}"
LANZOU_PWD="${LANZOU_PWD:-向明}"
TAG="${TAG:-v${VERSION}-android}"
RELEASE_NOTES="${RELEASE_NOTES:-新增国内高速通道（cnb.cool）自动检测更新与应用内一键下载安装，支持 SHA-256 校验，自动兜底 GitHub Releases 与蓝奏云。}"
OUT_DIR="${OUT_DIR:-$ROOT/build/cnb-release-v$VERSION}"

if [ -z "$VERSION" ] || [ -z "$VERSION_CODE" ]; then
    echo "FAIL: 无法从 $GRADLE_FILE 解析 versionName / versionCode" >&2
    exit 1
fi

bash "$ROOT/scripts/verify.sh" --release "-PcnbRepo=$CNB_REPO"

APK_SRC="$(find "$ROOT/app/build/outputs/apk/release" -name '*.apk' | head -n 1)"
if [ -z "$APK_SRC" ] || [ ! -f "$APK_SRC" ]; then
    echo "FAIL: 找不到构建产物 release APK" >&2
    exit 1
fi

mkdir -p "$OUT_DIR"
APK_NAME="WeChatBridge-${VERSION}-Android.apk"
APK_DST="$OUT_DIR/$APK_NAME"
MANIFEST_PATH="$OUT_DIR/android-latest.json"

cp -f "$APK_SRC" "$APK_DST"
(cd "$OUT_DIR" && shasum -a 256 "$APK_NAME" > "${APK_NAME}.sha256")

APK_SHA256="$(awk '{print $1}' "$APK_DST.sha256")"
APK_SIZE="$(stat -f%z "$APK_DST")"
PUBLISHED_AT="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"

python3 - "$MANIFEST_PATH" "$VERSION" "$VERSION_CODE" "$TAG" "$PUBLISHED_AT" \
    "$RELEASE_NOTES" "$APK_NAME" "$APK_SIZE" "$APK_SHA256" "$CNB_REPO" \
    "$GITHUB_REPO" "$LANZOU_URL" "$LANZOU_PWD" <<'PY'
import json, sys
(
    out_path, version, version_code, tag, published_at, notes,
    file_name, size, sha256, cnb_repo, github_repo, lanzou_url, lanzou_pwd
) = sys.argv[1:]
manifest = {
    "version": version,
    "versionCode": int(version_code),
    "platform": "android",
    "tag": tag,
    "publishedAt": published_at,
    "notes": notes,
    "fileName": file_name,
    "size": int(size),
    "sha256": sha256,
    "downloadUrl": f"https://cnb.cool/{cnb_repo}/-/releases/latest/download/{file_name}",
    "fallbackUrls": [
        f"https://github.com/{github_repo}/releases/latest/download/{file_name}"
    ],
    "lanzouUrl": lanzou_url,
    "lanzouPassword": lanzou_pwd,
}
with open(out_path, "w", encoding="utf-8") as f:
    json.dump(manifest, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY

echo "=== Android CNB Release 打包完成 ==="
echo "目录: $OUT_DIR"
echo "APK : $APK_DST ($APK_SIZE bytes, sha256=$APK_SHA256)"
echo "JSON: $MANIFEST_PATH"
