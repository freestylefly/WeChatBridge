# WeChatBridge（微信流）Android

> **当前版本**：`1.0.0-beta2`（`versionCode = 2`）  
> **支持系统**：Android 8.0 ～ Android 16（`minSdk = 26`，`targetSdk = 35`，`compileSdk = 36`）  
> **安装包下载**：[蓝奏云直链](https://wwbsr.lanzout.com/b0umpq8mj)（提取密码：`向明`） · [GitHub Releases](https://github.com/freestylefly/WeChatBridge/releases)

微信流 Android 版承接微信原生分享，让你在手机上把群聊记录、图片、文件一步整理并投递给常用 AI 应用或本地知识库（Obsidian / 文件夹）。聊天记录始终 **100% 本地流转、绝不上传**；应用内更新采用 **腾讯 cnb.cool 主通道 + GitHub Releases / 蓝奏云兜底**，国内直连即可自动检测并校验 SHA-256 一键安装。

## 核心能力

- **微信原生分享接收**：在微信多选聊天记录 → 转发/更多 → 其他应用 → 选择「微信流」或「分批收集到微信流」，自动解析原生聊天 ZIP（含发言人、时间与图片附件）；同时支持文件、相册多图、链接与剪贴板收入。
- **分批收集**：超过单次转发上限时连续收多批，收齐后合并一次投递。
- **AI 与知识库投递**：支持投递到 ChatGPT、Claude、Gemini、元宝、豆包、千问、DeepSeek、飞书、语雀、Obsidian 以及任意本地文件夹（SAF 导出为 Markdown 与附件）。
- **场景提示词**：为不同群聊保存常用提示词，投递时一键附带。
- **悬浮边缘条 & 快捷设置磁贴**：在其他应用上方随时展开暂存清单，支持拖拽填入、一键复制，以及可选的无障碍「一键填入」输入框（仅填入不自动发送）。
- **双语界面**：完整支持简体中文与 English。

## 隐私与权限边界

APK 经过自动化脚本（`scripts/verify.sh --release`）与 `aapt2` 白名单校验，**不申请通用存储或 `QUERY_ALL_PACKAGES` 权限**，网络权限仅用于应用内检测与下载官方新版本：

| 权限 | 用途 | 是否必需 |
| --- | --- | --- |
| `INTERNET` | 仅用于从 cnb.cool / GitHub Releases 拉取更新清单与下载安装包（聊天记录绝不联网） | 自动更新 |
| `REQUEST_INSTALL_PACKAGES` | 应用内下载并通过 SHA-256 校验后调起系统安装器完成覆盖升级 | 自动更新 |
| `POST_NOTIFICATIONS` | 分批收集常驻通知与快捷投递通知（Android 13+ 运行时授权） | 可选 |
| `SYSTEM_ALERT_WINDOW` | 悬浮边缘条与暂存面板显示在其他应用上层 | 仅开启悬浮球时需要 |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` | 保持用户主动开启的悬浮边缘条不被系统回收 | 仅开启悬浮球时需要 |
| 无障碍服务（系统设置中手动开启） | 点击「填入」时将暂存内容写入当前应用输入框，绝不自动发送 | 可选 |

## 从源码构建与验证

环境要求：JDK 21（`verify.sh` 会自动探测 Zulu 21 / `JAVA_HOME`）与 Android SDK（`compileSdk = 36`）。

```bash
cd android

# 运行 :core 单测、:app 单测、debug 构建与 Manifest 权限检查
bash scripts/verify.sh

# 构建 release APK（R8 压缩混淆）、lintRelease 并用 aapt2 校验权限白名单
bash scripts/verify.sh --release
```

### Release 正式签名配置

1. 复制 `keystore.properties.example` 为 `keystore.properties`（已被 `.gitignore` 忽略，切勿入库）。
2. 填入你的 `.jks` 路径、别名与密码。
3. 运行 `bash scripts/verify.sh --release`，产物输出至 `app/build/outputs/apk/release/app-release.apk`。

> 未配置 `keystore.properties` 时，release 构建会退回使用 debug 签名，仅供本机测试，不可对外分发。

## 模块结构

```text
android/
├── core/                  # 纯 Kotlin/JVM 核心逻辑（ZIP 解析、批次合并、场景、Markdown 导出），全量单测
├── app/                   # Jetpack Compose UI、分享接收、投递编排、悬浮球、快捷磁贴与无障碍填入
├── scripts/               # verify.sh、真机 Intent 抓包与目标探测脚本
└── keystore.properties.example
```

更多设计、验收与上架说明见 `docs/design/android-*.zh-CN.md`。
