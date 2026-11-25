最后续批已按顺序完成 **P-M9 → P-M10 → P-M11 → P-M12**，本轮无未完成批次。逐批契约和门禁见文末「最后续批」。仍是单 crate 公开契约准备，不是 C1 PASS；以下 P-M1–P-M8 和其中的待办表均为前轮历史记录。

本次续批已完成 **P-M6–P-M8**，具体契约、文件与门禁见文末「续批」；P-M9–P-M12 尚未实施。下列 P-M1–P-M5 段落是前轮记录。

本记录对应 2026-11-25、`coplay` 分支上的 C1 media 准备阶段。**本轮完成 P-M1 → P-M5；P-M6–P-M12 未开始，不是完整 media 准备验收，也不是 C1 PASS。** 按任务允许的分批交付方式停在 P-M5 绿树，没有把后续批次认定为技术阻塞。

实现仍在单 crate `native/`（`carplay-media`）。没有移动目录、修改 manifest/锁文件或 `config/portability/*`；没有执行 git 写命令、cargo fmt 或 rustfmt。原有 `docs/TESTING.md` 的 3 行新增、1 行删除保持原样。

执行前读取了执行计划第 2.2、4、5、10 节、`native/tests/contract_transport.rs`、媒体指南及架构可移植性不变量。公开面按实际平台调用核对，未批量开放私有状态或容器。新的外部测试只通过 `carplay_media::...` 调用，无源码引入、JNI 或 OS 适配依赖。

下表沿用 `C = native/src`、`P = native/src/platform`；`T = native/tests/contract_media.rs`，`R = 本记录`。路径预算保守地把共享测试和本记录计入每批。

| 批次 | 实际改动路径 | 路径数 |
| --- | --- | ---: |
| P-M1 | C/media/packet.rs、C/media/stats.rs、P/media/packet.rs、P/media/receiver.rs、T、R | 6 |
| P-M2 | C/media/audio/queue.rs、C/media/audio/route.rs、P/media/queue.rs、P/media/route.rs、T、R | 6 |
| P-M3a | C/media/audio/buffered.rs、C/media/audio/buffered_state.rs、P/media/buffered.rs、T、R | 5 |
| P-M3b | C/media/audio/buffered_state.rs、C/media/audio/buffered_state/engine.rs、P/media/buffered.rs、T、R | 5 |
| P-M4 | C/media/audio/uplink.rs、P/media/uplink.rs、T、R | 4 |
| P-M5 | C/media/audio/mod.rs、C/media/audio/packetizer.rs、C/media/audio/queue.rs、P/media/packetizer.rs、T、R | 6 |

P-M3 拆成 BufferedAudio 与 Engine 两个独立绿树子批：前者管理音频队列/在途引用和 feed generation，后者管理跨会话替换屏障。P-M5 必须开放父模块 `audio::packetizer` 才能从 crate 外消费；末次公开面复核同时把只由核心调用的 `AudioPacket::share` 收回 crate-private，计入该批路径预算。P-M1 的 `media/mod.rs`、平台 stats，以及 P-M2/P-M4 的父模块已满足可达性，复核后未改动。

