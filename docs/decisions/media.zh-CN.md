# 媒体与车辆决策

[返回决策索引](../DECISIONS.zh-CN.md) · [媒体指南](../agent-guides/MEDIA.md) · [车辆指南](../agent-guides/VEHICLE.md)

## 音频时钟、缓冲与 DSP

### 抖动缓冲按通道分级，起播水位必须低于设备实际授予的容量

- 决策：`MediaAudioBuffer.plan` 只给 media 通道大缓冲（默认 300 ms），calls、Siri 和导航提示保留小的低延迟缓冲；无线与有线 USB 各有一套预设。`startBytesFor` 用设备实际授予的容量与写块大小把起播字节数钳下来。
- 原因：无线 CarPlay 的音频和视频共用一条 Wi-Fi 链路，数百毫秒的射频空隙是常态，音乐需要能撑过空隙的缓冲，而通话与提示音需要低延迟。有线 USB 没有射频空隙，所以额外提供短预设让音乐更快起播和暂停，但设备最小 AudioTrack 容量仍可能让真实缓冲比短预设更长。起播水位若不低于真实容量，`play()` 永远不会执行：track 暂停且写满时写入会阻塞。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/MediaAudioBuffer.kt`、`shared/src/testCore/kotlin/run/jianyun/coplay/media/reference/KotlinMediaAudioBuffer.kt`
- 关联：[媒体指南](../agent-guides/MEDIA.md)

### 音乐时钟用 PI 控制器微调播放速率，并跨流沿用学到的手机会

- 决策：`MediaClockTrim` 在每次写完之后采样队列水位，用“上次采样以来的排空”求均值，驱动 PI 控制器每秒最多修正一次播放速率，上限 1.5%（26 音分）；学到的手机会作为本进程下一条音乐流的初值。
- 原因：#610 的 Humax BHCN-T3103C 以 0.76% 偏快播放，300 ms 起播缓冲约每 70 s 被抽干一次，音乐停顿后重新填充。漂移是车机的硬件常数，所以下一流可以直接从学到的 trim 开始。采样只在写之后才有，而 Wi-Fi 下的写是约 0.4 s 一次的突发，写后瞬间的水位就是峰值——不按排空积分取平均，300 ms 目标会被读成过满、控制器反而让播放偏快（#807）；写遇到 track 已满而阻塞时还有音频在到达，要按到达时间计入，否则 track 读起来最多偏低 300 ms，trim 会游走数分钟（#1074）。解码器积压不是车机时钟走偏的证据，不能拿来教下一流一个人工校正。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/MediaClockTrim.kt`、`shared/src/testCore/kotlin/run/jianyun/coplay/media/KotlinMediaClockTrim.kt`

### Buffered music 的填充要限速，不能按 TCP 允许的速度读完

- 决策：缓冲队列低于 15 s 下限时全速填充，超过后把接收速率限制在约 4 倍实时；缓冲以 8 MiB 与两分钟双重上限约束，满时用 TCP 背压；播放锚点固定在首帧后约 400 ms，交付给渲染器保持在听觉位置前约 1 s。
- 原因：支持 buffered 的应用（Apple Music）会在几秒内发来一两分钟音乐，照 TCP 允许的速度读完就是数兆比特的突发，会饿死共用链路的实时音频和视频。起播锚点是固定的，所以限速填充不会推迟音乐；队列被播放或 flush 抽回下限以下时又会恢复全速填充，空隙后的补数据不会被拖慢。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/airplay/BufferedAudioStream.kt`、`shared/src/testCore/kotlin/run/jianyun/coplay/airplay/KotlinBufferedAudioStream.kt`
- 关联：[缓冲音频](../BUFFERED_AUDIO.md)

### 上行麦克风的包长由链路 MTU 决定，RTP 时钟跟随协商格式

- 决策：iPhone 未指定 framesPerPacket 时，取 20、10、5 ms 中最长且密封包能装进单条 1500 字节链路 MTU（扣 40 字节 IPv6 与 8 字节 UDP 头）的那个，因此 48 kHz 单声道发 10 ms；Opus 的 RTP 时钟按 audioFormat 位取 48/24/16 kHz，而采集与编码始终跑在 48 kHz。
- 原因：20 ms 的 48 kHz 单声道是 1956 字节包，会出成 IP 分片。#1094 报告里 USB 下 48 kHz 录音全部静音，而同批 24 kHz Siri 包（996 字节）正常，无线本身又发小 Opus 包（#718、#1017）。实测 Siri 包（0x20000000）每 20 ms 前进 480、通话（0x40000000）前进 960，所以时钟必须跟随协商格式的速率，不能统一按 48 kHz 计；报告里的 “Audio: rtp clock” 行是给每条流测 iPhone 自己的时钟用的。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/airplay/MicrophonePacketizer.kt`、`shared/src/testCore/kotlin/run/jianyun/coplay/airplay/KotlinMicrophonePacketizer.kt`
- 关联：[协议向量](../PROTOCOL_VECTORS.zh-CN.md)

### 独立 Opus 编码入口使用固定大小的栈缓冲

- 决策：独立 JNI 编码入口先校验 20 ms PCM16LE 输入和输出容量，再使用固定大小的字节和采样数组完成转换与编码。
- 原因：单声道 48 kHz 输入固定为 960 个采样，无需为 JNI 读入和字节序转换分配堆缓冲。应用使用此入口探测编码能力，实时上行由 `Uplink` 复用自己的 PCM 和 RTP 缓冲。
- 适用：`native/android/src/platform/media/uplink.rs`、`native/core/src/media/audio/uplink.rs`

### 音频整形一律在 PCM 侧做，绝不改车机系统音量

- 决策：导航提示的衰减按 native PCM 处理时的 dB 缩放实现，不用 `AudioTrack.setVolume`；提示混在音乐流上时，用 `Settings.Global` 里 CarAudioService 的音量组差值缩放；通话音频播放前过四阶 Butterworth 高通，削掉车机把通话当音乐播时加的低频。
- 原因：#719 的车机上 track 接受了每一次 `setVolume`，但 14 号流上的导航声始终一样响；这些调整只应改这条渲染的相对增益，绝不能动车机的系统流音量。ECARX dcy11 上组 0 是 media、组 1 是 navigation，步进 150 millibel（-4800…+1050，0…39，`dumpsys car_service` 2026-11-07 实测），提示混进音乐天然按音乐的音量播，不缩放就让车机的导航音量设置失效，而 PCM 只能降不能升。部分车机把第三方通话按音乐播、带上音乐 EQ 的低频提升，人声轰鸣；语音在 200 Hz 以下信息很少（电话本身止于 300 Hz），高通还让回灌给麦克风的能量更少。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/AudioRenderer.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/CarNavigationVolume.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/NavigationAudioGain.kt`、`native/core/src/media/audio/pcm.rs`

