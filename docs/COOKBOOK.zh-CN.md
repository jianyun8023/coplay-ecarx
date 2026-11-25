# CoPlay 开发 Cookbook

- **用途**：维护可重复使用的需求/方案记录与工程操作步骤。
- **入口**：本页是索引；具体内容放在 `cookbook/requirements/` 与 `cookbook/recipes/`。
- **状态**：2026-11-25 建立。当前行为、职责归属和验收结论仍分别以 [功能说明](FEATURES.zh-CN.md)、[架构说明](ARCHITECTURE.zh-CN.md) 和 [验收矩阵](RUST_CORE_REMAINING.zh-CN.md) 为准。

## 目录

### 需求与方案

每条需求/方案一页，记录背景、当前行为、候选方案、决策、实施步骤、验收、回退和代码入口。

- [需求索引](cookbook/requirements/README.md)
- [连接时停留在首页，连接成功后再进入投屏窗口](cookbook/requirements/connect-stay-home.md)

### 操作步骤

每个 recipe 只记录最短可执行路径和本仓库特有注意事项，完整流程链接到 [BUILD.md](BUILD.md)、[TESTING.md](TESTING.md) 等权威文档，避免多份正文各自演进。

- [操作索引](cookbook/recipes/README.md)
- [新增或修改用户可见字符串](cookbook/recipes/user-visible-strings.md)

## 写作规则

- **需求页**：写“要解决什么、现在怎样、为什么这样改、怎么验收、怎么回退”，不把已完成的一次性任务继续列为待办。状态必须显式标注：`调研中`、`待决策`、`已实施`、`已验收`、`已回退`。
- **Recipe**：只写可重复执行的步骤；命令、路径、前置条件和失败处理必须可在当前仓库核对。已有权威文档覆盖的完整流程用链接，不复制。
- **决策依据**：长期“为什么”写入 [代码决策记录](DECISIONS.zh-CN.md) 对应分册；需求页只摘要并链接，不替代决策记录。
- **证据**：源码实现、自动化、手机台架、目标车机分别标注；台架/单测不能写成实车验收。原始日志、APK、认证资产和一次性调研留在本地工作区，不进入仓库。
- **代码引用**：用仓库相对路径和符号名，例如 `app/src/main/kotlin/run/jianyun/coplay/SessionController.kt`；行号容易漂移，放在证据链接或调研记录里，正文优先写函数/类名。
- **用户可见字符串**：按 [字符串 recipe](cookbook/recipes/user-visible-strings.md) 维护；源码不新增解释性注释（只保留 SPDX、第三方归属和工具指令）。
- **模板**：需求页模板见[需求索引](cookbook/requirements/README.md)，recipe 模板见[操作索引](cookbook/recipes/README.md)。

## 维护

- 新增文档后在 [文档索引](README.md) 登记一行。
- 修改需求页时同步更新“变更记录”和受影响的代码/文档链接；已实施的行为变化同步到功能说明、架构说明和验收矩阵。
- 过时或被取代的需求页不要静默删除：标注状态、保留链接，并把当前结论指到新的 owner 文档。
