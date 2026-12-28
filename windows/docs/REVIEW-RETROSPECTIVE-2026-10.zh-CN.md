# 微信流 Windows 全链复盘（2026-10-05 ~ 10-09）

本文是对这轮"兼容层 + 安装链 + 应用本体"审计与修复工作的整体复盘。任务级细节见
`INSTALL-UNINSTALL-AUDIT-2026-10.zh-CN.md`（权威状态表），发版操作见
`RELEASE-RUNBOOK.zh-CN.md`；本文回答的是"做了什么、为什么这么做、还剩什么"。

## 1. 背景

微信 4.x 的"选择电脑中的应用"面板依赖 Windows 11 ≥26100 才有的
`TransferTargetWatcher` 等 WinRT API。为让 22631 等旧构建也能把聊天导出送进微信流，
项目做了一个兼容层（TransferTargetShim）：机器级注册 winmd/ActivatableClassId +
IFEO 钩子，由 WeiLaunch 对 Weixin.exe 做 PEB 版本补丁后走通枚举与交接。

兼容层是"为补 OS 缺口而做的机级改动"，天然带披露与可逆性要求；主安装包又是
MSI+Burn+sparse MSIX+自签证书的复合体。这轮工作的目标：让整条链**可审计、可回滚、
不在不该静默的地方静默**。

## 2. 审计方法与产出

按信任边界分四层逐段过：

1. **安装链**：`Package.wxs`/`Bundle.wxs`/`CertificateTrust.wxs` + Register/Unregister
   脚本 + `build-installer.ps1`/`build-bundle.ps1`
2. **应用本体**：ShareTarget 激活入口 → named pipe 协议 → Inbox manifest/文件处理 →
   ZIP 解析 → 投递引擎 → 微信侧读取
3. **兼容层 C++**：Watcher 生命周期、交接路径、日志、死代码
4. **分发面**：更新策略、架构矩阵、发布流程

产出：`INSTALL-UNINSTALL-AUDIT` 中的 F1–F25 发现清单 + T1–T22 任务总表，全部闭环。

## 3. 发现全景

| 级别 | 数量 | 代表项 |
|---|---|---|
| P0（安装链硬伤） | 4 | 升级误删注册（T1）、签名无时间戳（T2）、卸载残留 Run（T3）、杀进程跑在 SYSTEM（T4） |
| P1（真 bug/安全洞） | 4 | 同名文件去重死循环（F18）、manifest `relativePath` 路径穿越（F22）、keeper 管道无认证+gate 倒挂（F23）、trust MSI `Permanent=yes` 导致证书永不可卸（T5） |
| P2（健壮性/技术债/规划） | 若干 | watcher 析构自 join、日志无封顶、`powershell -Command` 退出码语义（1603）、更新策略/架构/发布/异步化 |
| 已披露的已知权衡 | 2 | 机级激活表让任意进程可加载 shim DLL（白名单+fail-open 兜底）；同步阻塞已异步化（T19） |

## 4. 修复矩阵（15 个 commit，44 文件，+1706/−196）

| 主题 | commit | 要点 |
|---|---|---|
| 兼容层脚本加固 | `f2ec4b7` | IFEO 白名单精确匹配、卸载删而非还原悬空值、状态文件、日落声明 |
| 健康检查弹窗 | `a9f9aee` | ≥26100 机器上检测兼容层残留 → 提示引导卸载 |
| C++ 修补 | `dc41162` | 去重 `(2)/(3)` 递增收敛、watcher 析构/重启防御、日志封顶、删 VersionLie |
| 应用安全 | `7e447fa` | manifest 路径限定（双调用点）、管道客户端 exe 认证、gate 移到有界读取之后、`BoundedLineReader`（15s/256KB） |
| 安装链 P0/P1 | `4172548`/`3922729` | `UPGRADINGPRODUCTCODE` 条件、RFC3161 时间戳×6、Run 按值清理、`Impersonate=yes`、`RemoveCertificateOnly`+指纹钉扎+多用户守卫 |
| CI | `eaf56d3`+ | `windows-installer` job：WiX 6.0.2 钉版（7.0.0 实测不兼容）、无头 runner 的证书信任改 LocalMachine、signtool 回退解析 |
| 真机探针 | `96f4f7b` | 原生 C++ `dedup-probe` 走真实 `ActivatableClassId` 激活链 |
| T13 更新检查 | `ff9a376` | GitHub Releases `latest` + 每日节流 + toast 链接式更新（绝不自动下载安装） |
| T14 架构声明 | `d172500` | x64-only 定稿，arm64 启用条件清单留档 |
| T19 异步化 | `95ca698` | `resume_background`+`get_strong`+引用参数拷贝；90s→15ms |
| T15 发布 runbook | `40e12da` | 三套版本对齐、tag 约定、发版仓指针检查、证书轮换、dry-run 清单 |
| 1603 根因 | `6ae5154` | `exit 0` 修正 `-Command` 的 `$?` 退出码语义 |

