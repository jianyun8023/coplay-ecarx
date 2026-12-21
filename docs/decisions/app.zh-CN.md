# App 模块决策

[返回决策索引](../DECISIONS.zh-CN.md) · [界面与设置](../agent-guides/UI_AND_SETTINGS.md)

## 一、平台与厂商兼容

### Android 9 的窗口背景必须写成资源引用
- 决策：`windowBackground` 等窗口属性一律引用 `@color/` 资源，不写字面色值；各主题只镜像设计 token，避免 XML 与 Kotlin 绘制漂移。
- 原因：Android 9 及更早用 `getResourceId()` 读取 `windowBackground`，字面色值会让窗口拿不到背景，对话框直接透出后面的屏幕（#640、#617）。
- 适用：`app/src/main/res/values/colors.xml`、`app/src/main/res/values/themes.xml`

### ECARX 锁死 Android 主题，日夜判断改用车辆、外界光或时段
- 决策：车机上报 `ui_night_mode=2` 且被锁定时，设置里不提供“跟随 Android”；已保存或默认的“跟随 Android”按“跟随车机”执行；跟随模式尚未应答时，用最近一次决策或时段表猜测，绝不用 Android 主题；启动前的等待画面也按 CarPlay 的日夜模式着色。
- 原因：目标车机把 Android 主题锁成夜间，跟随它永远得到“夜间”；启动早期跟随源还没数据，若把 Android 主题当猜测会在屏幕上闪一次错误配色，夜间还会刺眼。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/CarPlayNightMode.kt`、`app/src/main/kotlin/run/jianyun/coplay/AppAppearance.kt`、`app/src/main/kotlin/run/jianyun/coplay/WaitingScreenColors.kt`

### 日夜判定跟着 CarPlay 连接走，不跟着投屏界面走
- 决策：`CarPlayNightSync` 在进程内只保留一份日夜判定，投屏界面在前台或 `CarPlayBackgroundSession` 持有连接时都保持监听，变化直接发给当前会话，并作为 App 外观「自动」的依据；投屏界面只订阅结果刷新配色。
- 原因：原先判定归投屏界面所有，界面一暂停就停止监听。车测中出现过 CarPlay 在后台期间车外光线已变暗、回到投屏界面才切到夜间的情况；仪表上的 CarPlay 地图在这段时间会一直保持日间配色。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/CarPlayNightSync.kt`、`app/src/main/kotlin/run/jianyun/coplay/CarPlayBackgroundSession.kt`、`app/src/main/kotlin/run/jianyun/coplay/CarPlayHostActivity.kt`

### 权限按 Android 版本与平台签名授予，不依赖 ADB
- 决策：signature 权限与无障碍白名单在 Android 9 上用车辆平台授权完成；运行时权限按版本分别申请（Android 17 起无线与有线都要 `ACCESS_LOCAL_NETWORK`）；只有 Android 9 才申请写外部存储；报告导出四级回退到可写目录。
- 原因：本机 ADB 不可依赖，平台授权是这些 signature 权限的唯一来源。Android 17 上 iPhone 从 link-local 地址发往 `[fe80::2]:7000` 的 SYN 一直未被应答，直到授予本地网络权限——某个 ROM 上 link-local IPv6 恰好可用，不能据此认定 IPv6 有普遍豁免。Android 10+ 走 MediaStore 导出不需要写权限，只有 Android 9 需要。
- 适用：`app/src/main/AndroidManifest.xml`、`app/src/main/kotlin/run/jianyun/coplay/UsbPermissionSetup.kt`、`app/src/main/kotlin/run/jianyun/coplay/WirelessPermissions.kt`、`app/src/main/kotlin/run/jianyun/coplay/WiredPermissions.kt`、`app/src/main/kotlin/run/jianyun/coplay/DiagnosticExportStore.kt`

### 无障碍服务被系统摘掉后要自己装回去
- 决策：只要有键位或通话设置开启，CoPlay 屏打开、或回到前台几秒后若服务仍未绑定，就用平台权限把允许列表里的自己那一项写回去并重新绑定（保留其它服务）；首次等 4 s，之后每 10 s 一次、最多 6 次，且每步都回读确认。
- 原因：部分系统在 force-stop 时把服务移出允许列表，升级或崩溃也会留下未绑定状态；启动期重试全部失败后，只剩“回到前台”这条路径能补上，否则键位会长期停在“Allowed, starting…”直到重启 App（#606）。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/WheelKeyService.kt`、`app/src/main/kotlin/run/jianyun/coplay/UsbPermissionSetup.kt`

### 系统 USB 权限弹窗只能按它实际暴露的信息识别
- 决策：自动确认只处理“系统 USB 弹窗”：用无障碍看到的窗口名 `android.app.Dialog` 匹配，同时必须能看到一个 USB 设备与 App 名，且只改动“默认使用/始终允许”复选框。
- 原因：Android 7–14 的 `UsbPermissionActivity` 都继承 `AlertActivity`，向无障碍只报 `android.app.Dialog` 而不报 Activity 名，旧实现因此从不匹配、自动确认形同不存在（#409）；截屏授权等系统弹窗报同一个名字，所以要靠“有 USB 设备”做二次确认；文案随版本与语言变化（“Allow CoPlay to access iPhone?”、中文“要允许CoPlay访问iPhone吗？”），只能用 ASCII 词边界匹配 App 名，避免误中类似 “FakeCoPlay” 的包名。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/UsbAutoConfirmService.kt`