## 音频路由、焦点与回声消除

### 通话的三种平台路由事实决定它最终落在哪个设备

- 决策：通话 track 一旦被路由到听筒，就按“通话走扬声器”的方式搬到扬声器，每次通话一次；车机蓝牙收音机关掉（没有 SCO）时，CarPlay 的 telephony 流改走媒体扬声器；Android 12+ 用 communication device 选择，更早版本用 speakerphone 标志。
- 原因：#782 的 Podofo SM4250（手机芯片车机）把整个通话连同通话期间的导航提示都路由到听筒（routeType=1），车里没人听得见；真正的车机把通话路由到扬声器（routeType=2），不会走到这里。手机或平板当车机用时同理：通讯模式在听筒上播、用手持麦克风录，#701 只有贴近屏幕才听得见。没有 SCO 时若仍按 phone usage 播放，通话就是无声的。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/CallSpeaker.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/AndroidMediaSink.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/AudioRenderer.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/AudioChannelMapping.kt`
- 关联：[平台笔记](../ECARX_753_PLATFORM_NOTES.zh-CN.md)

### 录音源的选择与录音器的失败恢复

- 决策：CoPlay 持有车机电话音频态时，通话用 `VOICE_RECOGNITION`，Geely/Lynk 车机例外；首读报 `ERROR_INVALID_OPERATION` 时重启几次（`ERROR_DEAD_OBJECT` 除外），读到 0 字节时重启并在空读之间等待而不是空转。
- 原因：处于车机电话音频态时每个源都开了车机的通话处理，但 `VOICE_COMMUNICATION` 会截波（Han 上约五分之一的样本），普通麦克风源则被静音；`VOICE_RECOGNITION`（原厂 CarPlay 服务最终也落到它）电平正常、不截波，车机仍抑制远端回声。Geely/Lynk 只对 voice-communication 源打开麦克风、在 `VOICE_RECOGNITION` 上录到静音，所以保留旧选择；有些车机构造 `VOICE_RECOGNITION` 会抛异常，那里继续用 `VOICE_COMMUNICATION`。车机进入通话模式后的首次读取可能失败，以前整个通话的采集就此结束（#647）；Leapmotor T03（Android 7.1）的录音器会连续数分钟返回 0 字节，Siri 与通话都受影响（#566）。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/MicrophoneUplink.kt`

### 820A 必须在 AudioRecord 之前申请厂家参数并选 HAL 通讯模式

- 决策：创建 `AudioRecord` 之前先选 HAL 通讯模式并写入 820A（HiCar）的 vendor audio 参数，采集结束后撤回；会话结束时用 `MODE_NORMAL` 撤销我们自己的请求，不保留别的进程留下的旧 mode。成功按“写入不抛异常”判定，不按参数回读。
- 原因：820A 通过 vendor 参数路由麦克风，而车机的原厂语音助手或导航可能已经占着麦克风资源，两者都必须在 `AudioRecord` 存在之前申请。这些值就是参考 app 在这台车机上写过的原字符串；本车机的参数回读始终为空，所以 `getParameters` 判断不出成功，只能看写入有没有抛异常。`MODE_NORMAL` 是撤回我们自己的请求，否则会把上一个进程的旧 mode 保留下来（#987）。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/AndroidMediaSink.kt`
- 关联：[平台笔记](../ECARX_753_PLATFORM_NOTES.zh-CN.md)、[平台权限](../ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md)

### 两个回声抵消器不能叠加，降噪要排在抵消之后

- 决策：软件 AEC（Speex）运行时保留平台 `AcousticEchoCanceler` 控制器但显式关闭它；噪声抑制改成在抵消之后做；车机自己处于电话音频态时不再建第二个抵消器。原生回声处理停止时（回声参考与录音采样率不一致，或 Speex 处理失败），原生代码在 `NativeUplinkSender.feed` 内回调 `restorePlatformEchoCancellation`：沿用同一个 `AudioRecord`，重新打开 NS 和保留的平台 AEC 控制器，打不开时才按该录音会话新建 AEC。
- 原因：`VOICE_COMMUNICATION` 可能默认打开 AEC，两个抵消器叠加会互相打架；噪声抑制放在抵消器之前会扭曲它本来要建模的回声，所以 Speex 在抵消之后去噪，同时保留控制器让回退时能重新打开。车机自己的电话处理已经在抵消回声，第二个抵消器只会与它相抗，而且平台效果只在关掉车机处理的条件下测过。广告出来但在 vendor ROM 上仍可能初始化失败，那时要继续录音而不是中断采集。回退回调持有 sender 监视器，不取 `MicrophoneUplink` 监视器：`release()` 持有后者并先关闭 sender，等正在执行的 `feed` 返回后才释放 effects 和 `AudioRecord`，所以录音仍在运行时，回调看到的录音器和 effects 都有效。回调若再取 `MicrophoneUplink` 监视器，加锁顺序与 `release()` 相反，会死锁。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/MicrophoneUplink.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/NativeUplinkSender.kt`、`native/android/src/platform/media/capture.rs`、`shared/src/main/kotlin/run/jianyun/coplay/media/AndroidMediaSink.kt`

### 回声参考用环形缓冲加连续读取，不让扬声器时钟的抖动进入滤波器

- 决策：每个下行输出发布自己的 far-end 环形缓冲（2 s），按“本块之后还有多少音频排在扬声器前”锚定扬声器时钟；麦克风读取连续沿用前一个窗口，估计值只用来纠偏：误差平均后对齐一次、缓慢漂移时单样本滑动、播放重启或偏差过大才全量重同步。
- 原因：播放头的更新粒度（常见 5–20 ms）让扬声器时钟估计本身就在抖动，自适应回声滤波无法在这样跳变的参考上收敛。麦克风必须匹配同一个流和同一个采样率；恢复出来的渲染器保留各自独立的 ring，失败 worker 的迟到写不能污染替换它的那个。同采样率的恢复不需要重开 `AudioRecord` 或它的平台效果，采样率不兼容时才走平台 AEC 回退。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/EchoReference.kt`、`shared/src/testCoreInternal/kotlin/run/jianyun/coplay/media/reference/KotlinEchoReference.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/AndroidMediaSink.kt`

