# 微信「选择电脑中的应用」兼容层（独立分发）

> **这不是微信流主程序的一部分。** 这是一个独立的实验性兼容补丁，让
> 微信 4.x「转发到其他应用 → 选择电脑中的应用」能枚举到微信流及其它
> 系统分享目标。支持两种环境：
>
> - **x64 Windows 11 23H2（22631，build < 26100）**：完整模式——IFEO 钩子
>   + API 元数据 + 类注册 + 开机守卫。
> - **ARM64 Windows ≥ 26100**（如 ARM 云桌面/骁龙本）：精简模式——微信只有
>   x64 版，而系统自带的 `TransferTargets.dll` 是纯 ARM64，x64 微信加载它
>   必失败（0x800700C1）。此模式**只把 3 个 WinRT 类注册改指到 x64 shim**，
>   不用 IFEO、不改 PEB、不写 WinMetadata、不需要元数据（系统自带）。
>
> x64 Windows 11 24H2（≥ 26100.7015）**不需要也不要安装**本补丁——系统
> 自带 `TransferTargetWatcher`，安装脚本会拒绝。ARM64 + build < 26100
> 也不支持（微信按 build 号决定是否调用该 API，shim 永远不会被加载）。
>
> **生命周期**：23H2 的完整模式随 23H2 一起归档（企业/教育版
> 2026-11-10 到期）。**x64 升级到 24H2 前请先卸载**；ARM64 模式可长期
> 使用，直到微信发布 ARM64 原生版。

## 它做了什么（知情权必读）

| 改动 | 位置 | 模式 |
|---|---|---|
| 自研 WinRT 兼容层 | `C:\Program Files\TransferTargetShim\TransferTargetShim.dll` | 两者 |
| API 元数据 | `C:\Windows\System32\WinMetadata\Windows.ApplicationModel.DataTransfer.*.winmd` | 仅 x64 |
| 激活类注册 | `HKLM\SOFTWARE\Microsoft\WindowsRuntime\ActivatableClassId\Windows.ApplicationModel.DataTransfer.*` | 两者（ARM64 上是改已有键的 DllPath，原值原样备份） |
| **IFEO 调试器钩子** | `HKLM\...\IFEO\{Weixin.exe, shareSender.exe}\Debugger` → `WeiLaunch.exe` | 仅 x64 |
| 开机守卫任务 | 计划任务 `WeChatBridge-CompatGuard`（SYSTEM，开机触发） | 两者：x64 下系统升到 ≥26100 自动整体摘除；ARM64 下注册被系统更新还原时自动写回 |

机制说明：微信插件硬性要求系统 build ≥ 26100。**x64 模式**在系统侧补齐
该 API，并通过 IFEO 让微信进程自认是 26100（PEB 版本欺骗）——**它会钩住
微信的启动链**，是主要风险所在（详见下文）。**ARM64 模式**不需要任何进程
注入：微信本来就会调用这个 API，只是激活失败，把类注册改指到 shim 即可。

边界同样明确：**本补丁不读聊天数据、不联网、不改微信文件、不收集遥测、
不影响登录/支付/收发消息**——钩住的只是分享面板枚举这一个 API 面；
进程退出后不留驻留代码。全部源码公开可审计，zip 内二进制带签名，
卸载按"先摘钩子再删文件"可完全回退。

## 安装

```
解压 zip → 双击 Install-CompatLayer.cmd（弹 UAC 点是即可）。

等价命令行：pwsh -ExecutionPolicy Bypass -File .\Install-CompatLayer.ps1
装完重启微信生效。
```

## 卸载 / 紧急回滚

```
双击 Uninstall-CompatLayer.cmd（或 pwsh -ExecutionPolicy Bypass -File .\Uninstall-CompatLayer.ps1）
```

卸载顺序保证安全：先删 IFEO 钩子（x64 模式），再删文件——微信永远不会因
Debugger 指向不存在的文件而启动失败。ARM64 模式卸载会把 3 个类注册的
DllPath、值类型和 ACL 原样恢复到安装前状态。