| 批次 | 新公开契约与用途 | 保持私有的内容 |
| --- | --- | --- |
| P-M1 | `PacketWriter`、`Pool::writer`、writer 的 `as_mut_ptr/capacity/finish/recycle`：有界初始化及提交；`PacketHandle::{from_ptr,as_ptr}`、`Packet::into_handle`、`retain/release/size/bytes`：显式引用与宿主地址往返；`VideoInputSnapshot`、`VideoInputStats::take`：具名窗口计数。已有 `Clock/ReceiveStats` 纳入外部验证。 | Packet 数据/引用计数/池容器；writer 底层字段；时钟读取仍由平台实现。PacketHandle 的元组字段暂留 crate-private，后续 owner 接线完成前不扩大可见性。 |
| P-M2 | `AudioPacket::{from_handle,into_handle}`：转移已持有的引用；`QueueState::{should_wait,poll}` 与 `QueueOwner::lock`：宿主持同一 guard 等待/出队；`QueueNotification/QueueEvent/QueueStats/QueuePush`：通知、事件、统计及入队结果；`QueueOwner::{with_notify,event,report_stats,size,pending_frames,arrived_frame_ns,close}`：平台消费能力。`AudioRoute::{feedback_entry,set_queue,close,retire,feedback}`、`FeedbackEntry/Feedback`：回复、诊断和路由生命周期；`AudioEncoding/AudioFormat/negotiated_format`：具名格式协商。 | QueueState、AudioRoute 的状态字段和容器；Condvar 留平台。`share` 不对外开放。既有 SETUP 调用的数组适配 `format_bits` 仍为 crate-private。 |
| P-M3a | `ControlPlan/control_plan`：具名控制动作；`FrameLength/frame_length/OpenedFrame/open_packet`：帧界限及原地认证解密；`anchor_reply/feedback_reply`：协议回复。`BufferedAudio` 的 `new/control/is_closed/queued_seconds/accepts/full/push/next/commit/close` 与 `Control/ControlSnapshot/FeedPlan`：有界接收、控制、在途 packet 计划及 generation 提交。 | queue/fed、字节预算、锚点、generation 字段；内部 set_rate/flush/position 及恢复算法。 |
| P-M3b | `engine::{Engine,Eligibility,Operation,Action,Barrier,EngineStep}`、`Engine::step`：替换、取消、完成和清理的具名事实/效果。 | 无 Java 对象进入核心；身份事实由宿主提供。数字状态/operation/flags 校验及数组编码全部留平台。 |
| P-M4 | `StandaloneEncoder::{create,encode}`：宿主保存的 opaque 核心对象；`OPUS_FRAME_SAMPLES/OPUS_PACKET_BYTES`：960 样本、1275 字节约束；`Uplink::{new,nonce,send}`、`DatagramSink`：核心发送及同步平台 I/O 能力；`RecoverySnapshot/RecoveryEvent/RecoveryAction/capture_recovery`：独立恢复预算、事件和提交结果。 | `VoiceEncoder` 及其 Opus 指针、create/encode/reset/drop；48 kHz 常量；编码器状态、媒体缓冲和发送计数。`UplinkConfigHandoff` 尚待 P-M6 平台调用方收敛。 |
| P-M5 | `packetizer::PacketPlan/plan`：捕获样本、RTP 时钟/步进和 PCM 字节数；`PacketCounters/advance`：具名计数快照及显式提交；`opus_clock/frame_millis`：现有协商/MTU 校准。已有 `uplink::seal` 经公开契约复核。 | 编码/加密内部状态；仅核心调用的 bitrate、microphone_frame_millis 等不额外开放。 |

P-M4 的 `VoiceEncoder` 是两个编码入口共用的唯一 Opus encoder 指针 owner。设置保留 48 kHz、mono、960 samples、VoIP、complexity 5、voice signal；codec 负返回先 reset 再返回 -1，短输入不推进 codec。Uplink 的 PCM/packet Vec 和 standalone JNI 的输入/样本 Vec 保持原有分配、转换方式；新增 Box 只用于 standalone 创建时保存核心对象。JNI 零句柄返回和销毁零值 no-op 保留，正常句柄仍由原有宿主同步协议销毁一次。平台生产代码与 tests 的 `libopus_sys` 引用均为零。

T 的模块与覆盖如下，过滤器 `media::` 实际执行 22 项：

| 外部测试模块 | 项数 | 覆盖 |
| --- | ---: | --- |
| media::packet | 3 | 初始化前缀、截断、地址往返、retain/最后 release、缓冲复用、零长度/零句柄、复用大缓冲仍不可越过本次 writer 边界。 |
| media::stats | 2 | RTP 回绕/缺包/迟包、延迟报告回调、解密指标；具名 video 窗口清空且保留 arrival 历史。 |
| media::audio::queue | 3 | 解锁后通知、出队所有权、关闭后的拒收和释放；队列满事件、统计发布失败不清零；持续 backlog 恢复、RTP 回绕与 arrival 反馈。 |
| media::audio::route | 3 | detach 恢复、retire 永久拒收、wiretap 回调；具名反馈与回复占位；codec 优先级和独立 RTP clock。 |
| media::audio::buffered | 4 | 完整 i64 控制时间戳、回复结构；帧长/原地解密/认证失败；重入 FLUSH/close 拒绝旧 commit 且在途引用有效；pause 恢复 preload 与 feed 提前量。 |
| media::audio::buffered_engine | 2 | 取消与 stale finish 的屏障保护、旧会话资格退役、失败关闭后的 cleanup 条件、被拒 preflight 仍可清理已完成屏障。 |
| media::audio::uplink | 3 | standalone 固定帧契约、短输入不推进；无效 key 不打开 I/O、失败发送先消耗 nonce、替换保留 nonce/重置 RTP；恢复预算和时钟回绕。 |
| media::audio::packetizer | 2 | PacketPlan/MTU/clock 优先级和整型回绕；黄金 seal datagram、显式计数提交及 sequence/timestamp/nonce 回绕。 |

核心同文件 tests 保留 PCM seal 黄金字节和 50 帧 Opus 回解能量验证；新增四种 bitrate 的 standalone/Uplink 编码字节一致性、解密后回解 960 samples、真实 libopus 错误 reset 与短输入不 reset。没有在外部契约测试或平台测试放置 Opus decode。

