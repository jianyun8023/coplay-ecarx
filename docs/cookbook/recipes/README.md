# 操作 Cookbook 索引

本目录维护可重复执行的工程操作步骤。完整构建/测试流程以 [BUILD.md](../../BUILD.md)、[TESTING.md](../../TESTING.md) 和 [AGENTS.md](../../../AGENTS.md) 为准；recipe 只记录最短路径、本仓库特有注意事项和验证点，不复制整篇文档。

## 现有 recipe

| Recipe | 适用场景 | 入口 |
| --- | --- | --- |
| 新增或修改用户可见字符串 | 新增/修改界面文案、设置项、按钮、提示 | [user-visible-strings.md](user-visible-strings.md) |
| 从诊断报告定位一次连接 | 核对日志构建、握手、首帧和 USB 回退 | [trace-connection.md](trace-connection.md) |
| 登记验证证据 | 更新功能、平台与验收结论 | [record-verification.md](record-verification.md) |

## 新增 recipe

1. 在 `cookbook/recipes/` 新建 `kebab-case.md`。
2. 首部写清：适用场景、前置条件、影响模块、关联的权威文档。
3. 步骤必须能在当前仓库直接执行；命令写完整，路径写仓库相对路径。
4. 写明验证方式和失败处理；不要只写“运行测试”。
5. 在本页表格登记，在[文档索引](../../README.md)登记，并在 [Cookbook 索引](../../COOKBOOK.zh-CN.md) 添加入口。

## Recipe 模板

```markdown
# Recipe 标题

- 适用场景：
- 前置条件：
- 影响模块：
- 权威文档：

## 步骤
1.
2.

## 验证
- 命令：
- 预期：

## 失败处理

## 备注
- 本仓库特有约束：
```

## 维护

写作规则、文档归属和验证分级见 [Cookbook 写作规则](../../COOKBOOK.zh-CN.md#写作规则)。本页只维护 recipe 索引和模板；完整流程链接到权威文档，不复制。
