# 连接时停留在首页，连接成功后再进入投屏窗口

- **状态**：待决策（已完成调研，尚未实施）
- **日期**：2026-11-25
- **范围**：首页「连接 iPhone」入口；Android 9 / API 28、ECARX 753；第一期建议只覆盖无线常规路径
- **相关决策**：待实施后写入 [代码决策记录](../../DECISIONS.zh-CN.md)
- **证据级别**：源码与文档调研；没有新增台架或实车验证

> 本文是需求/方案页，不代表当前行为。当前连接行为以 [功能说明](../../FEATURES.zh-CN.md) 为准，职责归属以 [架构说明](../../ARCHITECTURE.zh-CN.md) 为准。

## 1. 需求

主页面点击「连接 CarPlay」后，不先进入连接页；先在首页完成连接，连接成功后再进入投屏窗口。

## 2. 验收标准（待确认）

| # | 验收项 | 说明 |
| --- | --- | --- |
| 1 | 首页保持可见 | 点击连接后仍停留首页，连接卡显示「正在准备 / 正在连接」 |
| 2 | 无整页连接页 | 正常连接期间不出现投屏窗口内的整页等待界面 |
| 3 | 连接后自动切换 | 会话就绪后自动进入投屏窗口，无需驾驶员再点一次 |
| 4 | 失败可恢复 | 失败/缺权限/超时回退现有连接页，保留原有错误、重试、重置 Wi-Fi |
| 5 | 取消语义不变 | `CarPlayStartSession` 前可取消；已发出后保留后台尝试；后台失败停止，不在首页背后重试 |
| 6 | 其他入口不变 | USB 插入、开机直启、桌面气泡/小组件、通知等路径第一期保持现状 |
| 7 | 实车验证 | 台架/单测不等于实车验收；至少覆盖无线两种热点模式、失败和取消 |

## 3. 当前行为

### 3.1 两个连接页

| 页面 | 位置 | 出现时机 |
| --- | --- | --- |
| 投屏窗口内的整页等待界面 | `CarPlayHostActivity.buildWaitingPanel()` | 首页点击连接、USB 插入、开机直启、蓝牙唤醒等打开投屏窗口的路径 |
| 首页应用内的「正在打开 CarPlay…」页 | `Screen.CarPlayStarting` | 应用启动自动连接时先显示，再打开投屏窗口 |