平台 tests 继续调用真实 JNI encoder 入口，验证合法/非法 PCM 和输出长度、零句柄、坏 bitrate、读/写异常清理、失败写入已经消耗 codec 帧。新增 Engine 边界非法 token/flags 测试和 packetizer JNI 发布测试，后者验证状态读取失败、输出分配失败、写入 pending exception、坏 key 均不推进计数；成功发布保持黄金字节且提交计数。Linux receiver tests 本机未运行。

每批使用以下六项门禁；build 通过 mise 使用同一 manifest：

```sh
mise exec -- cargo test --lib --manifest-path native/Cargo.toml media::
mise exec -- cargo test --manifest-path native/Cargo.toml --test contract_media media::
mise exec -- cargo build --manifest-path native/Cargo.toml
mise run architecture
mise run portability
git diff --check
```

| 批次 | media:: lib 测试 | 外部契约累计 | build | architecture | portability | diff --check |
| --- | ---: | ---: | --- | --- | --- | --- |
| P-M1 | 149 通过 | 5 通过 | 通过 | 通过 | 通过 | 通过 |
| P-M2 | 149 通过 | 11 通过 | 通过 | 通过 | 通过 | 通过 |
| P-M3a | 149 通过 | 15 通过 | 通过 | 通过 | 通过 | 通过 |
| P-M3b | 150 通过 | 17 通过 | 通过 | 通过 | 通过 | 通过 |
| P-M4 | 152 通过 | 20 通过 | 通过 | 通过 | 通过 | 通过 |
| P-M5（含末次公开面复核） | 153 通过 | 22 通过 | 通过 | 通过 | 通过 | 通过 |

`media::` lib 过滤包含当前 macOS 激活的 `platform::media::` tests。architecture 每次均通过 10 组规则 fixture、路径 fixture 和 source scan；portability 每次为 JNI/cfg debt 0、allowlist 0。既有 macOS 未激活目标代码的 dead_code warnings 仍存在，没有把 warning 静默处理。P-M4 新 JNI 夹具第一次编译因 `Vec<i32>`/`Vec<u8>` 推断不符失败；显式 `0u8` 后重跑通过。

| 批次 | 额外 shared JVM 定向测试（均通过） |
| --- | --- |
| P-M2 | AudioRouteFeedbackEntryTest、FeedbackPositionMonitorTest |
| P-M3a | BufferedAudioHostContractTest、BufferedAudioReplyContractTest、BufferedPolicyReferenceTest |
| P-M3b | BufferedEngineCoreTest、BufferedEngineOwnershipTest |
| P-M4 | SoftwareOpusEncoderTest、OpusEncoderSupportTest、MicrophoneNoAudioRestartTest、MicrophoneEncoderAttachmentTest |
| P-M5 | MicrophonePacketizerTest、MicrophonePacketizerGoldenTest、MicrophoneNativeContractTest |

JVM 命令格式为 `mise run gradle :shared:testDebugUnitTest --tests '*类名' ...`。相关构建成功日志及 Rust 验证日志保存在本机 `/tmp/coplay-c1-media.CabGI9/`；临时日志不作为可移植构建输入。

最终验证：

- `mise exec -- cargo test --lib --manifest-path native/Cargo.toml`：**410 passed，0 failed**。
- `mise run native`：ARM64/API 28 release 构建通过；**598 Java JNI exports + JNI_OnLoad**；与既有 `config/portability/android-jni-baseline.txt` 完全匹配，未修改基线。
- 产物 `.native/rust-android/arm64-v8a/libcarplay_media.so` 的 SHA-256：`98ab969052ee4d9cc85139f1020a721fcea986ce6c59247c36ebbc4956ff1fd5`。
- Android receiver 分支由本次 ARM64 构建编译；本机 Docker daemon 不可用、没有已配置 Orb Linux 实例，因此没有 Linux receiver/NCM 运行证据。未运行设备、NDK vpipe 运行验证、ARMv7 或 x86_64。

剩余批次保持原顺序，均未实施：

| 下一批 | 剩余契约与本轮未完成原因 |
| --- | --- |
| P-M6 | Capture/SharedReference、18 槽捕获统计和 echo capture-clock 状态仍需具名化；Speex 与 Java 引用必须各自保持私有。留作下一独立 owner 批。 |
| P-M7 | AAudio PCM/flush/resample 与 clock-trim 校准的窄接口尚未收敛；须在 P-M6 后执行。 |
| P-M8 | AAC/renderer 的 FeedPlan/DecodePlan/InputPump、回调借用和私有 decoder 尚未收敛；平台 renderer 仍有旧 PacketHandle 构造访问。 |
| P-M9 | scheduler/routing/health/output-lease 的具名效果与位转换尚未收敛。 |
| P-M10 | video codec/flow/pacing 的配置和时序快照尚未收敛。 |
| P-M11 | selection configuration 状态、flags 与 round result 尚未具名化。 |
| P-M12 | audio/video receiver、codec plan/commit、通用 Route 和 vpipe 接口尚未收敛；平台 vpipe 仍有旧 PacketHandle 构造访问。 |