## 5. 真机验证矩阵

| 环境 | 验证内容 | 结果 |
|---|---|---|
| 22631 远端（SSH/非 GUI） | 兼容层 装→遗留迁移→重装幂等→卸载全净→再装功能（PEB patch 日志实证） | ✅ |
| 同上 | dedup-probe：4 同名文件走 C++ fallback 与 keeper 管道**双路径收敛** | ✅ |
| 同上 | T19：`TransferToAsync` 15ms 返回、`op.get()` 160s 正常完成 | ✅ |
| 26200 本机 | 舞台化残留 → 弹窗 → UAC → 卸载脚本 → 全清，应用存活 | ✅ |
| 26200 本机 | 1.1.2→1.1.3→1.1.4→1.1.5 装/升/卸矩阵：`Skipping action` 实证、证书双 store 按指纹净除、Run 双向、签名 Valid+时间戳 | ✅ |
| CI | `windows-installer` job 全绿 | ✅ |

**未覆盖面（诚实声明）**：跨用户杀进程隔离只有代码级结论（测试机单会话）；ARM64 未验证（无硬件）。
2026-10-07 真人 GUI 首轮：22631 真机微信转发面板出现「微信流」→ 选中后入口选择器正常弹出（期间暴露并修复 T21 认证误杀 shim 客户端的回归）。投递端到端与多同名文件的 GUI 观感留待继续测试。

## 6. 关键决策记录

- **兼容层与主安装包分离分发**：机级改动只在 <26100 需要，日落条款=OS 升级后应卸载；
  主程序在 ≥26100 主动检测残留并引导清理（T11 已验证该闭环）。
- **T13 更新=通知不代劳**：GitHub Releases 查版本，toast 给 release 页链接，下载安装由
  用户手动完成——与"透明可审计"原则一致；`releases/latest` 天然排除 draft/prerelease。
- **T14=x64-only 是声明而非遗漏**：WiX arm64 分支保留，启用条件（ARM64 shim 编译+真机）
  写死在 runbook/审计里。
- **T19 的根因教训**：C++/WinRT 协程 `initial_suspend` 是 `suspend_never`——没有
  `co_await` 的协程体**整个跑在调用线程**；而一旦挂起，**引用参数在帧里只存引用**、
  `this` 也可能先死。修复必须同时满足：持 `get_strong()` + 挂起前把引用参数拷成值。

## 7. 遗留事项

| 项 | 性质 | 阻塞者 |
|---|---|---|
| SignPath OSS 配置 | 网页端操作 | 用户 |
| 发版仓库决策 | `UpdateChecker` 现指 `freestylefly/WeChatBridge`；若发在 `xiangmingAI` 仓需改端点再发版 | 决策 |
| 首次发版 dry-run | runbook §8 验收 | 发版时点 |
| GUI 链路肉眼验证 | 微信面板实测一次 | 环境 |

## 8. 数字

- 提交：本轮 15 个 commit（`f2ec4b7..6ae5154`），44 文件 +1706/−196
- 测试：**337 全绿**（Windows.Tests 304 + AppTests 33，新增含路径穿越/管道/更新检查 26 例）
- 版本：应用安装包 1.1.5，兼容层 zip 1.0.2
- 签名：dev 证书 + RFC3161 时间戳全产物 Valid
- 远端 22631 测试机：兼容层 1.0.2 在装，staging 在 `C:\CompatTest`（**勿用 `C:\TTShim` 放测试文件**——卸载会清空）

## 9. 经验教训（给未来的维护者）

1. **`Permanent="yes"` 的代价**：trust MSI 标了 Permanent 后卸载序列里 CA 根本不跑——
   "看起来配对了"不等于"真的会跑"，卸载路径要拿真机验证。
2. **`powershell -Command` 退出码即 `$?`**：被 SilentlyContinue 抑制的错误记录照样把
   退出码打成 1——QuietExec 日志里出现的 1603 九成是这个。
3. **协程引用参数是陷阱**：`co_await` 之前把所有 `const&` 参数拷成值，把 `this` 用
   `get_strong()` 钉住；否则挂起点之后全是悬空。
4. **测试暂存目录选错的代价**：`C:\TTShim` 被卸载脚本清空，一轮测试数据被连带带走——
   固化为 `C:\CompatTest`。
5. **交付脚本钉 PS5.1 是特性不是债**：它们要跑在用户机器 inbox PowerShell 上。
6. **审计文档当唯一事实源**：发现→编号→修复→验证全在同一文档里滚动，复盘本文只引用不重复。
