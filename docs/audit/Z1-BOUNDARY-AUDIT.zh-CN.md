# Z1 边界审计（拆 crate 前的集成验收）

审计日期：2026-11-25。分支：`coplay`。源码基准：`6650659308754b6cf6fbcb29199e11517b1c6471`。

**结论：Z1 尚未通过。** JNI 类型、target_os、核心反向引用 platform 的源码扫描已清零，但 OS 边界及公开契约仍有反例；当前 Cargo 装配也不是独立无 JNI 核心。可先推进边界/API 准备，不能把 portability 棘轮通过等同于 C1 可直接切换。

## 范围与取证约定

- 核心范围：`native/src/**/*.rs` 排除 `native/src/platform/**`，**包含测试和注释**。共 196 个 Rust 文件，其中核心 113、platform 83。
- 仅执行只读搜索/文件读取/git 查询、允许的 portability 脚本和离线 Cargo metadata。Node 仅用于读取、计数及汇总命令退出码。未构建、未运行 Gradle/测试套件、未联网、未执行 git 写命令或设备操作。
- 本次只新建本报告。初始工作区已有 ` M docs/TESTING.md`，numstat 为 `3 1 docs/TESTING.md`；未修改它。
- 判定依据：`docs/ARCHITECTURE.zh-CN.md:43`（最终验收）、`:50`（具名值/独立编译）、`:54`（平台 → 核心）、`:62`（资源归属）、`:63`（OS I/O/等待）、`:78`（封装/禁止兼容重导出）、`:80`（禁止整数伪装）。已读取相关 owner 指南与当前验收矩阵；历史设备通过不计入本轮。
- 【已通过】仅限该项证据覆盖范围；【违规】有直接反例；【风险】是拆分耦合或门禁缺口；【未决】需要后续设计、编译或运行验证。
- 以下 `core_rg` 只是复核命令缩写；实际执行的是相同展开参数。rg 无命中退出 1，stderr 为空；这与执行错误不同。

~~~bash
core_rg() {
  rg "$@" native/src -g '*.rs' -g '!**/platform/**'
}
git branch --show-current
git rev-parse HEAD
git status --porcelain=v1
git diff --numstat -- docs/TESTING.md
~~~

输出：`coplay`、上述 HEAD、初始仅 TESTING.md 改动。报告写入前再次核对，HEAD 和原有改动相同。

## 九项结论

| 项 | 结论 | 关键结果 |
| --- | --- | --- |
| 1. allowlist / 棘轮 | 【已通过】 | allowlist 0 字节/0 行；脚本退出 0，债务 0。 |
| 2. 核心零 JNI 类型 | 【已通过】 | 扩展 JNI 类型扫描 0 行/0 文件。 |
| 3. 核心零 target_os | 【已通过】 | 直接词、单行及跨行 cfg/cfg_attr 均 0。 |
| 4. 核心 → platform | 【已通过】 | crate::platform / super::platform 含空白变体均 0。 |
| 5. 核心 OS I/O | 【违规】 | NCM errno、队列定时等待、通过 ring 主动读取 OS 熵。 |
| 6. Java/NDK 资源伪装 | 【已通过】（静态范围） | 未发现对象/资源 handle 改成整数后保留于核心；已追踪主要资源来源。 |
| 7. 可见性 / 对外契约 | 【违规】 | public API 暴露容器、裸指针、状态数组与能力位布局。 |
| 8. Cargo / build.rs | 【风险】【未决】 | 单 crate，JNI 为外部必选依赖，无自定义 feature；独立核心尚无编译证据。 |
| 9. C1 文件预算 | 【风险】【未决】 | platform 文本命中 80，实际核心引用 73；77 个核心文件含 pub(crate)。 |

## 1. allowlist 与 portability 棘轮

~~~bash
wc -c -l config/portability/core-portability-allowlist.txt
bash scripts/check_core_portability.sh
~~~

实际输出（退出 0）：

~~~text
0 0
portability: core debt files=0 (jni outside platform=0, cfg outside platform=0)
portability ratchet ok
~~~

allowlist 是真正空文件，不是仅剩注释。`scripts/check_core_portability.sh:23`、`:26` 仅搜 `jni_sys|JNIEnv` 与单行 `cfg\([^)]*target_os`；`:34`、`:36` 比较 allowlist；`:44` 输出计数，`:60` 返回状态。

**【已通过】本项；【风险 R1】门禁范围有限。** 第 5、7 项反例不会触发该脚本。跨行 cfg、更多 JNI 类型、反向引用、OS 行为、公开契约仍须独立审查。

## 2. 核心零 JNI 类型

~~~bash
core_rg -n 'jni_sys|JNIEnv|\bj(byteArray|object|long|class|intArray|value|boolean|byte|char|short|int|float|double|string|objectArray|longArray|booleanArray|floatArray|doubleArray|throwable|methodID|fieldID|weak|size|array)\b|JavaVM|GlobalRef|LocalRef'
core_rg -n 'NewGlobalRef|DeleteGlobalRef|NewLocalRef|DeleteLocalRef|JNI_|Java_|ANativeWindow|AMediaCodec|AAudioStream|jlong|jobject'
~~~

输出：

~~~text
JNI-expanded: exit=1, lines=0, files=0, stderr=""
JNI-NDK-tokens: exit=0, lines=1, files=1
native/src/lib.rs:4:// JNI references are opaque handles that the JVM checks; only the JVM calls the Java_* entry points.
~~~

最后一行是去掉原文反引号后的注释摘录，不是 JNI 类型或调用。实际绑定在 `native/src/platform/jvm.rs:5`、`:25`。

**【已通过】核心源码无所查 JNI 类型。** 不代表依赖图无 JNI 或独立编译已通过，见第 8 项。

## 3. 核心零 target_os（包括跨行）

~~~bash
core_rg -n 'target_os'
core_rg -n 'cfg\(target_os'
core_rg -nU '#\s*\[\s*cfg(?:_attr)?\s*\([\s\S]*?target_os[\s\S]*?\)\s*\]'
~~~

实际三条均：`exit=1, lines=0, files=0, stderr=""`。直接词搜索同时覆盖 cfg!、cfg_attr、字符串、注释和跨行属性中的该标识符。

对照：`native/src/platform/mod.rs:12` 为 Android NDK cfg，`:14` 为 Android/Linux stream cfg，均在平台目录内。

