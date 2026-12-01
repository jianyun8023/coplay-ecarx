# Rust 核心与平台约束

[返回技术架构](../ARCHITECTURE.zh-CN.md)

当前不变量与检查入口如下；这些边界的取舍理由见[原生与构建决策](../decisions/native-build.zh-CN.md)，本文不重复论证。

## Rust 核心可移植性不变量

### 验收条件

以下四条约束独立核心与平台 crate；源码门禁、独立构建及新增平台验证分别提供证据，不能把棘轮通过当成全部达成：

1. 核心可在不引入任何 JNI 类型（jni_sys / JNIEnv / jobject / jlong / local-ref / global-ref / pending exception）的前提下编译；
2. `native/core/src/` 和 `native/core/tests/` 中 `cfg(... target_os ...)` 为零，目标选择留在 `native/android/src/platform/`；
3. 核心对外输入/输出是平台无关具名值类型（不是 Java 数组/集合，不是裸 wire 位布局）；
4. 换 OS 只新增平台 crate，核心 crate diff 为空。

第一条须独立编译核心 crate 验证，不能靠禁用 JNI 入口掩盖依赖；第三条检查核心公开 API 的参数、结果、事件与错误，Java 引用寿命和异常处理留在平台边界；第四条须以新增 OS 平台 crate 的变更集核对核心源码及其构建／依赖声明均无改动。协议收发的字节载荷可以作为具名值的内容，协议编解码函数仍可在核心内部操作字节切片；禁止的是让核心调用方解析数组下标、字段偏移或状态位来理解业务结果。

### 归属与装配

`native/core`（`carplay-core`）持有协议、状态和决策，`native/android`（`carplay-android`）持有 `src/platform/` 下对应领域的 JNI／NDK／OS 适配。平台通过 `carplay_core` 调用核心的具名契约；依赖方向为平台 → 核心，核心不反向依赖平台。

`native/core/src/lib.rs` 只装配 `protocols`、`session`、`media`、`vehicle`、`transport` 五个 namespace；`native/android/src/lib.rs` 只声明 `platform`。核心只生成 rlib，Android crate 的库名仍为 `carplay_media`，生成 cdylib + rlib，并将核心静态链入同一个 `libcarplay_media.so`。JNI/C ABI、平台行为、资源寿命和封装边界保持不变。

### 修改代码前先判断：这段逻辑属于核心还是平台

| 判定问题 | 归属与处理 |
| --- | --- |
| 是否直接持有 Java／NDK 对象、JNI 引用，或处理 JVM pending exception？ | 平台；由领域适配模块管理对象、引用与异常寿命，转换为具名值后再调用核心。 |
| 是否直接做 OS I/O，如 socket／FD、USB／TUN、系统时钟读取或硬件编解码调用？ | 平台；负责执行、等待、取消和资源释放，把能力、时间及动作结果作为值报告核心。 |
| 是否只做协议编解码、状态推进、队列／时钟计算或路由／恢复决策？ | 核心；只消费平台无关值，产出结果、动作或期限，不自行访问平台对象。 |

混合文件按这些职责拆边界，不能整文件搬进 `platform/` 来消除命中；平台资源由平台持有，核心私有状态继续归原 owner，边界转换在拥有该边界的一侧完成。

### 允许与禁止

允许：

- 按 owner 迁移 JNI／NDK／OS I/O 适配，保留已有协议算法、校准、时序、异常契约与资源释放行为。
- 在平台边界转换 Java 数组／集合与具名核心值；通过具名动作及结果传递平台能力和执行事实，不复制核心状态。
- allowlist 保持为空；平台相关 cfg 位于 `native/android/src/platform/`，保留原目标行为。

禁止：

- 新增 root 兼容再导出、`#[path]` 别名或万能 utilities 层；仅为搬 FFI 而拆私有状态，或暴露私有字段供平台操作。
- 通过搬走整个业务 owner、增加 allowlist 条目或隐藏匹配词来降低债务数字。
- **永远不做：**用 `jobject → usize` 之类改名伪装资源解耦；只要仍代表 Java／NDK 资源及其寿命，就属于平台。
- **永远不做：**为提高“纯核心比例”重写 NCM/iAP2 的正常 wire 编解码；`transport/ncm/mod.rs` 的编解码函数应保留，JNI／engine 的平台依赖单独拆出。

### 现状基线与棘轮

