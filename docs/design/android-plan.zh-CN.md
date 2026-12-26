# 微信流 Android 版 · 功能规划与开发任务拆解

> 日期：2026-11-24
> 状态：规划稿。**入口方案取决于一项尚未完成的真机实测（§0.3），其余部分可先开工。**
> 参照文档：[iOS 功能点确认](ios-feature-baseline.zh-CN.md) · [iOS 中转站第一版设计](ios-relay-v1.zh-CN.md) · [iOS 开发技术文档](ios-dev-spec.zh-CN.md) · [iOS 档期](ios-schedule.zh-CN.md) · [iOS 验收记录](ios-验收记录.zh-CN.md) · [分批收集设计](batch-collection.md) · [Windows / macOS 对齐](../../windows/docs/MACOS_PARITY.zh-CN.md)
> 代码位置：全部放在仓库 `android/` 目录下，不改 `macos/`、`ios/`、`windows/`。

图例：✅ 可直接做　🟡 需改造或有条件　❌ 做不了或不做　❓ 需真机实测

---

## 0. 结论与产品形态

### 0.1 一句话

微信里把聊天记录交给「微信流」→ 进入**中转站**（收）→ 看得懂的卡片与详情、可合并多批（存）→ 选目标和场景，**一步直达**指定 App 或写入 Obsidian / 文件夹（投）。对方不收 ZIP 时自动改发 `聊天记录.txt` 加图片。

和 iOS 版是同一个“收 → 存 → 投”模型；Android 版多出来的价值在“投”：能用显式 Intent 直接打开指定 App，不用再过一次系统分享面板，也能把任意已装 App 加成自定义目标。

### 0.2 产品红线（与 Mac / iOS 一致，不因平台能力更强而放松）

- 不读取微信数据库，不解密微信数据，不注入微信进程，不扫描微信的私有目录或 `Android/data/com.tencent.mm`。
- 不自动发送微信消息。微信只作为“来源”；不把微信、企业微信列为内置投递目标。
- 只处理用户**主动**交给微信流的内容（分享、用其他应用打开、用户自己选的文件）。
- 默认不联网。v1 的 Manifest **不声明 `INTERNET` 权限**，这一点可以直接写进隐私政策和商店描述。
- 不使用 AccessibilityService 读取微信界面，不使用 NotificationListenerService 抓取微信通知（§7.2 单列）。
- 原始文件不改写：不往 `聊天记录.txt` 里插提示词；单份导出原样逐字节发出。

### 0.3 最关键的未确认点

**Android 微信 8.0.80 多选聊天记录后，是否能像 iOS / Mac 那样把聊天记录导出成 ZIP 交给其他 App。** 用户正在真机实测。本规划按两种结果分别给出入口方案（§2.1），并把这项实测排在 M0 第一位（任务 A0.1），作为是否继续投入的闸门：

- **情况 A（能导出 ZIP）**：直接复用 iOS 中转站模型，解析器、能力表、合并逻辑一一对应，产品价值完整。
- **情况 B（不能）**：产品退化为“通用素材中转 + 场景提示词 + 一步直达投递”，核心卖点（看懂聊天记录的发言人、时间、群）大幅削弱，需要用户决定是否继续（§8 问题 1）。

无论 A 还是 B，§3 的架构、`:core` 的 Kotlin 移植、“存”和“投”两段都不变；变的只有接收入口和首次引导文案。所以 M0 实测未出结果时，`:core` 移植和骨架可以先做。

### 0.4 与 iOS / Mac 的差异

| 维度 | macOS | iOS | Android（本规划） |
|---|---|---|---|
| 入口 | 12 个分享扩展 | 分享扩展（存入、收集） | 1 个接收 Activity，2 个可开关的入口别名（存入、分批收集）；入口形态待 A0.1 |
| 投到 Agent | 激活目标并自动粘贴（辅助功能） | 系统分享面板，用户再点一次 | **显式 Intent 直达目标 App**；系统选择器作兜底 |
| 自定义目标 | 按 bundle id 添加任意 App | 做不了 | ✅ 枚举能接收分享的已装 App |
| 提示词 | 自动粘贴 | 剪贴板 + 分享文本 | `EXTRA_TEXT` + 剪贴板双通道 |
| 群名识别 | 屏幕录制 OCR | 发言人指纹 | 发言人指纹 + 手动选择（不做 OCR、不读界面） |
| 分批收集提示 | 浮条 | 收据卡 + Live Activity | 收据卡 + 常驻通知（不申请悬浮窗） |
| 写知识库 | 直接写磁盘 | 安全作用域书签 | SAF 目录树持久授权 |
| 进程模型 | 扩展 + 主 App + App Group | 同左，扩展内存受限 | 单进程单私有目录，无扩展内存限制，无需跨进程信号 |
| 技能 / 云端 | 有 | v1 不做 | v1 不做 |

---

## 1. 功能逐项对照

### 1.1 入口与接收

| Mac 功能 | iOS 现状 | Android | Android 方案 |
|---|---|---|---|
| 微信转发菜单 12 个入口 | 已做：存入 + 收集两个扩展 | 🟡❓ | 1 个 `ShareReceiverActivity`，通过 `activity-alias` 暴露「存入微信流」「分批收集到微信流」两个入口；别名可在设置里用 `setComponentEnabledSetting` 开关（对应 Mac 的“启用 / 关闭入口”）。其余 10 个动作改成应用内选择（同 Windows / iOS 思路）。入口是否出现在微信里取决于 A0.1 |
| 接收 ZIP / 文件型附件（最多 32 项，恢复原名） | 已做 | ✅❓ | 接收 `ACTION_SEND`、`ACTION_SEND_MULTIPLE`、`ACTION_VIEW`；用 `ContentResolver` 流式复制，文件名取 `OpenableColumns.DISPLAY_NAME`，经 `DisplayName.sanitize`；上限 32 项 |
| 原子批次 Staging → Ready | 已做（App Group） | ✅ | 私有目录 `filesDir/inbox/{staging,ready}`，同卷 `rename` 原子提交；清单 JSON 与 Mac / iOS 同 schema |
| 一次性 intent、90 秒过期 | 改成“快速投递”通知 | 🟡 | 不需要：Android 接收和投递在同一进程。保留“存入后一步投给上次目标”的快速投递（通知或收据卡按钮） |
| 微信原生 ZIP / TXT 解析 | 已做，复用 Core | ✅❓ | 用 Kotlin 重写 `WeChatNativeArchive`、`WeChatTranscriptRecord`、`WeChatBatchInsights`（§3.4）。前提是 Android 微信导出的格式与 iOS / Mac 一致，待 A0.1 抓样本确认 |
| 单条文本导出（只有 `·` 标题行） | 已做，显示为「文本」卡片 | ✅ | 同 iOS：聊天记录 / 普通文本 / 无文本三种卡片 |
| 分享进来的链接存成笔记 | 已做（`ShareOrigin`） | ✅ | 接收 `text/plain` 的 `EXTRA_TEXT`，存成一条文本笔记；情况 B 下这是主要入口之一 |

### 1.2 交付到目标

| Mac 功能 | iOS 现状 | Android | Android 方案 |
|---|---|---|---|
| 发给 Codex / Claude / 豆包 / 千问 / WorkBuddy / WeSight / DeepSeek，激活并自动粘贴 | 分享面板 + “请选择 XX”提示 | ✅❓ | 显式 Intent（`setClassName`）直达；每个 App 收什么由 `TargetProfile` 决定（§3.6）。ChatGPT、Claude、Gemini、元宝已有声明数据；豆包、千问、DeepSeek、WorkBuddy 需补装实测 |
| 先贴提示词再贴文件（`PastePlan`） | 剪贴板 + 分享文本 | 🟡❓ | `EXTRA_TEXT` 随附件一起传 + 同时写剪贴板；目标是否把 `EXTRA_TEXT` 填进输入框逐个实测，丢弃时提示“提示词已复制，长按粘贴” |
| 自动粘贴（辅助功能） | 做不了 | ❌（默认不做） | 见 §7.2。v1 不做；不申请辅助功能 |
| 沉淀到 Obsidian | 已做（书签） | ✅❓ | SAF `ACTION_OPEN_DOCUMENT_TREE` + `takePersistableUriPermission`；笔记生成用移植的 `ObsidianNote`。Obsidian Android 未安装，需补装实测 |
| 保存到文件夹 | 已做 | ✅ | 同上，另一份目录树授权 |
| 复制到剪贴板 | 降级为复制提示词 | 🟡 | 复制提示词文本；另提供“复制聊天文本”。带 URI 的 `ClipData` 多数 App 不接受粘贴，不作为主路径 |
| 发送到自定义 App | 做不了 | ✅ | `<queries>` 声明 `ACTION_SEND` / `ACTION_SEND_MULTIPLE` 后用 `queryIntentActivities` 枚举；用户勾选加入目标网格，按包名 + Activity 保存；格式默认 ZIP，可改 |
| 目标选择面板、最近使用优先 | 已做 | ✅ | 移植 `TargetProfile.arranged`（顺序、隐藏、格式覆盖、最近使用置顶） |
| 终端类目标只贴路径 | 不适用 | ❌ | 不适用 |
| TXT + 图片合成 PDF（iOS 的 `TranscriptPDF`） | 已做 | 🟡 | 放 M4 可选项：对“只收单个文件”的目标有用，用 `PdfDocument` 实现；先看 A3.7 实测是否需要 |

### 1.3 分批收集

| Mac 功能 | iOS 现状 | Android | Android 方案 |
|---|---|---|---|
| 连续多批，统一选目标和场景交付 | 已做 | ✅ | 移植 `BatchCollectionLedger`；合并 TXT 用移植的 `TranscriptMerge`（按时间、去重、同分钟保持原顺序） |
| 浮条（首尾消息参考） | 收据卡 + Live Activity | 🟡 | 收据卡显示首尾消息；收集进行中显示一条常驻通知「收集中 · N 批」，按钮「完成并投递」「放弃」。不申请 `SYSTEM_ALERT_WINDOW` |
| 记录页恢复、冻结交付、失败重试 | 已做 | ✅ | 逻辑移植，界面重写 |

### 1.4 场景

