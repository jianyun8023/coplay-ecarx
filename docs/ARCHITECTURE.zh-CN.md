# CoPlay 技术架构

本文说明 CoPlay 领克 01 / ECARX 753 移植版的模块划分、会话组成和当前 Rust 核心／Kotlin 薄宿主边界。代码归属的全局规则以根目录 [AGENTS.md](../AGENTS.md) 为准，详细契约按其[任务索引](../AGENTS.md#任务指南)读取对应指南；厂商接口与实车结论见[平台笔记](ECARX_753_PLATFORM_NOTES.zh-CN.md)。

原生媒体阶段 1 由 PR #94 合入 `dev`，阶段 2–6 及 AAudio 正确性修复经 PR #97 合入，Rust 核心主体迁移已完成。后续修复与验收按批记录；实现完成不等于所有实车场景通过。当前状态见[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)。

后续职责收敛已实施，当前归属见下文；阶段性任务方案与过程台架记录已退出当前文档集。AAC 输入与连续采集链、ECARX MQTT、HUD 发布策略、控制通道残留与下行音频循环均已归入 Rust。

## 当前 Rust 核心与平台边界

PR #97 已完成 Rust 核心与 Kotlin Android 薄宿主集成；`feat/rust-carplay-core`／`feat/rust-protocol-media-all` 和已关闭的 [#96](https://github.com/jianyun8023/diplay-ecarx/issues/96) 仅作历史入口，不再指定工作分支或当前待办。源码归属与设备／实车验收分别记录；当前剩余项以[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)为准，不能由 #96／#98／#99 的关闭状态推定全部通过。

| 当前归属 | 职责 |
| --- | --- |
| Rust 核心 | AirPlay／RTSP、bplist、配对／控制加密、iAP2；有线／无线会话代际、超时、重试、拆除与恢复；媒体队列、锚点、时钟、背压、编解码及路由决策；导航状态、HUD 发布策略、ECARX MQTT 消息与观察状态、车辆数据转换、触摸与按键协议。 |
| Kotlin 宿主与适配 | UI、Activity／Service 生命周期、权限、平台对象和线程；蓝牙／热点、音频焦点、USB 认领／VPN、平台存储及车机 SDK 调用。向 Rust 报告能力、事件与动作结果，执行 Rust 请求。 |
| 继续使用的平台／原生能力 | 硬件编解码器、Surface、AudioTrack／AAudio、AudioRecord、既有 Speex 库与车机接口，保留现有校准及兼容行为。 |

2026-11-14 媒体状态归属补齐：

| 状态 | Rust 唯一决策方 | Kotlin 保留 |
| --- | --- | --- |
| 视频配置与关键帧 | 配置候选推进、拒绝／降级、首帧状态、最近配置与重复判断；主动刷新与自动恢复共用 pipe 内的关键帧节流时间。帧队列、背压与参考链也只在 vpipe。 | codec 操作结果、Surface／GL、能力枚举、硬件探测、简单控制邮箱（`VideoControlMailbox`：FIFO、可中断、关闭唤醒、Detach 排空）与资源锁。 |
| 封面恢复与队列 | 曲目识别、代际、一次发送预算、取消规则、版本淘汰、内容去重和缓存淘汰。 | Handler／Executor、发送和解码、图片引用／回收、平台会话对象身份、媒体发布；Kotlin 门面以具名结果消费 artwork 队列快照，业务不再读取变长布局。 |
| MediaCenter | 播放申请条件、忽略 transfer ID 的发布比较及平台调用完成后的快照提交。 | Binder 注册／调用／清理、调用返回值及超时／不确定结果保护。 |
| 音频恢复与导航提示音 | 录音读错／持续无音频的独立重试预算；duck、可听流计数与释放延迟；音频焦点的通道优先级、请求意图与各通道目标增益。 | AudioRecord 重启与取消、AudioFocusRequest／Runnable 身份、实际授权结果、active 输出表、应用音量记账、时钟及 AEC／renderer 资源寿命。 |

平台动作返回后再按原有时点提交核心结果：读错重启成功才计数，持续无音频则每次尝试都计数；MediaCenter 正常返回但拒绝发布仍记录已尝试的快照，超时或会话失效不提交。测试专用的视频计时与参考链门面不再进入生产 Kotlin 源集。该批构建与测试结果单独登记，不能沿用此前实车通过记录。

当前生产归属：

1. 媒体闭环：音频接收器直入队列、逐包反馈、缓冲音乐锚点、SETRATE／FLUSH、PI 时钟、背压、输出门限、AAC 与 PCM／Opus 已接入 Rust；Java／NDK 视频的节拍、队列、参考链与 codec 策略也由 Rust 拥有。已通过的历史台架／实车场景与最新变更的组合缺口分别登记。
2. 协议编解码、配对与控制加密：RTSP、bplist、control／event、PairVerify、PairSetup／SRP、完整 MFiSAP、NTP、iAP2 body／link／握手／文件传输、USBMUX、Lockdown 与默认 NCM 路径已接入 Rust；平台存储、PKIX／JCA 硬件密钥及真实 MFi I/O 保留适配层。
3. 会话控制：WirelessRunState、WirelessBootstrapRecovery、wired Iap2ControlDeadline、wireless deadline、watchdog 决策、controller／VPN 代际和 AirPlay 流协商状态由 Rust 持有；wired 配对／CarKit 重试与终端结果由 `session::wired_stack` 持有，控制加密启用时机由 `session::airplay::after_response` 持有；Kotlin 执行平台资源动作和调度，平台结果携带所属代际。
4. 导航、车辆转换和输入协议：EV 0xA101、导航状态、HID／触摸槽、IdentificationInformation、PASCD、NMEA 及仪表／HUD 转换、位置／EV 订阅与节流由 Rust 持有。Android／车机适配、Calendar／Formatter 保留 Kotlin；PASCD 生产车速由 `EcarxVehicleSpeedSource` 从 ECARX `ISensor` 1048832（m/s）与 VHAL `GEAR_SELECTION` 采集后送入既有 Rust 编码，实车订阅路径已有日志；动态 PASCD 输出与真实服务恢复边界见[专项复核](benchmarks/vehicle-speed-2026-11-14.md)。

当前验收状态与恢复条件以[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)为准。开发中运行定向回归，可交付批次最终运行完整 CI、所需 ABI 构建和可执行的设备验证，不把旧批通过替代最新变更验收。

## 架构分册

- [Rust 核心与平台约束](architecture/rust-core.md) — 可移植性不变量、crate 布局、构建与边界约定。
- [协议、会话与各路径实现](architecture/ownership.md) — 6.3／6.4 的逐 owner 实现事实。
- [可执行的架构规则](architecture/rules.md) — Hermes 规则 ID、拦截写法与修复位置。
- [LIVI 参考与复用](architecture/livi.md) — 上游模块对应、来源提交与复用边界。
- [迁移开销与阶段验收](architecture/history.md) — 迁移前测量与阶段验收目标。

## 1. 目标平台

- 量产目标：Android 9 / API 28，ECARX 753（高通 820A），车机平台签名。当前适配的 820A 使用 `arm64-v8a`，作为默认（也是默认构建）的生产包；`armeabi-v7a` 回退包和模拟器 `x86_64` 包改为按需显式构建（`-PcoplayAbis=...` / `scripts/check_rust_android_native.sh <abi>`），默认不构建、不测试。构建覆盖不等于全部运行时验收。
- 其他 Android 版本（小米 8 台架、模拟器）只用于调试与对照，不作为性能结论的唯一依据。
- 运行、权限与恢复不能依赖 ADB。

## 2. 模块

| Gradle 模块 | 目录 | 职责 |
| --- | --- | --- |
| `:app` | `app/` | 车机安装的应用（`run.jianyun.coplay`），打包与签名、R8 规则，以及宿主界面与生命周期，包括 `CarPlayHostActivity`、`CoPlayActivity`（设置）、侧边栏、媒体会话、持久化。 |
| `:shared` | `shared/` | Android 平台适配、连接与媒体 I/O、JNI 绑定；打包来自 `native/` 的已验证原生库。 |
| `:maphost` | `samples/maphost/` | 仪表地图宿主示例。 |

应用内部由 `app/AppServices` 选择 `adapter` 的实现。适配器依赖 `port` 契约及 `:shared` 提供的 Android 能力。首页和设置宿主向页面提供所需的值、回调和端口。Gradle 门禁检查解析后的编译及运行时依赖图。 [Hermes 架构入口](../tools/hermes/README.md)

`shared` 的包分层：

| 包 | 内容 |
| --- | --- |
| `orchestration` | `CarPlayController`／`WirelessRun`：执行 Rust 会话／恢复／watchdog owner 返回的动作，持有 SDK 资源、回调及线程交接；保留状态发布契约。 |
| `bluetooth`、`transport`、`iap2`、`mfi` | 蓝牙 RFCOMM、iAP2 链路与消息、USB（usbmux / NCM）、MFi 认证和连接失败契约。 |
| `network` | 热点配置及校验、车机热点、本地热点、Wi-Fi Direct、现有 Wi-Fi、Bonjour、有线用的 `CarPlayVpnService` 与 IPv6 NCM 桥。 |
| `airplay` | AirPlay 控制会话（RTSP、配对、加密控制通道、bplist）与各媒体流的接收端（`ScreenStream`、`AudioStream`、`BufferedAudioStream`）。 |
| `media` | 渲染与采集：`AndroidMediaSink`、`VideoDecoder`、`AudioRenderer`、`MicrophoneUplink`、音频焦点与路由。 |
| `hud`、`location`、`glance` | 仪表 / HUD 导航输出、车辆信号、定位上送。 |

### Kotlin 宿主后续治理

| 优先级 | 热区和触发条件 | 治理方向 |
| --- | --- | --- |
| 高 | 定位设置。活动会话中，`SessionController.kt` 的 `applyLocationReporting` 保存后直接调用 `connect`，其间会停止旧会话。`LocationReportingSettingsTest` 对启用和关闭都要求立即重连，设置指南却要求司机确认。 | 分别确定启用和关闭的生效时机，特别是司机关闭位置上报后，旧会话何时停止发送。让设置说明、重连入口和验收用例表达同一策略。 |
| 中 | 仪表窗口交接。`CarPlayBackgroundSession.store/clear` 持有会话锁时调用 `EcarxClusterSession.close`，其中包含注销显示监听、解绑输出和主线程窗口清理。 | 先覆盖宿主接管、控制器替换和旧窗口释放的顺序，再缩小会话锁负责的范围。重点检查旧窗口释放时，新的输出监听仍有正确的所有者。 |
| 中 | 挡位读取。`HomeVehicleTelemetry` 和 `EcarxVehicleSpeedSource` 各自注册 VHAL 属性 `289408000`、检查事件状态并映射 P/R/N/D。首页随页面订阅，PASCD 随投屏会话订阅，且换挡后要重读速度。 | 优先共用平台事件解码。首页和 PASCD 分别管理注册、释放和换挡后处理，用同一组样本验证未知挡位、服务断开及恢复。 |
| 中 | 页面路由。`AppCoordinator` 已持有 `Screen`，宿主内的 `page: String` 写入仍经 `Screen.fromRoute` 转换，拼错的内部目的地会静默回到首页。 | 从正在修改的内部入口开始使用 `navigate(Screen)` 或 `openSettings(category)`。Intent 和状态恢复继续在各自的入口解析字符串。 |

## 3. 一次会话的组成

1. **发现与引导**：蓝牙 RFCOMM 上跑 iAP2，交换 Wi-Fi 凭据（无线）或经 USB 走 iAP2 / NCM（有线）。
2. **网络**：无线时 iPhone 连到车机热点、本地热点、Wi-Fi Direct 或同一现有 Wi-Fi；有线时 `NcmUsbBridge` 认领 USB 接口，Rust 引擎在 USB NCM 端点与 `CarPlayVpnService` 建立的 tun 接口之间收发数据。
3. **AirPlay 控制会话**：`AirPlaySession` 处理 RTSP、Pair-Setup / Pair-Verify、MFi SAP，之后控制通道加密（`ControlCipher`）。`SETUP` 按流类型建立媒体流，`CarPlayMediaEngine` 为每条流创建接收端并把解密后的数据交给 `MediaSink`。
4. **媒体流**（类型号为 CarPlay 协议值）：

| 流 | 传输 | 内容 | 接收端 → 消费者 |
| --- | --- | --- | --- |
| 110 主屏 / 111 第二屏（仪表） | TCP | 128 字节头 + ChaCha20-Poly1305 封装的 H.264/HEVC 帧，或明文 avcC/hvcC 配置 | `ScreenStream` → `AndroidMediaSink` → `VideoDecoder` |
| 100/101/102 音频 | UDP RTP | 媒体、导航、通话、Siri；AAC-LC、Opus 或 LPCM，每包 ChaCha20-Poly1305 | `AudioStream` → `AudioRenderer` |
| 103 缓冲音乐 | TCP | 长度前缀的加密 RTP，提前最多约两分钟 | `BufferedAudioStream` → `AudioRenderer` |
| 麦克风 | UDP RTP | Opus 编码、ChaCha20-Poly1305 加密上行 | `MicrophoneUplink` |
| 130 数据流 | TCP | iAP2 隧道等 | `IapTunnel` |

## 4. 当前控制面与数据面

当前边界：Rust 持有协议、会话与媒体核心状态，Kotlin 执行平台动作。SDK 线程间的简单 I/O 交接邮箱、资源保护与 PKIX 身份材料适配仍属于平台层。

2026-11-14 生产入口复核：协议／配对（RTSP、bplist、控制加密、PairVerify／PairSetup、MFiSAP、iAP2）、会话代际／重试／watchdog、媒体队列／节拍／选型／音频调度、USBMUX／Lockdown／NCM 协议，以及导航／HID／车辆转换均已有 Rust owner。入口通过 `NativeMedia.requireAvailable()` 或同等检查要求原生核心；加载失败不会切回旧 Kotlin 核心。旧算法、Bouncy Castle 与 Concentus 参考仅接入 `test`／`androidTest`，见 `gradle/native-core-tests.gradle`，不作为发布 APK 的后备实现。

2026-11-15 补充：`protocols::mqtt` 解释 MQTT 字节、ACK、消息与发布／观察状态；`vehicle::hud` 持有投屏重试、32 项车道缓存和发布快照；`protocols::rtsp::Input` 持有 control／event 的加密和明文残留；`media::audio::renderer` 统一 LPCM／AAC／Opus 分派、SDK 输入／输出循环与可复用 PCM 缓冲。AAC／SDK Opus 仍使用原 Android MediaCodec，由 Rust JNI 驱动，不更换为另一套解码实现。原生 PCM 仅借给同步平台写入回调，释放 codec 输出后才能写 AudioTrack／AAudio。MQTT 的不透明 GC token 由宿主持有，仅 Rust 解释和更新；JSON 兼容解析仍使用平台 JSONObject。

生产树中剩余的 Kotlin 路径应按实际职责判断：

| 路径 | 当前触发条件与职责 | 清理判断 |
| --- | --- | --- |
| Java MediaCodec 视频循环 | 已删除备用喂帧／出帧循环及输出线程开关；所有视频均创建 Rust／NDK pipe。API < 28 或 pipe 创建失败明确报错。 | v150 实车 18 次首输入、18 次首渲染均为原生路径。保留原生 codec 重试／软解／厂商参数降级，以及 Java 硬件可用性探测；验收边界见[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)。 |
| AudioTrack／旧式流类型 | usage 音乐和导航尝试 AAudio；通话、Siri、指定 legacy stream 正常使用 AudioTrack，AAudio 打开失败也使用它。 | 属于正式音路，不能按旧核心后备删除。AAC／SDK Opus 对象创建、配置和关闭仍由平台执行，喂帧、取帧和 PCM 缓冲由 Rust 管理。 |
| 麦克风原生采集链 | Rust 自建 UDP socket，持有分帧、echo lease、统计与编码发送；Speex C 直接处理原生 PCM。 | 按 2026-11-15 用户要求删除 Java socket／SDK Opus 编码后备；原生初始化失败明确报错并释放录音器。 |
| AEC、厂商麦克风、HUD SDK 回退 | 静态链接的 Speex C／平台 AEC、厂商授权及显示接口按能力选择。 | 属于车机适配，不是 Rust 迁移残留；保留现有车辆校准。 |

已有实车日志确认 v150 接收统计 `impl=rust`、PCM `native=true`、Siri sender `native encoder=libopus`；这些与生产入口共同确认 Rust 主路径已运行。已确认 OK 的功能不再追加验收（见[当前状态](RUST_CORE_REMAINING.zh-CN.md)）；是否取消上述平台分支属于兼容行为变更，不由正常路径日志自动决定。

| 归属 | 内容 |
| --- | --- |
| 平台适配（Kotlin） | 平台连接建立与 Socket／USB／VPN 资源交接、能力回退分支的 I/O、SDK／watchdog 调度、取消执行、设置和持久化、证书／硬件密钥、格式参数、Surface／fanout／停放与硬件 codec 可用性探测；音频焦点、BUS／旧式流类型、AAC／AudioTrack 平台调用与回调顺序；仪表／HUD 输出、车辆 SDK provider／订阅及诊断报告。协议、配对、协商、代际、重试、codec 选型和输出调度决策由 Rust 返回动作。 |
| 数据面（Rust） | 媒体套接字收发、ChaCha20-Poly1305 开封 / 封装、帧重组与 AVCC→Annex B、关键帧识别；解码器的创建、配置、喂帧、出帧、节拍（NDK `AMediaCodec` 异步模式）；Opus 解码与编码、PCM 处理（字节序、淡入、导航衰减、有声检测、通话高通滤波）、音频输出（AAudio）；RTP 打包；有线 NCM 与 tun 之间的转发。Speex 回声消除由同库静态链接的 C 实现执行，Rust 持有采集缓冲、时钟、分帧与统计。 |

Rust 已持有 codec 选型／probe／重试和输出门限／路由策略；Kotlin 执行平台动作并保留焦点、SDK能力检测与设备校准。两点说明：

- **视频**：解码由高通硬件完成，Java 与 NDK 走同一条 OMX/Codec2 路径，迁移省下的是轮询与线程交接。Java `MediaCodec` 以 `dequeueOutputBuffer` 超时轮询，台架上它的 `MediaCodec_loop` 线程单独占一个核的约 16%；API 28 起 NDK 提供 `AMediaCodec_setAsyncNotifyCallback`。Rust 返回选型、回退与节拍决策并执行 NDK 解码循环；Kotlin 执行控制和 Surface 动作。Java 轮询循环已删除，上述轮询开销是迁移前的历史测量。
- **音频输出**：按 usage 路由的音乐与导航流尝试 AAudio，打开失败时回退到 `AudioTrack`。通话、Siri 和指定旧式流类型的流保留 `AudioTrack`。AAudio 路径用 Rust PCM 增益处理焦点衰减，用重采样处理原先由 `AudioTrack.setPlaybackRate` 执行的时钟微调。AAC 输入由 Rust 组装并按既有等待预算提交，解码仍由系统 Google AAC 完成（实车上高通 AAC 解码器创建失败，见平台笔记）。

## 8. 新代码放在哪

媒体状态按寿命收敛在 core 的五个 Rust namespace 内，协议规则与结果提交比包引用数量更能决定边界。
以下是后续收敛目标，不表示尚在 Kotlin 的内容已完成迁移：

| 寿命 | Rust 规则／状态的归属目标 | Kotlin 平台职责 |
| --- | --- | --- |
| Controller | `session::controller`：用户已接受的仪表选择、跨 session 恢复意图 | Controller、Executor、UI 回调与对象引用 |
| 单个 AirPlay session | `session::airplay`：协商、stream 代际、内容发送计划及结果提交；命令布局复用 `protocols::airplay` | socket、cipher facade、写锁和平台对象身份 |
| 共享媒体引擎 | 在媒体 owner 内持有跨 session 输出归属、候选替换及退休决策 | 流对象表、资源锁、实际关闭及清理完成事实 |
| 单条媒体流 | 现有媒体 owner：队列、时钟、背压、编解码与路由 | Surface、AudioTrack、MediaCodec 和实际调用结果 |

第一步只修现有 `CarPlayMediaEngine` 的 session 隔离：feedback 按请求 session 的身份选普通音频元数据；
关闭只移除该 session 的 metadata、待启动麦克风与抓包对象，并在移出表后关闭抓包。共享麦克风 ID
仍被其他 session 注册时，旧 session 关闭不能停止它。现有 buffered 退休屏障、锁及输出释放顺序保留，
这一步不迁移 owner，也不宣称解决了所有共享输出替换问题。

缓冲音频 SETUP 的 shk／AAC／ct／spf 解释及 type／dataPort／audioBufferSize 回复布局已收归
`protocols::airplay::setup`，NativeAirPlayProtocol 一次转为具名计划。控制请求的 method、rate、rtpTime、
flushUntilTS 解释归现有 `media::audio::buffered`，继续复用锚点、队列与回复 owner。保留 Java Number
方法及原读取顺序、缺省／拒绝行为，Kotlin 传完整 Long 与 presence，buffered JNI 执行 U32 转换；
缺失不与负时间戳混用，只有合法 SETRATE 才读取 NTP。
Kotlin 继续查找流、读取 peer、创建和绑定端口、执行控制及清理动作，资源锁与退休屏障不变。

仪表内容的两层状态分别收归 `session::controller::dashboard` 和 `session::airplay::cluster_content`：
前者保存 Controller 已接受的跨 session 选择、暂停／可见性及路由计数，后者保存单 session 的请求、
实际交付、显示状态和发送／提交规则。命令编码与 stream 代际继续复用现有 owner。UTF-16 URL 保真，
暂停选择与已交付内容有别，showUI／关键帧的实际结果分别提交；部分或迟到发送可使显示状态未知，
失败的新选择不覆盖 Controller 已接受选择。Kotlin 保留写锁、调度与实际发送，opaque 内容快照与
平台路由 identity 一次发布，路由读取不等待网络写锁；teardown 的各清除入口不额外推进协商代际。

buffered 共享输出协调状态具有引擎寿命，归现有媒体 owner，与单条 BufferedAudio 的队列／时钟分开。
Rust 决定 idle／installing／retirement-only 阶段、候选取消、退休资格和安装／屏障转移；Kotlin 保留实际
owner、transition、stream 引用及原 ownership lock，以 === 报告身份事实，并在锁外执行 close／start。
退休资格放在引擎实例的 WeakHashMap 中，value 为 Rust opaque 值，继续保持弱引用寿命，不新增全局 ID
或不断累积的退休集合。close 正常返回与 outputCleanupComplete 是不同事实：取消候选不提前释放屏障，
只有匹配 transition 能提交或清屏障。异 session begin 已退休旧资格时，后续取消不恢复；普通 TEARDOWN
不退休该 session。普通音频与 cluster 的资源身份和输出规则独立，不并入此 buffered 协调器。

非 buffered 的共享输出归属已收归新的 `media::output_lease`：每个被接受的音频／麦克风／屏幕输出以（引擎 epoch、kind、stream type、audioType）加持有会话登记租约，只有某输出身份最后一次释放才允许停止该输出。Kotlin 在注册点 acquire、在 TEARDOWN／会话关闭／对端 EOF／替换点 release，并据返回的“最后释放”事实决定是否停止 sink 输出；它保留实际 Closeable、AudioMeta、抓包对象、CAS 结果与资源 identity。旧 TEARDOWN／close／EOF 不能清理仍有替代注册的输出；最后一个 owner 的释放与空 owner 重复 unduck 保留，无关的旧 unduck 不能清除当前 prompt。`media::audio::scheduler` 仍决定 duck 通知。该租约只覆盖流交付归属：audio route 的 disconnect 回退仍服务同流恢复，麦克风 sender／config 替换仍是另一边界。

失败恢复由三层共同执行：握手 attempt／wireless run 的预算和状态仍归 Rust 原有 owner；
`session::connection_recovery` 统一全栈恢复动作、宿主两套重试计数、重置规则及退避；Kotlin 宿主保留
session 引用身份、Handler／Runnable、菜单暂停、代际检查和实际 controller／sink 拆除，不保留镜像计数。
预算与宿主同寿命，controller／run 重建不会创建新预算。启动失败仍最多自动重试五次，延迟为
2／4／8／16／30 秒；整栈重试没有次数上限，普通退避封顶 30 秒，已标记的 iAP tunnel 错误仍固定等待 15 秒。
整栈计数包含启动失败和 tunnel 重试；两套计数在调度时消耗，失效或取消不退还。没有 session active 重置时，
启动失败 → tunnel 失败 → 普通失败的延迟依次是 2 秒 → 15 秒 → 8 秒。网络变化重建 run 不消耗宿主启动预算。

| 宿主事件 | 启动预算 | 整栈退避计数 |
| --- | --- | --- |
| session active | 保留 | 清零 |
| 首帧后同一 session 仍有效满 60 秒 | 清零 | 保留 |
| 手动重试按钮 | 清零，清除首帧观察 | 清零 |
| 保存设置并重连 | 清零，清除首帧观察 | 保留 |
| 断开／重建 | 清除首帧观察，保留计数 | 保留 |

60 秒规则不检测持续帧率。同一 session 的后续帧不刷新起点，旧 session 或旧代际的定时回调不能重置新会话预算。
蓝牙关闭和 tunnel 故障通过 `TransportFailureKind` 穿过异常、状态及 listener 边界，日志文字不选择恢复策略。
无线蓝牙关闭保持现有 Rust 分类：要求用户操作后手动重试，不把测试里默认允许重试的合成状态当作生产行为。

`connection_recovery` 还持有宿主观察到的控制连接进展与后续丢失状态。排队时捕获 opaque 快照，
定时回调仅在观察到更新的 `RunningControl`／`RunningWireless` 且之后未再次丢失时跳过重建。
`session active` 不等同于该恢复事件；此状态与预算独立，保留 JVM Int wrapping 语义，与宿主同寿命。
Kotlin 在原位置报告事件：reporter 的状态更新先于菜单／后台处理，直接重连入口先记录丢失再检查已有 pending。
Handler／Runnable、owner 与 session 引用、代际门禁以及先清 pending 再检查代际的现有顺序仍留在 Kotlin。
后台握手的保留标记及转移也归 `connection_recovery`，与宿主同寿命，不等同于 Activity 前后台状态。
原导航条件和控制器能力查询的短路仍在 Kotlin；这些入口触发 Rust 的保留、清除或失败消费转移。
离开未连接的会话时，已发出 StartSession 且不是主动进入无线恢复页的握手可以保留；不取消连接的设置导航不新设或清除标记。
保留分支不增加 owner／shutdown 门禁；取消分支仍由 Kotlin 按原条件执行停止，取消动作本身不清标记。
当前代 Failed 先消费标记，再由 Kotlin 在仍是 owner 且未 shutdown 时实际停止，并直接返回；不执行停止也不进入菜单或普通重试。
`onStart` 和通过原代际检查的 session-active 清标记，`onStop` 不改标记；其他错误通道不隐式视为 Failed。
owner、controller、sink、监听器和 Handler、实际停止／接管继续在 Kotlin；新宿主接管资源时不继承旧宿主的标记或预算。

宿主的停止重试、启动失败同代去重、USB 配对停止代际也由 `connection_recovery` 持有，三者保持独立语义。
停止重试会拦截后续重试及相关 listener，但不等于屏蔽所有 status；USB 停止代际则在 reporter 入口、任何
副作用之前屏蔽该代的全部 status。启动失败去重只在原有 startup 分支记录，先于 `reconnectAfterLoss`
内的 owner／握手重置／停止等门禁，不以真正排入重试为条件；菜单内暂存不记录，退出重报才走该分支。
初始 startup 代际仍是 `-1`，USB 标记的空值与任意 Int 代际有别。
重试按钮和设置重连仅解除停止；USB 回退额外清除 USB 代际，均不清除 startup 去重。session-active
不会解除停止，controller 更换不重置这三种状态；新 Host 使用初始状态。Kotlin 保留当前代际来源、
UI 更新及回调／Handler 原顺序，只携带 opaque 值，不复制标记或解释编码。

USB 接管选择、宿主重枚举状态、相对 2／10 秒等待及回退动作也归 `connection_recovery`。
共享 `usbTakeover` 仍在 Kotlin 发布实际传输接管状态，不与 Host 寿命的重枚举值合并；设置读取、
设备枚举、Handler、菜单事务及实际重建／前置条件请求仍在 Kotlin。选择使用持久化事实，
其中无线配置存在只指手机地址非 null，不额外查询热点就绪。每次安排回退均重新起算，非总超时。
WaitingForReenumeration 设置重枚举并安排 10 秒；RunningControl 清除并取消；Failed 清除并安排 2 秒；
其他 status 不隐式执行这些转移。attach 取消回调但不清重枚举，热入口即便拒绝接管也先取消回调。
热接管先计算原传输方式、发布接管，再取消菜单；取消后的 controller 必须实时读取。
回退先通过原生命周期条件才枚举，任意 Apple USB 设备仍在场即保留接管且不自动重排；确认离线后先清
接管／重枚举，再读取保存的无线偏好、清恢复状态。菜单打开只记待恢复而不覆盖草稿；非菜单才应用
保存偏好，关闭无线则停止，有线退回无线时按原条件重建并请求前置条件。不增加 owner／代际门禁，
不重置两套重试计数或 startup 去重。

菜单的失败保留与退出恢复动作由 `connection_recovery` 的纯函数决定，不另建原生菜单状态。
Kotlin 唯一持有完整暂存失败与恢复待办标记，并负责菜单可见性、设置校验／保存／回滚、Dialog 导航和 Handler。
失败保留以 `requiresUserAction` 为依据：未锁定时后来失败覆盖前者，首个要求用户操作的失败锁定对象；
是否停止重试单独依据新到来的失败。纯 `STARTUP_STOP` 不锁定，Wi-Fi reset 则可以同时带锁定标记。

退出菜单仍先取出并清空暂存；保存重连清启动预算与 stopped，保留整栈计数。随后按以下顺序选择动作，命中即止：

| 条件 | 恢复动作 |
| --- | --- |
| 取消退出，保留失败含 startupFailure 或要求用户操作 | 交回现有失败处理入口 |
| Wi-Fi reset，且取消退出或保存后仍使用无线 | 交回现有失败处理入口 |
| 正在拆除旧连接 | 保留现有拆除等待分支 |
| 保存重连或有恢复待办，且 controller 存在 | 直接重建 |
| 其余情况 | maybeStartCarPlay |

重报仍受同代 startup 去重及原有门禁约束；没有调度成功时不继续尝试直接重建。直接重建不额外消耗预算。
菜单打开不取消定时器：菜单内到期转恢复待办，提前关闭保留原期限。校验失败不关闭菜单或清空待办。

蓝牙平台恢复由 `CarBluetoothProfileGuard` 持有 session／revision、SDK 代理和持久化 journal，
不与连接重试预算合并。修改媒体策略前，原始策略与连接状态必须成功写盘；恢复未确认时保留 journal，
供下次启动继续恢复。`phase=settled` 只表示本次恢复任务返回，仍须结合 `journalPending` 判断是否完成；
它不证明手机已重新连接（诊断明确记录 `connectionCompletion=not-awaited`）。最终诊断继续同步持久化，
供 Activity 日志关闭后的报告读取。Robolectric 测试必须在清空偏好、关闭日志和重置 sandbox 前，
有界等待 guard worker 完成，并推进主线程上的 SDK 回调；仅调用异步 `restore()` 不代表清理完成。

- 按包、按帧执行的核心逻辑放进 `carplay-core`，OS I/O 留在 `carplay-android`，在 Kotlin 侧只暴露句柄与配置；不要在接收或渲染循环里新建 `ByteArray`。
- 核心选型、回退、路由和恢复决策放在对应 Rust owner；平台焦点请求、SDK 调用和设置存储保留 Kotlin 适配层。改动时同步其调用方与测试，不新增第二份核心状态。
- 新的 JNI 入口放在 `native/android/src/platform/` 下对应 owner 的领域模块，调用 `carplay_core` 的具名契约，按[可移植性不变量](architecture/rust-core.md#rust-核心可移植性不变量)收敛；共享 JVM／NDK 设施仍留在该 `platform`。每个入口检查参数边界后才触碰内存；Rust 侧不 `panic` 跨越 FFI（发布配置为 abort），错误以返回码或既有异常契约交给 Kotlin。
- 新的车机接口或属性先登记到平台笔记，再使用。
