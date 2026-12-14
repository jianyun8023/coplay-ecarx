# 协议、会话与各路径实现

[返回技术架构](../ARCHITECTURE.zh-CN.md) · [核心与平台约束](rust-core.md) · [会话生命周期](session-lifecycle.md)

生产核心 facade 必须加载 Rust；独立旧算法只供测试对照，库加载失败显式上报。Bouncy Castle 已从 shared 生产依赖移除，仅作测试 oracle。AudioTrack、MediaCodec、AAudio 等真实硬件／SDK 能力回退保留。历史候选的双 ABI／设备结果仅适用于其构建源码；各批 JNI／R8／设备验收见[验收矩阵与历史审计](../RUST_CORE_REMAINING.zh-CN.md)，不能用历史记录替代当前变更验收。

## shared 包索引

| 包 | 内容 |
| --- | --- |
| `orchestration` | `CarPlayController`／`WirelessRun`：执行 Rust 会话／恢复／watchdog owner 返回的动作，持有 SDK 资源、回调及线程交接；保留状态发布契约。 |
| `bluetooth`、`transport`、`iap2`、`mfi` | 蓝牙 RFCOMM、iAP2 链路与消息、USB（usbmux / NCM）、MFi 认证和连接失败契约。 |
| `network` | 热点配置及校验、车机热点、本地热点、现有 Wi-Fi、Bonjour、有线用的 `CarPlayVpnService` 与 IPv6 NCM 桥。 |
| `airplay` | AirPlay 控制会话（RTSP、配对、加密控制通道、bplist）与各媒体流的接收端（`ScreenStream`、`AudioStream`、`BufferedAudioStream`）。 |
| `media` | 渲染与采集：`AndroidMediaSink`、`VideoDecoder`、`AudioRenderer`、`MicrophoneUplink`、音频焦点与路由。 |
| `hud`、`location`、`glance` | 仪表 / HUD 导航输出、车辆信号、定位上送。 |

<a id="63-协议会话和领域首批"></a>

## 控制协议与配对

协议样本、固定来源与独立契约的区别见[向量清单](../PROTOCOL_VECTORS.zh-CN.md)。实车验证范围见[验收矩阵](../RUST_CORE_REMAINING.zh-CN.md)。

- `protocols::iap2_body` 持有 CSM 参数编码／解析、长度校验、顺序与重复项，以及 builder 的未知／类型／重复／必选字段规则。`iap2_wire`持有标量、列表／NUL 布局和 reader 字段长度校验；Kotlin 只保留 DTO、描述性 schema、builder／reader 接口及平台 UTF-8 转换，schema 错误由 Rust 返回输入索引，保留 UTF-16 字段名。encode 保留 65529 字节 body 上限，standalone parse 沿用更宽的旧输入合同；独立旧算法移至 pure testCore，不进入生产。R8 保留 DTO 及协议异常类名／现有构造器。
- `protocols::iap2_csm` 持有 65535 字节有界的外层分帧、重同步与 link 分块；`iap2_link` 持有同步协商、序号／ACK／窗口、重传、有限队列和定时器。同步 facade 串行使用／销毁，worker 用`use`持有 link owner；旧完整算法只留测试源码，生产不回退。对照 LIVI `6ac88bab7351a39b0cffac20c5dcf92ca848319b` 的`iap2-csm/src/lib.rs`与`iap2-link/src/lib.rs`：保留本仓库严格分块校验、peer 长度校验、有界输入／输出／事件、Dead 清空语义、原始非 control session payload 及 Long wrapping 时钟；没有导入 LIVI crate 或运行时。
- `protocols::timing`持有 NTP request／peer／sample／filter 状态，保留 2 次选择、8 样本窗、128ms／1⁄8 slew 和 Java rounding／Long wrapping；socket 和采钟留 Kotlin。
- `protocols::rtsp::Input` 保存控制通道和事件通道尚未消费的加密与明文数据。平台负责套接字读写和 PKIX 身份材料适配。
- `RtspMessage` 的公开 DTO 与调用入口不变；Rust 解析合包／分片、限制头／体大小、生成响应，JNI 直接构造 Request／Parsed。边界保留 Kotlin US_ASCII 替换、trim／大小写、Content-Length、NUL、重复头和响应顺序语义；错误继续抛 ProtocolException。JNI 使用 UTF-16 并按消息释放局部引用，R8 保留 DTO 名称／构造器。
- `protocols::airplay` 持有 `/info` 能力、固定 event／command、Bonjour TXT／connect probe 编码，SETUP streams-vs-peer／远程命令信封选择，控制命令解释（noise／duck／UI kind／navigationEntity），以及 SETUP 流字段解释、回复布局、DataStream-Salt 密钥派生和麦克风参数规则（audioType 请求规则含显式 input 优先、等待下行标志、端口范围、Opus 帧长／码率／时钟，参数复用 `media::audio::packetizer`）。Kotlin 保留 audioType／UUID 的平台文本转换、socket 绑定、MicrophoneConfig DTO 和实际执行；feedback／buffered 仍用的无符号回复编码留在各自 owner 旁。`media::audio::{routing, echo}` 持有路由与 speaker fallback、far-end PCM 和 capture clock；buffered owner 也持有 anchor／feedback 回复 schema 和 NTP 换算。Java bplist 数值／字符串转换与实际 SDK 执行继续保留。

