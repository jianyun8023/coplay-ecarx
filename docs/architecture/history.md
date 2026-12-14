# 迁移开销与阶段验收

[返回技术架构](../ARCHITECTURE.zh-CN.md) · [当前验收矩阵](../RUST_CORE_REMAINING.zh-CN.md) · [当前实现](ownership.md)

本页保留迁移前的测量和各批次的验收目标。复查某项结论时，请对照当时的设备、版本和采样条件。

## 5. 迁移前的开销与测量依据

| 路径 | 迁移前实现 | 每包 / 每帧的 Java 侧工作 |
| --- | --- | --- |
| 视频接收 | `ScreenStream` 用 `InputStream` 读头和体 → `NativeChacha`（Rust）解密到新数组 → Kotlin 原地转 Annex B → 经 `LinkedBlockingQueue` 交给解码线程 → `ByteBuffer.put` 拷进输入缓冲 | 每帧一个与帧等长的新数组（关键帧达数百 KB）；解码前再扫描一次 NAL |
| UDP 音频 | `AudioStream` 每包复制 wire、AAD、密文、nonce、明文、RTP 拼接共约 6 个数组 → 渲染队列 → 再复制 payload → MediaCodec | 每秒数百个小对象 |
| 缓冲音乐 | `DataInputStream` 每帧新数组，解密再拼接 | 同上 |
| 麦克风 | `AudioRecord` → Speex AEC（C/JNI）→ libopus（C/JNI）→ Kotlin 打包、Java Cipher 封装、`DatagramSocket.send` | 每 20 ms 三次跨 JNI，多次拷贝 |
| 有线 | iPhone → USB bulk（Java `UsbRequest`）→ NTB16 解析（Kotlin）→ tun fd → 内核 TCP → 回到 Java 套接字 | 所有字节两次经过 Java |

已测数据（小米 8，2026-11-11，原生 ChaCha 与 Java 对照，同等负载）：

- 视频主屏解密平均 385 µs → 81 µs，但接收线程每包 CPU 只从 934 µs 降到 768 µs；单换解密只省一小部分，其余在套接字读、对象分配和线程交接上。接收线程内核态约占 35–40%。
- 整进程约占一个核的 39–46%。
- 实车：视频输入拷贝约 29 µs/帧，不是主要成本（`analysis/20261110-car-codec-kit`，工作区）。

这些数据用于选择迁移方向。后续实验确认的主要收益来自视频解码循环变化；不能把减少数组分配直接等同于已测得的 GC 或体感改善。

## 7. 分阶段与验收

以下是已完成源码迁移时使用的阶段与验收目标：阶段 1 经 PR #94、阶段 2–6 经 PR #97 合入。表中目标不代表每项已在所有硬件／版本通过；当前状态见[验收矩阵](../RUST_CORE_REMAINING.zh-CN.md)。小米 8 台架对照与实车验收分别记录，不能互相替代。

| 阶段 | 内容 | 验收 |
| --- | --- | --- |
| 0 | 基线：60 fps 会话 + 音乐，记录各线程与整进程 CPU、每包接收耗时、恢复次数 | 两轮可复现的数字 |
| 1 | 接收与开封：视频、UDP 音频、缓冲音乐；池化包句柄，解码器从包直接拷入输入缓冲 | 接收线程每包 CPU 下降；包无泄漏（`pooled` 稳定）；无新增恢复、欠载 |
| 2 | 音频解码与 PCM 处理（libopus、LPCM、PCM 步骤；AAC 输出经直接缓冲） | 与 Kotlin 实现同一黄金向量；Siri 走原生 Opus；导航衰减、通话路由、焦点不变 |
| 3 | 视频解码循环：NDK `AMediaCodec` 异步模式，回调只排队、专用喂帧线程调用编解码器；Rust 内节拍、关键帧门控与背压恢复 | `MediaCodec_loop` 与解码线程 CPU 下降；首帧、恢复、Surface 切换与停放行为不变 |
| 4 | 音频输出：AAudio（按 usage 路由的音乐与导航），通话、Siri 与旧式流类型保留 `AudioTrack`；焦点压低音量改为 PCM 增益，时钟微调改为 Rust 重采样 | 实车各声道路由、焦点、欠载不变 |
| 5 | 麦克风发送：libopus 编码、RTP、封装、`sendto` 一次调用；采集仍是 `AudioRecord`（车机麦克风策略与平台音效挂在它的会话上），Speex 回声消除仍是原 C 库 | Siri 与通话实车可用；同输入下上行包与 Kotlin 逐字节一致 |
| 6 | 有线 NCM ↔ tun：usbdevfs 同步 bulk、NTB16 重组与重同步、邻居通告修补、流量计数全在 Rust | 有线连接、断开、重连实车可用；有线帧率与 CPU 对照 |