**【已通过】零命中。** 第三方依赖自己的 cfg 不属于该源码范围，另见第 8 项。

## 4. 核心 → platform 引用

~~~bash
core_rg -n '(crate|super)\s*::\s*platform'
core_rg -n 'extern\s+crate|pub\s+use|#\[path'
nl -ba native/src/lib.rs
~~~

两条搜索均 `exit=1, lines=0, files=0, stderr=""`；没有反向引用需要逐一列出，也未发现兼容重导出/路径别名。

`native/src/lib.rs:7`–`:12` 仍装配六个 namespace，`:8` 为 `pub mod platform;`。这是当前单 crate 装配，不是业务 owner 调用平台；`docs/ARCHITECTURE.zh-CN.md:56` 明确保留当前装配并要求拆 crate 时更新。

**【已通过】引用方向扫描。** 当前根入口仍含平台，不是独立核心构建，计入第 8、9 项。

## 5. 核心内 OS I/O

### 命令、命中与分类

~~~bash
core_rg -n 'libc::|std::os::|\bnix\b|socket|\bopen\s*\(|ioctl|clock_gettime|SystemClock|std::net|std::fs|std::time|Instant::now|SystemTime::now|thread::sleep|File::|TcpStream|UdpSocket|RawFd|OwnedFd'
core_rg -n 'Condvar|\.wait\(|wait_timeout|thread::|SystemRandom|SecureRandom|\.fill\('
nl -ba native/src/transport/ncm/bulk_io.rs
nl -ba native/src/media/audio/queue.rs
nl -ba native/src/protocols/crypto/mod.rs
nl -ba native/src/protocols/pair_setup/srp.rs
~~~

第一条输出 `exit=0, lines=52, files=16, stderr=""`，完整 52 行见附录 A。补查等待/随机数避免遗漏库封装的 OS 服务。

| 编号 | 文件:行号与结果 | 结论及最小修复建议 |
| --- | --- | --- |
| V1 | `native/src/transport/ncm/bulk_io.rs:9` 引入 std::io；`:34`、`:90` 按 libc::ETIMEDOUT 判断；`:18`、`:54` 接受 io::Result 回调，`:27`、`:70` 调用。平台 `native/src/platform/transport/ncm_engine.rs:194`、`:333` 注入 bulk，真实 ioctl 在 `:50`。 | 【违规】核心仍理解 OS errno，并承接 OS 完成/重试语义。**不是核心直接调用 ioctl**。由平台一次性归一化具名完成结果，核心保留 IN/OUT 策略、sequence 与丢弃决策；实际提交、等待、取消留平台。不要把 NCM 编解码整块搬走或重写 wire。 |
| V2 | `native/src/media/audio/queue.rs:134`、`:136` 持有 Condvar；`:228` poll 在 `:232` 调用 wait_timeout_while，`:234` 构造时长。平台调用点 `native/src/platform/media/queue.rs:86`。 | 【违规】核心执行真实定时等待。平台负责等待/唤醒协调，核心保留队列及非阻塞决策，保持 close、锁和队列操作的既有原子关系，不复制状态。Mutex/Arc 本身不据此判违规。 |
| V3 | `native/src/protocols/crypto/mod.rs:21`–`:24` 的 random32 调用 SystemRandom::fill；`native/src/protocols/pair_setup/srp.rs:80`–`:85` 自行生成 salt/private。生产调用在 pair_verify/mod.rs:46、auth_setup/mod.rs:65、pair_setup/mod.rs:49。 | 【违规】核心通过库主动取得 OS 熵，违反只消费平台值的严格边界。平台提供安全随机值/窄能力，核心保留密码运算和握手；复用 handle_with_rng/from_secret，保持取随机数时机及失败语义，不降低随机数安全性。 |

V3 以本机缓存的实际依赖源码确认，未联网：

~~~bash
nl -ba /Users/zhaojianyun/.cargo/registry/src/index.crates.io-1949cf8c6b5b557f/ring-0.17.14/src/rand.rs | sed -n '92,107p;162,166p'
~~~

输出证据：rand.rs:92 说明来自 OS；:104 说明首次 fill 可能阻塞；:165 调用 `getrandom::getrandom(dest)`。

其余候选的逐文件分类（路径相对 native/src；完整命中行见附录 A）：

| 文件 | 行号 | 判断 |
| --- | --- | --- |
| media/audio/buffered.rs；media/audio/receiver.rs；media/video/receiver.rs | 112；1、107；2、68 | AEAD open / socket 归属注释。 |
| protocols/crypto/mod.rs、tests.rs | 176；21、24 | 解密 open 方法/测试；随机数另按 V3。 |
| protocols/pair_verify/mod.rs、tests.rs；protocols/pair_setup/mod.rs、tests.rs | 121、56；100、49 | 解密方法及测试。 |
| protocols/data_stream/mod.rs | 1、51、95、235 | socket 注释、解密和测试。 |
| protocols/mqtt/mod.rs | 24 | 诊断字符串 socketTimeouts。 |
| session/playback/mod.rs | 355、533、534 | 纯状态 open 与测试。 |
| session/wireless_recovery.rs | 2 | 平台执行 socket 的说明。 |
| transport/usbmux/tcp.rs | 251 | 测试名称 closed_socket。 |
| transport/ncm/bulk_io.rs | 53；104 后各 libc 行 | ioctl 是注释；104 后是测试错误注入。生产 errno 反例为 34、90。 |
| media/audio/queue.rs | 366、371 | 测试 recv_timeout；生产等待另见 V2。 |

补查的 thread::spawn：packet.rs:256 位于 :165 的测试模块；queue.rs:361 位于 :304 的测试模块，不判生产线程违规。uplink.rs:84 的 DatagramSink 由 platform/media/uplink.rs:11 的 UdpDatagram 实现，平台 :18 执行 send_to；这是既有注入边界。

**【违规】不满足核心零 OS 行为。** 未发现核心直接打开 socket/FD、调用 ioctl/clock_gettime/SystemClock；这不抵消 V1–V3。

## 6. Java / NDK 资源整数伪装

~~~bash
core_rg -n 'as\s+(usize|u64|i64)'
core_rg -nU '(?s)\b(?:jobject|jlong|handle|ptr|pointer|global_ref|local_ref)\s*(?:\.[A-Za-z_0-9]+\s*)?as\s+(?:usize|u64|i64)'
core_rg -n '\*mut|\*const|from_raw|into_raw|transmute'
core_rg -n '\b(handle|global_ref|local_ref|jvm|java_vm|surface|window)\s*:'
~~~