| Mac 功能 | iOS 现状 | Android | Android 方案 |
|---|---|---|---|
| 场景模型、官方场景、我的场景、JSON 导入导出 | 已做 | ✅ | 移植 `Scene.swift`；JSON 与 Mac / iOS 互通；导入导出走 SAF 文件选择器 |
| 一个群绑定多个候选场景、按群自动匹配 | 发言人指纹 | 🟡 | `GroupFingerprint.match`（至少 2 个发言人，阈值 0.7）；识别不出时手动选群 |
| `⌃⌥1–9` 快捷选场景 | 不做 | ❌ | 投递面板里点选 |
| 场景提示词渲染（含上次总结时间） | 已做（`skills: nil`） | ✅ | 移植 `ScenePrompt.render`，不带技能段 |

### 1.5 技能与云端

| Mac 功能 | iOS 现状 | Android | Android 方案 |
|---|---|---|---|
| 安装 SKILL.md 到 Agent 目录 | 不做 | ❌ | 沙盒隔离，做不了 |
| 技能 ZIP 导出 | v1 不做 | 🟡 | v1 不做；以后可作为一种“投递内容” |
| 内置技能本地执行、`wcb` CLI | 不做 | ❌ | 手机上没有本地 Agent |
| 云端账号、积分、审批 | v1 不做 | ❌（v1） | v1 不做，且 v1 不声明联网权限 |

### 1.6 记录、设置与系统集成

| Mac 功能 | iOS 现状 | Android | Android 方案 |
|---|---|---|---|
| 记录（状态、重发、删除、清空、保留时长） | 已做 | ✅ | 状态：未投递 / 已投递到 X / 投递失败；默认保留 7 天，收集中的批次不清理 |
| 在 Finder 中显示 | 导出到文件 App | 🟡 | 「导出到文件夹」（SAF）或「用其他应用打开原始 ZIP」 |
| 启用 / 关闭每个入口 | 不适用 | ✅ | 开关两个入口别名 |
| 登录启动、Dock、菜单栏 | 不适用 | ❌ | 不适用 |
| 权限页（辅助功能、录屏） | 不适用 | ❌ | 只有通知权限（可选）和目录授权（可选） |
| 三步首次引导 | 已做 | ✅ | 内容按情况 A / B 分两套文案 |
| 交付通知 / Toast | 已做 | ✅ | Snackbar；后台用通知 |
| 中英文 | v1 仅中文 | 🟡 | v1 中文；字符串全部进资源文件，英文放 M4 |
| 诊断日志（脱敏） | 已做 | ✅ | 移植 `DiagnosticsLog` 思路：只记类型、大小、错误码，不记聊天内容和文件名 |

### 1.7 分发与更新

| Mac 功能 | iOS 现状 | Android | Android 方案 |
|---|---|---|---|
| 签名、公证、DMG、Homebrew | TestFlight | 🟡 | 先出自签 release APK（官网 / GitHub Releases 侧载）；商店上架单独评估（§7.3） |
| Sparkle 更新 | App Store | ❌（v1） | v1 无应用内更新（没有联网权限）。关于页显示版本号和官网地址文字 |

---

## 2. 用户流程（收 / 存 / 投）

### 2.1 收：两种入口情况

#### 情况 A：微信能把聊天记录导出为 ZIP

```
微信 · 多选聊天记录 ─▶ 转发 / 更多 ─▶ 其他应用（或“用其他应用打开”）─▶ 微信的应用列表或系统选择器 ─▶ 微信流
                                                                                  │
                              ShareReceiverActivity（半透明、不进最近任务）          ▼
        ① 读取 Intent：ACTION_SEND（EXTRA_STREAM）/ ACTION_SEND_MULTIPLE / ACTION_VIEW（data）
        ② 逐个 content:// 流式复制到 Staging（原名、原字节；不整包读进内存）
        ③ 原子提交到 Ready
        ④ 解析摘要：消息数、发言人、首尾时间、附件数；发言人指纹识别群
        ⑤ 底部收据卡：「已存入中转站 · 86 条消息 · 3 个附件」
           [完成]（2 秒后自动消失）　[投给 ChatGPT]（上次目标）　[加入收集「XX群」]
```

要点：

- 微信给的 `content://` 读权限只在接收 Activity 存活期间有效，所以**必须在该 Activity 内复制完再结束**，不能把 URI 交给后台任务晚点读。
- 微信是走 `ACTION_SEND` 还是 `ACTION_VIEW`、MIME 是 `application/zip` 还是 `application/octet-stream` 或 `*/*`，由 A0.1 抓 Intent 确定；Manifest 先把这几种都声明上，确定后收窄。
- 从「分批收集到微信流」别名进入时，直接追加到当前收集，收据卡显示「已收集 N 批」和首尾消息。
- 和 iOS 的差别：接收方不是内存受限的扩展，收据卡上可以直接放“投给上次目标”的按钮，一步完成收 + 投。

#### 情况 B：微信不能导出聊天记录 ZIP

逐项评估备选入口。**B 方案下没有任何一条能同时保住“多条消息 + 发言人 + 时间 + 附件”，只能组合使用。**

| # | 备选入口 | 可行性 | 拿到什么 | 体验 | 结论 |
|---|---|---|---|---|---|
| B1 | 聊天里的**文件消息** → 长按或打开 →「用其他应用打开」→ 微信流（`ACTION_VIEW`） | ✅（文件消息有此入口，待实测确认 MIME） | 单个文件原件；若该文件本身是其他端导出的聊天记录 ZIP，则完整解析 | 一次一个文件 | **做**。同时支持“跨端接力”：在 Mac / iOS 微信导出 ZIP 发到文件传输助手，手机上用微信流打开 |
| B2 | 多选 → 收藏 → 在收藏里转成笔记 → 分享 / 导出 | ❓ 需实测收藏笔记是否有“用其他应用打开”或导出文件 | 可能是图片或笔记文本，发言人和时间是否保留未知 | 4–5 步 | 实测后定；有文本导出才做 |
| B3 | 长按单条消息 → 复制 → 回微信流点「从剪贴板收入」 | ✅（Android 10+ 只有前台 App 能读剪贴板，所以必须由用户点一下） | 单条纯文本，无发言人、无时间 | 多条要反复切换 | **做**，定位为“收一段长文字”，不宣传为聊天记录导出 |
| B4 | 系统长截屏 / 多张截图 → 分享图片到微信流 | ✅（系统相册分享） | 图片；发言人和时间只在图里 | 截图本身费事 | **做“图片直投”**：不做 OCR，直接把图片投给多模态 Agent，由对方读图。端侧 OCR 重建发言人和时间准确率低、要引入模型体积，v1 不做 |
| B5 | 多选 → 更多 → 邮件 | ❓ 需实测 8.0.80 是否还有此入口 | 若有，邮件正文含发言人和时间 | 需要邮件 App 作中介 | 实测后定；仅当能把邮件 App 换成微信流（`ACTION_SEND` / `SENDTO`）才有意义 |
| B6 | 选中文字 → 系统文本选择菜单（`ACTION_PROCESS_TEXT`） | ❓ 微信多用自绘菜单，可能不出现 | 选中的纯文本 | 一步 | 成本很低（多声明一个 intent-filter），实测能出现就做 |
| B7 | 微信“聊天记录迁移与备份”产物 | ❌ | 加密数据 | — | **不做**，触碰“不解密”红线 |
| B8 | AccessibilityService 读取微信界面文字 | 技术上可行 | 屏幕上可见的消息 | 自动化程度高 | **默认不做**（§7.2） |
| B9 | NotificationListenerService 收集微信通知 | 技术上可行 | 新到消息摘要 | 无感 | **不做**：不是用户主动分享，属于持续监听 |

B 情况下的产品形态：中转站收的是“文件 / 文本 / 图片”三类素材，卡片退化为通用样式（文件名、文本前两行、缩略图）；“投”的能力不变。首次引导改成教 B1、B3、B4 三种用法。是否值得继续，需要用户决定（§8 问题 1）。

**无论 A 还是 B 都做的通用入口**：`ACTION_SEND` 收文本、图片、任意文件；`ACTION_VIEW` 收 `.zip`、`.txt`；主界面「导入文件」按钮（SAF `ACTION_OPEN_DOCUMENT`，无需存储权限）。这些让开发和测试不依赖微信，也让情况 A 下的用户能收别的东西。

### 2.2 存：中转站

- 每批一张卡片：群名或参与者、前两条消息摘要、`N 条消息 · N 个附件`、时间范围、状态。非聊天记录的批次显示为「文本」或「文件」卡片。
- 点进卡片是聊天详情：按发言人和时间排列，图片内联；`[链接]`、`[视频号]` 渲染成可点卡片；不认识的方括号占位原样显示，不丢消息。
- 筛选：全部 / 未投递 / 收集中。长按进入多选，可合并投递或删除；删除有 5 秒撤销。
- 数据全部来自 `聊天记录.txt` 和解压出的媒体；解压在首次打开详情时进行，结果放缓存目录。

### 2.3 投：选目标、选场景、发出去

```
卡片 ─▶ [投递] ─▶ 投递面板（底部弹层）
                   ├─ 目标网格：ChatGPT / Claude / Gemini / 元宝 / 豆包 / 千问 / … / Obsidian / 文件夹 / 自定义 / 其他 App
                   │    未安装的内置目标置灰并标「未安装」
                   ├─ 场景：群绑定的候选场景优先；可不带场景
                   ├─ 预览：将发出的内容（ZIP，或 TXT + N 张图）、未随附的文件、提示词；可切换格式
                   └─ [发送]
                        ├─ App 目标：提示词写剪贴板 → 生成投递包（缓存目录）→ FileProvider URI
                        │            → 显式 Intent 直达目标 App；附件超过 maxAttachments 时分组，回到微信流后点「继续发送第 2/3 组」
                        ├─ 其他 App：`Intent.createChooser`（系统选择器）
                        └─ Obsidian / 文件夹：写入已授权目录树 → Snackbar「已保存」+「打开」
```

- “已投递”的判定：`startActivity` 没抛异常即记为「已交给 XX」。Android 拿不到对方是否真的收下，文案用“已交给”而不是“已送达”。
- 显式 Intent 失败（`ActivityNotFoundException`、`SecurityException`、组件改名）时自动降级：先 `setPackage` 让系统在该 App 内解析，再不行弹系统选择器，并把失败原因写入诊断。
- 目标 App 升级后可能改 Activity 名：保存组件名的同时每次投递前用 `queryIntentActivities` 重新解析，以解析结果为准。

---

## 3. 技术架构