上述后续工作未按机械 `pub` 替换处理。当前仍有 crate-private 过渡调用，尚不能宣称媒体平台调用方已全部具备拆 crate 条件；当前单 crate 全量测试和 Android 编译也不能替代未来独立 core 依赖闭包与目标运行验收。

## 续批：P-M6 起（2026-11-25）

以上 P-M1–P-M5 记录保留为前轮交付；以下记录本次续批，仍为单 crate 契约准备，不是 C1 PASS。沿用 C/P/T/R 缩写，路径数包括测试和本记录；原有 `docs/TESTING.md` 改动不计入且未触碰。

| 批次 | 实际改动路径 | 路径数 |
| --- | --- | ---: |
| P-M6 | C/media/audio/{mod,capture,echo,uplink}.rs、C/media/audio/capture/{stats,tests}.rs、P/media/{capture,echo}.rs、T、R | 10 |

P-M6 增加 uplink.rs 是为了收敛 capture 平台真实消费、上一批留下的 `UplinkConfigHandoff`。删除仅转发数字的私有 config_decision helper，将同等判断直接放入 decide；原 helper 的重复测试合入 handoff 和外部契约测试，lib 测试总数因此减少 1。

| 批次 | 新公开契约（名称与用途） | 私有边界与行为 |
| --- | --- | --- |
| P-M6 | `Capture` 及 new/has_echo_reference/rebind_echo/enable_echo/disable_echo/echo_enabled/record_read/frame/frame_ready/clear_frame/process_frame_echo/fill：帧组装和 AEC；`EchoReference::{new,append,reset,read}`、`SharedReference`：共享 echo 生命周期和 PCM；`CaptureClock`、capture_read/capture_end：具名时钟状态；`Stats/StatsState/StatsEvent/StatsReport/Dbfs`、peak_dbfs：恢复统计、事件、具名报告及空/静音/分贝值；`UplinkConfigHandoff::{new,decide,commit}`、`ConfigDecision`：配置复用和 nonce 保留决策。 | Speex 指针、ring、Capture 缓冲和 Java source 保持私有。18/15 槽统计与三槽时钟数组只在平台读写；PCM 分配/复制、30 ms echo lead、20 ms fallback、回调异常和成功提交顺序保持。 |

T 新增四项，最终按 owner 放在 `media::audio::capture`（2）、`media::audio::echo`（1）和原 `media::audio::uplink`（新增 1）：分片 PCM 与真实 Speex/引用释放/不兼容 rate；downmix 与具名时钟恢复；统计读/发送/空帧/剪切/静音/RMS/窗口重置；sender 配置成功启动后才 commit。

门禁命令沿用前轮六项，日志目录 `/tmp/coplay-c1-media-cont/`：

| 批次 | media:: lib | 外部契约累计 | cargo build | architecture | portability | diff --check |
| --- | ---: | ---: | --- | --- | --- | --- |
| P-M6 | 152 通过 | 26 通过 | 通过 | 通过（10 组规则 + 路径/source scan） | 通过（JNI/cfg debt 0） | 通过 |

P-M6 额外 shared JVM：MicrophoneCaptureStatsTest、CaptureClockContractTest、EchoReferenceTest、MicrophoneEchoReferenceRecoveryTest、MicrophoneConfigHandoffContractTest、MicrophonePlatformBoundaryTest、MicrophoneCaptureNativeTest 全部通过。

P-M7 实际路径：C/media/audio/{aaudio,clock_trim}.rs、P/media/{aaudio,clock_trim}.rs、T、R，共 6。新公开 `aaudio::Output::{new,frame_bytes,sample_rate,frames_read,set_gain,set_rate,write,discard_pending}`；write 用同步 `&[u8]` 借用代替裸 PCM 地址，identity 路径直接借原输入，重采样/增益复用原 scratch 和 pending tail，不增加分配或复制。硬件 flush 成功后才调用 discard_pending；Stream/Builder 仍只在平台。`ClockTrim::{new,rate,last_sample_ns,measure_again,sample,rate_due}`、`learned_trim/MAX_TRIM` 提供现有校准与查询，rate/last_sample_ns 字段收回私有。

T 新增 `audio::aaudio` 2 项（输入地址一致性、partial/error/head、重采样 tail 与 flush epoch）和 `audio::clock_trim` 1 项（head 门槛、stale、learned clamp/NaN）。P-M7 首次 lib 编译发现平台 callback 尚需 slice→pointer 适配，补上后重新通过。