第一条输出：518 个命中行、74 个文件（不是 518 个资源句柄，也不是表达式总数）。第二条含跨行搜索：`exit=1, lines=0, files=0, stderr=""`。沿指针存储和转换来源核对：

| 对象 | 文件:行号与来源 | 判断 |
| --- | --- | --- |
| PacketHandle | `native/src/media/packet.rs:30` 为 *mut Packet；`:126`–`:127` 来源 Rust Box::into_raw；`:148` 回收。平台 `native/src/platform/media/packet.rs:11`、`:20` 在 JNI jlong 与它之间转换。 | Rust 自有包内存，不是 jobject/NDK 地址改名；其 API 安全契约另见第 7 项。 |
| 捕获 Java echo source | `native/src/platform/media/capture.rs:16`–`:20` 持 jobject；`:66`–`:73` 取回 Rust echo Arc 并单独保留 Java global ref。核心 capture.rs:59–67 只有 DSP/样本/SharedReference；echo.rs:147 定义 Arc<Mutex<EchoReference>>。 | Java 身份和引用寿命仍在平台。 |
| NDK codec/window | `native/src/platform/media/vpipe.rs:29`–`:36` 持 *mut AMediaCodec / *mut ANativeWindow；核心 vpipe.rs:78–108 为帧、计数、状态和 buffer slot 队列。 | 未把 NDK 对象地址换成整数留在核心；slot 是调度值，不是对象指针，具名化仍需审查。 |
| Speex / Opus | 核心 capture.rs:27 的私有 Speex(*mut c_void) 来自 :30 的 coplay_speex_create；uplink.rs:57、:92 为 OpusEncoder；renderer/mod.rs:83 为 OpusDecoder。 | 平台无关 C DSP/软件 codec 状态，不是 Java/NDK 伪装，不应为清零指针误搬 DSP。 |
| AAudio write 参数 | 核心 aaudio.rs:203、:227 的 *const c_void 来自 :207 的 Vec、:238 的输入切片。 | PCM 数据视图，不是 AAudioStream。跨 crate 安全契约列 R2。 |
| artwork image: i64 | 核心 artwork_queue.rs:25、:35 保存 token。`mobile/src/main/kotlin/run/jianyun/coplay/NowPlayingArtworkQueue.kt:30` Map 持真实图片，`:96`–`:100` 用核心返回的 token 入表，`:113`–`:143` 在平台执行保留/释放。 | token 不是 JVM 引用强转；核心缓存策略与平台图片寿命分工明确。 |

上表中省略的 Rust 前缀分别是 native/src/media/audio/、native/src/media/video/ 和 native/src/session/playback/。主要追踪命令：

~~~bash
nl -ba native/src/platform/media/capture.rs | sed -n '14,76p'
nl -ba native/src/platform/media/vpipe.rs | sed -n '14,49p'
nl -ba native/src/media/packet.rs | sed -n '20,35p;125,149p'
rg -n 'imageToken|images|applyRetention' mobile/src/main/kotlin/run/jianyun/coplay/NowPlayingArtworkQueue.kt
~~~

**【已通过】静态搜索与资源来源追踪未发现改名伪装。** 不把词法搜索称为形式化证明，也不由此推断所有裸指针都适合公开。

## 7. 可见性、数组和位布局

~~~bash
core_rg -n '^\s*pub struct|^\s*pub (unsafe )?fn|^\s*pub [A-Za-z_][A-Za-z_0-9]*:'
core_rg -n '\*mut|\*const'
nl -ba native/src/media/audio/queue.rs
nl -ba native/src/media/video/selection.rs
nl -ba native/src/platform/media/selection.rs | sed -n '25,63p'
~~~

附录 B 只读汇总：49 个 pub struct、241 个 pub fn/pub unsafe fn 词法候选；77 个核心文件含 pub(crate)。**不是 241 个全部 crate 外可达 API**，还需检查类型和祖先模块可见性。

以下入口沿 `native/src/lib.rs:7`、`native/src/media/mod.rs:3`/:6/:7/:8 与 audio/video mod.rs 的 pub mod 链确认为 crate 外可达：

| 编号 | 文件:行号 / 输出证据 | 判断与最小修复 |
| --- | --- | --- |
| V4 | `native/src/media/packet.rs:89`：`pub fn spare(&mut self) -> *mut u8`；`:99` public unsafe set_len；Packet 字段在 :20 仍私有。 | 【违规】公开裸内存写入/长度承诺。收敛受限初始化/写入接口；必须保留的 unsafe 零拷贝端口需明确独立契约。 |
| V5 | `native/src/media/audio/queue.rs:37`–`:43`：`pub struct AudioQueue { pub packets: VecDeque<AudioPacket>, ... }`。 | 【违规】外部可绕过 push/recover 改容器，脱离 newest/拥塞等私有状态。收回容器可见性，以队列操作或只读视图服务调用者。 |
| V6 | queue.rs:224：`event() -> Option<[i64;3]>`，:202/:214 用 [1,...]/[2,...]；:287：`close() -> [i64;5]`。platform/media/queue.rs:111–114 直接复制 event。 | 【违规】业务事件/统计依赖下标/tag。核心返回具名 enum/Stats，平台维持 JNI 数组 ABI。 |
| V6 | `native/src/media/stats.rs:336`：`VideoInputStats::take() -> [i64;8]`，:316–332 解释各下标。 | 【违规】统计布局外泄；使用具名快照。 |
| V6 | `native/src/media/audio/scheduler.rs:174`：`buffer_plan(...) -> [i32;2]`，:184 为 capacity/start。 | 【违规】返回具名计划，平台转换。 |
| V6 | `native/src/media/video/selection.rs:4`–`:8`：select_decoder 接收 &[i32]，解释 bit 1/2；:11–17 的 probe 返回 deadline/interval 数组。平台 selection.rs:34–41 直接传 flags，:60 直接复制 probe。 | 【违规】能力位布局未在边界转具名值；收敛能力/探测结果类型，原 JNI 编码留平台。 |

不能误报或整体放宽：