### 仪表盘是公开的第二块 Android 显示器，必须单独解码投递
- 决策：用 `Presentation` 把 CarPlay 仪表流（type 111）投到 #1 “HDMI 屏幕”（1920×720），按面板原生 8:3 填满，并把该窗口设为不可聚焦。
- 原因：该 display 的 flags 为 `0xb`，带 `FLAG_PRESENTATION` 但不带 `FLAG_PRIVATE`——私有 display 只显示所有者窗口，这正是从外部干预镜像始终失败的原因；公开 presentation display 接受任何能持有窗口的进程，而本 App 用平台签名。系统镜像把 1920×944 的中心屏塞进 720，相当于 24% 的纵向压缩，画面因此不对。窗口一旦可聚焦，它会抢走系统唯一的焦点窗口，Android 9 随后把车机状态栏画到 CarPlay 上（车机测试 2026-11-07）。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/EcarxClusterPresentation.kt`、`app/src/main/kotlin/run/jianyun/coplay/EcarxClusterSession.kt`

### Geely/Lynk 的方向盘键不产生 Android KeyEvent，只能订阅厂商输入服务
- 决策：通过 `com.geely.inputservice.InputService.registerListener` 订阅厂商 keycode 再转给 CarPlay 会话；开启车机蓝牙音频时只订阅麦克风键，媒体键不再转发。
- 原因：车机把方向盘键映射成厂商 keycode，只走自己的 input 栈，不产生标准 KeyEvent，MediaSession 与无障碍服务都看不到；该服务 exported 且 `registerListener` 没有权限检查（车机自己的 `KeyInputController` 也是这样订阅的）。车机蓝牙音频模式下 AVRCP 已在控制 iPhone 音乐，再用 iAP2 转发 play/pause 与跳过会双触发，所以这时只保留麦克风键给 Siri。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/GeelyWheelKeys.kt`、`app/src/main/kotlin/run/jianyun/coplay/GeelyWheelKeyCodes.kt`

### 每台车机的键码都不同，键位一律不设默认值
- 决策：所有键位角色初始未分配，由驾驶员在设置里“学”一个（学的是按下时的 keycode + 扫描码），10 s 未按键即超时；若该键已被另一个启用中的角色占用则拒绝分配。
- 原因：各车机方向盘发出的码不同，写死默认值等于把某一台车的行为强加给所有车机。共享同一个键时角色查找会把它给更早的角色，所以 Siri 键与媒体键必须显式判定冲突，否则学到的 Siri 键永远不会触发。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/WheelKeyService.kt`

### ECARX 的按键拦截只报裸 keycode，学到的 Siri 键只能按码匹配
- 决策：ECARX 通道上的 Siri 键匹配只比较 keyCode，不要求扫描码与输入设备一致。
- 原因：ECARX 的按键拦截上报的 keycode 既没有扫描码也没有输入设备，据此构造的 `WheelKey` 永远不等于设置里存下的那个；按 code 匹配是这条通道学到的自定义 Siri 键唯一能再次命中的方式。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/WheelKeyService.kt`

### ECARX 753 的 01 与 05 要读配置字，不能只看 build 标识
- 决策：机型/配置判定读取 ECARX 配置字 1。
- 原因：01 和 05 可以有完全相同的 Android build 标识，只看 build 标识区分不开。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/EcarxVehicleModel.kt`

## 二、启动与连接时序

### 开启自启动时显式启用自己的开机接收器
- 决策：设置页、备份导入和正常打开应用统一通过 `AirPlayPersistence.saveAutoStartOnBoot` 同步设置。开启时把自己的 `BootReceiver` 设为 `COMPONENT_ENABLED_STATE_ENABLED`，使用 `DONT_KILL_APP` 并回读确认后再保存普通设置和 Direct Boot 镜像；设置页结合组件状态显示开关，失败不报成功。诊断报告记录组件状态，区分 Manifest 默认值与显式启用。
- 原因：用户实测恢复出厂后，在应用管家开启 CoPlay 自启动即可恢复。应用管家该操作调用 `setComponentEnabledSetting(..., ENABLED, DONT_KILL_APP)`；此前 CoPlay 只写偏好，无法恢复被禁用的接收器，也不会将默认状态改成显式启用。尚无群友操作前的组件状态，不能断言恢复出厂必然禁用它。
- 边界：关闭自启动只关闭自动开屏，保留接收器承担原厂导航及音频恢复。修复只修改当前安装包自己的接收器，不依赖 ADB；车机厂商对开机广播的额外限制仍需实机验证。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/BootReceiverSettings.kt`、`AirPlayPersistence.kt`、`CoPlayActivity.kt`、`SettingsSections.kt`、`backup/SettingsBackupCodec.kt`。