| 批次 | media:: lib | 外部契约累计 | cargo build | architecture | portability | diff --check |
| --- | ---: | ---: | --- | --- | --- | --- |
| P-M7 | 152 通过 | 29 通过 | 通过 | 通过 | 通过（JNI/cfg debt 0） | 通过 |

P-M7 额外 shared JVM：MediaClockTrimTest、AudioClockTrimTest、BufferedMusicClockTrimTest、RealtimeMusicClockTrimTest 全部通过。AAudio 硬件运行仍待设备验收。

P-M8 实际路径：C/media/audio/aac/mod.rs、C/media/audio/renderer/mod.rs、P/media/renderer.rs、T、R，共 5；P/media/aac.rs 已消费可达函数，复核未改。公开 AAC 的 frequency_index/header/audio_specific_config/access_unit_range（ADTS/ASC/AU 是协议 bytes）；`Renderer` 和 new/configuration/feed_plan/process/pcm/output_buffer/decode；`Codec/Processing/DecoderConfiguration/FeedPlan/DecodePlan/DecodeError`；`InputPump::{new,action,advance,input_index}`、`InputAction/InputResult/INPUT_TIMEOUT_US`。codec 编号、处理 flags、SDK Object[]、decode 负码均在平台转换；Opus decoder 指针/Backend/预跳过/PCM Vec 私有。plan/config 是 owned 值，PCM 借用须在同步可重入宿主回调前结束，原 release-before-callback 和 finally 异常优先级保持。平台旧 PacketHandle 元组构造改用公开 from_ptr；不改 packet 分配/复制。

T 新增 `audio::renderer` 3 项（pump 顺序/回绕/终态、SDK 具名配置和可重入借用、LPCM/处理顺序/真实 Opus 首帧 pre-skip）及 `audio::aac` 1 项（黄金 ADTS/ASC、回绕和截断 AU）。

| 批次 | media:: lib | 外部契约累计 | cargo build | architecture | portability | diff --check |
| --- | ---: | ---: | --- | --- | --- | --- |
| P-M8 | 152 通过 | 33 通过 | 通过 | 通过 | 通过（JNI/cfg debt 0） | 通过 |

P-M8 额外 shared JVM：AacCodecContractTest、AacDecoderInputTest、DownlinkPcmTest 全部通过。

### 续批最终验证与交付边界

本轮按允许的分批交付方式，顺序完成 **P-M6 → P-M7 → P-M8** 并在 renderer 绿树收口；没有执行 P-M9 后的代码修改。未把剩余工作称为技术阻塞，也未宣称全部 media 平台调用方已能拆 crate。

末次公开面复核补充了创建边界与 PCM 借用说明，并把 echo/配置 handoff 的外部用例放回对应 owner 子模块。当前 T 累计 **33 项**，较前轮新增 11 项：capture 2、echo 1、uplink 1、aaudio 2、clock_trim 1、renderer 3、aac 1。测试只从 `carplay_media::...` 消费真实 API，无 `#[path]`、JNI 或 OS 适配依赖。StatsState 是宿主实际持久化所需的具名恢复快照，Stats 的 owner 字段保持私有；没有将 Speex/Opus 指针、内部 ring/queue、NDK stream 或 Java source 整体公开。

| 最终门禁 | 结果 |
| --- | --- |
| `mise exec -- cargo test --lib --manifest-path native/Cargo.toml` | **409 passed，0 failed**（前轮 410；合并的重复 helper 测试见 P-M6 说明） |
| `mise exec -- cargo test --manifest-path native/Cargo.toml --test contract_media media::` | **33 passed，0 failed** |
| `mise exec -- cargo build --manifest-path native/Cargo.toml` | 通过 |
| `mise run architecture` | 10 组规则 fixture、路径 fixture、source scan 通过 |
| `mise run portability` | 通过；JNI/cfg debt 0，allowlist 未改 |
| `mise run native` | ARM64/API 28 release 通过；**598 Java JNI exports + JNI_OnLoad** 与既有基线一致 |
| `git diff --check` | 通过 |

最终 ARM64 产物 `.native/rust-android/arm64-v8a/libcarplay_media.so` 的 SHA-256 为 `1068f24af2c9757ca4b52e23de6ed344db507c58ea7f65a78936c26a7508a047`。日志位于 `/tmp/coplay-c1-media-cont/`，每批使用 `P-M6-*`/`P-M7-*`/`P-M8-*`，最终使用 `final-*`。既有 host 未激活目标代码的 dead_code warnings 仍保留。

本轮没有设备、真实 AAudio/MediaCodec 运行、Linux receiver/NCM 或额外 ABI 验收。ARM64 构建和 JNI 基线验证不替代这些运行证据，也不替代未来独立核心 crate 的依赖闭包验收。

