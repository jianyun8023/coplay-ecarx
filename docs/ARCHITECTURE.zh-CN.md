# CoPlay 技术架构

CoPlay 在 Android 车机上接收 iPhone 的 CarPlay 会话。Kotlin 宿主管理界面和车机资源，Rust 核心决定协议、会话和媒体状态如何变化。Android 原生适配层负责 JNI、NDK 与系统 I/O。

## 架构分册

| 要回答的问题 | 入口 |
| --- | --- |
| 一次连接如何建立、断开或恢复？ | [会话流程](#3-一次会话的组成) · [资源交接与重试](architecture/session-lifecycle.md) |
| 某条协议、媒体流或车辆信号由谁处理？ | [各路径实现](architecture/ownership.md) |
| 核心可以依赖什么？如何修改 JNI？ | [Rust 核心与平台约束](architecture/rust-core.md) · [架构检查规则](architecture/rules.md) |
| 为什么这样设计？迁移效果如何？ | [决策记录](DECISIONS.zh-CN.md) · [LIVI 参考与复用](architecture/livi.md) · [迁移历史](architecture/history.md) |
| 哪些场景经过实车验证？ | [验收矩阵](RUST_CORE_REMAINING.zh-CN.md) · [平台笔记](ECARX_753_PLATFORM_NOTES.zh-CN.md#7-验证矩阵) |

## 1. 目标平台

生产目标是领克 01 的 ECARX 753 车机（高通 820A、Android 9／API 28），使用车机平台签名，默认交付 `arm64-v8a`。其他 ABI 和调试环境见[构建指南](BUILD.md)。应用运行、权限设置和故障恢复遵循[无 ADB 约定](ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md)。

## 2. 模块

[Gradle](../settings.gradle.kts) 管理两个 Android 模块，[Cargo](../native/Cargo.toml) 管理三个 Rust 包。下图箭头表示调用或依赖方向。Android 应用通过 JNI 加载 `libcarplay_media.so`，核心与识别库静态链接在其中。

```text
:app → :shared → JNI → carplay-android → carplay-core → nav-vision
```

| 模块 | 职责 | 从哪里读起 |
| --- | --- | --- |
| [`:app`](../app/) | 首页、设置、投屏窗口、前后台交接、应用签名与打包 | [AppServices](../app/src/main/kotlin/run/jianyun/coplay/app/AppServices.kt) 选择端口实现，[SessionController](../app/src/main/kotlin/run/jianyun/coplay/SessionController.kt) 处理连接入口 |
| [`:shared`](../shared/) | 连接和媒体资源、Android SDK、车辆接口与 JNI 绑定 | [CarPlayController](../shared/src/main/kotlin/run/jianyun/coplay/orchestration/CarPlayController.kt) 组织会话，[AndroidMediaSink](../shared/src/main/kotlin/run/jianyun/coplay/media/AndroidMediaSink.kt) 接收媒体输出 |
| [`carplay-android`](../native/android/src/platform/) | JVM 对象与原生句柄转换、编解码器、系统调用和线程 | [平台入口](../native/android/src/lib.rs) |
| [`carplay-core`](../native/core/src/) | 协议编解码、会话状态、队列和时钟、车辆转换与传输策略 | [核心入口](../native/core/src/lib.rs) |
| [`nav-vision`](../native/nav-vision/README.md) | 从单帧像素识别高德车道条与路口图 | [识别接口](../native/nav-vision/src/lib.rs) |

应用内部由 `app/AppServices` 选择 `adapter` 的实现。适配器依赖 `port` 契约及 `:shared` 提供的 Android 能力。首页和设置宿主向页面提供所需的值、回调和端口。Gradle 门禁检查解析后的编译及运行时依赖图。 [Hermes 架构入口](../tools/hermes/README.md)

### 当前 Rust 核心与平台边界

以换挡为例，[车速数据源](../shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxVehicleSpeedSource.kt) 订阅厂商速度和挡位信号，向核心报告读数与状态。[车辆模块](../native/core/src/vehicle/) 负责转换和编码。首页的[车辆卡片数据源](../app/src/main/kotlin/run/jianyun/coplay/ui/home/HomeVehicleTelemetry.kt)按页面可见性订阅，投屏期间的车速上报则跟随会话。两者使用同一车辆信号，各自管理订阅和释放。

## 3. 一次会话的组成

1. **建立链路。** 无线连接经蓝牙 RFCOMM 和 iAP2 引导 iPhone 加入车机热点，或使用双方已接入的局域网。有线连接由 [NcmUsbBridge](../shared/src/main/kotlin/run/jianyun/coplay/transport/NcmUsbBridge.kt) 认领 USB 接口，Rust 在 NCM 端点与 [CarPlayVpnService](../shared/src/main/kotlin/run/jianyun/coplay/network/CarPlayVpnService.kt) 建立的 tun 接口之间转发数据。
2. **建立控制会话。** [AirPlaySession](../shared/src/main/kotlin/run/jianyun/coplay/airplay/AirPlaySession.kt) 协调 RTSP、Pair-Setup／Pair-Verify、MFi SAP 与控制通道加密（`ControlCipher`）。Rust 解析请求、决定响应与状态转移，平台执行密钥存取、收发和回调。
3. **建立媒体流。** `SETUP` 协商流类型和端口。[CarPlayMediaEngine](../shared/src/main/kotlin/run/jianyun/coplay/airplay/CarPlayMediaEngine.kt) 将流登记到对应会话，运行时按下表交给接收端或发送端。
4. **切换宿主或结束会话。** [CarPlayBackgroundSession](../app/src/main/kotlin/run/jianyun/coplay/CarPlayBackgroundSession.kt) 保存可移交的控制器和媒体输出。退回车机桌面时连接可以继续。发生替换、断开或重试时，按[会话生命周期](architecture/session-lifecycle.md)判断谁能停止输出、哪些计数需要重置。

| 流 | 传输 | 内容 | 接收端 → 消费者 |
| --- | --- | --- | --- |
| 110 主屏 / 111 第二屏（仪表） | TCP | 128 字节头 + ChaCha20-Poly1305 封装的 H.264/HEVC 帧，或明文 avcC/hvcC 配置 | `ScreenStream` → `AndroidMediaSink` → `VideoDecoder` |
| 100/101/102 音频 | UDP RTP | 媒体、导航、通话、Siri；AAC-LC、Opus 或 LPCM，每包 ChaCha20-Poly1305 | `AudioStream` → `AudioRenderer` |
| 103 缓冲音乐 | TCP | 长度前缀的加密 RTP，提前最多约两分钟 | `BufferedAudioStream` → `AudioRenderer` |
| 麦克风 | UDP RTP | Opus 编码、ChaCha20-Poly1305 加密上行 | `MicrophoneUplink` |
| 130 数据流 | TCP | iAP2 隧道等 | `IapTunnel` |

## 4. 当前控制面与数据面

| 场景 | 状态与决策 | 平台执行 |
| --- | --- | --- |
| 连接恢复 | [会话核心](../native/core/src/session/) 区分握手尝试、单次无线运行和宿主重试预算 | Kotlin 保存对象引用和定时回调，检查会话代际后执行拆除或重建 |
| 视频 | 核心决定配置、关键帧、背压与节拍 | Rust 原生接收端向解码队列交付帧，NDK 执行解码，Kotlin 管理 Surface 和镜像目标 |
| 音频 | 核心管理队列、时钟、增益、焦点意图和输出租约 | 平台申请焦点并执行录放音。AAudio、AudioTrack 与麦克风处理路径见[媒体实现](architecture/ownership.md#媒体收发与输出) |
| 仪表与 HUD | 核心分别跟踪导航提示、仪表内容和显示状态。车道与路口图由车辆模块跨帧确认 | [LaneVisionCapture](../app/src/main/kotlin/run/jianyun/coplay/LaneVisionCapture.kt) 提供采样帧，[EcarxClusterSession](../app/src/main/kotlin/run/jianyun/coplay/EcarxClusterSession.kt) 管理仪表窗口，车机适配层调用厂商接口 |
| 日夜切换 | [CarPlayNightSync](../app/src/main/kotlin/run/jianyun/coplay/CarPlayNightSync.kt) 在投屏界面可见或会话存活时跟随日夜信号 | 后台会话保留跟随器，界面订阅外观结果。详见[日夜模式](features/display-video.md#61-carplay-日夜模式) |

<a id="8-新代码放在哪"></a>

## 5. 新代码放在哪

- 先判断状态属于宿主、控制器、单次会话、媒体引擎还是单条流。改动前核对[职责分册](architecture/ownership.md)与[模块指南](../AGENTS.md#任务指南)，避免在平台侧重复维护核心状态。
- 协议、调度和恢复策略放在对应的核心模块。无状态像素识别放在 `nav-vision`。热路径沿用池化缓冲和句柄，避免逐帧分配 `ByteArray`。
- 新 JNI 入口放在 `native/android/src/platform/` 对应领域。先校验参数边界再访问内存。禁止 `panic` 跨越 FFI，按既有返回码或异常契约报告错误。详见[可移植性不变量](architecture/rust-core.md#rust-核心可移植性不变量)。
- 新厂商接口、属性或广播先登记到[平台笔记](ECARX_753_PLATFORM_NOTES.zh-CN.md)。按[仓库检查约定](../AGENTS.md#检查)选择验证范围。

### Kotlin 宿主后续治理

涉及定位设置、仪表交接、挡位订阅或页面路由时，先查看[现有行为与治理方向](architecture/ownership.md#kotlin-宿主后续治理)。
