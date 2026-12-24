# 原生与构建决策

[返回决策索引](../DECISIONS.zh-CN.md) · [核心与平台约束](../architecture/rust-core.md)

## 一、Rust crate 边界与可移植性

### core 与 platform 保持单向依赖，并用源码规则和依赖闭包双重把关

- 决策：`carplay-core` 只组装 `protocols`/`session`/`media`/`transport`/`vehicle`，JNI、NDK、OS 适配全部放在 `carplay-android`；依赖方向只能是 platform → core。`native/platform-smoke` 作为纯 host crate 只依赖 core 的公共 API，不引入 Android 或 Java 资源。
- 原因：core 必须在 host 上独立编译和跑契约测试，一旦反向引用 platform 或 `jni`，host 测试和 Android 构建会同时失去可移植性。移植性脚本除了 ast-grep 源码扫描，还走 `cargo metadata` 的完整依赖闭包，因为 Cargo rename 或传递依赖可以绕过纯文本扫描。架构夹具同时拒绝 crate 根兼容 re-export 与 `#[path]` 别名：它们会让同一份源码在两处编译、两套 `cfg` 生效，使依赖方向和扫描结果失真。host adapter 还证明公共契约不是 JNI 的私有形状；host 没有 calling-thread CPU clock 时返回 -1 表示“未知”，不能用 wall clock 冒充，否则统计会被假数据污染。
- 适用：`native/core/src/lib.rs`、`native/android/src/lib.rs`、`native/platform-smoke/src/lib.rs`、`tools/hermes/portability/mod.rs`、`tools/hermes/architecture/path_tests.rs`
- 关联：[技术架构](../ARCHITECTURE.zh-CN.md)

### 可移植性 allowlist 必须永久为空，core 禁止定义宏和 `cfg(target_os)`

