# Windows 发布 Runbook

适用：微信流 Windows 安装包（Setup.exe / MSI / MSIX）+ 兼容层 zip 的正式发版。
目标：非作者照本文档可以独立完成一次发版。本文档本身是审计 T15 的交付物。

## 0. 前置条件

- 构建机：Windows + .NET 10 SDK + Windows SDK（`signtool`/`makepri`/`makeappx`）+ WiX 6.0.2 及 UI/Util/BootstrapperApplications/Netfx 扩展（`wix extension add --global` 到 `~\.wix\extensions`，或设 `WECHATBRIDGE_WIXEXT`）
- 签名证书：开发期 `CurrentUser\My\<thumbprint>`（默认 `5D4FA84DA21873846053259620653FB595E02761`；旧证书 `40ED85A6…` 私钥已丢失，新包一律用新证书）；正式期走 SignPath（§4）
- 推送 GitHub 需代理：`git -c http.proxy=http://127.0.0.1:7897 push mine`；`gh` 同理加 `HTTPS_PROXY`

## 1. 版本节奏（三处版本，必须对齐）

| 版本 | 位置 | 说明 |
|---|---|---|
| 应用版本 | `windows/Directory.Build.props` 的 `<Version>` | 程序集/文件版本的源头 |
| 安装包版本 | `build-installer.ps1 -Version X.Y.Z` | MSI 版本；脚本会校验五个应用 EXE/DLL 的文件版本与它一致（不一致会让 Windows Installer 升级时静默跳过组件——1.0.1 最低支持版本的来历） |
| 兼容层版本 | `package-compat.ps1 -Version X.Y.Z` | 独立节奏，仅在兼容层代码变更时递增；与安装包版本号不必相同 |

**操作**：每次发版前把 `Directory.Build.props` 的 `<Version>` 改为目标版本并提交；`-Version` 传同一个值。兼容层本轮没改就不重打 zip。

**Release tag 约定（硬约束）**：tag 必须是 `vX.Y.Z` 或 `X.Y.Z` 数字版本——`UpdateChecker` 按此解析，`nightly-*`/`windows-*` 这类非数字 tag 会让更新检查把它当作"无 release"静默跳过。

**发布仓库（发版前确认）**：`UpdateChecker` 固定查询 `freestylefly/WeChatBridge` 的 `releases/latest`。若 Windows 版改在 `xiangmingAI/WeChatBridge`（公开化后）发布，必须先改 `UpdateChecker.ReleasesApiUrl` 并发一版，否则用户的更新检查永远指向错误仓库。

## 2. 构建安装包

```powershell
./windows/scripts/build-installer.ps1 -Version <X.Y.Z> -SigningThumbprint <证书指纹>
```

产物在 `windows/artifacts/dist/WeChatBridge-<X.Y.Z>/`：

- `WeChatBridge-<X.Y.Z>-Windows-Setup.exe`（Burn bundle，用户入口）
- `WeChatBridge-<X.Y.Z>-Windows.msi`（主 MSI）
- `WeChatBridge-<X.Y.Z>-CertificateTrust.msi`（证书信任 MSI：leaf 只进 `LocalMachine\TrustedPeople`，**不写 Root 存储**；签名链已公开受信时完全跳过导入）
- `SHA256SUMS.txt`（自动产出，覆盖上述三件）
- `WeChatBridge-<X.Y.Z>-Windows发布包\`（分发用文件夹）：内放每个产物单独的 zip（Setup.exe / Windows.msi / CertificateTrust.msi 各一，每个 zip 内含该文件 + SHA256SUMS），对外只发这个文件夹里的 zip

自检（构建脚本已含）：签名 Status=Valid + 时间戳存在 + 五个应用文件版本一致 + payload 文件齐全。额外抽查：

```powershell
Get-AuthenticodeSignature .\WeChatBridge-<X.Y.Z>-Windows-Setup.exe  # Status=Valid, Timestamper 有值
```

## 3. 兼容层 zip（仅当 TransferTargetShim 有改动）

```powershell
cd windows/tools/TransferTargetShim
./build.cmd                      # obj\bin\ 下出 DLL/exe/winmd
./package-compat.ps1 -Version <a.b.c>
# -> dist/WeChatBridge-WeixinCompat-<a.b.c>.zip
```

zip 与安装包**分开发布**：它只在 <26100 的旧 Windows 上需要，且带机级注册表/IFEO 改动，披露义务独立于主安装包。

## 4. 签名（SignPath OSS，配置完成后）

- `windows-sign.yml`（workflow_dispatch，input `version`=MSIX 四段版本如 `1.1.5.0`）：构建 → 无签名 MSIX/zip 上传 → SignPath 签名。
- `compat-sign.yml`：兼容层产物签名。
- 仓库需配置 Variable `SIGNPATH_ARTIFACT_CONFIGURATION_SLUG` 指向 `windows/packaging/signpath-artifact-configuration.xml`。
- **当前状态：未完成网页端配置**——在此之前用 dev 证书本地签名发版，并在 release notes 声明自签名。

## 5. 发版

```powershell
$env:HTTPS_PROXY='http://127.0.0.1:7897'
gh release create v<X.Y.Z> --repo <发布仓库> `
  --title "WeChatBridge Windows <X.Y.Z>" `
  --notes <release-notes.md> `
  windows/artifacts/dist/WeChatBridge-<X.Y.Z>/WeChatBridge-<X.Y.Z>-Windows-Setup.exe `
  windows/artifacts/dist/WeChatBridge-<X.Y.Z>/SHA256SUMS.txt `
  windows/tools/TransferTargetShim/dist/WeChatBridge-WeixinCompat-<a.b.c>.zip   # 有变更才传
```

