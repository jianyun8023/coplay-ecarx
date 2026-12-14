# 会话生命周期与恢复

[返回技术架构](../ARCHITECTURE.zh-CN.md) · [连接实现指南](../agent-guides/SESSION_AND_TRANSPORT.md#host-recovery)

## 谁持有状态

| 生命周期 | Rust 决策与状态 | Kotlin 资源与执行 |
| --- | --- | --- |
| Controller | `session::controller`：用户已接受的仪表选择、跨 session 恢复意图 | Controller、Executor、UI 回调与对象引用 |
| 单个 AirPlay session | `session::airplay`：协商、stream 代际、内容发送计划及结果提交；命令布局复用 `protocols::airplay` | socket、cipher facade、写锁和平台对象身份 |
| 共享媒体引擎 | 输出租约、缓冲音频候选替换与退出条件 | 流对象表、资源锁、实际关闭及清理完成事实 |
| 单条媒体流 | 队列、时钟、背压、编解码与路由 | Surface、AudioTrack、MediaCodec 和实际调用结果 |
| 宿主 | `session::connection_recovery` 管理跨控制器的恢复预算和动作 | 定时回调、菜单事务、USB 枚举与控制器重建 |

## 后台交接与仪表选择

[CarPlayBackgroundSession](../../app/src/main/kotlin/run/jianyun/coplay/CarPlayBackgroundSession.kt) 允许新界面接管存活的连接。仅界面离开时，日夜同步可以继续跟随会话。`store` 发现控制器或媒体接收端实例变化时，会关闭原仪表输出和车道采样。`clear(expected)` 检查控制器身份，避免旧回调清理新连接。

仪表内容的两层状态分别收归 `session::controller::dashboard` 和 `session::airplay::cluster_content`：前者保存 Controller 已接受的跨 session 选择、暂停／可见性及路由计数，后者保存单 session 的请求、实际交付、显示状态和发送／提交规则。命令编码与 stream 代际继续复用现有 owner。UTF-16 URL 保真，暂停选择与已交付内容有别，showUI／关键帧的实际结果分别提交；部分或迟到发送可使显示状态未知，失败的新选择不覆盖 Controller 已接受选择。Kotlin 保留写锁、调度与实际发送，opaque 内容快照与平台路由 identity 一次发布，路由读取不等待网络写锁；teardown 的各清除入口不额外推进协商代际。

## 媒体输出何时可以停止

[CarPlayMediaEngine](../../shared/src/main/kotlin/run/jianyun/coplay/airplay/CarPlayMediaEngine.kt) 按请求所属的会话返回普通音频元数据。关闭会话时，只移除该会话的元数据、待启动麦克风和抓包对象，抓包对象移出表后再关闭。若其他会话仍注册了同一麦克风 ID，旧会话关闭时必须保留该输出。

### 缓冲音频

[引擎状态机](../../native/core/src/media/audio/buffered_state/engine.rs) 的寿命与媒体引擎一致。单条流另有自己的队列和时钟。

Rust 决定 idle／installing／retirement-only 阶段、候选取消、退休资格和安装／屏障转移；Kotlin 保留实际owner、transition、stream 引用及原 ownership lock，以 === 报告身份事实，并在锁外执行 close／start。退休资格放在引擎实例的 WeakHashMap 中，value 为 Rust opaque 值，继续保持弱引用寿命，不新增全局 ID或不断累积的退休集合。close 正常返回与 outputCleanupComplete 是不同事实：取消候选不提前释放屏障，只有匹配 transition 能提交或清屏障。异 session begin 已退休旧资格时，后续取消不恢复；普通 TEARDOWN不退休该 session。普通音频与 cluster 的资源身份和输出规则独立，不并入此 buffered 协调器。

### 其他共享输出

[输出租约](../../native/core/src/media/output_lease.rs) 按引擎代际、输出种类、流类型和 `audioType` 区分输出，并记录持有会话。Kotlin 在注册时申请租约，在 TEARDOWN、关闭、对端 EOF 或替换时释放。只有最后一次释放才允许停止对应的音频、麦克风或屏幕输出。旧回调不能停止仍有替代注册的输出。

Kotlin 持有实际资源、AudioMeta、抓包对象及 CAS 结果。`media::audio::scheduler` 决定压低音量的通知。最后一个持有者释放或空持有者重复恢复音量的行为保留，无关的旧请求不能清除当前提示音。路由断开后的同流恢复、麦克风发送端与配置替换各有独立规则。

## 重试预算与重置条件

握手和单次无线运行各自管理局部恢复。[宿主恢复策略](../../native/core/src/session/connection_recovery.rs) 决定何时重建整条连接。Kotlin 持有会话引用、定时任务和菜单状态，检查代际并执行拆除。

预算与宿主同寿命，controller／run 重建不会创建新预算。启动失败仍最多自动重试五次，延迟为2／4／8／16／30 秒；整栈重试没有次数上限，普通退避封顶 30 秒，已标记的 iAP tunnel 错误仍固定等待 15 秒。整栈计数包含启动失败和 tunnel 重试；两套计数在调度时消耗，失效或取消不退还。没有 session active 重置时，启动失败 → tunnel 失败 → 普通失败的延迟依次是 2 秒 → 15 秒 → 8 秒。网络变化重建 run 不消耗宿主启动预算。

| 宿主事件 | 启动预算 | 整栈退避计数 |
| --- | --- | --- |
| session active | 保留 | 清零 |
| 首帧后同一 session 仍有效满 60 秒 | 清零 | 保留 |
| 手动重试按钮 | 清零，清除首帧观察 | 清零 |
| 保存设置并重连 | 清零，清除首帧观察 | 保留 |
| 断开／重建 | 清除首帧观察，保留计数 | 保留 |

60 秒规则不检测持续帧率。同一 session 的后续帧不刷新起点，旧 session 或旧代际的定时回调不能重置新会话预算。蓝牙关闭和 tunnel 故障通过 `TransportFailureKind` 穿过异常、状态及 listener 边界，日志文字不选择恢复策略。无线蓝牙关闭保持现有 Rust 分类：要求用户操作后手动重试，不把测试里默认允许重试的合成状态当作生产行为。

### 控制通道进度

`connection_recovery` 还持有宿主观察到的控制连接进展与后续丢失状态。排队时捕获 opaque 快照，定时回调仅在观察到更新的 `RunningControl`／`RunningWireless` 且之后未再次丢失时跳过重建。`session active` 不等同于该恢复事件；此状态与预算独立，保留 JVM Int wrapping 语义，与宿主同寿命。Kotlin 在原位置报告事件：reporter 的状态更新先于菜单／后台处理，直接重连入口先记录丢失再检查已有 pending。Handler／Runnable、owner 与 session 引用、代际门禁以及先清 pending 再检查代际的现有顺序仍留在 Kotlin。

### 后台握手

后台握手的保留标记及转移也归 `connection_recovery`，与宿主同寿命，不等同于 Activity 前后台状态。原导航条件和控制器能力查询的短路仍在 Kotlin；这些入口触发 Rust 的保留、清除或失败消费转移。离开未连接的会话时，已发出 StartSession 的握手可以继续在后台完成。允许连接继续的设置导航保留标记原值。保留分支不增加 owner／shutdown 门禁；取消分支仍由 Kotlin 按原条件执行停止，取消动作本身不清标记。当前代 Failed 先消费标记，再由 Kotlin 在仍是 owner 且未 shutdown 时实际停止，并直接返回；不执行停止也不进入菜单或普通重试。`onStart` 和通过原代际检查的 session-active 清标记，`onStop` 不改标记；其他错误通道不隐式视为 Failed。owner、controller、sink、监听器和 Handler、实际停止／接管继续在 Kotlin；新宿主接管资源时不继承旧宿主的标记或预算。

### 停止重试与失败去重

同一宿主更换控制器后保留下列状态。新宿主从初始值开始。Kotlin 负责当前代际、界面更新和回调顺序，状态值由 `connection_recovery` 解释。

| 状态 | 生效时机 | 重置条件 |
| --- | --- | --- |
| 停止重试 | 拦截后续重试和相关监听回调，仍可处理其他状态 | 重试按钮、设置重连或 USB 回退。会话激活不会解除 |
| 启动失败去重 | 初始代际为 `-1`。进入启动失败分支即记录，早于 `reconnectAfterLoss` 的归属、握手和停止检查。菜单内暂存到退出重报时才记录 | 按代际区分。手动重试、设置重连和 USB 回退均保留记录 |
| USB 配对停止代际 | 在状态上报入口拦截该代全部状态，先于任何副作用。空值区别于任意 Int 代际 | USB 回退清除 |

## USB 接管与回退

Rust 的 `connection_recovery` 决定接管、重枚举和回退动作。Kotlin 用共享的 `usbTakeover` 发布实际传输状态，宿主单独保存重枚举状态。选择传输方式时，已保存的手机地址不为 `null`即视为有无线配置，无需查询热点。每次调度都从当前时刻重新计时。

| 事件 | 重枚举标记 | 回退回调 |
| --- | --- | --- |
| `WaitingForReenumeration` | 设置 | 10 秒后执行 |
| `RunningControl` | 清除 | 取消 |
| `Failed` | 清除 | 2 秒后执行 |
| 其他连接状态 | 不变 | 不变 |
| USB 接入 | 不变 | 先取消，即使随后拒绝接管 |

热接管时，先计算原传输方式并发布接管状态，再取消菜单。取消后重新读取控制器实例。回退时按顺序处理以下条件。

1. 宿主生命周期允许时才枚举设备。只要仍有 Apple USB 设备，就保留接管，本次回调结束后不自动重排。
2. 确认离线后，先清除接管和重枚举标记，再读取已保存的无线偏好并清理恢复状态。两套重试计数和启动失败去重记录保持不变。
3. 菜单打开时只记录待恢复，保留设置草稿。否则应用已保存的偏好。无线关闭时停止连接，有线切回无线时按原条件重建并请求所需权限或资源。


## 菜单中的失败与重连

菜单的失败保留与退出恢复动作由 `connection_recovery` 的纯函数决定，不另建原生菜单状态。Kotlin 唯一持有完整暂存失败与恢复待办标记，并负责菜单可见性、设置校验／保存／回滚、Dialog 导航和 Handler。暂存记录在首个 `requiresUserAction` 失败到达前保存最新失败，之后保留该失败。是否停止重试单独根据新到来的失败是否需要用户操作决定。

退出菜单时先取出并清空暂存。保存并重连会重置启动预算、解除停止状态，保留整栈计数。按表中顺序执行首个匹配的动作。

| 条件 | 恢复动作 |
| --- | --- |
| 关闭菜单且未选择重连，暂存的是启动失败或要求用户操作的失败 | 交回现有失败处理入口 |
| 正在拆除旧连接 | 保留现有拆除等待分支 |
| 保存重连或有恢复待办，且 controller 存在 | 直接重建 |
| 其余情况 | maybeStartCarPlay |

重报仍受同代 startup 去重及原有门禁约束；没有调度成功时不继续尝试直接重建。直接重建不额外消耗预算。菜单打开不取消定时器：菜单内到期转恢复待办，提前关闭保留原期限。校验失败不关闭菜单或清空待办。

## 蓝牙平台策略恢复

蓝牙平台恢复由 `CarBluetoothProfileGuard` 持有 session／revision、SDK 代理和持久化 journal，不与连接重试预算合并。修改媒体策略前，原始策略与连接状态必须成功写盘；恢复未确认时保留 journal，供下次启动继续恢复。`phase=settled` 只表示本次恢复任务返回，仍须结合 `journalPending` 判断是否完成；它不证明手机已重新连接（诊断明确记录 `connectionCompletion=not-awaited`）。最终诊断继续同步持久化，供 Activity 日志关闭后的报告读取。Robolectric 测试必须在清空偏好、关闭日志和重置 sandbox 前，有界等待 guard worker 完成，并推进主线程上的 SDK 回调；仅调用异步 `restore()` 不代表清理完成。