历史基线：2026-11-24 在 `coplay` 的 `00a69260`（`build(native): add a portability ratchet for the Rust core`）复核；当时扫描范围为 `native/src/**/*.rs`，核心债务按排除 `native/src/platform/` 后的脚本口径计数：

| 指标 | 基线 | 口径 |
| --- | --- | --- |
| 核心债务文件数 | 77 | 命中 `jni_sys\|JNIEnv` 或 `cfg\([^)]*target_os` 的文件去重并集；其中 JNI 74 个、cfg 5 个，二者重叠 2 个。 |
| `platform/` 外的 `cfg(...target_os...)` 属性数 | 19 | 按属性计数，不按 `target_os` 出现次数或文件数；复核包含跨行属性。 |
| `platform/` 行数 | 815 | 该目录全部 4 个 `.rs` 文件的物理行数，包含注释和空行。 |

在仓库根目录运行 `mise run portability`。它检查 `native/core/src/`、`native/core/tests/` 以及被 core 静态链接的 `native/lane-vision/src/`、`native/lane-vision/tests/` 的源根、入口和 Rust 文件，并要求 [allowlist](../../tools/hermes/portability/core-portability-allowlist.txt) 为空。ast-grep 检查 JNI、反向平台引用、`target_os` 条件及宏定义。Hermes 的 Rust AST 检查器识别 `libc`、`std::os`、`std::env::consts::OS`、`std::sync::Condvar`、`ring::rand::SystemRandom` 和 `getrandom` 的直接路径及导入。阻塞等待由平台执行，OS 熵由平台回调提供。Cargo 按全 feature 解析普通依赖闭包，拒绝 JNI、Android 平台 crate 和 core 直接依赖 libc，允许第三方传递依赖 libc。报告的规则 ID：ast-grep 的 `core-jni`、`core-platform`、`core-target-os`、`core-macro-definition`、`core-parse-error`，Rust AST 的 `core-libc`、`core-os-api`、`core-os-wait`、`core-os-entropy`、`core-public-raw-pointer`、`core-public-i64-layout`。独立编译、具名 API 和换 OS 时 core diff 为空仍按本节验收条件验证。 [Hermes](../../tools/hermes/README.md)

`mise run lint` 和 CI 的 `kotlin_static` 都调用可移植性任务。`mise run native` 另行校验 ARM64 JNI 导出，把 602 个 `Java_*` 和 `JNI_OnLoad` 的符号名与基线逐行比对，增删都会失败。参数签名与运行行为按入口契约单独验证。 [JNI 导出基线](../../tools/hermes/portability/android-jni-baseline.txt)

## 6.1 库与构建

- `native/` 是虚拟 workspace，成员为 `native/core`（`carplay-core`，rlib）与 `native/android`（`carplay-android`，库名 `carplay_media`，cdylib + rlib），默认成员仅 core。Android 产物仍为 `libcarplay_media.so`。
- 源码按职责组织，[core 入口](../../native/core/src/lib.rs) 只组装五个核心 namespace，[Android 入口](../../native/android/src/lib.rs) 只声明 `platform`，不保留平铺兼容导出或 `#[path]` 别名：

| 目录（相对 `native/`） | 职责 |
| --- | --- |
| `core/src/protocols/` | MQTT、RTSP 及 control／event 残留、bplist、control cipher、配对／SRP／MFiSAP、NTP、iAP2 编解码／link／文件传输、type130 和 tunnel 队列。 |
| `core/src/session/` | controller／VPN／wireless 代际、recovery／deadline／watchdog、AirPlay 协商、iAP2 握手与位置／EV 订阅；NowPlaying／导航播放状态、热点地址／readiness／radio-return 决策。 |
| `core/src/media/audio/`、`core/src/media/video/` | 音频接收／直连队列／buffered／时钟／AAC／PCM／输出／上行与 scheduler；视频接收／Annex B／pacing／flow／selection／vpipe。`media/packet` 和 `media/stats` 为媒体共享设施。 |
| `core/src/vehicle/` | HID／touch_slots、EV／identification／vehicle_speed／NMEA、导航状态及 cluster_arrow／lane_icon／day_night 转换。 |
| `android/src/platform/` | 各领域 JNI／JVM／NDK／OS 适配、共享 stream 句柄与关闭生命周期，包含 stop JNI、receiver I/O 和 USB／tun engine。 |
| `core/src/transport/` | USBMUX framing／TCP／队列、Lockdown XML／会话流程、NCM 编解码及 bulk I/O 策略。 |