- `native/src/protocols/crypto/mod.rs:28` 的 KeyPair 有具名 private/public 字节内容；`native/src/transport/ncm/mod.rs:36`、`:62` 为 wire 编解码。密钥字节/协议载荷不等于业务数组违规。
- `native/src/session/playback/artwork_queue.rs:27` 是 **pub(crate) struct**；:52 的 pub encode、:179 的 pub event、:287 的 pub snapshot 目前不能仅据 pub fn 认定 crate 外可达。它们的 Vec<i64>/数组契约是 **【风险 R2】**，不能为拆 crate 整体升为 pub。
- uplink.rs:57 的 voice_encoder 返回裸 Opus 指针但为 pub(crate)；aaudio.rs:224 的 write、packet.rs:30 的 PacketHandle、vpipe.rs:78 的 State 同样需逐接口处理。不能公开全部字段以消除编译错误。
- 窄契约留在所属 owner，不加 root 兼容重导出、万能工具层或第二套核心状态。

**【违规】抽查已证明公开边界未收敛；不宣称穷举了全部 public API 的语义。**

## 8. Cargo、build.rs 与 vendored 源

### Cargo 声明和 metadata

~~~bash
nl -ba native/Cargo.toml
nl -ba native/build.rs
nl -ba native/src/lib.rs
MISE_OFFLINE=true mise exec -- cargo metadata \
  --manifest-path native/Cargo.toml --no-deps --format-version 1 --offline --locked
~~~

metadata 退出 0。长 JSON 经只读 Node JSON.parse 提取后，实际输出摘要：

~~~text
packages = ["carplay-media"]
workspace_members = [".../native#carplay-media@0.1.0"]
features = {}
targets:
  carplay_media: kind=["cdylib","rlib"], src_path=.../native/src/lib.rs
  build-script-build: kind=["custom-build"], src_path=.../native/build.rs
resolve = null
all direct dependencies: optional=false, target=null
all sources: registry+https://github.com/rust-lang/crates.io-index
~~~

resolve=null 来自 --no-deps 的范围，不是完整传递依赖图已审计。没有可以关闭 JNI 的自定义 feature；--no-default-features 也不删除必选依赖。

| 依赖 | manifest 要求 | 默认 feature / 显式 feature | 归属 |
| --- | --- | --- | --- |
| jni-sys | 0.3 | 开 / 无 | 平台，外部 registry 包，非本地 src/platform 模块。 |
| libc | 0.2 | 开 / 无 | 平台 OS 绑定；核心 NCM 仍有 V1。 |
| libopus_sys | =0.3.3 | 开（该包默认列表为空） / bundled, static | 软件音频；核心和平台 Opus JNI 都直接使用，需明确窄 API。 |
| ring | 0.17 | 开 / 无 | 核心密码学；OS 随机入口见 V3。 |
| curve25519-dalek | =5.0.0 | 关 / 无 | 核心密码学。 |
| num-bigint | =0.5.1 | 关 / std | 核心 SRP。 |
| aes | =0.8.4 | 关 / 无 | 核心密码学。 |
| ctr | =0.9.2 | 关 / 无 | 核心密码学。 |
| cc（build） | 1 | 开 / 无 | Speex 构建 owner。 |

证据：native/Cargo.toml:11–22。Rust 路径名 jni_sys 对应 Cargo 包 jni-sys；`native/Cargo.lock:177` 锁为 0.3.1，:182 引用 0.4.1；:186、:195 记录 0.4.1 及宏包。platform/jvm.rs:5 是消费者，没有本地 jni_sys 模块替代。

### Speex / Opus 编译边界

~~~bash
rg --files shared/src/main/jni
nl -ba shared/src/main/jni/Android.mk
nl -ba shared/src/main/jni/speexdsp/README.md
nl -ba shared/src/main/jni/speex_echo.c
rg -n 'speex|Opus|libopus|ring' docs/THIRD_PARTY_NOTICES.md
~~~

| 项 | 文件:行号与结果 |
| --- | --- |
| Speex 源归属 | `shared/src/main/jni/speexdsp/README.md:3`–`:8`：SpeexDSP 1.2.1 vendored 子集，浮点/KISS FFT，有 COPYING。`docs/THIRD_PARTY_NOTICES.md:166`、`:175` 区分第三方 DSP 与项目 bridge。 |
| native/build.rs | :2 使用 ../shared/src/main/jni；:3–5 声明 rerun-if-changed；:8–15 配 include、FLOATING_POINT、USE_KISS_FFT、EXPORT、opt_level(2)，编译 speex_echo.c；:16–24 加入 mdf/preprocess/fftwrap/kiss_fft/kiss_fftr/filterbank 六个 C 文件；:26 编译静态 coplay_speex。无 JNI 生成或联网代码。 |
| Speex bridge | `shared/src/main/jni/speex_echo.c:2`–`:7` 仅 DSP/标准 C 头；:9 存 DSP/scratch；:27 创建、:77 处理、:16 销毁。目录名 jni 不代表 bridge 使用 JNI。核心 capture.rs:27、:53 的私有 Speex/Drop 持有它。 |
| 其他 C JNI | `shared/src/main/jni/Android.mk:6`–`:13` 构建 coplay_i2c/local_hotspot_radio；不在 native/build.rs 的 Speex 编译清单。 |
| Opus 源归属 | Cargo.toml:14 bundled+static；Cargo.lock:211 锁 libopus_sys 0.3.3。vendored 源位于外部 crate 的 opus/；本仓库无 native/vendor 目录。 |
| Opus 使用 | 核心 renderer/mod.rs:3、uplink.rs:11；平台 media/uplink.rs:8 也直接调用。是软件 codec，不是 Android NDK MediaCodec。 |

仅读取本机缓存，没有执行第三方 build.rs：

~~~bash
nl -ba /Users/zhaojianyun/.cargo/registry/src/index.crates.io-1949cf8c6b5b557f/libopus_sys-0.3.3/Cargo.toml | sed -n '18,28p;52,80p'
nl -ba /Users/zhaojianyun/.cargo/registry/src/index.crates.io-1949cf8c6b5b557f/libopus_sys-0.3.3/build.rs | sed -n '37,73p;104,126p;214,234p'
~~~

