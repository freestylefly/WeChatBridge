#!/usr/bin/env bash
set -euo pipefail

# 探测已连接安卓手机上各 App 接收分享的能力矩阵

ADB_BIN="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
if [ ! -x "$ADB_BIN" ] && command -v adb >/dev/null 2>&1; then
    ADB_BIN="$(command -v adb)"
fi

if [ ! -x "$ADB_BIN" ]; then
    echo "Error: adb not found (checked \$ADB and ~/Library/Android/sdk/platform-tools/adb)." >&2
    exit 1
fi

if ! "$ADB_BIN" get-state >/dev/null 2>&1; then
    echo "Error: no Android device connected or device unauthorized." >&2
    exit 1
fi

DEFAULT_PACKAGES=(
    "com.openai.chatgpt"
    "com.anthropic.claude"
    "com.google.android.apps.bard"
    "com.tencent.hunyuan.app.chat"
    "com.larus.nova"
    "com.aliyun.tongyi"
    "com.deepseek.chat"
    "md.obsidian"
    "com.ss.android.lark"
    "com.yuque.mobile.android.app"
    "com.miui.notes"
    "com.quark.browser"
    "com.tencent.mm"
)

EXTRA_PACKAGES=()
SHOW_ALL=false

while [ $# -gt 0 ]; do
    case "$1" in
        -p)
            shift
            if [ $# -gt 0 ]; then
                EXTRA_PACKAGES+=("$1")
            else
                echo "Error: -p requires a package name" >&2
                exit 1
            fi
            ;;
        --all)
            SHOW_ALL=true
            ;;
        -h|--help)
            echo "Usage: $0 [-p <package>] [--all]"
            exit 0
            ;;
        *)
            echo "Error: Unknown argument: $1" >&2
            exit 1
            ;;
    esac
    shift
done

TMP_DIR="$(mktemp -d /tmp/probe_targets.XXXXXX)"
trap 'rm -rf "$TMP_DIR"' EXIT

# 获取已安装包列表（只读）
"$ADB_BIN" shell pm list packages | tr -d '\r' | sed 's/^package://' > "$TMP_DIR/installed_packages.txt"

# 获取设备型号与日期（只读）
DEVICE_MODEL="$("$ADB_BIN" shell getprop ro.product.model | tr -d '\r')"
DATE_STR="$(date +%Y-%m-%d)"

ACTIONS=(
    "android.intent.action.SEND"
    "android.intent.action.SEND_MULTIPLE"
)

MIMES=(
    "application/zip"
    "application/octet-stream"
    "text/plain"
    "text/markdown"
    "application/pdf"
    "image/jpeg"
    "image/*"
    "video/mp4"
    "*/*"
)

mkdir -p "$TMP_DIR/hits" "$TMP_DIR/acts"
: > "$TMP_DIR/discovered_packages.txt"

# 运行探测（只读）
col_idx=0
for act in "${ACTIONS[@]}"; do
    for mime in "${MIMES[@]}"; do
        col_file="$TMP_DIR/hits/$col_idx.txt"
        : > "$col_file"

        raw_output="$("$ADB_BIN" shell cmd package query-activities --brief -a "$act" -t "$mime" | tr -d '\r')"
        echo "$raw_output" | awk '/^[[:space:]]+[a-zA-Z0-9._]+\/[a-zA-Z0-9._]+$/ {print $1}' > "$TMP_DIR/current_targets.txt"
        
        while read -r target; do
            [ -z "$target" ] && continue
            pkg="${target%%/*}"
            echo "$pkg" >> "$col_file"
            echo "$pkg" >> "$TMP_DIR/discovered_packages.txt"
            echo "$target" >> "$TMP_DIR/acts/$pkg.txt"
        done < "$TMP_DIR/current_targets.txt"

        col_idx=$((col_idx + 1))
    done
done

# 确定要展示的包名列表并保持去重
TARGET_PACKAGES=()

# 先添加默认包
for p in "${DEFAULT_PACKAGES[@]}"; do
    TARGET_PACKAGES+=("$p")
done

# 追加 -p 指定的包（处理 bash 3.2 set -u 空数组兼容）
if [ "${#EXTRA_PACKAGES[@]}" -gt 0 ]; then
    for p in "${EXTRA_PACKAGES[@]}"; do
        already_present=false
        for existing in "${TARGET_PACKAGES[@]}"; do
            if [ "$existing" = "$p" ]; then
                already_present=true
                break
            fi
        done
        if [ "$already_present" = false ]; then
            TARGET_PACKAGES+=("$p")
        fi
    done
