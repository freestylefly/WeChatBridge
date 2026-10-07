# Windows 安装/卸载/签名与合规整体审计（2026-10-06）

审计对象：主程序安装链（`scripts\build-installer.ps1` → `packaging\msi\*` → Burn Bundle → 稀疏 MSIX 注册）、卸载/升级链、签名与 CI 保障、对外协议与合规适配、兼容层（TransferTargetShim）分发。方式：全量读码 + 交叉核对，未含真机执行——每条 TODO 附验证方法。

## 0. 现状链路速览

```
build-installer.ps1
  ├─ dotnet publish（主程序 + ShareTarget，self-contained，共享一份运行时）
  ├─ 版本一致性断言 + 运行时文件断言 + 陈旧 payload 清理
  ├─ 导出 dev 证书（leaf + 自签 root）→ payload\certs\
  ├─ pack-msix.ps1 → Test-SharePackage.ps1（分享格式/EXE 身份/PRI 一致性/资产 四重校验）
  ├─ signtool 签 主exe/helper exe/msix
  ├─ CertificateTrust MSI（per-machine，证书导入 LocalMachine，Permanent）
  ├─ Package MSI（per-user 免提权，HKCU + LocalAppData；deferred QuietExec 跑注册脚本）
  ├─ Burn Bundle（SelfContained 链：Trust MSI → 主 MSI）→ 引擎 detach/sign/reattach → 整包签名
  └─ 签名校验 + 私钥扫描 + SHA256SUMS
```

注册（安装时）：`Register-ShareTarget.ps1` 校验证书信任（`-CertificateTrustPrepared`）→ 校验 MSIX 签名 → 杀旧进程 → `Add-AppxPackage -ExternalLocation` → 启动 `--registration-check` 探针核对 PackageFullName/AUMID。
卸载：MSI `UnregisterShareTarget` CA（`Installed AND REMOVE`）→ 杀进程 + `Remove-AppxPackage`。
兼容层：独立 zip 分发（§8.4），安装/卸载/健康检查已在此轮加固，日落计划已定。

**做对了的地方**（不重复列入 TODO）：身份探针实跑验证、私钥不出包扫描、版本/运行时双重断言、引擎分离签名、per-user 免提权架构、证书信任与原用户注册分离（标准用户不会误装到管理员账户）、完整的 LICENSE 随包与 UI 展示、稀疏包枚举对抗逻辑全部有注释和 CI 校验。

## 1. 发现清单（按严重度）

### P0 —— 会在真实使用里咬人

**F1 升级链可能把分享入口卸没**
`Package.wxs` 的 `MajorUpgrade` 未显式指定 Schedule（WiX v4 默认 afterInstallExecute）→ 新 MSI 的 `RegisterShareTarget` 已跑完，旧 MSI 卸载阶段的 `UnregisterShareTarget`（条件 `Installed AND REMOVE`）随后执行 `Remove-AppxPackage`——同包包名相同（`WeChatBridge.Windows.ShareTarget`），**新注册可能被旧卸载顺手删了**，升级后分享面板入口消失。

**F2 全部 Authenticode 签名无 RFC3161 时间戳**
`build-installer.ps1` 5 处 `signtool sign /fd SHA256` 均无 `/tr /td`。leaf 证书有效期 2 年，到期后已发布的 Setup.exe/MSI 签名直接失效（`Get-AuthenticodeSignature` 变 NotTrusted），SmartScreen 与部署校验全断。

**F3 开机自启 Run 键卸载残留**
`LaunchAtLogin` 运行时写 `HKCU\...\Run\WeChatBridge.Windows`（默认开），MSI 不感知该值 → 卸载后残留指向已删除 exe 的自启项。

**F4 杀进程 CA 越权跨用户**
`KillRunningInstances` 是 `Impersonate="no"` 的 deferred CA → 跑在 LocalSystem，per-user 安装却会杀掉**同机所有用户**的 WeChatBridge 进程（别人正在粘贴也照杀）。

### P1 —— 信任与可复现性

**F5 自签 Root CA 永久注入 `LocalMachine\Root`**
`CertificateTrust.wxs` `Permanent="yes"`：用户卸载后信任锚永存，且无从感知。dev 私钥（构建机 `CurrentUser\My`）一旦泄露，所有装过本软件的用户机器即为攻击者敞开受信签名通道。这是全链路最大信任面。

**F6 证书导入无指纹白名单**
`Register-ShareTarget.ps1 -TrustCertificateOnly` 装什么信什么，不核对期望指纹（纵深防御缺一层）。

**F7 WiX 扩展目录硬编码个人路径**
`build-installer.ps1` / `build-bundle.ps1` 默认 `D:\WeChatB-Hub\_scratch\tools\wixext`——换机/CI 直接不可复现。

**F8 CI 不覆盖安装链**
`ci.yml` 的 Windows 只 build+test+`makeappx pack` 干校验；MSI/Bundle 能否构建无人看管。

**F9 `Unregister-ShareTarget.ps1` 零日志**
卸载失败无声无息（Register 侧有完整 Log 可对照）。