### 媒体永久失焦：暂停、让出、等用户恢复

媒体焦点请求收到 `AUDIOFOCUS_LOSS` 时：
- CoPlay 撤销原媒体焦点请求，关闭当前媒体音轨，向 iPhone 发送 `PAUSE`。约 2 s 内没看到暂停，就再发一次；仍未确认则保持静音，不再发送。
- 让出车机当前源：ECARX 卡片显示暂停，Android MediaSession 停用。CoPlay 保持 MediaCenter 注册，仍留在源列表中。
- 在用户恢复之前，方控和车机媒体键都不再转给 iPhone。

用户恢复包括以下几种情况：
- 在 CarPlay 界面或 iPhone 上开始播放。暂停已确认之后出现的真实播放沿才算，需去抖约 1.2–2.4 s。
- 在 ECARX 源列表选择 CoPlay，或按卡片上的播放键。
- 按 CoPlay 首页卡片的播放键。
- ANDROID 模式下按方控的播放键。

恢复时先恢复输出，再重新占用当前源，最后发 `PLAY`；由 iPhone 侧触发的恢复不再发 `PLAY`。音乐暂停或播完时不设空闲超时，只有被其他媒体应用顶替时才让出。

"已被顶替"是进程级状态，会跨过 iPhone 断开和 restartCarPlay 保留。在这期间：
- scheduler 保持挂起，新建的 sink 也从挂起状态开始；
- 重连后的第一次发布不占用当前源，也不自动播放；
- iOS 自动续播会被暂停，暂停确认之后的真实播放沿才算恢复。

如果断开后再复位，到重新挂起之前有一段输出处于正常状态的窗口。iOS 自动续播的流如果落在这段窗口里，会按正常状态申请焦点，把顶替 CoPlay 的应用挤掉。退出应用会清除"已被顶替"。它不跨进程持久化，进程被杀后按未顶替处理。

没有被顶替时，iPhone 会话结束、被新会话替换、宿主换 controller 或 detach，都会复位挂起状态，焦点协调器不关闭，下一个会话从正常状态开始。

通话或 Siri 的焦点请求收到 `AUDIOFOCUS_LOSS` 时不做处理：通话和 Siri 输出保持原增益，媒体也不挂起。通话或 Siri 释放后，媒体按现有优先级重新申请焦点。这个 LOSS 抢走的是通话焦点，把它当作媒体失焦，会让音乐在通话结束后一直挂起。

保留媒体流，是为了让 iPhone 能在同一条流内暂停和重新播放。导航提示仍使用自己的焦点和恢复策略。MediaSession 自己持有焦点的配置（渲染器不管理焦点）不受以上规则约束。

### 导航提示焦点跟随“声音”，不跟随 iPhone 开着的流

- 决策：导航音频默认不取焦点（叠在音乐上不闪避它）；打开选项后，每个提示持有一个可 duck 的临时焦点请求，从 iPhone 的 `duckAudio` 到 `unduckAudio` 或提示真的安静下来。提示的“有声/静默”用 `NAVIGATION_AUDIBLE_PEAK = 64`（约 -54 dBFS）与 `NAVIGATION_SILENCE_NS = 600 ms` 判定。`duckAudio` 直接按协议消息驱动，Android 的焦点回调只作兜底；音乐流已经持有焦点时不再为提示重复请求，但完全没有任何焦点时仍然请求。
- 原因：只听焦点持有者声音的车机会把提示静音；AMap 设为“共存”时 iPhone 根本不发 `duckAudio`，那时只能靠提示确实有声这一事实来持有焦点（v129 实车 2026-11-07：56 个没有焦点的提示全部没被听见）。iPhone 在 2 s 的提示结束后仍可能把导航流开 32 s，所以焦点必须跟随声音，不能跟随打开的流。-54 dBFS 在抖动噪声之上、任何语音提示之下；600 ms 要覆盖 track 的播出延迟，否则提示的尾巴会在释放焦点时被切掉。820A 上 Android 的焦点回调有 2–3 s 延迟，提示常在媒体被 duck 之前就播完了，所以以协议消息为准。音乐已持焦点时再请求，ECARX 车机会重发功放音源、造成音乐卡顿（2026-11-07 实车）；但冷启动后功放没有音源，第一个提示会静默，所以无焦点时不跳过。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/NavigationPromptFocus.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/AudioRenderer.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/AndroidMediaSink.kt`、`shared/src/main/kotlin/run/jianyun/coplay/airplay/AirPlaySession.kt`
- 关联：[媒体指南](../agent-guides/MEDIA.md)

## 视频解码与渲染

### 按名字创建硬件解码器，并为异步释放与软件回退留出重试

- 决策：不走 `createDecoderByType`，而是按 MediaCodecList 顺序选出第一个非 alias 的硬件解码器再按名字创建；API 28 没有 `MediaCodecInfo.isSoftwareOnly`，软件解码器在那里只能按名字识别；创建失败按 100/200/400 ms 重试之后才退到软件解码。因硬件忙而落到软件解码的流，worker 会周期性探测硬件能否重建，每失败一次等待翻倍到上限，能在下一个关键帧重建时切回硬件。
- 原因：在 ECARX 753（API 28）上 Qualcomm 的 HEVC 解码器回了 `InsufficientResources`，`createDecoderByType` 就继续往下换、悄悄落到 `OMX.google.hevc.decoder`（实车日志 2026-11-09 22:09:38、2026-11-10 22:24:52）——只有按名字创建才不会让忙着的硬件解码器静默变成软件解码。Qualcomm 驱动异步释放已释放解码器的 session，紧接一次释放创建的解码器会被短暂拒绝，所以创建要带重试。软件解码只是硬件忙时的临时状态，不重试就永远停在软件解码上，而每次立刻重试又会不断在忙着的驱动上制造失败。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/VideoDecoderSelection.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/VideoDecoder.kt`
- 关联：[低延迟解码](../QUALCOMM_LOW_LATENCY.zh-CN.md)