| 未完成批次 | 剩余工作与本轮未完成原因 |
| --- | --- |
| P-M9 | Focus/调度/prompt/diagnostics/health/lease 的具名状态、效果及平台位转换尚未实施；本轮在前三个完整绿树批次后交付，留作下一独立 owner 批。 |
| P-M10 | video codec/flow/pacing 的具名配置和时序快照尚未实施；保持在 P-M9 后推进。 |
| P-M11 | selection configuration 状态、flags、round result 尚未实施；保持在 P-M10 后推进。 |
| P-M12 | audio/video receiver、codec plan/commit、通用 Route 和 vpipe 窄契约尚未实施；保持在 P-M11 后推进，仍需目标平台编译/运行证据。 |

没有移动目录，未修改 manifest/锁文件、`config/portability/*` 或 `docs/TESTING.md`，未执行 Git 写命令、cargo fmt 或 rustfmt。`docs/TESTING.md` 原有 3 行新增/1 行删除仍在工作区。

## 最后续批：P-M9 起（2026-11-25）

仍在单 crate 内准备公开契约；不代表 C1 PASS。沿用 C/P/T/R 缩写。原有 docs/TESTING.md 修改保持原样。

| 批次 | 改动路径 | 数量 |
| --- | --- | ---: |
| P-M9 | C/media/audio/{mod,scheduler,routing}.rs、C/media/{mod,health,output_lease}.rs、P/media/{scheduler,routing,health,output_lease}.rs、T、R | 12 |

P-M9 公开 `OutputSnapshot`/`AudioBufferProgress::output_snapshot`、`BufferPlan/buffer_plan`、`WriteDisposition/write_disposition`、`duck_output_may_notify`；Focus 的 `FocusSnapshot/FocusChannel/FocusIntent/MediaGain/FocusScope/FocusEvent/FocusDecision/focus_step` 和 `holds_media`；prompt 的 `PromptSnapshot/PromptEvent/PromptEffect/prompt_focus`；诊断的 `FocusOutcomes/FocusDiagnostics/FocusOutcome/DiagnosticEvent/focus_diagnostics`。`sanitize_delay` 改用 wireless 事实。routing 提供 `Channel/Content/Routing/channel/speaker`。health 提供 `HealthSnapshot/Phase/AudioPrevious/AudioSample/VideoSample/HealthEvent/step`。OutputKind 的数字转换留平台，registry/key/holder set 继续私有；既有 acquire/release 不增加状态公开面。

平台持久化的具名快照不是第二个状态机；Focus 六槽、prompt 三槽、诊断十槽、health 24 槽与 previous 三槽的编码仅在平台。health 保留未使用的末槽。JNI 签名、读写顺序、未知 focus event 的无动作、signed wrapping、报告预算和成功 grant 后提交保持。原依赖数字布局的单测随编码移到平台，新增外部测试只调用真实具名 API。

T 新增 6 项：audio::scheduler 3（请求/授予/优先级、prompt 回绕及诊断饱和、缓冲与尾音），audio::routing 1，health 1（累积差分、换轨、最后 worker 和终态），output_lease 1（身份/epoch 隔离、幂等及最后释放）。累计 39 项。

| 批次 | media:: lib | 外部契约 | build | architecture | portability | diff --check |
| --- | ---: | ---: | --- | --- | --- | --- |
| P-M9 | 152 通过 | 39 通过 | 通过 | 10 组规则及路径/source scan 通过 | JNI/cfg debt 0 | 通过 |

日志目录 `/tmp/coplay-c1-media-final/`，命令与前轮六项相同。首次编译发现具名替换的字段误配，修正后通过；diff 首次发现 health 文件末尾多余空行，删除后复查通过。没有运行格式化工具。

P-M9 对应 shared JVM：AudioFocusAutoYieldTest、NavigationPromptFocusTest、MediaHealthTest、AudioBufferProgressTest、SiriAudioRoutingTest、SharedOutputPolicyContractTest 通过。

P-M10 路径：C/media/video/{mod,codec,flow,pacing,vpipe}.rs、C/media/audio/renderer/mod.rs、P/media/{codec,flow,pacing,vpipe}.rs、T、R，共 12。额外接线是实际调用方：audio InputPump 共用 video input policy；vpipe 消费 remembered configuration，因此同批调整，未复制算法。

公开 `codec::{Codec,ConfigurationLayout,config,avc_parameter_sets,hevc_csd}`；`flow::{Configuration,RememberResult,ConfigurationMemory::current,InputSnapshot,InputAction,InputEvent,input_step}`；`pacing::{BacklogSnapshot,BacklogRecovery::snapshot,BacklogRecovery::from_snapshot}`。ConfigurationMemory::remember 改为具名 codec/result，移除无生产调用的 encoded；平台拼接原 JNI bytes。NAL bytes、SPS/PPS 数组、原 Vec 分配和 move/borrow 保留，configuration duplicate 不替换已有 Vec，OutputTiming slots/BacklogRecovery 字段保持私有。

