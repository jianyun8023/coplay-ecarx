# AGENTS.md

CoPlay 编码代理的全局约束与任务入口。

## 车辆范围

生产目标：Android 9 / API 28、ECARX 753 / Qualcomm 820A、车辆平台签名。默认交付 ARM64（`arm64-v8a`），ARMv7 与 x86_64 按需启用；其他 Android 版本仅用于调试。运行时、权限设置和恢复不得依赖 ADB。台架与车机固定横屏，不要翻转屏幕或测试旋转。

新厂商接口、属性 ID 或广播先登记到[平台笔记](docs/ECARX_753_PLATFORM_NOTES.zh-CN.md)再使用。权限遵循[权限清单](docs/ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md)，设备操作遵循[固定横屏检查](docs/TESTING.md#fixed-landscape-orientation)。

## 任务指南

编辑前检查已有改动，读取受影响 owner（职责模块）及调用方的指南。指南不会自动加载；跨 owner 改动读双方，按标题和交叉链接深入，无关内容跳过。

| 任务 | 必读指南 |
| --- | --- |
| 连接生命周期/恢复、蓝牙/热点、USB/VPN、有线握手、仪表内容 | [会话与传输](docs/agent-guides/SESSION_AND_TRANSPORT.md) |
| 音视频、编解码、麦克风/回声、焦点、NowPlaying/封面/自动播放、共享输出 | [媒体](docs/agent-guides/MEDIA.md) |
| RTSP/bplist、配对/加密、iAP2、AirPlay/SETUP、时序/屏幕帧、MQTT | [协议](docs/agent-guides/PROTOCOLS.md) |
| HUD/DIM、导航/车道、定位/EV/车速、identification、HID/触摸/方向盘键 | [车辆与仪表](docs/agent-guides/VEHICLE.md) |
| 宿主视图、设置组合/分类、控件、翻译或布局 | [界面与设置](docs/agent-guides/UI_AND_SETTINGS.md) |
| Rust core/platform、JNI/NDK/OS 边界 | [Rust 核心与平台约束](docs/architecture/rust-core.md)，以及受影响领域指南 |
| 构建、工具链、ABI、打包或 CI | [BUILD](docs/BUILD.md)；平台签名与认证资产另见[移植版构建](BUILD.md) |
| 架构规则、依赖分层、检查或诊断工具 | [Hermes](tools/hermes/README.md) 与[架构规则](docs/architecture/rules.md) |
| 文档整理、决策或经验记录 | [文档归属](#文档归属)与[文档维护规则](docs/README.md#文档维护) |

以当前源码、配置和[验收矩阵](docs/RUST_CORE_REMAINING.zh-CN.md)判断现状，近期提交用于核对意图。父工作区交接、旧分支、已关闭 issue 和历史报告不直接充当当前待办或验收结论。用 `rg --files` 或符号搜索定位文件。

## 源码归属

一次只改一个连贯的 owner 及其调用方/测试，保持 Android 9 标定、路由与恢复行为。新增媒体路径前先复用 Rust 实现，职责变化同步更新指南。布局与数据流见[架构说明](docs/ARCHITECTURE.zh-CN.md)。

| 位置 | 职责与边界 |
| --- | --- |
| `native/core`（`carplay-core`，rlib） | 协议、会话状态与恢复、媒体队列与调度、编解码/路由决策、导航状态、车辆转换和输入协议。 |
| `native/android`（`carplay-android`） | JNI/NDK/OS 适配与平台资源；根模块只声明 `platform`，依赖 core，仍生成 `libcarplay_media.so`。core 不反向依赖平台。 |
| Kotlin（`app/`、`shared/`） | Android UI、生命周期、权限、焦点请求、蓝牙/热点、USB/VPN、存储与车辆 SDK 适配。上报事件/能力/动作结果并执行 core 请求，不保存第二份 core 状态。 |

核心边界使用平台无关的具名值，Java/NDK 资源与转换留在平台。遵循[可移植性不变量](docs/architecture/rust-core.md#rust-核心可移植性不变量)；不要为移动 FFI 新增根级兼容导出、`#[path]` 别名、万能工具层或拆分私有状态。保留目标特定行为、JNI/C ABI、资源寿命与封装。

已迁移的生产 core facade 必须使用原生实现，加载失败明确报错；Kotlin 参考实现、Bouncy Castle 与 Concentus 仅用于测试。硬件/SDK 能力回退有独立的平台前提。shared 专用内部契约放在 `shared/src/testCoreInternal/kotlin`，通用 `testCore`/`testCoreShadows` 可供 app 测试使用；不为编译 fixture 而公开生产 internal API。见[测试构建](docs/BUILD.md#check-the-source-build)。

协议导入前对比 [LIVI 参考](docs/architecture/livi.md)与[协议向量](docs/PROTOCOL_VECTORS.zh-CN.md)，记录来源提交、核对分发许可，检查 API 28 与全部支持的 ABI；不要导入其完整应用/运行时。保留继承、提取和翻译代码的署名，遵循[组件声明](docs/THIRD_PARTY_NOTICES.md)与[限定的商业源码选项](docs/licenses/CoPlay-Commercial.txt)。无来源和权利证据不得扩展商业 SPDX 范围；宽松依赖许可不代表应用已完成许可清理。

## 检查

**强制使用 mise。** 工具版本与任务见 [mise.toml](mise.toml)；任务用 `mise run <task>`，Gradle 用 `mise run gradle <tasks/options>`，单独工具用 `mise exec -- <command>`。不要用系统或全局安装版本替代 mise 固定的工具。环境准备、构建、任务表与 sandbox 路径见 [BUILD](docs/BUILD.md#mise-tasks)。

优先复用 [Hermes](tools/hermes/README.md) 与 mise；未经用户明确要求，禁止修改 harness（检查工具、规则、基线、豁免及检查接线）。核查或运行检查不构成修改授权。

按改动选择检查；加跑项仅针对代码或构建变化：

| 改动 | 本地检查 |
| --- | --- |
| 文档、注释、署名、翻译/字符串，且不涉及行为、布局、资源 key/占位符或构建 | 只运行 `git diff --check`，人工检查内容、引用、语言目录与转义；不要运行 Gradle 测试、lint、APK 构建或原生编译。 |
| 代码、行为或构建 | 运行相关测试和检查；仅在有具体集成风险、排查 CI 失败或用户要求时运行完整套件。 |
| Rust/Kotlin 所有权或分层 | 加跑 `mise run architecture`，覆盖规则样例与源码扫描。 |
| core/platform 边界 | 加跑 `mise run portability`，并按可移植性不变量验证相关契约。 |
| Android 工程模块依赖 | 加跑 `mise run check:android-deps`，检查解析后的编译与运行时依赖。 |

`mise run test:core` 只测核心；涉及 Android crate 的宿主适配时用 `mise run test:rust` 覆盖两个 crate。

用户要求停止本地检查或交给 CI 时，不要自行重启。不要用完整检查拖延用户要求的提交/推送。交付时说明已完成与待验证项；编译、静态检查或历史批次通过不能替代当前设备验收。

## 文档归属

一份事实，一份正文；其他位置只链接。

| 事实 | 正文归属 |
| --- | --- |
| 当前用户操作、设置入口、安装/升级步骤 | [USER-GUIDE](docs/USER-GUIDE.zh-CN.md) |
| 功能细节、限制、截图和版本证据 | [FEATURES](docs/FEATURES.zh-CN.md) 索引与 `docs/features/` 分册 |
| 模块布局、运行时所有权和数据流 | [ARCHITECTURE](docs/ARCHITECTURE.zh-CN.md) 与 `docs/architecture/`；编辑契约见任务指南 |
| 某个行为为什么这样实现 | [DECISIONS](docs/DECISIONS.zh-CN.md) 索引与 `docs/decisions/` 分册 |
| 构建命令、工具链和 CI 流程 | [BUILD](docs/BUILD.md) |
| 测试场景与证据缺口 | [TESTING](docs/TESTING.md) |
| 验收状态与剩余工作 | [RUST_CORE_REMAINING](docs/RUST_CORE_REMAINING.zh-CN.md) 与 [平台笔记](docs/ECARX_753_PLATFORM_NOTES.zh-CN.md) |
| 长期需求与可重复操作 | [COOKBOOK](docs/COOKBOOK.zh-CN.md) 索引与 `docs/cookbook/` 分册 |
| 已复现的错误假设、失败方案与避坑做法 | [pitfalls](docs/pitfalls/README.md) |

新文档登记到 [docs/README.md](docs/README.md) 与对应分册索引；移动或删除时修复入站链接。一次性调研、交接、原始日志、APK 和机器路径留在父工作区；仓库保留公开摘要与必要素材，不因日期较早删除有效证据。

不要新增解释性源码注释；行为依据写入对应决策文档。保留 SPDX/许可证头、第三方署名与工具指令，构建/CI 配置说明按[注释策略](docs/DECISIONS.zh-CN.md#注释策略)处理。

保持本入口低于 8 KiB。详细契约写入对应指南，当前状态写入验收矩阵，不在本页追加实现历史。
