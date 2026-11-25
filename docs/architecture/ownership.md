# 协议、会话与各路径实现

[返回技术架构](../ARCHITECTURE.zh-CN.md)

## 6.3 协议、会话和领域首批

协议样本、固定来源与独立合同的区别见[向量清单](../PROTOCOL_VECTORS.zh-CN.md)；测试入口不等于该批已完成设备验收。

2026-11-24 crypto/配对独立替换保留这些职责：加密原语接收定长密钥，JNI 承担 JVM 数组、范围和异常边界；媒体 StreamKey 原地解密不新增成功帧分配。PairVerify 的本次 transcript 与保留的验证结果分开存储；PairSetup 返回类型化的保存动作及请求密钥快照，由 JNI 在状态锁外执行存储回调，活动原生引用覆盖重入/关闭。Kotlin 继续只管理同步句柄与平台存储，不引入第二套协议状态或引用计数。许可与测试材料的边界见[来源记录](../licenses/CoPlay-source-provenance.md#crypto与配对)。

- `protocols::iap2_body` 持有CSM参数编码／解析、长度校验、顺序与重复项，以及builder的未知／类型／重复／必选字段规则。`iap2_wire`持有标量、列表／NUL布局和reader字段长度校验；Kotlin只保留DTO、描述性schema、builder／reader接口及平台UTF-8转换，schema错误由Rust返回输入索引，保留UTF-16字段名。encode保留65529字节body上限，standalone parse沿用更宽的旧输入合同；独立旧算法移至pure testCore，不进入生产。R8保留DTO及协议异常类名／现有构造器。
- `protocols::iap2_csm` 持有65535字节有界的外层分帧、重同步与link分块；`iap2_link` 持有同步协商、序号／ACK／窗口、重传、有限队列和定时器。同步facade串行使用／销毁，worker用`use`持有link owner；旧完整算法只留测试源码，生产不回退。对照LIVI `6ac88bab7351a39b0cffac20c5dcf92ca848319b` 的`iap2-csm/src/lib.rs`与`iap2-link/src/lib.rs`：保留本仓库严格分块校验、peer长度校验、有界输入／输出／事件、Dead清空语义、原始非control session payload及Long wrapping时钟；没有导入LIVI crate或运行时。
- `protocols::timing`持有NTP request／peer／sample／filter状态，保留2次选择、8样本窗、128ms／1⁄8 slew和Java rounding／Long wrapping；socket和采钟留Kotlin。
- `session::airplay`持有RTSP route、feature、stream／timing claim、TEARDOWN、night／navigation关联及本会话远程控制流 ID 的分配；平台socket、cipher安装、DTO和回调留Kotlin。
- `session::iap2_handshake`唯一持有Identification／MFi／wired／wireless的实际下一动作、消息分派、一次安全省略重试、Wi-Fi前5后2预算、StartAgain、计数及deadline算术；Kotlin保留证书／签名、I/O、取消与回调，不再镜像stage或重试集合。
- `transport::usbmux`持有可选1004B padding、mux／TCP序号、窗口、队列、16KiB分片和send-success commit；Kotlin保留真实I/O和等待。关闭后的尾队列是Rust解释的不透明GC值，native heap释放。`transport::lockdown` 已持有 XML／plist framing 和 Pair／StartSession／StartService 流程；Kotlin 保留 socket、等待及 PKIX 身份／存储适配。
- wired USB结果携带所属run，取消／换代后迟到的Connected在交接边界释放。mux发布与close用既有resource monitor排序，锁内不做I/O或关闭。USB pipe只交给factory一次，局部finally只关自己的startup watchdog，不能终止替代run；controller／CSM／VPN代际和资源交接决策已由Rust token持有，SDK关闭与I/O保持在现有资源锁之外。
- `RtspMessage` 的公开 DTO 与调用入口不变；Rust 解析合包／分片、限制头／体大小、生成响应，JNI 直接构造 Request／Parsed。边界保留 Kotlin US_ASCII 替换、trim／大小写、Content-Length、NUL、重复头和响应顺序语义；错误继续抛 ProtocolException。JNI 使用 UTF-16 并按消息释放局部引用，R8 保留 DTO 名称／构造器。
- 首次 Rust 迁移时对照 LIVI `6ac88bab7351a39b0cffac20c5dcf92ca848319b` 的 rtsp.rs／ts_vectors：其 16 MiB body、leading-digit 长度解析、非 ASCII 等规则与本项目不同，因此当时移植本仓库行为，保留 16 KiB header／1 MiB body 上限；标准 RTSP／500 响应与其向量逐字节相同。没有复制 LIVI 文件或导入依赖。2026-11-24 按兼容契约独立替换 bplist/RTSP 的 Rust、JNI 和 Kotlin 门面，旧测试单独保留原许可；过程与限定范围见[来源记录](../licenses/CoPlay-source-provenance.md#bplist-与-rtsp)，当前职责见[协议指南](../agent-guides/PROTOCOLS.md#control-framing-plist-and-iap2)。
- `WirelessRunState` 的生命周期、handoff、tunnelReady 与首次失败由 Rust 查询／转移。Kotlin 只串行保存一个 opaque value token，不解释其编码，不分配 native 堆句柄。关闭后首次迟到失败沿用相同转移规则；controller代际、关闭计划及超时决策已接入Rust，原资源锁和平台动作留Kotlin；无线state／recovery生产回退已移出，独立旧实现留testCore。
- `Iap2VehicleStatus.update` 将 EV 快照的范围／电量／能量转换交给 Rust；保留未知能量省略、负值钳零、u32 溢出拒绝、缩放／舍入、NaN 拒绝和无穷钳制。对照 LIVI `870d26441e073cdb802c427c5ae8833dba694951` 的 iap2-csm vehicle_status 字段／类型一致；livi-cp vehicle_state 属于另一车辆特征协议，不能替代该参数体。SDK provider、订阅和 Iap2Frame 包装继续使用 Kotlin。
- `ControlCipher` 的分帧、AEAD 与双向 wrapping nonce counter 由 Rust 持有。Kotlin 以同步的 Closeable owner 串行使用／释放句柄；AirPlaySession 关闭 control 和 event owner，拒绝关闭后的迟到安装，并在等待 event 写锁前关闭 socket 以唤醒阻塞写。保留空输入加密帧、u16 解密长度、部分帧 rest identity 及认证失败前已成功帧的计数进度。独立替换后直接使用既有 ring API，在每次调用的输出缓冲中就地处理帧；JNI 直接使用 jni-sys，Kotlin 只以零句柄表示关闭，职责与锁边界不变。过程见[ControlCipher 来源记录](../licenses/CoPlay-source-provenance.md#controlcipher)。
- `PairVerify` 的完整 M1/M2/M3/M4、临时／shared／加密 key、验证状态与 control keys 由 Rust 持有；同步 facade 和 Session 管理释放。Kotlin 只保留实时 PairingStore 查询及平台 UTF-8，JNI 显式保留回调／DTO 签名。保留 M2 阶段 shared 可读、M1 部分失败更新顺序、旧验证结果不被新／失败握手清空、长 key 前32字节计算而完整 raw 参与签名。原生边界保留 BC1.79 的 Ed25519 编码拒绝范围，拒绝低阶／非规范公钥。PairSetup／SRP完整M1–M6、proof和签名状态也已迁入Rust；保留save-before-sign、close／重入顺序。身份与配对存储、JCA硬件密钥及MFi真实I/O留Kotlin，DER／raw转换已原生化。SRP模幂仍是与原BigInteger同类的variable-time实现，不作constant-time承诺。
- `WirelessBootstrapRecovery` 用 Rust value token 持有 run 预算与 attempt 状态，并决定 Java Throwable facts 的终止／重试／超时包装。保留一次 connect retry、一次 fallback、一次 bootstrap retry、400／800 ms 等待、验证及资源执行顺序；Kotlin 仅保留平台异常描述、100 ms 可取消等待、watchdog 调度与实际资源动作。
- `Iap2ControlDeadline` 的有限认证窗口、认证后无限模式与30秒 poll 上限由 Rust 决定；Kotlin 保留时钟与原 Iap2WiredControlClient I/O。两 Long token 原样保留全部时间／预算位，认证无限态用独立空 token 表示；不分配 native 堆句柄。保留 Long wrapping、回拨、向上取整与时钟重入的单次查询快照，无限认证后不再读取时钟。
- Rust `hid` 持有二指触摸、旋钮、媒体及电话报告和四类 descriptor 的编码，`touch_slots` 持有 pointer→slot 状态并合成报告。Kotlin 保留 UID／元数据、Android 输入及显示尺寸；facade 串行使用／关闭句柄，关闭后的迟到报告安全返回 false。保留按 slot id 首次匹配、Android Math.round 与低16位截断；这些与 LIVI 的列表顺序／饱和规则不同。
- `media::audio::scheduler` 持有输出记账、unsigned head、playback／prebuffer、容量内启动门限、写入分块／结果动作、重缓冲／尾包期限、buffer校准和导航路由决策。worker惰性分配，同worker reset／释放；平台play／pause成功后才回报Rust，不在core锁内调用SDK。压缩包始终由Rust队列持有，UDP RTP 直连路径通过 `media::audio::route` 投递并回报队列事件，旧Kotlin恢复算法只留testCore。普通音频 feedback 的锚点、sampleTime 计算与单流回复 entry 也归 `media::audio::route`：Kotlin 在原有时点读取时钟、提交实际流启动并在发送前取回完整 entry；buffered 的回复 schema 不变。`media::video::selection`持有软硬解选择、重试与probe计划，保留首个非alias、2000／30000ms、Long wrapping和callback后才推进重试的顺序；平台保留Char折叠、枚举／create／sleep。
- `media::audio::{capture, uplink}` 持有采集分帧／残留、capture clock、逐帧 echo lease、样本统计／报告窗口、Opus／PCM、RTP／加密；UDP socket 由 `platform::media::{capture, uplink}` 持有。Speex C 在原生帧内完成转换／AEC／写回。Kotlin 保留 AudioRecord 读取、timestamp 事实、effects、重启取消及诊断文字。原生创建失败终止启动，不再有 Java 发送或 SDK Opus 编码后备；`packetizer` 保留帧长／时钟／MTU 配置与 wire 门面，复用 `uplink::seal`。
- `vehicle::identification` 编组20／21的字段与重复连接器；名称经既有平台字符串 codec，保留畸形UTF-16替换、NUL拒绝及既有参数／body预算。`vehicle_speed` 持有PASCD布局与XOR／CRLF，平台 Formatter 保留舍入、负零及非有限数拼写。`cluster_arrow／lane_icon／day_night` 持有OEM纯转换，车机适配保留；status0且angles为空仍以原始highlight推断方向，不激活高亮。
- `session::playback` 持有 0x5001 NowPlaying 增量字段解析／保留／清空——主媒体与 Glance 两种投影都在这里（Glance 在播放状态 1/3/4 认为在播、显式空标题同时清除保留歌手），以及导航播放 renderer lease、quiet tail 与路由／priority voice 聚合。Kotlin 只发布不可变 DTO 并提供平台 UTF-8／trim、时钟与 renderer token 引用；Glance 卡片的标题／歌手组合与 UTF-16LE 255 字节裁剪留在 Kotlin。字段缺失、畸形字段和空文本保持原合同。
- `session::playback` 还持有宿主自动播放的重复激活决策、蓝牙等待计数、等待／发送／放弃规则及 3 秒首次等待、2 秒延期、最多五次延期的校准。Kotlin 保留最近 session 引用和身份比较、设置／蓝牙 SDK 查询、诊断序号、Handler、取消入口及实际 Play 发送。新 session 先移除旧回调、占用引用、重置预算，再读取模式；模式关闭、发送被拒、耗尽或取消均不为同一最近 session 重新排队，A→B→A 仍可重新占用。接管已有 session 仅占用引用，不额外播放。第六次检查蓝牙关闭仍可发送，开启则放弃；相对延期不改成 13 秒硬截止。回调先检查 shutdown／session 再读 SDK，NowPlaying 仅作日志；重复激活不能跳过前面的蓝牙让位，onStop 不取消，session-ended／销毁取消及 shutdown 门禁保留原位置。
- `session::{network_address, hotspot_recovery}` 持有热点地址／alternate 选择、scoped IPv6 readiness、首个 TCP 失败后的 family-flip 证据门槛、preferred-family deadline、稳定样本确认及 radio-return／outage 时间窗。SDK 接口识别、地址能力分类、取消、采样、等待和配置持久化保留 Kotlin。
- `session::p2p_startup` 持有 remembered frequency、同频道／单 band／手动频道计划、BUSY 一次重试和 compatibility fallback；Kotlin 执行 Wi-Fi Direct 请求，保留外部异常身份与 SDK 前置互斥，不在结果不确定的 timeout 后重新创建。
- `vehicle::route_guidance::lane_update` 复用共享 iAP2 body parser 解析完整 0x5204，保留 known-field duplicate 的精确长度、稳定 lane index 排序、角度 wire 顺序与 ±1000 unknown 值，空 body 才是清空。Glance／HUD 调用原 facade 获取不可变 DTO。
- `protocols::airplay` 持有 `/info` 能力、固定 event／command、VideoInCar、Bonjour TXT／connect probe 编码，SETUP streams-vs-peer／远程命令信封选择，控制命令解释（noise／duck／UI kind／navigationEntity），视频 URL 可播放规则（http／https 与 app-scheme 接受、本地／FairPlay 排除），以及 SETUP 流字段解释、回复布局、DataStream-Salt 密钥派生和麦克风参数规则（audioType 请求规则含显式 input 优先、等待下行标志、端口范围、Opus 帧长／码率／时钟，参数复用 `media::audio::packetizer`）。Kotlin 保留 audioType／UUID 的平台文本转换、socket 绑定、MicrophoneConfig DTO 和实际执行；feedback／buffered 仍用的无符号回复编码留在各自 owner 旁。`media::audio::{routing, echo}` 持有路由与 speaker fallback、far-end PCM 和 capture clock；buffered owner 也持有 anchor／feedback 回复 schema 和 NTP 换算。Java bplist 数值／字符串转换与实际 SDK 执行继续保留。
- 已迁协议、配对、媒体、导航／HUD、NTP、会话状态与恢复要求原生核心；旧算法只作为testCore对照。所有权与当前验收见[验收矩阵](../RUST_CORE_REMAINING.zh-CN.md)，issue #96 保留已完成迁移的历史证据。PASCD／VehicleSpeedLocationProvider 的生产车速源已接入：`EcarxVehicleSpeedSource` 读取 ECARX `ISensor` 1048832（m/s）并经 VHAL `GEAR_SELECTION` 取得挡位，平台笔记已登记接口与单位；真实车机已记录订阅路径，完整动态数据链和服务断线恢复仍需对应证据。

`vehicle::wheel_keys` 持有按键配对消费及 Siri 纯时间规则；每个消费者保存独立 opaque 值，Kotlin 保留
Any 键映射及原 equals/hashCode 语义。未记录、已放行和已消费有别：孤立 repeat 不建记录，UP 先移除
记录再取消费结果；只有未记录的首次 DOWN 调用 `decide()`，正常返回后才提交，并保留原 Action。
回调异常不提交，重入时外层结果仍最后写入。不增加全局键表、超时或 session 重置。
单击与双击在同一实例共享可空时间戳：400 ms 单击过滤被拒也更新起点，双击 180 ms 至配置上限含两端，
确认后清起点；保留 Long wrapping，非法上限在状态更新前抛异常。时间读取、Android 事件与设置、
session 引用及 Handler 留 Kotlin；Host／服务的 pending、1500 ms 释放窗口及 VoiceKeyPair 不在本批迁移范围。

生产核心 facade 必须加载 Rust；独立旧算法只供测试对照，库加载失败显式上报。Bouncy Castle 已从 shared 生产依赖移除，仅作测试 oracle。AudioTrack、MediaCodec、AAudio 等真实硬件／SDK 能力回退保留。历史候选的双 ABI／设备结果仅适用于其构建源码；各批 JNI／R8／设备验收见[验收矩阵与历史审计](../RUST_CORE_REMAINING.zh-CN.md)，不能用历史记录替代当前变更验收。

## 6.4 各路径的实现

| 路径 | 目标 |
| --- | --- |
| 视频 | Rust：`recv` 进池化缓冲 → 原地开封 → 原地 AVCC→Annex B、解析 NAL 类型 → route 直接分发至解码队列 → NDK `AMediaCodec` 异步循环。关键帧门控、输入背压恢复、按 iPhone 帧时间的节拍与统计在 Rust；`VideoDecoder` 的 worker 处理配置、Surface、镜像、停放与 Rust 发来的事件（要关键帧、要解码器、重建、出错）。无原生 pipe 的目标保留句柄回调路径。 |
| UDP 音频 | Rust 接收、开封并默认直入 renderer Rust 队列；诊断 wiretap 保留原生包句柄交付。Opus 用 libopus 解码；AAC 的组装、输入调度和提交由 Rust 经 JNI 完成，解码保留系统 MediaCodec；LPCM 字节序、通话高通、有声检测、导航衰减与淡入在 Rust 处理。音乐和导航的 usage 路径尝试 AAudio；通话、Siri、旧式流类型及打开失败时使用 `AudioTrack`。 |
| 缓冲音乐 | Rust 读长度前缀、开封并直接入有界队列，拥有锚点、SETRATE／FLUSH、暂停预填保留、填充节奏与 TCP 回压；Android worker 拉取核心发送步骤，串行执行平台开始／交付／停止。 |
| 麦克风 | Kotlin 保留 AudioRecord／timestamp／音效会话与重启取消。Rust 持有分帧、采集时钟、回声引用、统计、编码／RTP／加密／UDP socket；Speex C 直接处理原生缓冲。无 Kotlin 数据处理或 Java 发送回退。 |
| 有线 | Kotlin 保留 USB 接口认领、VPN 与生命周期。Rust 引擎负责 usbdevfs 同步 bulk、NTB16 重组、邻居通告修补与 tun 转发。引擎启动失败时释放 USB 和 tun，并向连接流程报告错误。 |
