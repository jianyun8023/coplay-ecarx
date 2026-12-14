# CoPlay 文档索引

首次安装或连接请从[车主使用说明](USER-GUIDE.zh-CN.md)开始。下载车机安装包请看 [CoPlay 发布页](https://github.com/jianyun8023/coplay-ecarx/releases)。核对某项功能是否经过实车验证，请查[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)。

## 使用说明（车主与安装者）

| 要做什么 | 中文指南 | 相关资料（英文） |
| --- | --- | --- |
| 确认机型、安装、升级或备份 | [安装、MFi 与备份](USER-GUIDE.zh-CN.md#安装mfi-与备份) | [兼容范围](COMPATIBILITY.md) · [安装与首次连接](INSTALL.md) |
| 连接 iPhone | [连接方式与排错](features/connection.md) | [车机热点](CONNECTION_SETUP.md) · [同一局域网](EXISTING_WIFI.md) |
| 查看地图、车道和仪表提示 | [导航与仪表](features/cluster-navigation.md) | [桌面小组件与地图卡片](LAUNCHER_INTEGRATION.md) |
| 调整画面、声音和控制方式 | [显示与视频](features/display-video.md) · [媒体与音频](features/media-audio.md) · [语音与控制](features/voice-controls.md) | [程序坞位置](VIEW_AREAS.md) · [导航音量按键](NAVIGATION_WHEEL_VOLUME.md) |
| 导出或分享报告 | [诊断与日志](features/diagnostics.md) · [车道识别素材](USER-GUIDE.zh-CN.md#车道识别素材) | [隐私与诊断](PRIVACY.md) |

[功能总览](FEATURES.zh-CN.md)收录推荐配置、能力限制与带版本的截图。其他语言见[繁體中文](../README.zh-TW.md)和 [English](../README.md#english)。

## 开发与构建

| 主题 | 入口 |
| --- | --- |
| 构建与签名 | [移植版配置、平台签名与 MFi](../BUILD.md) · [工具链、mise 任务与 CI](BUILD.md) · [凭据与发布包](../SECURITY.md) |
| 开发与发布 | [分支与发布流程](BRANCHING.md) · [测试清单](TESTING.md) · [协议样本与黄金向量](PROTOCOL_VECTORS.zh-CN.md) |
| 架构与实现 | [技术架构](ARCHITECTURE.zh-CN.md) · [Rust 核心](architecture/rust-core.md) · [代码归属](architecture/ownership.md) · [会话生命周期](architecture/session-lifecycle.md) · [架构检查](architecture/rules.md) · [Hermes 仓库治理](../tools/hermes/README.md) · [LIVI 参考](architecture/livi.md) · [迁移历史](architecture/history.md) |
| 车辆平台 | [ECARX 753 平台笔记](ECARX_753_PLATFORM_NOTES.zh-CN.md) · [无 ADB 权限清单](ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md) · [厂商 SDK 与麦克风策略](ECARX_SDK_CONTEXT.zh-CN.md) |
| 设计与决策 | [车机首页设计](../DESIGN.md) · [代码决策记录](DECISIONS.zh-CN.md) · [需求与操作手册](COOKBOOK.zh-CN.md) · [踩坑记录](pitfalls/README.md) |
| Cookbook 操作 | [诊断连接](cookbook/recipes/trace-connection.md) · [登记验证证据](cookbook/recipes/record-verification.md) · [维护多语言文案](cookbook/recipes/user-visible-strings.md) |
| 贡献与协作 | [仓库约定](../AGENTS.md) · [会话与传输](agent-guides/SESSION_AND_TRANSPORT.md) · [媒体](agent-guides/MEDIA.md) · [协议](agent-guides/PROTOCOLS.md) · [车辆与仪表](agent-guides/VEHICLE.md) · [界面与设置](agent-guides/UI_AND_SETTINGS.md) |
| 署名与许可 | [修改与归属声明](../NOTICE.md) · [第三方声明](THIRD_PARTY_NOTICES.md) · [许可原文](licenses/) · [源码来源](licenses/CoPlay-source-provenance.md) · [商业许可适用范围](licenses/CoPlay-Commercial.txt) |

## 功能与机制说明

查设置路径先看[功能索引](FEATURES.zh-CN.md#0-快速索引)。以下专题保留机制、故障判读和测量依据。历史版本号随原始记录保留，升级后的行为以对应功能分册为准。

- **连接与启动**　[开机优先级与系统应用](STARTUP_PRIORITY_AND_SYSTEM_APP.zh-CN.md) · [RFCOMM 与 iAP2 局部恢复](RFCOMM_LOCAL_RECOVERY.zh-CN.md) · [无线启动诊断](WIRELESS_DIAGNOSTICS.md) · [启动耗时采样](CARPLAY_STARTUP_SAMPLING.zh-CN.md) · [默认模式的日志完整性](DIAGNOSTICS_DEFAULT_MODE.zh-CN.md)
- **画面与布局**　[保留系统栏时的前台视频布局](FOREGROUND_VIDEO_LAYOUT.zh-CN.md) · [高通低延迟解码实车验证](QUALCOMM_LOW_LATENCY.zh-CN.md)
- **音频与媒体**　[原车蓝牙媒体让行](BLUETOOTH_MEDIA_YIELD.md) · [音乐缓冲](BUFFERED_AUDIO.md) · [车机媒体集成](MEDIACENTER_BACKENDS.md)
- **导航与仪表**　[车道与路口图识别](../native/nav-vision/README.md) · [753 导航接管决策](NAVIGATION_TAKEOVER_DECISION.zh-CN.md) · [v109 导航验证素材](verification/navigation-v109/)

## 验证素材与基准

| 日期 | 验证内容 |
| --- | --- |
| 2026-11-21 | [753 投影与发动机转速](benchmarks/ecarx-753-projection-rpm-2026-11-21.md) |
| 2026-11-15 | [默认诊断模式下的手机台架测试](benchmarks/default-diagnostics-mi8-2026-11-15.md) |
| 2026-11-14 | [车速、挡位与恢复](benchmarks/vehicle-speed-2026-11-14.md) |
| 2026-11-11 | [原生 ChaCha 解密性能](benchmarks/native-chacha-2026-11-11.md) |
| 2026-11-10 | [预编译 libopus 编码性能](benchmarks/native-opus-2026-11-10.md) |

## 发布

CoPlay 的版本、安装包与更新说明以 [GitHub Releases](https://github.com/jianyun8023/coplay-ecarx/releases) 为准。[历史变更日志](../CHANGELOG.md)记录 DiPlay 的版本线，另见 [DiPlay 上游](https://github.com/shihabal3amri/DiPlay)。

## 历史审计与迁移计划

以下记录保留 2026 年 11 月的提交、路径、命令和证据。复核历史问题时先看同一报告中较晚的复审结论。查当前任务请用[构建指南](BUILD.md#mise-tasks)和[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)。

| 追溯问题 | 历史记录 | 当前依据 |
| --- | --- | --- |
| 当时的发布包有哪些来源和依赖证据？ | [发布包只读审计](audit/SECTION7-RELEASE-AUDIT.zh-CN.md) | [第三方声明](THIRD_PARTY_NOTICES.md) |
| 拆分前的边界问题如何修复？ | [Z1 初审](audit/Z1-BOUNDARY-AUDIT.zh-CN.md) · [限定范围复审](audit/Z1-BOUNDARY-AUDIT.zh-CN.md#10-修复后复审2026-11-25) | [核心约束](architecture/rust-core.md) |
| 核心拆分如何规划和准备？ | [C1 计划](audit/C1-EXECUTION-PLAN.zh-CN.md) · [媒体公开契约准备](audit/C1-MEDIA-PREPARATION-RESULTS.zh-CN.md) | [模块与职责](ARCHITECTURE.zh-CN.md#2-模块) |

## 文档维护

决策分册和专题引用同一行为时，在决策页解释取舍，在专题页说明机制。索引只维护入口，无需同步条目数和版本号。每项事实按[文档归属](../AGENTS.md#文档归属)维护一份正文。变更时从下表找到依据，再核对受影响的入口。

| 改动 | 核对依据 | 同步范围 |
| --- | --- | --- |
| 设置名称、分组、默认值 | [设置分类](../app/src/main/kotlin/run/jianyun/coplay/SettingsInformationArchitecture.kt)、[设置页](../app/src/main/kotlin/run/jianyun/coplay/SettingsSections.kt)、对应偏好实现与[语言资源](../app/src/main/res/) | 车主手册、功能分册、简繁中文与英文入口、测试步骤 |
| 界面结构或组件迁移 | [界面指南](agent-guides/UI_AND_SETTINGS.md)、[组件与主题](../app/src/main/kotlin/run/jianyun/coplay/ui/) | 设计文档、源码链接、注明版本的截图 |
| 构建任务、签名、版本与发布 | [mise 任务](../mise.toml)、[应用构建配置](../app/build.gradle.kts)、[工作流](../.github/workflows/)、[更新器](../app/src/main/kotlin/run/jianyun/coplay/update/UpdateCatalog.kt) | 两份构建指南、分支与发布、安装与升级说明、[配置模板](../.env.example) |
| 模块拆分、职责变化 | [Rust 工作区](../native/Cargo.toml)、[Android 模块](../settings.gradle.kts)、[架构检查](architecture/rules.md) | 架构分册、模块指南、测试清单与验收矩阵 |
| 新的测试或车机反馈 | 对应提交、包身份、设备和场景 | 更新对应验收项，区分自动化、手机台架与实车，注明未验证范围 |

新增专题在本页登记，分册在对应主题索引登记。移动或删除前检查入站链接，包括 Markdown、HTML 图片路径和章节锚点。历史记录保留当时的版本、结论和局限。旧命令只用于追溯。

纯文档改动按[仓库检查约定](../AGENTS.md#检查)核对差异与链接。仓库只收录脱敏摘要和必要素材，保留有效基准、决策依据和第三方署名。临时调研、交接、机器路径、原始日志、APK、认证与签名资产留在本地工作区。
