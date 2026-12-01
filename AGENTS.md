# CoPlay 代理指南

## 开始工作

用 `git status --short` 检查已有改动，用 `rg --files` 或符号搜索定位入口。按任务读取受影响职责模块及调用方的相关章节。小范围文案、注释和格式修正只核对受影响内容。查 API 或框架文档用 Context7，缺少对应版本时查官方文档。

以当前源码、配置和[验收矩阵](docs/RUST_CORE_REMAINING.zh-CN.md)判断现状。近期提交用于核对意图，旧分支、交接、已关闭 issue 和历史报告用于追溯。旧交接仍列为待办的已验收项，以矩阵记录为准。验收更新限定在本次任务范围。

用户缩小范围时按最新请求继续，只做仍必要的调查、验证和设备操作。对已授权的局部改动，完成修改、定向验证和必要修复后交付。

## 车辆与设备

- 生产目标是 Android 9（API 28）、ECARX 753 / Qualcomm 820A、车辆平台签名。默认交付 `arm64-v8a`，`armeabi-v7a` 和 `x86_64` 按需启用。其他 Android 版本仅用于调试。
- 运行时、权限设置和恢复不得依赖 ADB。台架和车机保持固定横屏，禁止翻转屏幕或测试旋转。操作设备前按[固定横屏检查](docs/TESTING.md#fixed-landscape-orientation)确认状态。
- 使用新厂商接口、属性 ID 或广播前登记到[平台笔记](docs/ECARX_753_PLATFORM_NOTES.zh-CN.md)。权限按[权限清单](docs/ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md)处理。保留目标车机的标定、路由和恢复行为。

## 任务指南

| 改动涉及 | 入口 |
| --- | --- |
| 连接、恢复、蓝牙/热点、USB/VPN、有线握手、仪表内容生命周期 | [会话与传输](docs/agent-guides/SESSION_AND_TRANSPORT.md) |
| 音视频、编解码、麦克风/回声、焦点、NowPlaying/封面/自动播放、共享输出 | [媒体](docs/agent-guides/MEDIA.md) |
| RTSP/bplist、配对/加密、iAP2、AirPlay/SETUP、时序/屏幕帧、MQTT | [协议](docs/agent-guides/PROTOCOLS.md) |
| HUD/DIM、导航/车道、定位/EV/车速、车辆识别、HID/触摸/方控 | [车辆与仪表](docs/agent-guides/VEHICLE.md) |
| 首页、投屏宿主、设置实现、控件、布局、翻译 | [界面与设置](docs/agent-guides/UI_AND_SETTINGS.md) |
| Rust core、JNI/NDK/OS 边界 | [Rust 可移植性不变量](docs/architecture/rust-core.md#rust-核心可移植性不变量)及相关领域指南 |
| 工具链、构建、ABI、打包、CI | [BUILD](docs/BUILD.md)，签名和认证资产见[移植版构建](BUILD.md) |
| 架构检查、诊断、审计 | [Hermes](tools/hermes/README.md)与[架构规则](docs/architecture/rules.md) |

## 源码归属

一次改动聚焦一个职责及其必要的调用方和测试。跨边界时核对双方契约，职责变化时更新相关指南。完整布局和数据流见[架构说明](docs/ARCHITECTURE.zh-CN.md)。

- `native/core`（`carplay-core`，rlib）持有协议、会话状态与恢复、媒体队列与决策、导航状态、车辆转换和输入协议。边界传递平台无关的具名值。
- `native/android`（`carplay-android`）负责 JNI/NDK/OS 适配、平台资源和边界转换，Rust crate 依赖方向为 `carplay-android` → `carplay-core`。根模块只声明 `platform`，继续生成 `libcarplay_media.so`。保留 JNI/C ABI、目标平台行为、资源寿命和封装。
- `app/`、`shared/` 的 Kotlin 负责 Android UI、生命周期、权限、焦点请求、蓝牙/热点、USB/VPN、存储和车辆 SDK。执行 core 请求并回报事件、能力和结果，禁止镜像 core 状态。
- 新增媒体路径前先找现有 Rust 实现。已迁移的生产 core facade 必须使用原生实现，加载失败明确报错。Kotlin 参考实现、Bouncy Castle、Concentus 仅用于测试。硬件和 SDK 能力回退仍由平台前提决定。
- `shared/src/testCoreInternal/kotlin` 验证 shared 专用内部契约，`testCore` 和 `testCoreShadows` 可供 app 测试使用。禁止为 fixture 公开生产 internal API。

导入协议实现前，对比 [LIVI 参考](docs/architecture/livi.md)和[协议向量](docs/PROTOCOL_VECTORS.zh-CN.md)，记录来源提交，核对分发许可、API 28 和所有支持的 ABI。只提取需要的实现，保留继承、提取和翻译代码的署名。商业 SPDX 范围须有来源和权利证据，按[第三方声明](docs/THIRD_PARTY_NOTICES.md)和[商业源码选项](docs/licenses/CoPlay-Commercial.txt)处理。

## 检查

**强制使用 mise 固定的工具。** 用 `mise run <task>` 执行任务，`mise run gradle <tasks/options>` 执行 Gradle，`mise exec -- <command>` 调用单独工具。命令和环境见 [mise.toml](mise.toml) 与 [BUILD](docs/BUILD.md#mise-tasks)。

用户叫停检查时按要求停止。只交给 CI 时，停止本地检查。停检期间即使出现新证据、集成风险或 CI 失败，也只报告现有结果和未验证项。用户明确恢复后，只运行其指定范围内的检查。

| 改动 | 本地验证 |
| --- | --- |
| 仅文档、注释、署名或文案，且未改变行为、布局、资源 key/占位符或构建 | 只运行 `git diff --check`。人工核对受影响内容、链接、语言目录和转义。 |
| 代码、行为或构建 | 运行相关测试和检查。完整套件用于有具体集成风险、排查 CI 失败或用户明确要求的任务。 |
| Rust/Kotlin 职责归属或分层 | 加跑 `mise run architecture`。 |
| core/platform 边界 | 加跑 `mise run portability`，验证受影响的可移植性契约。 |
| Android 模块依赖 | 加跑 `mise run check:android-deps`，覆盖编译和运行时依赖。 |

纯 Rust core 用 `mise run test:core`。涉及 Android crate 或 lane-vision 的改动用 `mise run test:rust`，覆盖 core、android 和 lane-vision。优先复用 Hermes 的现有检查。未经用户明确要求，禁止修改检查工具、规则、基线、豁免和接线。

不以完整套件拖延用户要求的提交或推送。交付时说明实际执行的验证及缺口。当前设备验收须有对应包、设备和场景的直接证据。

## 文档归属

每项事实维护一份正文，其余入口链接过去。

| 内容 | 正文 |
| --- | --- |
| 用户操作、设置入口、安装和升级 | [使用指南](docs/USER-GUIDE.zh-CN.md) |
| 功能、限制、截图和版本证据 | [功能说明](docs/FEATURES.zh-CN.md) |
| 模块、所有权和数据流 | [架构说明](docs/ARCHITECTURE.zh-CN.md) |
| 行为依据 | [决策记录](docs/DECISIONS.zh-CN.md) |
| 构建、工具链和 CI | [BUILD](docs/BUILD.md) |
| 测试场景和证据缺口 | [测试指南](docs/TESTING.md) |
| 验收状态和剩余工作 | [验收矩阵](docs/RUST_CORE_REMAINING.zh-CN.md)与[平台笔记](docs/ECARX_753_PLATFORM_NOTES.zh-CN.md) |
| 长期需求和重复操作 | [Cookbook](docs/COOKBOOK.zh-CN.md) |
| 已复现的失败假设和避坑做法 | `docs/pitfalls/`（[索引](docs/pitfalls/README.md)） |

按[文档维护规则](docs/README.md#文档维护)登记新文档并修复移动、删除后的入站链接。临时调研、交接、原始日志、APK 和机器路径留在父工作区。仓库保留可公开核对的摘要、必要素材和仍有效的历史证据。

行为依据写入决策文档。源码保留 SPDX/许可证头、第三方署名和工具指令，禁止新增解释性注释。构建和 CI 配置按[注释策略](docs/DECISIONS.zh-CN.md#注释策略)处理。根指南保持在 8 KiB 以内。