**F18 兼容层 C++：同名文件去重死循环（真 bug）**
`InboxHandoff.cpp` 的 `HandoffToWeChatBridge` 重名处理：第三个同名文件永远产出同一个 `名 (2).ext`，`while (find(used, name))` 永不退出 → shareSender 挂起。微信批量导出图同名场景（一堆 `image.jpg`）真实可触发。

### 应用本体审查补充（2026-10-07）

**F22 `manifest.json` 的 `relativePath` 未限制在批次目录内（路径穿越）**
`InboxReader.Batch` 直接 `Path.Combine(directory, item.RelativePath)`，`..\..\` 可逃逸批次目录。信任模型：Inbox 目录任何同用户进程可写——包括跑在微信插件进程里的 shim（它本来就在写这套协议）。伪造 manifest 的后果链：① 用户在历史里点「删除」→ `Discard(ReadyItem)` → `TrashOrRemove(item.FullPath)` 把任意用户文件送进回收站；② 伪造项被当 payload 写剪贴板/投递。修法：`GetFullPath` 后断言 `StartsWith(batchDir + Path.DirectorySeparatorChar)`，`InboxReader` 与 `Program.cs` 的 `TryWriteClipboard` 两处都加。

**F23 keeper 管道无客户端认证 + gate 持有点过早**
`SharePipe.cs`/`Program.cs` 的 `NamedPipeServerStream` 用默认 ACL，同用户任意进程可连上推送假分享（弹 picker、往 inbox 塞路径）；更严重的是 `HandleStubShareAsync` 在 `ReadLineAsync` 读 payload **之前**就持有容量 1 的 `ActivationGate`——只连接不发数据的客户端把 gate 永久占住，后续所有分享（含 keeper 自己的激活）全部冻结。修法：读行（限时 + 行长上限）放到拿 gate 之前；`GetNamedPipeClientProcessId` 校验客户端进程归属本安装目录。

### P2 —— 规划与整洁

**F10** `AppxManifest.xml` `MaxVersionTested="10.0.26100.0"` 落后于 26H2（26300）。
**F11** `Bundle.wxs` 注释自称 "framework-dependent build"，实际发布走 `-SelfContained`；RemotePayload runtime pin 表成为无人更新的维护负担。
**F12** self-contained 携带 .NET 运行时与大量第三方组件，包内无 ThirdPartyNotices/NOTICE 汇总（license 合规小项）。
**F13** 证书 CA 失败时用户只见 MSI 通用错误（2903 类），诊断成本高。
**F14** 无自动更新通道（Burn 无 Update feed，也无应用内检查更新），发布只能靠用户手动下载。
**F15** 发布形态只 x64：`build-installer.ps1` 硬编码 `payload\x64`，`build-bundle.ps1`/`Package.wxs` 有 arm64 分支但没走通；兼容层 shim 也只 x64——需要明确的架构支持矩阵。
**F16** 证书节奏运维项：root 5 年/leaf 2 年自动续期（`new-dev-certificate.ps1` 处理得当），但 root 重建后老机器需重新导入信任——发布 runbook 要写清楚。
**F17** 兼容层：本轮加固后未做过真机闭环（22631 装/重装/卸/迁移），主程序健康检查弹窗也未实测。

**F19 兼容层 C++：Watcher 两处稳定性坑**
① 析构时 worker lambda 持有的 `self` 若是最后引用，析构跑在 worker 线程上 → `m_worker.join()` join 当前线程 = UB（宿主是微信插件进程）；② `Stop()` 置位 `m_stopping` 后无复位，`Start→Stop→Start` 第二次 Run 空转退出（不发事件不报错）。

**F20 兼容层 C++：日志只增不减 + VersionLie.cpp 死代码（P2）**
`TtdLogAlways`/`weilaunch.log`/`verlie.log` 全部 `C:\TTShim` 无封顶（§8 收尾清理早记录"日志开关"）；`VersionLie.cpp` 是早期 VerifierDlls 方案残留——`build.cmd` 不编译、IFEO 不配 VerifierDlls，PEB 补丁已覆盖其用途，留着误导读者。

**F21 兼容层 C++：`TransferToAsync` 同步阻塞调用线程（P2，已知权衡）**
pipe 等待上限 120s 全部发生在 shareSender 调用线程上（用户在 picker 里决策多久就冻多久）；代码注释说 co_await 曾在协程分发崩溃（0xc0000005）才改同步。shareSender 是插件宿主可接受，但值得排期重查崩溃根因换真异步。

**F24 应用本体杂项硬化（P2，一批做）**
① `HandleStubShareAsync` 的 `ReadLineAsync` 无行长上限——伪造客户端可发无换行数据撑内存；② `KillOtherHelpers` 按 exe 名杀全量，会误杀同名开发副本，建议至少限定同安装目录路径；③ `OpenInObsidian` 的 `GetRelativePath` 对 vault 外文件产出 `..` 段直接拼进 `obsidian://` URI（当前调用点 notes 均在 vault 内，属防御性补一行 `StartsWith("..")` 检查）。