T 新增 video::codec 1、flow 2、pacing 1，累计 43：fourcc/截断参数集、configuration 原地址/duplicate、input 顺序与 clock wrap、backlog episode 恢复/startup wrap。六项门禁全部通过：media lib 152、外部契约 43、build、architecture 10 组规则及路径/source scan、portability JNI/cfg debt 0、diff --check。

P-M10 对应 shared JVM：ScreenCodecTest、VideoTimingContractTest、VideoBacklogRecoveryTest、AacDecoderInputTest 通过。额外 ARM64 `mise run native` 通过，598 Java JNI exports + JNI_OnLoad 基线匹配。首次 ARM64 检查发现新增 import 位于模块内文档注释之前，调整 import 位置后重跑通过；这也说明 host 编译不能替代 Android 分支验证。

P-M11 路径：C/media/video/selection.rs、C/media/video/selection/configuration.rs、P/media/selection_configuration.rs、T、R，共 5；P/media/selection.rs 已仅消费具名 Capabilities/ProbePlan，复核未改。

公开既有 `DecoderCapabilities/ProbePlan/select_decoder/probe/software_name/probe_due/retry_attempt/retry_commit`；configuration 提供 `ConfigurationSnapshot/RoundCapabilities/DecoderChoice/Attempt/RoundResult/ConfigurationEvent/ConfigurationEffect/NameCapabilities/FormatOptions/SoftwareOutcome`，以及 configuration_create/configuration_begin/round_next/round_result/configure_event/name_capabilities/format_options/software_outcome/operating_rate/worker_wait/prefers_software/default_decoder。26 槽和 flags/query field 编码只在平台；保留 reserved slots 与 begin 时原清零区间。内部 attempts 列表和构建策略继续私有，保留原每轮 Vec 分配和候选顺序。

T 新增 video::selection 3：API 28 fallback 条件/失败推进/成功 commit、vendor 拒绝/首帧事实/probe 退避、alias 例外/时钟回绕/retry 显式提交。累计 46 项。六项门禁全部通过：media lib 152、外部契约 46、build、architecture 10 组及路径/source scan、portability JNI/cfg debt 0、diff --check。对应 shared JVM：VideoHardwareDecoderTest、VideoCodecContractTest、VideoOperatingRateTest、VideoWorkerWaitTest、MediaCodecStartupTest 通过。

P-M12 路径：C/media/audio/{mod,receiver}.rs、C/media/video/{mod,receiver,codec_actions,vpipe,flow}.rs、P/media/{receiver,vpipe}.rs、T、R，共 11。父模块开放可达性；末次复核把 flow 的 `ConfigurationMemory` 及 remember/current 收回 crate-private，外部测试改经平台真正使用的 State::remember_configuration/last_configuration。P-M10 曾对外开放 current 的过渡公开面到此收紧，唯一配置 owner 及其容器仍在核心。

| P-M12 新公开契约 | 用途及边界 |
| --- | --- |
| audio::receiver 的 Receiver::{new,process}、Event、LogLevel、WireStatus | RTP 验证/原地解密/同步回调；wire/plain 只在回调内借用，Packet 事件转交引用；状态计数及 key/route 字段私有。 |
| video::receiver 的 HEADER_LEN/body_size、Receiver::{new,process}、Event/ReceiveError/LogLevel/FrameProperties | screen framing、认证计数、Annex B 事实及帧引用转移；协议 header/NAL bytes 保留。 |
| codec_actions::{Action,CodecIo,FeedResult,Outcome,execute} | 具名 Feed/Render/Drop 与 Queued/Oversized 结果；Outcome 仅作为执行结果交给 commit，其字段仍 crate-private。保留失败后不再操作剩余 codec buffers、却释放所有已转入批次 packet 的顺序。 |
| vpipe::{State,Counters,Live,Output,Plan,Event,EventKind,FrameSample,Stats,ReleaseReason,Route} | 平台执行计划、回报实际 codec 结果、输出采样/诊断窗口及通用镜像目标；State/Route/Counters 的内部容器、原子计数、queues/frames/timing/configuration 全部私有。Stats 是 take_stats 转移出的报告窗口，不是活动状态的可变视图。 |
| State 的 new/destroyed/destroy、keyframe_requested、remember_configuration/last_configuration、plan/commit、sample_requested/sample_next_frame、input_available/output_available、codec_error/select_codec/decoder_started/start_failed/discard_codec_buffers/released/set_accepting/hold/submit；Counters::snapshot；Event::text；Route::{new,set_targets,deliver} | 全部对应实际平台调用。submit 消费一次引用，size 必须在初始化长度内；Route 的 None 为宿主回调、空列表为断开、每个目标独立 retain。Route 回调期间持目标锁，不能重入同一路由；plan 必须执行并清理 transferred packet，宿主保持现有 codec identity 检查后才 commit。 |