fi

# 如果指定了 --all，追加探测过程中发现的所有包
if [ "$SHOW_ALL" = true ]; then
    sort -u "$TMP_DIR/discovered_packages.txt" > "$TMP_DIR/unique_discovered.txt"
    while read -r p; do
        [ -z "$p" ] && continue
        already_present=false
        for existing in "${TARGET_PACKAGES[@]}"; do
            if [ "$existing" = "$p" ]; then
                already_present=true
                break
            fi
        done
        if [ "$already_present" = false ]; then
            TARGET_PACKAGES+=("$p")
        fi
    done < "$TMP_DIR/unique_discovered.txt"
fi

get_friendly_name() {
    case "$1" in
        com.openai.chatgpt) echo "ChatGPT" ;;
        com.anthropic.claude) echo "Claude" ;;
        com.google.android.apps.bard) echo "Gemini" ;;
        com.tencent.hunyuan.app.chat) echo "腾讯元宝" ;;
        com.larus.nova) echo "豆包" ;;
        com.aliyun.tongyi) echo "千问" ;;
        com.deepseek.chat) echo "DeepSeek" ;;
        md.obsidian) echo "Obsidian" ;;
        com.ss.android.lark) echo "飞书" ;;
        com.yuque.mobile.android.app) echo "语雀" ;;
        com.miui.notes) echo "小米便签" ;;
        com.quark.browser) echo "夸克浏览器" ;;
        com.tencent.mm) echo "微信" ;;
        *) echo "" ;;
    esac
}

get_display_name() {
    local pkg="$1"
    local friendly
    friendly="$(get_friendly_name "$pkg")"
    local is_installed=true
    if ! grep -Fxq "$pkg" "$TMP_DIR/installed_packages.txt" 2>/dev/null; then
        is_installed=false
    fi

    local display="$pkg"
    if [ -n "$friendly" ]; then
        display="$pkg ($friendly)"
    fi
    if [ "$is_installed" = false ]; then
        display="$display [未安装]"
    fi
    echo "$display"
}

# 1. 先一行注释说明设备型号和日期
echo "<!-- 设备型号: ${DEVICE_MODEL} | 日期: ${DATE_STR} -->"
echo ""

# 2. 输出矩阵表格
# 构建表头
header_row="| 包名"
separator_row="| :---"

for act in "${ACTIONS[@]}"; do
    act_label="${act##*.}"
    for mime in "${MIMES[@]}"; do
        header_row="$header_row | ${act_label}: ${mime}"
        separator_row="$separator_row | :---:"
    done
done
header_row="$header_row |"
separator_row="$separator_row |"

echo "$header_row"
echo "$separator_row"

# 构建每一行
for pkg in "${TARGET_PACKAGES[@]}"; do
    display="$(get_display_name "$pkg")"
    row="| $display"
    
    col_idx=0
    for act in "${ACTIONS[@]}"; do
        for mime in "${MIMES[@]}"; do
            col_file="$TMP_DIR/hits/$col_idx.txt"
            if [ -f "$col_file" ] && grep -Fxq "$pkg" "$col_file" 2>/dev/null; then
                row="$row | ✅"
            else
                row="$row | —"
            fi
            col_idx=$((col_idx + 1))
        done
    done
    row="$row |"
    echo "$row"
done

echo ""

# 3. 列出每个包接收用的 Activity 名
echo "### 接收 Activity 列表"
echo ""

for pkg in "${TARGET_PACKAGES[@]}"; do
    friendly="$(get_friendly_name "$pkg")"
    base_name="$pkg"
    if [ -n "$friendly" ]; then
        base_name="$pkg ($friendly)"
    fi

    acts_file="$TMP_DIR/acts/$pkg.txt"
    if ! grep -Fxq "$pkg" "$TMP_DIR/installed_packages.txt" 2>/dev/null; then
        echo "- **${base_name}**: 未安装"
    elif [ -f "$acts_file" ] && [ -s "$acts_file" ]; then
        echo "- **${base_name}**:"
        sort -u "$acts_file" > "$TMP_DIR/acts_sorted.txt"
        while read -r act_name; do
            [ -z "$act_name" ] && continue
            echo "  - \`${act_name}\`"
        done < "$TMP_DIR/acts_sorted.txt"
    else
        echo "- **${base_name}**: 无匹配接收 Activity"
    fi
done
