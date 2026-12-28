# WeChatBridge-WeixinCompat

让老版本 Windows 上的微信也能「转发到电脑应用」。

## 这是什么

微信 4.x 的「转发到其他应用 → 选择电脑中的应用」功能依赖 Windows 的
`TransferTargetWatcher` API——这个 API 只在 **Windows 11 24H2（build ≥ 26100）**
之后才存在。如果你还在用 23H2 等更早的系统，分享面板里就是空的：
装好的应用注册了也枚举不到。

本兼容层为旧系统补上这块缺失的能力。装上之后，微信的分享面板就能正常列出
[微信流](https://github.com/freestylefly/WeChatBridge) 等系统分享目标，选中即可转发——
和在新系统上的体验一致。

如果这个补丁帮你省下了升级系统的麻烦，欢迎点个 ⭐ Star 支持一下～

## 谁需要它

| 环境 | 是否需要 |
|---|---|
| Windows 11 ≥ 26100.7015（24H2 2025-11+ / 25H2），x64 | ❌ 不需要——系统自带 `TransferTargets.dll`，装了安装器也会拒绝 |
| Windows 10 22H2 / Windows 11 23H2 / 24H2 早期版本（< 26100.7015），x64 | ✅ 完整模式（IFEO + WinMetadata + 类注册 + 开机守卫） |
| Windows 11 ≥ 26100，ARM64 | ✅ 精简模式（仅改 3 个 WinRT 类注册指向 x64 shim，无 IFEO） |
| Windows 11 < 26100，ARM64 | ❌ 不支持（微信按 build 号门控，安装器会拒绝） |
| 微信版本 | 实测 4.1.15.13；其它 4.x 版本见[兼容矩阵](docs/compatibility.md) |

## 怎么用

1. 到 [Releases](../../releases) 下载 `WeChatBridge-WeixinCompat-<版本>.zip`
   和 `SHA256SUMS.txt`，先核对哈希再解压
2. 双击 `Install-CompatLayer.cmd` → UAC 允许 → 装完重启微信
3. 打开微信 → 转发任意聊天 → 「选择电脑中的应用」→ 面板里应该能看到分享目标了
4. 不想用了：双击 `Uninstall-CompatLayer.cmd`，系统恢复原样

详细的机制说明、文件清单、手动恢复步骤在 [README-CompatLayer.md](README-CompatLayer.md)。

## 安全性说明

**本补丁不会**：

- 读取、上传或触碰任何聊天数据——它只管「让面板能看见分享目标」和「接住转发的文件」
- 发起任何网络连接——代码里没有网络调用
- 修改微信的任何文件，或在微信进程里留驻代码——进程退出即无痕
- 收集遥测、上报信息或联系任何服务器
- 影响微信登录、支付或消息收发路径——钩住的只是分享面板枚举这一个 API 面

**实现上的安全设计**：

- **完全可逆**：卸载按「先摘钩子再删文件」的顺序恢复全部注册表/文件/元数据；
  安装时对原系统状态先备份
- **两道自愈**：开机守卫任务在系统升到 ≥26100 时自动整体摘除；
  二进制被杀软删除时自动清理悬空钩子，微信永远能启动
- **安装器自带防线**：非 x64 拒绝、≥26100 拒绝、IFEO 精确匹配不误伤第三方钩子
- **签名二进制**：release 内 DLL/EXE 带 Authenticode 签名 + SHA256 校验文件
- **全部源码公开**：每一处系统改动都可逐行审计，不需要信任我们说了什么——
  二进制用仓库内脚本本地可复现构建（`build.cmd` → `package-compat.ps1`）

## ⚠️ 风险披露（安装前必读）

透明是第一原则。本补丁的工作方式决定了它**必须**做以下改动：

- 向 `C:\Windows\System32\WinMetadata` 写入自研 WinRT API 元数据，
  并在 HKLM 注册表注册对应的激活类——**机器级、影响全部 Windows 用户**
- 为 `Weixin.exe`/`shareSender.exe` 建立 **IFEO 调试器钩子**，
  并修改微信进程的 PEB 版本号字段（让微信自认为运行在 ≥26100）
- 创建开机守卫任务（SYSTEM 权限）用于上述自愈

由此产生的风险需要你自己评估：

- IFEO+Debugger 是安全软件重点监控的持久化手法：杀软/EDR 可能拦截、
  报警或自动清理——清理后微信将无法启动，需按 README-CompatLayer.md
  的应急步骤恢复
- 微信进程看到的 OS build 被伪报为 26100，可能点亮微信其它「≥24H2 启用」
  的代码路径；上报遥测的系统版本也是伪值
- 对微信进程做 IFEO 注入和 PEB 修改，技术上属于对软件运行环境的篡改，
  **几乎必然超出《微信软件许可协议》允许的范围**。腾讯侧可能据此对账号
  采取风控措施。**使用即表示自行承担账号侧风险**
- Windows 更新可能还原系统目录改动导致功能失效（重跑安装脚本即可）；
  **升级到 ≥26100 前必须先卸载本补丁**，否则假类注册会遮蔽微软的真实现
- 本补丁不是微软或腾讯的官方组件，与二者无任何关联

## 相关项目

- **[WeChatBridge / 微信流](https://github.com/freestylefly/WeChatBridge)**——微信聊天记录一键转发到 AI Agent 与 Obsidian 的原生 macOS 工具，本 Windows 移植与兼容层的功能源头。[项目主页](https://render.qmuse.pub/p/muse/2413870555736078/index.html)

## 交流群

欢迎加入 WeChatBridge 交流群，与开发者和社区用户交流使用经验、反馈问题与分享工作流。

<div align="center">
  <img src="assets/wechat-community-group.png" width="280" alt="WeChatBridge 微信交流群二维码" />
  <br />
  <sub>使用微信扫码加入交流群</sub>
</div>

## 关于我们

关注项目动态、使用交流与后续更新，可通过微信搜索“向明”或“苍何”联系我们。

<table>
  <tr>
    <th align="center">向明</th>
    <th align="center">苍何</th>
  </tr>
  <tr>
    <td align="center"><img src="assets/wechat-xiangming.jpg" width="300" alt="向明微信二维码" /></td>
    <td align="center"><img src="assets/wechat-canghe.jpg" width="300" alt="苍何微信二维码" /></td>
  </tr>
</table>

## License

[MIT](LICENSE) — 按现状提供，不承担任何担保。使用本补丁即表示你理解并接受上述全部风险。
