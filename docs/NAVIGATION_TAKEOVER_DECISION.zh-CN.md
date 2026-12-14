# 753 导航接管路线决策（停包方案）

2026-11-01 · 领克 01（DCY11，753 车机）· 本文档为决策证据，随仓库保存。

## 决策

[导航接管设置](features/cluster-navigation.md#36-导航接管v109)说明使用条件和原厂卡片影响。下文的 v109 记录来自模拟器。HUD／车道显示的后续结论见[验收矩阵](RUST_CORE_REMAINING.zh-CN.md#音视频车辆与仪表)。

导航接管采用**停包方案**：CarPlay 导航开始时禁用原厂 `ecarx.naviservice`，结束后重新启用并延迟 2 秒启动服务（对齐 HY/DCYTools 1.13 的顺序，但实现方式不同，见下）。**不保留 MQTT 距离纠偏（`EcarxDimDistanceGuard`）作为兜底**；该守护通道停用，代码仅保留在仓库历史中。

## 背景与取舍

原厂导航插件会通过共享 MQTT 主题向仪表写入错误的"1 米"距离，与 CarPlay 投屏的导航数据冲突。曾并行评估两条路线：

| 维度 | 停包（采用） | MQTT 纠偏（弃用） |
|---|---|---|
| 脏数据来源 | 从源头移除写入方，实测归零 | 事后纠正，覆盖面不可枚举 |
| 依赖面 | 包名 + 平台签名权限（`CHANGE_COMPONENT_ENABLED_STATE`），失败可检测 | 无文档的内部主题 + 逐字节复刻的载荷格式，固件变更即静默失效 |
| 代价 | 原厂首页导航卡片绑定被删、需手工重加（已确认接受） | 错误值短暂上总线；车道面缺陷（去重跳过导致原厂清空后不重发）已复现 |
| 失败模式 | 恢复失败＝原厂导航不可用，严重但可检测、可修复 | 静默失效，脏值回归而无告警 |

选择停包的核心理由：**纠偏是数据面的寄生方案，能力边界未知且失效不可见；停包的接口粗但稳，失败可检测。** 宁可接受可修复的严重错误，也不维持一条会静默失效的通道。

## 决策前提（均已由车主确认）

1. 实车停包权限可用（DiPlay 车测包为 platform 签名，权限属签名级）。
2. 首页导航卡片消失、恢复后手工重加一次，可接受。

## 实现要求

- **停包**：不照搬 HY 的 `Runtime.exec("pm disable ...")`（DCYTools 的隐式 shell 身份路径），直接调用 `PackageManager.setApplicationEnabledSetting("ecarx.naviservice", DISABLED_USER, 0)`，前后读回包状态校验并记日志。台架重放已验证的正是 `DISABLED_USER`（enabled=3）。
- **恢复**：恢复停包前的状态（通常为 `COMPONENT_ENABLED_STATE_DEFAULT`，显式启用的包仍为 `ENABLED`）→ 延迟 2 秒 → `startForegroundService` 启动 NaviService（Android 9 普通后台 startservice 会被拒绝，台架已证实）→ 用 `REAL_GET_TASKS` 校验原厂进程存活，确认后清除标记。原先已被用户禁用的包保持原状。
- **异常退出恢复**。停包前写入持久标记，确认恢复后清除。应用启动、投屏会话结束和 [BOOT_COMPLETED](../app/src/main/kotlin/run/jianyun/coplay/BootReceiver.kt) 都有恢复入口。[NavigationOutputs](../shared/src/main/kotlin/run/jianyun/coplay/hud/NavigationOutputs.kt) 在导航空闲时尝试恢复，避免中断新路线。
- **守护停用**：停包成功时不得启动 `EcarxDimDistanceGuard`；两条通道不并行。若停包失败，按"可检测错误"处理（告警 + 记录），不静默降级到纠偏。

## v109 验证结果

Android 9 模拟器授予测试版 DiPlay 与平台签名有关的两项权限，通过应用自身执行停包与恢复，16 个生命周期检查点通过。到达、取消和断开都会恢复原厂服务。取消后 547 毫秒再次开始导航，旧的延迟任务未打断新路线。原本由用户禁用的包在退出后仍保持禁用。导航时强停 DiPlay 会保留停包状态，下一次正常打开 DiPlay 后恢复原厂服务并清除标记。

苹果地图两段（326、280 帧）、百度地图一段（735 帧）、高德地图一段（531 帧），合计 1,872 帧，12 个模拟仪表检查点全部通过。苹果验证五车道与路口隐藏后恢复，百度验证三个路口的车道切换，高德在 496 米处显示路名和距离。该段高德输入没有车道帧，尚不能验证其车道显示。各轮导航结束后原厂进程均恢复。这批回放没有覆盖物理仪表。[地图回放结果](verification/navigation-v109/maps.json) · [停包与恢复检查](verification/navigation-v109/lifecycle.json)

**整机重启后的使用空窗。** v109 在 Android 9 模拟器接管原厂插件、确认停包状态落盘后冷启动。关闭 DiPlay 开机自动打开时，开机广播拉起了进程，但没有恢复原厂插件。开机后 7.94 至 28.50 秒的五次采样中，原厂包均处于停用状态且没有进程；手动打开 DiPlay 后，在开机后 31.78 秒确认原厂包和服务恢复并清除标记。这是增加开机空闲恢复检查前的行为。后续修复的实车范围见[平台笔记](ECARX_753_PLATFORM_NOTES.zh-CN.md#7-验证矩阵)。工作区原始记录见 `analysis/20261101-nav-coverage/lifecycle/9-persist-after.json`。

**补测范围。** 在高德原有 531 帧中加入 2 个合成车道帧和 3 个显示/索引更新，6 个画面检查点通过；这次未取得高德手机实际发送的非空车道字段。[后续画面识别](features/cluster-navigation.md#高德车道辅助识别与路口放大图)使用视频帧，证据单独记录。苹果原始车道帧在受控引导上下文中验证了图标 32、33 和普通掉头 5，合成车道补齐 31、34–38。另在两个真实苹果路口索引复现复合掉头缺陷：一条车道同时含 -180 与 -90 时，v109 可能清空整排车道。证据和复跑输入见工作区 `analysis/20261101-nav-coverage/README.md`。

复合掉头修复后，以原始苹果车道帧在模拟器上重放 0 → 7 → 0 → 5。索引 7 保留全部三条车道（11、30、32）；索引 5 中直行高亮的复合掉头使用 71，同排其余两条为 15、3。隐藏、重新显示与导航结束清空均已验证。修复针对原厂已有图标的组合，其他未知方向组合仍沿用原处理。[模拟器回归记录](verification/navigation-v109/compound-uturn.json)

## 证据索引（工作区 lyno-carplay）

- `docs/753导航接管方案对比.md` — 两方案完整对比与决策更新（本文档的源文件）。
- `analysis/20261101-hy-vs-diplay/` — 同路线三轮对照：启用期原厂 24 次调用含 3 次 1 米，停用期 0/0；车道丢失复现记录。
- `analysis/20261101-oem-widget/` — 原厂桌面（launcher3 v999）复测：停包删卡片绑定，HY 延迟 2 秒恢复顺序同样不回来，手工重加得到新绑定。
- `handoff-support/emulator-lab/mock/results/internal-navigation-takeover-20261030/` — 75 秒台架：启用期 90 次原厂调用、11 次 1 米；停用期 0/0，DiPlay 452 次不受影响。
- `logs/cap-v104-20261031-session1/analysis/navigation-distance/` — 纠偏能力边界实车证据：v104 密集注入漏末条、需人工恢复（后经 `83c3d41a` 修复并于 v106 实车验证，但车道面缺陷仍在）。
- `analysis/dcytools113-20261029/sources/` — HY 停包机制反编译源码（`r1/b.java` case 6/7、`ApiService.p0` 的 Runtime.exec 实现）。
