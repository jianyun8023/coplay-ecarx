# 代码决策记录

这里记录实现取舍、约束来源和曾经出现的失败。首批记录于 2026-11-25 从源码注释迁入。查当前行为看[功能说明](FEATURES.zh-CN.md)，查状态归属看[技术架构](ARCHITECTURE.zh-CN.md)，查设备验证看[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)。

## 按问题查找

| 问题 | 决策依据 | 实现与核对入口 |
| --- | --- | --- |
| 为什么要等待桌面服务？退到后台谁持有会话？ | [应用与生命周期](decisions/app.zh-CN.md) | [开机时序](STARTUP_PRIORITY_AND_SYSTEM_APP.zh-CN.md#当前启动路径) · [会话交接](architecture/session-lifecycle.md) |
| 哪些握手错误可以重试？ | [连接与传输](decisions/connection.zh-CN.md#连接状态机重试与超时) | [局部恢复](RFCOMM_LOCAL_RECOVERY.zh-CN.md) · [无线诊断](WIRELESS_DIAGNOSTICS.md) |
| 音频路由和视频解码为何保留平台分支？ | [媒体与车辆](decisions/media.zh-CN.md) | [媒体实现](architecture/ownership.md#媒体收发与输出) |
| 手机没有车道数据时怎样补位？ | [路线、车道与路口图](decisions/connection.zh-CN.md#路线车道与路口图) · [仪表与信号](decisions/media.zh-CN.md#仪表dim与车辆信号) | [识别库](../native/nav-vision/README.md) · [导航接管](NAVIGATION_TAKEOVER_DECISION.zh-CN.md) |
| 为什么要拆分核心与平台？如何保持 JNI 兼容？ | [原生与构建](decisions/native-build.zh-CN.md) | [可移植性约束](architecture/rust-core.md) · [构建](BUILD.md) |

## 注释策略

自有产品源码保留 SPDX 许可证头、第三方署名和工具指令。许可证和归属按文件保留，参见[第三方声明](THIRD_PARTY_NOTICES.md)。工具指令包括 shebang、`# shellcheck` 和 Rust `unsafe fn` 所需的 `/// # Safety` 段。新增工具指令时在评审中说明用途。

`mise run architecture` 的检查范围、第三方例外和规则编号见[架构规则](architecture/rules.md#架构规则)。XML、Groovy Gradle 与 AIDL 的解释性注释仍需人工核对。工作流、`config/`、`mise.toml`、`.editorconfig` 和 ProGuard 配置可保留说明构建约束的文字。

## 使用规则

1. 在对应分册记录决策、原因、适用文件和关联文档。源码路径相对仓库根，Markdown 链接相对当前文档。
2. 行为变化时更新原条目。旧判断仍有追溯价值时，标明适用版本、替代原因和现行入口。历史版本的测量只在原记录维护。
3. 设置步骤、测试命令和验收结论分别链接到[使用指南](USER-GUIDE.zh-CN.md)、[测试清单](TESTING.md)和[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)。跨领域只保留一份决策正文。