## 2. 优化 TODO 清单（含验证方法）

| # | 优先级 | 任务 | 验证方法 |
|---|---|---|---|
| T1 | P0 | **修升级时序**：`UnregisterShareTarget` CA 条件改为 `Installed AND REMOVE AND NOT UPGRADINGPRODUCTCODE`（或在 `MajorUpgrade` 显式 `Schedule` 并复核） | 装 1.1.0 → 升 1.1.1：`Get-AppxPackage WeChatBridge.Windows.ShareTarget` 仍在且 `Status=Ok`；微信分享面板实测入口在；`msiexec /l*v` 日志确认 Unregister CA 在升级时跳过 |
| T2 | P0 | **签名加时间戳**：所有 `signtool sign` 补 `/tr http://timestamp.digicert.com /td sha256`（SignPath 产物确认其自带时间戳） | `signtool verify /pa` 通过；`Get-AuthenticodeSignature` 的 `SignerCertificate` 外有 countersignature；把系统时钟拨到证书过期后，`Status` 仍 Valid |
| T3 | P0 | **自启残留清理**：卸载 CA 链路删除 `HKCU\...\Run\WeChatBridge.Windows`（放 `Unregister-ShareTarget.ps1`，Get-Process 前先读值比对指向本安装目录再删） | 装→启动 app（写 Run）→卸→`Get-ItemProperty 'HKCU:\...\Run'` 无该值；升级场景值指向新路径且仍在（T1 联动验证） |
| T4 | P0 | **杀进程限定当前用户**：`KillRunningInstances` 改 `Impersonate="yes"`（或换 `util:CloseApplication` 走 RM gracefully） | 双用户同时登录跑 app：A 用户安装/卸载只影响自己的进程；`Get-Process` 在 B 会话仍存活 |
| T5 | P1 | **证书可卸载**：`CertificateTrust.wxs` `Permanent` 去掉，Bundle 卸载主 MSI 后级联移除证书（注意：多产品共用时引用计数） | 装→卸全套：`certutil -store Root` / `certutil -store TrustedPeople` 无 `WeChatBridge Windows Dev*`；升级场景证书不重复导入 |
| T6 | P1 | **证书指纹白名单**：`build-installer.ps1` 把 leaf/root 指纹写入 payload 单一事实文件，`Register-ShareTarget.ps1` 导入前比对 | 替换 `certs\*.cer` 为假证书后安装应在 Register 阶段失败并回滚 |
| T7 | P1 | **构建路径去个人化**：WixExtensionDirectory 默认改为参数必填/env 变量，README 写获取方式（`wix extension add`） | 在干净 agent/CI 无 `D:\WeChatB-Hub` 环境下完成完整 build-installer |
| T8 | P1 | **CI 覆盖安装链**：ci.yml 增加 windows job：安装 WiX 扩展 → `wix build` 两个 wxs（define 测试 payload）→ 断言 MSI 内含 Register/Unregister/certs/LICENSE.rtf；签名段换成自签临时证书跑通 | CI 绿；人为改坏 wxs（如删一个 CA）CI 变红 |
| T9 | P1 | **Unregister 脚本加日志**：复用 Register 的 `%LOCALAPPDATA%\WeChatBridge\Logs\Install` Log 模式 | 人为让 Remove-AppxPackage 失败 → 日志文件记载原因 |
| T10 | P2 | **22631 真机闭环**：远端 192.168.3.18 跑 装→功能验证→重装→卸载→再装 矩阵（新 zip 1.0.1），覆盖本轮全部加固点 | 每步 `shim.ps1 -Action status` 快照对比；卸载后 IFEO/注册表类/winmd/安装目录全净；微信可正常启动 |
| T11 | P2 | **健康检查真机验证**：22631 装兼容层 → 主程序正常（不弹）；换/升到 ≥26100（或注册表伪造 build 验证逻辑分支）→ 弹窗三选各走一遍：立即卸载（UAC→干净）、稍后、不再提醒（settings.json 持久化且不再弹） | 检查项逐项打钩；FindLeftover 三类证据各命中一次 |
| T12 | P2 | 杂项打包（可一批做）：`MaxVersionTested` 抬到 26300；Bundle 注释修正或删除 framework-dependent 分支；payload 加 `ThirdPartyNotices`（`dotnet build` 生成或手动汇总 runtime license）；Register CA 失败前置友好提示 | 重新打包后 `Test-SharePackage` 全过；CI 的 makeappx 校验过 |
| T13 | P2 | **更新策略** ✅ 已定：**GitHub Releases + 应用内检查**。`UpdateChecker` 查 `releases/latest`（API 侧已排除 draft/prerelease），新版本以 toast/托盘气球通知 + 「下载更新」按钮打开 release 页；**应用自身绝不下载或安装**——更新始终是用户可见、可审计的手动步骤。自动检查每天一次（`AutoCheckUpdates`/`LastUpdateCheckUtc` 持久化，通用页开关），手动入口在关于页「检查更新…」和托盘菜单；网络失败静默降级。未选 Burn feed（要维护额外更新清单）和 winget（发版依赖外部审核节奏，且当前是私有 fork 发布） | `UpdateCheckerTests` 9 例覆盖 tag/url 解析、畸形负载、版本比较；实网验证在首次发版时顺带完成 |
| T14 | P2 | **架构矩阵** ✅ 已定：**x64-only**。已写入 `windows/docs/README.zh-CN.md` 与 `packaging/README.md`；`build-installer.ps1` 的 `-r win-x64` 加注释钉死。arm64 启用条件（将来有设备时）：`build-installer -Arch` 参数化 + TransferTargetShim/WeiLaunch ARM64 编译（微信 4.x ARM64 原生 → 注入 DLL 必须 ARM64）+ MSIX `ProcessorArchitecture` + 真 ARM64 机跑 IFEO/winmd/激活/分享全矩阵 | 文档定稿即完成；arm64 路线无硬件无法验证，故声明式关闭 |
| T15 | P2 | **发布 runbook** ✅ 已写：`windows/docs/RELEASE-RUNBOOK.zh-CN.md`——三套版本对齐规则、构建/签名/zip/gh release 命令、tag 数字约定（UpdateChecker 硬约束）、发布仓库指针检查、发布后验证清单、证书轮换 | 待办仅剩 §8 的首次 dry-run 彩排记录 |
| T16 | P1 | **修同名死循环**（F18）：重名后缀递增 `名 (2)/(3)/(4)…ext`，循环保证收敛 | 单元/集成：构造 4 个同名 StorageFile 走 `HandoffToWeChatBridge`，staging 得到 4 个不冲突文件且逻辑退出；22631 真机分享 3+ 同名图验证 |
| T17 | P2 | **Watcher 防御**（F19）：析构 `get_id() != this_thread::get_id()` 才 join 否则 detach；`Start()` 复位 `m_stopping` | 代码评审 + 22631 真机反复唤起/关闭分享面板（Start/Stop/dtor 反复）无崩溃无挂起，shim.log 无异常序列 |
| T18 | P2 | **日志封顶 + 清死代码**（F20）：三处日志写入加体积封顶（如超 1MB 截断保留尾部）或 TTSHIM_DEBUG 关门控默认安静；删除 `VersionLie.cpp`（git 历史可查） | 连续使用一周后日志文件不超上限；构建无 VersionLie 引用；真机功能回归正常 |
| T19 | P2 | **异步化** ✅ 已修：根因=协程帧在挂起期间访问 `this->m_options`，watcher 中途被释放即 0xc0000005。修法=函数头 `get_strong()` 持住生命周期 + `co_await resume_background()` 把主体移交线程池；引用参数（`target`/`parentWindowHandle`）挂起前全部拷贝成值（帧只存引用，不拷必悬空）。工作代码零改动 | ✅ 22631 实测（dedup-probe 增强计时）：`TransferToAsync` **15ms** 返回（原 ~90s 冻结），`op.get()` 160s 后 `Succeeded=1` 完成；4 同名文件经 C++ 路径收敛出 `(2)/(3)/(4)`；无崩溃 |
| T20 | P1 | **relativePath 目录限定**（F22）：`InboxReader.Batch` 与 `TryWriteClipboard` 对 `Path.GetFullPath(Combine(batchDir, RelativePath))` 断言前缀在批次目录内，逃逸项跳过并记录 | 单测：manifest 手填 `..\..\x`、`..\Ready\x`、绝对路径、正斜杠混用 → 全部不进 ReadyItem；正常批次回归 |
| T21 | P1 | **管道认证 + gate 后移**（F23）：payload 行读取（带 10s 超时 + 行长上限如 64KB）移到 `ActivationGate` 之外；`GetNamedPipeClientProcessId` 校验客户端 exe 位于安装目录内，不符即断开 | 单测/脚本：nc 式连接挂起 30s → 正常分享仍被处理；伪造路径 payload → 拒绝并记日志；keeper 正常分享回归 |
| T22 | P2 | **杂项硬化批**（F24）：`KillOtherHelpers` 加同目录路径判定；`OpenInObsidian` 拒绝 `..` 起头的相对路径 | 单测覆盖两处判定；开发副本与正式实例并存时不误杀 |

