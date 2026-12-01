# 代码决策记录

2026-11-25 · 本文档记录从源码注释迁移出来的“为什么”决策，是注释清理后的决策入口。

## 注释策略

2026-11-25 起，仓库对源码注释做集中清理：Kotlin / Kotlin DSL、Rust、C、XML 资源与清单、AIDL、Gradle / CMake / mk 构建脚本、shell / Python / mjs 脚本中的解释性注释已移除。代码中只保留三类必须存在的注释：

1. `SPDX-License-Identifier` 许可证头（146 个源码文件）。商业许可选项按文件声明，删除会让授权范围不可判定。
2. 第三方归属声明（33 个 drawable 的 `Source:` / `Copyright` / `License` 注释）。`docs/THIRD_PARTY_NOTICES.md` 按行引用这些声明。
3. 配置文件中的说明（`.github/workflows`、`config/**`、`mise.toml`、`.editorconfig`、ProGuard `*.keep` / `*.pro`）。这些是构建与闸门合同，不属于产品源码。

工具指令按工具要求保留：脚本的 shebang、`# shellcheck` 指令，以及 Rust `unsafe fn` 上 `clippy::missing_safety_doc` 要求的、以 `/// # Safety` 开头的安全约定。2026-12-01 起由 `mise run architecture` 的 `dp-source-comment-*` 规则强制执行，覆盖 Rust、Kotlin（含 Gradle Kotlin 脚本）、自有 Java 与 C、Python 和 shell，vendored 的 SpeexDSP 与 Concentus 除外；XML、Groovy Gradle 与 AIDL 仍需人工核对。规则说明见[可执行的架构规则](architecture/rules.md)。

被移除注释里的决策依据按领域记录：

| 领域 | 文档 | 条目 |
| --- | --- | --- |
| App：界面、设置、更新、权限、生命周期 | [decisions/app.zh-CN.md](decisions/app.zh-CN.md) | 36 |
| 连接与传输：蓝牙、热点、Wi-Fi Direct、USB、VPN、iAP2、MFi | [decisions/connection.zh-CN.md](decisions/connection.zh-CN.md) | 33 |
| 媒体与车辆：音频、视频、时钟、DSP、HUD、仪表、车辆信号 | [decisions/media.zh-CN.md](decisions/media.zh-CN.md) | 35 |
| 原生与构建：Rust core/android、JNI C、Gradle、CMake、脚本 | [decisions/native-build.zh-CN.md](decisions/native-build.zh-CN.md) | 41 |

## 使用规则

- 改代码前先查对应领域文档；新增“为什么”决策写进对应文件，不再往代码里堆解释性注释。
- 每条决策包含：决策 / 原因 / 适用文件 / 关联文档，路径统一相对仓库根。
- 与现有文档重复时以现有文档为准并链接：[技术架构](ARCHITECTURE.zh-CN.md)、[构建](BUILD.md)、[平台笔记](ECARX_753_PLATFORM_NOTES.zh-CN.md)、[归属指南](agent-guides/)。
- 代码里确实需要保留的注释只允许 SPDX 头、第三方归属和工具指令；新增工具指令注释需要在评审中说明原因。