首页手动连接时，[SessionController](../../../app/src/main/kotlin/run/jianyun/coplay/SessionController.kt) 的 `connectWithSource` 可先启动热点，`connectPreparedWithSource` 检查设置和手机选择。通过后，如有旧会话则等它停止，再由 `openProjection()` 请求打开投屏窗口并等待首帧。[自动连接](../../features/connection.md#22-自动连接)还可能先显示首页启动页。

[无线 RFCOMM 预连接](../../../shared/src/main/kotlin/run/jianyun/coplay/orchestration/RfcommPreconnect.kt)处理蓝牙链路。这里提议的首页预连接还要改变窗口打开时机和宿主交接流程。

### 3.2 入口

| 入口 | 当前结果 | 第一期 |
| --- | --- | --- |
| 首页主按钮（无线） | 前置检查通过后打开投屏窗口并显示整页等待 | ✅ 目标 |
| 首页 USB 按钮 | 同上 | 第二期 |
| 应用启动自动连接 | `CarPlayStarting` 页 → 投屏窗口等待页 | 第二期 |
| 开机直启 | 直接打开投屏窗口 | 保持现状 |
| 手机蓝牙 ACL 唤醒 | 首页 → 连接 → 投屏窗口等待页 | 需单独确认，首期保持现状 |
| USB 插入、通知、设置画面调节、`MapEmbedService` | 无会话时仍会走投屏窗口等待页 | 保持现状 |

### 3.3 为什么一定先出现等待页

1. **窗口尺寸**：`HostStartupRequest` 的尺寸来自投屏窗口 `videoView` 的实际布局，会话启动前必须先有窗口。
2. **视频 Surface**：解码输出要挂到投屏窗口的 `TextureView` / `SurfaceView`。
3. **权限与恢复**：投屏窗口负责麦克风、定位、无线、有线权限、VPN 授权，以及自动重试、USB 回退、控制丢失恢复。
4. **任务栈**：投屏窗口使用 `taskAffinity=".carplay"` + `singleTask`，与首页不在同一 task；透明窗口盖住首页不可靠。

## 4. 方案与决策

以下均为候选设计。`CarPlayPreconnect` 和 `markSessionActive(session)` 是拟议名称。现有的[后台交接与重试规则](../../architecture/session-lifecycle.md)继续适用。

### 4.1 方案矩阵

| 方案 | 首页保持可见 | 结论 |
| --- | --- | --- |
| 后台预连接，连上再开投屏窗口 | ✅ | **推荐** |
| 保留投屏窗口，只把整页等待改成小浮层/延迟 | ❌ | 可做过渡版本 |
| 透明投屏窗口盖住首页 | 名义上 ✅ | 不可行（task 栈、首页暂停） |
| 在投屏窗口里复制首页 UI | 视觉上 ✅ | 不推荐（UI 双份） |
| 常驻预热会话 | 仅二次连接快 | 不能替代 |
| 首页窗口内嵌视频 Surface | ✅ | 长期方向，不现实 |

### 4.2 推荐方案

```
首页点击连接
  → 首页保持可见，进程级预连接协调器
  → 复用 CarPlayHostSessionFactory prepare/assemble
  → 复用 CarPlayBackgroundSession 发布会话
  → controller.start()
  → 控制通道就绪或 AirPlay 会话激活
  → 自动打开 CarPlayHostActivity
  → adoptBackgroundSession() 接管并挂 Surface
```

可复用的现有能力：

- `CarPlayHostSessionFactory` 可在 Activity 之外准备/组装；无 Surface 时 `AndroidMediaSink` 允许 `surface == null`，`VideoDecoder` 只丢弃视频帧。
- `CarPlayBackgroundSession` 已支持发布会话、停止和跨宿主接管。
- `CarPlayHostActivity.adoptBackgroundSession()` 已支持接管运行中的会话，并会重放最后一次状态和已激活的屏幕流。
- `CarPlayController.attachUi()` 重放最后一次状态；`AndroidMediaSink.setScreenStreamActiveChangedListener()` 重放已激活的流。
- `CarPlayGlance.connected` 由控制器在 AirPlay 会话激活时设置，不依赖投屏窗口。

### 4.3 切换点

| 方案 | 信号 | 优点 | 代价 |
| --- | --- | --- | --- |
| R1 | `RunningControl` / `RunningWireless` | 投屏窗口仍负责后续 `onSessionActive` 副作用 | 切换后还有一小段黑屏/小浮层 |
| R2 | `CarPlayGlance.connected` / AirPlay 会话激活 | 首页保留到真正连上，最接近需求 | 接管时必须补做会话激活副作用 |

建议 **R2 优先，R1 回退**。R2 需要把会话激活副作用提取成共享的 `markSessionActive(session)`，由投屏窗口的 `onSessionActive` 回调和接管路径共用，至少覆盖：

- `CarPlayBackgroundSession.active`
- `GeelyWheelKeys.start`
- `CarPlayMediaSession.onSessionActive`
- `LastConnectionProblem.clear`
- `callPopupReady`
- ECARX 方向盘注册
- `startupRetryBudget.sessionActive`
- 夜间模式、主题诊断、蓝牙让位、自动播放

### 4.4 实施要点

- **共享启动参数**：首页和投屏窗口使用同一套 `HostStartupRequest` 构建逻辑（尺寸、系统栏、安全区、缩放、FPS、HEVC、热点、位置上报、麦克风、蓝牙地址、旋钮、App 名）。
- **尺寸规则**：只在首页全屏、非多窗口、窗口尺寸等于真实屏幕尺寸时预连接；桌面卡片/多窗口回退现有流程。尺寸不一致会触发投屏窗口 `restartCarPlay("Display size changed")`。
- **权限**：麦克风必须已授予；定位（开启位置上报时）；无线权限；有线要求 `VpnService.prepare() == null`。任一不满足回退投屏窗口，由它申请。
- **失败**：组装前失败关闭资源并回退；组装后失败保留 controller，让投屏窗口接管并复用现有错误/重试路径。
- **取消**：离开首页时按 `CarPlayStartSession` 是否发出决定取消或保留；保留时失败停止，不自动重试。
- **投屏窗口**：预连接接管模式下不显示整页等待，仅失败或 10 秒无画面时展开完整说明。
- **首页 UI**：连接中显示「正在准备 / 正在连接」，提供取消或防重复提交；不要让主按钮提前变成「打开 CarPlay」。

### 4.5 待确认决策

| # | 决策 | 建议 |
| --- | --- | --- |
| 1 | 「连接 OK」用控制通道就绪还是会话激活 | R2 优先，R1 回退 |
| 2 | 预连接期间音频先开始是否接受 | 需要产品确认 |
| 3 | 失败时回首页还是打开投屏窗口 | 打开投屏窗口，复用现有恢复 UI |
| 4 | 预连接期间改设置/换设备 | 连接设置变更时取消并提示重连；普通设置保留 |
| 5 | 第一期是否只做无线 | 是 |
| 6 | 首页是否提供取消 | 需要 |
| 7 | 接管后等待期显示什么 | 纯黑或底部小状态条 |
| 8 | 开机直启、自动连接是否统一 | 后续阶段 |

## 5. 实施计划

| 阶段 | 内容 | 前置 |
| --- | --- | --- |
| 1 | 共享启动参数 + 尺寸计算 + 测试，不改行为 | 决策 1 确认 |
| 2 | 无线预连接 + 首页状态/取消 + 自动切窗 | 阶段 1 |
| 3 | 投屏窗口接管对账 + 无整页等待模式 | 阶段 2 |
| 4 | 失败/重试/后台尝试语义对齐 | 阶段 2 |
| 5 | USB、自动连接、开机路径统一（可选） | 阶段 2–4 |

## 6. 验证

下列用例用于评估方案，尚未作为首页预连接验收执行。现有[宿主交接探针](../../RUST_CORE_REMAINING.zh-CN.md#连接宿主与-usb)只覆盖合成会话到启动重建的过程。

### 6.1 自动化

- 预连接状态机：准备→发布→就绪、取消、失败、缺权限、离开首页。
- 首页与投屏窗口启动参数一致性；全屏/卡片/多窗口、系统栏、1920×1080 / 1920×944。
- 接管已激活会话的副作用对账。
- 回归：`CarPlayHostStartupTest`、`CarPlayPendingAttemptCancelTest`、`CarPlayNoPictureTest`、`CarPlayBackgroundSessionTest`、`CarPlayHostInsetsTest`、`HomeConnectedStateTest`、`CarPlayVpnConsentTest`、`ManualHotspotHostGateTest`、`WirelessPermissionRefusalTest`、`LauncherIntentTest`。

### 6.2 台架/实车

- 无线两种热点模式（车机热点、现有 Wi-Fi）。
- 连接失败、超时、取消、离开首页再返回。
- 音频先开始、夜间模式、媒体会话、蓝牙让位、自动播放。
- 启动采样对照，见 [启动耗时采样](../../CARPLAY_STARTUP_SAMPLING.zh-CN.md)；不能把首页停留时间当作连接耗时。
- 实车验收按 [验收矩阵](../../RUST_CORE_REMAINING.zh-CN.md) 登记，不能由单测/台架替代。

## 7. 回退

- `CarPlayPreconnect` 启动后若未发布会话，直接关闭并回退现有 `openProjection()`。
- 已发布会话时由 `CarPlayBackgroundSession.stop()` 停止，投屏窗口按现有接管路径处理。
- 预连接只在首页全屏路径启用；桌面卡片、多窗口、缺权限、USB 接管全部回退。
- 保留现有投屏窗口整页等待作为最终兜底；不做不可逆的持久化格式变更。

## 8. 关联文档与代码

- [功能与使用说明](../../FEATURES.zh-CN.md)
- [技术架构](../../ARCHITECTURE.zh-CN.md)
- [会话与传输指南](../../agent-guides/SESSION_AND_TRANSPORT.md)
- [代码决策记录](../../DECISIONS.zh-CN.md)
- [车机首页设计](../../../DESIGN.md)
- [SessionController.kt](../../../app/src/main/kotlin/run/jianyun/coplay/SessionController.kt)
- [CoPlayActivity.kt](../../../app/src/main/kotlin/run/jianyun/coplay/CoPlayActivity.kt)
- [CarPlayHostActivity.kt](../../../app/src/main/kotlin/run/jianyun/coplay/CarPlayHostActivity.kt)
- [CarPlayHostSessionFactory.kt](../../../app/src/main/kotlin/run/jianyun/coplay/CarPlayHostSessionFactory.kt)
- [CarPlayBackgroundSession.kt](../../../app/src/main/kotlin/run/jianyun/coplay/CarPlayBackgroundSession.kt)
- [CarPlayController.kt](../../../shared/src/main/kotlin/run/jianyun/coplay/orchestration/CarPlayController.kt)
- [AndroidMediaSink.kt](../../../shared/src/main/kotlin/run/jianyun/coplay/media/AndroidMediaSink.kt)

## 9. 变更记录

| 日期 | 变化 |
| --- | --- |
| 2026-11-25 | 建立需求页；完成源码/文档调研，推荐后台预连接 + R2 切换点，等待产品决策 |
| 2026-12-14 | 复核首页连接前置条件与投屏入口，区分 RFCOMM 预连接和拟议的窗口切换，维持待决策状态 |