测试入口见 [BUILD 的 mise 任务](../BUILD.md#mise-tasks)：`test:core` 只需 host Rust／C／CMake，`test:rust` 覆盖两个包并保留平台单测。

`mise run lint:rust` 在主 workspace、platform-smoke 和 Hermes 拒绝 rustc 与默认 Clippy 告警。core 和 Android 的 `jvm`、`ndk`、`stream`、`media::packet` 以及已迁移的车辆模块启用 `unsafe_op_in_unsafe_fn`，把指针解引用、FFI 及所有权转换限制在显式 `unsafe` 块内。其余 Android 模块按职责逐步接入该规则。

`mise run portability` 拦截核心公开契约里的裸指针和固定 `[i64; N]` 布局，检查范围包括公开枚举的变体字段、公开常量和静态变量。媒体包写入以有长度的未初始化字节切片表示，超出写入范围时回收该包。Android 适配器负责裸指针和 JNI 数值句柄的转换。Kotlin 包持有者同步 retain、读取与释放，并为跨 JNI 回调保留独立的短期引用。

核心通过具名公开契约供平台调用，私有状态和 JNI 模块保持封装。Android／Linux receiver、stream、NCM engine 与 Android-only NDK／vpipe 的目标 cfg 位于 `native/android/src/platform/`，保留各自目标行为；纯算法和 AAudio 状态可独立 host 编译。NCM engine 沿用媒体 stats 的 clock，不新增通用时间层。

当前 Android 产物将两 crate 链入同一发布库，无额外应用运行时。依赖版本由共享的 `native/Cargo.lock` 锁定，release profile 只定义在 workspace 根 `native/Cargo.toml`，许可证保存在 docs/licenses。bplist 保留 32 层解码与工作／载荷预算，生产与测试参考编码统一限制为 128 层；Java 类型／畸形 UTF-16 替换留在 JNI 平台边界。导航两个进程级输出各持独立 owner，Kotlin 仅提供时钟、当前会话存活和 SDK 输出。
- Opus 由 core 直接依赖的 [libopus](https://github.com/xiph/opus)（经 [libopus_sys 0.3.3](https://crates.io/crates/libopus_sys/0.3.3) 的 bundled 源码静态链接）编解码，编进同一 `.so`；不再携带单独的 `libopus.so` 与 JNI 桥。现有测试覆盖本项目的编码回解与 PCM 黄金向量，没有在这里重新验证上游的全部一致性声明。SpeexDSP 及 PCM 字节桥由 `native/core/build.rs` 唯一编译，经 core rlib 静态链接到同一库，不再发布独立 `libspeex_echo.so`；其源文件和头文件纳入来源校验，许可继续随 APK 打包。
  麦克风上行按 20 ms／1275 字节的单帧预算验证 Opus 缓冲，保留码率与 VoIP 校准。当前台架／实车覆盖见[验收矩阵](../RUST_CORE_REMAINING.zh-CN.md)。
- 构建工具链版本、ABI 选择、`mise run native`、JNI 导出校验、`provenance.json` receipt、Gradle staging 与 `COPLAY_JNI_LIBS_DIR` 的完整规则由[构建文档](../BUILD.md#prepare-rust-android-inputs)维护；本节只保留 crate 布局、链接方式与运行时边界。
- 第三方许可写进 `shared/src/main/jniLibs/NOTICE.md` 与 [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md)。

## 6.2 边界约定

- **套接字移交**：Kotlin 照旧负责绑定、`accept`、对端校验（只接受控制会话的 iPhone），之后把 fd 交给 Rust（`ParcelFileDescriptor.detachFd`），Rust 拥有它直到关闭。关闭流时 Kotlin 调 `close(handle)`，Rust 用 `shutdown` 唤醒阻塞读并在线程退出时 `close(fd)`。
- **线程**：每条流一个 Rust 接收线程，名字沿用 `airplay-screen`、`airplay-audio-rx`、`airplay-buffered-rx`，诊断和 `/proc` 采样脚本不必改。音频线程设 `THREAD_PRIORITY_AUDIO` 对应的 nice 值。
- **AAudio 输出**：`NativeAudioOut` 的原生句柄仅由音频 worker 访问；焦点回调只更新 Kotlin volatile 目标增益，由 worker 在写入／排空前应用。原生写入返回消费的输入字节；衰减／重采样后的未写完 PCM 留在 Rust，排空前不接受下一块输入，零长度写入只排空。输入／生成输出分别计数，部分写入不重算重采样、不重复消费；worker 空闲时继续排空，原生写入失败结束 renderer，关闭前取消焦点，FLUSH 丢弃待写 PCM 和插值历史。
- **视频直连**：每条接收流持有 Rust route，直接把解密后的包送入一个或多个原生解码队列；镜像各持有包引用，逐帧不回调 Kotlin、不经 JNI 提交。Kotlin 在配置／拓扑变化时更新目的地；route 与解码器通过 Arc 保持内存所有权，已销毁的解码器只释放新到的包。换流、关闭先断开旧 route，接收线程即使尚未退出也不能向新流提交。
- **向上回调**：视频仅回调配置、首次接收、诊断与结束，解码器事件走既有事件线程；任一目标没有原生 pipe 时保留原有句柄回调分发，避免镜像漏帧。UDP 音频默认从 Rust receiver 直入 renderer 的 Rust 队列，Kotlin 只接收开始、时钟／队列动作和诊断；wiretap 或无直连目的地时仍可交付原生包句柄。缓冲音乐接收器直接入 Rust 队列，Kotlin 输出 worker 按 Rust 返回的步骤执行开始／交付，保留平台调用边界，不传字节数组。
- **音频状态**：缓冲音乐的 queue 与尚未听到的 fed 包、字节和帧数上限、15 秒后四倍速填充、400 ms 锚点、1 秒预填、RTP 回绕、SETRATE／FLUSH／GETANCHOR／feedback 均由 Rust 计算。平台回调外不持 Rust 锁；Kotlin 输出锁排序暂停／切歌／关闭与交付，开始回调后用 core generation 验证，重入控制使旧交付失效。关闭先销毁／唤醒 owner，再停止接收线程；Arc 保持接收器结束前的内存安全。
- **音频队列与时钟**：渲染器压缩包在 Rust 持有，保持 192 包上限及持续拥塞恢复阈值，语音不执行音乐积压跳过。入队／关闭唤醒 Android worker；Rust 计算压缩积压与到达加权样本、PI 误差平均、目标测量和进程级 learned drift。Kotlin 只向输出设置请求的速率；系统拒绝时关闭该时钟控制。JNI 句柄销毁与生产者串行，已取出的包独立持引用；时钟随 output worker 释放。生产路径要求原生核心；独立 Kotlin 算法仅留测试源码。
- **帧句柄**：`NativePacket` 持有引用计数的池化缓冲，Kotlin 通过 `MediaPacket` 传递所有权。镜像消费方各持有自己的引用；写入解码器、被队列丢弃或流关闭时释放。
- **写入解码器**：原生视频路径的 NDK 回调只排队，由专用线程喂帧和释放输出；Kotlin worker 执行配置、Surface 操作和恢复请求，核心选型与恢复策略由 Rust 持有。生产视频不再通过 Java MediaCodec 输入缓冲喂帧；桌面测试的 SDK pipe 替身仅验证宿主动作，不构成 NDK 解码验收。
- **配置与首包顺序**：原生 pipe 在发布到接收路由前，按已有 Surface 初始化接收能力。接收线程先登记待处理配置，再收后续帧；Rust 保留这些帧，直到 Kotlin worker 逐个完成所有待处理配置，才按实际 codec 类型检查关键帧并喂入。配置暂停与故障退休状态独立，旧配置完成不能放行新配置的帧。配置失败时，worker 告知该任务是否持有 Config hold；Rust 在同一把锁内判断并清理失败旧链，保留更新配置的帧，无更新配置时允许新关键帧重试。无 Surface 时仍不缓存。#113 及后续失败交错修复的验收边界见[验收矩阵](../RUST_CORE_REMAINING.zh-CN.md)。
- **统计**：`StreamReceiveStats` 的字段与日志格式不变，计数在 Rust 内累计，按原有心跳与异常间隔回调一行文本。
- **视频输入统计**：输入帧数、字节、活跃／静止间隔和触摸到下一帧由 Rust 累积，随解码统计定期拉取；主屏独占触摸样本。FPS 直接读取原生计数，保留原有日志字段，不为统计恢复逐帧回调。
- **核心加载与能力回退**：协议、会话、媒体和车辆领域 facade 要求 Rust 核心；启动失败显式通知并回收已交接资源。JVM 核心测试加载真实 host JNI，旧算法留 testCore 独立对照；SDK socket／codec 边界另做 Android FD 验收。AudioTrack／AAudio、MediaCodec、平台 AEC 等硬件／SDK 能力分支保留。
