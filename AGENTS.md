# AGENTS.md

面向参与 CoPlay 开发的编码代理的说明。

## 车辆范围

生产目标为 Android 9 / API 28、ECARX 753 / Qualcomm 820A，并使用车辆平台签名。默认交付 ARM64（`arm64-v8a`）；ARMv7 与 x86_64 为可选。其他 Android 版本仅用于调试。运行时、权限设置和恢复不得依赖 ADB。台架设备与车机保持固定横屏；不要翻转屏幕或测试旋转。

细节：[构建与 ABI](docs/BUILD.md)、[权限清单](docs/ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md) 与 issue #21、[平台笔记](docs/ECARX_753_PLATFORM_NOTES.zh-CN.md)（厂商接口先登记再使用）、[测试清单](docs/TESTING.md)（横屏检查）。

## 检查

**强制使用 mise 管理 SDK 与任务**：JDK 21 LTS、Rust、Node、Android SDK/NDK、CMake、Python、ast-grep 和 detekt 都由 mise 固定。优先用 `mise run <task>` 执行任务，用 `mise exec -- <command>` 运行工具；不要直接调用系统 Java、Gradle、Rust、Node、Android SDK 工具或全局安装的替代版本。入口为 `mise run setup`、`mise run build`、`mise run test`、`mise run gradle <tasks/options>` 和 `mise exec -- <command>`；任务表、完整 CI 命令和 sandbox 路径见 [BUILD.md](docs/BUILD.md#mise-tasks)。

按改动选择验证级别：

- 文档、注释、署名和翻译/字符串改动，若不涉及行为、布局、资源 key/占位符或构建，只需 `git diff --check`，并人工检查内容、引用、语言目录和转义。不要运行 Gradle 测试、lint、APK 构建或原生编译；完整检查交给 CI。不要因本地完整检查拖延用户要求的提交/推送。
- 代码、行为或构建改动，运行相关的本地检查；只有存在具体集成风险、排查 CI 失败或用户要求时，才运行完整套件。
- 如果用户要求停止本地检查或交给 CI，停止后不要自行重启。如实报告待完成的 CI；不要把未完成的检查说成已通过。

Rust/Kotlin 所有权改动运行 `mise run architecture`，它会执行 CI fixtures 和源码扫描。治理规则与检查见 [Hermes](tools/hermes/README.md)。

## 任务指南

编辑前先阅读受影响 owner 及其调用方的指南；必需指南不会自动加载。跨 owner 改动要读双方。先按任务行选择，再按标题和交叉链接深入；无关指南跳过。

| 任务 | 必读指南 |
| --- | --- |
| 连接生命周期/恢复、蓝牙/热点、USB/VPN、有线握手、仪表内容 | [会话与传输](docs/agent-guides/SESSION_AND_TRANSPORT.md) |
| 音视频、编解码、麦克风/回声、焦点、NowPlaying/封面/自动播放、共享输出 | [媒体](docs/agent-guides/MEDIA.md) |
| RTSP/bplist、配对/加密、iAP2、AirPlay/SETUP、时序/屏幕帧、MQTT | [协议](docs/agent-guides/PROTOCOLS.md) |
| HUD/DIM、导航/车道、定位/EV/车速、identification、HID/触摸/方向盘键 | [车辆与仪表](docs/agent-guides/VEHICLE.md) |
| 宿主视图、设置组合/分类、控件、翻译或布局 | [界面与设置](docs/agent-guides/UI_AND_SETTINGS.md) |

使用当前检出的文件与下方验收矩阵。父工作区交接、旧分支和带日期的报告是历史证据，不是任务门槛。用 `rg --files` 或符号搜索定位移动过的文件。

保持本入口低于 8 KiB。详细契约写入对应 owner 指南，本页只维护索引；不要追加实现历史。

## 文档归属

一份事实，一份正文。把事实放在它的 owner 文档中，其他位置只链接；不要维护第二份正文。

| 事实 | Owner |
| --- | --- |
| 当前用户操作、设置入口、安装/升级步骤 | [USER-GUIDE](docs/USER-GUIDE.zh-CN.md) |
| 功能细节、限制、截图和版本证据 | [FEATURES](docs/FEATURES.zh-CN.md) |
| 运行时所有权、模块布局和数据流 | [ARCHITECTURE](docs/ARCHITECTURE.zh-CN.md) 与 [agent-guides](docs/agent-guides/) |
| 某个行为为什么这样实现 | [DECISIONS](docs/DECISIONS.zh-CN.md) 与 `docs/decisions/` |
| 构建命令、工具链和 CI 流程 | [BUILD](docs/BUILD.md) |
| 测试场景与证据缺口 | [TESTING](docs/TESTING.md) |
| 验收状态与剩余工作 | [RUST_CORE_REMAINING](docs/RUST_CORE_REMAINING.zh-CN.md) 与 [平台笔记](docs/ECARX_753_PLATFORM_NOTES.zh-CN.md) |
| 长期需求与可重复操作 | [COOKBOOK](docs/COOKBOOK.zh-CN.md) |

新文档登记到 [docs/README.md](docs/README.md)。一次性调研、原始日志、APK 和机器相关路径留在父工作区。不要新增解释性源码注释；只保留 SPDX/许可证头、第三方署名和工具指令。

## 源码归属

布局与所有权见[架构说明](docs/ARCHITECTURE.zh-CN.md)；链接的 owner 指南描述生产边界。Rust 拥有协议、会话状态、媒体队列与调度、恢复、编解码/路由决策、导航状态、车辆数据转换和输入协议。Kotlin 仍是 Android 宿主与平台适配层：UI、生命周期、权限、焦点请求、蓝牙/热点、USB/VPN、存储和车辆 SDK 调用。平台适配器上报事件/能力并执行 core 请求；不得保留第二份 core 状态。

一次只改一个连贯的 owner 及其调用方/测试；保持 Android 9 标定、路由和恢复行为，并在所有权变化时更新这些规则。新增路径前先复用现有 Rust 媒体代码。

跨领域规则（细节见链接的 owner）：

- **上游/协议导入**：对比 [LIVI Rust crates](https://github.com/f-io/LIVI/tree/main/native/crates) 与测试向量；记录版本、保留必要署名，并检查 API 28 与全部 ABI。不要导入其完整应用/运行时。见 [ARCHITECTURE](docs/ARCHITECTURE.zh-CN.md#livi-参考与复用) 与 [协议向量](docs/PROTOCOL_VECTORS.zh-CN.md)。
- **许可证**：遵循[组件声明](docs/THIRD_PARTY_NOTICES.md)与[限定的商业源码选项](docs/licenses/CoPlay-Commercial.txt)。保留继承、提取和翻译代码的署名。没有来源和权利证据，不得把商业 SPDX 选项扩展到其他文件；也不要因为包依赖是宽松许可就宣称整个应用已清理。见 [licenses](docs/licenses/)。
- **原生边界**：`native/core`（`carplay-core`，rlib）拥有协议、会话、媒体、车辆和传输；`native/android`（`carplay-android`，`libcarplay_media.so`）只声明 `platform`，core 不依赖 platform。遵循[可移植性不变量](docs/ARCHITECTURE.zh-CN.md#rust-核心可移植性不变量)；不要为移动 FFI 而新增根级兼容导出、`#[path]` 别名、万能工具层或拆分私有状态。保留目标特定行为、JNI/C ABI 和封装。见 [BUILD](docs/BUILD.md)。
- **测试**：仅 shared 使用的内部 owner 契约放在 `shared/src/testCoreInternal/kotlin`；通用 `testCore`/`testCoreShadows` 引用仍可供 app 测试使用。不要为了在不相关模块编译 fixture 而公开生产 internal API。Bouncy Castle 与 Concentus 仅用于测试。见 [BUILD](docs/BUILD.md) 与 [媒体决策](docs/decisions/media.zh-CN.md)。
- **验收**：当前验收状态记录在 [RUST_CORE_REMAINING](docs/RUST_CORE_REMAINING.zh-CN.md)。#96/#98/#99 是历史，不是当前门槛。已迁移的生产 core facade 需要原生实现；硬件/SDK 能力回退有独立的平台前提。实现或编译通过不等于完成设备验收。