### 高通低延迟参数被拒一次后，整个 sink 之后的解码器都不再带它

- 决策：识别到 `OMX.qcom.*` 或 `c2.qti.*` 时才提交 `vendor.qti-ext-dec-low-latency.enable=1`；配置或启动失败、运行中出现 `IllegalStateException` 都要撤掉私有参数重建；一旦某个解码器不得不放弃这个请求，这个 sink 之后建的解码器（包括 cluster 的）都从没有它开始。
- 原因：同一个 sink 里已经因为该参数被拒、失败或卡住过一次，再请求只会再卡一次。另 `vendor.qti-ext-dec-picture-order.enable` 会改变画序，不能当作低延迟的同义参数；没有“不会重排帧”的保证就不请求它。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/VideoDecoder.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/AndroidMediaSink.kt`
- 关联：[低延迟解码](../QUALCOMM_LOW_LATENCY.zh-CN.md)

### operating rate 只给主屏请求

- 决策：只给主屏向解码器请求 operating rate（帧率设置里的值），镜像和 cluster 流保持它们原来的格式。
- 原因：在 60 fps 的 Tang 上，带 operating rate 时 Qualcomm 解码器从入队到取出输出的中位时间低了 8.5–9 ms，而镜像和 cluster 流不需要这个改动带来的行为变化。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/VideoDecoder.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/AndroidMediaSink.kt`

### 喂输入时必须同时排空解码器输出

- 决策：`DecoderInputPump` 在等待输入的同时排空输出，视频与音频解码器共用这一条路径。
- 原因：输出缓冲全满会让输入永远拿不到缓冲，解码器就此停住，任何一侧单独等待都会把另一边锁死。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/VideoInputSupport.kt`

### Surface 的 detach 必须等到 codec 真的不再渲染它

- 决策：`SurfaceDetachRequest` 由解码器 worker 在“它的 codec 确实不再渲染这个 surface”（已经移到别的 surface 或已经释放）之后完成；worker 关停时在释放 codec 之后完成挂起的请求；等待期间每 50 ms 复查 worker 是否还活着。
- 原因：`SurfaceHolder` 的 destroy 回调在 detach 确认之前不能返回，否则这个 Surface 会被回收给别的 codec。worker 在超时后仍未确认时，就与任何会挂住的 native 调用一样，从这里已经做不了更多了。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/VideoSurfaceHandoff.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/AndroidMediaSink.kt`

### 镜像按流类型选择共享还是独占解码器

- 决策：主屏的每个镜像用独立解码器；其他流的镜像由该流唯一的解码器经一个 OpenGL fanout 画到多个 surface。fanout 线程上 `eglSwapInterval(display, 0)`。
- 原因：主屏自己的帧按时间戳定速、也不该付额外的 GPU 步骤；其他流这样镜像就不额外占一个硬件解码器。多个窗口共用这条 GL 线程，任何一方都不该等别人的 vsync。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/media/VideoFanout.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/AndroidMediaSink.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/VideoDecoder.kt`

### 新解码器有积压恢复的启动宽限期

- 决策：新解码器先有一段启动宽限期让它自己追上（这个时间点跨 reset 保留，只有换新解码器才移动）；只有队列溢出才立即重同步。
- 原因：新解码器创建期间到达的帧都在排队等它。恢复会丢掉引用链并等关键帧，而 iPhone 在隧道 StartSession 之前的过渡流上不回应关键帧请求（v129 实车 2026-11-07：首帧后 0.63 s 触发恢复，画面冻结 8.7 s）。
- 适用：`shared/src/testCore/kotlin/run/jianyun/coplay/media/KotlinVideoBacklogRecovery.kt`

## CarPlay / AirPlay 协议行为

### /info 必须完整声明，每个特性都要带上配套的 key

- 决策：/info 始终带 display、audio formats/latencies、CarPlay resource modes 与 HID 输入设备；有 `mainBuffered` 会话特性时带 `mainBufferedInfo`（空字典可接受）。音频 offer 按平台事实裁剪：`callAtCallRate` 时通话输出与麦克风 offer 都只给 8/16/24/32 kHz PCM（0x154），USB 下用 `speechWithout8And16Khz` 去掉 default/alert 的 8/16 kHz，是否提供 Opus 取决于内置编码器的实测结果。
- 原因：缺声明的 /info 会让 iPhone 中止会话；`mainBuffered` 特性下 iPhone 要求这个 key。测试车上通话是窄带 vocoder 流（8 kHz，`vocoderInfo`），不限制的话 CoPlay 会用 48 kHz Opus 播它，而原厂 CarPlay 接收端就是让 iPhone 选通话自己的速率；iPhone 对通话双向只选一个 audioFormat，所以麦克风必须同样限制，否则 48 kHz 的麦克风 offer 会让它继续选 48 kHz。USB 上 iPhone 会用 8 kHz PCM 发导航提示，这是默认流 offer 的最低速率（#148、#341）。平台 codec 列表不足以证明能编码 Opus，必须探测管线实际用的编码器，且探测不能打开麦克风或改 audio mode；PCM-only 无线协商不是通用回退。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/airplay/AirPlayInfoPlist.kt`、`shared/src/testCoreInternal/kotlin/run/jianyun/coplay/airplay/KotlinAirPlayInfoPlist.kt`、`shared/src/main/kotlin/run/jianyun/coplay/airplay/AirPlayConfig.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/OpusEncoderSupport.kt`
- 关联：[协议指南](../agent-guides/PROTOCOLS.md)

### 对端决定数值，所以 bplist 与 RTSP 解析必须有界