## 3. 合规立场小结（维持即有判断）

- **主程序**：分享目标注册全部走微软公开机制（稀疏包 + declared shareTarget），无灰区；`DisplayName` 的 U+2060 拼写是对微信过滤规则的规避性对抗，属于产品选择——代码注释已如实记录，保持知情即可。
- **兼容层**：IFEO + PEB 伪报是已确认的灰色手段，当前「独立 zip + 显式安装 + 完整披露 + 可回滚 + 拒绝 24H2 + 日落计划」的分发形态就是合规答案；任何把它并入主安装包/静默化的动向都应否决。
- **证书**：dev 自签 root 注入 `LocalMachine\Root` 是现阶段的过渡妥协（F5/T5/T6），SignPath OV 证书落地后应彻底移除 Root 导入这一步，只留 TrustedPeople 或直接免导入。
- **隐私面**：安装链不联网、不收集数据（Burn 仅按需拉 .NET runtime，self-contained 发布下连这步都没有）；保持。

## 4. 建议执行顺序

T1 → T2 → T3 → T4（一个发版周期内，全部 P0 都是小改动但必须带真机验证）→ T5/T6（签名策略切换前完成）→ T7/T8（CI 化，解放发版手工程度）→ T20/T21（应用本体两处真实安全/稳定缺口，均小改 + 单测）→ T16/T17/T18（兼容层 C++ 修补，T16 是唯一真 bug 优先）→ 重打包 compat zip → T10/T11（22631 真机闭环，把 C++ 改动一起验掉）→ T22 及其余按节奏。

