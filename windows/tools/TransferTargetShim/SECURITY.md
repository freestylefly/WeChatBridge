# Security Policy

## 报告安全问题

本补丁涉及 IFEO 调试器钩子、机器级注册表写入和 PEB 修改——如果你发现
安装/卸载逻辑、权限边界或签名分发中的安全缺陷，请通过 GitHub 仓库的
**Security → Report a vulnerability**（私密报告）提交，不要开公开 issue。

## 已知的固有攻击面（非缺陷）

- IFEO `Debugger` 是 MITRE T1546.012 持久化手法，会被安全软件关注——这是
  本补丁的实现方式，不是可消除的 bug。
- `WeiLaunch.exe` 对微信进程做 PEB 版本修改——同样是实现机制本身。
- 机器级安装意味着同机所有 Windows 用户的微信都受影响。

以上在 README 中有面向用户的完整披露。