两道自愈兜底（开机守卫任务 `WeChatBridge-CompatGuard`）：

- **x64 系统升级到 ≥26100** → 守卫自动摘除全部钩子/注册/元数据并自删，
  不会遮蔽系统真实现（WeiLaunch 里也有第二道防线：检测到真实
  build ≥26100 时不再做 PEB 补丁，仅原样启动）。
- **二进制被杀软/手工删除但 IFEO 残留** → 守卫清除悬空 Debugger，
  微信恢复可启动。
- **ARM64：Windows 更新把类注册改回系统 DLL** → 守卫检测到后自动写回
  shim 注册；二进制被删则恢复原注册并自删。

**微信突然打不开的应急处理**（仅 x64 模式需要；不用脚本，手动十秒）：
管理员 PowerShell 执行——

```powershell
Remove-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options\Weixin.exe' -Name Debugger
Remove-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion\Image File Execution Options\shareSender.exe' -Name Debugger
```

## 已知风险与副作用（安装前请阅读）

- IFEO+Debugger 是安全软件重点监控的持久化手法：杀软/EDR 可能拦截、
  报警或自动清理——清理后**微信将无法启动**，需按上面应急处理恢复。
  （仅 x64 模式；ARM64 模式没有 IFEO。）
- 微信进程看到的 OS build 被伪报为 26100，可能点亮微信其它
  "≥24H2 启用"的代码路径；上报遥测的系统版本也是伪值。（仅 x64 模式）
- 类注册在机器级 WinRT 激活表：理论上影响同机所有调用这组 API
  的进程；x64 升级到 24H2 后**必须先卸载本补丁**，否则会遮蔽微软真实现。
- 机器级 IFEO 影响同机所有 Windows 用户的微信。（仅 x64 模式）
- **ARM64 模式特有**：注册指向的是 x64 shim——**原生 ARM64 进程**调用
  `TransferTargetWatcher` 会激活失败。目前这个 API 基本只有微信在用
  （微信是 x64 版，走的正好是 shim），但今后若有原生 ARM64 应用用到该
  API 会受影响；此时请卸载兼容层或等 ARM64X 版本。
- Windows 累积更新可能还原系统目录/注册表改动 → 守卫会在下次开机时
  自愈（ARM64）或重新运行安装脚本（x64）。
- 本补丁不修改微信任何文件、不读取聊天数据，但属于对第三方软件
  运行环境的干预——**请自行评估贵司合规要求后使用**。
- **第三方软件协议与账号风险（明示）**：x64 模式对微信进程做 IFEO
  调试器注入和 PEB 内存修改，技术上属于对软件运行环境的篡改，几乎必然
  超出《微信软件许可协议》允许的范围；ARM64 模式不碰微信进程，但
  机器级 WinRT 注册改写仍属系统级修改。腾讯侧可能据此对账号采取
  风控措施。**使用即表示自行承担账号侧风险。**

## 文件清单

| 文件 | 作用 |
|---|---|
| `TransferTargetShim.dll` | WinRT 兼容层（枚举分享目标、接管 TransferToAsync） |
| `WeiLaunch.exe` | IFEO 启动器（调试上下文拉起真身 + PEB build 改写） |
| `Windows.ApplicationModel.DataTransfer.winmd` | API 元数据 |
| `shim.ps1` | 底层安装原语（备份/元数据/注册表/卸载/状态） |
| `Install-CompatLayer.ps1` / `Uninstall-CompatLayer.ps1` | 安装/卸载入口（PowerShell） |
| `Install-CompatLayer.cmd` / `Uninstall-CompatLayer.cmd` | 双击入口（自带 UAC 提升，无需开终端） |

## 源码与完整文档

仓库：`windows/tools/TransferTargetShim/`（`build.cmd` 一键构建）。
背景与副作用分析：`docs/exploration/微信转发面板-22631根因分析与兼容层部署.md`。