### 3.1 技术选型

| 项 | 选择 | 理由 |
|---|---|---|
| 语言 / UI | Kotlin + Jetpack Compose + Material 3 | 与 iOS 的 SwiftUI 结构一一对应；单 Activity + Navigation Compose |
| minSdk | **26（Android 8.0）** | `java.time` 原生可用（聊天时间解析不需要脱糖）；通知渠道（收集通知必需）；`java.nio.file`（原子移动、`O_EXCL` 语义）；自适应图标。相比 28 多覆盖少量老设备，而 28 新增的能力（`ImageDecoder` 等）本项目用不到。低于 26 需要脱糖和通知兼容分支，不值 |
| compileSdk / targetSdk | compileSdk 36；targetSdk 35 起步，上架前按商店当期要求调整 | 开发机已有 platform 36、build-tools 36；测试机 Android 13 |
| JDK / 构建 | JDK 21 运行 Gradle，字节码目标 17；Gradle Wrapper 入库，版本目录 `gradle/libs.versions.toml` | 开发机无全局 gradle |
| 序列化 | kotlinx.serialization（JSON） | 清单、场景、账本要与 Mac / iOS 的 JSON 字段互通；`:core` 不依赖 Android |
| 偏好 | DataStore（Preferences） | 目标顺序、隐藏、格式覆盖、保留天数等 |
| 图片 | Coil | 详情页内联图片、缩略图 |
| 依赖注入 | 手写 `AppContainer` | 规模小，不引入 Hilt / KSP |
| 异步 | Coroutines + Flow | — |
| 测试 | `:core` 用 JUnit 5 纯 JVM；`:app` 少量 Robolectric / 仪器测试 | 核心逻辑不启动模拟器就能验证 |

### 3.2 模块划分

```
android/
├── settings.gradle.kts  build.gradle.kts  gradle.properties  gradlew  gradle/
├── scripts/                     verify.sh（一键验证）、probe-targets.sh（ADB 矩阵）、capture-wechat-intent.sh
├── core/                        :core —— 纯 Kotlin/JVM，不依赖 android.*，全部可单测
│   └── src/main/kotlin/com/xiangming/wechatbridge/core/
│       ├── archive/             WeChatArchive.kt  ZipDirectory.kt  ZipNameDecoder.kt
│       ├── transcript/          TranscriptRecord.kt  TranscriptMerge.kt  MessageToken.kt  BatchInsights.kt
│       ├── inbox/               Inbox.kt  BatchStaging.kt  BatchManifest.kt  InboxReader.kt  BatchState.kt
│       ├── collection/          BatchCollection.kt
│       ├── scene/               Scene.kt  SceneSettings.kt  SceneResolver.kt  GroupFingerprint.kt  ScenePrompt.kt
│       ├── note/                ObsidianNote.kt  NoteDelivery.kt  TreeWriter.kt（接口）
│       ├── deliver/             TargetProfile.kt  DeliveryFormat.kt  DeliveryPlanner.kt
│       ├── summary/             RelaySummary.kt
│       └── util/                DisplayName.kt  ByteFormat.kt  HistoryLabel.kt  Diagnostics.kt
│   └── src/test/                单测；resources 直接引用 ../../ios/Tests/Fixtures 与 macos 夹具（不复制）
└── app/                         :app —— Android 应用
    └── src/main/
        ├── AndroidManifest.xml
        ├── kotlin/com/xiangming/wechatbridge/
        │   ├── App.kt  MainActivity.kt  AppContainer.kt  AppNav.kt
        │   ├── receive/         ShareReceiverActivity.kt  UriImporter.kt  ReceiptSheet.kt
        │   ├── data/            RelayStore.kt  Preferences.kt  SummaryCache.kt
        │   ├── deliver/         IntentDispatcher.kt  TargetResolver.kt  ShareFileProvider.kt  PromptClipboard.kt  DeliverViewModel.kt
        │   ├── saf/             TreeStore.kt  SafTreeWriter.kt
        │   ├── notify/          CollectNotification.kt  QuickDeliverNotification.kt
        │   └── ui/              theme/  relay/  detail/  deliver/  scenes/  settings/  onboarding/
        └── res/values/          strings_common.xml  strings_relay.xml  strings_detail.xml  strings_deliver.xml
                                 strings_scenes.xml  strings_settings.xml  strings_onboarding.xml  strings_receive.xml
    └── src/debug/               ProbeActivity.kt（仅 debug 包：ADB 驱动的投递探针）
```

**不单独建 `:share` 模块。** iOS / Mac 需要独立扩展 target 是因为扩展是另一个进程、有内存上限；Android 的接收方只是同一 App 里的一个 Activity，拆模块只会增加构建复杂度。接收代码集中在 `app/receive/` 包内即可。

`:core` 与 `:app` 的边界：凡是能用“文件 + 字节 + 字符串”表达的逻辑都在 `:core`；`Context`、`Uri`、`Intent`、SAF 只出现在 `:app`。写目录树通过 `:core` 里的 `TreeWriter` 接口抽象，`:app` 提供 SAF 实现，单测用内存或临时目录实现。

字符串资源**按功能拆文件**，导航、容器、主题由骨架任务一次性建好并预留全部路由和占位页——目的是让并行任务不改同一个文件（§5）。

### 3.3 存储

```
<filesDir>/inbox/
├── staging/<batchUUID>/…            接收中；启动时清理 30 分钟以上的残留
├── ready/<batchUUID>/
│   ├── manifest.json                BatchManifest（schemaVersion 1，字段与 Mac / iOS 相同）
│   ├── state.json                   BatchState：outcome、targetName、chatName、sceneID、sceneName
│   └── items/<原文件名>
├── collections.json                 BatchCollectionLedger
└── diagnostics/                     最近 20 条，脱敏
<filesDir>/scenes.json  group-memories.json
<cacheDir>/extracted/<batchUUID>/    详情页解压结果（可随时重建）
<cacheDir>/deliveries/<uuid>/        投递包；投递结束或下次启动时清理；FileProvider 只暴露这个目录
<cacheDir>/summaries/<batchUUID>.json 卡片摘要缓存
```

**用 JSON 清单 + 文件树，不用 Room。** 理由：

1. 批次本身就是目录，“目录存在且有 manifest”即事实；再建一份数据库索引会出现两个事实来源，需要处理不一致。
2. 原子性靠同卷 `rename`（Staging → Ready），这是 Mac / iOS 已验证过的模型，移植而不是重新设计。
3. 数据量小：默认保留 7 天，量级是几十到几百批；启动时全量扫描加摘要缓存足够。
4. `:core` 保持纯 JVM、可单测；Room 会把存储逻辑拉进 `:app` 并引入 KSP。
5. 清单 schema 与 Mac / iOS 一致，将来做跨端同步或导入不需要转换。

如果以后记录量上到几千批或要做全文搜索，再加一层 Room 作为**可重建的索引**，不改变文件树是事实来源这一点。

不使用外部存储，不申请任何存储权限。应用备份规则里排除 `inbox/`（聊天内容不进云备份）。

### 3.4 ZIP 解析（`:core/archive`）

把 `WeChatNativeArchive.swift` 的“只读、失败即关闭”语义完整移植，**自己解析中央目录，不用 `java.util.zip.ZipFile` / `ZipInputStream`**：

- 条目名：微信写的是 UTF-8 字节，但**没有设置通用标志位第 11 位**。解码顺序：先用严格 UTF-8（`CodingErrorAction.REPORT`）；失败再试 GBK（Android 微信可能用不同的打包库，待 A0.1 样本确认）；都失败则整包拒绝。**不能**用宽松解码把非法字节替换成 `?`——那会让 `聊天记录.txt` 和媒体目录名对不上。`ZipFile` 在 Android 上对名字的处理不可控（非法名直接抛异常、无法指定回退），所以不用。
- 输入用 `FileChannel` 随机读，不把整个 ZIP 读进堆（Android 堆上限远小于 Mac 的 `mappedIfSafe`）；解压用 `java.util.zip.Inflater(nowrap = true)` + `CRC32`，64 KB 缓冲流式写出。
- 保留全部校验：EOCD 位置与注释长度一致、不支持分卷与 ZIP64、条目数 1–1000、展开总量 ≤ 1 GiB、拒绝加密（标志位 0）、压缩方法只收 0 和 8、条目偏移必须在中央目录之前、名字不重复、大小与 CRC 必须匹配、TXT ≤ 16 MiB 才读入内存。
- 解压路径校验：拒绝空段、`.`、`..`、反斜杠、冒号、控制字符；拒绝大小写或 Unicode 归一化后相同的别名；只接受普通文件和目录（Unix 模式位）；目标目录必须为空；用 `CREATE_NEW` 写文件，不跟随符号链接。
- TXT 选择规则同 Swift：优先名为 `聊天记录.txt` 的条目，否则取解析出记录数最多的；解析不出记录也保留为“普通文本”。
- 记录解析：正则 `(?m)^·([^\n]+)\n(\d{4}年\d{1,2}月\d{1,2}日 \d{2}:\d{2})\n`，首条必须在偏移 0；先把 `\r\n` 归一成 `\n` 并去掉 BOM；时间用 `java.time` 按调用方传入的 `ZoneId` 解析。

验收以夹具为准（§3.8），并补三份 Android 专用夹具：名字为 GBK 的 ZIP、带 UTF-8 标志位的 ZIP、含数据描述符（标志位 3）的 ZIP。

### 3.5 对外分享（FileProvider 与 Intent）

- `ShareFileProvider`：authority `${applicationId}.share`，`paths` 只含 `<cache-path name="deliveries" path="deliveries/"/>`。发出去的永远是**副本**，不暴露 `inbox/` 下的原件。
- 单文件：`ACTION_SEND` + `EXTRA_STREAM` + `type` 取该文件 MIME。多文件：`ACTION_SEND_MULTIPLE` + `ArrayList<Uri>`；`type` 取公共 MIME（全是图片用 `image/*`，混合用 `*/*`）。
- 两种都必须设置 `ClipData`（把全部 URI 放进去）并加 `FLAG_GRANT_READ_URI_PERMISSION`，否则多文件时只有第一个 URI 被授权。
- 提示词：`EXTRA_TEXT` 放提示词；同时 `ClipboardManager.setPrimaryClip`。内联文本不超过约 100 KB，避免 Binder 事务超限；超过则只走文件。
- 定向：首选 `setClassName(pkg, activity)`；降级 `setPackage(pkg)`；兜底 `Intent.createChooser`。
- 包可见性：Manifest `<queries>` 声明 `ACTION_SEND`（`*/*`）、`ACTION_SEND_MULTIPLE`（`*/*`）以及 `obsidian` scheme。**不申请 `QUERY_ALL_PACKAGES`**（Google Play 会拒）。
- 从通知发起的快速投递：通知的 `PendingIntent` 必须直接指向自家 Activity，再由该 Activity 启动目标 App（Android 12 起禁止通知经广播或服务“蹦床”启动界面）。
- 小米 HyperOS 可能在跨应用启动时弹“允许微信流打开 XX”的关联启动确认，或需要“后台弹出界面”权限——列入实测（E7）。