- 决策：bplist 解码限制深度 32、编码深度 128、读取次数 10 万、单载荷 4 MiB，并带按字节计的工作量预算，数组容量按声明的 count 与实际数据取小；RTSP 头 ≤ 16 KiB、body ≤ 1 MiB，超限抛错而不是继续缓冲。
- 原因：count、topObject 这些数值是对方选的，超过其长度的 count 不可能是真的；自引用的 plist 会在每一层按 count 分配那么多内存，所以数组容量必须与实际剩余数据取小。真实 CarPlay 消息只嵌套几层、只有几百个对象，最大载荷是读一次的 512 KB 图片；真请求头都在 1 KiB 内，最大合法 body 是 corner-mask PNG 加 plist 包装约 576 KiB。抛错而不是无限缓冲，对端就无法让调用方无界占内存。
- 适用：`shared/src/testCore/kotlin/run/jianyun/coplay/airplay/KotlinBplistCodec.kt`、`shared/src/testCore/kotlin/run/jianyun/coplay/airplay/KotlinRtspMessage.kt`

### 共享输出用 lease 记账，只有最后一个持有者能停它

- 决策：输出身份按 lease 记账（音轨与麦克风是两种 lease 类型），只有最后一个持有者释放时平台才允许停止；同一类型可以被两个会话同时持有（registry key 不同），但只有该类型“最新”的流可以投递；会话没有 TEARDOWN 就结束（无线重启）时也要按 stream id 释放它自己的 renderer；TEARDOWN 先 detach/close 各源再释放 lease，且只关 body 点名的类型。
- 原因：sink 的解码器、镜像和保存的配置都按类型共享，两个会话可以同时持同一类型，只有最新的流能投递——这是给已有 native route 永久退休补上的准入检查。一个会话 re-SETUP 若停掉共享输出，会把另一个还活着的会话的输出一起停掉；反过来不释放 renderer，它们会一直握着 codec、track 和焦点直到 sink 关闭。先 detach 再 release，最后的 flush 才落在还活着的 renderer 上。只有 body 不点名类型的 TEARDOWN 才是整会话。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/airplay/CarPlayMediaEngine.kt`、`shared/src/main/kotlin/run/jianyun/coplay/airplay/AirPlaySession.kt`、`shared/src/main/kotlin/run/jianyun/coplay/airplay/NativeMedia.kt`
- 关联：[媒体指南](../agent-guides/MEDIA.md)

### 显示声明按 iOS 的布局行为裁剪

- 决策：主屏可以声明多个 `viewAreas`，用 `updateViewArea` 在会话内切换而不重连；会话 SETUP 响应会启用 `viewAreas`，所以 /info 必须始终声明一个；广告 corner mask 时不再声明 `safeArea` 以免冲突；物理宽度以 5 mm 步进；instrument cluster 流用 83% 缩放，高度取 8 的倍数、宽度跟随它以保持面板宽高比。
- 原因：多个 view area 让车机在另一个 dock 边或分屏之间移动 CarPlay 而不用重连，固定 dock 声明的两个区域尺寸与原点相同，切换区域只换 dock 边、不换视频与触摸几何。有 corner mask 时 iOS 会发带 mask PNG 的无裁剪矩形视频流，矩形屏上声明它就能让视频以直角填满整屏，而 safeArea 与 cornerMasks 会互相冲突。iOS 在少数几个物理尺寸上改变布局，50 mm 步进会跳过去（#489），5 mm 让所有早前的 25 mm 值仍在网格上（#913）。cluster 自己会把这条流放大，所以更小的流给更大的地图：超过 100% 是请求比面板更大的流让 cluster 缩小显示，设置里的“更小”意味着更多内容而不是放大视图；cluster 没有输入，没有 initial URL 时 iPhone 会送黑帧；Apple Maps 在 safe area 内保持车位置而地图仍铺满面板，所以 safe area 取面板没被 cluster 盖住的那部分。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/airplay/AirPlayConfig.kt`、`shared/src/main/kotlin/run/jianyun/coplay/airplay/AirPlayInfoPlist.kt`、`shared/src/main/kotlin/run/jianyun/coplay/airplay/SafeArea.kt`、`shared/src/main/kotlin/run/jianyun/coplay/airplay/AirPlayDisplaySettings.kt`、`shared/src/main/kotlin/run/jianyun/coplay/airplay/CarPlayClusterDisplay.kt`
- 关联：[显示区域](../VIEW_AREAS.md)、[前台布局](../FOREGROUND_VIDEO_LAYOUT.zh-CN.md)

### 输入映射：手指固定槽位，媒体键用 toggle，方向盘只接管上下曲

- 决策：一个手指从按下到抬起固定在同一触控 report 槽（槽 id 就是 Android pointer id）；硬件播放键与暂停键都映射到 CarPlay 的 toggle，只有 media controller 的显式命令用 `PLAY`/`PAUSE`；CarPlay 屏只接管 next/prev 两个键，play/pause 放过去，会话外和通话中不接管。
- 原因：手指若在移动中换槽会被识别成另一个手指。车机按自己以为的播放状态选 `PLAY` 或 `PAUSE`，猜错会让按键什么都不做，所以硬件键走 toggle。车机把方向盘的 next/prev 交给最前面的窗口，而 CarPlay 屏就是那个窗口，在这里接管才能让方向盘换曲而不必开 accessibility service——一台没有 ADB 的车机打不开它。play/pause 车机自己会处理，方向盘键服务在 media-session 路线上也拥有它；会话外或通话中接管会与车机自己的通话处理冲突。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/airplay/AirPlayTouchSlots.kt`、`shared/src/main/kotlin/run/jianyun/coplay/media/CarPlayTouchMapper.kt`、`shared/src/main/kotlin/run/jianyun/coplay/airplay/CarPlayMediaButton.kt`
- 关联：[车辆指南](../agent-guides/VEHICLE.md)

## 仪表（DIM）与车辆信号

### DIM 的调用序列与 1 s 节奏来自原厂投屏工具的字节码

- 决策：按 `navi.updateNavigationInfo(info); navi.updateTurnByTurnArrow(v++)` 的字段顺序和 1 s 节奏推送，`updateNavigationInfo` 用 15 个 getter 的 `INavigationInfo` 载荷；箭头先走数字 id 通道，SVG 与本地绘制的 bitmap 只作为缺少 `updateTurnByTurnArrow(int)` 时的回退；`drivingDirection` 恒为 0。
- 原因：这套序列和一致性节奏是从出厂 ECARX 投屏工具的字节码里恢复的（它的一个 Runnable 每 1000 ms post 一次），字段顺序和 1 s 节奏不是发明的；`INavigationInfo` 的 getter 集合是穷举的，工具的实现类正好实现这些。所有 `updateTurnByTurnArrow` 重载都返回 void，可能去重或吞掉 Binder 错误，`ok` 只证明方法返回；若把绘制通道排在前面，一个“被接受但被静默忽略”的调用就会终止整个级联——这正是本项目花了几周追的问题，而实车观察渲染的是数字 id 通道（101–143）。`drivingDirection` 在 `s1/r` 里是个裸 int，源值是工具自己的，量纲从未恢复，把 Apple 的左右舵标志填进去就是把猜测当数据。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxHudBridge.kt`
- 关联：[平台笔记](../ECARX_753_PLATFORM_NOTES.zh-CN.md)

