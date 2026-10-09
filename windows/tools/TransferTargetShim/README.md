# WeChatBridge-WeixinCompat

Windows 11 23H2（build < 26100）上微信 4.x「转发到其他应用 → 选择电脑中的应用」面板枚举兼容层。

> [!CAUTION]
> **这是一个系统级兼容性补丁，不是普通软件。** 安装前请务必阅读下文的风险披露。
>
> - 本项目**不是**微软或腾讯的官方组件，与二者无任何关联。
> - 它会修改**全机器**状态：`System32\WinMetadata` 元数据、HKLM WinRT 激活注册表、
>   `Weixin.exe`/`shareSender.exe` 的 IFEO 调试器钩子，并对微信进程做 PEB 版本号修改。
> - 可能被杀毒软件/EDR 拦截或清除；可能违反《微信软件许可协议》；**账号侧风控风险由使用者自负**。
> - 仅适用于 **x64、build < 26100** 的 Windows。升级到 ≥26100 前**必须先卸载**。

## 适用场景

| 环境 | 是否需要本补丁 |
|---|---|
| Windows 11 24H2+（build ≥ 26100），x64 | ❌ 系统自带 API，不要装 |
| Windows 11 23H2（build < 26100），x64 | ✅ 可选，用于分享面板枚举 |
| ARM64 / x86 | ❌ 安装程序会拒绝 |
| 微信版本 | 实测 4.1.15.13；其它版本未验证 |

完整矩阵见 [docs/compatibility.md](docs/compatibility.md)。

## 安装 / 卸载

1. 到 [Releases](../../releases) 下载 `WeChatBridge-WeixinCompat-<版本>.zip` 和 `SHA256SUMS.txt`。
2. **先核对 SHA256**，再解压到任意文件夹。
3. 双击 `Install-CompatLayer.cmd` → UAC 允许 → 装完重启微信。
4. 卸载：双击 `Uninstall-CompatLayer.cmd`。

完整的安装机制、文件清单、应急手动恢复步骤见 [README-CompatLayer.md](README-CompatLayer.md)。

## 透明度承诺

本仓库公开全部源码（`*.cpp`/`*.ps1`/`*.idl`），因为**闭源分发系统级补丁是不可辩护的**。
任何人都可以审计它对系统和微信进程做的每一处修改。二进制由仓库内脚本本地构建：
`build.cmd` → `package-compat.ps1`。

## 开发仓库

兼容性补丁的开发在 [WeChatBridge](https://github.com/xiangmingAI/WeChatBridge) 主仓库的
`windows/tools/TransferTargetShim/` 目录进行，本仓库通过 subtree 同步源码。
主应用（微信流）与本补丁**独立分发**——应用自身不需要管理员权限，也不会替你安装本补丁。

## License

[MIT](LICENSE) — 按现状提供，不承担任何担保。使用本补丁即表示你理解并接受上述全部风险。
