# 连接与传输决策

[返回决策索引](../DECISIONS.zh-CN.md) · [会话与传输](../agent-guides/SESSION_AND_TRANSPORT.md)

## 车机与固件差异

### 蓝牙 profile 策略只能用反射调用，且策略 API 随 Android 版本不同
- 决策：A2DP_SINK 用隐藏的 `BluetoothProfile` id 11；策略调用先找 `setConnectionPolicy`，找不到再退回 `setPriority`，并把实际命中的那个 API 名称作为探测结果一起上报。
- 原因：AOSP Android 9 的 `A2DP_SINK` 不在公开 SDK stub 中；Android 9 用 priority，更新的协议栈用 connection policy，两者取值相同（`setPriority` 的 `PRIORITY_OFF`/`ON` 与 `CONNECTION_POLICY_*` 数值一致）。API 28 的 setter 只能还原 OFF/ON，读到的 `AUTO_CONNECT=1000` 或 unknown=-1 无法安全还原，因此这类原值不能被当作可恢复策略使用。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/bluetooth/A2dpSinkPolicy.kt`、`shared/src/main/kotlin/run/jianyun/coplay/bluetooth/CarBluetoothProfileGuard.kt`
- 关联：[蓝牙媒体让位](../BLUETOOTH_MEDIA_YIELD.md)

### profile 服务的可达性不能从 ServiceManager 的空搜索结果推断
- 决策：优先用公开的 `getProfileProxy` 探测（请求从主线程发出、由 guard 的 worker 等在 latch 上），`ServiceManager` 列举只用于 legacy 恢复路径；同时把 ROM 实际注册的服务名整表写进日志。
- 原因：AOSP 是通过 Context 绑定服务取得 profile proxy 的，厂商也可能发布全局 Binder，所以 ServiceManager 搜不到并不证明车机侧 Sink 服务不存在。早先的 fix9 实验就只拿到"没有匹配的 Binder"这一结果，而它并不足以判定服务缺失。旧日志只记录"本来要去找的名字"，被 ROM 重命名的服务与根本不存在的服务因此无法区分；两个 profile 从同一份服务名列表解析，一行日志即可同时回答两者。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/bluetooth/CarBluetoothProfileGuard.kt`

### ECARX dcy11 固件开机不恢复 Wi-Fi，启动热点前必须先关掉 Wi-Fi client
- 决策：自动启动车机热点之前，先 `setWifiEnabled(false)` 并把 `Settings.Global "wifi_on"` 置 0；该行为只在 CoPlay 自己启动车机热点的路径上生效（默认开启）。
- 原因：Android 9 上 Wi-Fi client 与热点互斥，client 被打开就会把热点停掉。`WifiServiceImpl.checkAndStartWifi` 跳过 `dcy11`，所以系统开机不自行恢复 Wi-Fi；真正恢复它的是车机设置 app 的 `MyApplication.enableWifi()`——其进程在 `LOCKED_BOOT_COMPLETED` 后 6–10 s 启动，读 `Settings.Global "wifi_on"`（Android 9 把旧的 `Settings.System` 键重定向到这里）再调 `setWifiEnabled`。于是用户解锁时启动的热点会被停掉、4–5 s 后再被重开（2026-10-31、11-06、11-07 实车）。`setWifiEnabled(false)` 会把 0 持久化到同一处，设置 app 之后便不再打开 client。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/CarWifiClientGuard.kt`
- 关联：[平台笔记](../ECARX_753_PLATFORM_NOTES.zh-CN.md)

### 系统 tethering 直呼只在一个明确的 Android 区间内提供
- 决策：`IConnectivityManager.startTethering` 只作为 Android 8.0–10 上"直接启动车机热点"的实现；成员查找依次尝试接口、proxy（强制可访问），最后才考虑 Android 9/10 的 hidden API 豁免（见权限一节）。每次尝试都上报结果，以便区分"固件拒绝"与"调用根本没到系统"。
- 原因：Android 7 的 `isTetheringSupported()` 会在调用者身份下问 `UserManager.isAdminUser()`，需要 `MANAGE_USERS` 而被拒（提示"You either need MANAGE_USERS or CREATE_USERS permission"）；Android 8.0 改为以系统身份询问，所以 8.0 起可用。`WifiManager.setWifiApEnabled` 虽跳过该检查，但 Android 7 只有 `startTethering` 会把 AP 标记为 tethering，用前者起的热点不会给 iPhone 地址。Android 11 把 tethering 移出 `IConnectivityManager` 到独立模块，app 无法访问。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/PlatformTetheringStart.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/ManualHotspotControl.kt`

### 高通栈会把本机热点钉在 Wi-Fi client 所在信道上
- 决策：请求 5 GHz 前先尽力断开 station 关联；`apBand` 与 `SoftApConfiguration` 两套 band 常量显式映射（前者 0/1，后者是 1/2/4 位掩码）；没有实测信道时按"配置里的信道 → 本次请求的信道 → 36"的顺序降级广告，并把这一降级当作已知行为而不是故障。
- 原因：参考车机上，只要 Wi-Fi client 仍关联 2.4 GHz 网络，Qualcomm 栈就把本地热点钉在同一信道上，即使显式要求 5 GHz；Android 10 固件无论如何把本地热点钉在 2.4 GHz（提取固件事实），关 Wi-Fi 开关也无效，所以提示里不能建议关 Wi-Fi。Android 11/12 暴露了自定义 LOHS 配置入口，但对请求的 band 一律返回 2.4 GHz，而它们的 plain reservation 跑 5 GHz，因此 11/12 保留 plain 路径。所有测过的 Qualcomm 单元的 WEXT 都返回 errno 95，Android 11/12 也没有 live LOHS 信道回调，所以"读不到信道"不能判成热点坏了——手机能否加入才是最终验证。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/LocalOnlyHotspotManager.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/LocalOnlyHotspotRadioInfo.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/WirelessHotspotManager.kt`

### 厂商热点接口、热点状态报告与热点名都不可信
- 决策：热点接口除平台 tether 列表外，还接受"显式配置的接口"和"推断出的候选"；推断规则（已 up、非无线、非上游、非默认路由、非虚拟/modem 接口、持有可发布 IPv4）刻意比显式路径更严。状态读到 null 时不阻断连接；允许驱动在 Android 报 off 时仍尝试连接，但找不到热点就撤销该选择。发布地址前重新采样，ifindex/scopeId 不跨热点 on/off 缓存。iPhone 找不到的热点名与 WPA2/WPA3 变体只警告、不改写。
- 原因：有的车机把热点跑在平台从不命名为 tether 的 Wi-Fi 芯片上，并通过有线接口的 VLAN（参考 QUALCOMM CS11 单元的 `eth0.3`，#573）把客户端交给 Android，而 tethering 检测只命名 Wi-Fi 接口，VLAN 就永远进不了 AP 集合、readiness 判成 `not_platform_ap`。该单元在 `eth0.3` 上发 198.18.34.x，`isSiteLocalAddress()` 会否掉，所以放宽规则只适用于"已被命名为热点"的接口；裸 `fe80::` 在内部有线接口（eth0、tam0 等）上很常见，曾把这类接口漏进候选集，因此自动推断必须要求可发布 IPv4，而真正的 IPv6 热点仍可经平台 tether 报告或显式配置接入。状态方面：Geely Galaxy E8 固件报 off 而车机自己的热点实际开着（#604），CoPlay 因此拒绝每次连接；另一些车机热点开关是 on、但热点要等自家热点界面打开后才真正启动（#809），此时"报 off"其实是对的；接口 flags 也不能用，车机在关闭 tethering 时仍让 wlan1 带地址。命名方面：曾因热点名不是英文，CarPlay 卡在 "Getting CarPlay ready" 直到改名（#303），但其他车机没有该限制；有的车机另广播同密码的 `..._5G` 伴随网络（#617），而 Android 只知道配置里的第一个；部分厂商 supplicant 报出框架无法分类的 AKM（表现为 UNKNOWN 而非具体 cipher），组本身却仍是默认 WPA2-PSK，不能因此中止一次已解析出 SSID、band、接口与主机地址的建链。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/ManualHotspotInterfaces.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/ManualHotspotReadiness.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/CarHotspotSettings.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/CarHotspotStatus.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/ManualHotspotValidation.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/ManualHotspotManager.kt`
- 关联：[无线诊断](../WIRELESS_DIAGNOSTICS.md)

### USB CarPlay 配置按 descriptor 识别，CarPlay mode 请求优先
- 决策：不看 configuration id，按"USBMUX + NCM/Ethernet"这组接口识别 CarPlay 配置；缺 Apple Ethernet 的配置只在 CarPlay mode 请求被拒后才使用。请求被拒时诊断日志记录 usbmuxd 读回的当前 mode 字节：初始模式为 `3:3:3:0`，设置过模式后为 `5:3:3:0`，读不全时标出实际长度。
- 原因：configuration id 因 iPhone 机型而异。iOS 17+ 在非 CarPlay 模式下也给 USBMUX 与 NCM，但没有 Apple Ethernet（#634）：用这种配置时 iAP2 与 StartSession 都会成功，iPhone 却永远不打开 AirPlay；同一台 iPhone 走一次 CarPlay mode 请求、重新枚举为配置 6 后就正常。而 iOS 12/15 以及锁屏 iPhone 会拒绝该请求（#509、#455、#100），这些情况下仍按它已提供的配置继续连接。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/transport/IphoneCarPlayConfiguration.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/NcmFunctionDiscovery.kt`、`shared/src/main/kotlin/run/jianyun/coplay/orchestration/WiredConfigurationAction.kt`
- 关联：[兼容性](../COMPATIBILITY.md)