### 箭头 id 映射由两路独立证据交叉验证，命名不了就退回 0

- 决策：`amapToEcarx` 逐字来自出厂导航 app（`ecarx.naviservice` 2.0.20133112.4135）的 `SparseIntArray`；Apple maneuver → Amap icon 的映射来自同一车机上另一独立移植对 `updateTurnByTurnArrow(int)` 101–143 的实车扫描；Apple 那侧无法可靠区分的 maneuver 返回 `NO_ARROW`(0)，而不是继续递增。
- 原因：字节码给不出“哪个 Apple maneuver 该得哪个 id”，那一半只能来自车上；两套词汇在重叠处逐点一致（102 左、103 右、108 掉头、109 直行、111 进环岛、112 出环岛、115 目的地、101 起点），所以两个恢复互相校验，不是只靠一个人的阅读。字段是 cluster 的箭头码，1、2、3… 的递增会让它画不相关的图标，而 0 正是原厂 `getNavigationTurnId()` 在空闲时报的准确值。`NO_ICON`=120 只是原厂 SVG 生成器跳过的 id（Amap icon 20“沿路直行”落在那里），数字通道在本车机上能渲染 120；106/107、110、114、141/142 虽在 id 空间里，但 Apple 的表里没有能可靠区分它们的项，于是留空而不是猜。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxArrowCode.kt`

### 箭头 SVG 的模板与“带状”模型必须逐字复刻

- 决策：文档模板、两层 `<path>`（深色 `rgb(88,90,102)`、`stroke-width` 28.235294；白色核心 `stroke-width` 字符串 `"3"`）、255×255 画布、模板自带的 `Z`、每个 band 子路径只有两个点、箭头三角用三个点填充，全部照抄；坐标全程是整数。
- 原因：cluster 自己解析这段 markup，复刻它就是全部重点。原厂 app 用 `M%s,%s L%s,%s` 逐段拼 `d`，同一字符串交给两层，所以原厂箭头是“沿路的粗深色带加中间一条细白线”、再配模板的多边形箭头头部——这才读得出是一个转弯箭头。本文件曾改成每个 maneuver 一条填充闭合轮廓，cluster 果然画出一个平箭头字形：左转成了 `←` 而不是左转箭头。两点子路径闭合后面积为零，模板的 `fill` 什么也画不出，band 只能靠 `stroke` 显现；而把每个子路径都用 `Z` 闭合会把整张图变成实心轮廓。坐标保持整数，是为了不让 `1.0E-4` 这类科学计数法进入 SVG（旧版 `StringBuilder.append(Float)` 的实存失败模式）。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxHudBridge.kt`

### 投屏开关必须反复重发，因为它既不能读回也不能靠一次调用生效

- 决策：`setPresentationToDimSwitch` 每 2 s 重发一次直到 30 次用完，之后每 10 s 重发一次，只要用户开着这个开关；DIM 句柄在拿到之前也由 ticker 重试；屏幕出现或消失会取消退避，但那只是提示，机制是 keepalive。
- 原因：这个调用是运行时调用而不是保存的设置，cluster 服务随点火被拆掉再回来；在只有 ACC 上电（正是车机启动的常态）时 cluster 不在，调用什么也不做，而且之后没有任何东西会重发它（领克 DCY11 实测：引擎关闭时 cluster 缺席，引擎启动后也没有人重发）。`getShowPresentationOption()` 是唯一的读回，在本车机上即使 cluster 正在投屏也仍是 -1（probe v3/v4，九次读取），所以读回循环会立刻放弃。`DimInteraction.create()` 在 cluster 服务起来前返回 null，句柄同样只能重试。本车机上 cluster 屏根本不在 `getDisplays()` 里（probe v4），所以屏幕监听只当提示。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxHudBridge.kt`

### 投影声明一律用实测出来的恒值，而不是提供设置项

- 决策：`setPresentationToDimSwitch` 的两个包名参数恒为空串；`navigationProjection` 恒 false、`mediaProjection` 恒 true、`naviCardEvent` 恒 false；`mediaEnabled` 默认开。
- 原因：原厂 ECARX app 发的就是 `""`，而 `""` 是本车机上唯一实测可用的形式：项目花过五个构建把 `""`、`run.jianyun.coplay`、`com.autonavi.amapauto` 做成设置项，10-24 13:43 的实车报告显示两个具名值得到的是同一张图——整块中控屏的镜像，所以具名变体被移除，司机不会再落到那里。数字 turn-id 通道失效时曾用导航 claim 换取一个箭头，但那不是 DIM 箭头，而是 cluster 把 CarPlay 自己的导航视图镜像成一个不跟随 cluster 外形的矩形；id 通道打通后（fix32 实车确认）这笔交易一无所得却牺牲了外形。媒体卡不 claim 就永远显示 `无媒体`，因为那张卡是从车机自己的音源画的；两个轴共享一个 topic 但不用同一个值，媒体 claim 不占导航区。“导航进行中”事件会在 cluster 投屏里浮出距离/转向卡片，而这个固件忽略 `idle`，CoPlay 收不回来，所以不发。媒体卡默认由 DIM 发布，是因为它原本由车机自己的蓝牙源读 iPhone 的 AVRCP 元数据来喂，而车机蓝牙关掉后正是这件事停止发生——没有这条通道，CarPlay 一好用卡片就变空白。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxOutputSettings.kt`、`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxProjectionChannel.kt`

### 日夜状态用三后端接力，AdaptAPI 始终是权威

