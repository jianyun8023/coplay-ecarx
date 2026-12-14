# CoPlay 开发 Cookbook

查现有行为看[功能说明](FEATURES.zh-CN.md)，查实现边界看[技术架构](ARCHITECTURE.zh-CN.md)，查验证结果看[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)。

## 目录

### 需求与方案

需求页保留候选方案和决策依据。实施状态见[需求索引](cookbook/requirements/README.md)。

- [连接时停留在首页，连接成功后再进入投屏窗口](cookbook/requirements/connect-stay-home.md)

### 操作步骤

完整列表和新增模板见[操作索引](cookbook/recipes/README.md)。

- [从诊断报告定位一次连接](cookbook/recipes/trace-connection.md)
- [登记验证证据](cookbook/recipes/record-verification.md)
- [新增或修改用户可见字符串](cookbook/recipes/user-visible-strings.md)

## 写作规则

- 使用[需求模板](cookbook/requirements/README.md#页面模板)记录目标、当前行为、候选方案、验收和回退。状态选用 `调研中`、`待决策`、`已实施`、`已验收` 或 `已回退`。长期取舍写入[决策记录](DECISIONS.zh-CN.md)。
- 操作指南写清前置条件、最短步骤、预期结果和失败处理。完整构建与测试流程链接到[构建指南](BUILD.md)和[测试清单](TESTING.md)。
- 引用源码时用相对链接和符号名，固定行号仅用于特定版本的证据。按[证据登记步骤](cookbook/recipes/record-verification.md)说明设备与覆盖范围。
- 修改用户可见文案时遵循[多语言操作指南](cookbook/recipes/user-visible-strings.md)。源码只保留 SPDX、第三方归属和工具指令。

## 维护

- 新增文档后在 [文档索引](README.md) 登记一行。
- 修改需求页时同步更新“变更记录”和受影响的代码/文档链接；已实施的行为变化同步到功能说明、架构说明和验收矩阵。
- 过时或被取代的需求页不要静默删除：标注状态、保留链接，并把当前结论指到新的 owner 文档。