### 3.6 目标能力表 `TargetProfile`（Android 版）

```kotlin
enum class DeliveryFormat { ARCHIVE, TRANSCRIPT_AND_IMAGES, TRANSCRIPT_ONLY, INLINE_TEXT, KNOWLEDGE_NOTE, FOLDER }
enum class Evidence { VERIFIED, DECLARED, REFUSED, UNKNOWN }     // 真机实测 / 仅 intent-filter 声明 / 实测拒收 / 未测
enum class PromptChannel { EXTRA_TEXT, CLIPBOARD, BOTH }

data class TargetProfile(
    val id: String,                       // "chatgpt" "claude" "gemini" "yuanbao" "doubao" …；自定义目标为 "custom:<pkg>"
    val displayName: String,
    val packageNames: List<String>,       // 同一 App 的多个包名（国内版 / 国际版）
    val sendActivity: String?,            // ACTION_SEND 的接收 Activity；null 表示只 setPackage
    val formats: List<DeliveryFormat>,    // 按优先级排列；第一个为默认，其余为降级链
    val accepts: Map<String, Evidence>,   // "zip" "text" "image" "octet" "multiImage" "mixedMultiple" "textWithStream"
    val maxAttachments: Int?,             // null = 未知上限；1 = 一次只能一个
    val promptChannel: PromptChannel,
)
```

和 iOS 版的差别：多了包名、接收 Activity、证据等级和降级链；`hint`（“请在下一屏选择 XX”）只在走系统选择器时使用。`arranged`（顺序、隐藏、格式覆盖、最近使用置顶）照搬 iOS。

**真机 intent-filter 声明数据**（小米 10 Pro，Android 13，HyperOS 1.0；`adb shell cmd package query-activities`，2026-11-24）。**这只说明对方声明了能接，不说明能读懂 ZIP 内容，也不说明会保留 `EXTRA_TEXT`——表里一律标「声明支持，待实测」。**

