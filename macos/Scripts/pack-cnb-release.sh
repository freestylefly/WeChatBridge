#!/usr/bin/env bash
# 一键打包 macOS Universal 2 发布包，自动生成 cnb.cool / GitHub Releases 通用的
# macos-latest.json（含 SHA-256、文件大小与多通道兜底链接）及 ZIP 产物（INCLUDE_DMG=1 额外生成 DMG）。
#
# 用法：
#   bash macos/Scripts/pack-cnb-release.sh
#   CNB_REPO=xiangming/WeChatBridge RELEASE_NOTES="..." bash macos/Scripts/pack-cnb-release.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
REPO_ROOT="$(cd "$ROOT/.." && pwd)"
source "$ROOT/Scripts/share-slots.sh"

APP_INFO="$ROOT/Resources/Info.plist"
VERSION="${VERSION:-$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' "$APP_INFO")}"
BUILD_NUMBER="${BUILD_NUMBER:-$(/usr/libexec/PlistBuddy -c 'Print :CFBundleVersion' "$APP_INFO")}"
CNB_REPO="${CNB_REPO:-$(/usr/libexec/PlistBuddy -c 'Print :WBUpdateCNBRepo' "$APP_INFO" 2>/dev/null || echo 'xiangming-ai/WeChatBridge')}"
GITHUB_REPO="${GITHUB_REPO:-freestylefly/WeChatBridge}"
LANZOU_URL="${LANZOU_URL:-https://wwbsr.lanzout.com/b0umjur8h}"
LANZOU_PWD="${LANZOU_PWD:-向明}"
ARCHS="${ARCHS:-arm64 x86_64}"
RELEASE_NOTES="${RELEASE_NOTES:-接入国内高速通道（cnb.cool）应用内一键自动更新，支持 SHA-256 校验，并自动兜底 GitHub Releases 与蓝奏云。}"
OUT_DIR="${OUT_DIR:-$ROOT/dist/cnb-release-v$VERSION}"
TAG="${TAG:-v$VERSION}"

# Keep the existing CNB shared storage path during the signing transition.
export TEAM_ID=P89PUAA7AV
unset IDENTITY
APP_UPDATE_ONLY=1
if [ "${INCLUDE_DMG:-0}" = 1 ]; then APP_UPDATE_ONLY=0; fi
export APP_UPDATE_ONLY
VERSION="$VERSION" BUILD_NUMBER="$BUILD_NUMBER" ARCHS="$ARCHS" CNB_REPO="$CNB_REPO" \
    TAG="$TAG" NOTARIZE=1 GENERATE_APPCAST=0 STORAGE_MODE=shared \
    "$ROOT/Scripts/release.sh"
APP="$ROOT/dist/$APP_BUNDLE_NAME"
mkdir -p "$OUT_DIR"

ARCH_TAG="universal"
if [ "$ARCHS" = "arm64" ] || [ "$ARCHS" = "x86_64" ]; then
	ARCH_TAG="$ARCHS"
fi

ZIP_NAME="WeChatBridge-${VERSION}-macOS-${ARCH_TAG}.zip"
DMG_NAME="WeChatBridge-${VERSION}-macOS-${ARCH_TAG}.dmg"
ZIP_PATH="$OUT_DIR/$ZIP_NAME"
DMG_PATH="$OUT_DIR/$DMG_NAME"
MANIFEST_PATH="$OUT_DIR/macos-latest.json"

rm -f "$ZIP_PATH" "$ZIP_PATH.sha256" "$MANIFEST_PATH"

echo "packing $ZIP_PATH ..."
ditto -c -k --sequesterRsrc --keepParent "$APP" "$ZIP_PATH"
(cd "$OUT_DIR" && shasum -a 256 "$ZIP_NAME" > "${ZIP_NAME}.sha256")

if [ "$APP_UPDATE_ONLY" = 0 ]; then
    cp "$ROOT/dist/WeChatBridge-$VERSION.dmg" "$DMG_PATH"
    (cd "$OUT_DIR" && shasum -a 256 "$DMG_NAME" > "$DMG_NAME.sha256")
fi

ZIP_SHA256="$(awk '{print $1}' "$ZIP_PATH.sha256")"
ZIP_SIZE="$(stat -f%z "$ZIP_PATH")"
PUBLISHED_AT="$(date -u +"%Y-%m-%dT%H:%M:%SZ")"

python3 - "$MANIFEST_PATH" "$VERSION" "$BUILD_NUMBER" "$TAG" "$PUBLISHED_AT" \
	"$RELEASE_NOTES" "$ZIP_NAME" "$ZIP_SIZE" "$ZIP_SHA256" "$CNB_REPO" \
	"$GITHUB_REPO" "$LANZOU_URL" "$LANZOU_PWD" <<'PY'
import json, sys
(
    out_path, version, build, tag, published_at, notes,
    file_name, size, sha256, cnb_repo, github_repo, lanzou_url, lanzou_pwd
) = sys.argv[1:]
manifest = {
    "version": version,
    "build": int(build),
    "platform": "macos",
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

echo "=== macOS CNB Release 打包完成 ==="
echo "目录: $OUT_DIR"
echo "ZIP : $ZIP_PATH ($ZIP_SIZE bytes, sha256=$ZIP_SHA256)"
[ "$APP_UPDATE_ONLY" = 0 ] && echo "DMG : $DMG_PATH"
echo "JSON: $MANIFEST_PATH"