release notes 必含：变更摘要、支持架构（x64 only）、自签名/SmartScreen 提示说明、兼容层披露（机级注册表 winmd/IFEO 钩子，≥26100 应卸载）。

## 6. 发布后验证

1. `api.github.com/repos/<发布仓库>/releases/latest` 返回新 tag（注意 `releases/latest` 排除 draft/prerelease）。
2. 装旧版应用 → 关于页「检查更新…」→ 应弹「发现新版本」toast 且「下载更新」按钮打开正确 release 页（UpdateChecker 端到端首次点亮）。
3. 下载 Setup.exe 装到新机的 装→升→卸 冒烟：安装后包注册 `Status=Ok`；卸载后 IFEO/Run/证书/Inbox 目录状态符合审计矩阵。

## 7. 证书轮换（dev 证书到期/更换）

1. `windows/scripts/new-dev-certificate.ps1` 生成新证书。
2. `-SigningThumbprint` 换新指纹重打安装包——`build-installer.ps1` 会把新指纹写进 `fingerprints.json` 随 trust MSI 分发。
3. 用户机器上旧证书在下次**最终卸载**时由 `UntrustSigningCertificate` 按旧指纹精确清理；升级到新证书包不受影响（trust MSI 按指纹导入新证书）。

## 8. 彩排记录

- [ ] 首次按本文档完整 dry-run 一次（T15 验收项）：____年__月__日，执行人：____，问题记录：____

## 9. 远程测试机部署（SSH 无人值守）

**坑**：`ssh host "Setup.exe /quiet"` 会**静默失败**——Burn 要为 per-machine 的 CertificateTrustMsi 起 elevated engine，而 SSH 是 session-0 无桌面，UAC consent 无处可弹，进程零报错退出（日志只到"Creating a system restore point"或更早）。卸载同样如此。**不要再用 ssh 直接跑 Setup**。

**正确姿势**：把安装/卸载命令写进一个 `.cmd`（避免 schtasks 的引号地狱），用 `/rl HIGHEST` 计划任务跑——任务令牌自带提升，绕过 consent：

```powershell
# 远端执行（已实测于 192.168.3.18，22631）
$jobDir = 'C:\CompatTest\_jobs'; New-Item $jobDir -ItemType Directory -Force | Out-Null
$cmdFile = "$jobDir\install.cmd"
Set-Content $cmdFile -Encoding ASCII -Value '"C:\CompatTest\WeChatBridge-X.Y.Z-Windows-Setup.exe" /quiet /norestart /log "C:\CompatTest\_jobs\install.log"'
schtasks /create /tn WCB-Install /sc once /st 00:00 /rl HIGHEST /ru Administrator /f /tr "cmd /c $cmdFile"
schtasks /run /tn WCB-Install
# 轮询 schtasks /query 直到 Status=Ready，再删除任务
```

注意：`/st 00:00` 会提示"时间已过"但任务照样能手动 `/run`，无碍。验证 `Get-AppxPackage *WeChatBridge*` 的版本和 `Status=Ok`。

其它 SSH 运维细节：

- 远端默认 shell 是 PowerShell，stdin 管道喂脚本（`$s | ssh host 'powershell -Command -'`）在脚本里再嵌套 `powershell -File` 时会互相抢 stdin、输出截断——**复杂的活一律写成 .ps1 传上去再 `-File` 执行**
- 远端脚本文件必须是**纯 ASCII**：PS 5.1 按 ANSI 读无 BOM 的 .ps1，中文字符串会被打散成解析错误