## 5. 执行进度（2026-10-07 批次）

### 已落地（代码/脚本已改，本地验证已过）

| # | 状态 | 实际改动 |
|---|---|---|
| T1 | ✅ 已修+真机验证 | `Package.wxs` UnregisterShareTarget 条件加 `NOT UPGRADINGPRODUCTCODE`；升级矩阵实证见 §5「真机验证」 |
| T2 | ✅ 已修+验证 | 6 处 `signtool sign` 全部补 `/tr http://timestamp.digicert.com /td sha256`（build-installer ×5 + register-dev ×1）；1.1.2 全产物 `Get-AuthenticodeSignature` Status=Valid 且 Timestamper=YES |
| T3 | ✅ 已修+真机验证 | `Unregister-ShareTarget.ps1` 卸载时清理 `HKCU\...\Run\WeChatBridge.Windows`，仅当值仍指向本安装目录；双向实证见 §5 |
| T4 | ✅ 已修+部分验证 | `KillRunningInstances` 两个架构分支都改 `Impersonate="yes"`——deferred CA 回到安装用户上下文，够不着其他用户的进程。升级日志显示 CA 以 impersonated 身份运行且同用户（含提升权限）进程被实际终止；跨用户保护为代码级结论（单会话机器无法构造第二用户） |
| T9 | ✅ 已修 | `Unregister-ShareTarget.ps1` 套用 Register 的 `Logs\Install` 日志模式（含卸载包列表、Run 值决策、FAILED 记录） |
| T16 | ✅ 已修 | `InboxHandoff.cpp` 重名后缀改递增计数 ` (2)/(3)/…`，与 C# `MakeUniqueFileName` 语义一致 |
| T17 | ✅ 已修 | `TransferTargetWatcher` 析构与 `Start()` 都加「self-thread 则 detach、否则 join」；`Start()` 复位 `m_stopping` 并处理上个未退出 worker（否则 `std::thread` 赋值 joinable 对象 = terminate） |
| T18 | ✅ 已修 | `shim.log`/`weilaunch.log` 加体积封顶（1MB/512KB，超限截断留尾部）；`VersionLie.cpp` 已删除（死代码确认） |
| T20 | ✅ 已修 | `InboxReader.TryResolveItemPath`（公开静态）：`GetFullPath` 前缀断言；`InboxReader.Batch` 与 ShareTarget `TryWriteClipboard` 共用——逃逸项跳过不进 ReadyItem |
| T21 | ✅ 已修 | keeper 管道双重加固：① `GetNamedPipeClientProcessId` + 客户端 exe 路径必须等于自身二进制；② `ActivationGate` 移到 payload 读取之后，payload 走 `BoundedLineReader`（15s 超时 + 256KB 上限）。**真人 GUI 回归补丁（2026-10-07）**：认证误杀合法客户端——shim 从 `shareSender.exe` 内部走同一管道，host 不是本 exe 被全拒 → 22631 上每次分享静默降级为 Inbox 直写、picker 不出现。修法：加载了 `Program Files\TransferTargetShim.dll` 模块的客户端进程同样放行；已实测恢复。教训：管道协议有两个合法调用方，白名单要同时覆盖 |
| T22 | ✅ 已修 | `KillOtherHelpers` 加同目录路径判定（仅杀本安装目录同名进程，顺带补 Process dispose）；`OpenInObsidian` 拒绝 `..` 起头相对路径 |
| T5 | ✅ 已修+真机验证 | `CertificateTrust.wxs` 新增 `UntrustSigningCertificate` 卸载 CA（`Before=RemoveFiles`，条件 `REMOVE AND NOT UPGRADINGPRODUCTCODE`）；`Register-ShareTarget.ps1` 新增 `-RemoveCertificateOnly`（钉扎指纹精确删除 + **多用户守卫**：`Get-AppxPackage -AllUsers` 仍有其他用户注册时跳过删证书）；`Bundle.wxs` 摘掉 trust MSI 的 `Permanent="yes"`（原来永不卸载 = CA 永远触发不了，2026-10-08 矩阵暴露）；trust MSI 附带 `fingerprints.json`；扫描扩展到双 store 以清历史遗留 |
| T6 | ✅ 已修 | `build-installer.ps1` 在 `certs\` 落 `fingerprints.json`（leaf/root 指纹）；`Register-ShareTarget.ps1` 导入/删除前一律经 `Open-PinnedCertificate` 比对，不匹配即抛错拒绝 |
| T7 | ✅ 已修+验证 | `WixExtensionDirectory` 三级回退：`-WixExtensionDirectory` → `env:WECHATBRIDGE_WIXEXT` → `~\.wix\extensions`（`wix extension add --global` 落点）。新增 `Get-WixExtension` 解析器同时支持 nupkg 解压布局（`pkg\wixext6\`）与全局缓存布局（`pkg\<ver>\wixext6\`），并兼容 bal/BootstrapperApplications 命名差异；1.1.5 构建在不设任何环境变量下完整通过 |
| T8 | ◐ 已建待跑 | `ci.yml` 新增 `windows-installer` job：WiX 6.0.2 + 四个扩展钉死 6.0.2（7.0.0 与 WiX6 不兼容，实测）、CI 临时自签证书链（Root 进 CurrentUser\Root 保证验签 Valid）、全流程 `build-installer.ps1` 实跑（含时间戳签名与签名校验）、产物上 artifact。KillRunningInstances 的 1603 退出码归此轮排查。待推送后观察首跑 |
| T12 | ◐ 部分 | Bundle.wxs 头部的 "framework-dependent" 过期注释已按实际双模式重写；MaxVersionTested 26300 抬高不做（未实机测试的版本号不是诚实声明）；ThirdPartyNotices 汇总仍待 |

### 验证已跑

- `dotnet build windows/WeChatBridge.Windows.sln -c Release`：0 警告 0 错误（TreatWarningsAsErrors 开着）
- `dotnet test`：328 通过 / 0 失败（新增 `InboxConfinementTests` 3 类 10 例 + `BoundedLineReaderTests` 7 例）
- `package-compat.ps1 -Version 1.0.1` 重打包成功（顺带修脚本：midlrt 走 stderr 导致 EAP=Stop 下 NativeCommandError，`cmd /c "build.cmd 2>&1"` 内合并解决）；zip 7 文件结构验证通过
- 全部改动 .ps1 PSParser 零错误；`CertificateTrust.wxs` 与 `Package.wxs` 用本地 WiX 冒烟编译出真实 MSI（dummy payload）

### 真机验证：本机装→升→卸矩阵（2026-10-08，WIN-GIGEGUGB6JU\woniu，build 26200）

产物 1.1.2 / 1.1.3 / 1.1.4 均经完整 `build-installer.ps1` 产出并签名。

- **T2** ✓ Setup.exe / 主 MSI / CertificateTrust MSI / MSIX 全部 `Status=Valid` + `Timestamper` 证书存在（RFC3161 countersignature 生效）。
- **T1** ✓ 1.1.2→1.1.3 升级：旧产品移除 pass 中 `UnregisterShareTarget` 日志实证 `Skipping action (condition is false)`（`UPGRADINGPRODUCTCODE` 置位）；升级后包 `1.1.3.0 Status=Ok`，无注销/注册空窗。
- **T4** ✓ CA 以 impersonated 用户身份跑，同用户进程（含提权启动的 `WeChatBridge.Windows`）被实际终止；跨用户隔离为代码级结论。**1603 已查明并修复**（2026-10-09）：`powershell -Command` 把 `$?` 当退出码——`Get-Process` 找不到进程时即便 `SilentlyContinue` 抑制显示也会留下错误记录使 `$?` 为 false → 退出码 1 → QuietExec 记 1603。即"没进程可杀"的正常场景反而报失败。修法：命令尾加 `exit 0`（该 CA 本就 `Return="ignore"` 尽力而为）。1.1.5 重打包实测：安装日志 `KillRunningInstances. Return value 1`，全日志无 1603。
- **T3** ✓ 双向：Run 指向 dev4 开发副本时卸载**保留**（负例）；Run 指向安装目录时卸载**删除**（正例）。测试结束后已把 Run 恢复为 dev4 原值。
- **T5** ✓（修了两轮）：第一轮发现 `Permanent="yes"` 让 trust MSI 从不被卸载 → 摘掉 Permanent + 脚本加 `-AllUsers` 多用户守卫；第二轮 1.1.4 实测：卸载后 `Appx REMOVED`、`Root/TrustedPeople` 钉扎证书按指纹删除（脚本日志：`removed 40ED85.. TrustedPeople / 2A728B.. Root`，user=S-1-5-18）、`C:\Program Files\WeChatBridge` 与 App 目录全清。
  - 遗留观察：本机 `TrustedPeople` 里有一张 root 指纹的历史遗留（上一代流程放错 store，非现行安装器产物）——脚本现已改为对 leaf/root 都扫描两个 store，该残留会在下次卸载时顺带清掉。
- **T7** ✓ `env:WECHATBRIDGE_WIXEXT` 生效，三轮完整构建通过。

### 待真机/外部条件

- **T10**（22631 闭环）✅ **2026-10-08 已于 192.168.3.18 跑通**：从「IFEO 指向旧 `C:\TTShim\WeiLaunch.exe` + 无 install-state.json」的遗留态出发——① 安装迁移：白名单识别旧自家钩子，备份记 `null`，IFEO 指向新安装目录 ✓；② 重装幂等 ✓；③ 卸载：IFEO 删除（**未还原**悬空旧值，正中加固点）、注册表类清除、`WinMetadata`/注册表 ACL owner 回 TrustedInstaller、安装目录与 `C:\TTShim` 全清 ✓；④ 再装后 `Start-Process Weixin.exe` 走通 IFEO→WeiLaunch→PEB patched（`weilaunch.log` 实证 pid=47536 build=26100）✓。
  - 附带发现并已清理：远端残留一个**上一代部署**遗留的裸 `Windows.ApplicationModel.DataTransfer.winmd`（同尺寸异哈希，现行 shim 只装/卸 5 个 per-class winmd，不产生该文件）——防污染起见已删。教训：不要在 `C:\TTShim` 内放测试暂存（卸载会连带清空），本轮起远端暂存固定在 `C:\CompatTest`。
  - 未覆盖：GUI 分享全流程需要图形会话；发现路径代码未变，历史上同机已验证。
- **T16**（同名去重）✅ **2026-10-08 远端 22631 实测**（无 GUI 依赖）：新增 C++ 探针 `tools/TransferTargetShim/tests/dedup-probe.cpp`——构造 4 个同名文件的 DataPackage，经 `ActivatableClassId` 注册激活 shim 的 `TransferTargetWatcher`，`IsSupported=1`，枚举到 WorkBuddy/Weixin/微信流三个目标，`TransferToAsync` 选定 `Share.Hub`。**两条路径都验**：
  - jpg 路径：keeper 拒绝非 ZIP → `HandoffToWeChatBridge` 回退 → Ready 批次含 `probe-photo.jpg`/`(2)`/`(3)`/`(4)`，manifest 四项齐全，`Staging` 无残留 ✓（修复点直接命中）
  - zip 路径：keeper 管道 `{"ok":true}` → 同样收敛出 `probe-chat.zip`/`(2)`/`(3)`/`(4)` ✓
  - 附带观察：TransferToAsync 同步阻塞实测 ~90s（picker 在无 GUI 会话下吃满 keeper 预算），印证 T19 异步化的价值；远端 keeper 是旧版（只收 ZIP），不影响结论。
- **T11**（健康检查弹窗）✅ **2026-10-08 本机（build 26200）实测**：舞台化残留（`Program Files\TransferTargetShim` + 卸载脚本）→ 交互启动 dev5 构建 → 「兼容层需要清理」对话框弹出 → 点「是」→ UAC 提权运行目录内 `Uninstall-CompatLayer.ps1` → InstallDir 与 `C:\TTShim` 全清、IFEO 无残留、应用存活。检测仅认安装目录/WeiLaunch 钩子/shim DllPath 三种独有证据，不碰系统自带 winmd。
- **T8**（CI job）✅ **2026-10-08 首跑通过**（run 37495866408，`windows-installer` success）：WiX 6.0.2 + 扩展 6.0.2 钉版、临时证书链、全流程签名（含 digicert 时间戳）、签名校验、产物上传。迭代中修了两个首跑缺陷：① CurrentUser\Root 信任弹窗会挂死无头 runner → 改 LocalMachine\Root；② runner PATH 无 signtool → build-installer 加 Windows Kits 回退解析。（1603 后续已查明修复，见 T4 行。）
- **T13**（更新策略）✅ **已实现**（见总表行）：GitHub Releases 通道 + `UpdateChecker` + 通用页开关 + 关于页/托盘手动入口 + 每日节流；9 个单测。待办只剩首次真实发版时的端到端验证。
- **T19**（异步化）✅ **已修并 22631 实测**（见总表行）：根因=协程挂起期访问已释放 watcher 的 `m_options`；修法=`get_strong()` + `resume_background` + 引用参数提前拷贝。`TransferToAsync` 从 ~90s 冻结降到 15ms 返回，后台交接正常完成、去重无回归。剩余未覆盖面：微信真实 GUI 链路的肉眼确认。
- **T14**（架构矩阵）✅ **x64-only 声明已落地**：两处 README + `build-installer.ps1` 钉死注释；arm64 启用条件清单见总表行。
- **T15**（发布 runbook）✅ 已落地 `RELEASE-RUNBOOK.zh-CN.md`；其中揭示一个真问题——`UpdateChecker` 固定查 `freestylefly/WeChatBridge`，若 Windows 版改在 `xiangmingAI/WeChatBridge` 发布需先改端点再发版（runbook §1 已列为发版前检查项）。

### 兼容层安全加固批次（2026-10-09 全面风险复查后）

针对兼容层做完整风险盘点（安全/权限扩散/法律合规）后落地的修复，全部已部署到远端 22631（compat 1.0.3）并实测：

| 发现 | 修法 | 验证 |
|---|---|---|
| zip 内二进制全部未签名（IFEO+无签名 exe = 教科书式持久化特征） | `package-compat.ps1` 复用安装器 dev 证书对 `TransferTargetShim.dll`/`WeiLaunch.exe` 签名（证书缺失时警告不失败）；1.0.3 两者 `Status=Valid` | ✅ 签名+时间戳实证 |
| 系统升 ≥26100 后残留注册会**遮蔽微软真实现**（原只靠 README 叮嘱卸载） | 双保险：① 新增开机守卫任务 `WeChatBridge-CompatGuard`（SYSTEM），检测到 build≥26100 时自动摘除 IFEO/类注册/winmd/文件并自删；② `WeiLaunch` 内 `RtlGetVersion` 检查——真实 build≥26100 时**拒绝打 PEB 补丁**，降级为普通启动 | ✅ 守卫任务远端注册 Ready，`guard` 动作实测 |
| 二进制被杀软删除但 IFEO 残留 → **微信彻底无法启动**（Debugger 指向缺失文件） | 同一守卫任务检测 `WeiLaunch.exe` 缺失时清除悬空 IFEO 钩子（只删自家的，绝不碰第三方） | ✅ 远端实测：改名 WeiLaunch.exe → guard 自动清掉两个钩子 → 恢复后重装复原 |
| ARM64 Windows 上 x64 WeiLaunch 无法调试原生 ARM64 微信 → 装了直接坏启动链 | `Install-CompatLayer.ps1` 加架构检查（`PROCESSOR_ARCHITEW6432` 优先），非 AMD64 拒绝安装 | 代码级（本机/远端均 x64） |
| 管道认证放宽后的残口：任意进程 LoadLibrary shim DLL 即可获得客户端身份 | keeper 加宿主映像白名单——客户端 exe 必须是 `shareSender.exe`/`Weixin.exe`（IFEO 实际钩住的两个进程）之一，且加载了 Program Files 下的 shim DLL | ✅ 探针实测：probe.exe 被白名单拒绝 → 自动走 C++ inbox 回退成功（`TransferToAsync` 31ms 返回，hr=0） |
| `C:\TTShim` 硬编码进二进制（无 C: 或目录被删则日志全丢） | `WCB_TTSHIM_DIR` 环境变量可覆盖；两处 `LogA`/`TtdLogRaw` 均加 `%TEMP%` 回退 | 随 1.0.3 部署 |
| 第三方软件协议/账号风险披露不够直白 | `README-CompatLayer.md` 新增明示条款：IFEO+PEB 修改超微信许可协议范围、账号风控风险自负 | 文档级 |
| PEB 偏移硬编码无防御 | 维持现状并已记录在案（偏移是 x64 ABI 固定布局，Windows 未改过；`RtlGetVersion` 门控已限制生效范围） | 接受 |

| 22631 用户不知道要去装兼容层（发现路径缺失） | 应用内**非阻断**提示条：History 页顶部在「OS<26100 且无兼容层证据」时显示说明+文档链接（`CompatLayerStatus.NeedsCompatHint` / `DocsUrl`）。合规红线：**只指路不代装**——应用永不替用户下载安装机器级干预补丁 | ✅ 4 个新单测；本机 26200 下不显示 |
| 提示条位置/向导联动（用户反馈修订） | 横幅从记录页上移到**窗口顶部全宽红条**（WarnFill）；向导第 1 步注册检测卡整合兼容层判定——层缺失时卡片转警告态"当前系统版本不支持分享面板枚举"并出「查看兼容层说明」按钮，第 4 步摘要同步 | 待远端 GUI 实测 |
| build 号门槛过于绝对（微软若回移 API 到低 build 会误判） | 红条判定改为**能力探测**：`CompatLayerStatus.CanActivateWatcher` 在 MTA 线程上直接 `RoGetActivationFactory("…TransferTargetWatcher")`——系统有原生 API 或兼容层已装（ActivatableClassId 注册生效）→ 激活成功不显示；22631 无层 → 类未注册 → 显示。版本嗅探仍保留在 `OsProvidesRealApi`/`FindLeftover`（≥26100 残留清理提示） | ✅ 单测断言探针结果与宿主 OS 能力一致（本机 26200 实测激活成功） |
| `Lock-MetaDir` 交互式会话下 `/setowner` 失败（err 5）：`/restore` 先还原了 DACL，管理员失去改 owner 权限；SSH 会话碰巧能过掩盖了问题 | `shim.ps1`：抽 `Ensure-PrivType`（`Add-Type` 幂等守卫），新增 `Restore-MetaOwner`——还原 ACL **之前**在进程内启用 `SeRestorePrivilege` 用 .NET `SetAccessControl` 把 owner 设回 TI，不再依赖 icacls 的特权启用时机 | ✅ 远端实测：半路失败的安装重跑通过，owner=`NT SERVICE\TrustedInstaller` |

仍开放（外部依赖/决策项）：SignPath 落地后 zip 二进制换正式签名；微信真实 GUI 链路下白名单的端到端确认（shareSender 在白名单内，代码层已覆盖）；`CompatLayerStatus.DocsUrl` 与 `UpdateChecker.ReleasesApiUrl` 同受发版仓归属决策约束（runbook §1）。