结果：Cargo.toml:27 包含 opus/**；:52 列 bundled/static，generate_binding 可选且本项目未启用。build.rs:57 用 CMake，:65 配静态库，:109 编译，:120 发链接指令；:231 选择 bundled；:226 还调用 macOS Homebrew 搜索。依赖构建本身存在平台逻辑，不计入第 3 项，但不能推断任意新 OS 都无需配置。

### 能否不带 JNI 单独描述核心

**源码上可划定候选，当前 Cargo 声明上尚不成立。** 候选核心为 media/protocols/session/transport/vehicle 五个 namespace，加密码学、软件 Opus 和 Speex 构建；平台 crate 依赖核心、jni-sys/libc，持现有平台 namespace 和 cdylib 导出。当前唯一 lib.rs 无条件装配 platform，manifest 必选 JNI。

**【风险 R3】** Speex 构建不能仅留在平台 crate，让核心靠最终 app 偶然补齐符号；独立核心链接/测试也要取得 DSP。移动包目录须修正 source/rerun-if-changed 相对路径，避免两个 crate 重复编译同一 bridge，保留参数与许可归属。

**【未决 U1】** 未创建独立核心 manifest，未运行独立编译/链接或完整依赖图验证。--no-deps metadata 只证明现有声明可解析。

**【未决 U2】** 本轮未验证 Android 9 / ARM64、JNI ABI、资源寿命和设备运行；源码分离不构成这些验收证据。

## 9. C1 文件预算

### 统计命令与结果

~~~bash
rg -l 'crate::' native/src/platform -g '*.rs' | sort
rg -l 'crate::' native/src/platform -g '*.rs' | wc -l
~~~

实际计数 **80**。附录 B 排除整行 // 注释，并区分平台内部与五个核心 namespace：

| 范围 | .rs 总数 | crate:: 文本命中 | 有代码引用 | 有核心代码引用 |
| --- | ---: | ---: | ---: | ---: |
| media | 25 | 25 | 24 | 24 |
| protocols | 18 | 18 | 17 | 17 |
| session | 17 | 17 | 16 | 16 |
| transport | 6 | 6 | 5 | 4 |
| vehicle | 13 | 13 | 12 | 12 |
| platform 根下 4 文件 | 4 | 1 | 1 | 0 |
| 合计 | **83** | **80** | **75** | **73** |

五个领域 mod.rs 仅注释命中；stream.rs 仅平台引用；transport/ncm.rs 的核心引用仅在首行注释，代码引用平台。jvm.rs、ndk.rs、platform/mod.rs 无 crate:: 文本。包含 tests 和各 cfg 分支，未按宿主目标裁剪。

### 全部 80 个文件

路径前缀均为 `native/src/platform/`。首列是首个文本命中，分类另给首个核心代码行号。

| 文件:首行 | 分类 |
| --- | --- |
| `media/aac.rs:1` | 核心代码 :1 |
| `media/aaudio.rs:4` | 核心代码 :4 |
| `media/buffered.rs:3` | 核心代码 :3 |
| `media/capture.rs:3` | 核心代码 :3 |
| `media/clock_trim.rs:1` | 核心代码 :1 |
| `media/codec.rs:2` | 核心代码 :2 |
| `media/echo.rs:1` | 核心代码 :1 |
| `media/flow.rs:1` | 核心代码 :1 |
| `media/health.rs:1` | 核心代码 :1 |
| `media/mod.rs:1` | 仅注释 |
| `media/output_lease.rs:1` | 核心代码 :1 |
| `media/pacing.rs:2` | 核心代码 :2 |
| `media/packet.rs:1` | 核心代码 :1 |
| `media/packetizer.rs:1` | 核心代码 :1 |
| `media/queue.rs:2` | 核心代码 :2 |
| `media/receiver.rs:7` | 核心代码 :7 |
| `media/renderer.rs:2` | 核心代码 :2 |
| `media/route.rs:3` | 核心代码 :3 |
| `media/routing.rs:1` | 核心代码 :1 |
| `media/scheduler.rs:1` | 核心代码 :1 |
| `media/selection.rs:1` | 核心代码 :1 |
| `media/selection_configuration.rs:1` | 核心代码 :1 |
| `media/stats.rs:3` | 核心代码 :3 |
| `media/uplink.rs:2` | 核心代码 :2 |
| `media/vpipe.rs:14` | 核心代码 :14 |
| `protocols/airplay.rs:5` | 核心代码 :5 |
| `protocols/auth_setup.rs:3` | 核心代码 :3 |
| `protocols/bplist.rs:3` | 核心代码 :3 |
| `protocols/control_cipher.rs:5` | 核心代码 :5 |
| `protocols/crypto.rs:5` | 核心代码 :5 |
| `protocols/data_stream.rs:1` | 核心代码 :1 |
| `protocols/iap2_body.rs:3` | 核心代码 :3 |
| `protocols/iap2_csm.rs:2` | 核心代码 :2 |
| `protocols/iap2_file_transfer.rs:1` | 核心代码 :1 |
| `protocols/iap2_link.rs:3` | 核心代码 :3 |
| `protocols/iap2_wire.rs:2` | 核心代码 :2 |
| `protocols/iap_stream_queue.rs:1` | 核心代码 :1 |
| `protocols/mod.rs:1` | 仅注释 |
| `protocols/mqtt.rs:1` | 核心代码 :1 |
| `protocols/pair_setup.rs:3` | 核心代码 :3 |
| `protocols/pair_verify.rs:3` | 核心代码 :3 |
| `protocols/rtsp.rs:5` | 核心代码 :6 |
| `protocols/timing.rs:2` | 核心代码 :2 |
| `session/airplay.rs:2` | 核心代码 :4 |
| `session/bt_profile_guard.rs:1` | 核心代码 :1 |
| `session/cluster_content.rs:3` | 核心代码 :3 |
| `session/connection_recovery.rs:1` | 核心代码 :1 |
| `session/control_deadline.rs:1` | 核心代码 :1 |
| `session/controller.rs:1` | 核心代码 :1 |
| `session/hotspot_recovery.rs:3` | 核心代码 :3 |
| `session/iap2_handshake.rs:1` | 核心代码 :1 |
| `session/mod.rs:1` | 仅注释 |
| `session/network_address.rs:3` | 核心代码 :3 |
| `session/p2p_startup.rs:3` | 核心代码 :3 |
| `session/playback.rs:1` | 核心代码 :1 |
| `session/report_subscription.rs:1` | 核心代码 :1 |
| `session/watchdog.rs:1` | 核心代码 :1 |
| `session/wired_stack.rs:4` | 核心代码 :4 |
| `session/wireless_recovery.rs:1` | 核心代码 :1 |
| `session/wireless_state.rs:1` | 核心代码 :1 |
| `stream.rs:4` | 仅平台代码（可能另含核心注释） |
| `transport/lockdown.rs:2` | 核心代码 :4 |
| `transport/mod.rs:1` | 仅注释 |
| `transport/ncm.rs:1` | 仅平台代码（可能另含核心注释） |
| `transport/ncm_engine.rs:6` | 核心代码 :9 |
| `transport/ncm_host_test.rs:2` | 核心代码 :2 |
| `transport/usbmux.rs:3` | 核心代码 :3 |
| `vehicle/cluster_arrow.rs:3` | 核心代码 :3 |
| `vehicle/day_night.rs:3` | 核心代码 :3 |
| `vehicle/hid.rs:1` | 核心代码 :1 |
| `vehicle/hud.rs:2` | 核心代码 :2 |
| `vehicle/identification.rs:1` | 核心代码 :2 |
| `vehicle/lane_icon.rs:3` | 核心代码 :3 |
| `vehicle/location.rs:2` | 核心代码 :2 |
| `vehicle/mod.rs:1` | 仅注释 |
| `vehicle/route_guidance.rs:2` | 核心代码 :2 |
| `vehicle/touch_slots.rs:1` | 核心代码 :2 |
| `vehicle/vehicle_speed.rs:1` | 核心代码 :2 |
| `vehicle/vehicle_status.rs:1` | 核心代码 :2 |
| `vehicle/wheel_keys.rs:1` | 核心代码 :1 |

### 改动规模估算

- **确定调用方：73 个 platform Rust 文件**需要按新 crate/API 改写，不是 80 个全局替换；不计搬迁。
- **可见性候选：77 个核心文件**含 pub(crate)，并非全都必改。实际修改取决于平台所用符号及父模块。例：platform/media/vpipe.rs:17 引用内部 State/Route；platform/media/capture.rs:3 引用内部 Capture；platform/transport/ncm_engine.rs:9 引用内部 bulk_io。
- **装配/门禁约 12–22 文件**：现有/新增 Cargo manifest、入口、lockfile、build.rs，portability/native 脚本，架构规则/fixtures/path 测试，mise/构建入口与指南。具体候选包括 native/Cargo.toml、native/Cargo.lock、native/src/lib.rs、native/build.rs、scripts/check_core_portability.sh、scripts/check_rust_android_native.sh、config/architecture/rules/rust-crate-root.yml、config/architecture/tests/rust-crate-root.yml、config/architecture/rules/rust-module-path.yml、scripts/test_architecture_paths.mjs、mise.toml、AGENTS.md、docs/ARCHITECTURE.zh-CN.md。这是布局相关估算，尚无精确 diff。
- **机械接线约 85–95 文件，加核心契约修改子集**；按上述 77 个候选保守预留约到 162–172，仍不含新测试、全部路径迁移和其他 public 契约修复，不能当工程总上限。
- 若采用常规 core/src + platform/src 物理归档，113 个核心和 83 个平台文件都可能迁移。新增/删除/搬迁均须计入每批；不能把 import 数当全部成本。

### ≤12 文件/批的准备建议

预算含源码、测试、配置和文档全部路径。先在当前单 crate 内按 owner 形成可验收批，实际 diff 超预算即继续拆分。

| 准备批 | 内容 | 文件预算 |
| --- | --- | ---: |
| P1 | NCM 具名完成结果：bulk_io、ncm_engine、同 owner 测试/指南，保留 wire | 2–6 |
| P2 | queue 等待边界：核心、平台及必要调用方、关闭/唤醒契约 | 4–10 |
| P3a | crypto 随机入口与平台适配 | 2–6 |
| P3b/c/d | 分别处理 pair_verify、pair_setup/SRP、auth_setup 随机传入及测试 | 每批 3–8 |
| P4 系列 | queue/stats/scheduler/selection 分批具名输出，平台保留旧 JNI ABI | 每批 2–6 |
| P5 系列 | 单 owner 的未来公开面，包括 Packet/AAudio/DSP，禁止整批放宽字段 | 每批 3–10 |
| C1-S | manifest/入口/DSP 构建准备，真实新增/搬迁计数 | 每批 ≤10 |
| C1-G | portability/架构路径/fixtures/指南，超预算再拆 | 每批 ≤12 |

73 个调用方可按下列**审阅批**组织（完整清单，路径相对 platform）。它们不等于已证明能逐批编译、独立合并的实现批。

| 审阅批 | 数量 | 文件 |
| --- | ---: | --- |
| C1-I1 | 12 | `media/aac.rs`、`media/aaudio.rs`、`media/buffered.rs`、`media/capture.rs`、`media/clock_trim.rs`、`media/codec.rs`、`media/echo.rs`、`media/flow.rs`、`media/health.rs`、`media/output_lease.rs`、`media/pacing.rs`、`media/packet.rs` |
| C1-I2 | 12 | `media/packetizer.rs`、`media/queue.rs`、`media/receiver.rs`、`media/renderer.rs`、`media/route.rs`、`media/routing.rs`、`media/scheduler.rs`、`media/selection.rs`、`media/selection_configuration.rs`、`media/stats.rs`、`media/uplink.rs`、`media/vpipe.rs` |
| C1-I3 | 12 | `protocols/airplay.rs`、`protocols/auth_setup.rs`、`protocols/bplist.rs`、`protocols/control_cipher.rs`、`protocols/crypto.rs`、`protocols/data_stream.rs`、`protocols/iap2_body.rs`、`protocols/iap2_csm.rs`、`protocols/iap2_file_transfer.rs`、`protocols/iap2_link.rs`、`protocols/iap2_wire.rs`、`protocols/iap_stream_queue.rs` |
| C1-I4 | 12 | `protocols/mqtt.rs`、`protocols/pair_setup.rs`、`protocols/pair_verify.rs`、`protocols/rtsp.rs`、`protocols/timing.rs`、`session/airplay.rs`、`session/bt_profile_guard.rs`、`session/cluster_content.rs`、`session/connection_recovery.rs`、`session/control_deadline.rs`、`session/controller.rs`、`session/hotspot_recovery.rs` |
| C1-I5 | 12 | `session/iap2_handshake.rs`、`session/network_address.rs`、`session/p2p_startup.rs`、`session/playback.rs`、`session/report_subscription.rs`、`session/watchdog.rs`、`session/wired_stack.rs`、`session/wireless_recovery.rs`、`session/wireless_state.rs`、`transport/lockdown.rs`、`transport/ncm_engine.rs`、`transport/ncm_host_test.rs` |
| C1-I6 | 12 | `transport/usbmux.rs`、`vehicle/cluster_arrow.rs`、`vehicle/day_night.rs`、`vehicle/hid.rs`、`vehicle/hud.rs`、`vehicle/identification.rs`、`vehicle/lane_icon.rs`、`vehicle/location.rs`、`vehicle/route_guidance.rs`、`vehicle/touch_slots.rs`、`vehicle/vehicle_speed.rs`、`vehicle/vehicle_status.rs` |
| C1-I7 | 1 | `vehicle/wheel_keys.rs` |

### 阻塞点

1. **U3：≤12 文件且每批独立可编译的激活方案未验证。** 73 个调用方使用当前 crate 根路径。核心变为依赖后，未切换者失去路径或可见性；不能用 root 兼容重导出、#[path] 或复制核心过渡。如果 ≤12 指审阅/提交片段，可以在同一集成分支分批组织，完整接线后验收；如果指每批独立绿灯合并，C1 激活仍阻塞，不能承诺上面七批自然可编译。
2. **R2：pub(crate) 不跨 crate。** 必须先按真实调用收敛，不能把整个 owner/字段提升为 pub。
3. **R3：构建/链接。** Speex 归属、相对路径、Opus 双侧使用、Cargo 包/库名和最终 libcarplay_media.so 需一起核对。
4. **R4：门禁路径。** config/architecture/rules/rust-crate-root.yml:4、:15–17 依赖旧入口；rust-module-path.yml:4、scripts/test_architecture_paths.mjs:15 依赖 native/src；check_core_portability.sh:24/:27 固定目录；check_rust_android_native.sh:90–93 从旧树提取 JNI 符号。漏更新会导致假通过。
5. **U2：ABI/设备。** JNI 基线仅保护导出名字集合，不验证参数和时序。C1 后还需按授权执行独立核心编译、architecture、定向测试、Android ARM64/JNI 及组合验收；本次均未执行。
6. **R5：依赖目标支持。** ring、libopus/CMake、cc/Speex 有自己的目标和工具链要求。零 target_os 不证明换 OS 时核心源码/构建声明都零 diff。

## 违规、风险、未决清单

| 编号 | 事项 | 最小后续动作 |
| --- | --- | --- |
| 违规 V1 | NCM errno/OS 完成语义留核心 | 平台归一化完成结果，保留核心策略。 |
| 违规 V2 | 核心 Condvar 定时等待 | 平台协调等待/唤醒，核心保持队列状态。 |
| 违规 V3 | 核心主动取 OS 熵 | 注入安全随机值或窄能力。 |
| 违规 V4 | public Packet 裸指针写入接口 | 收敛初始化/写入及 unsafe 契约。 |
| 违规 V5 | public AudioQueue::packets | 私有容器，通过队列操作访问。 |
| 违规 V6 | public 数组、tag、flags 业务布局 | 核心具名值，平台保留 JNI 编码。 |
| 风险 R1 | 棘轮覆盖不等于全部边界验收 | 后续补窄门禁，不扩大 allowlist。 |
| 风险 R2 | 77 个 pub(crate) 文件及内部裸指针/数组接口 | 逐 owner 形成未来公开面。 |
| 风险 R3 | DSP 与单 crate 构建/链接耦合 | 明确构建归属、单次链接及路径。 |
| 风险 R4 | 规则/脚本依赖原源码路径 | 同步更新范围与 fixtures。 |
| 风险 R5 | 第三方目标支持未证明 | 后续目标构建与移植 diff 验证。 |
| 未决 U1 | 独立无 JNI 核心编译/链接 | 独立 manifest 验收，不以禁用默认 feature 代替。 |
| 未决 U2 | 当前组合 Android/JNI/设备行为 | 后续按验收矩阵执行并登记。 |
| 未决 U3 | ≤12 且每批独立绿灯的切换方式 | 先修边界，区分审阅批与原子集成。 |

## 附录 A：OS 广搜原始 52 行

~~~text
native/src/session/playback/mod.rs:355:    pub(crate) fn open(&mut self) -> i64 {
native/src/session/playback/mod.rs:533:        let first = state.open();
native/src/session/playback/mod.rs:534:        let second = state.open();
native/src/session/wireless_recovery.rs:2://! Android supplies cause-chain type facts and executes validation, sockets, logging and sleeps.
native/src/media/audio/buffered.rs:112:    let plain = key.open(nonce, &aad, &mut wire[RTP_HEADER_LEN..length - NONCE_LEN])?;
native/src/media/audio/queue.rs:234:                    std::time::Duration::from_millis(timeout_ms as u64),
native/src/media/audio/queue.rs:366:            .recv_timeout(std::time::Duration::from_secs(5))
native/src/media/audio/queue.rs:371:            .recv_timeout(std::time::Duration::from_secs(5))
native/src/media/audio/receiver.rs:1://! RTP audio packet validation, decryption and delivery policy. The platform owns the socket,
native/src/media/audio/receiver.rs:107:            let opened = key.open(
native/src/media/video/receiver.rs:2://! socket reads and consumes events synchronously, preserving configuration/frame ordering.
native/src/media/video/receiver.rs:68:                    .open(counter_nonce(self.counter), header, packet.bytes_mut());
native/src/protocols/pair_verify/tests.rs:56:        .open(*b"\0\0\0\0PV-Msg02", &[], &mut sealed)
native/src/protocols/data_stream/mod.rs:1://! Type-130 iAP tunnel / video-settings protocol owners. Actual sockets stay on Android.
native/src/protocols/data_stream/mod.rs:51:        // settings counters belong to the channel and are never reset by accepting a socket.
native/src/protocols/data_stream/mod.rs:95:                let plain = key.open(nonce, &aad, sealed).ok_or(Error::Tag)?;
native/src/protocols/data_stream/mod.rs:235:                .open(counter_nonce(u64::MAX), &[32, 0], &mut sealed),
native/src/protocols/pair_verify/mod.rs:121:        let Some(length) = cipher.open(*b"\0\0\0\0PV-Msg03", &[], &mut sealed) else {
native/src/protocols/crypto/tests.rs:21:    assert_eq!(opener.open(counter_nonce(3), b"hdr", &mut good), Some(13));
native/src/protocols/crypto/tests.rs:24:    assert_eq!(opener.open(counter_nonce(3), b"hdr", &mut data), None);
native/src/protocols/crypto/mod.rs:176:    pub fn open(&self, nonce: [u8; 12], aad: &[u8], sealed: &mut [u8]) -> Option<usize> {
native/src/protocols/mqtt/mod.rs:24:    format!("connectAttempts={} connections={} reconnects={} connectFailures={} publishAttempts={} pubacks={} publishFailures={} pubackTimeouts={} subacks={} subscriptionsAccepted={} subscriptionsRejected={} unexpectedDisconnects={} socketTimeouts={}",
native/src/protocols/pair_setup/mod.rs:100:        let Some(length) = cipher.open(*b"\0\0\0\0PS-Msg05", &[], &mut sealed) else {
native/src/protocols/pair_setup/tests.rs:49:        .open(*b"\0\0\0\0PS-Msg06", &[], &mut encrypted)
native/src/transport/ncm/bulk_io.rs:34:            Err(error) if error.raw_os_error() == Some(libc::ETIMEDOUT) => continue,
native/src/transport/ncm/bulk_io.rs:53:/// synchronous ioctl may finish during stop; these checks do not promise atomic kernel cancellation.
native/src/transport/ncm/bulk_io.rs:90:        Err(error) if error.raw_os_error() == Some(libc::ETIMEDOUT) => {
native/src/transport/ncm/bulk_io.rs:130:                            Err(io::Error::from_raw_os_error(libc::EINTR))
native/src/transport/ncm/bulk_io.rs:154:                libc::EAGAIN,
native/src/transport/ncm/bulk_io.rs:155:                libc::ETIMEDOUT,
native/src/transport/ncm/bulk_io.rs:156:                libc::ENODEV,
native/src/transport/ncm/bulk_io.rs:157:                libc::ESHUTDOWN,
native/src/transport/ncm/bulk_io.rs:158:                libc::EPIPE,
native/src/transport/ncm/bulk_io.rs:159:                libc::EIO,
native/src/transport/ncm/bulk_io.rs:238:                Err(libc::EINTR),
native/src/transport/ncm/bulk_io.rs:239:                Err(libc::EAGAIN),
native/src/transport/ncm/bulk_io.rs:240:                Err(libc::ETIMEDOUT),
native/src/transport/ncm/bulk_io.rs:241:                Err(libc::ENODEV),
native/src/transport/ncm/bulk_io.rs:280:            Err(libc::EINTR),
native/src/transport/ncm/bulk_io.rs:281:            Err(libc::ETIMEDOUT),
native/src/transport/ncm/bulk_io.rs:282:            Err(libc::EINTR),
native/src/transport/ncm/bulk_io.rs:311:            libc::EAGAIN,
native/src/transport/ncm/bulk_io.rs:312:            libc::ENODEV,
native/src/transport/ncm/bulk_io.rs:313:            libc::ESHUTDOWN,
native/src/transport/ncm/bulk_io.rs:314:            libc::EPIPE,
native/src/transport/ncm/bulk_io.rs:315:            libc::EIO,
native/src/transport/ncm/bulk_io.rs:341:            Err(libc::EINTR),
native/src/transport/ncm/bulk_io.rs:342:            Err(libc::ETIMEDOUT),
native/src/transport/ncm/bulk_io.rs:343:            Err(libc::EAGAIN),
native/src/transport/ncm/bulk_io.rs:344:            Err(libc::ENODEV),
native/src/transport/ncm/bulk_io.rs:367:        for errno in [libc::EINTR, libc::ETIMEDOUT] {
native/src/transport/usbmux/tcp.rs:251:    fn reset_keeps_priority_and_pending_connect_cannot_reopen_a_closed_socket() {
~~~

## 附录 B：只读统计复核脚本

不写文件、不编译。注释分类只过滤整行 //，不是完整 Rust 解析器；80 项关键差额已读取实际内容确认，公开接口另检查祖先可见性和调用方。

~~~bash
MISE_OFFLINE=true mise exec -- node <<'JS'
const fs = require('fs');
const walk = p => fs.readdirSync(p, {withFileTypes:true}).flatMap(e =>
  e.isDirectory() ? walk(p + '/' + e.name) :
  e.name.endsWith('.rs') ? [p + '/' + e.name] : []);
const all = walk('native/src');
const platform = all.filter(p => p.startsWith('native/src/platform/'));
const core = all.filter(p => !p.startsWith('native/src/platform/'));
console.log({all:all.length, core:core.length, platform:platform.length});
let raw = 0, code = 0, coreRefs = 0, privateFiles = 0, pubFns = 0, pubStructs = 0;
for (const p of platform.sort()) {
  const hits = fs.readFileSync(p, 'utf8').split('\n')
    .map((s, i) => [s, i + 1]).filter(([s]) => s.includes('crate::'));
  if (!hits.length) continue;
  raw++;
  const actual = hits.filter(([s]) => !s.trimStart().startsWith('//'));
  const refs = actual.filter(([s]) => /crate::(media|protocols|session|transport|vehicle)\b/.test(s));
  code += actual.length > 0;
  coreRefs += refs.length > 0;
  console.log(p + ':' + hits[0][1], {
    code:actual.length, core:refs.length, firstCore:refs[0]?.[1]
  });
}
for (const p of core) {
  const s = fs.readFileSync(p, 'utf8');
  privateFiles += /pub\(crate\)/.test(s);
  pubFns += (s.match(/\bpub (?:unsafe )?fn\b/g) || []).length;
  pubStructs += (s.match(/\bpub struct\b/g) || []).length;
  for (const m of s.matchAll(/\bpub (?:unsafe )?fn\s+[^\{]+\{/g)) {
    if (/\*(mut|const)|\[(i64|i32|u64|u32|f64|f32|bool);|Vec<(i64|i32|u64|u32)>/.test(m[0]))
      console.log(p + ':' + s.slice(0, m.index).split('\n').length, m[0].replace(/\s+/g, ' '));
  }
}
console.log({raw, code, coreRefs, privateFiles, pubFns, pubStructs});
JS
~~~

实际汇总：

~~~text
all=196 core=113 platform=83
raw=80 code=75 coreRefs=73
privateFiles=77 pubFns=241 pubStructs=49
~~~

本报告没有实施任何修复。后续动作均为建议，不是本次已完成或已通过的验证。