### 密钥与控制通道

加密原语接收定长密钥，JNI 承担 JVM 数组、范围和异常边界；媒体 StreamKey 原地解密不新增成功帧分配。PairVerify 的本次 transcript 与保留的验证结果分开存储；PairSetup 返回类型化的保存动作及请求密钥快照，由 JNI 在状态锁外执行存储回调，活动原生引用覆盖重入/关闭。Kotlin 继续只管理同步句柄与平台存储，不引入第二套协议状态或引用计数。许可与测试材料的边界见[来源记录](../licenses/CoPlay-source-provenance.md#crypto与配对)。

- `ControlCipher` 的分帧、AEAD 与双向 wrapping nonce counter 由 Rust 持有。Kotlin 以同步的 Closeable owner 串行使用／释放句柄；AirPlaySession 关闭 control 和 event owner，拒绝关闭后的迟到安装，并在等待 event 写锁前关闭 socket 以唤醒阻塞写。保留空输入加密帧、u16 解密长度、部分帧 rest identity 及认证失败前已成功帧的计数进度。独立替换后直接使用既有 ring API，在每次调用的输出缓冲中就地处理帧；JNI 直接使用 jni-sys，Kotlin 只以零句柄表示关闭，职责与锁边界不变。过程见[ControlCipher 来源记录](../licenses/CoPlay-source-provenance.md#controlcipher)。
- `PairVerify` 的完整 M1/M2/M3/M4、临时／shared／加密 key、验证状态与 control keys 由 Rust 持有；同步 facade 和 Session 管理释放。Kotlin 只保留实时 PairingStore 查询及平台 UTF-8，JNI 显式保留回调／DTO 签名。保留 M2 阶段 shared 可读、M1 部分失败更新顺序、旧验证结果不被新／失败握手清空、长 key 前 32 字节计算而完整 raw 参与签名。原生边界保留 BC1.79 的 Ed25519 编码拒绝范围，拒绝低阶／非规范公钥。PairSetup／SRP 完整 M1–M6、proof 和签名状态也已迁入 Rust；保留 save-before-sign、close／重入顺序。身份与配对存储、JCA 硬件密钥及 MFi 真实 I/O 留 Kotlin，DER／raw 转换已原生化。SRP 模幂仍是与原 BigInteger 同类的 variable-time 实现，不作 constant-time 承诺。

## 会话与传输

Rust 管理控制器和 VPN 的代际、握手时限、看门狗与流协商。Kotlin 调度平台动作，返回结果时携带发起动作的代际。`session::wired_stack` 决定有线配对、CarKit 重试和最终结果。`session::airplay::after_response` 决定何时启用控制加密。

- `session::airplay`持有 RTSP route、feature、stream／timing claim、TEARDOWN、night／navigation 关联及本会话远程控制流 ID 的分配；平台 socket、cipher 安装、DTO 和回调留 Kotlin。
- `session::iap2_handshake`唯一持有 Identification／MFi／wired／wireless 的实际下一动作、消息分派、一次安全省略重试、Wi-Fi 前 5 后 2 预算、StartAgain、计数及 deadline 算术；Kotlin 保留证书／签名、I/O、取消与回调，不再镜像 stage 或重试集合。
- `Iap2ControlDeadline` 的有限认证窗口、认证后无限模式与 30 秒 poll 上限由 Rust 决定；Kotlin 保留时钟与原 Iap2WiredControlClient I/O。两 Long token 原样保留全部时间／预算位，认证无限态用独立空 token 表示；不分配 native 堆句柄。保留 Long wrapping、回拨、向上取整与时钟重入的单次查询快照，无限认证后不再读取时钟。
- `WirelessRunState` 的生命周期、handoff、tunnelReady 与首次失败由 Rust 查询／转移。Kotlin 只串行保存一个 opaque value token，不解释其编码，不分配 native 堆句柄。关闭后首次迟到失败沿用相同转移规则；controller 代际、关闭计划及超时决策已接入 Rust，原资源锁和平台动作留 Kotlin；无线 state／recovery 生产回退已移出，独立旧实现留 testCore。
- `WirelessBootstrapRecovery` 用 Rust value token 持有 run 预算与 attempt 状态，并决定 Java Throwable facts 的终止／重试／超时包装。保留一次 connect retry、一次 fallback、一次 bootstrap retry、400／800 ms 等待、验证及资源执行顺序；Kotlin 仅保留平台异常描述、100 ms 可取消等待、watchdog 调度与实际资源动作。
- `session::{network_address, hotspot_recovery}` 持有热点地址／alternate 选择、scoped IPv6 readiness、首个 TCP 失败后的 family-flip 证据门槛、preferred-family deadline、稳定样本确认及 radio-return／outage 时间窗。SDK 接口识别、地址能力分类、取消、采样、等待和配置持久化保留 Kotlin。
- `transport::usbmux`持有可选 1004B padding、mux／TCP 序号、窗口、队列、16KiB 分片和 send-success commit；Kotlin 保留真实 I/O 和等待。关闭后的尾队列是 Rust 解释的不透明 GC 值，native heap 释放。`transport::lockdown` 已持有 XML／plist framing 和 Pair／StartSession／StartService 流程；Kotlin 保留 socket、等待及 PKIX 身份／存储适配。
- wired USB 结果携带所属 run，取消／换代后迟到的 Connected 在交接边界释放。mux 发布与 close 用既有 resource monitor 排序，锁内不做 I/O 或关闭。USB pipe 只交给 factory 一次，局部 finally 只关自己的 startup watchdog，不能终止替代 run；controller／CSM／VPN 代际和资源交接决策已由 Rust token 持有，SDK 关闭与 I/O 保持在现有资源锁之外。

跨控制器的[重试预算与重置条件](session-lifecycle.md#重试预算与重置条件)由宿主恢复策略统一管理。

<a id="64-各路径的实现"></a>

## 媒体收发与输出

| 路径 | 当前实现 |
| --- | --- |
| 视频 | Rust：`recv` 进池化缓冲 → 原地开封 → 原地 AVCC→Annex B、解析 NAL 类型 → route 直接分发至解码队列 → NDK `AMediaCodec` 异步循环。关键帧门控、输入背压恢复、按 iPhone 帧时间的节拍与统计在 Rust；`VideoDecoder` 的 worker 处理配置、Surface、镜像、停放与 Rust 发来的事件（要关键帧、要解码器、重建、出错）。无原生 pipe 的目标保留句柄回调路径。 |
| UDP 音频 | Rust 接收、开封并默认直入 renderer Rust 队列；诊断 wiretap 保留原生包句柄交付。Opus 用 libopus 解码；AAC 的组装、输入调度和提交由 Rust 经 JNI 完成，解码保留系统 MediaCodec；LPCM 字节序、通话高通、有声检测、导航衰减与淡入在 Rust 处理。音乐和导航的 usage 路径尝试 AAudio；通话、Siri、旧式流类型及打开失败时使用 `AudioTrack`。 |
| 缓冲音乐 | Rust 读长度前缀、开封并直接入有界队列，拥有锚点、SETRATE／FLUSH、暂停预填保留、填充节奏与 TCP 回压；Android worker 拉取核心发送步骤，串行执行平台开始／交付／停止。 |
| 麦克风 | Kotlin 保留 AudioRecord／timestamp／音效会话与重启取消。Rust 持有分帧、采集时钟、回声引用、统计、编码／RTP／加密／UDP socket；Speex C 直接处理原生缓冲。无 Kotlin 数据处理或 Java 发送回退。 |
| 有线 | Kotlin 保留 USB 接口认领、VPN 与生命周期。Rust 引擎负责 usbdevfs 同步 bulk、NTB16 重组、邻居通告修补与 tun 转发。引擎启动失败时释放 USB 和 tun，并向连接流程报告错误。 |

### 编解码与平台能力

- 视频统一使用 Rust／NDK 管线。API 低于 28 或管线创建失败时显式报错。保留 Java 硬件能力探测、原生编解码器重试、软解和厂商参数降级。
- 按 usage 路由的音乐与导航流尝试 AAudio，打开失败时回退到 `AudioTrack`。通话、Siri 和指定旧式流类型的流保留 `AudioTrack`。AAudio 路径用 Rust PCM 增益处理焦点衰减，用重采样处理原先由 `AudioTrack.setPlaybackRate` 执行的时钟微调。AAC 输入由 Rust 组装并按既有等待预算提交，解码仍由系统 Google AAC 完成（实车上高通 AAC 解码器创建失败，见平台笔记）。
- `media::audio::renderer` 分派 LPCM、AAC 与 Opus。平台创建、配置和关闭 MediaCodec，Rust 通过 JNI 驱动输入输出循环并复用 PCM 缓冲。原生 PCM 仅在同步写回调期间借用，释放编解码器输出后才能写入 AudioTrack／AAudio。
- 麦克风使用原生 UDP 和 libopus。初始化失败时上报错误并释放录音器。Speex C、平台 AEC、厂商麦克风授权和 HUD 显示接口按车机能力选择。

### 缓冲音乐与采集

缓冲音频 SETUP 的 shk／AAC／ct／spf 解释及 type／dataPort／audioBufferSize 回复布局已收归`protocols::airplay::setup`，NativeAirPlayProtocol 一次转为具名计划。控制请求的 method、rate、rtpTime、flushUntilTS 解释归现有 `media::audio::buffered`，继续复用锚点、队列与回复 owner。保留 Java Number 方法及原读取顺序、缺省／拒绝行为，Kotlin 传完整 Long 与 presence，buffered JNI 执行 U32 转换；缺失不与负时间戳混用，只有合法 SETRATE 才读取 NTP。Kotlin 继续查找流、读取 peer、创建和绑定端口、执行控制及清理动作，资源锁与退休屏障不变。

- `media::audio::scheduler` 持有输出记账、unsigned head、playback／prebuffer、容量内启动门限、写入分块／结果动作、重缓冲／尾包期限、buffer 校准和导航路由决策。worker 惰性分配，同 worker reset／释放；平台 play／pause 成功后才回报 Rust，不在 core 锁内调用 SDK。压缩包始终由 Rust 队列持有，UDP RTP 直连路径通过 `media::audio::route` 投递并回报队列事件，旧 Kotlin 恢复算法只留 testCore。普通音频 feedback 的锚点、sampleTime 计算与单流回复 entry 也归 `media::audio::route`：Kotlin 在原有时点读取时钟、提交实际流启动并在发送前取回完整 entry；buffered 的回复 schema 不变。`media::video::selection`持有软硬解选择、重试与 probe 计划，保留首个非 alias、2000／30000ms、Long wrapping 和 callback 后才推进重试的顺序；平台保留 Char 折叠、枚举／create／sleep。
- `media::audio::{capture, uplink}` 持有采集分帧／残留、capture clock、逐帧 echo lease、样本统计／报告窗口、Opus／PCM、RTP／加密；UDP socket 由 `platform::media::{capture, uplink}` 持有。Speex C 在原生帧内完成转换／AEC／写回。Kotlin 保留 AudioRecord 读取、timestamp 事实、effects、重启取消及诊断文字。原生创建失败终止启动，不再有 Java 发送或 SDK Opus 编码后备；`packetizer` 保留帧长／时钟／MTU 配置与 wire 门面，复用 `uplink::seal`。

跨会话替换和停止条件见[媒体输出何时可以停止](session-lifecycle.md#媒体输出何时可以停止)。

### 播放与平台结果提交

- `session::playback` 持有 0x5001 NowPlaying 增量字段解析／保留／清空——主媒体与 Glance 两种投影都在这里（Glance 在播放状态 1/3/4 认为在播、显式空标题同时清除保留歌手），以及导航播放 renderer lease、quiet tail 与路由／priority voice 聚合。Kotlin 只发布不可变 DTO 并提供平台 UTF-8／trim、时钟与 renderer token 引用；Glance 卡片的标题／歌手组合与 UTF-16LE 255 字节裁剪留在 Kotlin。字段缺失、畸形字段和空文本保持原合同。
- `session::playback` 还持有宿主自动播放的重复激活决策、蓝牙等待计数、等待／发送／放弃规则及 3 秒首次等待、2 秒延期、最多五次延期的校准。Kotlin 保留最近 session 引用和身份比较、设置／蓝牙 SDK 查询、诊断序号、Handler、取消入口及实际 Play 发送。新 session 先移除旧回调、占用引用、重置预算，再读取模式；模式关闭、发送被拒、耗尽或取消均不为同一最近 session 重新排队，A→B→A 仍可重新占用。接管已有 session 仅占用引用，不额外播放。第六次检查蓝牙关闭仍可发送，开启则放弃；相对延期不改成 13 秒硬截止。回调先检查 shutdown／session 再读 SDK，NowPlaying 仅作日志；重复激活不能跳过前面的蓝牙让位，onStop 不取消，session-ended／销毁取消及 shutdown 门禁保留原位置。

| 状态 | Rust 唯一决策方 | Kotlin 保留 |
| --- | --- | --- |
| 视频配置与关键帧 | 配置候选推进、拒绝／降级、首帧状态、最近配置与重复判断；主动刷新与自动恢复共用 pipe 内的关键帧节流时间。帧队列、背压与参考链也只在 vpipe。 | codec 操作结果、Surface／GL、能力枚举、硬件探测、简单控制邮箱（`VideoControlMailbox`：FIFO、可中断、关闭唤醒、Detach 排空）与资源锁。 |
| 封面恢复与队列 | 曲目识别、代际、一次发送预算、取消规则、版本淘汰、内容去重和缓存淘汰。 | Handler／Executor、发送和解码、图片引用／回收、平台会话对象身份、媒体发布；Kotlin 门面以具名结果消费 artwork 队列快照，业务不再读取变长布局。 |
| MediaCenter | 播放申请条件、忽略 transfer ID 的发布比较及平台调用完成后的快照提交。 | Binder 注册／调用／清理、调用返回值及超时／不确定结果保护。 |
| 音频恢复与导航提示音 | 录音读错／持续无音频的独立重试预算；duck、可听流计数与释放延迟；音频焦点的通道优先级、请求意图与各通道目标增益。 | AudioRecord 重启与取消、AudioFocusRequest／Runnable 身份、实际授权结果、active 输出表、应用音量记账、时钟及 AEC／renderer 资源寿命。 |

平台动作返回后再按原有时点提交核心结果：读错重启成功才计数，持续无音频则每次尝试都计数；MediaCenter 正常返回但拒绝发布仍记录已尝试的快照，超时或会话失效不提交。测试专用的视频计时与参考链门面不再进入生产 Kotlin 源集。

## 车辆、导航与输入

- `Iap2VehicleStatus.update` 将 EV 快照的范围／电量／能量转换交给 Rust；保留未知能量省略、负值钳零、u32 溢出拒绝、缩放／舍入、NaN 拒绝和无穷钳制。对照 LIVI `870d26441e073cdb802c427c5ae8833dba694951` 的 iap2-csm vehicle_status 字段／类型一致；livi-cp vehicle_state 属于另一车辆特征协议，不能替代该参数体。SDK provider、订阅和 Iap2Frame 包装继续使用 Kotlin。
- Rust `hid` 持有二指触摸、旋钮、媒体及电话报告和四类 descriptor 的编码，`touch_slots` 持有 pointer→slot 状态并合成报告。Kotlin 保留 UID／元数据、Android 输入及显示尺寸；facade 串行使用／关闭句柄，关闭后的迟到报告安全返回 false。保留按 slot id 首次匹配、Android Math.round 与低 16 位截断；这些与 LIVI 的列表顺序／饱和规则不同。
- `vehicle::identification` 编组 20／21 的字段与重复连接器；名称经既有平台字符串 codec，保留畸形 UTF-16 替换、NUL 拒绝及既有参数／body 预算。`vehicle_speed` 持有 PASCD 布局与 XOR／CRLF，平台 Formatter 保留舍入、负零及非有限数拼写。`cluster_arrow／lane_icon／day_night` 持有 OEM 纯转换，车机适配保留；status0 且 angles 为空仍以原始 highlight 推断方向，不激活高亮。
- `vehicle::route_guidance::lane_update` 复用共享 iAP2 body parser 解析完整 0x5204，保留 known-field duplicate 的精确长度、稳定 lane index 排序、角度 wire 顺序与 ±1000 unknown 值，空 body 才是清空。Glance／HUD 调用原 facade 获取不可变 DTO。
- PASCD／VehicleSpeedLocationProvider 的生产车速源已接入：`EcarxVehicleSpeedSource` 读取 ECARX `ISensor` 1048832（m/s）并经 VHAL `GEAR_SELECTION` 取得挡位，平台笔记已登记接口与单位；真实车机已记录订阅路径，完整动态数据链和服务断线恢复仍需对应证据。详见[车速专项复核](../benchmarks/vehicle-speed-2026-11-14.md)。
- `protocols::mqtt` 解析 MQTT 字节、ACK 与消息，并维护发布和观察状态。宿主保存不透明 GC token，仅 Rust 解释和更新。兼容解析使用平台 JSONObject。`vehicle::hud` 管理投屏重试、32 项车道缓存和发布快照。

### 方向盘按键

`vehicle::wheel_keys` 持有按键配对消费及 Siri 纯时间规则；每个消费者保存独立 opaque 值，Kotlin 保留 Any 键映射及原 equals/hashCode 语义。未记录、已放行和已消费有别：孤立 repeat 不建记录，UP 先移除记录再取消费结果；只有未记录的首次 DOWN 调用 `decide()`，正常返回后才提交，并保留原 Action。回调异常不提交，重入时外层结果仍最后写入。不增加全局键表、超时或 session 重置。单击与双击在同一实例共享可空时间戳：400 ms 单击过滤被拒也更新起点，双击 180 ms 至配置上限含两端，确认后清起点；保留 Long wrapping，非法上限在状态更新前抛异常。时间读取、Android 事件与设置、session 引用及 Handler 留 Kotlin；Host／服务的 pending、1500 ms 释放窗口及 VoiceKeyPair 不在本批迁移范围。

## Kotlin 宿主后续治理

以下列出修改相关代码时需要核对的行为。治理方向仍待实施。

| 优先级 | 热区和触发条件 | 治理方向 |
| --- | --- | --- |
| 高 | 定位设置。活动会话中，`SessionController.kt` 的 `applyLocationReporting` 保存后经 `reconnectIfRunning()` 调用 `connect`，其间会停止旧会话。`LocationReportingSettingsTest` 对启用和关闭都要求立即重连，设置指南却要求司机确认。 | 分别确定启用和关闭的生效时机，特别是司机关闭位置上报后，旧会话何时停止发送。让设置说明、重连入口和验收用例表达同一策略。 |
| 中 | 仪表窗口交接。`CarPlayBackgroundSession.store/clear` 持有会话锁时调用 `EcarxClusterSession.close`，其中包含注销显示监听、解绑输出和主线程窗口清理。 | 先覆盖宿主接管、控制器替换和旧窗口释放的顺序，再缩小会话锁负责的范围。重点检查旧窗口释放时，新的输出监听仍有正确的所有者。 |
| 中 | 挡位读取。`HomeVehicleTelemetry` 和 `EcarxVehicleSpeedSource` 各自注册 VHAL 属性 `289408000`、检查事件状态并映射 P/R/N/D。首页随页面订阅，PASCD 随投屏会话订阅，且换挡后要重读速度。 | 优先共用平台事件解码。首页和 PASCD 分别管理注册、释放和换挡后处理，用同一组样本验证未知挡位、服务断开及恢复。 |
| 中 | 页面路由。`AppCoordinator` 已持有 `Screen`，宿主内的 `page: String` 写入仍经 `Screen.fromRoute` 转换，拼错的内部目的地会静默回到首页。 | 从正在修改的内部入口开始使用 `navigate(Screen)` 或 `openSettings(category)`。Intent 和状态恢复继续在各自的入口解析字符串。 |