### 从首页连接时首帧后才显示投屏窗口
- 决策：首页启动宿主时传入等待首帧标记。宿主使用透明主题并关闭启动预览；等待期间只把整个窗口设为透明、透传输入，保留视频视图和 Surface 的创建与解码。当前会话的主屏首帧回调通过原有代次、会话与 owner 检查后显示窗口；已渲染的会话重新打开时无需再等一次只报一次的回调。
- 原因：直接隐藏视图或延迟创建宿主会阻止视频输出准备，无法得到用于显示窗口的首帧。首页显示连接进度并调用宿主的重试动作，恢复策略仍由既有 owner 决定。透明宿主可能让底层首页保持 started，首页在窗口显现后主动停止轮询和实时卡片订阅。
- 适用：`CarPlayHostActivity.kt`、`CarPlayScreen.kt`、`SessionController.kt`、`CoPlayActivity.kt`、`HomePageRenderer.kt`、`themes.xml`。
- 关联：[界面与设置指南](../agent-guides/UI_AND_SETTINGS.md)、[用户连接流程](../USER-GUIDE.zh-CN.md#连接)。Android 9 车机的透明合成与首帧观感仍需实机验收。

### 冷启动满足条件时直接进 CarPlay，不经 Home
- 决策：`BOOT_COMPLETED` 时只在“已完整配置的无线自动连接”条件下直接打开 CarPlay 屏；任何需要询问驾驶员的情况回退到 Home。
- 原因：冷启动走 Home、它的热点检查与投影请求，CarPlay 屏创建前就要花掉 5.5 s（v129 车测 2026-11-07）。快路径只取无需询问的部分，其余保持原样。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/BootCarPlayLaunch.kt`

### 在 LOCKED_BOOT_COMPLETED 就预热进程，自动启动开关另存一份镜像
- 决策：直启接收器在 `LOCKED_BOOT_COMPLETED` 提前创建进程；自动启动开关额外保存一份 device-protected 镜像供该广播读取，其余设置仍留在凭据加密存储里，等正常开机广播后读。
- 原因：该广播早于凭据加密存储可读，正常 `SharedPreferences` 在那里读不到；提前创建进程让后面的 `BOOT_COMPLETED` 不必再付 fork、类加载与 provider 安装的代价。无锁屏密码时用户解锁约比 `BOOT_COMPLETED` 早 10 s，那时设置已可读，可以直接开屏。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/BootReceiver.kt`、`app/src/main/kotlin/run/jianyun/coplay/BootStartupPreferences.kt`

### 开机就抢跑热点，把 SoftAP 启动时间移出首帧路径
- 决策：开机后立刻并行启动车机热点；投影控制器等这次启动结束（`HotspotHeadStart`）后只做 AP 确认；Home 自己再启动前先 `whenIdle`。
- 原因：Android 9 冷启动拉起 SoftAP 约 2.4 s，提前做等于从“第一张画面”的路径上拿掉这段时间。热点控制同一时间只允许一次启动，第二个调用者会拿到 BUSY，所以不能重复排队。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/StartupHotspot.kt`

### 广播里的异步收尾必须用 goAsync 撑住，并给自己设上限
- 决策：需要异步收尾的 manifest receiver 统一用 `BroadcastHold`（`goAsync()`）保活，启动恢复链最长 9 s。
- 原因：`onReceive` 返回后若没有组件存活，进程会被回收，投到主 looper 的后续工作可能永远不执行；超时保证整条链不超出平台的广播预算。恢复链自身预算是 2 s 服务启动 + 最多 5×1 s 进程检查，留余量后取 9 s。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/BroadcastHold.kt`、`app/src/main/kotlin/run/jianyun/coplay/BootReceiver.kt`

### 用户解锁后不能马上盖住 ECARX launcher 的首页
- 决策：开机直启 CarPlay 前先等 ECARX launcher 的首批服务广播 `com.ecarx.intent.action.EAS_LAUNCH_BAT_0ST`，最多等 5 s（覆盖实测的 1.7 s）；该接收器在 Android 13+ 需声明 exported 才能收到。
- 原因：ECARX launcher 在首页首次 resume 后才成批启动系统服务；CarPlay 屏在解锁时就盖住首页会让这些批次永不启动，其中 `ecarx.xsf.inputservice` 正是方向盘语音键广播的发送方，Siri 随之失效（车测 2026-11-07：launcher 在 LOCKED_BOOT_COMPLETED 后 1.3 s 创建却从未 resume）。走 Home 的路径本来就要等回到首页，因此只有直启路径需要这道等待。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/EcarxLauncherStartup.kt`、`app/src/main/kotlin/run/jianyun/coplay/BootCarPlayLaunch.kt`

### 更新后由 App 自己把代码编译为 `speed`
- 决策：Android 9 上，`MY_PACKAGE_REPLACED` 和首页首次 resume 后 2 s 都会在后台线程调用 `IPackageManager.performDexOptMode(包名, false, "speed", false, true, null)`。每个 `lastUpdateTime` 成功一次后不再调用，失败最多重试 3 次。存在 CarPlay 投屏页面或会话时推迟，不计入重试次数，等下一次打开首页再试，避免 dex2oat 和开机连接争 CPU。其他 Android 版本不调用。
- 原因：安装时 PMS 只按 `speed-profile` 编译，APK 自带的基线配置只覆盖库代码，CoPlay 自己的代码仍靠解释执行和 JIT。后台 dexopt 任务要求车机空闲加充电，车上很少满足。OP3car／API 28 台架上，同一版本从 `speed-profile` 改为 `speed` 后，冷启动首帧从 0.89–1.36 s 降到 0.68–0.73 s。台架编译耗时 4.4 s，dex2oat 以后台优先级运行。Android 9 的这个接口不检查调用方权限，平台签名包也不受隐藏 API 限制。`force=false` 时，已是 `speed` 的包由 PMS 直接跳过。之后的后台 dexopt 使用 `speed-profile`，这个过滤级别不比 `speed` 高，所以不会把编译结果降级。代价是安装后占用的存储变大。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/AppCompilation.kt`、`app/src/main/kotlin/run/jianyun/coplay/CoPlayActivity.kt`、`app/src/main/AndroidManifest.xml`
- 关联：[平台笔记](../ECARX_753_PLATFORM_NOTES.zh-CN.md#3-使用的厂商接口与系统面)

### 首屏路径不跑与首屏无关的初始化
- 决策：移除 `androidx.startup` 的 `InitializationProvider`（WorkManager、EmojiCompat、ProcessLifecycle、ProfileInstaller 初始化器）。后台更新检查改用 `JobScheduler`，首页和开机直连两条路径都在后台线程排程。`CrashRecordInstaller` 只安装崩溃处理器，权限快照日志改到后台线程。首页状态轮询不再因移动网络就绪变化而整页重建。
- 原因：v10 台架冷启动时，这些初始化器约占 `bindApplication` 的 80 ms，权限快照约占 40–150 ms。移动网络就绪文案已在 2026-11-24 的界面重写中删除，但轮询仍在首次轮询时把首页重建一遍。Android 9 首个带新 Surface 的遍历不绘制，这次重建正好排在首个可见帧之前。WorkManager 只服务一个更新检查，还连带 Room 和 SQLite。
- 边界：`JobScheduler` 的周期任务不支持首次延迟，首次周期检查在排程后 18–24 小时之间运行；打开应用 2 分钟后的检查保持不变。迁移时取消旧 WorkManager 留在 `JobScheduler` 中的 `SystemJobService` 任务，并删除 `androidx.work.workdb`。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/update/BackgroundUpdateJobs.kt`、`app/src/main/kotlin/run/jianyun/coplay/AboutUpdateController.kt`、`app/src/main/kotlin/run/jianyun/coplay/BootCarPlayLaunch.kt`、`app/src/main/kotlin/run/jianyun/coplay/CrashRecord.kt`、`app/src/main/kotlin/run/jianyun/coplay/CoPlayActivity.kt`、`app/src/main/AndroidManifest.xml`

## 三、键位与输入时序

### 方向盘键必须在无障碍的按键过滤阶段抢，晚了就没有了
- 决策：用 `AccessibilityService.onKeyEvent`（`canRequestFilterKeyEvents`）拦截音量键 291/292、自定义键 305、媒体键 289，其余键原样放行；无障碍配置只申请按键，不申请窗口内容与无障碍事件。
- 原因：车机 window manager 在任何 App 之前拿到这些键并自行处理；无障碍服务的按键过滤发生在 input filter 阶段，比窗口更早，因此能保留事件。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/WheelKeyService.kt`、`app/src/main/res/xml/wheel_key_service.xml`、`app/src/main/AndroidManifest.xml`

### 同一次按下会变成很多个事件，必须按时间窗口归并
- 决策：间隔小于 `REPEAT_GAP_MILLIS` 的按下并入上一次（按住不放只算一次、只开一次 Siri）；部分语音键一次按下会先后送出短码与长码（约 0.5 s 间隔），1.5 s 窗口内只发送第一个。
- 原因：有些车机把按住不放的键每隔约 100 ms 当成一次新按下；而两个码各开一次 Siri 时，第二个请求会把第一个刚开的 Siri 会话关掉。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/WheelKeyService.kt`

### 导航音量只在能定位“独立音量流”时才接管
- 决策：把音量键改为调导航音量前逐项校验：设置已开、服务已绑、无通话、有 CarPlay 会话、导航正在出声、Siri 或通话未占用，并且能拿到一个 1–20 且不是 `STREAM_MUSIC` 的 legacy stream；写入后回读确认，失败或抛出异常就把这一次按下让给车机。
- 原因：usage 路由与已被拒绝的 legacy 路由都无法确定一个安全的音量流；写失败或不被支持时，把首次按下留在车机一侧才不会让驾驶员失去音量控制。`getStreamMinVolume` 只在 API 28 起可用，更早版本按 0 处理。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/WheelKeyService.kt`、`app/src/main/kotlin/run/jianyun/coplay/NavigationWheelKeyPolicy.kt`

## 四、取值与默认

### 首页车辆卡显示车速

目标车机无法可靠提供实时挡位，首页车速项只显示车速。该项沿用 `speed_gear` 设置键，旧设置和备份中的车速项保留原有位置。

### 封面统一成方形并设小上限
- 决策：发给车机的封面一律塞进 ≤384 px 的透明正方形（源图 >8192 px 直接拒绝），缓存最多 4 张。
- 原因：车机仪表与媒体卡按方形区域绘制并拉伸，16:9 的视频缩略图会被压扁；先方形化再发，画面才不被拉伸。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/CarPlayMediaSession.kt`

### 诊断日志：有界、异步、降噪
- 决策：会话日志单文件上限 512 KiB、待写队列 4096 条、关闭最多等 250 ms，过载时丢最旧条目；同一 AirPlay 会话内相同的 SETUP/UDP buffer/解码器/焦点行只写一次并计数，测量值变化才再写；诊断报告只保留最新 8 份，且绝不删掉正在返回的那份。
- 原因：按键时写存储会拖慢车机自己的按键处理，磁盘失败也不能中断后续写入；但每个导航提示都会新开一条音频流、重复约 12 行，占 v129 会话日志的 28%（85 分钟 190 个提示），必须去重。焦点 gain 紧随 loss 时必须写，因为它记录了音乐被压低多久。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/SessionLogFile.kt`、`app/src/main/kotlin/run/jianyun/coplay/BoundedDiagnosticWriter.kt`、`app/src/main/kotlin/run/jianyun/coplay/SessionLogRepeatLimiter.kt`、`app/src/main/kotlin/run/jianyun/coplay/DiagnosticExportStore.kt`

### 设置与控件几何全用 dp/sp，交互目标不小于 64 dp
- 决策：设置页信息架构按可用窗口尺寸（dp）而非像素决定：≥840 dp 且 ≥400 dp 高才用侧栏，两列概览要 ≥1000 dp，所有阈值再乘字号缩放；侧栏间距先压缩、到下限后改为自身滚动；内容宽度设上限以免在 1920 px 以上屏幕摊得过散。面向驾驶员的目标不小于 64 dp，开关用 60×34 dp 药丸 + 28 dp 滑块。
- 原因：840 dp 对应 240 dpi 下的 1280 像素（853 dp）刚好容下侧栏；短超宽屏（1920×720@240 dpi，仅 480 dp 高）靠侧栏独立滚动仍然可用；字号放大后需要按比例更多宽度，否则侧栏与内容互相挤压。64 dp 与 60×34 dp 来自设计套件，保证手臂距离外可读、D-pad 焦点看得见。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/SettingsLayoutPolicy.kt`、`app/src/main/kotlin/run/jianyun/coplay/ui/tokens/CoPlayTokens.kt`、`app/src/main/kotlin/run/jianyun/coplay/settings/SettingsWidgets.kt`、`app/src/main/kotlin/run/jianyun/coplay/ui/settings/SettingsShell.kt`

### 新增的自动行为默认关闭，只在验证过的机型上默认开
- 决策：USB 插入接管无线会话默认关闭；ECARX 上“导航提示跟随 iPhone”的默认开启，其它机型仍由原有音频设置决定。
- 原因：USB 连接不该打断已建立的无线会话、也不该弹 VPN 同意，除非驾驶员明确选择；ECARX 上默认开是因为车测（2026-11-07）确认每条导航提示落在 iPhone 自己“压低音乐”的位置、按车机导航音量播放，不需要再叠加 CoPlay 的音频设置。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/AirPlayPersistence.kt`、`app/src/main/kotlin/run/jianyun/coplay/UsbTakeoverPolicy.kt`

### 更新源不可信，元数据与 APK 都要自限
- 决策：发布清单里的下载 URL 一律由 tag 本地构造，不采信文件内容；按设备 ABI 只下匹配的那个包；备注裁剪长度；APK 缓存文件名不接受路径；响应体设上限（APK 64 MB、文本 4 MB）。
- 原因：加速镜像可以改它转发的内容，真正兜底的是安装前校验 APK 携带本 App 的签名——签名不符时给出明确提示，而不是把文件交给安装器再报错；`api.github.com` 通常不被加速镜像代理，所以清单从 `github.com` 下载。备注过长会撑爆“关于”页面，而文件名最终会落进缓存目录。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/update/UpdateCatalog.kt`、`app/src/main/kotlin/run/jianyun/coplay/update/UpdateClient.kt`、`app/src/main/kotlin/run/jianyun/coplay/update/UpdateApkIdentity.kt`、`app/src/main/kotlin/run/jianyun/coplay/update/UpdateMirror.kt`

### 车道素材按事件轮换，下载后单独确认清理

短暂丢失和恢复常发生在两次定时截图之间。诊断采集按实际任务号、帧时间和识别结果关联主屏样本，保留异常前后及低频参考画面。采集必须主动开启，断开时结束。后台线程负责 PNG 编码和私有存储，按完整事件计入总字节预算，避免升级、进程重启和临时写入突破上限。

只按仪表识别结果采集会漏掉最需要排查的路口图。开启采集时，复用同一帧的识别结果，并对未命中的画面独立检查图像特征与卡片变化。按转向合并连续样本，避免等红灯时反复保存。详见[车道识别素材](../features/diagnostics.md#74-车道识别素材)。

导出先停止采集并排空待写任务。扫码服务为本次选中的事件建立独立入口，流式发送 ZIP，避开额外的整包存储和内存开销。车机传输完成后，手机端仍可能取消保存。只有用户在手机确认后才能清除这份清单中的事件。

### 设置备份页是暴露在车机网络上的服务
- 决策：6 位数字短码 + 固定端口 8888，仅允许 5 次错误；每个连接单独线程读取但请求仍逐个应答，连接数上限 16，accept 循环每 250 ms 醒来，关闭时要等 loop 退出；typed 地址上先收到 TLS hello 就立刻断开。
- 原因：短码可枚举，所以限制尝试次数（百万码空间里约 20 万次开页才可能被猜中一次），用尽后连正确码也不再接受，直到在车机上重新打开页面；同一网络里任何人都能访问，不能无限等待。端口 8888 短、同键位、浏览器不会拒绝，而未授权 App 用不了 80。浏览器会预开空闲连接，顺序读取会被这种连接卡到超时；某些 JVM 上关闭别人正在 accept 的 socket 会一直等那次 accept（测试在 macOS 上卡满整个空闲超时）；先到的 TLS hello 必须立刻断开，浏览器才会马上回退到 HTTP 而不是等读超时。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/backup/SettingsBackupServer.kt`

## 五、规避方案与失败模式

### Home 界面不再用 XML + MaterialCardView
- 决策：Home 全部改为 Kotlin 组合（只用 `LinearLayout`/`FrameLayout` 加 `HomeKit` 原语），视图 id 仍集中在 `res/values/ids.xml`。
- 原因：API 28 的 ConstraintLayout 求解器在嵌套卡片上会无限递归，把单元测试逼到 SDK 33（commit 72e6f624）；改为纯 Kotlin 组合后求解器不再参与，测试可以留在目标 SDK。id 保留是因为既有 viewer、测试与无障碍工具仍按同一批 id 找节点。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/ui/home/HomeKit.kt`、`app/src/main/kotlin/run/jianyun/coplay/ui/home/MediaCard.kt`、`app/src/main/kotlin/run/jianyun/coplay/ui/home/NavigationCard.kt`、`app/src/main/kotlin/run/jianyun/coplay/ui/home/VehicleCard.kt`、`app/src/main/res/values/ids.xml`

### 界面只用平台控件，不依赖 Material Components、AppCompat 与 ConstraintLayout
- 决策：`ActionButton` 继承平台 `Button`，自带图标的绘制、着色、尺寸与间距；开关用平台 `Switch`，取图用 `Context.getDrawable`。`Theme.CoPlay.Home.*` 改继承平台 `Theme.Material`，把原 Material3 主题实际生效的文字颜色、强调色和背景色写成本地颜色资源。画面调节面板改用 `FrameLayout`／`LinearLayout`，按钮与卡片的圆角、描边、波纹在代码和 shape 资源里画。
- 原因：这三个库只服务于少量控件，却带进约 30 个运行时模块和 800 多个样式资源。v11 压缩打包后的 APK 中，`resources.arsc` 从 0.73 MB 降到 0.25 MB，dex 压缩后从 1.22 MB 降到 1.04 MB，整包从 4.24 MB 降到 3.30 MB。CoPlay 的控件外观本来就由 `CoPlayPalette` 在代码里设置，主题只提供后备文字颜色。原 Robolectric 截图 166 张中，只有方向盘按键页的一个开关水平偏移 3 px。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/ui/components/CoPlayActionViews.kt`、`app/src/main/kotlin/run/jianyun/coplay/CarPlayPicturePanel.kt`、`app/src/main/res/layout/overlay_picture_panel.xml`、`app/src/main/res/layout/overlay_picture_slider_row.xml`、`app/src/main/res/values/themes.xml`、`app/src/main/res/values/styles_home.xml`、`app/src/main/res/color/home_*.xml`

### 解码器按硬件能力选输出路径
- 决策：检测到 `c2.ffmpeg.*` 系列解码器时不用 TextureView，改用 SurfaceView；只有存在硬件 HEVC 解码器时才向 iPhone 请求 HEVC。
- 原因：Emteria 的 Android 17（Raspberry Pi 5）用 `c2.ffmpeg.h264.decoder`，它自报硬件加速，但 App 侧纹理渲染在第一帧后立刻以 “Invalid GrBackendTexture” 中止，而同一路画面交给 SurfaceView 由系统合成就正常——按名字前缀匹配整个 FFmpeg 家族，因为它们的输出方式相同。没有硬件 HEVC 时 Android 会选软件解码器，低端车机一边放音乐一边软解跟不上（#727）。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/CarPlayVideoSurface.kt`、`app/src/main/kotlin/run/jianyun/coplay/HevcSupport.kt`

### 车标图标必须压到打包图标那个尺寸
- 决策：发给 iPhone 的车标图标统一重采样到 ≤192×192 的方形 PNG，非方形的图片按失败处理、不发送。
- 原因：自定义图标曾被保存成 1024 px 的 PNG（照片可达数 MB），替换之后 iPhone 直接不再连接（#567）；它是在连接时随 `/info` 回复发给 iPhone 的，按打包图标的尺寸发送即可。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/AirPlayIconSizing.kt`、`app/src/main/kotlin/run/jianyun/coplay/ImageCropActivity.kt`

### 布局按“驾驶员保留的系统栏”算，不按可见 insets
- 决策：Host 始终为驾驶员保留的系统栏留出空间，即使别的窗口（如车机倒车影像）暂时把这些栏藏起来；键盘是例外，必须让编辑器可见。
- 原因：用可见 insets 会让每次前台切换都变成一次不同的视频适配和不同的触摸映射；倒车影像短暂隐藏状态栏会让窗口变大，按那个尺寸新建的会话在状态栏回来后一直缩小显示（#643）。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/CarPlayHostInsets.kt`、`app/src/main/kotlin/run/jianyun/coplay/CarPlayBackgroundSession.kt`

### 厂商 launcher 卡片里启动自家屏幕会抛异常：重试一次并保住崩溃现场
- 决策：从 launcher 卡片内打开 CoPlay 自己的屏幕时，若 `startActivity` 抛 `IllegalArgumentException`（“There is no running activity in rootTask”），改用 application context 在独立任务里重试一次；第二次仍失败只记录、不关闭 CoPlay。同时自己记录未捕获异常（特意保留最靠前的自家帧）供下一份诊断报告读取。
- 原因：CarPlay 屏的 taskAffinity 是 `.carplay`（0.2.12 起），在厂商 launcher 卡片的 root task 里被系统拒绝，未捕获异常导致每次从卡片打开都崩（#463）。Android 11+ 只记 `reason=java_crash`，原因会丢；而崩溃发生在 framework 调用里时前几帧全是 Android 自己的，所以必须特意保留最初几帧自家代码。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/OwnScreenStart.kt`、`app/src/main/kotlin/run/jianyun/coplay/CrashRecord.kt`

### 车机缺组件时每一层都要有回退
- 决策：报告导出按 MediaStore Downloads → 公共 `Downloads/CoPlay` 直写 → App 外部目录 → 内部存储四级回退；车标选图优先文件位置，只有“老车机仅提供 content picker”或“系统没有文档选择器”时才先走 content picker；更新 APK 在系统安装器不可用时另存一份文件管理器可访问的副本。
- 原因：部分车机固件没有可用的 MediaStore Downloads provider，也有很多车机没有系统文档选择器，还有车机无法使用系统安装器；导出失败不能连带丢掉已有报告，也不该依赖 OEM 的文档选择器 Activity。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/DiagnosticExportStore.kt`、`app/src/main/kotlin/run/jianyun/coplay/CarButtonImagePicker.kt`、`app/src/main/kotlin/run/jianyun/coplay/update/UpdateApkExport.kt`

## 六、车机 UI 与产品约束

### 首页布局不随主题更换
- 决策：深浅主题按同一套宽屏首页排版响应系统栏让出的实际视口；保留各自的材质和素材。几何规范见[首页布局](../../DESIGN.md#layout)。不改设置页或投屏窗口的系统栏策略。
- 原因：暗色固定参考画布按宽度封顶，隐藏底部 Dock 时空出来的高度都堆在底边。共用排版既能利用这部分空间，也能避免切换主题时卡片换位置。

### Android 9 没有真正的背景模糊，玻璃效果只能分层画
- 决策：车机上的“玻璃”条用分层半透明几何模拟（竖向暗化、斜向光泽、渐隐边框、软阴影），几何与着色器只在内容、外观或尺寸变化时重建，绝不在 `onDraw` 里重建；尺寸全部按面板宽度取比例。
- 原因：Android 9 找不到任何能让窗口模糊背后内容的手段（`RenderEffect` 是 API 31），而每帧取视频纹理做位图又会拖死解码器；仪表与地图解码器共用同一块 GPU，所以每帧也不能分配新对象。仪表是第二块显示器，它的 density 并不描述 1920×720 面板的实际几何，因此以面板像素与宽度比例为准。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/ClusterGuidanceStripView.kt`

### 仪表区的文字与位置受车机自身 UI 限制
- 决策：方向盘提示在中心屏显示完整内容，到仪表只显示状态；仪表导航条放在底部状态栏上方、右侧菜单左侧，每秒自重绘。坐标依据见[仪表导航说明](../features/cluster-navigation.md#34-仪表地图与三指飞屏)。
- 原因：仪表字体受限，读不下完整提示。系统把车机自己的状态栏与右侧菜单合成在投影之上：压住 `H` 会盖掉续航、安全带、冷却液读数，越过 `x=1730` 会落到菜单下面。到达时间在倒计时，而路由更新会长时间静默，所以不能等手机再发；1 s 既对齐 DIM 的发布节奏，也等于 widget 自己的重绘上限。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/WheelKeyService.kt`、`app/src/main/kotlin/run/jianyun/coplay/EcarxClusterSession.kt`、`app/src/main/kotlin/run/jianyun/coplay/ClusterGuidanceStripView.kt`

### 仪表安全区默认使用高德模式

在 OP3-Car 的 1920×720 仪表上，同一段 798 路线保持安全区中心 (960, 447) 和高度 346 px，宽 932 px 时高德引导车标约在 x=1146，宽 556 px 时约在 x=960。因此默认采用高德模式的居中窄框。这个效果只在高德的一组配置上验证过，保留标准模式供用户切回宽框。

旧版选择标准模式会清除覆盖值，升级时无法区分这种情况和从未设置，两者都使用高德模式。已保存的矩形继续生效。新版选择标准模式会保存宽框，连接时保留原标定的 347 px 高度，避免自定义区域的偶数对齐改变下边界。所有地图共用同一项仪表安全区设置，在下次连接时声明给手机，切换地图应用不触发重连。见[仪表安全区](../features/cluster-navigation.md#35-仪表安全区)和 `ClusterRectEditor.kt`。

### 车机的缩放识别器不适合小卡片，改为自算
- 决策：仪表地图卡片自己实现捏合：用 touch slop 与两指距离判断，保持中心与宽高比，分母设下限；先等第一个 MOVE 才生效；每次采样都重设基准。
- 原因：车机 `ScaleGestureDetector` 的最小跨度是 32 mm，对小卡片太大。初始按下坐标仍在抖动，仅放下第二根手指不该改变尺寸；分母下限防止两指几乎贴合时微小移动就缩放整张卡片；每次采样重设基准，反向时立刻响应、不留死区。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/CenterMapOverlay.kt`

### launcher 集成按车机 launcher 的实际能力分层
- 决策：同时提供三种承载：标准导航 widget（`RemoteViews`）、App 自绘的桌面气泡、以及供 launcher 内嵌实时地图的 `MapEmbedService`（Android 9/10 的 launcher 可直接发 Surface，新版本回传 `SurfaceControlViewHost.SurfacePackage`）；DCY11 另给 610×415 与 610×830 dp 两种尺寸，并保留原全高 provider 组件名。
- 原因：车机首页只接受它自己列出的 widget，所以标准 widget 只能由支持 widget 的 launcher 承载；某些车机 launcher 只放自己的卡片、永远不会列出已安装 App（#650），图标气泡只能由 App 自己画在 launcher 之上，且绝不能盖住 CoPlay 自己的屏幕。widget 放不了视频，实时地图只能靠内嵌服务，每个内嵌视图各有一路解码器。DCY11 在 resize 时沿用原 provider 与 ID，且成对的 provider 组件名只差最后三个字符，因此必须保留原全高组件名，已有摆放位置才能获得缩放手柄。
- 适用：`app/src/main/kotlin/run/jianyun/coplay/NavigationWidget.kt`、`app/src/main/kotlin/run/jianyun/coplay/LauncherBubble.kt`、`app/src/main/kotlin/run/jianyun/coplay/MapEmbedService.kt`、`app/src/main/res/xml/navigation_widget_large_info.xml`、`app/src/main/res/values-sw1080dp/widget_large.xml`
- 关联：[桌面集成](../LAUNCHER_INTEGRATION.md)

## 宿主销毁与后台会话交接

- 决策：Host 销毁时取消重连任务、关闭自身三个 executor；仍存活的会话改由不捕获 Activity 的后台回调管理，保留新 Host 接管和通知断开的能力。后台会话结束或失败后关闭资源；重建过程中无可接管快照的空 owner 槽随 Host 销毁释放。
- 交接：会话结束通知在主线程选择当前回调并直接交付；同一 controller 已有另一活跃会话时忽略旧通知。新回调尚未收到的状态快照先于结束通知交付，缓存的连接状态不算断线后的新进展。无 Host 接管时沿用后台断开，正在停止的快照不再接管。
- 原因：只关闭线程池无法打断单例、监听器及日志闭包到旧 Activity 的引用链。重启或终止失败必须同时移除旧 Runnable 并重置调度标记，旧任务不得清空新一代任务的标记。提前选中旧监听器会使唯一的结束通知被代际检查丢弃，随后首页仍可能显示已连接。
- 适用：`CarPlayHostActivity.kt`、`CarPlayBackgroundSession.kt`、`CarPlayController.kt`。
- 关联：[会话与传输](../agent-guides/SESSION_AND_TRANSPORT.md)。
