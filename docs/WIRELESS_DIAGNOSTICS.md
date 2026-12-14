<a id="wireless-startup-diagnostics"></a>

# 无线启动诊断

连接卡住时，尽量在等待期间[保存诊断报告](features/diagnostics.md#71-保存诊断报告)。先按[连接定位步骤](cookbook/recipes/trace-connection.md)选定版本、日志段和代次，再查 `wireless startup`。[WirelessStartupDiagnostics](../shared/src/main/kotlin/run/jianyun/coplay/network/WirelessStartupDiagnostics.kt) 在 Bonjour 启动后开始采样，默认间隔 10 秒，会话激活或拆除时另有结束记录。

<a id="interpreting-an-incomplete-connection"></a>

## 按等待阶段定位

`waitingFor` 表示这条摘要生成时还缺哪一步。先查同一轮的最后一条摘要，再向前找失败记录。

| waitingFor | 已观察到的进展 | 接下来查什么 |
| --- | --- | --- |
| `Bluetooth_iAP2_authentication` | 尚无认证完成记录 | `bootstrap phase=` 和 `bootstrap stall`，对照[握手阶段与重试预算](RFCOMM_LOCAL_RECOVERY.zh-CN.md#阶段与预算) |
| `WiFi_configuration_or_start_request` | 已认证，尚未记录启动请求 | `wifiConfigs`、`iap2 availability`、手机是否明确拒绝无线 |
| `WiFi_discovery_or_AirPlay_TCP` | 已发出启动请求，尚未接收 AirPlay TCP | 热点关联、Bonjour 解析、监听地址族和控制端点探测 |
| `AirPlay_protocol` | 有入站 TCP，尚未激活会话 | 认证、SETUP 和 `airplay control request/response` 的状态码 |
| `none` | 会话已激活 | 核对[首帧与稳定帧](CARPLAY_STARTUP_SAMPLING.zh-CN.md)，再查隧道交接 |

## 发现与控制端点

| 字段或事件 | 可以判断什么 |
| --- | --- |
| `authenticated`、`wifiConfigs`、`startRequests` | 蓝牙认证结果、Wi-Fi 配置和启动消息发送次数。手机是否接受要另看应答 |
| `iap2 availability` | 有线、无线和主题可用标记。异常元数据只做记录 |
| `ipv4Usable`、`ipv6LinkLocal`、`ipv6Scoped`、`wireless endpoint` | 热点接口可用地址、选用的地址族、监听端口、信道和安全模式 |
| `bonjourAdded`、`bonjourResolved`、`bonjourAddressMismatch` | 控制服务发现、解析及地址族不匹配次数。全部为零时无法区分未入网、组播不可见和地址不可达 |
| `control probe stage`、`control probe failed after` | 已解析但卡在 `CONNECTING` 时查 TCP 可达性和源接口。到 `REQUEST_SENT` 才超时，说明已发出 `/connect`，尚未得到可用响应 |
| `connectProbe2xx`、`lastProbe` | 控制端点返回成功响应的次数与最近结果 |
| `airplay TCP accepted`、`tcpAccepted` | 有连接到达监听端口。仅凭此项无法识别对端或确认协商成功 |
| `airplay control request/response` | 方法、路径类别、字节数与响应状态。省略高频反馈、载荷、请求头、查询串和未知路径 |

## 蓝牙与隧道交接

发出交接请求后，等待隧道就绪的预算为 45 秒。[控制器](../shared/src/main/kotlin/run/jianyun/coplay/orchestration/CarPlayController.kt) 会结合当前会话和本代渲染记录处理超时。

- `STEP handoff/complete` 表示隧道 iAP2 已就绪，蓝牙引导链路释放。此时预期的 CSM EOF 可记录为 `stage=CONTROL handoff-completed`。提前断开或明确拒绝仍按失败处理。
- `STEP handoff/fallback` 表示已有画面但隧道未就绪。控制器保留 AirPlay 和蓝牙引导链路，继续通过蓝牙处理 iAP2。后续隧道就绪时仍可[切换到隧道](../native/core/src/session/wireless_state.rs)。写入已确认连接历史还需要原有的隧道认证证据。
- 只有会话激活、没有本代渲染证据时，不能靠激活状态保留黑屏会话。查 `WIRELESS_TUNNEL_NOT_STARTED` 和后续恢复记录。

<a id="association-limits"></a>

## 热点关联的判读限制

无线 CarPlay 可以同时使用蜂窝网络上网。手机状态栏没有 Wi-Fi 图标时仍可能已接入，无需为此手动加入热点。

手动热点和本地热点可能显示 `association=not_exposed`。Android 9 手动热点还会尝试注册只读 SoftAP 回调，记录 `wireless SoftAP associatedClients=<count>`、`softApState`、`softApCallbackAgeMs` 和 `softApObservation`。注册和注销在连接线程外执行，观察器随热点管理器关闭，不重启热点或更改设置。

| softApClients | 含义 |
| --- | --- |
| `unknown` | 尚未收到数量回调 |
| `unavailable` | 回调不可用或注册失败，检查脱敏后的异常类型 |
| `0` | 系统最近一次报告零个客户端，无法排除延迟或此前已接入 |
| 正数 | 系统热点的客户端总数，可能合并多个频段，无法指认所选手机 |

`wireless snapshot cached=true` 保留上次周期样本，`fresh=true` 在热点持有者关闭前读取当时的内存计数。两者采样时间不同。诊断不导出热点凭据、客户端 MAC 或 IP。要确认某台手机的关联或组播收发，需要单独的接入点记录或抓包证据。