### USB 读循环必须按各版本平台事实设计
- 决策：API 26/27 的 `queue(ByteBuffer)` 在 16 KiB 处封顶，Android 7.x 用 helper 线程收割阻塞的 `requestWait()`；CH341 的 bulk 读必须停在 32 字节整包边界；端点 halt 用 `CLEAR_FEATURE(ENDPOINT_HALT)` 显式清除；一次超时取消之后仍要 drain，并把已到达的字节返回。
- 原因：Android 8.0/8.1 的 `queue(ByteBuffer)` 超过 16 KiB 直接抛，Android 9 的实现接受任意大小并在返回 false 时清掉队列状态。`bulkTransfer` 只在缓冲填满或收到短包时返回，多要一个字节就会一直等不存在的数据、超时并丢弃已经到达的字节。USB stall 按端点保持，一次失败后同端点的后续传输都会同样失败，直到重开设备或显式清除——这正是"整栈重建总能救回来"的原因。而"超时后取消"与"读已完成"之间存在竞态：取消一个已完成的读会结束整个会话，这在两台车机上每隔几分钟复发（#610、#301），所以取消后必须 drain 并保留已读到的字节；复用同一个 request 与缓冲还省掉约 14 次/秒的 JNI init/close 与 64 KiB 直接分配。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/transport/UsbReadQueuePolicy.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/UsbRequestQueue.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/Ch341UsbHost.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/IphoneUsbHost.kt`

### 厂商私有 input service 只在机型识别命中时使用，且 AIDL transaction 顺序必须一致
- 决策：方向盘键走车机自己的 input service，通过逆向得到的 `IInputManager`/`IInputListener` AIDL 订阅；全部相关路径由机型检测 gate，未命中的车机保持原生行为（单测里 Robolectric 的 `Build` 永不走这条路）。
- 原因：该车机（`geely_fx11`、`CS11_A4`、DesaySV、Android 11）把方向盘键映射成厂商私有 key code，只经自己的 input service 分发，标准 `KeyEvent` 既到不了 media session 也到不了无障碍服务；同一固件下也只有 voice-communication 音频源被允许打开麦克风。这两个 AIDL 是从车机 `com.geely.inputservice` 逆向出来的，transaction 顺序必须与之一致，否则调用错位。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/GeelyHeadUnit.kt`、`shared/src/main/aidl/com/geely/lib/oneosapi/input/IInputManager.aidl`、`shared/src/main/aidl/com/geely/lib/oneosapi/input/IInputListener.aidl`
- 关联：[车机 SDK](../ECARX_SDK_CONTEXT.zh-CN.md)

## 连接状态机、重试与超时

### 无线 iAP2 bootstrap 用按阶段计时的看门狗，而不是一个总超时
- 决策：把 bootstrap 拆成 RFCOMM→CSM→MFi→可用等进度检查点，每个检查点只允许从上一个检查点起算的一段预算；一旦发出 StartSession，判断握手就交给 FirstTcpWatchdog 与无线 handoff 看门狗，本看门狗不再起表。预算表只在 Rust 的 `session::watchdog::budget` 一处维护。
- 原因：这项握手没有单一有意义的预算——RFCOMM 建链、CSM 协商、MFi 认证与手机驱动的传输交换速度相差很大，卡在不同阶段含义完全不同：只用一个总超时无法区分"蓝牙链路没变成 iAP2""手机没回 identification/MFi""认证后手机停止推进"。健康握手通常远不到 1 s，但实车上 CSM 曾到 34.6 s，所以 RFCOMM→CSM 取 45 s 覆盖长尾，又仍远早于 5 分钟控制预算。`schedule`/`nowNanos` 注入以便脱离线程做单测。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/orchestration/Iap2BootstrapWatchdog.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/Iap2BootstrapPhase.kt`、`shared/src/main/kotlin/run/jianyun/coplay/orchestration/WirelessBootstrapRecovery.kt`
- 关联：[局部恢复](../RFCOMM_LOCAL_RECOVERY.zh-CN.md)

### 对端的明确否定按终态处理，只让可恢复失败进入有界恢复
- 决策：iPhone 回 `WirelessCarPlayUpdate` available=false、MFi 被拒、或前置条件（radio、配对、Wi-Fi 服务）已判定不成立时，立即结束这次尝试并给出类型化原因；只有"传输静默/已关闭"这类可恢复失败才进入有界本地恢复。恢复预算属于一次无线 run，不属于每个手机或每个 socket。
- 原因：回 available=false 的手机永远不会请求 Wi-Fi 传输，继续轮询只会让屏幕一直显示"正在连接"；手机对 MFi 的拒绝不可恢复，只有静默或已关闭的传输可恢复。且不能把终态的"前置条件不满足/被拒"变成整栈重试循环——那只会让车主反复看到同一次失败。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/transport/Iap2WirelessControlClient.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/ConnectionFailureCause.kt`、`shared/src/main/kotlin/run/jianyun/coplay/orchestration/WirelessBootstrapRecovery.kt`、`shared/src/main/kotlin/run/jianyun/coplay/mfi/Iap2MfiAuthenticationClient.kt`

### 切换首选热点地址族需要两个正向证据
- 决策：只有"Bonjour `_airplay._tcp` 通告证明 iPhone 确实在这个热点上"且"当前地址族已被证明可达"（Bonjour 解析成功、iAP2 隧道建立，或看到 AirPlay 会话）时，才把首次 TCP 超时认定为该地址族失败，并持久化相反的偏好。
- 原因：单凭首次 TCP 超时是有歧义的：iPhone 可能根本不在热点上（还在屋里、蓝牙关着、Wi-Fi 被挡），此时当前地址族从未被公平尝试过，翻转换只会毒化下一次本来健康的连接。翻转属于"纠正"，因此需要本代 run 的两个正向信号；判定保持纯函数、无依赖，便于脱离控制器、热点与 radio 做测试。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/AddressFamilyFlipGate.kt`、`shared/src/main/kotlin/run/jianyun/coplay/orchestration/CarPlayController.kt`

### 有线 StartSession 允许一次重发，USB 枚举号只在会话真正激活后记忆
- 决策：有线 `carplay-start-session` 之后，若链路已打开却仍静默就再发一次请求；同时"上次会话所在的 USB 枚举节点"只在该次有线 AirPlay 会话真正激活后才记录（判定发生在这个 seam 上，便于回归测试）。
- 原因：iPhone 自己只在请求后约 7 s 内尝试 CoPlay 的 AirPlay listener，且不会自行重试。当它仍持有"CoPlay 异常结束时留下的 CarPlay 会话"时，会在请求后 15–26 s 一直把 NCM 链路 NAK 掉（每个 SYN-ACK 都被丢），整次尝试只能等到看门狗超时（#889、#610）；一旦链路打开，再发一次请求就能立刻连上。反向地，Save&reconnect 之后 iPhone 打开 USB 网络要 15.8–30.2 s（8 次里 4 次落在 28.9–30.2 s，#335），第二次请求可能来不及发出，所以该上限允许被保留一次。另外，请求发出前就记忆枚举号会让失败尝试去索要另一次 USB 切换，而某些 iPhone 对该切换不应答、设备直接消失直到重插。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/orchestration/WiredStartAgain.kt`、`shared/src/main/kotlin/run/jianyun/coplay/orchestration/WiredSessionMemory.kt`、`shared/src/main/kotlin/run/jianyun/coplay/orchestration/WiredStartWatchdog.kt`、`shared/src/main/kotlin/run/jianyun/coplay/orchestration/CarPlayController.kt`