- 决策：主后端是 AdaptAPI `IDayNightMode` 的推送加启动时读一次；早期后端是车辆属性 0x21400305（`TwliBriSts`，车身 twilight 传感器）；回退后端是车机 AMap 标准广播（`AUTONAVI_STANDARD_BROADCAST_SEND`，`KEY_TYPE` 10019，`EXTRA_STATE` 30 日 / 32 夜）。所有投递到达主线程。
- 原因：冷启动时 AdaptAPI 在自身服务连上之前返回 0，目标车机约 8 s，所以 twilight 读数先顶上，等 AdaptAPI 给出合法值再释放；AdaptAPI 仍是权威，因为它还应用司机强制的白天/夜间偏好，而 twilight 属性只报日/夜、从不报 lux，也忽略强制偏好。AMap 广播没有当前状态查询，第一次投递只能等地图 app 宣布变化，控制器在那之前保持初始状态。AdaptAPI 的码是 1=日、2=夜、0 或未知无效（契约从车机 `com.ecarx.xcvehicle` 的字节码恢复）；twilight 属性每次变化后毫秒内会跟一次同决定的 AdaptAPI 回调。厂商接口一律运行时解析，任何失败都让 CarPlay 回到配置的回退。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxDayNight.kt`
- 关联：[平台笔记](../ECARX_753_PLATFORM_NOTES.zh-CN.md)

### ECARX 方控音乐键由车机分发

ECARX 模式下，原始播放、暂停和切歌键由车机分发，CoPlay 接收当前媒体源对应的 MediaCenter 回调。
AdaptAPI 和 Geely 的注册排除原始音乐键。宿主窗口、无障碍服务和 Android MediaSession 对原始音乐键放行。
MediaCenter 尚未注册或暂时断开时适用同一规则，避免 CoPlay 在车机处理前返回已消费。
方控 Siri 继续按短按或长按设置接管。Android 标准模式仍由系统分发媒体键。

### 方向盘键既不走 KeyEvent，也不只在标准码空间里

- 决策：通过反射注册 ROM 的键拦截 API，同时订阅 ECARX 私有的语音/通话键广播并对匹配的按 `abortBroadcast()` 夺权；识别三个码空间（标准 Android、ECARX 私有 0x1Fxx、200000 偏移）；键学习复用参考 app 的八个动作与 `swKey_<action>` preference 键。
- 原因：820A 车机上方向盘不通过标准 Android key code 到达 `Activity.dispatchKeyEvent`，只在 ROM 的键拦截 API 上出现（“方控学习后按键无反应”的典型症状）；语音键和通话键还进一步以系统广播投递，普通 Activity 根本看不到，参考 app 就是订阅这两个 action 再用 `abortBroadcast()` 从原厂 HMI 手里夺权的。语音和通话的回调可能来自不同码空间，需要统一解析。复用参考 app 的动作与 preference 键，让已经学过方向盘的用户保留同一映射。键拦截 API 是进程级的，两个活动都注册时可能同时回应一次按键，所以日志要写清是哪一个。厂商接口运行时解析、永不打包进 APK，没有该 API 的车机保留普通按键路径。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxSwKeyIntercept.kt`、`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxKeyBroadcasts.kt`、`shared/src/main/kotlin/run/jianyun/coplay/airplay/CarPlayMediaButton.kt`、`shared/src/main/kotlin/run/jianyun/coplay/airplay/EcarxSwKey.kt`

### 路线指导与车道状态的保留、退休规则

- 决策：状态机保留跨无线掉线的指令，只有 NoRouteSet(0) 与 Arrived(2) 结束路线；0x05 只有大于等于 1e9（约 2001-09-09）才当到达时间戳，一旦锚定就不再被 duration-only 更新推移；`current` 列表短暂为空时保留最后一条 maneuver 和从不重发的 0x5202 细节；车道在 cursor 前进时按 index 退休旧组。
- 原因：无线会话掉线时 iPhone 常在隧道拆除过程中发 NoRouteSet(0)，那不是真正的到达，覆盖层若照做就闪掉最后一次转弯指令，真正结束的路线由覆盖层自己的 stale 窗口退休。0x05 既可能是到达 epoch 也可能是剩余秒数，keepalive 不能把到达时间往后推。iPhone 每隔几秒以及重新规划时会短暂发一次空 current 列表。0x5204 会在第一条 live 0x5201 cursor 之前为多个路口预取，而 prefetch 也可能先于 cursor 回滚，所以只在 index 变化时退休旧事件——没有手机 lane cursor 时，重复的旧组无法识别出新路口。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/hud/RouteGuidanceState.kt`、`shared/src/testCore/kotlin/run/jianyun/coplay/hud/KotlinRouteGuidanceState.kt`、`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxHudBridge.kt`

### 车辆信号与车速只采信车上真实存在的来源

- 决策：ECARX 的 usage mode 与车门属性 id、值类型取自车机的 `GeelyVehicleProperty` 以及已经在这辆车上读它们的 app；753 车速与档位只读 SDK（无 GPS、无模拟替代），换挡后立刻重读当前档位的车速。ECARX 身份识别只作为证据，运行时适配器各自解析句柄并报告拒绝。
- 原因：这些属性 id 是 ECARX 私有的，没有文档可依，只能以固件用的名字和已在此车运行的 app 为准；诊断保留原始 OEM 值，而消费者拿到的是有类型的读数（信号不可用时为 null）。给旧档采集的样本换成新档的标签，会让换挡期间的车速是错的。DIM 类在车机系统镜像里、从不打包进 APK，所以每个探针都必须是 `Class.forName` 且每个调用点都要容忍缺失；Build 与包名匹配只让 ECARX 控件和校准过的显示参数保持启用，不证明任何接口存在。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxVehicleSignalProbe.kt`、`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxVehicleSpeedSource.kt`、`shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxCapabilities.kt`
- 首页挡位显示选挡杆位置。Android 9 的 `CURRENT_GEAR` 表示变速器当前挡位，因此仅在首页车辆诊断中与 `GEAR_SELECTION` 同时取证。两路独立注册、读取，缺失的选挡信号按不可用显示。
- 关联：[平台笔记](../ECARX_753_PLATFORM_NOTES.zh-CN.md)

### 车机媒体中心用真实包名注册 CoPlay 自己的 IMusicClient Binder