JNI 的日志等级、wire status、frame flags 和 failed-config-holds sentinel 均由平台转换；平台旧 PacketHandle 元组构造改用公开 from_ptr。没有增加帧缓冲分配/复制，保留 capture_wire 原有可选复制、NDK input copy、codec 批次列表和镜像 retain/release。目标 cfg 仍仅平台。

T 新增 6 项：audio::receiver 2（真实加解密、原地址、回调 retire、短包/auth 失败）；video::receiver 1（config 借用、nonce 不推进、认证失败不消费计数、NAL 原地转换及唯一引用）；video::codec_actions 1（真实 execute→commit，render 后失败/oversize 的短路和全部 packet 释放）；video::vpipe 2（fallback/mirror/disconnect 引用、新配置跨旧失败、同批单调 PTS 和 destroyed 拒收）。外部契约累计 **52 项**，没有源码引入、JNI 或 OS 依赖。

P-M12 六项门禁复跑全部通过（含收紧 ConfigurationMemory 后）：media lib **152**、外部契约 **52**、cargo build、architecture **10 组规则 + 路径 fixture/source scan**、portability **JNI/cfg debt 0**、diff --check。对应 shared JVM：AudioStreamCodecTest、NativeVideoLoopTest、VideoSurfaceHandoffTest、AndroidMediaSinkCodecDetachTest 通过。首次 lib 编译发现旧 receiver 测试仍比较数字 flags，改为 FrameProperties 后通过。

### 最后续批汇总与最终门禁

以下每批六项命令均按前文原命令执行；cargo build 也经 `mise exec --` 使用 native/Cargo.toml。路径预算计入 T/R；最大 12，没有超预算子批或未完成批次。

| 批次 | 路径数 | macOS media lib | 外部契约累计 | build | architecture | portability | diff --check |
| --- | ---: | ---: | ---: | --- | --- | --- | --- |
| P-M9 | 12 | 152 | 39 | 通过 | 通过 | 通过 | 通过 |
| P-M10 | 12 | 152 | 43 | 通过 | 通过 | 通过 | 通过 |
| P-M11 | 5 | 152 | 46 | 通过 | 通过 | 通过 | 通过 |
| P-M12 | 11 | 152 | 52 | 通过 | 通过 | 通过 | 通过 |

- 最终 `mise exec -- cargo test --lib --manifest-path native/Cargo.toml`：**409 passed，0 failed**。原先数值布局测试随编码移到平台，核心具名测试及外部测试验证同一实现；macOS 全量数不因这次移动而变化。
- 最终 `mise run native`：ARM64/API 28 release 构建通过，**598 Java JNI exports + JNI_OnLoad**，与现有 baseline 完全一致。产物 SHA-256：`465c2707b5dcdcc2f4123a1b434efbe3cfee9a0c87b726d0b7f7d51b7993bd26`。
- Linux 补充验证：本轮 Docker 可用，使用官方 `rust:1.97.1`（与仓库 Rust 版本一致）、容器 CMake，只读挂载源码和已有 registry，`--offline --locked` 编译。首次 receiver filter 为 0 项，发现该平台文件原无测试，没有将 0 项认定为通过；在同一 P/media/receiver.rs 补充实际 UDP/recvmmsg→PacketWriter→Receiver 交付测试后重跑，**platform::media::receiver:: 1 passed**、**media:: 153 passed**、**contract_media media:: 52 passed**。断言 initialized prefix、原地址、start-before-packet、未用批槽释放、stop 唤醒和 frame flag 往返。容器自动删除，未修改仓库 manifest/锁/工具配置。
- Linux 命令为 `cargo test --offline --locked --lib --manifest-path /source/native/Cargo.toml platform::media::receiver::`、同命令 media::、`cargo test --offline --locked --manifest-path /source/native/Cargo.toml --test contract_media media::`。Linux 首轮 0 项不计验收；最终日志为实际 1 项。没有宣称运行全量 Linux suite 或 NCM 专项。
- 日志：`/tmp/coplay-c1-media-final/P-M9-*` 至 `P-M12-*`、`final-lib.log`、`final-native.log`。前期编译/测试失败修正后均重新运行相应门禁。未执行 cargo fmt/rustfmt 或 Git 写命令。

本轮未完成批次：**无**。设备上的真实 AAudio/MediaCodec/Surface 运行、ARMv7/x86_64 和未来独立核心依赖闭包仍不在这些测试证明范围内；没有将本轮单 crate 准备记为 C1 PASS。`native/Cargo.toml`、锁文件、`config/portability/*` 没有 diff；原有 `docs/TESTING.md` 3 行新增/1 行删除保持原样，目录未搬动。