| 目标 | 包名 / 接收 Activity | ZIP | text/plain | image/jpeg | octet-stream | 多图（SEND_MULTIPLE image/*） | 默认格式 → 降级 | 状态 |
|---|---|---|---|---|---|---|---|---|
| ChatGPT | `com.openai.chatgpt` / `.MainActivity` | 声明 | 声明 | 声明 | 声明 | 声明 | **ZIP** → TXT + 图片 | 声明支持，待实测（iOS 实测收 ZIP 附件；模型能否读到内容待测） |
| Claude | `com.anthropic.claude` / `.deeplink.DeepLinkActivity` | 声明 | 声明 | 声明 | 未声明 | 声明 | **ZIP** → TXT + 图片 → 仅 TXT | 声明支持，待实测。接收方是通用 DeepLink 入口，实测读不到 ZIP 内容就把默认改为 TXT + 图片 |
| Gemini | `com.google.android.apps.bard` / `.shellapp.BardEntryPointActivity` | **不收** | 声明 | 声明 | — | 声明 | **TXT + 图片** → 内联文本 + 多图 | 声明支持，待实测（TXT 文件与图片混发是否匹配其过滤器未知） |
| 腾讯元宝 | `com.tencent.hunyuan.app.chat` / `.biz.openfile.ExternalOpeFileActivity` | **不收** | 声明 | 声明 | 声明 | **不支持** | **仅 TXT**（单文件，`maxAttachments = 1`）；图片逐张追加 | 声明支持，待实测 |
| 飞书 | `com.ss.android.lark` / `.share.impl.systemshare.ShareActivity` | 声明 | 声明 | 声明 | 声明 | 声明 | **ZIP** | 声明支持，待实测（发到会话或云文档，属协作类目标） |
| 语雀 | 包名待补 / `.share.ContentShareActivity` | **不收** | 声明 | 声明 | — | 声明 | **TXT + 图片** → 内联文本 | 声明支持，待实测 |
| 小米笔记 | 包名待补 | **不收** | 声明 | 声明 | — | — | **内联文本** | 声明支持，待实测 |
| 夸克 | 包名待补 | 声明 | 声明 | — | — | — | **ZIP** | 声明支持，待实测 |
| QQ、Telegram、LocalSend、百度网盘、小米云盘 | — | 声明 | — | — | — | — | **ZIP**（不内置，用户可加为自定义目标） | 声明支持 |
| 微信、企业微信 | — | 声明 | — | — | — | — | 不内置（红线：微信只作来源） | — |
| 豆包 | 待补装 | ❓ | ❓ | ❓ | ❓ | ❓ | 暂按 iOS 结论：**仅 TXT**，提示词走剪贴板 | 未安装，待实测 |
| 千问 | 待补装 | ❓ | ❓ | ❓ | ❓ | ❓ | 暂按 iOS 结论：**仅 TXT**，提示词走剪贴板 | 未安装，待实测 |
| DeepSeek | 待补装 | ❓ | ❓ | ❓ | ❓ | ❓ | **TXT + 图片**（未测目标走最保守路线） | 未安装，待实测 |
| WorkBuddy | 是否有 Android 版待查 | ❓ | — | — | — | — | — | 待查 |
| Obsidian | `md.obsidian`（待补装） | — | — | — | — | — | **写入库目录**（SAF，不走 Intent） | 未安装，待实测 |
| 文件夹 | — | — | — | — | — | — | **写入目录**（SAF） | ✅ 系统能力 |
| 其他 App | 系统选择器 | — | — | — | — | — | **ZIP**，可切换 | ✅ |

默认格式的判定规则（写进 `TargetProfile.builtIn` 的注释，实测后只改表不改规则）：

1. 有真机实测结论的，以实测为准。
2. 只有声明的：声明收 ZIP → 默认 ZIP，但降级链里必须有 TXT 路线，预览里提供一键切换。
3. 声明不收 ZIP 的：收多图 → TXT + 图片；不收多图 → 仅 TXT。
4. 未安装、未测的：沿用 iOS 实测结论；iOS 也没测的走 TXT + 图片。
5. `mixedMultiple`（TXT 和图片一起用 `SEND_MULTIPLE`、`type = */*`）在所有目标上都是 `UNKNOWN`：已有数据只测了 `image/*`。A3.7 实测前，TXT + 图片路线的实现要准备好备选——“内联文本进 `EXTRA_TEXT` + 多图”和“先发 TXT、再分组发图”。

视频和其他文件：对不收 ZIP 的目标只发 TXT 和图片，预览列出“未随附 N 个文件”，并提供“改发原始 ZIP”。

### 3.7 其他平台要点

- **Obsidian / 文件夹**：`ACTION_OPEN_DOCUMENT_TREE` 选目录，`takePersistableUriPermission` 持久化；写入用 `DocumentsContract`（不用逐层 `DocumentFile.findFile`，慢）。Android 11 起不能选 `Download` 根目录和 `Android/data`，所以 Obsidian 库如果建在应用专属目录里就写不进——引导里要说明“库需放在共享存储，如 `Documents/`”。写完可用 `obsidian://open` 打开笔记（可选）。
- **通知**：一个低重要度渠道「收集与投递」。Android 13 起需要运行时申请 `POST_NOTIFICATIONS`；拒绝也不影响主流程（收据卡和应用内入口都在）。
- **权限清单（v1 全部）**：`POST_NOTIFICATIONS`（可选）。没有 `INTERNET`，没有存储权限，没有 `QUERY_ALL_PACKAGES`，没有 `SYSTEM_ALERT_WINDOW`，没有辅助功能。
- **截屏保护**：详情页是否加 `FLAG_SECURE` 留作设置项，默认关（开了会妨碍用户自己截图）。

### 3.8 测试夹具与 golden 数据

- `:core` 的测试资源目录直接指向 `../../ios/Tests/Fixtures`（`group-a.zip`、`group-a-later.zip`、`interleave.zip`、`files-only.zip`、`not-wechat.zip`、`text-note.zip`）和 `../../macos/Tests/WeChatBridgeAppTests/Fixtures`（`collection-86.zip`、`collection-100.zip`），不复制文件，三端共用一份。
- 预期值从 Swift 测试里抄：`ios/Tests/*Tests.swift`、`macos/Tests/WeChatBridgeCoreTests/*Tests.swift`、`ios/Scripts/make-fixtures.py` 里的条数与发言人。每移植一个 Swift 文件，就把对应的 Swift 测试文件逐用例移植成 Kotlin 测试——这是“移植正确”的验收标准。
- 用户真机样本（真实聊天）只在本机使用，**不入库**。

---

## 4. 待实测清单

「自动」= 可由 Agent 通过 ADB 独立完成；「半自动」= 用户在手机上点，Agent 用 ADB 抓证据；「人工」= 需要用户操作并判断。ADB 路径：`~/Library/Android/sdk/platform-tools/adb`。

| # | 待测项 | 方式 | 方法 | 影响 |
|---|---|---|---|---|
| E1 | 微信 8.0.80 多选聊天记录后有哪些出口；是否有“其他应用 / 用其他应用打开”并产出 ZIP | **半自动** | 用户操作的同时运行 `adb logcat ActivityTaskManager:I *:S`，过滤 `START u0`，记录微信发出的 Intent（action、type、flags、目标组件、data 的 authority）。同时 `adb exec-out screencap -p` 留证 | 决定 A / B，最高优先级 |
| E2 | 情况 A：导出 ZIP 的结构、条目名编码、TXT 格式是否与 iOS / Mac 一致；多人群、含视频、文件、链接、视频号 | 半自动 | 用 debug 包接收后 `adb shell run-as <包名>` 取出，在开发机用 `:core` 单测跑；样本不入库 | 解析器是否需要 GBK 回退、占位写法 |
| E3 | 文件消息“用其他应用打开”发出的 Intent（B1） | 半自动 | 同 E1 | B1 的 intent-filter |
| E4 | 收藏笔记导出、多选“邮件”、文本选择菜单是否可用（B2、B5、B6） | 人工 | 用户逐项尝试并截图 | B 方案组合 |
| E5 | 各目标 App 声明接收的 MIME 与 Activity | **自动** | `adb shell cmd package query-activities --brief -a android.intent.action.SEND -t <mime>`，mime 取 `application/zip`、`text/plain`、`image/jpeg`、`application/octet-stream`、`application/pdf`、`text/markdown`、`*/*`；`SEND_MULTIPLE` 取 `image/*`、`*/*`。脚本 `android/scripts/probe-targets.sh` 输出矩阵 | 能力表（已有首批数据，补 `*/*`、PDF、Markdown 和缺失包名） |
| E6 | 各目标实际收到什么：ZIP 是否成为附件、TXT + 多图是否全收、`EXTRA_TEXT` 是否进输入框 | **半自动** | debug 包的 `ProbeActivity`：`adb shell am start -n <包名>.debug/.ProbeActivity --es target <pkg> --es format <fmt> --es fixture group-a`，随后 `adb exec-out screencap -p` 截图并尝试 `adb shell uiautomator dump` 读对方输入区；由 Agent 看图判定 | `accepts` 证据升级为 VERIFIED / REFUSED，定 `maxAttachments`、`promptChannel` |
| E7 | HyperOS 跨应用启动是否弹关联启动确认、是否受“后台弹出界面”限制 | 半自动 | E6 过程中观察截图 | 引导文案、降级策略 |
| E8 | 模型是否真的读到 ZIP 内的聊天内容（ChatGPT、Claude） | 人工 | 用户登录后发送并看回答（Agent 不操作账号、不代发消息） | ZIP 目标的默认格式 |
| E9 | 补装豆包、千问、DeepSeek、Obsidian 后重跑 E5、E6 | 自动 + 半自动 | 用户安装后重跑脚本 | 能力表补全 |
| E10 | Obsidian Android：库在共享存储时，SAF 写入后是否立即可见；`obsidian://open` 是否可用 | 半自动 | 写入后 `adb shell am start -a android.intent.action.VIEW -d "obsidian://open?..."` 并截图 | Obsidian 投递 |
| E11 | 30 MB 以上 ZIP 的接收耗时与内存 | 自动 | `adb push` 大文件 → ProbeActivity 导入 → `adb shell dumpsys meminfo <包名>` | 流式实现是否达标 |
| E12 | 微信的应用列表里两个入口别名是否都出现、名称是否被过滤（Windows 版遇到过名称过滤，需要插入 U+2060） | 半自动 | 安装后用户打开列表截图 | 入口命名 |
| E13 | 接收 Activity 结束后是否自动回到微信 | 半自动 | 截图序列 | 收据卡停留时长 |

E6 的探针只发仓库里的合成夹具，不发用户真实聊天；需要登录的 App 由用户自己登录。

---

## 5. 里程碑与任务拆解

### 5.1 里程碑总览

| 里程碑 | 内容 | 预估（单执行者工作日） | 出口闸门 |
|---|---|---|---|
| **M0** | 入口实测 + 工程骨架 + 探针 | 2 | E1 有结论并记录；`android/scripts/verify.sh` 退出码 0；空白 App 装到小米 10 Pro 能启动；E5 矩阵脚本产出结果 |
| **M1** | `:core` 移植 + 收（进中转站） | 4 | `:core` 全部单测通过且用例数不少于对应 Swift 测试；用 ProbeActivity 导入 `group-a.zip` 后 `ready/` 出现批次；情况 A 下从微信真机收入一次成功 |
| **M2** | 存（列表、详情） | 3 | 卡片条数、附件数、时间范围与夹具一致；详情内联图片；删除可撤销；杀进程重开数据仍在 |
| **M3** | 投（规划、直达、面板、自定义目标） | 4 | ZIP 与 TXT + 图片两条路线在 ChatGPT、Claude、Gemini、元宝四个已装目标上各完成一次真机投递并记录；能力表按 E6 更新 |
| **M4** | Obsidian / 文件夹、场景、分批收集、引导、打磨、发布包 | 4 | 三批合并后投递内容按时间排序；同群二次导入自动预选场景；签名 release APK 可安装；§5.7 交付定义全部打勾 |

合计约 17 个工作日（单执行者）。按 §5.6 并行后，M1–M3 可压到约 6–7 天。

**约定**（对所有任务生效）：

- 执行者：**强模型** = 架构、核心解析、投递引擎、Intent 兼容；**弱模型** = 界面页面、字符串、单测样例扩充、文档。
- 每个任务只能改“文件”列列出的路径。需要动别人的文件时停下来报告，不要顺手改。
- `:core` 任务的统一验收命令：`cd android && ./gradlew :core:test`；`:app` 任务：`./gradlew :app:assembleDebug :app:lintDebug`。
- 路径缩写：`core/…` = `android/core/src/main/kotlin/com/xiangming/wechatbridge/core/…`；`coreTest/…` = `android/core/src/test/kotlin/…`；`app/…` = `android/app/src/main/kotlin/com/xiangming/wechatbridge/…`；`res/…` = `android/app/src/main/res/…`。
- 不提交用户真实聊天内容；真机结果写入 `docs/design/android-验收记录.zh-CN.md`（由 A0.1 创建，之后每个真机任务追加自己的小节）。

### 5.2 M0 实测与骨架

| ID | 任务 | 输入 → 输出 | 文件（独占） | 验收标准 | 依赖 | 难度 | 执行者 |
|---|---|---|---|---|---|---|---|
| A0.1 | 微信出口实测（E1、E3、E4、E12 的前半）：指导用户操作，同时抓 Intent 与截图，判定情况 A / B | 真机 + 用户操作 → 验收记录 §入口；本文件 §0.3、§2.1 按结果更新 | `docs/design/android-验收记录.zh-CN.md`（新建）；`android/scripts/capture-wechat-intent.sh` | 记录里有：微信发出的 action / MIME / data authority；A 或 B 的明确结论；截图已打码 | — | 中 | 强模型 + 用户 |
| A0.2 | Gradle 工程骨架：两个模块、版本目录、Wrapper、Manifest、`MainActivity`、主题、`AppContainer`、`AppNav`（预留全部路由，各页为占位 Composable）、按功能拆好的空字符串文件、`.gitignore`、`verify.sh` | 本文件 §3 → 可构建的空工程 | `android/` 下除下列任务声明的文件以外的所有骨架文件：`settings.gradle.kts`、`build.gradle.kts`、`gradle/**`、`gradlew*`、`core/build.gradle.kts`、`app/build.gradle.kts`、`AndroidManifest.xml`、`App.kt`、`MainActivity.kt`、`AppContainer.kt`、`AppNav.kt`、`ui/theme/**`、`res/values/strings_*.xml`（空壳）、`scripts/verify.sh` | `./gradlew :core:test :app:assembleDebug` 成功；`adb install` 后在测试机启动显示占位首页；Manifest 没有 `INTERNET` | — | 中 | 强模型 |
| A0.3 | 目标矩阵脚本（E5）：遍历 MIME × action，输出 Markdown 矩阵，补齐语雀、小米笔记、夸克等缺失的包名和 `*/*`、PDF、Markdown 三列 | ADB → 矩阵 | `android/scripts/probe-targets.sh`；验收记录追加小节 | 脚本对已知数据（ChatGPT、Claude、Gemini、元宝）复现本文件 §3.6 的结果 | — | 易 | 弱模型 |
| A0.4 | 夹具接入：`:core` 测试资源指向 iOS / Mac 夹具；`FixtureLoader`；生成三份 Android 专用夹具（GBK 名、带 UTF-8 标志、带数据描述符）的脚本 | 现有夹具 → 可在单测里按名读取 | `coreTest/…/FixtureLoader.kt`、`android/scripts/make-android-fixtures.py`、`android/core/src/test/resources/android-fixtures/**` | 一个冒烟测试能读到 `group-a.zip` 的字节数；三份新夹具可被 `unzip -l` 列出 | A0.2 | 易 | 弱模型 |
| A0.5 | 投递探针 `ProbeActivity`（仅 debug 变体）：按 `--es target/format/fixture` 用显式 Intent 把内置夹具发给目标；另支持 `--es import <相对路径>` 把推到应用外部专属目录的文件当作一次接收 | A0.2 → 可由 ADB 驱动的探针 | `android/app/src/debug/**`（含 debug 专用 Manifest 与 FileProvider 配置） | `am start` 一条命令能让 ChatGPT 打开并带上 ZIP 附件（截图为证）；release 变体不含该 Activity | A0.2 | 中 | 强模型 |

### 5.3 M1 核心移植与接收

| ID | 任务 | 输入 → 输出 | 文件（独占） | 验收标准 | 依赖 | 难度 | 执行者 |
|---|---|---|---|---|---|---|---|
| A1.1 | ZIP 解析：中央目录、名字解码（UTF-8 → GBK → 拒绝）、流式解压、全部校验（§3.4）；API：`transcript(file)`、`extract(file, dir)`、`messageCount(file)` | `WeChatNativeArchive.swift`、`WeChatNativeArchiveTests.swift` → Kotlin 实现与测试 | `core/archive/**`、`coreTest/…/archive/**` | Swift 测试逐用例移植并通过；8 份现有夹具 + 3 份 Android 夹具结果正确；恶意样本（`..` 路径、重复名、CRC 错、加密位、ZIP64）全部拒绝；100 MB 输入堆占用不随文件大小增长 | A0.4 | **难** | 强模型 |
| A1.2 | 聊天记录解析与合并：`TranscriptRecord.parse`、`TranscriptMerge.render/merge/mergedRecords`、`BatchInsights` | `WeChatForward.swift`、`WeChatBatchInsights.swift`、`ios/App/Deliver/TranscriptMerge.swift` 及其测试 → Kotlin | `core/transcript/TranscriptRecord.kt`、`TranscriptMerge.kt`、`BatchInsights.kt`、`coreTest/…/transcript/Transcript*Test.kt` | `TranscriptMergeTests.swift` 逐用例通过；`render(parse(x))` 对夹具 TXT 往返一致；同分钟保持原顺序、重复记录只留一条 | A0.4（接口上与 A1.1 独立，`BatchInsights` 读 ZIP 的部分等 A1.1 合入后接线） | 中 | 强模型 |
| A1.3 | 消息占位识别 `MessageToken`：图片、视频、文件、链接、视频号、表情；不认识的原样返回 | `ios/App/Detail/MessageToken.swift`、`MessageTokenTests.swift` → Kotlin | `core/transcript/MessageToken.kt`、`coreTest/…/transcript/MessageTokenTest.kt` | Swift 用例逐条通过 | A0.2 | 易 | 弱模型 |
| A1.4 | 收件箱：`Inbox`、`BatchStaging`（创建、提交、清理）、`BatchManifest`、`BatchState`、`InboxReader`（加载、丢弃、过期清理、记录结果与上下文） | `Inbox.swift`、`BatchStaging.swift`、`BatchManifest.swift`、`BatchState.swift`、`InboxReader.swift` 及测试 → Kotlin；去掉 App Group、废纸篓、intent 过期等 Android 不需要的部分 | `core/inbox/**`、`coreTest/…/inbox/**` | 对应 Swift 测试移植通过；提交是单次 `ATOMIC_MOVE`；提交中途抛错后 `ready/` 无残留；manifest JSON 能被 Mac 版样例互读（字段名一致） | A0.2 | 中 | 强模型 |
| A1.5 | 小工具：`DisplayName.sanitize/subfolderPath`、`ByteFormat`、`HistoryLabel`、脱敏诊断 `Diagnostics` | 对应 Swift 文件及测试 → Kotlin | `core/util/**`、`coreTest/…/util/**` | `DisplayNameTests`、`HistoryLabelTests` 逐用例通过 | A0.2 | 易 | 弱模型 |
| A1.6 | 场景：`WeChatScene`、`ScenePackage`、`SceneSettings`、`GroupMemory`、`GroupName`、`SceneResolver`、`GroupFingerprint`、`ScenePrompt`；官方场景数据 | `Scene.swift`（797 行，官方场景定义在 `installOfficialScenes()` 内）、`SceneTests.swift` → Kotlin；不移植技能相关字段的行为，只保留字段以便 JSON 互通 | `core/scene/**`、`coreTest/…/scene/**` | `SceneTests.swift` 中不涉及技能安装的用例全部移植通过；Mac 导出的场景 JSON 能导入再导出且语义不变 | A0.2 | **难** | 强模型 |
| A1.7 | 分批收集账本：`BatchCollection`、`BatchCollectionLedger`（追加、冻结交付、完成、恢复中断、保护批次不被清理） | `BatchCollection.swift`、`BatchCollectionTests.swift` → Kotlin | `core/collection/**`、`coreTest/…/collection/**` | Swift 测试逐用例通过 | A1.4 | 中 | 强模型 |
| A1.8 | 笔记生成与写入逻辑：`ObsidianNote.title/render/merge`；`NoteDelivery`（对应 `KnowledgeDelivery` / `FolderDelivery` 的增量合并、附件目录、子文件夹）；`TreeWriter` 接口 + 基于 `java.io.File` 的参考实现 | `ObsidianNote.swift`、`KnowledgeDelivery.swift`、`FolderDelivery.swift`、`ObsidianNoteTests.swift` → Kotlin | `core/note/**`、`coreTest/…/note/**` | `ObsidianNoteTests.swift` 逐用例通过；对 `group-a.zip` 生成的 Markdown 与 Swift 输出逐字节一致（把 Swift 输出存成 golden 文件） | A1.1、A1.2 | 中 | 强模型 |
| A1.9 | 卡片摘要 `RelaySummary`：标题、前两条摘要、条数、附件数、时间范围、三种卡片类型（聊天 / 文本 / 文件） | `ios/App/Model/RelaySummary.swift`、`RelaySummaryTests.swift` → Kotlin | `core/summary/**`、`coreTest/…/summary/**` | Swift 用例逐条通过 | A1.1、A1.2、A1.4 | 中 | 强模型 |
| A1.10 | 接收：`ShareReceiverActivity`（半透明、`excludeFromRecents`）、`UriImporter`（流式复制、取显示名、32 项上限、拒绝空文件）、Manifest 的 intent-filter 与两个 `activity-alias`；`EXTRA_TEXT` 存成文本笔记；失败写诊断 | A0.1 的 Intent 结论、A1.4、`AttachmentImporter.swift`、`ios/ShareExtension/ShareViewController.swift` → Kotlin | `app/receive/ShareReceiverActivity.kt`、`app/receive/UriImporter.kt`、`AndroidManifest.xml`（本里程碑内由此任务独占） | 仪器测试或 ProbeActivity：单 ZIP、三个 ZIP、0 字节文件、纯文本四种输入结果正确；复制期间旋转屏幕或按返回不产生半批；情况 A 下从微信收入成功（真机，记入验收记录） | A0.2、A1.4、A1.5、A0.1 | **难** | 强模型 |
| A1.11 | 收据卡 UI：已存入 / 没有存入两种状态、条数与附件数、首尾消息、按钮（完成、投给上次目标、加入收集），2 秒自动消失 | A1.10 暴露的 `ReceiptUiState`、`ios/ShareExtension/ReceiptView.swift` → Compose | `app/receive/ReceiptSheet.kt`、`res/values/strings_receive.xml` | 预览覆盖四种状态；真机上自动消失后回到来源 App（E13） | A1.10、A1.9 | 易 | 弱模型 |

### 5.4 M2 中转站

| ID | 任务 | 输入 → 输出 | 文件（独占） | 验收标准 | 依赖 | 难度 | 执行者 |
|---|---|---|---|---|---|---|---|
| A2.1 | 数据层：`RelayStore`（`StateFlow<List<RelayEntry>>`、接收后刷新、删除与 5 秒撤销、启动时清理过期批次与残留 staging / 投递包）、`SummaryCache`、`Preferences`（DataStore：目标顺序、隐藏、格式覆盖、最近目标、保留天数、引导是否完成） | `ios/App/Model/RelayStore.swift`、`Preferences.swift`、开发文档 §6.3、§7 → Kotlin | `app/data/**` | Robolectric 测试：导入两批后列表有两项；删除后撤销恢复；超过保留期的批次被清理而收集中的不被清理；杀进程后状态仍在 | A1.4、A1.7、A1.9 | 中 | 强模型 |
| A2.2 | 中转站列表：卡片、筛选（全部 / 未投递 / 收集中）、长按多选、合并投递与删除入口、空状态、「导入文件」按钮（`ACTION_OPEN_DOCUMENT`）、「从剪贴板收入」 | A2.1 的状态流、`ios/App/Relay/RelayListView.swift`、`RelayCardView.swift` → Compose | `app/ui/relay/**`、`res/values/strings_relay.xml` | 三种卡片类型显示正确；多选底栏不被导航栏遮挡；空状态有引导文案；截图入验收记录 | A2.1 | 中 | 弱模型 |
| A2.3 | 详情页：气泡式聊天记录、图片内联与全屏查看、链接和视频号卡片（`ACTION_VIEW` 打开）、文本类批次显示全文、首次进入时后台解压到缓存并显示进度 | A2.1、A1.1、A1.3、`ios/App/Detail/*.swift` → Compose | `app/ui/detail/**`、`res/values/strings_detail.xml` | `group-a.zip` 详情条数与夹具一致，图片显示在正确的消息下；不认识的占位原样显示；1000 条记录滚动不卡顿（`LazyColumn`） | A2.1、A1.3 | 中 | 弱模型 |

### 5.5 M3 投递

| ID | 任务 | 输入 → 输出 | 文件（独占） | 验收标准 | 依赖 | 难度 | 执行者 |
|---|---|---|---|---|---|---|---|
| A3.1 | 能力表：`DeliveryFormat`、`Evidence`、`TargetProfile`、`builtIn`（按 §3.6 的表和判定规则）、`arranged`、格式覆盖 | §3.6、`ios/App/Deliver/TargetProfile.swift`、`TargetProfileTests.swift` → Kotlin | `core/deliver/TargetProfile.kt`、`DeliveryFormat.kt`、`coreTest/…/deliver/TargetProfileTest.kt` | Swift 的 `arranged` 用例移植通过；`builtIn` 每一行与 §3.6 表一致（用测试断言默认格式） | A0.2 | 中 | 强模型 |
| A3.2 | 投递规划：`DeliveryPlanner.plan` → `DeliveryPackage`（分组后的文件列表、MIME、提示词、未随附清单）；ZIP 路线（复制副本、重名处理）；TXT + 图片路线（单份逐字节原样、多份按时间合并并改写重名图片引用、相同图片去重）；仅 TXT、内联文本两条降级路线；`maxAttachments` 分组 | `ios/App/Deliver/DeliveryPlanner.swift`、`DeliveryPlannerTests.swift` → Kotlin；输出是 `java.io.File` 与 MIME 字符串，不含 `Uri` | `core/deliver/DeliveryPlanner.kt`、`coreTest/…/deliver/DeliveryPlannerTest.kt` | Swift 用例逐条通过；新增：`maxAttachments = 1` 时每组一个文件且 TXT 在第一组；内联文本超过 100 KB 时回退为文件 | A1.1、A1.2、A3.1 | **难** | 强模型 |
| A3.3 | 投递引擎：`ShareFileProvider`（只暴露 `deliveries/`）、`TargetResolver`（按包名解析已装状态和接收 Activity、枚举可接收分享的 App）、`IntentDispatcher`（构造 SEND / SEND_MULTIPLE、`ClipData`、授权标志、`EXTRA_TEXT`；显式 → `setPackage` → 选择器三级降级）、`PromptClipboard`；Manifest 增加 provider 与 `<queries>` | §3.5、A0.5 的探针经验 → Kotlin | `app/deliver/ShareFileProvider.kt`、`TargetResolver.kt`、`IntentDispatcher.kt`、`PromptClipboard.kt`、`res/xml/share_paths.xml`、`AndroidManifest.xml`（本里程碑内由此任务独占） | 仪器测试：对一个测试用接收 Activity 发出的 Intent 中 URI 数量、MIME、`ClipData`、授权标志正确；目标未安装时返回可区分的结果而不是崩溃；真机上 ZIP 直达 ChatGPT、多图直达 Gemini 成功 | A0.5、A3.1 | **难** | 强模型 |
| A3.4 | 投递状态机 `DeliverViewModel`：选目标、选场景、生成预览、切换格式、发送、分组续发、记录结果（`recordOutcome`）、更新群记忆、失败与取消处理 | A3.2、A3.3、A2.1、`ios/App/Deliver/DeliverySheet.swift` 的逻辑部分 → Kotlin | `app/deliver/DeliverViewModel.kt` | 单测（用假的 Dispatcher）：成功后批次状态为「已交给 X」；三组附件需点两次续发；规划失败时给出“改发原始文件”选项 | A3.2、A3.3、A2.1 | 中 | 强模型 |
| A3.5 | 投递面板 UI：目标网格（图标、未安装置灰）、场景选择行、内容预览、未随附清单、格式切换、发送与续发按钮、提示词已复制提示 | A3.4 的 UI 状态、`DeliverySheet.swift` 的界面部分 → Compose | `app/ui/deliver/**`、`res/values/strings_deliver.xml`、`res/drawable-nodpi/logo_*.png`（从 `shared/AppLogos` 复制；Gemini、元宝等缺图的用通用图标） | 预览覆盖：单批 ZIP、合并 TXT + 图片、有未随附文件、分组续发四种状态；发送后面板内目标顺序不当场重排（iOS 踩过的坑） | A3.4 | 中 | 弱模型 |
| A3.6 | 自定义目标：设置里的「目标管理」页——显示 / 隐藏、拖动排序、每个目标的默认格式；「添加 App」列出可接收分享的已装 App 供勾选 | A3.3 的 `TargetResolver`、A2.1 的 `Preferences` → Compose | `app/ui/settings/TargetsScreen.kt`、`res/values/strings_settings_targets.xml` | 添加 LocalSend 后出现在投递面板并能直达；隐藏的目标不出现；重装目标 App 后仍能解析 | A3.3、A2.1 | 中 | 弱模型 |
| A3.7 | 真机投递矩阵（E6–E8）：对已装目标逐格式投递合成夹具，截图判定，回填 `TargetProfile.builtIn` 的 `accepts`、`maxAttachments`、`promptChannel` 与默认格式，更新本文件 §3.6 | A3.3、A0.5 → 验收记录 + 能力表更新 | 验收记录追加小节；`core/deliver/TargetProfile.kt`（A3.1 合入后由此任务接手）；本文件 §3.6 | ChatGPT、Claude、Gemini、元宝四个目标的每个声明格式都有 VERIFIED 或 REFUSED 结论和截图；`mixedMultiple` 有结论 | A3.3、A3.1 | 中 | 强模型 + 用户 |

### 5.6 M4 知识库、场景、收集、打磨、发布

| ID | 任务 | 输入 → 输出 | 文件（独占） | 验收标准 | 依赖 | 难度 | 执行者 |
|---|---|---|---|---|---|---|---|
| A4.1 | SAF 写入：`TreeStore`（选择目录、持久授权、失效检测）、`SafTreeWriter`（实现 `TreeWriter`，用 `DocumentsContract`）；在 `DeliverViewModel` 接上 Obsidian 与文件夹两个目标 | A1.8、`ios/App/Settings/FolderBookmark.swift` → Kotlin | `app/saf/**`、`app/deliver/DeliverViewModel.kt`（M3 结束后由此任务接手） | 写入后目录里有 `微信流/<聊天名>的聊天.md` 和 `微信流/附件/`；同一聊天第二次写入是增量合并；授权被撤销时提示重新选择而不是崩溃；E10 有结论 | A1.8、A3.4 | 中 | 强模型 |
| A4.2 | 场景页：官方场景 / 我的场景列表、开关、编辑、JSON 导入导出（SAF）、群绑定管理 | A1.6、`ios/App/Scenes/ScenesView.swift` → Compose | `app/ui/scenes/**`、`res/values/strings_scenes.xml` | 开关后投递面板里的候选场景同步变化（iOS 踩过的坑：开关绑定到只查已启用场景的方法）；Mac 导出的场景 JSON 能导入 | A1.6、A2.1 | 中 | 弱模型 |
| A4.3 | 群识别接线：投递成功后 `GroupMemory.advancing`；下次同群导入时预选场景；识别不出时在面板里手动选群或新建 | A1.6、A3.4 | `app/deliver/SceneBinding.kt`（新文件，由 `DeliverViewModel` 调用；`DeliverViewModel.kt` 的改动合并进 A4.1 同一执行者） | 用 `group-a.zip` 绑定场景后导入 `group-a-later.zip`，面板自动预选同一场景（单测 + 真机手测） | A1.6、A4.1 | 中 | 强模型 |
| A4.4 | 分批收集：「分批收集到微信流」入口接线、收集详情页（批次清单、首尾消息、移除某批）、常驻通知（完成并投递 / 放弃）、中断恢复 | A1.7、A1.10、`ios/App/Relay/CollectionDetailView.swift`、[分批收集设计](batch-collection.md) | `app/notify/CollectNotification.kt`、`app/ui/relay/collection/**`、`res/values/strings_collect.xml`、`app/receive/ShareReceiverActivity.kt`（M1 结束后由此任务接手） | 连续收入三批后通知显示「收集中 · 3 批」；完成后合并 TXT 按时间排序；收集中杀进程重开，收集仍在；通知权限被拒时流程仍可在应用内完成 | A1.7、A3.4 | 中 | 强模型（逻辑）+ 弱模型（详情页） |
| A4.5 | 设置页：Obsidian 库目录、默认文件夹与子文件夹名、记录保留天数、入口别名开关、通知权限状态、诊断导出、关于 | A2.1、A4.1 | `app/ui/settings/SettingsScreen.kt`、`res/values/strings_settings.xml` | 每个输入框都有标签（iOS 踩过的坑）；关闭入口别名后系统选择器里对应入口消失 | A2.1、A4.1 | 易 | 弱模型 |
| A4.6 | 首次引导（3 步）：① 在微信里怎么找到微信流（按情况 A / B 两套文案和配图）② 可选：开启通知 ③ 可选：选择 Obsidian 库或文件夹 | A0.1 结论、`ios/App/Onboarding/OnboardingView.swift` | `app/ui/onboarding/**`、`res/values/strings_onboarding.xml` | 首装出现；跳过后不再出现；设置里可重开 | A4.5 | 易 | 弱模型 |
| A4.7 | 快速投递通知与收据卡按钮：存入后一步投给上次目标 | A3.4、`ios/Shared/QuickDeliver.swift`、`QuickDeliverTests.swift` | `app/notify/QuickDeliverNotification.kt`、`core/deliver/QuickDeliver.kt`、`coreTest/…/deliver/QuickDeliverTest.kt` | 点通知后打开微信流并直达上次目标；取消后停在面板、不重复发送；`PendingIntent` 直接指向 Activity | A3.4 | 中 | 强模型 |
| A4.8 | 打磨：英文字符串、空状态与错误文案查漏、应用图标（自适应图标）、深色模式检查、无障碍标签 | 全部界面 | `res/values-en/**`、`res/mipmap-*/**`、`res/drawable/ic_launcher_*` | 中文界面无英文残留、英文界面无中文残留（用户内容除外）；TalkBack 能读出主要按钮 | M3 完成 | 易 | 弱模型 |
| A4.9 | 发布工程：release 签名配置（密钥从未入库的本地属性文件读取）、R8 规则、版本号、备份排除规则、隐私政策草稿、商店描述草稿 | §7.3 | `android/app/proguard-rules.pro`、`android/keystore.properties.example`、`res/xml/backup_rules.xml`、`res/xml/data_extraction_rules.xml`、`docs/design/android-隐私政策草稿.zh-CN.md`、`app/build.gradle.kts`（M0 之后由此任务接手） | `./gradlew :app:assembleRelease` 产出已签名 APK，可在测试机安装并跑通收 → 存 → 投；`aapt dump permissions` 只有 `POST_NOTIFICATIONS` | A0.2 | 中 | 强模型（工程）+ 弱模型（文档） |
| A4.10 | 全量真机验收与交付检查 | §5.7 | 验收记录 | §5.7 全部打勾 | 全部 | 中 | 强模型 + 用户 |

### 5.7 交付定义（v1）

- [ ] `./gradlew :core:test` 全过；每个移植的 Swift 文件都有对应的 Kotlin 测试文件，用例数不少于原测试。
- [ ] `./gradlew :app:assembleRelease :app:lintRelease` 通过，无 error 级 lint。
- [ ] 小米 10 Pro（Android 13）上跑通：收（情况 A：微信；情况 B：B1 + B3 + B4）→ 存 → 投（ChatGPT、Claude、Gemini、元宝、文件夹各一次）。
- [ ] 能力表与真机结果一致；未测目标在表里标明「未测」。
- [ ] release APK 的权限只有 `POST_NOTIFICATIONS`。
- [ ] 仓库里没有用户真实聊天内容、未打码截图、签名密钥。
- [ ] 本文件 §0.3、§2.1、§3.6、§4 已按实测结果更新。

### 5.8 并行安排

依赖主线：`A0.2 → A1.4 → A1.10 → A2.1 → A3.4 → A4.x`；解析支线：`A0.4 → A1.1 → A1.9 / A1.8 / A3.2`。

| 批次 | 可同时进行的任务 | 说明 |
|---|---|---|
| M0 第一批 | A0.1、A0.2、A0.3 | 三者文件不相交；A0.1 需要用户在场 |
| M0 第二批 | A0.4、A0.5 | 都只依赖 A0.2；一个写 `core/src/test`，一个写 `app/src/debug` |
| **M1 第一批** | **A1.1、A1.2、A1.3、A1.4、A1.5、A1.6** | 六个任务各占 `:core` 下一个子目录（`archive/`、`transcript/` 中不同文件、`inbox/`、`util/`、`scene/`）。A1.2 与 A1.3 同在 `transcript/` 但文件不同，测试文件也分开 |
| M1 第二批 | A1.7、A1.8、A1.9、A1.10 | 分别在 `collection/`、`note/`、`summary/`、`app/receive/` |
| M1 第三批 | A1.11 | 依赖 A1.10 的状态类型 |
| M2 | A2.1 → （A2.2 ∥ A2.3） | 两个界面任务各占一个 `ui/` 子目录和各自的字符串文件 |
| M3 第一批 | A3.1 可在 M1 期间提前做；A3.2 ∥ A3.3 | A3.2 在 `:core`，A3.3 在 `:app` |
| M3 第二批 | A3.4 → （A3.5 ∥ A3.6）；A3.7 与 A3.5、A3.6 并行 | A3.7 只改 `TargetProfile.kt` 和文档 |
| M4 | （A4.1 → A4.3）∥ A4.2 ∥ A4.4 ∥ A4.7 ∥ A4.9，然后 A4.5 → A4.6，最后 A4.8、A4.10 | `DeliverViewModel.kt` 在 M4 只由 A4.1 / A4.3 的执行者改；`ShareReceiverActivity.kt` 只由 A4.4 改 |

**共享文件的归属**（避免冲突的硬规则）：

| 文件 | 归属 |
|---|---|
| `AndroidManifest.xml` | M0：A0.2；M1：A1.10；M3：A3.3；M4：A4.4（别名）、A4.9（备份规则）顺序接手，同一时间只有一个任务可改 |
| `AppNav.kt`、`AppContainer.kt` | A0.2 一次建好全部路由和依赖槽位；之后的界面任务只替换自己目录下的页面 Composable，需要新增依赖时向主线执行者提出 |
| `app/build.gradle.kts`、`libs.versions.toml` | A0.2 预先加好 §3.1 列出的全部依赖；之后只有 A4.9 可改 |
| `strings_*.xml` | 每个界面任务一个文件；`strings_common.xml` 归 A0.2，其他任务只读 |
| `core/deliver/TargetProfile.kt` | A3.1 创建，A3.7 回填 |

---

## 6. 与 iOS 实现的对应关系（移植索引）

| Swift 源 | 行数量级 | Kotlin 目标 | 任务 | 备注 |
|---|---|---|---|---|
| `WeChatNativeArchive.swift` | 195 | `core/archive/` | A1.1 | 改为文件随机读；增加 GBK 回退 |
| `WeChatForward.swift`、`WeChatBatchInsights.swift` | 76 | `core/transcript/` | A1.2 | — |
| `Inbox`、`BatchStaging`、`BatchManifest`、`BatchState`、`InboxReader` | 约 1000 | `core/inbox/` | A1.4 | 去掉 App Group、`InboxSignal`、废纸篓、intent 过期 |
| `BatchCollection.swift` | 179 | `core/collection/` | A1.7 | — |
| `Scene.swift` | 797 | `core/scene/` | A1.6 | 不移植 `GroupTitleParser`（OCR 标题解析）的调用方 |
| `ObsidianNote`、`KnowledgeDelivery`、`FolderDelivery` | 约 580 | `core/note/` | A1.8 | 写入经 `TreeWriter` 抽象 |
| `DisplayName`、`ByteFormat`、`HistoryLabel`、`DiagnosticsLog`、`ImportDiagnostics` | 约 470 | `core/util/` | A1.5 | — |
| `AttachmentImporter`、`Representation` | 约 330 | `app/receive/UriImporter.kt` | A1.10 | `NSItemProvider` 的表示选择逻辑不适用，只保留文件名恢复与上限 |
| iOS `TargetProfile`、`DeliveryPlanner`、`TranscriptMerge`、`RelaySummary`、`MessageToken`、`QuickDeliver` | 约 1000 | `core/deliver/`、`core/transcript/`、`core/summary/` | A3.1、A3.2、A1.2、A1.9、A1.3、A4.7 | iOS 里这些在 App 层，Android 下沉到 `:core` |
| **不移植** | — | — | — | `ShareAction` 的 Mac 入口、`ForwardTarget`、`CustomForwardDecision`、`PointerPlacement`、`AppLink`、`AgentID`、`Skills`、`SkillMonetization`、`Commerce`、`FilePasteboard`、`PastePlan`、`AppGroup`、`InboxSignal`、`L10n`（改用 Android 资源） |

---

## 7. 风险与不做清单

### 7.1 风险

| 风险 | 可能性 | 影响 | 应对 |
|---|---|---|---|
| Android 微信不能导出聊天记录 ZIP（情况 B） | 未知 | 核心卖点丧失 | M0 第一件事就测；B 情况下由用户决定继续（通用中转）还是暂停；`:core` 移植不白做——B1 的跨端接力和将来微信开放出口都用得上 |
| 微信升级后改变出口或 Intent 形式 | 中 | 入口失效 | Manifest 宽声明（SEND / SEND_MULTIPLE / VIEW，多种 MIME）；接收逻辑按内容而不是按 MIME 判断；验收记录里写明微信版本 |
| 目标 App 改接收 Activity 名或撤掉 intent-filter | 中 | 直达失败 | 每次投递前重新解析；三级降级到系统选择器；能力表独立成数据，改表不改逻辑 |
| 声明收 ZIP 但实际读不到内容 | 中 | 用户以为投成功了 | A3.7 实测；预览里始终提供格式切换；默认格式以实测为准 |
| TXT + 多图混发不被接收 | 中 | TXT 路线体验差 | 备好“内联文本 + 多图”和“分组发送”两个备选（§3.6 规则 5） |
| HyperOS / 各家 ROM 的关联启动拦截、后台限制 | 中 | 直达被打断 | 投递只在前台由用户点击触发；E7 实测；引导里给出对应设置说明 |
| 条目名编码与 iOS 不同（GBK） | 低–中 | 解析失败 | 解码回退链；Android 专用夹具覆盖 |
| 大 ZIP 导致 OOM | 低 | 接收或解压崩溃 | 全流程流式；E11 专测 |
| 名称含「微信」的商标与审核风险 | 中 | 商店拒审 | 准备备用名和不含“微信”字样的描述；图标不使用微信标识（iOS 侧已有蓝 / 珊瑚色备选方案可沿用） |
| 弱模型移植核心逻辑出现细微偏差 | 中 | 隐蔽 bug | 核心解析、场景、规划只给强模型；所有移植任务以“Swift 测试逐用例通过”为验收 |

### 7.2 灰色能力：单列风险，默认不做

| 能力 | 用途 | 风险 | 决定 |
|---|---|---|---|
| AccessibilityService 读取微信界面 | 情况 B 下抓取屏幕上的聊天内容 | 与“只处理用户主动分享的内容”的定位冲突；可能违反微信用户协议中关于第三方自动化工具的条款，存在账号风控风险；Google Play 对非无障碍用途的辅助功能有严格限制并要求专项声明，国内商店同样重点审查；一旦申请该权限，“不读取微信”的隐私承诺不再可信 | **不做**。即使情况 B 成立也不做；如用户坚持，需单独立项并做法务评估 |
| AccessibilityService 仅用于在目标 App 输入框粘贴提示词 | 省掉用户一次长按粘贴 | 权限本身的审核与信任成本同上（权限不区分“只用于粘贴”）；各 App 输入框结构不同，维护成本高 | **v1 不做**。`EXTRA_TEXT` + 剪贴板已覆盖多数情况；A3.7 实测后如果多数目标都丢弃 `EXTRA_TEXT`，再评估是否作为“仅侧载版、默认关闭”的可选项 |
| NotificationListenerService | 被动收集微信消息 | 持续监听，非用户主动 | **不做** |
| `SYSTEM_ALERT_WINDOW` 悬浮窗 | 仿 Mac 浮条 | 敏感权限，商店审查；通知已能满足 | **不做** |
| `QUERY_ALL_PACKAGES` | 枚举全部已装 App | Google Play 限制 | **不做**，用 `<queries>` 按 Intent 查询 |
| `MANAGE_EXTERNAL_STORAGE` | 直接写 Obsidian 库 | 商店基本不批 | **不做**，用 SAF |

### 7.3 上架与合规

- **权限最小化**：v1 只有 `POST_NOTIFICATIONS`，且可选。没有联网权限意味着“聊天内容不出设备（除非用户自己投给别的 App）”可以被技术手段验证。
- **隐私政策**：即使不联网、不收集，国内商店和 Google Play 都要求提供。内容要点：处理哪些数据（用户主动分享的文件与文本）、存在哪里（应用私有目录）、保留多久（默认 7 天，可改）、给谁（仅用户选择的目标 App 或目录）、如何删除。首次启动需展示并取得同意（国内合规要求）。
- **国内应用商店**：需要 App 备案（ICP）、软件著作权或电子版权证书、隐私合规检测；名称和描述里的“微信”字样可能被要求出具授权。各家商店（小米、华为、OPPO、vivo、应用宝）要求不一，逐家评估，不在 v1 工期内。
- **Google Play**：需满足当期 targetSdk 要求、填写数据安全表单（不收集、不共享）、不使用受限权限；名称与图标不得让人误以为是微信官方产品。
- **v1 分发建议**：官网 / GitHub Releases 提供自签 APK 侧载，先验证产品；上架作为独立事项。签名密钥由用户保管，不入库。
- **备份**：`inbox/` 排除在系统云备份和设备迁移之外。

### 7.4 v1 不做

云端账号与积分、云端执行技能、技能安装与导出、手机作为 Mac `wcb` 的审批端、跨端同步、应用内更新、OCR、悬浮窗、辅助功能、通知监听、桌面小组件、快捷方式（App Shortcuts）与分享直达快捷方式（Sharing Shortcuts，可作 v2）、平板与折叠屏专门布局、PDF 合成（视 A3.7 结果决定是否提前）。

---

## 8. 需要用户决定的问题

| # | 问题 | 影响 | 没有答案时的默认做法 |
|---|---|---|---|
| 1 | 如果实测是情况 B（微信不能导出聊天记录 ZIP），是否继续做“通用素材中转”形态？ | 整个项目的范围 | M0 结束后停在 `:core` 移植，等用户决定 |
| 2 | `applicationId` 与应用名：是否用 `com.xiangming.wechatbridge` 和「微信流」？是否接受准备一个不含“微信”的备用名？ | 上架、签名后不可改包名 | 开发期用上述包名和「微信流」 |
| 3 | v1 的分发渠道：只做侧载 APK，还是要同时准备某个商店？ | A4.9 的工作量、合规材料 | 只做侧载 |
| 4 | 是否愿意补装豆包、千问、DeepSeek、Obsidian 到测试机，并在需要时登录各 Agent 做 E8 的人工验证？ | 能力表的完整度 | 未装的目标按 iOS 结论处理并标「未测」 |
| 5 | 确认 v1 不做辅助功能自动粘贴、不做悬浮窗、不声明联网权限？ | 产品红线与卖点 | 都不做 |