### 一旦把 CarPlayStartSession 发给手机，就不能在成功路径上收回对应端点
- 决策：无线尝试在发出带 Wi-Fi 端点的 `CarPlayStartSession` 之后，即使随后超时也不立刻拆 listener，只有该次尝试被判定失败后才释放；隧道就绪后主动关闭 RFCOMM 引起的 CSM IOException 按预期交接处理。隧道未就绪、已渲染画面时的[回退分支](../WIRELESS_DIAGNOSTICS.md#蓝牙与隧道交接)仍保留蓝牙控制链路。
- 原因：从发出那一刻起 iPhone 就在加入这个 listener，拆掉它会把手机留在一个已不存在的端点上——07:04 的实车测试里，此后连续四次尝试都收不到 AirPlay TCP，直到车机重启。失败的尝试（例如首次 TCP 超时）已无可保留，才应释放。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/orchestration/CarPlayController.kt`

### 车机自己把 radio 关掉时必须等待，而不是判定失败
- 决策：熄火再开车门会让车机同时关掉蓝牙与热点，唤醒屏幕时两者又在没有固定顺序的情况下恢复；这种场景下（冷启动 worker，以及"车机自己关热点后的重启"）按最长 30 分钟预算被动等待，等待期间只观察、从不主动 enable，并用可取消的短切片保持响应。"车机把 radio 关了"这一事实用进程级记忆跨控制器重建保留。
- 原因：立刻放弃的运行永远看不到 radio 回来，CarPlay 会一直停到车主手动重连（v140 实车报告，2026-11-08）。等待必须跨控制器：host 在隧道断开 15 s 后重建整个控制器，新控制器仍要知道车机把 radio 关了。冷启动是例外——开机热点已经起来，而车机在解锁后重启蓝牙（实测 6 s），那期间热点、listener、Bonjour 都排在它后面等（2026-11-07 实车）；这些步骤不需要 radio，所以先走，等待前移到"选中 iPhone 之前"。车机也可能先恢复蓝牙再恢复热点，未自行启动热点时必须等车机（Mi 8 台架，2026-11-08）。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/CarHotspotReturn.kt`、`shared/src/main/kotlin/run/jianyun/coplay/orchestration/CarPlayController.kt`、`shared/src/main/kotlin/run/jianyun/coplay/orchestration/WirelessBootstrapRecovery.kt`
- 关联：[启动采样](../CARPLAY_STARTUP_SAMPLING.zh-CN.md)

## 线程、顺序与所有权

### 阻塞平台 I/O 与 Binder 调用绝不进主线程或资源锁
- 决策：所有阻塞 USB/I2C 工作跑在唯一 worker executor 上，状态回调投递回主线程；vendor Wi-Fi Binder 调用、连接探测、transport close、Bonjour 拆除都不得在控制器资源锁内执行，慢 teardown（如 SoftAP stop）放到锁外。
- 原因：慢的 SoftAP stop 会拖住状态上报，阻塞的探测可能占满一个完整 connect 预算，而期间 close/restart 必须仍能作废并取消这次尝试；在共享 timer 上做 transport close 会被一个卡住的关闭拖死，而关闭旧 socket 本身又正是解除控制循环阻塞的手段。`getProfileProxy` 的回调由平台在主线程派发，所以请求必须从主线程发出、由 worker 等在 latch 上。诊断回调同样不得改变传输或关闭行为。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/Android9SoftApClientObserver.kt`、`shared/src/main/kotlin/run/jianyun/coplay/orchestration/CarPlayController.kt`、`shared/src/main/kotlin/run/jianyun/coplay/bluetooth/CarBluetoothProfileGuard.kt`
- 关联：[会话与传输](../agent-guides/SESSION_AND_TRANSPORT.md)

### 读所有权：先把两条流都取到，再允许唯一的 reader 启动
- 决策：RFCOMM 连接成功后先取得输入与输出两条流，再启动 reader 或任何 iAP2 协议线程；一条链路的读由一个 daemon reader 独占（Android RFCOMM 没有单次读超时）；CSM 层由唯一 receiver 拥有有状态 framer，并发 sender 串行化。
- 原因：Android 的流 getter 带平台可空性，有的厂商 socket 在 `connect()` 成功之后才返回 null，先起线程会拿到半初始化的链路。RFCOMM 输入没有 per-read 超时，只能靠一个 daemon reader 阻塞读、由 `close()` 解除阻塞。CSM 帧必须按对端通告的 session-10 上限分片，多个 sender 交错的半帧会直接破坏 CSM 组帧；若某个分片已被接受而后续返回 false，只能关闭该链路并抛错，不能返回"部分发送成功"。同理，链路层的 I/O 只由 link worker 驱动，UI 回调不能终止控制链路。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/transport/BluetoothRfcommDuplexStream.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/Iap2CsmChannel.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/Iap2LinkChannel.kt`

### 关闭与释放顺序由 Rust core 拥有
- 决策：有线收尾按 core 返回的紧凑有序计划执行：先停控制与 USBMUX，再把 NCM 还给内核驱动；abort 路径先 detach VPN，最后才释放 CSM/MUX；`CLOSE_NCM` 表示服务从未接管桥，没有 VPN 需要 detach。
- 原因：NCM-close 与 VPN-detach 谁先谁后属于 core 的策略而不是平台细节，顺序错了会释放仍被使用的传输；把顺序编码成一个值传下来，宿主只执行动作并回报门禁事实，避免宿主与核心各存一份状态。已发布的引用只被借用，只有 executor 或它交出的 release 权限才能关闭它们；未发布的 USB/NCM/open 结果留在 worker 上，直到下一个 core 门禁，包括 `Controller.close()` 之后。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/orchestration/WiredRunExecutor.kt`、`shared/src/main/kotlin/run/jianyun/coplay/orchestration/WiredStack.kt`
- 关联：[技术架构](../ARCHITECTURE.zh-CN.md)

## 热点 / USB / VPN

### 已有 Wi-Fi 连接必须恢复客户端，不继承热点关闭策略
- 决策：Android 9 的已有 Wi-Fi 自动选网路径在等待网络前请求开启客户端；已开启或正在开启时不重复切换，请求被拒绝时报告失败。成功提交开启请求后清除旧的关闭记录，但保留热点保护偏好。显式指定其他局域网接口时不操作 Wi-Fi。热点启动入口先检查取消，再执行关闭客户端的保护动作。
- 原因：热点模式会持久关闭车机 Wi-Fi；切换到依赖 Wi-Fi 客户端的模式后，仅等待现有网络会一直没有地址。模式切换取消旧热点启动后，也不能继续执行其关闭 Wi-Fi 的副作用。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/ExistingWifiManager.kt`、`CarWifiClientGuard.kt`、`CarHotspotTethering.kt`

### AirPlay 监听与 Bonjour 发现都不依赖默认端口和系统 NSD
- 决策：AirPlay 控制 listener 从首选端口开始逐级回退，最后用临时端口；实际绑定的端口经 Bonjour 与 iAP2 通告给手机。Bonjour 用绑定到具体接口的 mDNS（JmDNS）并按地址族分别探测，本地地址取自注册表而不是已废弃的 `getInterface()`；缓存本地名以避免反向 DNS，同时保留 IPv6 scope。
- 原因：有的车机出厂就常驻一个 CarPlay daemon，在默认 AirPlay 端口 7000 上监听所有接口，CoPlay 绑定会以 EADDRINUSE 失败；端口既然会被通告，任何空闲端口都可用。mDNS 绑定到接口时不需要 Android 的 NSD 服务，而某些车机没有该服务。一个 JmDNS 实例只加入自己地址族的 multicast 组，所以一个地址族探测失败不能抑制另一族的端点；`getInterface()` 则可能返回同一 Android 接口的另一个地址族。按地址族分别监听还能避开各平台 `IPV6_V6ONLY` 默认值不同的差异。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/AirPlayPortSelector.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/CarPlayBonjour.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/WirelessHostAddress.kt`

### VPN 必须先划定范围再 establish，link-local 监听必须带 scope id
- 决策：建立 VPN 之前先把应用范围限定好；VPN 拒绝必须走已有的 attachment 清理，绝不重试无范围的 establish。对 link-local IPv6 地址监听时，始终把它 scope 到拥有该地址的接口，tun 接口优先于恰好携带同一地址的其他接口。
- 原因：空 app 列表意味着把每个 UID 都路由进这个 VPN，范围必须在 establish 之前定好，否则一次拒绝就可能留下一个未限定范围的隧道。Linux 拒绝 bind 到没有 scope id 的 link-local IPv6（EINVAL）；Android 8+ 的 `IoBridge.bind` 会自己查 scope，而 Android 7.x 在 `PlainSocketImpl.socketBind` 里直接绑定、从不推导，于是未加 scope 的有线 listener 报 "Invalid argument"。没有接口拥有该地址时，保留未加 scope 的地址并沿用平台自身行为。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/CarPlayVpnService.kt`

### 车机热点的 band 只能通过改写保存的配置来改，而且 AP 必须先关闭
- 决策：只在 AP 关闭时改写保存的 `WifiConfiguration.apBand`（0=2.4 GHz、1=5 GHz），保留 SSID、密码与安全设置；信道值 0 表示让驱动自己选 5 GHz 信道；运行中的 AP 不碰，radio 不支持双频时不写，读写失败只报告原因并让调用方沿用车上原本的 band。凭据写入只改凭据，保留车上其余 radio/security 设置。
- 原因：车机自己的设置 app 也是用同样的方式改 band（逆向得到 `com.ecarx.settings.wifiap.WifiAPManager.setCurrentFrequencyMode` 与 `IWifiAPHost.setFrequencyMode`），且只写保存的配置，所以改动要生效必须让 AP 处于关闭状态。Android 7.1 保存的是未加引号的原始 SSID 与密码（与框架自带的默认 AP 配置一致）；`apBand` 在 API 27 被移出公开 SDK，但 7.1 上仍存在。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/CarHotspotBand.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/CarHotspotConfigWrite.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/CarHotspotConfigRead.kt`
- 关联：[连接设置](../CONNECTION_SETUP.md)

### 切 USB 配置要先摘掉挡住它的内核驱动，并且不能靠 releaseInterface 摘
- 决策：切到 CarPlay 配置前，对目标配置的每个接口号发起强制 claim 把内核驱动摘掉，改为通过关闭连接让 usbfs 释放 claim；每次开新的 USBMUX/NCM 会话前都重新 SET_CONFIGURATION，即使目标配置已是当前配置。
- 原因：只要当前配置里还有接口被绑定，Linux 就拒绝 SET_CONFIGURATION（"usbfs: interface 0 claimed by snd-usb-audio while '…' sets config #6"）；8227L 内核把 `snd-usb-audio` 绑在 iPhone 的音频配置上，于是每次切换都失败、claim 落到错误配置上并报 "could not claim the NCM interface 3"（#518）。Android 只通过强制 claim 摘驱动，而 `releaseInterface()` 会请求内核重新绑定（USBDEVFS_CONNECT），反而在切换前撤掉摘除结果，所以只能靠关闭连接来放弃 claim（usbfs 关闭时释放且不重新绑定）。重新 SET_CONFIGURATION 是因为它会重置关闭句柄后残留的端点与 alternate-setting 状态。厂商内核还可能让自己的 cdc_ncm 驱动在强制 detach 与 claim 之间重新绑定，因此那次 setup 调用需要重试。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/transport/UsbConfigurationSelection.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/NcmUsbBridge.kt`

### 有线 NCM 收发复用各工作线程的缓冲区

- 决策：发送线程将 Ethernet 头与 IPv6 数据直接写入复用的 NTB16 缓冲。接收端在同一重组缓冲中保留本次读取的已验证数据报范围，供写入 TUN 时借用，下次读取时回收已消费空间。
- 原因：发送端重试和接收端写 TUN 都在各自线程同步完成。复用可以省去出站中间帧和入站逐帧拷贝，同时保留 NTB16 padding、错误块丢弃、重同步报告顺序和重试语义。
- 适用：`native/core/src/transport/ncm/mod.rs`、`native/android/src/platform/transport/ncm_engine.rs`

## 蓝牙

### 媒体让位只动车机侧的 A2DP_SINK，且先 journal 再改
- 决策：可选"媒体让位"只操作车机自己的 A2DP_SINK（id 11），不碰 HFP、不动 radio、不猜 Binder 服务、不涉及其他已配对手机；改动前先把选中手机的原策略写进 journal，恢复失败则保留 journal 供开机恢复；只恢复"我们真的打断过的连接"，从不恢复用户自己关掉的媒体链路。
- 原因：早先的 fix9 实验请求的是手机侧角色 A2DP/HEADSET（2/1），既超时也找不到匹配的 ServiceManager Binder，但那并不能证明车机侧 Sink 服务不存在，因为 AOSP 是通过绑定服务获取它的。策略会持久化在车机的蓝牙配置里：上一个进程可能死在"策略被禁用"的状态，所以启动时要主动恢复（并发请求合并，但超时或被拒后允许再试；活动会话仍拥有该状态）。`commit()` 可能在更新内存后失败，因此每次重试都必须在改动之前先让 journal 落盘；journal 里的目标都从 ALLOWED 起步，用户关掉的或未知的策略永不写入。广播来源也不可靠——可能来自特权 Bluetooth UID 而非 system_server；对不投递广播的 ROM，用 30 s 定时 re-assert 收敛。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/bluetooth/CarBluetoothProfileGuard.kt`、`shared/src/main/kotlin/run/jianyun/coplay/bluetooth/NativeBtProfileGuard.kt`
- 关联：[蓝牙媒体让位](../BLUETOOTH_MEDIA_YIELD.md)

### 蓝牙 radio 的开关权归本 app，但开机阶段只被动观察
- 决策：`adapter-off` 模式默认关闭（它持有期间会杀掉无线握手，所以保持 opt-in）；无线连接前（绝不为 USB）先恢复我们自己关掉的 adapter；真实冷启动或车机把 radio 关掉后的重启阶段，只观察 radio 变为 ON、从不调用 `enable()`，被动等待有预算（0 表示立刻拒绝），且只有真实开机前 90 s 内才允许观察到"OEM 自己把 radio 打开"。
- 原因：无线 CarPlay 的 iAP2 握手与重连都走车机自身 adapter 的 RFCOMM，若重连在 adapter 被关掉时发起就不可能成功——这正是"第一次重连失败、第二次成功"的现象，所以要主动再请求一次 adapter，而不是指望会话结束时的恢复赢了竞态。冷启动或车机重新给 radio 上电时，OEM 会保持 radio OFF 直到自己的服务启动；此时调 `enable()` 会让"OFF"变成"车主得自己去打开蓝牙"，所以只能观察。`enable()` 请求被接受并不等于 radio 已恢复，必须在 worker 侧确认 STATE_ON；disable 进行中不得再发 enable，也不得重复发起平台 enable；`enable()` 被接受之前不构成"已恢复"。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/bluetooth/CarBluetoothProfileGuard.kt`、`shared/src/main/kotlin/run/jianyun/coplay/bluetooth/BluetoothAdapterRestore.kt`

### "连接成功"不等于有链路：假 RFCOMM 与缺失 socket manager 都要单独判定
- 决策：RFCOMM 连接若在极短时间内返回且此后一个字节都没有，先当作可疑链路，再用"连接一个没有任何手机提供的服务"做对照实验；只有这次对照也立刻"成功"才判定链路是假的，并且不再重试。`BluetoothSocket` 拿不到 socket manager 时按不可重试的独立原因终止。
- 原因：有些车机把通话与音乐放在厂商自己的蓝牙模块上，交给 Android 的 adapter 只会"瞬间连接"且永不传字节，此时等 iAP2 毫无信息量、重试也改变不了；真实协议栈必须先找到手机上的服务才能连上它，所以连一个不存在的服务不可能成功。实测假链路的连接耗时 4–17 ms，能用的蓝牙从不低于 100 ms。Allwinner T7（Android 9）上每个 connect 都在 3 ms 内失败，而车机自己的通话与音乐照常工作（#709）：Android 9–11 会以点名该管理器的 NPE 抛出，Android 13 先检查并抛 "bt get socket manager failed"；缺 socket manager 是任何 app 都开不出 RFCOMM 的硬约束，所以带着原因停止尝试，而不是把它当可重试的 IOException。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/transport/BluetoothLinkCheck.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/BluetoothRadioCheck.kt`

## 协议握手（iAP2 / MFi / Lockdown）

### identification 不能跨传输宣告长期数据，订阅状态属于单条链路
- 决策：蓝牙 identification 只用短生命周期身份，长期 accessory 数据（LocationInformation、VehicleStatus 等）只在 Wi-Fi 隧道的 iAP2 链路上宣告；`0xFFFA` 这类订阅归属收到它的那条链路。identification 只做标识：它既不触发 MFi，也不自己启动 CarPlay、订阅、电源、媒体或 UI 服务。
- 原因：iOS 可能把 Location 或 Vehicle 绑定到蓝牙端点，并在 RFCOMM 关闭后拒绝 Wi-Fi 上同样的数据；同理，在蓝牙链路上收到的订阅请求绝不能授权 Wi-Fi 隧道的输出。一次无线连接里的两条 iAP2 链路职责不同：RFCOMM 只用于认证并把 Wi-Fi 端点交给手机，长期数据走 Wi-Fi AirPlay 会话里的 iAP2 DataStream。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/transport/Iap2IdentificationClient.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/Iap2LocationClient.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/Iap2VehicleStatus.kt`
- 关联：[协议指南](../agent-guides/PROTOCOLS.md)

### 不声明容量就拿不到路名与 lane guidance；旧 iOS 拒收时要省略重发
- 决策：identification 必须声明 `MaxCurrentRoadNameLength`、`MaxAfterManeuverRoadNameLength`、`MaxLaneGuidanceDescriptionLength` 与 `MaxLaneGuidanceStorageCapacity`；若 iPhone 只拒收它不认识的 CarPlay 消息（旧 iOS 拒 0x4300/0x4301 这一对），就按 iAP2 允许的方式去掉这两条再发一次 identification。
- 原因：没有前两个上限，iPhone 会从 0x5201/0x5202 里省掉路名；只有 accessory 表示能存储时 iPhone 才发送 0x5204 lane guidance，否则完全不发，仪表上一条车道数据都收不到。重发只在这种"仅拒收消息列表"的形态下允许：只有两个消息列表参数被拒、各 ID 完整、且不含任何认证消息，否则不能这样修正。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/transport/Iap2IdentificationClient.kt`、`shared/src/main/kotlin/run/jianyun/coplay/iap2/catalog/Iap2Endpoint.kt`
- 关联：[协议向量](../PROTOCOL_VECTORS.zh-CN.md)

## 路线、车道与路口图

### 途经点到达时保留后续转向与原生车道

苹果地图会提前发送后续路段的 `0x5202` 转向与 `0x5204` 车道数据。到达途经点时，`0x5201` 状态 `2` 会撤下当前仪表导航。点「下一站」后，手机可能只更新当前转向及车道索引，继续引用先前发送的数据。

收到状态 `2` 时撤下已显示的导航和车道，保留索引高于当前转向和车道游标的预取数据。剩余的原生车道缓存等待手机发送明确的车道游标，视觉车道随当前引导一起失效。从到达状态进入状态 `0`、会话结束和显式清理时丢弃预取数据。同一路线在途经点等待期间可以重复发送状态 `2`。[台架复现 #156](https://github.com/jianyun8023/coplay-ecarx/issues/156)

### 视觉车道使用 `0x5204` 的车道字段

高德画面中的车道从左到右转换为零基序号、车道状态、方向角及单独的高亮角。整条车道的多个分支都高亮时，用推荐状态和完整方向列表表示。HUD、仪表预览和首页导航卡片使用这份结构。手机发来的有效 `0x5204` 优先，视觉结果在车机本地发布。首页卡片按确认后的车道内容显示或撤下，手机原生车道的隐藏标志和空车道事件只作用于原生车道。

`0x5201` 的车道显示标志控制手机发来的车道。高德在画面中显示车道时，仍可能上报 `laneShowing=false` 且没有有效车道内容。此时视觉补位由当前画面决定。取帧跟随 CarPlay 会话和主屏流 `110`。中控窗口退出后，仍在接收的主屏流继续通过原来的解码器向车道采样 Surface 输出。流结束或路线失效时撤下视觉车道，恢复取帧后由两张新帧重新确认。

首次发布或替换车道时，两张不同时间的采样帧须给出相同的车道、方向和推荐状态，包含未划线等占位的总槽数也须一致。按整组字形外缘中点相对卡片中心的水平偏移判断横移。偏移变化超过条高的三分之一（约半个槽距）且当前仍超出该中心范围时，从当前帧重新确认。滑入已居中的箭头组仍可在第二帧确认。已确认车道再次匹配时直接续期。

同一转向内，短暂取帧失败、未找到车道条、匹配被拒或出现不同候选时，已确认车道通常保留到最后一张支持原结果的采样帧之后 500 毫秒。若该帧同时识别到全屏路口图和左侧车道，后续过渡帧仅因未找到车道条或匹配被拒时，保留窗口为 800 毫秒。这个窗口覆盖切屏动画到右侧路口图可识别之前的交接。期限内再次匹配原结果即可续期，不同候选连续匹配两次后直接替换。失败帧打断候选确认，持续失败不能延长期限。保留到期后重新确认需要两帧，不支持的车道类型立即撤下。识别正常后如果没有收到新采样，沿用一秒过期。[右侧窗格路口图遮挡](#高德路口放大图识别)有单独的有效期。重复、乱序和过期帧不能刷新期限。Android 按 Rust 返回的下一期限安排回调，无后续帧时也能撤下结果。

转向、车道游标、来源变化、路线结束或原生车道接管立即使旧识别状态失效。采样代次变化后，采样器按原有生命周期重建 ImageReader 和镜像 Surface；采样条件失效时释放资源。GL 在取得新纹理时记录单调时钟，通过 EGL presentation time 传到 ImageReader；回调不能把取图或灰度转换完成的时间当成拍摄时间。识别前检查代次和重置时刻，排队的旧图不能参与下一转向确认。

仪表调试卡在没有车道截图时仍显示状态。短时保留期间，调试卡保留已确认的裁图与箭头，同时显示当前采样的失败或候选变化原因。Rust 提供查找、确认、采样超时及未找到车道条、匹配拒绝、不支持的车道类型等原因；Android 补充等待会话、路线、视频及采样器错误，并显示最近采样时间。日志记录状态转换、丢帧原因和清除原因，用于区分没有采样、尚未确认与识别失败。

现有车道角度映射可以渲染常见箭头。带边线的箭头、车道类型和角度映射尚未覆盖的组合沿用已识别的亿咖通图标号，保留仪表可呈现的细节。

采样线程在 Android 图像有效期间把 RGBA 转为 Rust 持有的灰度帧。转换固定取 `max(R,G,B)`，支持 ARM64 NEON 加速和 CPU 标量回退。整帧转换由内存带宽限制，在 OP3-Car 上只转换识别会读取的约 66–73% 像素并不更快，反而因分段处理慢 10–20%，因此保持整帧转换。之后各阶段直接读取这份灰度，任务结束或被丢弃时释放，避免把已归还的图像缓冲跨线程借出，也省去 Java 灰度数组和 JNI 数组复制。

像素识别在独立的车道识别线程上完成，结果存回同一个灰度帧，再交给导航线程。导航锁内只做资格、代次和时间校验、双帧确认和发布。识别是无状态的像素计算，移出锁后，主线程轮询代次、DIM 推送和原生路线事件不必等待单帧识别。识别线程和导航线程各自最多保留最新一张待处理帧，帧在两个阶段之间转交时只释放一次。导航线程拒收的帧也会在交接后释放。识别线程发现采样代次已更换时跳过识别，交给导航线程丢弃。

画面出现[右侧路口图窗口](#高德路口放大图识别)时，该帧不做车道识别，按未找到车道条处理。其余帧由识别线程按顺序尝试三种方式。

1. **复用。** 车道条连续两次识别出相同车道，且两次之间车道条区域的像素没有变化，这份结果才算已验证。区域在车道条四周各外扩八分之一条高，按条高的十六分之一分块取灰度均值，每块与记录值相差不超过 6 灰阶，且全帧亮暗参考相差不超过 4 灰阶，即视为未变化。已验证结果在最近一次实际识别后 1 秒内可以复用，过期后必须重新识别并再次验证。车道条或所在卡片的像素一旦变化，就不再复用。
2. **局部查找。** 不能复用时，若 2 秒内识别过车道条、且 3 秒内做过全帧搜索，就只在上一条车道条附近查找：左右各外扩两倍条高，上下各外扩一倍条高，裁到原搜索走廊内。分栏右窗的车道卡片贴到画面右缘，局部查找时右侧走廊延伸到画面右缘，否则这类车道条每次都要退回全帧搜索。只保留与上一条同一行的候选。候选碰到局部区域的裁切边时视为结果不确定，改做全帧搜索。局部查找使用与全帧相同的字形匹配和截断检查。
3. **全帧搜索。** 以上都不成立时，做完整的全帧搜索。

局部查找发现专用道等不支持的车道类型时，直接返回不支持。没有车道条、匹配被拒或候选碰到裁切边时，改做全帧搜索。缓存只记录成功的识别，最多保留 4 种车道条布局，按最近使用排序。采样代次变化（转向、车道游标、来源变化等）时，缓存随识别代次一起清空。缓存只改变识别耗时，确认规则不变：发布仍需两张一致的新帧，复用结果与新识别结果按同样规则计入确认。录制的 33 分钟高德导航按 5 fps 逐帧核对：在有车道条的 5594 帧里，76% 复用结果，17% 局部查找，其余为全帧搜索；缓存给出的车道与每帧全帧搜索的结果全部一致。局部查找的时效从 1 秒放宽到 2 秒、全帧兜底从 2 秒放宽到 3 秒后，有车道条时的全帧搜索从约 1100 次降到 388 次，剩下的基本是 3 秒一次的兜底。

持有 ImageReader 图像时只读取不可变、volatile 发布的采样宿主与代次，不等待导航锁。待处理视觉帧最多保留最新一张，替换时释放旧灰度帧并把新任务放到队尾，保持中间路线更新的顺序；正在执行的帧照常完成。原生导航事件不合并，清空和拒收路径同样释放图像。这样识别或 SDK 偶发变慢不会让采样器持图等待，也不会积压需要依次识别的过时画面。

采样间隔保留 200 毫秒。首帧到车道发布包含等待另一张有效确认帧。`lane vision timing` 用 `ticket` 和 `sampleNs` 关联样本，`captureMs` 从 GL 取得新纹理到 RGBA 平面可读，`convertMs` 包含读代次和灰度转换，`queueMs` 为识别线程排队，`recognizeMs` 为像素识别，`handoffMs` 包含导航线程排队与导航锁等待，`applyMs` 为确认状态更新，`publishMs` 为确认后的发布处理，`totalMs` 从本帧取样到发布处理返回。`gapMs` 是导航侧相邻两张接受帧的采样时间差，达到 500 毫秒时即使状态相同也记录。ImageReader 连续帧间隔达到 500 毫秒时，在归还图像后另记一条 `reader gap`，用相同代次和时间戳区分读帧间隔与下游处理间隔。开启调试日志时逐帧记录。

识别器宁可不出结果，也不发布局部车道。候选框首末槽外侧的相邻槽位仍有字形墨迹时，判定框或网格切分截断了车道条，拒绝该候选。检查窗口以网格槽中心为准，只取本框和其他候选卡片内部的像素，卡片外的地图不参与；槽位被遮住一部分时按可见比例折算墨迹下限；未划线、摩托等可跳过字形继续向外检查。全帧任一候选命中专用道等显式降级字形时，整帧不出结果，避免同排窄框漏掉专用道后把其余车道当作整条发布。

### 车道字形的图像矩归一化

固定领克 01 的 1920×1080 输入仍可能出现同形箭头匹配距离偏高。整数包围框由最外侧边缘像素决定，随后按高度缩放、按整数网格取平均，会放大抗锯齿导致的一像素差异。运行时按占用灰度计算中心和二阶矩，以加权中心为中心、横纵跨度各为对应标准差的四倍，将像素连续分配给相邻网格。占用和推荐笔画保留独立通道，网格按完整单元面积归一化，输入框外视为零背景，避免裁框留白量改变描述子。

模板生成器调用运行时的 `descriptor_soft`，统一量化后的特征计算。此方案应用于正常匹配流程，不新增失败后的像素平滑重试。既有特征平滑重试保留，按新描述子的离线结果把单槽和平均距离上限调整为 400、360，候选分差下限仍为 29。严格匹配中的可跳过槽位距离上限收紧到 360，平滑匹配仍为 285，避免把淡出的箭头当成未划线等可跳过字形。

完整性和亮度单独判断。纯箭头组至少有一个字形达到条带参考对比度 28% 的像素数不低于字形高度，避免压缩噪点让淡出的推荐箭头重新显示成灰色车道。含无方向的车道类型标记时，保留稀疏笔画门限 `max(字形高度 / 4, 4)`。常规检查只统计实际输出的字形。夜间灰色直行兼右转、掉头图标（Back 13）的原始笔画仅有约 20% 对比度。仅当整组输出都是这种图标，且同条带中另有通过亮度检查的灰色占位标记，才允许后者佐证可见性。标记匹配距离须小于与次选的距离差，标记不计入车道数。

从主组向两侧扩展时，以主组各槽笔画占用量的中位数为基准。占用达到 18% 的槽可以成为边界。压缩后的“未划线”等占位格可能降到 12% 至 18% 之间，仅当笔画覆盖至少四分之一条高且外侧还有达到 18% 的槽时才跨过。中间每个槽仍须通过字形匹配，只有已知占位才跳过。这样能保留另一侧的车道，也能排除横向拖影。

左侧搜索底界取画面高度的 76% 与宽度的 3/8 中较大者，仍受实际画面边界限制。1920×880 画面中，分叉卡片的底边可达第 669 行。画面宽度超过高度两倍时，若连续三行均找不到足够长的水平边，则合并相邻三行边缘再检查，以覆盖断开的卡片底边。定位出的条带仍需满足原有背景一致性检查。

寻找卡片横向边缘时可越过搜索走廊，仍受背景一致性、整帧边界和原有最大条宽限制。搜索走廊是定位范围，不能被当作卡片的真实边界，否则页面停在横向拖动位置时，会把完整卡片截短并连续漏识。

车道条下沿与地图边缘连成一线时，按下沿推算的框可能覆盖卡片外的地图。即使左边界和宽度各自接近，两者的偏移也可能叠加到右侧。合并候选时保留原有位置和宽度检查，另要求右边界相差小于 36 像素，条高相差不超过较小条高的 1/14。高度决定箭头槽距，因此即使左右边界一致，也要分别验证高度明显不同的框。局部和全帧查找共用此规则，仍按原有字形、相邻槽和完整性要求验证。

切格时，若卡片侧边附近有贯穿条高 10% 和 90% 两个位置的边带，且向内有至少半个条高的连续留白，则仅从列投影中排除该边带。原始笔画仍参与相邻槽和截断检查。

箭头组中心偏离卡片中心超过条宽的 20% 时，只有严格匹配出至少两条车道且包含推荐方向才可接受。靠近边缘的一侧至少留出 0.6 个槽宽，且该侧留白区的上半部不能有笔画。相邻槽检查仍然生效。这样能区分整体横移和只剩部分箭头的画面，避免把卡片边缘露出的箭头尖漏算。单帧无法排除完全移出画面的车道，仪表仍要求两帧确认。

日间分屏的半透明车道条会随壁纸变暗。灰色笔画亮度约为 169，背景从模板的 245 降到约 207 时，原占用通道会削弱灰色箭头和复合箭头的非推荐分支。对背景亮度高于 169 的条带，按模板与实测灰色笔画的对比度之比放大占用通道，增益限制在 1 到 2 倍。相邻槽的完整性检查使用相同增益。增益也会凸显下方圆角，切槽前排除从两个底角向上连续且逐行不变宽的边缘笔画，避免多切出一槽。推荐通道和可见性检查仍用原始对比度，避免把灰色分支当作推荐方向或把淡出画面当作有效车道。

日间严格匹配已经把字形首选判为“未划线”，但距离超过占位上限且未超出普通单槽上限时，可用完整槽宽重新检查细笔画。两次首选必须都是“未划线”，两次分差均须至少 29，复核距离必须通过原有占位门限。无法确认的占位仍拒识。

方法参考 [VLFeat 的连续空间分格](https://www.vlfeat.org/api/hog.html)和 [ICFHR 图像矩归一化论文](https://www-i6.informatik.rwth-aachen.de/publications/download/789/Kozielski-ICFHR-2012.pdf)，这里只采用空间加权和中心、尺寸估计的思路，不是完整 HOG 或论文识别系统的复现。

2026-12-12 离线复验以 v14（`b0f4ea3bf`）为基线。用户原始 30 张图片中，26 张正样本从 2 张正确恢复到 26 张正确，4 张负样本均无误报。三套固定 1080p 测试集的 1456 张正样本从 1353 张完整匹配提高到 1434 张，110 张负样本误报从 2 张降到 0 张，69 张预期降级样本不变。仍有 22 张正样本拒识，不能把该结果解释为任意画面的准确率。

历史 run-02 的 172 张正样本、8 张降级样本及 8 张负样本保持通过；另 5 张补充真帧通过。历史实采 150 帧中，142 张正样本匹配、6 张负样本无误报，另 2 张按原标签计为漏识：`f_20261129-210555.png` 和 `f_20261129-213336.png` 均处于横向滑出，卡片或条带已被裁切。新完整性条件拒绝这类静态过渡帧；原标注和评测规则不改写，不以调整标签消除回退。测试像素固定为 v14 字形及真实裁剪，不随识别模板重生成。

三段视频共 47 分 14 秒，其中长回放为 33 分 11 秒，按 5 Hz 检查 14172 帧。录制文件为 1280×720，两种实现均使用相同双线性缩放转为 1920×1080，再取 `max(R,G,B)`。实际 `LaneAnalyzer` 的缓存及局部查找结果与逐帧全帧搜索完全一致。此前复核的地图误报、淡出错误和局部条带提前接受在对应的 5 Hz 样本中被拒绝，单帧漏识恢复；横向拖动后连续 4.2 秒的完整条带也保持识别。视频没有全部逐帧独立真值，不能用输出帧数代替准确率。

在 Apple M4 上交替执行 v14 和 v15，识别层耗时如下，包含缓存路径，排除视频解码、缩放、灰度转换、队列和仪表绘制。平均基本持平，尾部耗时降低；最大值没有下降。这不是车机端到端性能或功耗数据。

| 耗时 | v14 | v15 |
| --- | ---: | ---: |
| 平均 | 1.393 ms | 1.377 ms |
| P95 | 3.543 ms | 3.217 ms |
| P99 | 6.973 ms | 6.488 ms |
| 最大值 | 14.540 ms | 14.632 ms |

2026-12-12 在 OP3-Car（Android 9、固定 1920×1080、大核最高 1.44 GHz）回放武汉过渡和切屏交接两段 H.264 录像，时长分别为 135.38 秒、100.75 秒。片段以码流复制截取，v14 和 v15 使用相同文件，设备与本地 SHA-256 一致。按 v14→v15→v15→v14 顺序运行现有 `LaneVisionReplayDeviceTest`，使用 release 优化的 Rust 库和相同的 debug instrumentation 宿主，保留设备后台服务。链路包含 MediaCodec 解码、GL 输出到 1920×1080、200 ms 采样、灰度转换、实际 `LaneAnalyzer` 和导航输出线程的 core 状态应用。基线识别源码为 `b0f4ea3bf`，v15 识别源码为 `3ca6f1c3`。

下表从采样时间戳计到 core 状态应用完成，包含启动样本；CPU 是测试进程累计 CPU 时间占墙钟时间的比例，按单核 100% 计。它不包含新条带等待两帧确认的时间，也不包含实际仪表绘制和显示。

| 片段 | 版本 | 采样数 | 平均 | P95 | P99 | 最大值 | 进程 CPU |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 武汉过渡 | v14 | 658 | 26.7 ms | 52.2 ms | 66.4 ms | 263.9 ms | 23.5% |
| 武汉过渡 | v15 | 654 | 29.6 ms | 60.3 ms | 75.6 ms | 188.9 ms | 24.1% |
| 切屏交接 | v14 | 435 | 54.4 ms | 84.9 ms | 106.8 ms | 288.6 ms | 30.6% |
| 切屏交接 | v15 | 435 | 50.2 ms | 77.7 ms | 101.0 ms | 229.2 ms | 29.0% |

四轮 instrumentation 均通过，无超过 1 秒的采样间隔。v15 的最长采样间隔分别为 246.2 ms、381.8 ms；导航事件等待 P99 分别为 3.5 ms、4.4 ms。武汉片段的全帧搜索从 152 次增至 236 次、局部查找从 114 次降至 29 次，复用次数为 392→389，识别均值从 8.51 ms 增至 10.46 ms；该片段 P95 总耗时增加 8.1 ms，切屏交接则降低 7.2 ms。两段 v15 的 P99 均小于 200 ms 采样周期，未发现阻塞发布的性能问题；不能把两段短回放解释为任意场景的性能上界或实际仪表显示延迟。

动画验收上限是完整新条带可读后的新增确认延迟不超过 1 秒。对 14 段各约 3 秒的片段，按原始解码时间戳模拟 200 ms 采样、50 ms 密集采样和短时补抽三种策略，各测试 0、50、100、150 ms 初始相位，并另做逐解码帧核对。人工标注其中 10 次新条带出现或切换：200 ms 采样从完整条带可读到实际 core 双帧确认耗时 204–485 ms，40 次均在 1 秒内。所有策略在这些片段中均未发布超出人工标注的车道数、方向或高亮；两个跨搜索走廊片段的已确认车道持续保留。逐解码帧仍能遇到淡出时的单帧错误候选，由既有双帧确认过滤，因此不能以单帧命中直接发布。

补抽试验在已确认车道出现候选变化、未找到条带或拒识时，用 600 ms 窗口临时缩短到 50 ms，触发间隔至少 1 秒。它只改善上述 10 次切换中的 2 次，最坏确认延迟仍为 485 ms，14 段片段的识别次数从 750 增到 847（约 13%）。始终密集采样可把最坏值降到 269 ms，但识别次数升到 2000（约 2.67 倍）。失败原因不是可靠的动画信号，首次出现车道时也未必触发短时补抽。因此生产仍保持 200 ms 采样和现有双帧、过期及遮挡规则，补抽方案未启用。这些时间只到 core 确认，实际仪表绘制和显示延迟未测。

适用文件：`native/nav-vision/src/lane/matcher.rs`、`native/nav-vision/src/lane/mod.rs`、`native/nav-vision/src/lane/strip.rs`、`native/nav-vision/src/lane/table.rs`、`native/nav-vision/src/bin/lane-descriptor.rs`、`native/nav-vision/tools/gen_table.py`。构建、回归入口及测试素材来源见 [nav-vision](../../native/nav-vision/README.md)。

### 高德路口放大图识别

全屏布局的路口卡片在画面左半边，示意图与实景图构图不同，分别识别。示意图由卡片边界或绿底色带定位，候选区域都需有黄色引导线。卡片边界也适用于绿色上沿被道路分隔或三维投影视角的示意图。白天的深蓝卡片与三维地图道路颜色接近，按深蓝边界定位时，先检查图像上沿左右两侧是否都有亮绿色。部分白天透视图的上沿是蓝天，建筑还可能遮住一侧天空。此时上沿 7 个采样点中至少 4 个须呈天蓝色，并且在距上沿约 30% 图高处，左右两侧都须有绿地。卡片下沿和黄色引导线仍须通过检查。

实景车道级大图使用蓝色引导线和深蓝渐变页脚，识别器在左半边搜索页脚，再核对深色卡片边缘和照片下半部的蓝色引导线。裁切仅取照片区域。

全屏导航的卡片底色在不同采集画面上有差异。左侧示意图和实景图先用预设的深色和深蓝色范围定位。798 白天录像中常见 RGB（4, 11, 36），1920 × 944 车机截图中常见 RGB（18, 26, 45）。白天示意图按卡片宽度推算高度，定位左边缘后会在上一个采样间隔内逐像素回查，减少边缘混色造成的裁切偏差。

遇到预设范围外的底色时，示意图从亮绿色或天蓝色上沿的上方取色，实景图从页脚反推的照片上沿上方取色。取样点及用于匹配的像素都必须呈深蓝色，避免把亮度接近的灰蓝色天空算入标题栏。取样点须在横向和上方都有相近的底色，各通道容差为 6。取色结果只对当前候选有效，避免地图主色、切屏或昼夜变化影响后续识别。

示意图下沿和实景图两侧须与所取底色一致，或整组符合预设深色范围，以兼容图下阴影。定位照片上沿时也将预设深色阴影视为背景。白天 1920 × 944 车机实采覆盖绿底和蓝天两种全屏示意图，额外的深蓝色底色变体使用合成对照验证。

夜间 1920 × 944 车机实采的全屏示意图中，道路会截断绿色上沿，需靠卡片边界定位。标题栏常见 RGB（1, 5, 16），下沿常见 RGB（1, 4, 11）。夜间近黑边界的蓝色通道上限从 15 调至 20，给压缩色差留出余量。红、绿通道上限仍为 15。

临近路口时，高德可能先收起底部车道条，保留上方示意图。此时图下方直接露出地图。若未找到深色下沿，仅对近黑标题栏的夜间示意图检查图宽 1/8 和 7/8 处。优先接受两列在图内上沿和下沿都呈绿色、在预计底边下方均不再呈绿色的图。

分叉道路可能盖住其中一列，透视图也可能在上沿显示天空。这时在上沿、1/4 和 3/10 图高处寻找同一行两侧的绿地，并要求图宽中间三分之一内至少两个采样点的黄色引导线在预计底边处结束。底边下方 7 个采样点均不能呈示意图绿色。再向下一个采样步长，以及底边以下 1/6 图高处，任一行有过半采样点呈深色卡片底色时均放弃，避免切屏时提前截取仍带车道条的图。原来的尺寸、黄色引导线总量和双帧确认要求保持不变。路口图检出不生成车道箭头。

CarPlay 分栏右侧路口图优先按左右窄蓝灰边框定位。两条边框从同一行开始，上方是导航标题栏，并在窗口底部前结束。边框间距为画面宽度的 27%–30%，左边框位于画面宽度 66%–74% 处，窗口高宽比按 16:25 计算，窗口内须有明显明暗差。内边缘取多行中最贴近边框的位置，画面内容与边框同色时裁切框不变。遇到贴满 1080p 分栏右窗的宽幅示意图，两侧绿底从蓝灰标题栏下起始，在对应高宽比的位置共同结束，并有黄色引导线。底边从已定位的左右图窗边缘向内取样，避开向外展开的道路和浅色路缘。白天浅色分栏的图下方是半透明灰色车道条底栏，常见 RGB（146, 144, 157）。三通道亮度不低于 120、差值在 20 以内且蓝色最高时也按卡片处理。道路伸出图窗右上角时，首行测得的图宽会偏窄约 13 像素；夜间分栏录像中也有图底略低于推算位置的帧。因此底边搜索范围延伸到推算位置下方 4 个采样步长。2026-12-25 用白天分栏实车截图和 29 段 OP3-Car 录像回归，补回 2 张截图和 26 帧录像中的路口图，没有新增误报，录像中原有的检出也没有丢失。卡片滑入、右边缘尚未到位的帧仍不识别。仪表裁切略向内缩，遮挡判断仍用整张图。1920 × 944 分栏的示意图也可能嵌在夜间蓝灰卡片或白天浅色卡片内，图宽约为画面宽度的 25%，左右各留约 44 像素卡片边。两侧须同属蓝灰或浅色。白天卡片边缘受压缩影响，实测蓝色通道可低至 179，因此仅在查找两侧留白时接受三通道均不低于 170、最大差值不超过 40 的浅色。两侧卡片边宽在画面宽度的 1/64 到 1/32 之间、相差不超过一条边框宽时，以整张卡片作为窗口，卡片宽度和右缘位置沿用贴满分栏时的限制。仪表只取图内部分，遮挡判断用整张卡片。图底先在距左右边缘约 7% 图宽处取样。道路挡住绿底时，两侧各自依次尝试 1/8、1/4 图宽处。如果这三处都被挡住，再检查 1/20 处的路外绿地和 1/3 处的中央隔离带。仍须在两侧都找到绿底，并确认图下方的卡片底色和图内黄色引导线。2026-12-25 晚 v22 实车截图中 26 张此类路口图由漏检全部补回。素材库原有 2,053 张结果不变，29 段 OP3-Car 录像只多出 1 帧夹在已检出帧之间的路口图。707 街的分栏实景照片占画宽约 22%，在导航窗口内居中。用蓝色引导线、渐变页脚和照片周围的窗格底色定位，只将照片裁给仪表。遮挡判断覆盖包含两侧留白和页脚的导航窗口。白天分栏也接受浅色或深蓝窗格。左右实景图的上沿可能因压缩混色，各取样列分别向上检查一到两个采样步长的背景。798 录像覆盖白天全屏、夜间全屏与分栏，白天分栏用合成帧测试。

右侧窗格出现路口图时，图会占住原本在转向提示下方的车道条。车道取帧在同一张 RGBA 上查找右侧窗口，并随灰度帧交给车道识别。分栏左侧只有地图，窗口出现时画面上没有可识别的车道条，因此跳过该帧的车道识别，按未找到车道条处理。2026-12-16 用 4 段 OP3-Car 录像按 200 毫秒采样回放 15,157 帧，其中 1,677 帧出现右侧窗口而跳过识别。与改动前相比，每帧显示的车道和发布结果全部一致，这些帧的诊断原因由匹配被拒绝变为未找到车道条。在 Apple M4 上，查找窗口与车道识别的合计耗时减少 12%；连同局部查找贴右缘的修正，全帧搜索从 8,881 次降到 6,806 次。当前帧没有车道条或匹配被拒绝时，窗口覆盖有效的已确认车道条 80% 以上面积即可保留车道。同一转向从全屏切到已识别出右侧路口图的分栏也适用，切换前已确认的左侧车道条坐标会随布局移动。最后匹配帧同时有全屏路口图和左侧车道条，且后续未出新帧或只出现无车道条、匹配被拒绝的过渡帧时，从最后匹配帧最多保留 1.5 秒。已经确认遮挡时，从最后一张有效遮挡帧最多保留 1.5 秒。两种情况都为采样和处理延迟留出 500 毫秒。窗口消失且暂时未匹配到车道时，从最后一张有效遮挡帧保留最多 500 毫秒，以便全屏车道接续。遮挡帧打断待确认候选，最后一张匹配帧的时间保持原值。转向或车道游标变化、路线结束立即使旧结果失效。仪表下一转向箭头使用手机发来的导航动作。车道箭头由原生车道数据或画面上可见的车道条提供。

Rust 在 ImageReader 回调内借用同一张 RGBA 图像。nav-vision 负责查框和缩采样，core 负责双帧确认、显示截止时间和缓冲复用。两次连续的有效识别须在 1.25 秒内给出同一类型，裁切位置和尺寸各允许一个识别取样步长的变化。成图后按 800 毫秒有效期刷新。中控工具栏收起时，仍能识别到实景图便在原显示期限内保留已发布的位图，等待新裁切框确认。两块可复用缓冲只存放宽度上限为 330 像素的裁切结果，逐字节比较以识别相同画面。像素变化时 Android 分配新位图，Rust 直接写入其像素区。采样线程在位图更新或检测到无图后通知仪表主线程更新视图。相同画面延长显示截止时间，过期后再次续期也通知仪表更新。仪表周期检查负责无后续采样时的到期清除和显示条件变更。车机诊断记录首次成图的识别用时、位图就绪时间和仪表视图首次绘制，使用单调时钟关联。车道队列使用独立的灰度帧，帧内附带同一张图上找到的右侧窗口位置。诊断还记录至少 500 毫秒的采样镜像间隔，可用帧时间戳与读取、处理日志对照。

## iAP2 链路、MFi 与 Lockdown

### iAP2 线上约束：CSM 参数是有序表，同步发起方与 ack 模式随传输不同
- 决策：CSM body 保持有序参数列表（允许重复 parameter id、保留线序），调用方用"取第一个/取全部"而不是把 body 转成 map；未知或无 schema 的端点仍要能按通用方式构造与读取，不允许凭空发明字段 ID。链路开启时，无线 RFCOMM 由手机发起同步并保留 ack（为蓝牙），AirPlay type-130 隧道由 accessory 发起同步并使用零 ack（匹配 Wi-Fi）。
- 原因：CSM 允许重复的参数 ID 且线序有意义，映射成 map 会静默丢数据；端点注册表刻意保存在源码里而不是运行时读 markdown，以保持构建确定并让类型化消息能引用具名端点。发起方与 ack 模式是实测的对端行为：蓝牙一侧让手机发起同步并保留确认，Wi-Fi 一侧由 accessory 发起并使用零确认，反过来就建立不了会话。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/iap2/wire/Iap2Wire.kt`、`shared/src/main/kotlin/run/jianyun/coplay/iap2/body/Iap2BodyBuilder.kt`、`shared/src/main/kotlin/run/jianyun/coplay/iap2/catalog/Iap2Endpoint.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/Iap2LinkChannel.kt`
- 关联：[协议向量](../PROTOCOL_VECTORS.zh-CN.md)

### MFi 寄存器访问的时序与 CH341 命令形态都是硬件事实
- 决策：一次寄存器读拆成"先只写选择寄存器（带 STOP）"加"另一段纯读事务"；写入总线的每个字节各发一条裸 `0x80` 命令，而分段读里"只发地址"那一步用一条批量 `0x80|n`；STOP 与随后的 START 之间保持总线空闲约 3 ms；复位时 RST 必须主动驱动而不是浮空释放；探测按 `0x10` 再到 `0x11` 的顺序，允许首次 NACK 只是唤醒睡着的协处理器。
- 原因：只有裸 `0x80` 会被控制器以 ACK/NACK 状态字节回应，批量写完全不回状态字节；每字节一条裸命令才能在写入字节数不变的前提下让传输层逐字节检查 NACK，而地址 setup 若也发裸 `0x80` 会多出一个状态字节、把整个回答移位（硬件验证过的参考实现正是批量形态）。2.0C 版控制器在 STOP 后不足约 3 ms 就 START 时会 NACK 读地址并改成 0xFF padding。复位窗口要求 RST 被主动拉低或主动驱动高，释放成输入形态会让没有上拉电阻的板子上的地址选择变成未定义。协议 major 寄存器不参与这段序列——所有观察到的 major 用的是同一批寄存器。CH341 不区分 I2C NACK，所以协处理器睡眠时要重试完整的"选择+读"对，只重试纯读那半会一直读到旧寄存器；没有可用协处理器时 CH341 会返回全 0/全 1 的总线数据。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/mfi/MfiAuthenticationClient.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/Ch341I2cStreamEncoder.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/Ch341I2cTransport.kt`、`shared/src/main/kotlin/run/jianyun/coplay/mfi/MfiDeviceScanner.kt`

### Lockdown 的 TLS 与 USBMUX 复用受对端行为约束
- 决策：Lockdown 专用 USB 通道上的 TLS 客户端引擎不校验对端证书（与锁定的传输行为一致），并且明确不得复用于互联网或通用 TLS；pair record 的 root identity 同时用于 session 与 service 两条 TLS 通道。USBMUX v2 握手按"proto=0、length=20、version=2"的回复判定成功。
- 原因：Lockdown 两个通道都出示 pair record 里的 root identity，`HostCertificate` 属于配对而不是这层 TLS 身份，按常规校验会失败；把该引擎用到别处等于放弃证书校验。USBMUX 的对端在 v2 握手里回的是同一个 `proto=0`、length=20、version=2 包，协议 1 并不是另一种"版本回复"，等它只会丢掉有效回复并超时。Lockdown 会话还必须活到 service stream 结束，`use` 语义要保证清理失败时不吞掉原始失败。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/transport/LockdownTlsEngineFactory.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/LockdownCarKitClient.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/Iap2UsbMuxHost.kt`

## 权限与平台前提

### 权限边界：不用 ADB/shell，hidden API 豁免最小化，运行时广播靠本 app 签名权限界定
- 决策：所有平台操作都走 app 自身获得的权限，不用 ADB/shell 兜底、不改凭据、不重复重试写入、不豁免 hidden API 限制；确有需要时豁免只加在该次调用实际使用的签名前缀上；USB 权限结果用 manifest 里声明的签名权限接收。
- 原因：豁免在进程整个生命周期内有效，而 CoPlay 的进程同时跑着 CarPlay，多豁免任何成员都会影响别的调用，所以只能放行必要的那几个。Android 13 才引入 `RECEIVER_NOT_EXPORTED`；此前运行时注册的 receiver 接受任意 app 的广播，而 USB 对话框结果正是经由本 app 自己的 PendingIntent 发出、带本 app 身份，用只有本 app 能持有的签名权限界定是这一版上唯一可靠的来源约束。手动热点这条路径也刻意保留边界：只做一次显式请求，不授予权限、不重试写入。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/network/ManualHotspotControl.kt`、`shared/src/main/kotlin/run/jianyun/coplay/network/PlatformTetheringStart.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/UsbPermissionBroadcast.kt`
- 关联：[平台权限](../ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md)

### 部署配置不内建 Apple/CH341 身份，设备访问权限由构建授予
- 决策：成品里不内建 Apple 或 CH341 的 VID/PID；CH341 只匹配部署配置显式允许的身份，iPhone 只接受部署配置里的 Apple USB 身份。Linux `/dev/i2c-N` 的访问由目标构建授予，代码不改也不绕开 SELinux 策略与设备权限。
- 原因：接到目标车机上的实际硬件必须先被识别出来，内建 ID 一旦猜错就是全程匹配失败；`/dev/i2c-N` 的权限属于构建与系统镜像，是前提而不是运行时可绕过项。协议行为上已知的固定点（Apple vendor request `0x52`、value `0`、index `4`，随后选择配置 `6`）同样由部署配置约束，而不是在代码里凭空假设。
- 适用：`shared/src/main/kotlin/run/jianyun/coplay/orchestration/CarPlayRuntimeConfig.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/Ch341DeviceMatcher.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/IphoneUsbHost.kt`、`shared/src/main/kotlin/run/jianyun/coplay/transport/LinuxI2cTransport.kt`
- 关联：[构建指南](../BUILD.md)
