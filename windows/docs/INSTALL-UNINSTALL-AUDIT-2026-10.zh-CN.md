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
| T13 | P2 | **更新策略决策**：Burn `Update` feed / winget 发布 / 应用内检查更新，三选一并写进规划 | 决策记录进文档；若选应用内检查，加冒烟测试 |
| T14 | P2 | **架构矩阵声明**：README 明确 x64-only（或走通 arm64：payload arch 参数化 + shim arm64 编译 + IFEO 架构子键验证） | 文档定稿；如走通 arm64，需真 arm64 机装一次 |
| T15 | P2 | **发布 runbook**：版本号节奏（Directory.Build.props ↔ build-installer -Version ↔ compat zip 三套版本）、证书替换操作、SignPath 两套 workflow 触发步骤、SHA256SUMS 发布位置 | 按 runbook 由非作者视角走一次彩排发版（可 dry-run） |
| T16 | P1 | **修同名死循环**（F18）：重名后缀递增 `名 (2)/(3)/(4)…ext`，循环保证收敛 | 单元/集成：构造 4 个同名 StorageFile 走 `HandoffToWeChatBridge`，staging 得到 4 个不冲突文件且逻辑退出；22631 真机分享 3+ 同名图验证 |
| T17 | P2 | **Watcher 防御**（F19）：析构 `get_id() != this_thread::get_id()` 才 join 否则 detach；`Start()` 复位 `m_stopping` | 代码评审 + 22631 真机反复唤起/关闭分享面板（Start/Stop/dtor 反复）无崩溃无挂起，shim.log 无异常序列 |
| T18 | P2 | **日志封顶 + 清死代码**（F20）：三处日志写入加体积封顶（如超 1MB 截断保留尾部）或 TTSHIM_DEBUG 关门控默认安静；删除 `VersionLie.cpp`（git 历史可查） | 连续使用一周后日志文件不超上限；构建无 VersionLie 引用；真机功能回归正常 |
| T19 | P2 | **异步化复盘**（F21，规划项）：定位当年 co_await 0xc0000005 根因（winrt 协程在 MTA 线程/无 DispatcherQueue 宿主的生命周期问题方向），评估恢复真异步消掉 shareSender 冻结 | 复现 demo + 修复后 22631 真机 picker 决策期间 shareSender 不冻结（看门狗/日志时间戳佐证） |

## 3. 合规立场小结（维持即有判断）

- **主程序**：分享目标注册全部走微软公开机制（稀疏包 + declared shareTarget），无灰区；`DisplayName` 的 U+2060 拼写是对微信过滤规则的规避性对抗，属于产品选择——代码注释已如实记录，保持知情即可。
- **兼容层**：IFEO + PEB 伪报是已确认的灰色手段，当前「独立 zip + 显式安装 + 完整披露 + 可回滚 + 拒绝 24H2 + 日落计划」的分发形态就是合规答案；任何把它并入主安装包/静默化的动向都应否决。
- **证书**：dev 自签 root 注入 `LocalMachine\Root` 是现阶段的过渡妥协（F5/T5/T6），SignPath OV 证书落地后应彻底移除 Root 导入这一步，只留 TrustedPeople 或直接免导入。
- **隐私面**：安装链不联网、不收集数据（Burn 仅按需拉 .NET runtime，self-contained 发布下连这步都没有）；保持。

## 4. 建议执行顺序

T1 → T2 → T3 → T4（一个发版周期内，全部 P0 都是小改动但必须带真机验证）→ T5/T6（签名策略切换前完成）→ T7/T8（CI 化，解放发版手工程度）→ T16/T17/T18（兼容层 C++ 修补，T16 是唯一真 bug 优先）→ 重打包 compat zip → T10/T11（22631 真机闭环，把 C++ 改动一起验掉）→ 其余按节奏。