- 决策：core 源码内直接出现 `jni`/`JNIEnv`/`Java_*`、`libc`、`platform`/`carplay_android` 命名空间或 `target_os` 选择即失败；`tools/hermes/portability/core-portability-allowlist.txt` 只允许为空；core 内禁止 `macro_rules!` 和 `macro` 2.0。
- 原因：allowlist 一旦开口子，“core 无平台依赖”就退化成逐条人工判断。宏的 token tree 无法被检查出隐藏的 `cfg` 或 `#[path]`，所以只能在 core 禁止定义宏；无法解析的源码也按失败处理，避免规则被 `macro` 2.0 之类语法悄悄绕过。依赖闭包里允许 `ring`/`getrandom` 带进来的传递 `libc`，但 `jni` 和 platform crate 不允许出现。
- 适用：`tools/hermes/portability/mod.rs`、`tools/hermes/portability/dependencies.rs`、`native/core/src`、`native/core/tests`
- 关联：[核心约束](../architecture/rust-core.md#rust-核心可移植性不变量)

### 平台桥只做 JNI ABI 编解码，策略、状态和资源留在 core 或 Kotlin

- 决策：`native/android/src/platform/` 下每个桥只把 JNI 整数、数组、Java 对象解码成命名事实，调用 core 的具名 API，再按既有 Kotlin 契约编码结果；不持有 owner、不复制状态、不做会话/媒体决策。
- 原因：JNI 的 token/数组布局是已有 Kotlin 契约，必须逐位保留（未知码、wrapping、越界都维持旧行为），这些解释只应存在一个薄边界；否则平台层会形成第二份状态，恢复、生命周期和焦点判断会分叉。Java 集合的布局属于 DTO 适配器，不能泄漏进公共 core 契约。
- 适用：`native/android/src/platform/session/wired_stack.rs`、`native/android/src/platform/media/buffered.rs`、`native/android/src/platform/protocols/airplay.rs`、`native/android/src/platform`
- 关联：[架构规则](../architecture/rules.md#可执行的架构规则)

## 二、JNI 与 FFI 安全

### JNI 入口先校验边界、失败转 Java 异常，绝不 `panic`

- 决策：所有 `Java_*` 入口在触碰内存前校验长度、数组/指针和 token 形状；参数违约返回既有错误码或抛出具名 Java 异常，不使用 `panic!`/`unwrap()`。
- 原因：release 配置是 `panic=abort`，panic 跨 `extern "system"` 边界会直接终止整个车机进程，而参数违约是平台层可恢复的正常错误。`GetDirectBufferAddress` 对 heap buffer 返回 NULL、jint 长度可能为负，先校验可避免越界写；失败路径还必须保持原输入不变（如 I2C 分配失败不消费数组、copy 越界返回 -1）。
- 适用：`native/android/src/platform/transport/lockdown.rs`、`native/android/src/platform/media/packet.rs`、`native/android/src/platform/protocols/crypto.rs`、`native/android/src/platform/protocols/control_cipher.rs`

### 异常处理分两个方向：自己产生的 pending exception 必须清理，回调抛出的 Throwable 原样保留

- 决策：每次 JNI 调用后把上一次调用留下的 pending exception 打印并清除；而 SDK/宿主回调抛出的 Throwable 不得被 lookup、clear 或替换，只能原样交给 Kotlin。
- 原因：JNI 在存在 pending exception 时后续调用大多无效，接收线程要持续回调 Kotlin，一次宿主异常若不清除，线程之后再也无法调用 Java。反过来，MFi/BAA 回调的异常是 Kotlin 语义的一部分，清理会把真实失败吞成成功，lookup 也可能在 pending 状态下失败。
- 适用：`native/android/src/platform/jvm.rs`、`native/android/src/platform/protocols/auth_setup.rs`、`native/android/src/platform/protocols/control_cipher.rs`

### 不跨宿主/SDK 回调持有 native 锁或可变借用

- 决策：调用 Kotlin/SDK 回调前结束 owner 借用、释放锁；回调只能发布不可变快照或把工作排入队列，回调返回后在锁内重新校验 generation 再提交。
- 原因：Kotlin 回调可以同步 close、pause、setrate 或重新配置同一 owner。若 native 仍持有锁或 `&mut`，会死锁或触发二次借用（panic=abort）；重新校验 generation 可以丢弃属于旧配置的迟到结果，避免它覆盖新配置。
- 适用：`native/android/src/platform/protocols/auth_setup.rs`、`native/android/src/platform/media/renderer.rs`、`native/core/src/media/audio/buffered_state.rs`、`native/core/src/session/airplay/mod.rs`

### JNI 引用按生命周期分层，接收线程必须命名 daemon attach

- 决策：`JavaVM` 在 `JNI_OnLoad` 缓存；全局引用和方法 id 可跨线程复用；local reference 只在本次 native 调用内有效；每个 receiver/feeder 线程 attach 成有名字的 daemon，drop 时 detach。
- 原因：local reference 在 native 方法返回后失效，缓存它会在下次调用崩溃或访问到别的对象；独立 native 线程不 attach 就调用 JNI 会 abort，attach 为 daemon 才不会阻止 JVM 退出，线程名也便于 logcat 定位卡死线程。
- 适用：`native/android/src/platform/jvm.rs`、`native/android/src/platform/stream.rs`、`native/android/src/platform/protocols/bplist.rs`

## 三、生命周期与资源所有权

### socket/fd 归接收线程所有，停止用唤醒而不是 close

- 决策：接收线程持有 Kotlin socket 的 duplicate，停止时用可 poll 的唤醒 fd 打断等待，由本线程关闭自己的副本；替换调用者的 fd 时先原子替换，再退役最后一个 `Control`。
- 原因：close 另一个线程正在 poll 的 fd 是未定义行为，且整数 fd 会被系统复用，poll 可能醒在一个无关的新连接上；UDP 没有可靠唤醒 reader 的 `shutdown`，只能自唤醒。若先退役 `Control` 再替换，析构可能 close 掉已被新连接占用的旧整数。Kotlin 仍拥有 descriptor 时，native 也不能关闭它。
- 适用：`native/android/src/platform/stream.rs`、`native/android/src/platform/transport/ncm_engine.rs`、`native/android/src/platform/media/receiver.rs`

### NCM bulk 传输完成进度未知时，宁可丢包也不重放

- 决策：`usbdevfs` bulk ioctl 的失败只暴露 errno、没有 actual_length；EINTR/超时一律按“进度未知”处理，不推断 0 字节、不重放 NTB、不把该 sequence 复用给下一帧，只有明确完成才交给重组器。
- 原因：EINTR 可能发生在提交前，也可能发生在部分提交后（ECARX 内核行为未确认）。重放 OUT 会让对端收到重复 IP 包并破坏上层 TCP 语义，复用 sequence 还会让对端无法区分“丢包”和“多发”。丢一帧可由 TCP 重传修复，IN 侧仍能通过断链检测恢复；把失败 buffer 当有效数据则会污染重组结果。
- 适用：`native/android/src/platform/transport/ncm_engine.rs`、`native/core/src/transport/ncm/bulk_io.rs`

### 池化 packet 用地址当句柄，引用必须精确 retain/release

- 决策：packet buffer 按池复用，交给 Kotlin 的 handle 就是 `Box<Packet>` 的地址；每个 owner 只释放一次，最后一释放归还池；parked packet 在 free list 时清空池引用。
- 原因：音频/视频每帧都新分配会造成 GC 抖动和延迟尖峰；handle 必须指向不移动的内存，否则 Kotlin 持有的地址失效。`Pool -> free Packet -> Arc<Pool>` 会形成强环永不释放，所以在入池时断开 owner 引用。
- 适用：`native/core/src/media/packet.rs`

### 控制器的生命周期阶段显式化，generation 保留旧 wrapping 语义且拆解后仍执行清理

- 决策：controller 的 lifecycle stage 用命名枚举表达，但码值仍对应旧 `header[2]` 与 `decide` 的 stage；generation 计数用 `i32` wrapping 匹配旧 `bump`。启动门禁只对 open controller 生效，`BeginClose`/`BeginVpnUnbind` 按 teardown 而不是 startup 处理，`BeginClose` 之后的 invalidation 和 cleanup 仍照常执行；attachment generation 独立于 controller run generation。
- 原因：Kotlin 的 `WiredStartWatchdog`/query 直接读这些索引和码值，码值与 14-word header 位布局是 JNI 契约，重排会让平台读到错误阶段。把关闭路径当启动会被门禁拒绝，导致失效和清理不执行、资源泄漏；attachment 若复用 run generation，旧 release 会误伤新一代 attach。
- 适用：`native/core/src/session/controller/mod.rs`、`native/android/src/platform/session/controller.rs`

## 四、协议对端行为约束

### bplist/AirPlay 转换复刻旧 Kotlin 语义，而不是“更正确”的语义

- 决策：集合惰性遍历、未知子树原样保留；`Long`/`Integer`/`BigInteger` 的 unsigned decimal 表示、负值转 unsigned、非 Number 值缺失等规则逐项按旧 Kotlin 实现；reply 里的连接对象以原对象类别跨回对端。
- 原因：对端会发未知类型和未访问子树，必须原样带回，不能提前解析或丢弃。Android 9 的 `BigInteger` 负位行为和 ICU regex 与桌面 JDK 不同，若按桌面行为“修正”，测试通过但车机行为会变；unsigned 语义曾是 Kotlin 以 `BigInteger` 构造的线上值，改类型会让对端解析失败。
- 适用：`native/android/src/platform/protocols/airplay.rs`、`native/android/src/platform/protocols/bplist.rs`、`native/core/src/protocols/bplist/mod.rs`
- 关联：[协议指南](../agent-guides/PROTOCOLS.md)

### AirPlay 控制通道先完整解析再消费，且 AEAD 每帧成功即提交方向状态

- 决策：RTSP 文本帧先借出完整请求，全部物化成功后才消费对应明文；返回 `None` 或解析失败时保留整批输入等待重试。每个方向的 AEAD 操作成功后立刻提交 nonce/counter，即使后续帧失败或平台无法把结果物化成 Java 对象也不回滚；空写入同样产生带长度和 tag 的帧。
- 原因：控制通道是 TCP 字节流，一次读取可能只到半个请求；若先消费再在后续物化失败，`ControlCipher` 的 nonce 已推进但请求丢失，之后所有控制消息都无法解密，只能重连。对端 AEAD 的 nonce 严格单调，回滚已成功解密的一帧会让下一条 nonce 不匹配；空写不是“什么都不发”，线上格式要求长度和认证标签，否则对端计数器与本地错位。
- 适用：`native/core/src/protocols/rtsp/mod.rs`、`native/core/src/protocols/control_cipher/mod.rs`

### AirPlay SETUP 的采集计划与 DataStream key 派生必须字节级保留

- 决策：call/Siri 总是录音；app audio 只在 iPhone 显式要求 `input` 或带 uplink port 时录音；call 采集等 downlink 建立后才开始。DataStream key 的 salt 固定为 US-ASCII `"DataStream-Salt"` 加 unsigned decimal。
- 原因：app audio 强行录音会误占麦克风并触发隐私提示；call 的回声消除需要远端 downlink 音频作为参考，提前采集只会得到无效参考。salt 是 Apple 与旧 Kotlin 共同约定的字节流，少一个字符对端就解不开；非 ASCII 字符当时被替换为 `?`，也必须保持。
- 适用：`native/core/src/protocols/airplay/setup.rs`、`native/android/src/platform/protocols/airplay.rs`

### 配对使用 RFC 3072 位 SRP 群，M5 挂起等待持久化且密钥随请求携带

- 决策：SRP-6a 使用 RFC 5054 附录 A 的 3072 位模数和 g=5；M5 阶段挂起等待平台保存配对，本次的密钥随请求传递，保存回调返回后再完成。M3 即使 agreement 失败也使用最近一次交换的公钥。
- 原因：SRP 群是协议协商的固定参数，RFC 5054 附录 A 选择 3072 位模数，换群会改变 transcript 并与对端不兼容。持久化回调期间平台可能重入并协商新会话，M5 之后再从 owner 读密钥会读到新会话的；密钥必须随请求快照。M3 用最近公钥是为了让失败路径与对端 transcript 保持可复算。
- 适用：`native/core/src/protocols/pair_setup/srp.rs`、`native/core/src/protocols/pair_setup/mod.rs`、`native/core/src/protocols/pair_verify/mod.rs`
- 关联：[协议向量](../PROTOCOL_VECTORS.zh-CN.md)

### crypto 的失败模式必须显式处理：原地擦除、随机半填充、BER 仅外层可 indefinite

- 决策：AEAD 失败后不假设明文 buffer 还可复用；安全随机失败时整块 buffer 丢弃；BER 解析只允许最外层 constructed sequence 使用 indefinite 长度。
- 原因：`ring` 原地认证失败会擦除明文区域，复用会得到被清零的数据；安全随机源失败时 buffer 可能已部分写入，半个随机数若被当成密钥会静默降低强度。内层 indefinite 会让解析器无法在有限输入内确定边界（无限递归/消耗攻击）。
- 适用：`native/core/src/protocols/crypto/mod.rs`

## 五、iAP2、MQTT 与 Lockdown

### iAP2 链路的 marker、同步、延时 ACK 与重传优先级是契约

- 决策：链路层按协议规定的 marker、同步点、delayed ACK 和重传定时器处理；消息类型取 offset 16 的 4 字节字段，而不是 offset 4 的 package kind。
- 原因：iAP2 是有窗口和重传的链路层，priority 决定控制包与数据包的发送顺序；本地把控制包排在数据包后会让对端窗口等待甚至超时。offset 4 的 package kind 与 offset 16 的 message type 含义不同，读错会把控制通道和数据通道混淆。
- 适用：`native/core/src/protocols/iap2_link/mod.rs`、`native/core/src/protocols/data_stream/mod.rs`

### iAP2 artwork 传输把 reservation 与 commit 分离

- 决策：先按 ID 预留传输身份，等平台 buffer 真正创建后才 commit；`clear`/`restore`/`cancel` 会作废尚未 commit 的 reservation，stale commit 不得复活它。
- 原因：JVM 分配失败是常态，若先登记后分配，失败会留下永远等不到数据的槽位；若 cancel 只删 committed 项，之后到达的 Allocation 会把已取消的传输重新建起来。槽位复用还必须靠身份而不是下标，避免旧 commit 命中新 reservation。
- 适用：`native/core/src/protocols/iap2_file_transfer/mod.rs`、`native/android/src/platform/protocols/iap2_file_transfer.rs`

### MQTT 只有成功的 PUBACK 才算 applied，失败只在新连接上重试一次

- 决策：投影发布在收到 successful PUBACK 后才提交 applied 状态；计划成功和 socket 写成功都不算；PUBACK 失败时新建连接重试一次，连接失败则立即停止。
- 原因：DIM 的订阅是否生效由 broker 的 PUBACK 决定，提前提交会让车机在 broker 未应用时显示“已订阅”，重复 commit 还会造成重复订阅和重复 UI。半死连接上重发可能重复投递，所以必须换新连接；无限重试会在 broker 故障时形成风暴。
- 适用：`native/core/src/protocols/mqtt/projection.rs`、`native/android/src/platform/protocols/mqtt.rs`

### Lockdown 的拒绝分类与调用顺序按旧实现保留

- 决策：把 Lockdown 的拒绝文本在 core 分类成结构化 reason code，平台只传 code；保留旧顺序：取消/打开检查先于 XML 编码，即使配对不用 host-id 也先读取它。
- 原因：平台若依赖协议文本判断，文本一旦本地化或被改写就会误判；结构化 code 才能稳定驱动重试/终止。旧 Kotlin 的检查顺序决定错误优先级和日志/超时行为，调换会让同一失败表现为不同恢复路径。
- 适用：`native/core/src/transport/lockdown/flow.rs`、`native/android/src/platform/transport/lockdown.rs`

## 六、媒体队列、时钟与线程模型

### 每路视频一个 feeder 线程，MediaCodec 回调只入队；音频线程使用 `THREAD_PRIORITY_AUDIO`

- 决策：NDK MediaCodec 的异步回调和 receiver 只把工作入队，由 per-pipe feeder 线程在锁外执行所有 input/output 调用；事件由单独 attach 的线程按序投递给 Kotlin。音频接收线程设为 `android.os.Process.THREAD_PRIORITY_AUDIO`。
- 原因：MediaCodec 的 callback 与 codec 在同一 looper，回调里再调 codec 会等待自己而死锁；codec 回调线程也不能直接调 Java。车机的 360° 全景相机会抢占默认优先级线程，音频线程用默认优先级会持续 underrun（#737）。
- 适用：`native/android/src/platform/media/vpipe.rs`、`native/android/src/platform/media/receiver.rs`
- 关联：[媒体指南](../agent-guides/MEDIA.md)

### 播放头按 unsigned 32-bit 处理 wrap 和 reset，flush 后开新的 input epoch

- 决策：AudioTrack/AAudio 的 playback head 当作无符号 32 位位置跨 wrap 记账，reset 与 wrap 分开识别；AAudio 硬件 flush 后丢弃未提交的软件尾巴，并从已提交 PCM 末尾重新开始 input epoch。
- 原因：44.1/48 kHz 下 32 位播放头约 26 小时就会 wrap，把它当 reset 会让 queued sound 变成负数或整段丢弃。AAudio 的硬件计数器在 flush 后仍保留旧值，不重置软件映射会把旧位置算到新数据上。
- 适用：`native/core/src/media/audio/scheduler.rs`、`native/core/src/media/audio/aaudio.rs`

在 Android 9 上，暂停请求返回后 AAudio 可能仍处于 `PAUSING`，立即清空会返回错误码 −895。显式清空时先等待退出 `PAUSING`，再请求清空并确认进入 `FLUSHED`，之后才丢弃软件侧待写数据。两次状态等待各限 250 ms，正常写入不等待这些状态。

### 队列通知在释放队列锁后执行，backlog 恢复一次追到 live edge

- 决策：入队/出队只在锁内改状态，通知 Kotlin 和 worker 放到解锁后；持续 RTP backlog 进入 recovery 后一直追到 live edge，不额外给 grace period，也不重复刷日志。
- 原因：持锁回调 Kotlin 会让 worker/route 在同一把锁上死锁（回调可能暂停或关闭）。按包恢复会在数秒内反复“追—停”，造成音频断续；一次追平才能让延迟回到稳定值，同时保留原有十秒异常限流以免日志风暴。
- 适用：`native/core/src/media/audio/queue.rs`
- 关联：[缓冲音频](../BUFFERED_AUDIO.md)

### 缓冲音乐的接收线程负责关闭 TCP 监听器

Android 9 上，另一线程在 `accept()` 返回前关闭监听器，可能导致系统已创建的连接没有交给应用，留下未释放的文件描述符。103 缓冲流启动时，`BufferedAudioStream` 将监听器一次性交给接收线程。接收线程每 50 ms 检查一次取消状态，在接入成功、取消或异常退出时关闭监听器。启动前取消则由调用方直接关闭。这个超时只用于等待接入，不限制已连接客户端的读取时间。

### AAudio 缺少的能力在 PCM 层补齐，时钟微调沿用车辆标定的 PI 控制器

- 保留 `MediaClockTrim` 的水位目标、采样时机和 ±1.5% 速率限制。AAudio 在 PCM 层应用焦点增益，音乐首次变速时启用 128 抽头、128 相位间隔的 Blackman 窗 sinc 插值，左右声道共享相位。截止频率取奈奎斯特频率的 0.944，在 44.1 和 48 kHz 下兼顾 20 kHz 通带和提速时的抗混叠。
- 两点线性插值在 48 kHz 持续微调时会使 15 kHz 分量衰减约 2.89 dB。新滤波器需要 64 帧历史延迟，48 kHz 下约 1.33 ms。首次变速前单位增益原速直通，只保留成功提交的末尾样本。由直通切入时先积累 64 帧，避免重播。变速后跨块保留相位和历史，即使回到原速也持续滤波到 FLUSH 或关闭，避免跳过排队的样本。FLUSH 丢弃滤波历史及待写数据，保留目标速率。已提交数据的播放头映射仍按提交时的速率计算。
- 适用：`native/core/src/media/audio/aaudio.rs`、`native/core/src/media/audio/clock_trim.rs`

### sampleTime 用 RTP 时钟计数，减 playout latency 且不早于流起点

- 决策：反馈给 iPhone 的 sampleTime 按流的 RTP clock 计数，减掉 playout latency，但下限是流的起点；没有 anchor 时省略位置字段而不是猜一个值。
- 原因：按 Opus 解码率（48 kHz）去计 16 kHz 通话流会让 sampleTime 快 3 倍——20 秒后提前 14.5 秒，远端完全无法理解（#473）。减延迟用于对齐实际播放，但不能把位置推到流开始之前。
- 适用：`native/core/src/media/audio/route.rs`

### 共享输出用 output lease，最后一个 release 才能停止

- 决策：平台为每个被接受的音频/麦克风/屏幕输出登记 lease，身份为 `(engine epoch, kind, stream type, audioType)` 加持有会话；关闭流时释放，只有最后一个 release 才允许停止输出；从未 acquire 过的 release 按“最后一个”处理。
- 原因：多个会话/流会共用同一个 AudioTrack、麦克风或屏幕输出。过去靠扫描 Kotlin session map 推导，清理路径容易漏或重复 stop，重复 stop 会切断仍在使用的输出；epoch 让替换过的引擎从空 lease 开始，旧会话的 release 不会影响新引擎。
- 适用：`native/core/src/media/output_lease.rs`

### 音频 focus 按 phone > assistant > media 排序，被拒请求静音所有通道

- 决策：电话抢占媒体和助手，助手只能加入电话已持有的请求；媒体单独申请 `AUDIOFOCUS_GAIN`；请求被拒后所有通道静音，直到平台报告新的 grant；新活动可以放弃被拒请求并重新申请。
- 原因：车机 AudioManager 同一时刻只 grant 一个焦点，电话必须能打断导航和音乐。若被拒后仍按原音量播放，会和真正持有焦点的通道混音；助手若以 `GAIN_TRANSIENT` 抢占电话，会把通话打断。
- 适用：`native/core/src/media/audio/scheduler.rs`、`native/android/src/platform/media/scheduler.rs`

### Speex 回声消除对不完整帧返回 0，且不改变麦克风字节和流历史

- 决策：每个 handle 只服务一路 mono 采集流；`coplay_speex_process` 在指针缺失或帧不完整时返回 0，不改写麦克风 buffer，也不推进 echo/preprocess 状态。
- 原因：Speex 的 adaptive filter 和 tail 是按帧推进的状态机，喂半帧会让远端参考与采集时间轴错位，之后每一帧的消除结果都不可信；调用方拿到 0 后可以补帧重试，而已经写回的部分结果不会污染采集。
- 适用：`shared/src/main/jni/speex_echo.c`、`shared/src/main/jni/speex_echo.h`、`native/core/src/media/audio/echo.rs`

## 七、Android 平台 API 与构建链

### API 级别走双轨：生产 APK 按 API 28 编译，旧调试机通过运行时符号解析仍能加载

- 决策：Rust/NDK 按 android-28 编译；`shared` 的 `minSdk` 保持 24、`Application.mk` 用 `APP_PLATFORM := android-24`；AAudio（API 26）和 `AMediaCodec_setAsyncNotifyCallback`（API 28）通过 `dlopen`/函数指针在运行时查找。
- 原因：直接链接 API 28 才有的符号会把 `libcarplay_media.so` 的加载下限抬到 28，旧调试机连库都加载不了（AAudio usage/content type 也是 28 才有）。运行时查找让旧机仍能加载，只是对应 pipe 不能启动；生产 APK 仍是 API 28 车机，shared 的 24 只为保留 legacy adapter 回归夹具。
- 适用：`native/android/src/platform/media/aaudio.rs`、`native/android/src/platform/ndk.rs`、`shared/build.gradle`、`shared/src/main/jni/Application.mk`
- 关联：[平台笔记](../ECARX_753_PLATFORM_NOTES.zh-CN.md)

### 工具链版本固定，默认只产出 ARM64

- 决策：构建脚本断言 Android NDK 恰为 `28.2.13676358`、Rust 恰为 `1.97.1`，使用 `aarch64-linux-android28-clang` 等 API 28 编译器；默认 ABI 只有 `arm64-v8a`，ARMv7/x86_64 需显式指定。JDK 与 detekt 版本由 `mise.toml` 统一管理。
- 原因：NDK 的 crt/libc++ 和默认 API level 会改变 .so 依赖的 Android 版本，Rust 的 android target 在编译期固定 API 级别；机器上碰巧存在的其他 NDK/Rust 会产出不可复现、在车机上加载失败的库。生产车机是 ARM64，额外 ABI 只增加包体和更新选择分支，所以只作为显式 opt-in。
- 适用：`scripts/check_rust_android_native.sh`、`shared/build.gradle`、`tools/hermes/quality/run_detekt.sh`
- 关联：[构建指南](../BUILD.md#prepare-rust-android-inputs)

### 每个产物的 JNI 导出集都按完整集合比对：Rust .so 跨 ABI 一致，C prebuilt 与源码一致

- 决策：Rust 构建先扫源码声明生成期望导出集，再与每个 ABI 的实际 `Java_*` 比对，并与 `tools/hermes/portability/android-jni-baseline.txt` 逐字节比较；签入的 C JNI 库校验 ELF class/machine、与 `.c` 源码完全一致的导出集、无历史 fork 符号前缀、SHA-256 与 `NOTICE.md` 一致。
- 原因：只比数量会因“多一个少一个”而漏；声明 diff 和跨 ABI 比较也可能出现“名字和导出一起消失”而同时通过，固定 baseline 是独立的单点契约。C prebuilt 由 `ndk-build` 生成后签入，Gradle 不再编译它，架构或符号错了只有运行期 `UnsatisfiedLinkError`；历史 fork 的 `Java_com_shilapi_xcertplay`/`shihab_diplay` 符号必须不存在，否则错误版本会被加载。
- 适用：`scripts/check_rust_android_native.sh`、`tools/hermes/portability/android-jni-baseline.txt`、`scripts/check_prebuilt_jni_libs.sh`、`shared/src/main/jni/Android.mk`、`shared/src/main/jniLibs/NOTICE.md`
- 关联：[构建指南](../BUILD.md#prepare-rust-android-inputs)

### Rust JNI 实现按 `Java_*` 名称导出，不在运行时动态注册

- 决策：Kotlin `external` 方法的 Rust 实现一律用 `#[no_mangle] pub unsafe extern "system" fn Java_<类>_<方法>` 导出，由运行时按名称绑定；新增或删除导出时同步评审并更新 `tools/hermes/portability/android-jni-baseline.txt`。不在 `create()` 等业务入口里调用 `RegisterNatives`，也不能为了避开基线差异而改用动态注册。唯一例外是给方法加 `@FastNative` 或 `@CriticalNative`：API 28 要求这类方法在 `JNI_OnLoad` 里显式注册，需先扩展 `check:jni` 覆盖注册表再单独评审。已退役的 parked video 入口 `NativeAirPlayNegotiation.remoteControlStream` 与 `NativeAirPlayProtocol.video` 仍保留 Kotlin 声明和 Rust 导出，维持二进制兼容；删除它们属于 ABI 变更，需同步评审基线。
- 原因：`mise run check:jni` 在构建时按导出名比对编译后的 JVM 描述符、参数和 static/instance 接收者，基线逐行固定 ABI。签名错误在 CI 就会失败，不用等到库加载或首次调用。动态注册的方法没有导出符号，这两道检查都看不到它；放在业务入口里还会每次创建 owner 都重复注册，查不到方法时清除异常后跳过，把签名错误推迟成运行时的 `UnsatisfiedLinkError`。Android 官方推荐在 `JNI_OnLoad` 里集中注册并隐藏其余符号，但本库其余导出都按名称绑定，单独给少数方法做注册既不能缩减导出表，又多出一种绑定方式。
- 适用：`native/android/src/platform/**`、`shared/src/main/kotlin/**` 的 `external` 声明、`tools/hermes/portability/jni.rs`、`tools/hermes/portability/android-jni-baseline.txt`
- 关联：[架构规则](../architecture/rules.md)（`dp-jni-signature`）、[Android JNI tips](https://developer.android.com/training/articles/perf-jni#native-libraries)

### 用内容指纹 provenance receipt 绑定 .so，Gradle 只能走唯一 staging 入口

- 决策：每次 native 构建为每个 ABI 生成 `provenance.json`，记录所有构建输入（两 crate 源码/清单、`core/build.rs`、根 `Cargo.lock`、`rust-toolchain.toml`、`.cargo/config.toml`、构建脚本、Gradle staging 脚本、Speex 源）和 `.so` 的 SHA-256；Gradle 每次打包前强制重验并只从生成的 verified JNI 目录取库。重建失败先删除旧 receipt。
- 原因：只跑 Gradle 很容易把上一次的 .so 打进 APK（尤其改了 Rust 却忘了 native 构建）。receipt 把“源码—脚本—库字节”绑定，缺失、过期或字节不符都在打包前失败并提示重建；不用 git revision 是因为 dirty tree 和源码归档也必须遵守同一契约。若失败重建保留旧 receipt，它会继续为旧产物背书。
- 适用：`tools/hermes/artifacts/native_inputs.rs`、`shared/rust-android-inputs.gradle`、`gradle/native-core-tests.gradle`
- 关联：[构建指南](../BUILD.md#prepare-rust-android-inputs)

### Gradle 的 JVM 测试单独编译 host 版 `libcarplay_media`

- 决策：`prepareHostCoreForTests` 在测试前用 `cargo build --locked -p carplay-android --lib` 产出 host 共享库，并把 Rust 源、Cargo 清单/锁文件、`rust-toolchain.toml`、`.cargo/config*`、Speex 源声明为 task inputs。
- 原因：JVM 单测跑在 host JVM，不能加载 Android ABI 的 .so，必须另编 host 库；输入声明保证改了任何 Rust 或 C 源都会触发重编，否则测试可能静默跑在旧库上。Android APK 仍只消费已校验的 ABI 产物，两条路径互不污染。
- 适用：`gradle/native-core-tests.gradle`

### libopus 的 CMake 探测按静态库进行；C JNI 源用 ndk-build 且重建路径必须是 ASCII

- 决策：`android-toolchain.cmake` 设置 `CMAKE_TRY_COMPILE_TARGET_TYPE STATIC_LIBRARY`；`shared/src/main/jni` 的 C 库用 ndk-build 重建后签入 `jniLibs`，重建目录路径只允许 ASCII。
- 原因：libopus 只产出静态库，CMake 默认 probe 会尝试链接可执行文件，需要 API 级别的 crt object，部分 host 上这些对象缺失会让整个 `libopus_sys` 构建失败。NDK 自带的 GNU make 处理不了非 ASCII 路径，路径里一个中文字符就会让重建失败且难以定位。
- 适用：`native/cmake/android-toolchain.cmake`、`shared/build.gradle`、`shared/src/main/jni/Android.mk`

### APK 内 dex 与 .so 压缩存放，安装时解压
- 决策：`app` 打开 `packaging.dex.useLegacyPackaging` 和 `packaging.jniLibs.useLegacyPackaging`，`classes.dex` 与 JNI 库以 deflate 存放，清单中 `extractNativeLibs=true`。打包时去掉 `kotlin/**` 内建元数据和 AndroidX 的 `META-INF/*.version` 标记。大于 8 KB 的扁平示意图和桌面组件预览图用无损 WebP，`raw/ic_car_home.png` 仍为 PNG。
- 原因：下载包大小以 APK 为准。v10 正式包 7.2 MB 中，未压缩的 dex（2.9 MB）和 `libcarplay_media.so`（2.3 MB）占 72%，压缩后两者约 2.4 MB，整包降到 4.24 MB。Android 9 在安装时把 .so 解压到 `lib/arm64`、把 dex 编译进 oat，运行时不再读取 APK 里的这两项。2026-12-05 在 OP3car／API 28 台架上，同一代码的未压缩包和压缩包各安装两轮、每轮冷启动 6 次，首帧耗时分布重叠（0.50–0.80 s 与 0.50–0.74 s），没有测出代价。安装后多出解压的 .so（2.3 MB）和 vdex 中的 dex 副本（2.6 MB），扣除 APK 缩小的 2.8 MB，存储净增约 2.1 MB。`ic_car_home` 的原始字节会作为 PNG 图标发给 iPhone，所以不改格式。Kotlin 内建元数据只供 `kotlin-reflect` 使用，CoPlay 生产代码不依赖它。
- 适用：`app/build.gradle.kts`、`app/src/main/res/drawable-*nodpi/`
- 关联：[应用决策：更新后编译为 speed](app.zh-CN.md#更新后由-app-自己把代码编译为-speed)

## 八、测试与脚本护栏

### Android Lint 门禁与基线

- app 和 shared 的 Debug 与 Release 采用同一组 Lint 错误规则，覆盖格式参数、缺失和多余的翻译、向量栅格化开销、动态广播接收器标志和未使用资源。规则 ID 由根 `build.gradle.kts` 声明。向量限制控制绘制成本，API 版本兼容由 `NewApi` 等检查覆盖。
- `UseKtx` 关闭以保留平台适配代码现有写法。`ChromeOsAbiSupport` 关闭，因为 app 的 ABI 拆分只交付车机 ABI，不面向 ChromeOS。app 和 shared 基线保留仍命中的历史条目。确认需要抑制时，只对对应表达式、局部声明或最小封装抑制具体规则，依据记录在决策文档或平台笔记。 [注释策略](../DECISIONS.zh-CN.md#注释策略)
- `mise run lint:android` 验证三个模块的两个变体。源码 APK 构建检查 app 和 shared 的 Debug，签名发布检查三个模块的 Release。用 [Hermes 基线审计](../../tools/hermes/README.md) 复核两种变体的存量条目。

| 规则 | 适用位置与依据 |
| --- | --- |
| `UnspecifiedRegisterReceiverFlag` | `EcarxLauncherStartup`、`EcarxDayNight`、`EcarxKeyBroadcasts` 和 `EcarxSwKeyIntercept` 接收 ECARX 或车机高德应用发出的广播，Android 13 起明确使用 `RECEIVER_EXPORTED`，先前版本调用旧重载。 [753 广播接口](../ECARX_753_PLATFORM_NOTES.zh-CN.md#3-使用的厂商接口与系统面) |
| `UnspecifiedRegisterReceiverFlag` | `IphoneUsbHost` 的 USB 连接通知来自系统。USB 权限结果由 `UsbPermissionBroadcast` 单独注册，Android 13 起使用 `RECEIVER_NOT_EXPORTED`，旧重载验证发送方的签名权限，结果 Intent 限定到本应用包。 |
| `UnspecifiedRegisterReceiverFlag` | `CarPlayControllerUsbServiceTest` 在 Android 9 测试环境原样转发旧重载，保留对接收器及签名权限路径的测试。`EcarxVoiceTakeoverTest` 在同一 API 级别注册模拟车机语音键的接收器。 |
| `PrivateApi` | `EcarxDayNight` 和 `EcarxVehicleSignalProbe` 使用 753 固件提供的车辆属性接口，连接失败时跳过该数据源。`EcarxVehicleSpeedSource` 在能力和 `CAR_POWERTRAIN` 权限满足时读取车机属性，释放时按原接口注销监听并容错。`EcarxDimApi` 的仪表导航管理器也由 753 固件提供，接口缺失时返回明确失败。 [753 固件接口与权限](../ECARX_753_PLATFORM_NOTES.zh-CN.md#3-使用的厂商接口与系统面) |
| `PrivateApi` | `LocalOnlyHotspotRadioInfo` 在 Android 13 起探测可选热点回调，反射失败会记录信道观测不可用。 |
| `MissingPermission` | `CarPlayController.accessoryBluetoothMac` 的本机 MAC 读取依赖平台签名权限。拒绝访问或返回占位地址时，按现有顺序从安全设置或 AirPlay 配置选取地址。 [平台权限](../ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md#2-平台签名与-adb-权限不能排成同一条大小关系) |
| `StaticFieldLeak` | `CarPlayBackgroundSession` 的 `laneVisionCapture`、`nightFollower` 和 `CarPlayNightSync.shared` 只持有由 `applicationContext` 创建的对象，不引用 Activity 或 View。 |
| `ApplySharedPref` | `AppCompilation.ensure` 调用 `performDexOptMode` 前用 `commit` 同步写入尝试次数。编译期间进程被结束时，这次尝试仍计入 3 次上限。 [安装后编译](app.zh-CN.md#更新后由-app-自己把代码编译为-speed) |
| `DiscouragedApi` | `NavigationWidget.views` 按名称读取 `ecarx.naviservice` 的原厂卡片背景。该资源属于其他包，没有编译期 ID，缺失时使用 `widget_factory_fallback`。 |
| `UsableSpace` | `LaneMaterialStore` 用 `usableSpace` 判断是否保留 1 GiB，不把系统可清理的缓存算作可写空间，与设置页的提示一致。 |
| `ViewConstructor` | `HomeKit.IdlePanel` 只在代码中按调色板和文案构造，不从布局 XML 实例化。 |
| `UnusedAttribute` | 清单的 `localeConfig`、两个导航小组件的 `previewLayout`，以及大号小组件的 `targetCellWidth`、`targetCellHeight`，供更高 Android 版本的系统和启动器读取，API 28 车机忽略这些属性。 |
| `Overdraw` | 三个导航小组件布局由启动器的宿主视图绘制。`overlay_picture_slider_row` 是图片面板中的一行。它们都不直接绘制在 `Theme.CoPlay` 的窗口背景上。 |
| `NestedWeights` | 小组件受 RemoteViews 限制只能用 `LinearLayout` 按权重分配路口文字与插图宽度，仅在数据更新时测量。 |
| `PluralsCandidate` | `lane_samples_evicted` 的英文 “replaced”“skipped” 不随数量变化。 |

### 测试 JVM 默认单 fork + 4g heap，CI 才提高 fork 数

- 决策：`Test` 任务默认 `maxParallelForks=1`，`TEST_FORKS` 环境变量大于 1 时才并行；shared 的测试堆默认 4g（可用 `SHARED_TEST_MAX_HEAP` 覆盖），app 固定 4g。
- 原因：Robolectric 每个测试类有独立 classloader sandbox，单 fork 能复用 SDK/资源配置、Android 资源表和覆盖率数据，省掉重复启动；但 live 数据即使 Full GC 后也会耗尽 Gradle 默认 512m，必须给 4g 余量。fork 是独立进程，CI 提高 fork 数安全且能缩短长套件，本地保持单 fork 避免额外启动开销。
- 适用：`gradle/native-core-tests.gradle`、`shared/build.gradle`
- 关联：[测试清单](../TESTING.md)

### 凭据容器和私钥块不得进入公共树

- 决策：CI 用 `git ls-files` 全量扫描，拒绝 `.pk8`/`.p7b`/`.pem`/`.key`/`.p12`/`.pfx`/`.jks`/`.keystore`/`.apk`/`.aab` 及 `.private` 目录，并用正则拦截裸私钥块；签名和 MFi 身份只从显式本地输入进入构建。
- 原因：仓库是公开的，任何一次提交都会把密钥留在历史里，事后删除和轮换代价极高，所以必须在提交入口而不是工作区扫描。签名/身份文件属于授权物料，不应随源码分发；普通 CI 构建不含 key，仍能编译。
- 适用：`tools/hermes/source/mod.rs`

### test-watchdog 用私有 session/进程组和分级超时，只终止自己的构建

- 决策：每次用 `--no-daemon` 的单次 Gradle daemon，借助私有 init script 记录 build JVM PID；只接受“launcher session 或 daemon 自身 session”两种布局，超时后只 `killpg` 自己的进程组，并按 startup/no-progress/total 三类阈值收集线程栈、daemon 日志和进程树。
- 原因：CI 可能并行跑多个 Gradle/daemon，按进程名或全局 kill 会误杀别人的构建；Gradle 可能把 daemon detach 到新 session，不记录 PID 就无法安全停止。卡死（尤其 Robolectric/attach）没有线程栈和日志就无法定位，所以证据收集必须自动且限时（jcmd 5 秒、SIGQUIT 兜底）。
- 适用：`scripts/test-watchdog.sh`、`tools/hermes/diagnostics/watchdog.rs`

### 配对向量由独立参考实现生成并固定种子

- 决策：Hermes 的 pair-transcripts example 使用独立密码库和已签入的 SRP golden，保留固定种子和标识，输出 byte-exact 的 `.properties` 期望值，并明确声明不派生自 Rust/Kotlin 生产代码。
- 原因：用被测实现生成期望值只能证明“自己和自己一致”，无法发现 wire 层偏差。独立实现 + 固定种子既能逐字节对照，又能复现；SRP 值来自独立重算的 golden 文件，避免把生产实现的口径带进测试。
- 适用：`tools/hermes/fixtures/pair_transcripts.rs`、`native/core/src/protocols/pair_verify/tests.rs`
- 关联：[协议向量](../PROTOCOL_VECTORS.zh-CN.md)

### 安装与取证脚本必须自证成功且不改变现场

- 决策：`install_android_packages.sh` 在 sdkmanager 返回后逐个复查 `package.xml` 是否存在；Hermes 的 logcat 采集器 只连接用户给的 ADB transport、读取现有 logcat，不重启 adbd、不改日志开关、不控制 app，manifest 只记录时间戳不记录消息内容。
- 原因：sdkmanager 在 license 被拒时可能仍以 0 退出，不复查会让后续构建以“缺 SDK”的怪异方式失败。取证工具若重启 adbd 或改 logcat 缓冲区会破坏现场；日志正文可能含用户数据，只落时间戳才能在不泄漏隐私的前提下判断采集是否有 gap。
- 适用：`scripts/install_android_packages.sh`、`tools/hermes/diagnostics/logcat.rs`