阶段 0 / 1 结果（小米 8，Android 15，请求 60 fps，两路视频合计约 57 个接收消息/秒，并播放音乐；A/B/A/B 各 300 秒，2026-11-11）。两路均值约为 22 和 35，日志没有流 ID，不把合计值写成主屏帧率：

| 指标 | 基线 A1 / A2 | 阶段 1 B1 / B2 |
| --- | --- | --- |
| 整进程 CPU（一个核） | 50.7% / 50.8% | 49.7% / 50.2% |
| 视频接收线程 | 3.55% / 3.75%，每帧 633 / 666 µs | 3.21% / 3.26%，每帧 571 / 578 µs |
| 音乐接收线程 | 0.61% / 0.62%，每包 132 µs | 0.34% / 0.34%，每包 73 / 72 µs |
| 未释放的包（`pooled` 峰值） | — | 8 |

接收线程每帧 / 每包 CPU 分别降约 11% 与 45%；整进程只降约 0.8 个点，在噪声范围内。

阶段 2–5 结果（同一台架与流程，2026-11-12）：

| 指标 | 基线 A | 阶段 1–3（C1 / C2） | 阶段 1–5（D1 / D2） |
| --- | --- | --- | --- |
| 整进程 CPU | 50.7% / 50.8% | 40.7% / 40.5% | 41.3% / 41.6% |
| `MediaCodec_loop` | 16.3% / 16.2% | 9.4% / 9.2% | 9.3% / 9.3% |
| 视频解码（Kotlin worker → Rust 喂帧线程 + NDK 回调线程） | 9.0% / 8.9% | 0.4% + 2.0% + 2.2% | 0.4% + 2.0% + 2.2–2.4% |
| `carplay-audio` | 6.6% / 6.5% | 7.2% / 7.1% | 7.4% / 7.4% |

包含原生视频解码循环的 C 版本比 A 基线低约 10.16 个百分点（20.0%）；主要线程下降与视频循环变化相符，但这不是单一改动的隔离实验。D 版本约为 41.45%，比 C 均值高约 0.87 个百分点，没有测出 AAudio 带来的 CPU 改善。台架日志观察到 AAudio 使用 AudioStreamTrack，尚不能推断 753 车机的 MMAP 能力或实际延迟。台架 GC 线程 CPU 接近计数精度下限，没有测得明确的 GC 收益。当前验收边界见[验收矩阵](../RUST_CORE_REMAINING.zh-CN.md)。

测量方法：接收线程 CPU 取 `/proc/<pid>/task/*/stat` 的 utime/stime，会话日志里的 `Receive:` 心跳行给出每包读、处理与解密耗时；A/B 为同一流程构建的两个 release 车测包交替安装，脚本与原始结果放在本地工作区，结论回填到本节或平台笔记。

## 版本与来源记录

### v150 实车路径

实车日志中，18 次首输入和 18 次首渲染均走原生视频路径。接收统计为 `impl=rust`，PCM 为 `native=true`，Siri 发送端为 `native encoder=libopus`。这些记录只覆盖当时实际运行的路径。[平台能力分支](ownership.md#编解码与平台能力)仍按运行条件选择。

### RTSP 兼容性

首次 Rust 迁移时对照 LIVI `6ac88bab7351a39b0cffac20c5dcf92ca848319b` 的 rtsp.rs／ts_vectors：其 16 MiB body、leading-digit 长度解析、非 ASCII 等规则与本项目不同，因此当时移植本仓库行为，保留 16 KiB header／1 MiB body 上限；标准 RTSP／500 响应与其向量逐字节相同。没有复制 LIVI 文件或导入依赖。2026-11-24 按兼容契约独立替换 bplist/RTSP 的 Rust、JNI 和 Kotlin 门面，旧测试单独保留原许可；过程与限定范围见[来源记录](../licenses/CoPlay-source-provenance.md#bplist-与-rtsp)，当前职责见[协议指南](../agent-guides/PROTOCOLS.md#control-framing-plist-and-iap2)。

### 迁移时的代码规模

历史基线：2026-11-24 在 `coplay` 的 `00a69260`（`build(native): add a portability ratchet for the Rust core`）复核；当时扫描范围为 `native/src/**/*.rs`，核心债务按排除 `native/src/platform/` 后的脚本口径计数：

| 指标 | 基线 | 口径 |
| --- | --- | --- |
| 核心债务文件数 | 77 | 命中 `jni_sys\|JNIEnv` 或 `cfg\([^)]*target_os` 的文件去重并集；其中 JNI 74 个、cfg 5 个，二者重叠 2 个。 |
| `platform/` 外的 `cfg(...target_os...)` 属性数 | 19 | 按属性计数，不按 `target_os` 出现次数或文件数；复核包含跨行属性。 |
| `platform/` 行数 | 815 | 该目录全部 4 个 `.rs` 文件的物理行数，包含注释和空行。 |

当前约束见[可移植性检查](rust-core.md#现状基线与棘轮)。
