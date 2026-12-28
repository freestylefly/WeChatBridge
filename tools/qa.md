# 微信流验收工具参考

验收决策见 [项目约定](../AGENTS.md) 和 [项目 Skill](../.agents/skills/wechatbridge-qa/SKILL.md)。以下供 Agent 从客户端根目录按需调用。工具依赖 Python 3.9+、Git 和对应端的开发环境。

| 范围 | 调用方式 |
| --- | --- |
| 工作区已暂存、未暂存和未忽略的新文件 | `python3 tools/qa` |
| 包括分支提交与工作区 | `python3 tools/qa --base main`，按实际目标替换 main |
| 预览选择结果 | 加 `--plan`，不会执行测试 |
| 四端候选版 | `python3 tools/qa --all`，强制重跑 Android Gradle 任务 |
| 维护验收工具 | `python3 -m unittest discover -s tools -p 'test_qa.py'` |

[配置](wechatbridge.qa.json) 中的路径从仓库根目录计算。多个规则取并集，星号可跨目录。未识别的非忽略路径触发四端检查。测试命令使用当前账号权限执行，运行前核实配置变更。原生脚本共享构建目录，避免并发启动多轮。

有匹配任务时，实际执行会生成 `output/qa/<运行编号>/report.md` 和本机日志。0 表示执行成功、没有匹配任务或只预览，1 表示检查失败或缺图，2 表示有端缺少执行环境。注意区分这些情况。

- macOS 运行 Swift 测试并生成收集和账号页截图。iOS 运行已有验证脚本，先跑 Mac 回归，再跑 iPhone 17 模拟器单测。
- Android 运行 JVM 测试、Debug 构建和权限检查。Windows 在 Windows 宿主上运行 .NET 测试及 WPF 渲染。
- 本地报告不会自动合并 CI。若有同一版本的远程结果，单独列出任务和证据。配置和测试脚本见 [CI](../.github/workflows/ci.yml)。