- 决策：MediaCenter 注册优先走 `registerInMusic(context.packageName, 自有 IMusicClient Binder)`。Binder 只用 descriptor 标识接口，每个已定义事务都回复无异常和默认值。播放/暂停/上下曲和选源 6 在 Binder 线程上同步交给 transport 原有的命令回调，回复的布尔值就是回调的接受结果；回调只检查回调归属和引擎是否空闲，真正的处理投递到主线程。选源被拒时回 false，MediaCenter 才会把选择交给默认播放器，不能先回 true 再在主线程丢弃。`onMediaCenterFocusChanged`、`onSourceChanged` 和 `onExit` 只记诊断。每次注册新建 Binder，注销或关闭后旧实例回默认值并丢弃命令。契约类或方法缺失、`asInterface` 无法包装时，同一 transport 改走 `registerMusic`，此时还没有发出任何注册。`registerInMusic` 抛异常或没有 token 时，按注册不确定处理，不回退，也不再尝试注册；engine 现有的不确定状态会阻止本进程再建 transport，直到进程重启。同一会话不会同时使用两种注册。焦点与按键在 MediaCenter 回调里按 `HeadUnit*` 输入交给 core 路由，选源 6 在被顶替时算作用户恢复。
- 原因：旧 `registerMusic` 以空包名登记。CoPlay 成为当前源后，服务端会把选源 6 转给 WeCarFlow；SDK 的 `MusicClientWrapper` 对旧接口也会丢掉焦点变化和源切换回调。服务端以同步事务回调，回调期间持有自己的锁，所以 `onTransact` 不取 CoPlay 媒体会话或引擎的监视器，也不同步调用服务；接受判断只读取会话有效性，与旧客户端路径相同。服务端对注册调用方的包名不做校验，抛异常或没有 token 时可能已经登记，此时再调用 `registerMusic` 会留下两个条目。焦点变化在 news/video 客户端 requestPlay 时也会触发，不能当作确认的顶替事件。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/mediacenter/EcarxMusicClientBinder.kt`、`app/src/main/kotlin/run/jianyun/coplay/mediacenter/EcarxMediaCenterTransport.kt`、`app/src/main/kotlin/run/jianyun/coplay/mediacenter/MediaCenterProbe.kt`
- 关联：[平台笔记](../ECARX_753_PLATFORM_NOTES.zh-CN.md)、[媒体集成](../MEDIACENTER_BACKENDS.md)

## 测试参考实现与生产 Rust 实现的分工

### 迁移前的 Kotlin 实现留作独立对照，而不是生产回退

- 决策：`shared/src/testCore` 只保留迁移前的 Kotlin 实现（`Kotlin*` 命名、注释标为独立参考），只编进 test source set；`shared/src/testCoreInternal` 放仅 shared JVM 与 androidTest 可见的内部 owner 契约。
- 原因：迁到 Rust 之后需要一份独立实现当对照——同一批帧和随机输入同时驱动两个实现逐帧比对，才不会变成“照着 Rust 抄一遍的测试”自证。内部 owner 契约单独放在 `testCoreInternal`，是为了不为了让不相关模块编译 fixture 而把生产 internal API 公开；`testCoreShadows` 继续供 app 测试使用。这些参考实现从不进入任何 app 变体。
- 适用：`shared/src/testCore/kotlin/run/jianyun/coplay/media/KotlinMediaClockTrim.kt`、`shared/src/testCore/kotlin/run/jianyun/coplay/airplay/KotlinBufferedAudioStream.kt`、`shared/src/testCore/kotlin/run/jianyun/coplay/media/KotlinVideoBacklogRecovery.kt`、`shared/src/testCoreInternal/kotlin/run/jianyun/coplay/media/reference/KotlinEchoReference.kt`
- 关联：[技术架构](../ARCHITECTURE.zh-CN.md)、[媒体指南](../agent-guides/MEDIA.md)

### 测试专用第三方库之外，生产侧必须“失败即失败”

- 决策：Bouncy Castle（`BouncyCryptoOracle`，BC 1.79）与 Concentus（`SoftwareOpusEncoder`）只存在于测试源，既不打包也从不被生产选中；生产核心调用者用 `NativeMedia.requireAvailable()` 传播原始加载失败，而不是退回 Kotlin 代码。
- 原因：BC 是独立的密码学 oracle，用第二套实现验证 Rust 的配对与加密。Concentus 会在每个构建里检查参考库的 debug 断言并抛 `Error`，曾结束麦克风线程并连带结束 CoPlay（#865）；测试里 complexity 5 的语音已经匹配 complexity 10，而 CPU 时间只有约四分之三，所以它只能当对照。生产侧必须失败即失败：协议、配对、NTP、会话状态、媒体队列与时钟、DSP、导航/HUD 和车辆转换都已迁到 native，留一条静默的 Kotlin 回退会让“现在跑的是哪套实现”不可知，车上的行为也就无从解释。
- 适用：`shared/src/testCore/kotlin/run/jianyun/coplay/airplay/BouncyCryptoOracle.kt`、`shared/src/testCore/kotlin/run/jianyun/coplay/media/SoftwareOpusEncoder.kt`、`shared/src/main/kotlin/run/jianyun/coplay/airplay/NativeMedia.kt`
- 关联：[技术架构](../ARCHITECTURE.zh-CN.md)、[验收矩阵](../RUST_CORE_REMAINING.zh-CN.md)

## 视频 NAL 遍历与音频 JNI 缓存

- 决策：长度前缀视频在验证 NAL 边界时收集 AVC/HEVC 随机访问标志，完整验证后才原地改写；原始 Annex B 输入仍解析起始码。音频 JNI 成员缓存归属于 renderer/capture 实例，以全局 class 引用保证 ID 有效并在实例销毁时释放，保留不同回调/ByteBuffer 类的独立条目。时间采样使用 Android `System.nanoTime()` 对应的 `CLOCK_MONOTONIC`。
- 原因：压缩载荷无需每帧再逐字节扫描；成员 ID 不应每包重新解析，也不能跨不同运行时类误用。Kotlin 解码线程复用 BufferInfo，仅在首包日志尚未输出时读取包类型名。
- 适用：`native/core/src/media/video/annexb.rs`、`receiver.rs`，`native/android/src/platform/media/{renderer,capture,members}.rs`、`AudioRenderer.kt`。
- 关联：[媒体指南](../agent-guides/MEDIA.md)。
