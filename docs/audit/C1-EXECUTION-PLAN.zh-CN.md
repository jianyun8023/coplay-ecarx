# C1 执行计划：独立核心与 Android 平台 crate

> **历史计划**　下文保留 `019b120a` 时的拆分设计、文件预算与拟执行命令。编写时仅做规划。单 crate 路径和 `test:python` 等旧任务仅供追溯。

查当时的执行情况见[媒体准备记录](C1-MEDIA-PREPARATION-RESULTS.zh-CN.md)。查当前依赖与检查方式见[Rust 工作区](../architecture/rust-core.md#61-库与构建)、[Hermes](../../tools/hermes/README.md)和[构建任务](../BUILD.md#mise-tasks)。

## 0. 基准、结论与执行前提

- 取证日期：2026-11-25；分支 `coplay`；HEAD `019b120a22bfa2da59dded401cb98f885b3dc6d8`。
- 工作区已有 `docs/TESTING.md` 修改（3 行新增、1 行删除），本轮不触碰；后续 C1 也不把它混入提交或回滚。
- 已读取根 `AGENTS.md`、架构所有权和可移植性不变量、Z1 全部相关结论（尤其第 8、9、10 节）、四份领域指南、Cargo/build/Gradle/mise/CI/门禁入口，以及实际平台调用点。Z1 第 10 节的 PASS 覆盖此前 V1–V6 修复，不能用第 9 节的旧数量代替当前取证。
- 选定结构：`native/` 是虚拟 workspace；`native/core` 是 `carplay-core`，只生成 rlib；`native/android` 是 `carplay-android`，库名仍为 `carplay_media`，生成 cdylib + rlib。依赖只有 **Android → core**。
- 当前 197 个 Rust 文件 = 五个核心目录 112 + 平台目录 84 + 根入口 1。Z1 的“核心 113”包含旧根入口，不是要搬迁 113 个领域文件。
- 当前平台中：`crate::` 原始命中文件 80，排除整行 `//` 注释后的代码命中文件 75，引用五个核心 namespace 的文件 **73**。核心含 `pub(crate)` 的文件为 **81**，这不是 81 个文件一律改 `pub` 的授权。
- 当前 Android 声明（排除 `ncm_host_test.rs`）为 **598 个 `Java_*`**；基线是这 598 个名字 + `JNI_OnLoad`。本轮复核的是源码/基线文本，没有重新构建或读取新产物。

**两项必须如实保留的执行边界：**

1. ≤12 文件按下面的准备批、审阅批执行。核心/平台物理激活必须整组接通后才能合并；不能承诺每个搬迁片段独立编译。若要求“每次合并也 ≤12 路径且每次都绿”，当前方案受 Z1 U3 阻塞，需另行设计，不能靠兼容重导出、`#[path]`、复制核心或临时空模块绕过。
2. 本计划把“libc 只在平台 crate”落实为**本项目源码直接使用和直接依赖声明仅在平台**。核心依赖闭包仍可能含 libc：现有 lock 的 ring/getrandom/cpufeatures 已有该依赖，缓存中的 ring manifest 明列 ARM Android/Linux 和 Apple 的 libc 条件依赖。若用户要求连第三方传递依赖也无 libc，保留当前密码库的方案不满足，必须先处理该阻塞；不暗中换密码库。JNI 则要求核心实际依赖闭包也为零，不只查直接声明。

本轮未联网、未执行 Cargo 构建/测试、Gradle、完整构建或 git 写命令。以下依赖机制来自仓库和本机已缓存的依赖源码阅读；最终链接和跨 OS 结论须由实施阶段验证。

## 1. 目标布局与完整 manifest

```text
native/
├── Cargo.toml                    # 虚拟 workspace、唯一生产 release profile
├── Cargo.lock                    # 两个生产包共用；保留第三方锁定版本
├── rust-toolchain.toml           # 保留 Rust 1.97.1，不添加 Android 自动安装要求
├── .gitignore                    # target/ 保留
├── build.sh                      # 仍是 Android 低层构建入口
├── cmake/android-toolchain.cmake # 仍由 build.sh 给 libopus 使用
├── core/
│   ├── Cargo.toml
│   ├── build.rs                  # 唯一 Speex 编译 owner
│   ├── src/
│   │   ├── lib.rs                # 只声明下面五个 namespace
│   │   ├── protocols/           # 34 个现有 .rs，包含原单元测试
│   │   ├── session/             # 21
│   │   ├── media/               # 35（audio/video/packet/stats 等）
│   │   ├── vehicle/             # 13
│   │   └── transport/           # 9；含 NCM 策略，绝不搬走正常 wire 编解码
│   └── tests/core_contract.rs   # 准备阶段建立的 crate 外契约测试迁入
├── android/
│   ├── Cargo.toml
│   └── src/
│       ├── lib.rs               # 只声明 pub mod platform;
│       └── platform/            # 84 个现有 .rs 原层级迁入
│           ├── mod.rs
│           ├── jvm.rs
│           ├── ndk.rs
│           ├── stream.rs
│           ├── protocols/      # 19（含 secure_random）
│           ├── session/        # 17
│           ├── media/          # 25
│           ├── vehicle/        # 13
│           └── transport/      # 6（含 host-only NCM JNI）
└── platform-smoke/              # 最后独立新增，不是生产 workspace 成员
    ├── Cargo.toml               # 自有空 [workspace]，path 依赖 ../core
    ├── Cargo.lock               # 独立证明闭包不含 JNI
    └── src/lib.rs               # 非 Android 平台适配及其测试

shared/src/main/jni/{speex_echo.c,speex_echo.h,speexdsp/**}
shared/src/test/resources/{pair-setup-transcript.properties,
                          pair-verify-transcript.properties,
                          pairsetup-srp-golden.properties}
# 这些现有跨语言共享输入保持原位，不复制、不改内容和许可。
```

独立的含义是：core 能在仓库检出中仅靠 host Rust/C/CMake 工具链构建、链接、测试，不依赖 Android crate、JVM、SDK 或 NDK。它仍读取仓库已有的共享 C 源和测试向量；本轮不扩展为可单独上传 registry 的自包含源包。

### 1.1 `native/Cargo.toml`（workspace）

```toml
[workspace]
members = ["core", "android"]
default-members = ["core"]
exclude = ["platform-smoke"]
resolver = "2"

[profile.release]
opt-level = 3
lto = true
codegen-units = 1
panic = "abort"
strip = true
```

保留当前 edition 2021 对应的 resolver 行为，不随目录搬迁升级 edition。选择 `default-members = ["core"]` 使默认 host 核心命令不会误建 JNI；所有 Android 和 host-JNI 调用必须显式选择 `-p carplay-android`。profile 只放 workspace 根；成员中重复放置会被忽略。

### 1.2 `native/core/Cargo.toml`（完整目标内容）

```toml
[package]
name = "carplay-core"
version = "0.1.0"
edition = "2021"
publish = false
build = "build.rs"

[lib]
name = "carplay_core"
path = "src/lib.rs"
crate-type = ["rlib"]

[features]
default = []

[dependencies]
libopus_sys = { version = "=0.3.3", features = ["bundled", "static"] }
ring = "0.17"
curve25519-dalek = { version = "=5.0.0", default-features = false }
num-bigint = { version = "=0.5.1", default-features = false, features = ["std"] }
aes = { version = "=0.8.4", default-features = false }
ctr = { version = "=0.9.2", default-features = false }

[build-dependencies]
cc = "1"
```

无 `[target.*.dependencies]`、无 JNI feature、无 Android feature、无 platform 依赖、无 dev-dependencies。不得用关闭默认 feature 或跳过 DSP 测试来制造“独立核心”。共享向量仍用于原有完整配对测试。

### 1.3 `native/android/Cargo.toml`（完整目标内容）

```toml
[package]
name = "carplay-android"
version = "0.1.0"
edition = "2021"
publish = false
build = false

[lib]
name = "carplay_media"
path = "src/lib.rs"
crate-type = ["cdylib", "rlib"]

[features]
default = []

[dependencies]
carplay-core = { path = "../core" }
jni-sys = "0.3"
libc = "0.2"
ring = "0.17"
```

无 build-dependencies、dev-dependencies 或额外 build.rs。本 manifest 以第 5 节 Opus 准备批完成为前提，平台生产代码与测试都不再直接使用 libopus_sys。ring 在平台仍有真实调用：`protocols/secure_random.rs` 的 OS 熵，以及 `media/packetizer.rs` 现有 AEAD 适配；两 crate 保持相同版本/feature，不在 C1 顺便替换算法。

保留平台的 **cdylib + rlib**：cdylib 提供 Android 单一 `.so` 和桌面 JVM 所需同名动态库；rlib 保持 Rust 测试/调试可用性。core 只保留 rlib，不生成第二个发布动态库。保留 rlib 不等于复制 core；Cargo 将 path 依赖静态链入最终 cdylib。

### 1.4 两个入口

core 的 `src/lib.rs` 只含说明和 `pub mod media; pub mod protocols; pub mod session; pub mod transport; pub mod vehicle;`。Android 的入口保留现有 JNI clippy allow 及说明，只含 `pub mod platform;`。JNI_OnLoad 仍在 `platform/jvm.rs` 的原定义，不搬到根入口。原 `native/src/lib.rs` 删除，不能留下转发层。

## 2. 依赖与静态链接归属

| 依赖 | core | Android/platform | 处理与验证 |
| --- | --- | --- | --- |
| ring 0.17（当前锁 0.17.14） | AEAD、签名/哈希/配对等 | OS 熵与现有 packetizer AEAD 调用 | 两边直接声明同版本；随机源选择和读取只在平台。不能将依赖库内部的 libc/target cfg 宣称为零。 |
| curve25519-dalek =5.0.0 | 唯一直接 owner | 无 | 原 default-features=false 保留。 |
| num-bigint =0.5.1 | SRP | 无 | std feature 保留；不改变现有可变时边界。 |
| aes =0.8.4 / ctr =0.9.2 | auth_setup | 无 | 原 feature 约束保留。 |
| libopus_sys =0.3.3 | 软件编解码唯一直接 owner | 无，包括平台 tests | bundled/static 保留；不启用 generate_binding；不改成系统动态 Opus。 |
| jni-sys 0.3 | 无，含传递闭包/测试 | 唯一直接 owner | 当前 lock 同时有 0.3.1 和其依赖 0.4.1/宏；不误删平台所需传递项。 |
| libc 0.2 | 无本项目直接声明或源码调用 | FD/socket/ioctl/clock/NDK 适配 | 第三方传递使用见第 0 节；不靠 cargo tree 字符串全局禁 libc。 |
| cc 1（当前锁 1.11.1） | build-dependency，构建 Speex | 无直接声明 | ring/CMake 自己的传递 cc 不算本项目重复构建 Speex。 |

### 2.1 Speex：独立 core 测试与最终 cdylib 都能链接

1. `native/build.rs` **移动**至 `native/core/build.rs`，只存在一份。源根改为 `PathBuf::from(env::var_os("CARGO_MANIFEST_DIR").expect(...)).join("../../shared/src/main/jni")`；本构建边界允许对 Cargo 必有变量明确失败，不做运行时 fallback。
2. `rerun-if-changed` 同样针对该源根下 `speex_echo.c`、`speex_echo.h`、整个 `speexdsp`，不可仍用旧 `../shared`。保持两个 include、`FLOATING_POINT`、`USE_KISS_FFT`、空 `EXPORT`、opt_level(2)、warnings(false) 和七个 C 编译单元：bridge + mdf/preprocess/fftwrap/kiss_fft/kiss_fftr/filterbank。
3. 保留 `cc::Build::compile("coplay_speex")` 的 Cargo metadata 默认行为；由 core 的构建脚本产生 `rustc-link-search` / `rustc-link-lib=static=coplay_speex`，静态原生对象随 core rlib 进入最终链接。Android 不再次执行 cc、不手工扫描 core 的 OUT_DIR、不依赖 Gradle/C JNI 库补符号，也不新增独立 `libspeex_echo.so`。
4. `Capture` 内的私有 Speex/Drop 和 C FFI 声明继续归 core；这些指针表示跨平台 DSP 内存，不是 Java/NDK 资源。对外只提供捕获处理/echo 能力，不能公开 C 指针。
5. 一次 target/profile 构建图中 Speex 只由 core 编译一次；不同 ABI、host 与 Android 或不同 profile 各自编译是正常现象。先用独立 core 的真实 Capture/AEC 测试证明可链接，再用干净目标目录的 Android verbose 构建及最终动态未定义符号检查证明实际合入。`cargo check` 不足以验证这个条件。
6. 最终 `.so` 的 dynamic undefined 集中不得含 `coplay_speex_*` 或 `opus_*`；`DT_NEEDED` 不得新增 Speex/Opus/core 动态库。C 内部符号可能被 LTO/strip 隐藏，无需强求它们成为动态导出，更不能为检查加入 C 导出而改变 Java ABI 基线。

共享 C 目录名含 `jni` 不代表 Speex 使用 JNI；已读 bridge 仅引用 Speex 和标准 C 头。`Android.mk` 的其他 C JNI 库不加入 core 的构建。

### 2.2 Opus：先封装，再移依赖

当前 core 的 `renderer/mod.rs`、`uplink.rs` 和平台 `media/uplink.rs`（含测试）均直接使用 libopus_sys。不能只删除平台 manifest 依赖，再公开 `voice_encoder -> *mut OpusEncoder` 来编译。

在现有 core `media/audio/uplink.rs` 内引入 `VoiceEncoder`，私有持有 Opus 指针，提供按现有帧/缓冲约束的 create/encode/reset/drop；编码错误保持原有 reset 和返回值。Uplink 与 standalone JNI encoder 复用它。平台 jlong 只持有 boxed **核心对象**的地址，零值、关闭次数和 JNI 释放协议不变；不得把 Java/NDK 资源改名后塞给核心。

把底层 encode/decode 黄金/回解验证放回 core 的同文件 tests；平台保留真实 JNI 数组校验、pending exception 和错误返回测试，调用新核心 API，不把 libopus_sys 放进平台 dev-dependencies。保留 48 kHz、mono、960 samples、1275 字节、VoIP、complexity 5、voice signal、创建/发送/销毁顺序。

## 3. 文件搬迁映射

| 现有路径 | 目标路径 | 现有 .rs 数 | 内容动作 |
| --- | --- | ---: | --- |
| `native/src/protocols/**` | `native/core/src/protocols/**` | 34 | 原层级迁移，保留 SRP/tlv8 等私有模块。 |
| `native/src/session/**` | `native/core/src/session/**` | 21 | 状态、恢复、期限及 publication 继续唯一归 core。 |
| `native/src/media/**` | `native/core/src/media/**` | 35 | 软件 codec/DSP、队列/时钟/route/vpipe 决策留 core。 |
| `native/src/vehicle/**` | `native/core/src/vehicle/**` | 13 | 输入/导航/车辆转换留 core。 |
| `native/src/transport/**` | `native/core/src/transport/**` | 9 | wire、NCM bulk 完成策略留 core。 |
| `native/src/platform/**` | `native/android/src/platform/**` | 84 | 原层级、cfg、私有边界和 Java 导出保留；重接核心 import。 |
| `native/src/lib.rs` | 删除；新建两个成员 `src/lib.rs` | 1 → 2 | 不迁移业务逻辑，不做 root re-export。 |
| `native/build.rs` | `native/core/build.rs` | — | 唯一 Speex 构建，修正路径。 |
| 准备批新增 `native/tests/core_contract.rs` | `native/core/tests/core_contract.rs` | 新增后再迁移 | `carplay_media::` 改 `carplay_core::`；Android crate 不包含这组核心契约测试。 |

**必须在平台的文件/职责：** `jvm.rs`（含 JNI_OnLoad）、`ndk.rs`、`stream.rs`、五个 domain 下所有 Java_* 桥接、`protocols/secure_random.rs`、`transport/ncm{,_engine,_host_test}.rs`、media 的 AAudio/MediaCodec/Surface、socket/UDP、系统 clock、Condvar 等待及 JNI 对象寿命。核心 `media/audio/aaudio.rs` 是纯处理状态，不能因名字相同整文件搬往平台；同理 core `media/video/vpipe.rs` 与 core `transport/ncm` 不搬走业务状态。

三处测试向量路径随 manifest 根改变：

- `protocols/pair_setup/tests.rs`：`/../shared/.../pair-setup-transcript.properties` → `/../../shared/.../pair-setup-transcript.properties`。
- `protocols/pair_verify/tests.rs`：对应 pair-verify 路径同改。
- `protocols/pair_setup/srp/tests.rs`：对应 pairsetup-srp-golden 路径同改。

不复制向量，不修改数据、许可证头或来源 revision。所有相对路径以新的 `CARGO_MANIFEST_DIR` 为准；不改为调用进程 cwd。

## 4. import 重接的精确范围

计数覆盖所有 `.rs`、单元测试和各 target cfg 分支；排除整行 `//` 注释后统计命中文件，未按 macOS 已激活模块裁剪。

| 匹配 namespace | 命中文件数 | 命中代码行数 | 替换规则（仅平台源树） |
| --- | ---: | ---: | --- |
| protocols | 19 | 21 | `crate::protocols::` → `carplay_core::protocols::` |
| session | 16 | 22 | `crate::session::` → `carplay_core::session::` |
| media | 24 | 49 | `crate::media::` → `carplay_core::media::` |
| vehicle | 12 | 13 | `crate::vehicle::` → `carplay_core::vehicle::` |
| transport | 4 | 5 | `crate::transport::` → `carplay_core::transport::` |
| 去重并集 | **73** | **110** | namespace 文件数相加为 75，buffered/receiver 同时引用 media 与 protocols。 |

这里的 110 是匹配代码行数，不是待改符号数量。准备阶段可能改变行数，实施激活前按同一口径重新统计并解释增减，不以此作为永久固定行数断言。

73 文件清单（相对当前 `native/src/platform/`；每项都包含 `.rs`）：

| 领域 | 数量 | 文件 |
| --- | ---: | --- |
| protocols | 17 | airplay、auth_setup、bplist、control_cipher、crypto、data_stream、iap2_body、iap2_csm、iap2_file_transfer、iap2_link、iap2_wire、iap_stream_queue、mqtt、pair_setup、pair_verify、rtsp、timing |
| session | 16 | airplay、bt_profile_guard、cluster_content、connection_recovery、control_deadline、controller、hotspot_recovery、iap2_handshake、network_address、p2p_startup、playback、report_subscription、watchdog、wired_stack、wireless_recovery、wireless_state |
| media | 24 | aac、aaudio、buffered、capture、clock_trim、codec、echo、flow、health、output_lease、pacing、packet、packetizer、queue、receiver、renderer、route、routing、scheduler、selection、selection_configuration、stats、uplink、vpipe |
| vehicle | 12 | cluster_arrow、day_night、hid、hud、identification、lane_icon、location、route_guidance、touch_slots、vehicle_speed、vehicle_status、wheel_keys |
| transport | 4 | lockdown、ncm_engine、ncm_host_test、usbmux |

处理规则：

1. 保留 `android/src/platform` 的嵌套，因此 `crate::platform::…` 无需重写。`self::`/`super::` 平台内部引用照旧，禁止把全部 `crate::` 统一替换。
2. 五个 domain `mod.rs` 及 `transport/ncm.rs` 中的旧核心说明也应更新，但不计入 73 个代码调用方。`stream.rs` 只有平台引用；新 `secure_random.rs` 没有 `crate::`，仍必须迁移。
3. core 内的 `crate::<五个 namespace>` 保留；本轮在全部 112 个核心领域文件复核 `crate::platform`、`jni_sys|JNIEnv`、`libc::`、跨行 target_os cfg 命中均为 **0**；旧根入口只装配模块。搬迁后对完整 `core/src` 和 tests 复核，并检查 `use crate::{…}`、宏内路径及文档，不能只替换 use 行。
4. 不新增 root `pub use`、`extern crate self as …` 兼容身份、`#[path]`、跨 crate include 源码或双份 owner。真正需要公开的契约在原领域模块定义，父模块仅在实际调用需要时开放。

## 5. 公开 API 准备：先消除跨 crate 可见性阻塞

这是 C1 的实质前置工作。仅移动源码和改 import 不能编译；即使编译，也不能把 Java 数组布局和 private state 整体变成公共 API。

按真实调用分三类处理：

- 已有平台无关具名值/动作/能力：只开放实际被平台调用的类型、方法、必要父模块；状态字段保持私有。DTO 的具名字段可以公开，不等于开放 owner 内部容器。
- 仍靠 `WORDS`、`values()/from_values()`、`encode()/decode()`、`[i64; N]`、tag/flags 表达业务状态：在该 owner 提供具名输入/快照/动作；Java 数组索引、异常和位编码由平台 encode/decode。不要仅套一个带公开 `words` 字段的 struct；也不能用 `as_words()` 把业务布局重新泄漏。平台恢复的是同一个 core 状态的快照，不维护第二套状态机。
- PacketWriter/PacketHandle、AAudio 写入、vpipe submit 等零拷贝口：明确每次借用、初始化、retain/release 和回调重入契约；保留有必要的窄 unsafe 核心内存能力，底层指针字段私有，NDK/Java 资源从不进入 core。不能仅为避免 unsafe 改变实时路径的分配和复制行为。

已核实需要先处理的例子：Watchdog 平台读取 `words[1] & 1`，应改读 `finished()`；timing 的 `[i64;17]`、selection configuration 的 `[i64;26]`、pacing 的六项值、iap_stream_queue/file_transfer 的状态字、playback/artwork 的编码都不是可以直接扩大可见性的 API。完整公开面按下表逐 owner 验收，Z1 未替这一步作穷举证明。

### 5.1 准备批清单（每批可以独立成为绿树）

以下路径缩写：`C/` = 当前 `native/src/`；`P/` = 当前 `native/src/platform/`；**每一行还包括**同一个 `native/tests/core_contract.rs`，用于从现有 rlib 的 crate 外验证选定契约。表内数量已计该测试文件。测试优先留在相关源文件的现有 tests 中；若需要更多路径，先把该行拆成 ≤12 的新行，不挤进搬迁批。

执行顺序：transport → protocols → session → media → vehicle；同 owner 先基础值/能力，再状态 owner，再适配。表是文件预算与契约边界，不是统一 `pub(crate)` 替换脚本；确认已满足契约的文件可以只复核不修改。未列出的私有实现（例如 SRP 内部）继续私有。

| 批 | 明确文件范围（除公共测试文件） | 上限 | 本批目标 |
| --- | --- | ---: | --- |
| P-T1 | C/transport/ncm/mod.rs、C/transport/ncm/bulk_io.rs、P/transport/ncm_engine.rs | 4 | 首批：开放 bulk_io 的 BulkOutcome/WriteOutcome/read_bulk/write_ntb 窄契约；现有 wire/策略不变。 |
| P-T2 | C/transport/lockdown/{mod,flow,xml}.rs、P/transport/lockdown.rs | 5 | 对平台开放具名 Value/Channel/Flow 动作，保留内部 parser 私有。 |
| P-T3 | C/transport/usbmux/{mod,framer,tcp}.rs、P/transport/usbmux.rs、P/transport/ncm_host_test.rs | 6 | 核实已公开 wire/队列契约及 host fixture 可达性，不为测试放开无关状态。 |
| P-P1 | C/protocols/crypto/{mod,tests}.rs、P/protocols/crypto.rs | 4 | SecureRandom、密钥/流能力的窄公开面；确定性熵测试保留。 |
| P-P2 | C/protocols/pair_verify/{mod,tests}.rs、P/protocols/pair_verify.rs、P/protocols/secure_random.rs | 5 | 握手动作、验证结果/控制密钥；保留惰性熵与原失败优先级。 |
| P-P3 | C/protocols/pair_setup/{mod,tests}.rs、P/protocols/pair_setup.rs | 4 | PairSetup/Enrollment/Step；complete 查询通过方法，SRP 内部不开放。 |
| P-P4 | C/protocols/auth_setup/mod.rs、P/protocols/auth_setup.rs | 3 | 证书/签名能力、Challenge/Error/Start，保持回调时序。 |
| P-P5 | C/protocols/bplist/{mod,tests}.rs、C/protocols/control_cipher/{mod,tests}.rs、C/protocols/rtsp/{mod,tests}.rs、P/protocols/{bplist,control_cipher,rtsp}.rs | 10 | 保留 DTO 完整构造后才消费 RTSP residue；协议 bytes 与业务结果区分。 |
| P-P6 | C/protocols/airplay/{mod,bonjour,control,info,setup,video}.rs、P/protocols/airplay.rs | 8 | 具名控制/探测/SETUP 输入输出；父模块可达，内部 dict/helper 不无差别开放。 |
| P-P7 | C/protocols/{iap2_body,iap2_csm,iap2_wire}.rs、C/protocols/iap2_link/mod.rs、P/protocols/{iap2_body,iap2_csm,iap2_wire,iap2_link}.rs | 9 | wire 数值载荷保留，业务动作/错误具名；link 私有状态不暴露。 |
| P-P8 | C/protocols/{data_stream,iap2_file_transfer,iap_stream_queue}/mod.rs、P/protocols/{data_stream,iap2_file_transfer,iap_stream_queue}.rs | 7 | 队列/传输快照代替状态字公开，Java Object[] 布局留平台。 |
| P-P9 | C/protocols/mqtt/{mod,observer,projection}.rs、P/protocols/mqtt.rs | 5 | publisher/observer 的具名快照/动作，保留 ACK 后提交。 |
| P-P10 | C/protocols/timing/mod.rs、P/protocols/timing.rs | 3 | TimingSnapshot/具名动作；保留 NTP wire bytes 和窗口/回绕语义。 |
| P-S1 | C/session/mod.rs、C/session/controller/{mod,dashboard}.rs、P/session/controller.rs | 5 | 状态/代际、dashboard 快照；父模块不开放内部实现。 |
| P-S2 | C/session/{wireless_state,wireless_recovery}.rs、P/session/{wireless_state,wireless_recovery}.rs | 5 | Lifecycle/Handoff/Event/Attempt/Budget 具名契约。 |
| P-S3 | C/session/{connection_recovery,bt_profile_guard}.rs、P/session/{connection_recovery,bt_profile_guard}.rs、C/session/mod.rs | 6 | 恢复原因/效果/快照；不复制代际和计数器。 |
| P-S4 | C/session/watchdog/mod.rs、C/session/control_deadline.rs、P/session/{watchdog,control_deadline}.rs | 5 | finished 等查询及 Effect；平台负责状态数组转换。 |
| P-S5 | C/session/airplay/mod.rs、C/session/airplay/cluster_content/mod.rs、P/session/{airplay,cluster_content}.rs | 5 | 流状态、内容计划和提交，保留 showUI/keyframe 部分成功。 |
| P-S6 | C/session/iap2_handshake/mod.rs、C/session/wired_stack.rs、P/session/{iap2_handshake,wired_stack}.rs | 5 | 握手/拆除动作和终态；不改重试顺序。 |
| P-S7 | C/session/{hotspot_recovery,network_address}/mod.rs、C/session/p2p_startup.rs、C/session/mod.rs、P/session/{hotspot_recovery,network_address,p2p_startup}.rs | 8 | 具名网络能力/计划，readiness 及 P2P 状态数组转换留平台。 |
| P-S8 | C/session/report_subscription/mod.rs、P/session/report_subscription.rs | 3 | 订阅快照和期限；location/EV commit 时点保持。 |
| P-S9 | C/session/playback/mod.rs、P/session/playback.rs | 3 | NowPlaying/GlanceSong/Navigation、auto-play 具名输入输出。 |
| P-S10 | C/session/playback/{mod,artwork_queue,artwork_recovery,publication}.rs、P/session/playback.rs | 6 | artwork/publication 序列化留平台；私有队列/缓存容器不开放。 |
| P-M1 | C/media/{mod,packet,stats}.rs、P/media/{packet,stats,receiver}.rs | 7 | Packet/PacketWriter/PacketHandle 的窄内存契约，Clock/具名统计。 |
| P-M2 | C/media/audio/{mod,queue,route}.rs、P/media/{queue,route}.rs | 6 | QueueState/Notification/Event/Stats、route delivery，Condvar 留平台。 |
| P-M3 | C/media/audio/{buffered,buffered_state}.rs、C/media/audio/buffered_state/engine.rs、P/media/buffered.rs | 5 | BufferedAudio/Engine 的窄计划/提交，禁止放开队列字段。 |
| P-M4 | C/media/audio/{mod,uplink}.rs、P/media/uplink.rs | 4 | VoiceEncoder 封装、Opus 依赖收拢与真实 JNI/codec 测试。 |
| P-M5 | C/media/audio/{packetizer,uplink}.rs、P/media/packetizer.rs | 4 | PacketPlan/计数值具名，保留现有 seal/nonce 语义和失败处理。 |
| P-M6 | C/media/audio/{mod,capture,echo}.rs、C/media/audio/capture/{stats,tests}.rs、P/media/{capture,echo}.rs | 8 | Capture/SharedReference/统计能力公开；Speex/Java echo 引用各自私有。 |
| P-M7 | C/media/audio/{aaudio,clock_trim}.rs、P/media/{aaudio,clock_trim}.rs | 5 | PCM 写入/flush/重采样与校准的窄契约，不暴露 NDK stream。 |
| P-M8 | C/media/audio/aac/mod.rs、C/media/audio/renderer/mod.rs、P/media/{aac,renderer}.rs | 5 | FeedPlan/DecodePlan/InputPump 与回调借用，Opus decoder 私有。 |
| P-M9 | C/media/audio/{scheduler,routing}.rs、C/media/{health,output_lease}.rs、P/media/{scheduler,routing,health,output_lease}.rs | 9 | Focus/调度/health/lease 具名效果与位转换。 |
| P-M10 | C/media/video/{mod,codec,flow,pacing}.rs、P/media/{codec,flow,pacing}.rs | 8 | 具名配置/时序快照，协议 NAL bytes 保留。 |
| P-M11 | C/media/video/selection.rs、C/media/video/selection/configuration.rs、P/media/{selection,selection_configuration}.rs | 5 | configuration 状态/flags/round result 具名，保留 Z1 ProbePlan/Capabilities。 |
| P-M12 | C/media/audio/receiver.rs、C/media/video/{receiver,codec_actions,vpipe}.rs、P/media/{receiver,vpipe}.rs | 7 | 核心接收/codec plan/commit 与通用 Route；目标 cfg 仅平台。 |
| P-V1 | C/vehicle/{mod,cluster_arrow,day_night,hid,identification,lane_icon,touch_slots}.rs、P/vehicle/{hid,touch_slots}.rs | 10 | 既有纯 wire/转换保持；只收紧/开放真实边界，复核表格调用方。 |
| P-V2 | C/vehicle/{hud,location,route_guidance}/mod.rs、P/vehicle/{hud,location,route_guidance}.rs | 7 | Guidance/定位/导航具名契约；JNI DTO 与厂商能力留平台。 |
| P-V3 | C/vehicle/{vehicle_speed,vehicle_status,mod}.rs、C/vehicle/wheel_keys/mod.rs、P/vehicle/{vehicle_speed,vehicle_status,wheel_keys}.rs | 8 | 速度/按键/状态具名快照，slot/id 不伪装 Java 引用。 |

所有准备批的“可独立编译”是实施设计要求，**本轮未运行证明**。每批结束先执行下面的 PRE 命令；失败则在该批修复，超预算继续拆该 owner，不能提前进入激活。

跨多个调用方的公开面采用同 owner 内的渐进接线：先增加窄的具名 API，仍调用原来的唯一状态/实现，再在所属后续 P 批迁移调用方；暂时保留的旧方法只能是 crate-private，不能作为新的公开契约。诸如 PacketHandle 的字段可继续供 core 内部使用，同时给平台增加受约束的方法，直到所有平台调用都迁完。禁止为保持某批绿色复制 owner，或提前删除仍有调用的旧接口；激活前做一次“73 个平台调用方都只消费未来 public API”的清点。若既有 public API 本身需收紧，则把其实际调用方一起纳入 ≤12 的子批；不能未经核查声称机械改可见性即可独立编译。

```sh
# PRE：<owner> 替换为 transport / protocols / session / media / vehicle
MISE_OFFLINE=true mise exec -- cargo test --offline --locked --manifest-path native/Cargo.toml --lib <owner>::
MISE_OFFLINE=true mise exec -- cargo test --offline --locked --manifest-path native/Cargo.toml --test core_contract <owner>::
MISE_OFFLINE=true mise exec -- cargo fmt --manifest-path native/Cargo.toml --check
MISE_OFFLINE=true mise run architecture
MISE_OFFLINE=true mise run portability
git diff --check
```

PRE 中集成测试用 `carplay_media::<owner>`，不能用 `#[path]` 引入被测源码；迁移后改真实 crate 名。首次新增测试就按 owner 命名子模块，保证过滤确实运行测试而非零项。平台 JNI 被修改的批另跑该 domain 的 `platform::<owner>::` Rust 测试；涉及 NCM/receiver 的平台 tests 在 Linux 执行，涉及 NDK vpipe 的至少追加 ARM64 编译，不能以 macOS “0 tests”销项。JNI 数组/异常变更再跑对应现有 shared JVM 测试，不每批跑完整 Gradle。

## 6. 构建、工具链和门禁改动清单

| 文件/入口 | 具体动作 |
| --- | --- |
| `scripts/check_rust_android_native.sh` | 将 workspace/build 入口与包路径分开：`WORKSPACE_DIR="$ROOT/native"`、`CRATE_DIR="$WORKSPACE_DIR/android"`；rustc/rustup 在 workspace 运行；`SOURCE_ROOT="$CRATE_DIR/src"`。JNI 扫描只读这个源根，排除 `$SOURCE_ROOT/platform/transport/ncm_host_test.rs`。删除旧、已不存在的 `src/transport/ncm/host_test_jni.rs` 排除项。build 调用改为 `$WORKSPACE_DIR/build.sh`。保留 NDK 版本、API 28、三 ABI 参数、动态导出/基线、receipt 写入失败规则。扫描根/排除文件缺失须失败，不允许空扫描假绿。 |
| `native/build.sh` | 留在 native，cwd/默认 `target`/`.native` 输出/CMake 路径不变；cargo 命令显式 `--manifest-path "$PWD/Cargo.toml" -p carplay-android --lib`。保留 ARMv7 flags、linker、CMAKE_TOOLCHAIN_FILE、OPUS 环境、path remap、CARGO_TARGET_DIR 语义和只复制 `libcarplay_media.so`。 |
| `mobile/build.gradle.kts` | **无需路径修改**：这里只配置 coplayAbis/splits，并依赖 shared，没有 Cargo/JNI staging。检查结果是“保留”，不是虚构一处 JNI task。库名和默认 ARM64 不变。 |
| `shared/build.gradle` | 保留 `apply from: "rust-android-inputs.gradle"`、ABI 过滤和许可输入，无须新 JNI 目录。 |
| `shared/rust-android-inputs.gradle` | staging 输出继续 `shared/build/generated/verifiedJniLibs`，只打包经 receipt 校验的库。已有逻辑可原样使用；不在 mobile 增设第二个 staging。 |
| `gradle/native-core-tests.gradle` | 实际 host JNI 构建 owner：工作目录仍 native；命令显式 `-p carplay-android --lib`；inputs 从 `src/**/*.rs` 改为 `core/src/**/*.rs`、`android/src/**/*.rs`、两个 manifest、core/build.rs、根 Cargo.toml/lock/toolchain 及现有共享 DSP；同时覆盖实际 `.cargo` 构建配置。保留 CARGO_TARGET_DIR、hostLibrary 同名、java.library.path 和现有源集边界。 |
| `scripts/rust_android_inputs.py` | `CRATE="native"` 的递归指纹已覆盖新成员 manifest/src/build.rs/根 lock；**不把 CRATE 改成 native/android**，否则漏 core。实现可不变；测试使用新树，证明两边修改、新增/删除、build.rs、lock、共享 DSP、hidden cargo config 都使旧 receipt 失败。该保守范围也覆盖 platform-smoke，新增 N1 会使已有 Android receipt 失效。 |
| `scripts/test_rust_android_inputs.py` | fixture 改成 workspace + core/android；逐项验证核心源码/manifest/build.rs、平台源码/manifest、workspace lock/manifest 影响摘要，target 输出仍忽略；保留 staged output 在校验失败时不变的测试。 |
| `mise.toml` | `test:rust` 显式测试两个包，保留两侧 lib tests 并加入 core_contract 和 doctests；增加 `test:core` 只 `-p carplay-core`（无 ndk/sdk depends）；`lint:rust` 使用 `cargo fmt --all` 与 `cargo clippy --workspace --all-targets`；增加独立 platform-smoke 命令。native/build/Gradle 前置安装逻辑保持，host/core 任务不依赖 native。 |
| `native/Cargo.lock` | 将本地 carplay-media 根包替换为 carplay-core、carplay-android path package；按上述依赖分配。先编辑 manifest，再离线运行一次不带 --locked 的 `cargo metadata --offline --format-version 1` 更新锁定图，随后所有验证恢复 --locked；不运行 cargo update，不升级第三方 version/checksum。缓存不足即报告，不能本轮联网补齐。 |
| `.github/workflows/android.yml` | rust_tests 增加独立 core 与非 Android adapter 验证；保留 Linux 平台单元测试，尤其 NCM/receiver。验证 job 只安装 Rust/CMake 等 host 依赖，显式清除 Android 变量；native/Gradle artifact/staging/required check 沿用。缓存 workspace 仍 `native -> target`。 |
| `.github/workflows/{release,build-source-apk}.yml` | 已走 mise 和 native workspace 缓存，默认无需改路径；实施时复核它们未隐式 cargo build 根默认成员。 |
| `native/rust-toolchain.toml`、`native/cmake/android-toolchain.cmake`、`native/.gitignore` | 保留版本/target 配置和根位置；无需复制到每个 crate。 |

不要手改 `.native` 的 receipt 来适配新摘要。整个 native 输入路径发生变化后，重新构建所选 ABI，再由验证脚本 stamp；旧 artifact 应自然失效。host JNI 的输出是独立的 `build/native-core-tests/debug/…`，不能拿 core rlib 替代它。

顺序固定为：P 准备 → A/M/G 装配和 host 检查 → N1 独立新增适配/冻结其 lock → D1/CI1 完成 → 最终 Android 构建、stamp、Gradle 和绿树验收。N1 前的“core 绿树”只是核心与 host 装配门禁，不是全部 C1 验收；如此前做过 Android 试构建，其 receipt 在 N1 后必须重新生成。这样最终一次完整验证基于稳定输入，不为排除 smoke 指纹额外引入新的依赖裁剪逻辑。

### 6.1 所有旧源码根门禁同步迁移

| 路径 | 新范围/必测条件 |
| --- | --- |
| `scripts/check_core_portability.sh` | 扫描 `native/core/src` 和 `native/core/tests`，不再按旧 platform 排除；先断言 core 根/入口存在且有 Rust 源。保持 allowlist 空；至少补跨行 cfg 与 libc/反向平台引用检查，避免目录缺失被 `|| true` 吞掉。 |
| 新 `scripts/test_core_portability.py` | 用临时最小树测试纯核心通过、JNI/libc/反向平台引用失败、多行 target_os 失败、源根缺失失败、Android 文件不误报。仅写测试临时目录，不改生产文件来注入违规。 |
| `config/architecture/rules/rust-crate-root.yml` + 同名 tests | 改为 core 根，只允许五个核心 namespace；测试明确拒绝 platform/root re-export/实现。 |
| 新 `config/architecture/rules/rust-platform-crate-root.yml` + 同名 tests | Android 根只允许 platform 声明、注释/属性；拒绝五个业务根别名。 |
| `config/architecture/rules/rust-module-path.yml` | 覆盖 `native/core/**/*.rs`、`native/android/**/*.rs` 及新 smoke 源，禁止 path 别名。 |
| `config/architecture/rules/rust-protocol-unsafe.yml` | `native/core/src/protocols/**/*.rs`；不得对 core 新增 JNI 排除。 |
| `config/architecture/rules/session-thread.yml` | `native/core/src/session/**/*.rs`。 |
| `config/architecture/rules/receiver-close.yml` | core 下三个同名接收文件；平台 FD 关闭仍合法。 |
| `config/architecture/rules/jni-panic.yml` | 覆盖新 core/android 源树；Java_* 的平台路径正反样例仍实际命中。 |
| `scripts/check_architecture.sh` | 改扫描 `native`（规则 glob 限制源码）与现有 Kotlin 根；不再扫描已删除的 native/src。 |
| `scripts/test_architecture_paths.mjs` | core/platform 分开前缀；保留旧规则全部路径覆盖，新增两个入口的相互拒绝与正常 platform 允许样例。只改 matcher fixture 而漏目录测试不可验收。 |

`config/portability/android-jni-baseline.txt` 和空 allowlist **不得为了通过 C1 而更新**。6 个 Rust 规则文件的路径都要改，不只是 Z1 举例的两个。

## 7. 激活批、文件预算与合并方式

计数使用保守的**路径数**：一次 rename 按旧路径删除 + 新路径新增计 **2**，同一批同路径只计一次；不利用 Git rename 相似度把几百个路径压成个位数。每批最多 12 路径，含测试、文档、配置。准备阶段不搬文件；只有全部必要 P 批绿灯后开始以下激活。

### 7.1 装配、构建、门禁和说明批

| 批 | 完整路径集合 | 路径数 | 独立编译/合并与验证 |
| --- | --- | ---: | --- |
| A1 | native/Cargo.toml、native/Cargo.lock、native/core/Cargo.toml、native/android/Cargo.toml、native/src/lib.rs（删）、native/core/src/lib.rs（增）、native/android/src/lib.rs（增）、native/build.rs（删）、native/core/build.rs（增） | 9 | **必须大爆炸整组合并**；此时领域文件未就位。只做 TOML/路径审阅和 `git diff --check`，不宣称编译绿灯。 |
| A2 | native/build.sh、scripts/check_rust_android_native.sh、gradle/native-core-tests.gradle、mise.toml、scripts/test_rust_android_inputs.py | 5 | 必须与 A/M/G 整组合并；`sh -n native/build.sh`、`bash -n scripts/check_rust_android_native.sh`、receipt 单测（见下）。 |
| G1 | config/architecture/rules/{rust-crate-root,rust-platform-crate-root,rust-module-path,rust-protocol-unsafe,session-thread,receiver-close,jni-panic}.yml、config/architecture/tests/{rust-crate-root,rust-platform-crate-root}.yml、scripts/check_architecture.sh、scripts/test_architecture_paths.mjs | 11 | 必须整组合并；规则 fixture 可单独跑，完整 scan 要等 M 完成。 |
| G2 | scripts/check_core_portability.sh、scripts/test_core_portability.py | 2 | 必须整组合并；运行 portability fixture；真实 core scan 等 M 完成。 |
| A3 | native/tests/core_contract.rs（删）、native/core/tests/core_contract.rs（增） | 2 | 必须整组合并；重接测试 crate 名，完整核心验证等 M 完成。 |
| D1 | AGENTS.md、docs/ARCHITECTURE.zh-CN.md、docs/BUILD.md、docs/RUST_CORE_REMAINING.zh-CN.md、docs/agent-guides/{MEDIA,PROTOCOLS,SESSION_AND_TRANSPORT,VEHICLE}.md、shared/src/main/jni/speexdsp/README.md | 9 | 随绿树集成交付；更新实际布局、API 归属/构建链接/验收状态；不改历史 Z1 结论或 docs/TESTING.md。`git diff --check`、逐条链接复核。 |
| N1 | native/platform-smoke/Cargo.toml、native/platform-smoke/Cargo.lock、native/platform-smoke/src/lib.rs | 3 | **A/M/G 绿树后可独立编译/合并**；只新增文件，执行第 8 节独立 smoke 验证。 |
| CI1 | .github/workflows/android.yml | 1 | 在 N1 后启用验证步骤，可独立合并；审阅任务/缓存/required check；真正 job 绿灯由 CI 报告。 |

G2 新脚本的 fixture 测试写在 `test_core_portability.py`，由现有 test:python 自动发现；不为了它修改 docs/TESTING.md。`scripts/rust_android_inputs.py`/shared staging/mobile Gradle 已有行为满足目标，计划不作无效编辑；若实施发现必须修改，加入 A2 后仍有 7 个路径余量并写明原因。

A2/G2 的轻量验证（未来执行）：

```sh
MISE_OFFLINE=true mise exec -- python -B -m unittest discover -s scripts -p 'test_rust_android_inputs.py'
MISE_OFFLINE=true mise exec -- python -B -m unittest discover -s scripts -p 'test_core_portability.py'
MISE_OFFLINE=true mise exec -- ast-grep test --skip-snapshot-tests
git diff --check
```

以上调用的是仓库已固定的 Python 工具链，不增加 Python 项目依赖或新环境；不使用 pip/conda。

### 7.2 逐 owner 的完整搬迁批

下一表由当前全部 196 个领域/平台文件枚举生成，**没有把目录移动算作一个文件**。`C:` 的前缀映射为 `native/src/` → `native/core/src/`；`P:` 为 `native/src/platform/` → `native/android/src/platform/`。每项包含 rename 的两个路径，最多六项/批。平台文件的核心引用就在对应搬迁批重接；三处 manifest-relative 测试路径也在各自搬迁批修改。

所有 M 批都是**不可独立编译、必须与 A1/A2/A3/G1/G2 大爆炸整组合并**的审阅片段，不能单独合入 coplay 或发布。逐批验证命令统一是 `git diff --check`，以及核对该批源/目的、源码仅允许 import/路径差量、Java_* 签名无差量；不在中间残缺树反复运行构建。最后一批结束才执行第 9 节整组绿树命令。

| 批 | 搬迁清单（相对路径，C/P 映射见上） | 路径数 |
| --- | --- | ---: |
| M-T1 | `C:transport/lockdown/flow.rs`、`C:transport/lockdown/mod.rs`、`C:transport/lockdown/xml.rs`、`C:transport/mod.rs`、`C:transport/ncm/bulk_io.rs`、`C:transport/ncm/mod.rs` | 12 |
| M-T2 | `C:transport/usbmux/framer.rs`、`C:transport/usbmux/mod.rs`、`C:transport/usbmux/tcp.rs`、`P:transport/lockdown.rs`、`P:transport/mod.rs`、`P:transport/ncm.rs` | 12 |
| M-T3 | `P:transport/ncm_engine.rs`、`P:transport/ncm_host_test.rs`、`P:transport/usbmux.rs` | 6 |
| M-P1 | `C:protocols/airplay/bonjour.rs`、`C:protocols/airplay/control.rs`、`C:protocols/airplay/info.rs`、`C:protocols/airplay/mod.rs`、`C:protocols/airplay/setup.rs`、`C:protocols/airplay/video.rs` | 12 |
| M-P2 | `C:protocols/auth_setup/mod.rs`、`C:protocols/bplist/mod.rs`、`C:protocols/bplist/tests.rs`、`C:protocols/control_cipher/mod.rs`、`C:protocols/control_cipher/tests.rs`、`C:protocols/crypto/mod.rs` | 12 |
| M-P3 | `C:protocols/crypto/tests.rs`、`C:protocols/data_stream/mod.rs`、`C:protocols/iap2_body.rs`、`C:protocols/iap2_csm.rs`、`C:protocols/iap2_file_transfer/mod.rs`、`C:protocols/iap2_link/mod.rs` | 12 |
| M-P4 | `C:protocols/iap2_wire.rs`、`C:protocols/iap_stream_queue/mod.rs`、`C:protocols/mod.rs`、`C:protocols/mqtt/mod.rs`、`C:protocols/mqtt/observer.rs`、`C:protocols/mqtt/projection.rs` | 12 |
| M-P5 | `C:protocols/pair_setup/mod.rs`、`C:protocols/pair_setup/srp.rs`、`C:protocols/pair_setup/srp/tests.rs`、`C:protocols/pair_setup/tests.rs`、`C:protocols/pair_verify/mod.rs`、`C:protocols/pair_verify/tests.rs` | 12 |
| M-P6 | `C:protocols/rtsp/mod.rs`、`C:protocols/rtsp/tests.rs`、`C:protocols/timing/mod.rs`、`C:protocols/tlv8.rs`、`P:protocols/airplay.rs`、`P:protocols/auth_setup.rs` | 12 |
| M-P7 | `P:protocols/bplist.rs`、`P:protocols/control_cipher.rs`、`P:protocols/crypto.rs`、`P:protocols/data_stream.rs`、`P:protocols/iap2_body.rs`、`P:protocols/iap2_csm.rs` | 12 |
| M-P8 | `P:protocols/iap2_file_transfer.rs`、`P:protocols/iap2_link.rs`、`P:protocols/iap2_wire.rs`、`P:protocols/iap_stream_queue.rs`、`P:protocols/mod.rs`、`P:protocols/mqtt.rs` | 12 |
| M-P9 | `P:protocols/pair_setup.rs`、`P:protocols/pair_verify.rs`、`P:protocols/rtsp.rs`、`P:protocols/secure_random.rs`、`P:protocols/timing.rs` | 10 |
| M-S1 | `C:session/airplay/cluster_content/mod.rs`、`C:session/airplay/mod.rs`、`C:session/bt_profile_guard.rs`、`C:session/connection_recovery.rs`、`C:session/control_deadline.rs`、`C:session/controller/dashboard.rs` | 12 |
| M-S2 | `C:session/controller/mod.rs`、`C:session/hotspot_recovery/mod.rs`、`C:session/iap2_handshake/mod.rs`、`C:session/mod.rs`、`C:session/network_address/mod.rs`、`C:session/p2p_startup.rs` | 12 |
| M-S3 | `C:session/playback/artwork_queue.rs`、`C:session/playback/artwork_recovery.rs`、`C:session/playback/mod.rs`、`C:session/playback/publication.rs`、`C:session/report_subscription/mod.rs`、`C:session/watchdog/mod.rs` | 12 |
| M-S4 | `C:session/wired_stack.rs`、`C:session/wireless_recovery.rs`、`C:session/wireless_state.rs`、`P:session/airplay.rs`、`P:session/bt_profile_guard.rs`、`P:session/cluster_content.rs` | 12 |
| M-S5 | `P:session/connection_recovery.rs`、`P:session/control_deadline.rs`、`P:session/controller.rs`、`P:session/hotspot_recovery.rs`、`P:session/iap2_handshake.rs`、`P:session/mod.rs` | 12 |
| M-S6 | `P:session/network_address.rs`、`P:session/p2p_startup.rs`、`P:session/playback.rs`、`P:session/report_subscription.rs`、`P:session/watchdog.rs`、`P:session/wired_stack.rs` | 12 |
| M-S7 | `P:session/wireless_recovery.rs`、`P:session/wireless_state.rs` | 4 |
| M-M1 | `C:media/audio/aac/mod.rs`、`C:media/audio/aaudio.rs`、`C:media/audio/buffered.rs`、`C:media/audio/buffered_state.rs`、`C:media/audio/buffered_state/engine.rs`、`C:media/audio/capture.rs` | 12 |
| M-M2 | `C:media/audio/capture/stats.rs`、`C:media/audio/capture/tests.rs`、`C:media/audio/clock_trim.rs`、`C:media/audio/echo.rs`、`C:media/audio/mod.rs`、`C:media/audio/packetizer.rs` | 12 |
| M-M3 | `C:media/audio/pcm.rs`、`C:media/audio/queue.rs`、`C:media/audio/receiver.rs`、`C:media/audio/renderer/mod.rs`、`C:media/audio/route.rs`、`C:media/audio/routing.rs` | 12 |
| M-M4 | `C:media/audio/scheduler.rs`、`C:media/audio/uplink.rs`、`C:media/health.rs`、`C:media/mod.rs`、`C:media/output_lease.rs`、`C:media/packet.rs` | 12 |
| M-M5 | `C:media/stats.rs`、`C:media/video/annexb.rs`、`C:media/video/codec.rs`、`C:media/video/codec_actions.rs`、`C:media/video/flow.rs`、`C:media/video/mod.rs` | 12 |
| M-M6 | `C:media/video/pacing.rs`、`C:media/video/receiver.rs`、`C:media/video/selection.rs`、`C:media/video/selection/configuration.rs`、`C:media/video/vpipe.rs`、`P:media/aac.rs` | 12 |
| M-M7 | `P:media/aaudio.rs`、`P:media/buffered.rs`、`P:media/capture.rs`、`P:media/clock_trim.rs`、`P:media/codec.rs`、`P:media/echo.rs` | 12 |
| M-M8 | `P:media/flow.rs`、`P:media/health.rs`、`P:media/mod.rs`、`P:media/output_lease.rs`、`P:media/pacing.rs`、`P:media/packet.rs` | 12 |
| M-M9 | `P:media/packetizer.rs`、`P:media/queue.rs`、`P:media/receiver.rs`、`P:media/renderer.rs`、`P:media/route.rs`、`P:media/routing.rs` | 12 |
| M-M10 | `P:media/scheduler.rs`、`P:media/selection.rs`、`P:media/selection_configuration.rs`、`P:media/stats.rs`、`P:media/uplink.rs`、`P:media/vpipe.rs` | 12 |
| M-V1 | `C:vehicle/cluster_arrow.rs`、`C:vehicle/day_night.rs`、`C:vehicle/hid.rs`、`C:vehicle/hud/mod.rs`、`C:vehicle/identification.rs`、`C:vehicle/lane_icon.rs` | 12 |
| M-V2 | `C:vehicle/location/mod.rs`、`C:vehicle/mod.rs`、`C:vehicle/route_guidance/mod.rs`、`C:vehicle/touch_slots.rs`、`C:vehicle/vehicle_speed.rs`、`C:vehicle/vehicle_status.rs` | 12 |
| M-V3 | `C:vehicle/wheel_keys/mod.rs`、`P:vehicle/cluster_arrow.rs`、`P:vehicle/day_night.rs`、`P:vehicle/hid.rs`、`P:vehicle/hud.rs`、`P:vehicle/identification.rs` | 12 |
| M-V4 | `P:vehicle/lane_icon.rs`、`P:vehicle/location.rs`、`P:vehicle/mod.rs`、`P:vehicle/route_guidance.rs`、`P:vehicle/touch_slots.rs`、`P:vehicle/vehicle_speed.rs` | 12 |
| M-V5 | `P:vehicle/vehicle_status.rs`、`P:vehicle/wheel_keys.rs` | 4 |
| M-B1 | `P:jvm.rs`、`P:mod.rs`、`P:ndk.rs`、`P:stream.rs` | 8 |

共 35 个 M 批，覆盖 196 个源文件、392 个源/目的路径；每批 4–12 路径。测试入口 A3、根入口/manifest/build.rs 的 A1 另计，未漏算为目录。

## 8. 独立核心与新增非 Android 适配验证

### 8.1 真正独立的 core 构建/测试

实施后先选择已安装的 host 工具链；在没有 SDK/NDK/JVM 的 Linux runner 上验证，另在当前 macOS host 复核。不运行 mise setup/native/gradle。独立 core 任务不得依赖 SDK/NDK 安装 task。

```sh
# 以下 TARGET_DIR 必须是新建的空目录；记录其路径和输出，不复用旧 carplay-media 产物。
MISE_OFFLINE=true mise exec -- env -u ANDROID_HOME -u ANDROID_SDK_ROOT -u ANDROID_NDK_HOME -u ANDROID_NDK -u CMAKE_TOOLCHAIN_FILE -u CARGO_BUILD_TARGET -u RUSTFLAGS CARGO_TARGET_DIR=/tmp/coplay-c1-core-<run-id> cargo build --offline --locked --manifest-path native/Cargo.toml -p carplay-core --lib
MISE_OFFLINE=true mise exec -- env -u ANDROID_HOME -u ANDROID_SDK_ROOT -u ANDROID_NDK_HOME -u ANDROID_NDK -u CMAKE_TOOLCHAIN_FILE -u CARGO_BUILD_TARGET -u RUSTFLAGS CARGO_TARGET_DIR=/tmp/coplay-c1-core-<run-id> cargo test --offline --locked --manifest-path native/Cargo.toml -p carplay-core
MISE_OFFLINE=true mise exec -- cargo tree --offline --locked --manifest-path native/Cargo.toml -p carplay-core --target all -e normal,build,dev
```

`<run-id>` 在实施时替换为本次独有值，不照抄尖括号。构建环境另清除外部注入的 `CC_*`/`AR_*`/`CFLAGS_*`/OPUS Android 变量；host 环境不能通过全局 cargo 配置强制 Android target。没有相应离线依赖就报告环境阻塞，不将下载完成当成测试通过。

验收：

- build 和 test 都不编译 carplay-android、jni-sys、jni-sys-macros 或 Android/NDK crate；依赖树需检查 core 可达闭包，不能 grep 整份共享 Cargo.lock（它必然保留平台 JNI）。
- 测试包含原核心 unit tests、配对向量、真实 Opus/Speex 链接/执行及新的 crate 外契约测试；不能只 `cargo check` 或用空 crate/禁 feature 替代。对比拆分前测试清单，核心与平台拆开后保留每个原测试的归属，数量可能因新增测试增加。
- 无 core 对平台的 path/normal/build/dev dependency；公开 API 输入输出满足第 5 节。源码扫描是补充证据，不替代真实 compile/link。
- libc 传递依赖按第 0 节记录为依赖库实现细节；若验收定义禁止它，停止宣布 C1 PASS。

### 8.2 新增非 Android 平台适配，核心源码/构建/依赖零修改

在 A/M/G 的核心与 host 装配检查通过后固定一个 core 基准（含整个 `native/core/**` 的逐文件 SHA-256），再执行 N1；最终 Android/Gradle 验收放在 N1 后。使用一个独立 Cargo workspace 的 host 适配包，使“新增平台”不需修改原 workspace members 或生产 lock。

N1 的 `native/platform-smoke/Cargo.toml`：

```toml
[package]
name = "carplay-platform-smoke"
version = "0.1.0"
edition = "2021"
publish = false
build = false

[lib]
name = "carplay_platform_smoke"
path = "src/lib.rs"
crate-type = ["rlib"]

[dependencies]
carplay-core = { path = "../core" }

[workspace]
resolver = "2"
```

src/lib.rs 是真正的非 JNI 平台适配及 tests，而非 `pub use carplay_core::*`：

1. 实现 `media::stats::Clock` 的 `now_ns` 与 `thread_cpu_ns`，在平台侧读取 `Instant` 并把单调时间传给核心；CPU 时间不可得时遵守已有 -1 契约。测试使用可控时钟回放，不能由 core 读取 OS 时间。
2. 实现 `DatagramSink`，使用 host 标准库 UDP loopback 发送、接收核心生成的 RTP 包；设置本地接收超时，检查序列/载荷结果和已存在的失败语义。没有网络外联、没有 Java/Android。
3. 使用 NCM `BulkOutcome` 适配一个内存传输完成源，覆盖 Interrupted/TimedOut/Completed 与关闭决策；没有 Linux usbdevfs 也能验证核心接口消费。
4. 至少直接调用一个 core 的具名会话/导航状态动作，证明消费的是公开接口；不读取 state 数组布局，不引用私有模块。

该适配以 Linux 和 macOS 为具体非 Android 目标；不宣称已实现完整桌面 CarPlay 播放器，也不由此推断 Windows/WASM/任意 OS 支持。CI Linux 的实际 OS 差异和本机 macOS 结果分别记录。

N1 先离线生成自己的 Cargo.lock，再只运行 locked；独立 target 目录避免借用 Android 产物：

```sh
MISE_OFFLINE=true mise exec -- cargo metadata --offline --manifest-path native/platform-smoke/Cargo.toml --format-version 1
MISE_OFFLINE=true mise exec -- env -u ANDROID_HOME -u ANDROID_SDK_ROOT -u ANDROID_NDK_HOME -u ANDROID_NDK -u CMAKE_TOOLCHAIN_FILE -u CARGO_BUILD_TARGET -u RUSTFLAGS CARGO_TARGET_DIR=/tmp/coplay-c1-smoke-<run-id> cargo test --offline --locked --manifest-path native/platform-smoke/Cargo.toml
MISE_OFFLINE=true mise exec -- cargo tree --offline --locked --manifest-path native/platform-smoke/Cargo.toml --target all -e normal,build,dev
MISE_OFFLINE=true mise exec -- cargo fmt --manifest-path native/platform-smoke/Cargo.toml --check
git diff --exit-code <C1-core-green-base> -- native/core native/Cargo.toml native/Cargo.lock
```

记录 core 基准前后逐文件摘要（含未提交内容的核对）和 N1 的完整新增文件清单；只允许 N1 三文件。core 下源码、tests、build.rs、Cargo.toml 任一变化均使“零修改”失败；根 workspace/lock 也不应变化。若 smoke 暴露缺失公开契约，回到对应 P owner 完成核心变更、重新立基准，再从独立 N1 开始，不能把这次修复混入“新增平台零修改”的证据。

## 9. 最终一次性绿树验证清单

以下为**后续 C1 实施完成**的验证清单，本轮不执行。准备批用定向测试；因本次改变全体 Rust 装配和 host JNI，最终整组有真实集成风险，需要一次完整交叉验证。

1. 文件与图：两份 manifest 完整内容、workspace 成员/默认成员、core 和 Android [lib] path/kind、锁定版本保持；`cargo metadata --offline --locked` 能解析，`cargo tree -p carplay-core` 无 JNI。core/platform 根必须存在、无旧 native/src、无 root 兼容或 `#[path]`，core 反向依赖为零。对照 P 前后新 public API 清单审阅具名值与封装。
2. 静态/工具：运行下面命令；规则 fixtures、真实路径注入、portability 和 receipt 测试都须通过，allowlist 保持空。

   ```sh
   git diff --check
   MISE_OFFLINE=true mise run architecture
   MISE_OFFLINE=true mise run portability
   MISE_OFFLINE=true mise run test:python
   MISE_OFFLINE=true mise exec -- cargo fmt --manifest-path native/Cargo.toml --all --check
   MISE_OFFLINE=true mise exec -- cargo clippy --offline --locked --manifest-path native/Cargo.toml --workspace --all-targets -- -D clippy::correctness -D clippy::suspicious
   ```

3. core：执行第 8.1 节的独立 host build/test（含 integration/doctests）。另运行两包 host lib tests，保留 platform 模拟 JNI 测试：

   ```sh
   MISE_OFFLINE=true mise exec -- cargo test --offline --locked --manifest-path native/Cargo.toml --workspace --lib
   MISE_OFFLINE=true mise exec -- cargo test --offline --locked --manifest-path native/Cargo.toml -p carplay-core --test core_contract
   ```

   Linux 必须实际执行 NCM errno→BulkOutcome、normalization→策略组合及 receiver 测试；macOS 的 cfg 排除不构成这些测试通过。Android-only vpipe 用后面的 Android 编译/目标环境验证。
4. Android ARM64：使用独有空 `CARGO_TARGET_DIR`，`MISE_OFFLINE=true CARGO_NET_OFFLINE=true mise exec -- bash scripts/check_rust_android_native.sh arm64-v8a`；必须产出 `.native/rust-android/arm64-v8a/libcarplay_media.so`、新 receipt、598 Java 名字清单，ARM64 基线逐行一致且 JNI_OnLoad 存在。保留 release profile/API 28/NDK 28.2.13676358。verbose 日志确认 core 的 Speex build 只运行一次；检查最终 `.so` 的 dynamic undefined 和 DT_NEEDED，条件见第 2.1 节。若验证脚本日志不含 verbose，单独为同一干净构建加 Cargo verbose，不以一次增量 no-op 日志证明 C 源编译。
5. JNI 不仅数名字：用迁移前后源码按函数名抽取完整 `extern "system"` 声明（参数和返回类型，多行支持），逐一比较 598 项及 JNI_OnLoad；仍保留原 cfg/调用约定。执行修改过的 JNI mock tests 和真实 host JVM suites。符号名字相同不代表签名或异常语义相同。
6. JVM/打包：安装条件具备后，运行一次项目参考集合，确保 host task 建的是 carplay-android，同名 lib 能加载，APK 内的 Rust 主库只有同名单一文件。

   ```sh
   mise run gradle :shared:testDebugUnitTest :mobile:testDebugUnitTest \
     :mobile:lintDebug :maphost:lintDebug :shared:lintDebug \
     :mobile:assembleDebug :maphost:assembleDebug
   ```

   核对 `stageRustAndroidInputs` receipt 与当前两个 crate 输入一致；复用现有 APK ABI 检查（默认仅 arm64-v8a）。保留既有其他 C 平台库，禁止新增 libcarplay_core.so/libopus.so/libspeex_echo.so。
7. N1：执行第 8.2 节，至少 Linux 的适配实际运行、core diff/摘要零变化；保留 macOS host 结果。CI1 之后 required check 必须真正完成，不将 pending 当通过。
8. ARMv7/x86_64 是显式 opt-in 验证：若 C1 交付声称三 ABI 支持，应预装对应 Rust targets 后执行 `MISE_OFFLINE=true CARGO_NET_OFFLINE=true mise exec -- bash scripts/check_rust_android_native.sh arm64-v8a armeabi-v7a x86_64` 并比较导出。若只执行 ARM64，在验收记录标明另两 ABI 未验证，不自动提升为全 ABI PASS。
9. 设备验收另记：ECARX/API 28 的 load、配对、音视频/Opus/AEC、关闭重连及有线 NCM 冒烟；不旋转屏幕、不新增 ADB 运行依赖。没有设备证据时可报告构建/架构门禁通过，但保留 Z1 U2/U4 的目标运行缺口，不宣称全车组合完成。

## 10. Z1 遗留风险、阻塞与最小回滚

| Z1 项 | C1 处置 | 销项证据/阻塞 |
| --- | --- | --- |
| R1 门禁覆盖 | 迁新扫描根、源根存在断言、多行 cfg、正反 fixtures；图检查与真实编译补充词法门禁 | 不扩大空 allowlist。扫描不能证明全部公开 API 语义。 |
| R2 公开面（当前 81 个 pub(crate) 文件） | 第 5 节按 owner 收敛、外部 integration tests、私有状态不整批开放 | **最大工作量风险**；真实调用可能要求更细批次。不得用自动 public 替换把编译通过当完成。 |
| R3 Speex/Opus 装配 | Speex build 移 core，路径修正，原生静态依赖传到唯一 cdylib；Opus 指针封装 | 独立核心真实 DSP 测试 + 干净 Android link；未定义 C 符号/重复编译/动态依赖均阻塞发布。 |
| R4 门禁/CI 路径 | 6 个 Rust 规则、root 新规则、目录 fixtures、host Gradle、JNI scan 和指纹全覆盖 | 特别防止旧 `native/src` 消失后脚本假绿，及 host task 只构建默认 core rlib。 |
| R5 第三方目标支持 | 固定 ring/libopus/cc/CMake 版本，Linux/macOS adapter 实跑 | 不从 core 零 cfg 推定任意 OS 可用；禁止暗换依赖。严格传递零 libc 要求是额外阻塞，见第 0 节。 |
| U1 独立核心 | 独立 `-p carplay-core` build/test 和无 JNI 可达依赖图 | workspace --no-deps metadata 或 `--no-default-features` 不能替代。 |
| U2 ABI/设备 | 固定 598+1 名字、完整 Rust 声明对比、JNI/JVM/Android/设备分层验证 | 本计划和 Z1 PASS 都不提供新 C1 设备通过证据。 |
| U3 ≤12 独立激活 | 准备批可独立；迁移按保守路径 ≤12 审阅，但 A/M/G 原子集成 | 若每个 ≤12 片段必须可独立合并则仍阻塞，不假定一次目录移动只算一文件。 |
| 第 10 节 U4 目标 cfg 隐藏测试 | Linux 跑 NCM/receiver；Android 编译/运行 vpipe | macOS host tests 与 ARM64 编译分别不能替代目标运行。 |

**最小回滚：**

- P 批在旧单 crate 中逐 owner 保持可编译；失败只撤销该批自有改动，保留已通过的准备批。
- A/M/G 作为一个集成单元交付；链接、ABI 或 staging 失败时整体撤回该单元，恢复旧 `native/Cargo.toml`/lock/build.rs/入口/目录、脚本/Gradle/规则和相应说明。不只回退 manifest 留半棵树。
- N1/CI1 可独立撤回其新增 adapter 和调用；不需修改 core 来“回滚适配”。
- 构建产物/receipt 绑定源码：回滚后按恢复的源码重建或使用明确匹配的已有 receipt，不能将新 `.so` 配旧摘要。只处理本次产物目录，不能清空用户缓存或无关工作。
- 不执行 `reset --hard`、`clean` 或覆盖工作区；尤其保留已有 `docs/TESTING.md` 改动。回滚操作留给后续已授权实施，本轮不运行任何 git 写命令。

## 11. 建议第一批

先做 **P-T1（4 文件）**，在当前单 crate 内建立第一个实际 crate 外可消费的具名契约：

1. `native/src/transport/ncm/mod.rs`：仅使 `bulk_io` 窄模块可达。
2. `native/src/transport/ncm/bulk_io.rs`：只公开 BulkOutcome、WriteOutcome、read_bulk、write_ntb，保留常量/策略内部实现和原九项测试。
3. `native/src/platform/transport/ncm_engine.rs`：按新契约复核调用；OS errno/ioctl/cancel 归一化仍在这里，不改 wire。
4. 新 `native/tests/core_contract.rs`：以 `carplay_media::transport::ncm::bulk_io` 从 crate 外调用，覆盖关闭、短完成和中断不重放；不添加 JNI 或 OS 依赖。

运行 PRE（owner=transport）及 Linux `platform::transport::` 定向测试；macOS 仅可记录核心测试通过，不能冒称 Linux 分支已跑。此批不动 manifest、目录布局、锁文件或 Android 导出，可单独审阅和编译验证。完成后继续按第 5 节各 owner 收敛，最后才启动物理激活。
