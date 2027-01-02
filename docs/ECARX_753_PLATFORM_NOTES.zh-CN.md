# 领克 01 / ECARX 753 平台笔记

适配过程中确认的平台事实、厂商接口、固件行为和验证状态，集中在这一份，长期维护。
各功能的使用方法见[功能与使用说明](FEATURES.zh-CN.md)；决策过程见各带日期的文档，这里只保留结论和出处。

**维护规则**

1. 只记录有出处的事实：实车日志、车机 dump 反编译、固件源码、AOSP 源码或可复跑的台架记录。推测、单测通过、编译通过都不算证据。
2. 每条事实写明来源类型和日期；状态变化时改状态、不删历史，必要时加一行“2026-xx-xx 更新”。
3. 新发现的接口、属性 ID、广播、包名先登记到第 3 节，再在代码里使用。
4. 第 7 节的验证矩阵是对外承诺的边界：没有“实车”一栏的功能，文档和设置文案不得写成已验证。
5. 本仓库不收车机 dump、反编译源码、完整日志和签名资产；第 8 节只记录本地工作区路径和校验和。

---

## 1. 目标环境

| 项 | 值 | 来源 |
| --- | --- | --- |
| 车型 | 2021 款领克 01，车辆配置字 1 为 128（CX11）；这台车使用 dcy11 固件 | 实车记录；2026-11-23 与领克 05 对照，见下文 |
| 车机 | 亿咖通（ECARX）753，高通 820A | 实车记录 |
| 系统 | Android 9（API 28） | 实车 dumpsys |
| 固件标记 | `WifiServiceImpl.checkAndStartWifi` 跳过 `"dcy11"`，其他车机行为以此为界 | 固件反编译 |
| AdaptAPI 运行库 | 1.1.18.9（framework dump 2026-10-31）；旧应用附带的 1.1.17 声明不能代替 | framework dump |
| GKUI | 3.3.9；HY 跨车型封装和 EAS 4.6.20 不是本车接口 | framework dump |
| 原厂导航 | `ecarx.naviservice`（导航 2.0.20133112.4135） | APK 反编译 |
| 原厂 HiCar | `com.ecarx.hmi` | 代码 `EcarxHicarControl` |
| 第三方桌面 / 媒体代理 | HYWebview `com.hyphp.hywebview` 3.6.1（versionCode 28）；嘟嘟 `com.dudu.autoui` | 实车安装列表 |
| 仪表布局 | V3 1920×720，左侧 ADAS 面板限制居中矩形宽度；安全区 top 273 / bottom 100 / left 494 / right 494 | 实车标定 |
| 仪表组件坐标 | 布局参考包 V3.1 位于工作区 `reference/instrument_cluster_essentials_v3.zip`。底部状态栏 `H` 的名义包络是 `[0,620,1920,100]`，含续航/燃油、安全带与驾驶模式、冷却液温度。中段上沿约 `y=620`，两端向下弯到异形屏轮廓，以包内 JSON 曲线和遮罩为参考。右侧菜单 `G` 为 `[1730,247,92,331]`，导航提示卡 `C` 为 `[735,164,445,109]`，左下车道辅助 `F` 为 `[169,443,325,137]`。原车 UI 由系统合成在投屏之上 | 照片重建，约 10–15 px 不确定度。底栏曲线由 2026-11-09 全屏、小窗与 2026-11-30 实拍复核 |
| 中控分辨率 | 1920×1080 横屏，含车机底部 Dock | 实车截图 |
| 应用安装位置 | `/data/app/run.jianyun.coplay-*/base.apk`，平台签名，flags 无 `SYSTEM`／`PERSISTENT`；历史 UID 10125，2026-11-02 截图 UID 10105 | 实车 dumpsys、截图 |
| 发布 ABI | 默认仅构建与发布 `arm64-v8a`（自 `26c23acb` / v153 起）；`armeabi-v7a`、`x86_64` 为按需显式构建（`-PcoplayAbis=...`） | 构建配置 |

其他 Android 版本（10、11、13、15）只用于台架调试，不作为兼容承诺。小米 8（Android 15 / LineageOS）和 BOOX NoteX2（Android 11）出现在证据里时，都是台架。

台架一加 3T（OP3-Car，1920×1080）和实车中控都按横屏固定安装：保持自动旋转关闭、`user_rotation=0`，不要把屏幕翻成竖屏，也不安排旋转测试。发现竖屏先按[测试清单](TESTING.md#fixed-landscape-orientation)恢复，再继续测试。

## 2. 识别车机与能力探测

应用启动时两步判断（`EcarxCapabilities.detect`，优先级从高到低）：

1. DIM 接口类 `com.ecarx.xui.adaptapi.diminteraction.DimInteraction` 存在。
2. `Build` 的 BRAND / MANUFACTURER / PRODUCT / DEVICE / HARDWARE / FINGERPRINT 任一含 `ecarx`。
3. 安装了 `com.ecarx.xui.service`、`com.ecarx.eas.service`、`com.ecarx.assistant`、`com.ecarx.xiaoka`、`ecarx.naviservice` 任一。

识别成功只决定显示哪些设置卡片；每个接口在调用前再做一次类探测，缺失即关闭对应功能并在诊断报告记一行。`GeelyHeadUnit.detected` 是另一套判断（`geely_fx11` / `CS11_A4` 的 Build 字段），只管方向盘原始键和麦克风源。

厂商类全部在车机系统镜像里，APK 不打包、不编译依赖任何厂商 JAR；单测用 `src/test` 内自写的最小接口夹具。可选的 `EcarxAdaptapiAbiTest` 用 `-PecarxAdaptapiJar=<path>` 指定仓库外 JAR 核对方法签名，不给路径就跳过。

**车型配图（2026-11-23）**　01 和 05 的实车样本都出现了 `ro.product.name=dcy11_a1`。两车的厂商 `DeviceImpl` 均记录了配置字 1 的实际值。01 在 `logs/cap-v104-20261031-session1` 和 `logs/cap-v150-20261114-session1/prior-build/full.log` 中读到 128。车主确认的 05 在 `车机研究_20261104.zip` 的 `car_verify.log` 和 `SPP双端日志包_20261105.zip` 的 `car_spp4.log` 中读到 133。固件枚举 `vendor.cevt.hardware.automotive.vehicle.geely.V2_0.CarConfig1Values` 将 128 定义为 CX11、133 定义为 DCY11。上述对应关系用于选择 CoPlay 装饰图。两款车上安装新版后的切图效果仍待实车核验。

## 3. 使用的厂商接口与系统面

| 子系统 | 接口 / 载体 | 访问方式 | 代码 | 出处 |
| --- | --- | --- | --- | --- |
| 车型配图 | `persist.device.car.config.01.cache`，128 对应样本领克 01，133 对应样本领克 05 | 非紧凑首页建树及桌面 CoPlay 卡片无路线时读取配置字。`Build.MODEL` 精确匹配 `Lynkco 01 DCY11` 的台架按 01 显示。其余未识别设备在暗色首页和暗色 CoPlay 样式桌面卡片省略车图，亮色和原厂样式使用通用车图 | `EcarxVehicleModel`、`CoPlayArtwork`、`NavigationWidgetUpdater` | 2026-11-23 实车采集与原厂枚举对照见第 2 节。2026-11-26 Android 9 台架截图核对 01，05 切图已通过宿主截图测试 |
| 仪表导航（DIM） | `INaviInteraction`：`updateNavigationInfo`（15 个 getter 的 `INavigationInfo`）、`updateTurnByTurnArrow(int/String/Bitmap)`、`updateDistanceToDestination`、`updateDistanceToNextGuidancePoint`、`updateETA`、`updateNextGuidancePointName`、`updateLaneInfo(ILaneInfo[])`、`notifyTurnByTurnStarted/Stopped` | 反射 + 动态代理，每 1 s 一次与原厂投屏工具相同的调用序列 | `EcarxHudBridge`、`EcarxDimApi` | 原厂投屏工具与 `ecarx.naviservice` 反编译 |
| 仪表箭头编号 | 101–143 有图标；与原厂 amap 映射重合处逐点一致（102 左、103 右、108 掉头、109 直行、111/112 环岛、115 终点、101 起点） | `updateTurnByTurnArrow(int)`，缺失时退 SVG 字符串或本地位图 | `EcarxArrowCode` | `ecarx.naviservice` smali + 另一移植项目实车扫描 |
| 仪表回调 | `DimInteraction$IInteractionCallback`、`INaviInteraction$INavigationInteractionCallback`；方控 `onDoInteractionAction(2, null)` 是原厂 `stopNavi()`，即退出路线请求 | 注册后接收仪表侧请求 | `EcarxDimApi` | 原厂 `NaviDashboardManager` |
| 仪表媒体卡片 | `IMediaInteraction`：`IPlaybackInfo`（20 getter）、`IMedia`（14 getter，`updatePlaylist`） | 反射 | `EcarxHudBridge` | 原厂工具反编译 |
| 仪表电话 | `IPhoneCallInteraction$ICallInfo` | 反射，仅探测 | `EcarxCapabilities` | 同上 |
| DIM 总线（MQTT） | `se.cevt.dimsupportservice` 在回环 broker 上的 `ihu/…` 主题：`ihu/info/phoneprojection`、`ihu/events/navigation/ongoing`、`…/distance`、`…/ETA`、`…/fullscreenmap`、`ihu/info/navigation/turn-by-turn/{next-turn,icon,lanesupport}`、`ihu/heartbeat/navigation` | 自实现 MQTT 3.1.1 帧；只发布投屏状态两个主题，其余只订阅观测（QoS 0，独立 clean session） | `EcarxMqtt`、`EcarxProjectionChannel`、`EcarxNavigationMqttObserver` | 实车抓包、原厂服务反编译 |
| 日夜 | `Device.create(context)` → `IDayNightMode.registerDayNightModeCallBack`；车身光线属性 `0x21400305`（`TwliBriSts`，1 日 0 夜）；高德广播 `AUTONAVI_STANDARD_BROADCAST_SEND` `KEY_TYPE=10019`，`EXTRA_STATE` 30 日 32 夜 | 反射推送 + `Car` 属性订阅 + 广播 | `EcarxDayNight` | 实车：属性变化后数毫秒内 AdaptAPI 推送相同结论 |
| 车身信号（只读诊断） | `GeelyVehicleProperty` 的 usageMode（11/13 为上电态）与五个车门 | `Car` 属性订阅 | `EcarxVehicleSignalProbe` | HY 读主驾门、嘟嘟读全部车门 |
| 首页车速与挡位诊断 | 车速通过 AdaptAPI `ISensor` 1048832 读取 `PA_NAVI_VehSpeed`（`0x21701359`），SDK 返回 m/s，卡片换算为 km/h。诊断报告记录 `GEAR_SELECTION`（`0x11400400`）与 `CURRENT_GEAR`（`0x11400401`）供对照 | 车速使用 `CAR_VENDOR_EXTENSION`。两路挡位均使用 `CAR_POWERTRAIN`，通过 `CarPropertyManager` 读 area 0 初值、订阅变化并记录原值、状态与 VHAL 时间戳 | `HomeVehicleTelemetry` | HY DCYTools 1.13 和嘟嘟 1.013010 的 DCY11 属性集合均含 `GEAR_SELECTION`，监听参数为 `0f`。2026-11-21 CarService 实车探针读到两路均为 4、状态 0、时间戳 0。CoPlay 首页动态车速显示待实车复核 |
| PASCD 真实车速 | `Car.create(context)`／`ICar.getSensorManager()` → `ISensor` 的 1048832（`SENSOR_TYPE_CAR_SPEED`），`isSensorSupported` 为 active 后读取／订阅 `getSensorLatestValue`／`registerListener(..., 3)`，单位 m/s | 只读 AdaptAPI；不使用 GPS 速度替代。`SensorPaUtil` 将 `PaNaviVehSpeed` 原始值除以 100，0–125 m/s | `EcarxVehicleSpeedSource` → `VehicleSpeedLocationProvider` → 既有 Rust PASCD | 2026-11-13 复核：Ultra `exp/carplay-ultra-bench` 与 origin 同为 `eee320468c154e43420b255409a6453edb5543fa`，参考 worktree clean；2026-11-11 分支实车反馈取得车速；旧系统日志另有 0.17–0.37 非零回调。真实 753 SDK 转换及默认订阅、HY 客户端 m/s→km/h 与当前实现相符；[11 月 14 日复核](benchmarks/vehicle-speed-2026-11-14.md) |
| PASCD 挡位 | `CarPropertyManager` 的 `GEAR_SELECTION=289408000`（0x11400400），global area 0、Integer、on-change；只接受 `CarPropertyValue.getStatus()==0`。`CarSensorEvent` 的 P=4／R=2／N=1／D=8；未知值不替代成 P／D | 只读 `android.car.Car.createCar(context, ServiceConnection, Handler)`／property manager，读初值及注册回调；声明并检查 `android.car.permission.CAR_POWERTRAIN`，权限／接口缺失则保留 Android 位置而不声明 wheel-speed | `EcarxVehicleSpeedSource` | 2026-11-13 注册：实车 `logs/v141-cartest-20261108/env/car_service.txt` 列出该属性；真实固件 `PropertyHalServiceIds` 将其绑定 CAR_POWERTRAIN，SDK `VehiclePropertyIds`／`CarSensorEvent` 确认枚举。AdaptAPI 的 gear 常量 2097664 在本固件 `SensorImpl`／`SensorListener` 未实现，不作为备用来源；2026-11-14 补核 HY DCYTools 1.13：同样通过 `CarPropertyManager` 订阅 289408000 并透传整数值，支持当前接口选择，不替代实际换挡验收 |
| 方向盘键（拦截 API） | `com.ecarx.xui.adaptapi.input.Input.requestKeysInterception(int[], IKeyCallback)`；键码在 200000 偏移空间，普通 `dispatchKeyEvent` 收不到 | 反射 | `EcarxSwKeyIntercept`、`EcarxSwKey` | 参考应用 `SWKeyActivity` |
| 方向盘语音 / 电话键（广播） | `ecarx.intent.action.ECARX_KEY_RVOICEASSIST_EVENT`、`ECARX_KEY_RCALL_EVENT`，extra `ecarx.extra.ECARX_KEY_ACTION_TYPE`；匹配后 `abortBroadcast()` 夺取 | 有序广播接收器 | `EcarxKeyBroadcasts` | 车机按键服务 `media$EcarXVoiceKey` 接收器 |
| 方向盘原始键（Geely） | `com.geely.inputservice.InputService` 导出，`registerListener` 无权限检查 | 绑定服务订阅原始码 | `GeelyWheelKeys` | 车机 `KeyInputController` 同法 |
| 输入服务就绪 | 广播 `com.ecarx.input.action.ACTION_INPUT_KEY_SERVICE_READY` | 接收 | — | 实车日志 |
| HY 后台语音键 | HY 把键写入 logcat；应用凭 `READ_LOGS` 读取（HY 存 155 时观察到 155 与 303 同时发出） | 读 logcat | `HySiriKeys` | 实车日志 2026-11-01 |
| 车机媒体中心 | `ecarx.xsf.mediacenter` 的 `IMediaCenterSvc`（动作 `ecarx.xsf.MEDIA_CENTER_SERVICE`），需 `ecarx.oem.permission.OPENAPI_MEDIACENTER_PERMISSION`；`com.ecarx.sdk.mediacenter.MediaCenterAPI` 封装构造器在本机为包私有 | Binder 直连 | `EcarxMediaCenterTransport` | 实车 dump |
| 车机媒体中心客户端注册 | `IMediaCenterSvc.registerInMusic(String packageName, ecarx.xsf.mediacenter.IMusicClient)`（transaction 19，返回 `IMediaCenterClientToken`），包名为 CoPlay 自身包名。客户端是 CoPlay 自己的 Binder，descriptor `ecarx.xsf.mediacenter.IMusicClient`：1–4 播放/暂停/下一曲/上一曲，8 `onSourceSelected(int)`，10 `getMusicPlaybackInfo`（回 Binder），11 `getMediaSourceTypeList`（int[]），12 `getCurrentSourceType`，13 `getCurrentProgress`（long），14 `getPlaylist(int)`（`IMedia` 列表），17 `onSourceChanged(int,String)`，25 `onMediaCenterFocusChanged(String)`（void），26 `onExit`；其余 5–7、9、15、16、18–24 为布尔回调。服务端以同步事务回调并在回调期间持锁 | 反射 `IMusicClient$Stub.asInterface` 包装自有 Binder 后调用；类或方法缺失时改用 `registerMusic`；`registerInMusic` 抛异常或无 token 时按注册不确定处理，本进程不再注册 | `EcarxMediaCenterTransport`、`EcarxMusicClientBinder` | mediacenter v203（V2023-10-20_3110756）反编译：服务端 case 19、客户端代理码表与 openapi `IMusicClient$Stub` 一致。实车加载来源、token 返回和各回调到达待验 |
| HY 仪表封面补发 | 定向广播到 `com.hyphp.hywebview.HyMediaReceiver`（`dashboard` 协议，字段含封面 URI）；HY 每 800 ms 轮询首个 active MediaSession | 广播 | `HyMediaDisplay` | HY 3.6.1 反编译 |
| 麦克风仲裁 | GKUI `PolicyAPI.get/init` → `getAudioPolicy().requestMic(CALL=2)`；本车服务端 `XSFOpenAPISerivce` 对申请/释放一律抛 `Method not supported in Android O and above` | 反射；预期拒绝后直接录音 | `EcarxMicPolicy` | `XSFOpenAPISerivce.apk` 反编译 |
| 热点 | Android 9 系统热点 API + 签名权限；`com.ecarx.xui.adaptapi.wifiap.WifiAp`/`IWifiAPHost` 只探测存在性 | 系统 API | `CarHotspotTethering`、`CarHotspotProbe` | 实车 v104 权限回读 |
| 原厂导航停包 | `PackageManager.setApplicationEnabledSetting("ecarx.naviservice", DISABLED_USER)`；恢复后 2 s `startForegroundService(ecarx.naviservice.service.NaviService)` | 系统 API，需 `CHANGE_COMPONENT_ENABLED_STATE` | `EcarxFactoryNavigationRestore` | 台架重放、DCYTools 1.13 反编译 |
| 原厂 HiCar 关闭 | 同上接口作用于 `com.ecarx.hmi` | 系统 API | `EcarxHicarControl` | 实车 |
| 桌面启动批次 | 桌面首次 resume 后发 `com.ecarx.intent.action.EAS_LAUNCH_BAT_0ST`，之后批次陆续启动（含 `ecarx.xsf.inputservice`） | 接收广播后再打开 CarPlay | `EcarxLauncherStartup` | 实车 2026-11-06 / 11-07 |
| 应用编译级别 | AOSP 隐藏接口 `IPackageManager.performDexOptMode(String, boolean, String, boolean, boolean, String)`（`ServiceManager.getService("package")`），过滤器 `speed`；Android 9 不检查调用方权限 | 更新后与首页首次 resume 后在后台线程反射调用，每次安装成功一次 | `AppCompilation` | OP3car／API 28 台架 2026-12-05：`dumpsys package dexopt` 由 `speed-profile` 变为 `speed`，耗时 4.4 s；待实车 |
| 启动采样开机标识 | `Settings.Global.BOOT_COUNT`（只读）+ 进程 PID + controller owner + generation | 区分跨开机、进程重启及连接代次；读不到开机标识时仅保留原始事件 | `CarPlayStartupTimeline` | Robolectric；待实车 |
| 音量 | `dumpsys car_service`：组 0 媒体、组 1 导航，每级 150 mB，-4800（0 级）到 +1050（39 级） | 读 `Settings.Global` | `CarNavigationVolume` | 实车 2026-11-07 |
| 首屏车况（油量／续航／总里程） | `Car.create(context)`／`ICar.getSensorManager()` → `ISensor` 的 `1050112`（`SENSOR_TYPE_FUEL_LEVEL`，单位 mL ÷ 1000 → L）、`1050624`（`SENSOR_TYPE_ENDURANCE_MILEAGE`，km）、`1050368`（`SENSOR_TYPE_ODOMETER`，km）；`isSensorSupported` 为 `active` 后读取，使用默认速率订阅 | 纯反射后台线程只读，不引入 vendor JAR；NaN／负值／`Float.MIN_VALUE` 显示 `--` | `HomeVehicleTelemetry` | 2026-11-21 实车探针已确认 active；首屏卡片待实车复核 |
| 首屏低油量提示 | `ISensor.SENSOR_TYPE_WARN_FUEL_RED`（3145984）在 active 时读取 `getSensorEvent`，仅 `ISensorEvent.WARNING_ON`（3145729）显示告警。原车通过 PaDiFuLvlLoWarn 提供状态 | 监听 onSensorEventChanged，不按升数或续航估算 | `HomeVehicleTelemetry` | 753 版 SensorImpl、SensorListener 源码确认，待实车核对 |
| 距下次保养里程 | `IVirtualSensor.TYPE_MAINTENANCE_MILEAGE`（4206592）映射 PaDiDstToSrv，active 时读取 getSensorLatestValue。SensorPaUtil 对空数据或超出 0–32000 的数据也返回 0 | 总里程卡仅补充有效正数，不根据 0 判断保养到期 | `HomeVehicleTelemetry` | 753 版 SensorImpl、SensorPaUtil 源码确认，待实车核对 |
| 12V 蓄电池电压 | 已核对 753 的 AdaptAPI 传感器实现与实车 CarService 采集，尚无经确认的低压电瓶电压属性。BliHvBattLevelIndicationIhu 是高压电池电量百分比 | 不以 Android BatteryService 的 voltage 作为车辆电压 | 首屏车况 | 2026-11-08 原车 dcy11_a1 电池服务 present=false、voltage=0，2026-11-23 一加 3 测试机该服务读数为 4000 mV |
| 首屏胎压（TPMS） | `TPMS.create(context)` → `isTirePressureCalibrationSupported(MODE_DTPMS=1)` 为 `active` 后读 `getTireState(1..4)`（`getPressure()` kPa、`getTireWarning()`、`hasPressureWarning()`）并订阅 `ITireStateMonitor` | 纯反射后台线程只读；按原车轮位（左前 1、右前 3、左后 2、右后 4）显示各轮 kPa 和告警，缺失读数在对应轮位显示 `--` | `HomeVehicleTelemetry` | 源码与原车 `VehicleOverviewView` 确认；待实车复核 |

## 4. 固件与第三方行为（已确认的坑）

本节只记录复现过的平台事实；对应方案取舍见[连接与传输决策](decisions/connection.zh-CN.md)、[媒体与车辆决策](decisions/media.zh-CN.md)与[App 模块决策](decisions/app.zh-CN.md)，不在此重复理由。

**实车车速和挡位补证。** 2026-11-15 的 DiPlay v151（`c16beb57`）应用进程日志在 14:21:26–14:21:37 记录了 40 次 `ISensor` 1048832 非零回调，最高 5.30 m/s。应用导出在 14:21:53 记录最近一分钟有 536 个轮速样本进入定位提供器；该实现只有解析出有效挡位枚举才积累样本，汇总未记录行驶中的具体挡位。2026-11-21 的独立实车探针两次读取 `GEAR_SELECTION=4`、`status=0`。标准 `PERF_VEHICLE_SPEED` 的实车动态值和 D／R／N 的逐挡回读仍待验。

**启动与网络**

- 冷启动 `BOOT_COMPLETED` 在 52.1 s，桌面约 26.7 s 可见（issue #48）。台架 Android 9：`LOCKED_BOOT_COMPLETED` 比 `BOOT_COMPLETED` 早 2.3 s。
- `android:persistent` 在 `/data/app` 应用上被 PackageManager 清除；`sharedUserId=android.uid.system` 只改 UID，不是系统应用，且会导致覆盖安装失败。
- 固件自己不在开机恢复 Wi-Fi；车机设置应用进程每次启动时按 `wifi_on` 调 `setWifiEnabled`，该进程在 `LOCKED_BOOT_COMPLETED` 后 6–10 s 启动。因此解锁时开的热点会被关掉、4–5 s 后再起（实车 2026-10-31、11-06、11-07）。Android 9 客户端与 AP 互斥，CoPlay 用 `CarWifiClientGuard` 持久写 `wifi_on=0`，副作用是车机不再自动连其他 Wi-Fi（设置里可关）。
- 桌面没 resume 就不会发启动批次；解锁即开 CarPlay 盖住桌面会让 `ecarx.xsf.inputservice` 不启动，语音键失效（11-07 桌面 1.3 s 创建、从未 resume；11-06 1.7 s resume 并发批次 0）。现实现最多等 5 s。
- 开机 90 s 内蓝牙可能为 `STATE_OFF`，只观察不 `enable()`，最多等 8 s。
- 熄火开门后车机关热点和蓝牙；点亮屏幕后依次恢复蓝牙、热点。重连要等两者都回来（小米 8 台架复现，v143 实现）。
- **厂商启动策略与 `persist.app.enable`（2026-12-02 登记）**：本车用两套 AMS 策略限制第三方应用启动，共用系统属性 `persist.app.enable`（布尔，默认 `true`）：
  - `com.android.server.am.AppBlockList`（`services.jar`）在 `ActivityManagerService.startProcessLocked()` 这个唯一进程启动入口上做闸门，用户解锁前只放行 `/system/etc/appblocklist.xml` 里 `earlyboot="true"` 的 30 个系统包；
  - `EcarxAppManagerService` + `FTAppManager.jar` 的 `com.ft.server.appmanager.AppPolicyManagerImpl` 在**服务 / 广播 / Provider 三处**（不在 `startActivity` 路径）按 `/system/etc/app_ecarx_policy.xml` 判定，未列入的进程按拒绝处理；该文件 `<whitelist>` 只有 `ecarx.launcher3`、`com.baidu.carlife`、`com.ecarx.hmi`。
  - 实车 2026-11-08 采集到 `[persist.app.enable]: [false]`，两套策略因此全部短路放行。写入方是 HY 系维修工具 `com.hyphp.hywebviewdcltools`（uid 1000）的「修复系统开机自启」按钮：`Runtime.exec("setprop persist.app.enable false")`。该属性在 `/data/property`，重启保留，**恢复出厂 / 清 data 会丢，默认值回落到 `true`**，届时上述拦截生效。
  - **CoPlay 无写权限**：`persist.app.enable` 未在 `plat_property_contexts` 单独登记，落到兜底 `* u:object_r:default_prop:s0`。AOSP 9 对 `default_prop` 只有 `init` / `vendor_init` 可写，并对其余域有 neverallow；本车 `vendor_sepolicy.cil` 实际放行的是 `system_app`（uid 1000）与 `update_engine`，`platform_app` 只拿到 `system_prop`。CoPlay 是 `/data/app` 平台签名应用，SELinux 域为 `u:r:platform_app`（2026-12-02 台架 `ps -Z` 实证），因此**不能**自行写该属性；只有 `sharedUserId="android.uid.system"` 的 uid 1000 组件（如 HYDCY、DCYTools）可以。
  - 推论（未实车验证）：恢复出厂后若无人重新写入该属性，CoPlay 的 `LOCKED_BOOT_COMPLETED` 预热与第三方服务/广播拉起会被上述策略拦截，需要退回「等桌面启动批次后再拉起」的路径。详见[启动优先级与系统应用边界](STARTUP_PRIORITY_AND_SYSTEM_APP.zh-CN.md)。

**启动状态与责任边界**

下图描述当前调度的状态与事件，不新增统一调度器。开机入口负责是否拉起宿主；进入连接后，`WirelessRun` 持有一代无线资源与 handoff 状态。`CarPlayStartupTimeline` 只记录证据、输出指标，不驱动连接或重试。

```mermaid
stateDiagram-v2
    [*] --> Warmed: LOCKED_BOOT_COMPLETED
    Warmed --> WaitingUnlock: 开机自启开启
    Warmed --> Disabled: 开机自启关闭
    WaitingUnlock --> WaitingLauncher: 已解锁 / USER_UNLOCKED，ECARX
    WaitingUnlock --> LaunchDecision: 已解锁，非 ECARX
    WaitingLauncher --> LaunchDecision: 桌面首批广播 / 5 s 到期
    [*] --> BootRecovery: BOOT_COMPLETED
    BootRecovery --> Disabled: 开机自启关闭
    BootRecovery --> LaunchDecision: 开机自启开启
    LaunchDecision --> ExistingHost: 宿主已打开
    LaunchDecision --> Home: 缺少配置或权限 / 拉起失败
    LaunchDecision --> Connecting: 已配置无线直达宿主
    Home --> Connecting: 配置就绪并发起连接
    Connecting --> FirstFrame: VIDEO_FIRST_FRAME
    Connecting --> Failed: WIRELESS_FAILED
    FirstFrame --> StableFrame: STABLE_VIDEO_FRAME
    FirstFrame --> Failed: 连接随后失败
    Failed --> Connecting: 现有恢复策略创建新代次
    Disabled --> [*]
    ExistingHost --> [*]
    StableFrame --> [*]
```

- `BootRecovery` 在自启开关判断之前检查原厂导航恢复；复用 `EcarxHudBridge.recoverFactoryNavigationIfIdle()`，仅恢复本应用暂停的包，且不覆盖解锁直达路径已经开始的导航或 HUD 输出。未解锁的预热路径不访问这份凭据保护存储。恢复链的服务拉起与进程确认在专用后台 Looper 延后约 7 s；自启关闭时广播返回后进程没有其他组件，因此 `BOOT_COMPLETED` 用 `goAsync()` 持有广播直到恢复链结束，上限 9 s（`BroadcastHold`），避免进程被回收后服务未启动、owned 标记残留。
- `Connecting` 内热点准备和蓝牙就绪可并行，热点保护仍由 `CarWifiClientGuard` 负责；蓝牙 OFF 的 8 s 等待、局部重试及所有失败预算不变。上层不复制这些内部状态。
- 首帧可来自蓝牙 fallback；稳定帧为隧道 StartSession 后的视频回调。两个检查点可能来自同一次回调，代码也可能先记录稳定帧，图中的先后关系不作为回调顺序约束；没有稳定帧不直接判为连接失败。
- 迟到的 `BOOT_COMPLETED` 仍执行恢复检查，但已有宿主会去重；它不是解锁直达路径的计时起点。ACC 唤醒不等同于整机重启。
- 每个车测包按[启动采样验收表](CARPLAY_STARTUP_SAMPLING.zh-CN.md#冷启动验收与每包记录)记录三条指标、成功/失败轮数和人工可见画面证据。

**导航与仪表**

- 原厂导航插件通过共享 MQTT 主题向仪表写错误的 1 m 距离（启用期 24 次调用 3 次 1 m；75 s 台架 90 次 11 次），与 CarPlay 数据冲突。采用停包方案，MQTT 纠偏弃用。
- 停包会删掉原厂桌面（launcher3 v999）导航卡片绑定，恢复后要手工重加；HY 同样回不来。
- 停包状态落盘后整机重启：v109 模拟器中开机广播拉起进程但未恢复原厂包，开机后 7.9–28.5 s 仍停用，手动打开 DiPlay 后 31.8 s 才恢复。现已在 `BOOT_COMPLETED` 接入空闲恢复检查，覆盖自启关闭和解锁后已导航的情形；单测通过，待实车验证，桌面卡片绑定仍不能自动恢复。
- 仪表 `stopUI`/`showUI` 作用于副屏 `ALT_UUID`，不拆视频流；`presentationOption` 只在内存，重启后曾自动重开。
- 仪表流 111 每次连接都会建立（v146 实车 22:24:12 `SETUP streams=[{type=111}]`），与有无路线无关；DiPlay 无路线时发 `stopUI`。旧版「未导航时也显示仪表地图」对应 CoPlay [仪表地图](features/cluster-navigation.md#34-仪表地图与三指飞屏)的「始终显示」模式。选择该模式后，无路线也发 `showUI` 并保留投屏，路线结束只停导航输出。苹果的仪表场景随车机显示/隐藏连接，不看导航状态（WWDC22 10016）；奥迪 MIB2 项目实测苹果地图无路线时 111 只在画面变化时出帧（约 0–9 fps，最长 5.5 s 无帧），所以不能按帧间隔判定断流。导航 `idle` 后的投屏保留属于[已收尾的双屏生命周期](RUST_CORE_REMAINING.zh-CN.md#音视频车辆与仪表)。本车仍缺各地图无路线时的实际画面和稀疏帧下 OMX 输出是否滞后一帧的记录。
- 手机侧结束路线：`0x5203 StopRouteGuidanceUpdates` 只是停元数据订阅，不是结束导航；没找到可验证的 iPhone 结束路线命令，`onDoInteractionAction(2)` 只能记 `unsupported` 并提示用户。
- 三家地图差异（台架 2026-11-01）：苹果 0.5–0.7 Hz 预取 5–8 个路口车道；高德约 1.9 Hz 但 `0x5204` 车道为 0 条（车道画进 `CPManeuver.contentImage`）；百度约 1.7 Hz 单路口。三家距离都非单调。
- 苹果复合掉头（一条车道同时含 -180 与 -90）曾清空整排车道，已修（`24c01477`）。

**音频与麦克风**

- ECARX 会静默吞掉 `USAGE_ASSISTANT`，Siri 走媒体输出。
- 导航 usage 在音频控制器子通道播放，车机把音乐压到几乎听不见且 Android 无法设定幅度；混进音乐流则按导航/媒体音量差缩放。iPhone 的 `duckAudio` 比播报音频流早 80 / 210 ms 到达（实车 2026-11-07），据此在流打开时选通路。
- 冷启动后车机功放在没有任何焦点时不选源；导航播报需要持有可压低的临时焦点。
- 此机 AdaptAPI 1.1.18.9 的 `AudioStateimpl.getNaviVoiceMixMode()` 固定返回 2，`Audioimpl.setNaviVoiceMixMode()` 为空实现。在已核对的 SDK 中未找到按应用清除降音的接口。媒体中心已注册的 CoPlay 可用当前令牌调用 `requestPlay`，获准且会话仍有效时调用 `updateCurrentSourceType(token, 6)`。MediaCenter v203 返回成功只代表接受请求，不能证明功放恢复。
- Geely/Lynk 车机只为 `VOICE_COMMUNICATION` 源打开麦克风，`VOICE_RECOGNITION` 录到静音。
- GKUI 麦克风仲裁服务端未实现，申请必然失败；原厂助手与 CarPlay 的硬件麦克风争用没有解。
- 车机 A2DP 服务在 CarPlay 发 PLAY 后曾回 AVRCP PAUSE 使音乐自动暂停；蓝牙媒体让位（profile 11 `A2DP_SINK`）用于避免这一点。2026-11-14 更新：用户确认让位收尾 OK、默认开启，不再追加恢复或共存测试（见验证矩阵）。

**视频解码**

- `OMX.qcom.video.decoder.hevc` 在频繁重建（仪表地图流 0.5 s 内创建、释放 5 次）后会回 `InsufficientResources (0x80001000)`，日志为 `Failed to set format on output port`。这时 API 28 的 `MediaCodec.createDecoderByType` 不报错，直接改用列表里的下一个，即软解 `OMX.google.hevc.decoder`：v141 实车 2026-11-09 22:09:38（软解随后配置失败），v146 实车 2026-11-10 22:24:52（仪表流 1920×720 用软解出了画面）。现改为按名字创建硬解，被拒后最多重试 3 次（共 0.7 s）；仍失败时才显式走软解并写入诊断，之后按 2 s 起、最长 30 s 的间隔探测硬解，可用时在下一关键帧换回。
- 音频 AAC/Opus 解码在本车是 `OMX.google.aac.decoder` / `OMX.google.opus.decoder` 软解；API 28 没有给应用的压缩音频卸载接口，属预期。

**媒体与按键**

- HY 模式下系统媒体会话第一项是无播放状态的 `ecarx.xsf.mediacenter`，DiPlay 排第二，HY 取第一项，首次方控播放不生效。
- DCY11 注册回调不消费原厂助手事件；可能绕过标准 assistant 槽位。
- 开通「通过车辆蓝牙播放」时车机 AVRCP 已控制 iPhone，媒体键若再转发会双触发，只注册语音键。

**连接**

- iPhone 侧本车记录若首次由 USB 建立，iOS 把车当有线设备：握手第 6 步回 `0x4E0D WirelessCarPlayUpdate available=false`，不再发 `0x4E0E`/`0x4300`，不入热点。只能在 iPhone 删除本车重新配对并先走无线。蓝牙 RFCOMM、iAP2 identification、MFi（0xAA02/03/05）、Wi-Fi 配置下发（0x5702→0x5703）此时都正常。
- RFCOMM connect 实测 147–1714 ms；CSM 就绪长尾 34.6 s；bt/select 到 connect 串行空等约 235 ms（v124 会话 C）。
- 有线 USBMUX 每秒约 14 次读请求，旧实现每次新建 `UsbRequest` 导致一小时约 10 万行日志（10-31 实车）。

**主线程掉帧（Kotlin 层）**

- `logs/cap-v104-20261031-session1/full.log:4939` 的 `Start proc 7470:run.jianyun.coplay` 确认 PID 7470 是 DiPlay。主线程 PID/TID 均为 7470；18:33:11.220 掉 59 帧，18:33:17.388 掉 32 帧。多个 checkpoint 中相同时间戳的日志是同一事件，不能算作独立复现。现有 logcat 没有采样调用栈，不能据此把掉帧唯一归因到某个函数。
- 设置搜索按分类分批构建，保留主线程上的 View 与输入连接；HiCar 状态、包启停及解码器查询使用后台线程。报告生成拒绝主线程调用，预览裁剪在后台完成，导出文件仍保留全文。
- Activity 启动时的导航恢复和 DIM 初始化移至后台。固件 `ServiceConnector` 使用默认 `new Handler()`，要求当前线程有 Looper，并未限定为主 Looper；DIM 补建句柄使用专用后台 Looper。原厂导航延时拉起和进程确认也使用后台 Looper，保留 owned 标记、2 s 延时、确认重试和广播保活。
- 单测只能验证线程路径与已有行为；[1920×1080 设置截图](screenshots/settings-hicar-background.png)检查异步查询后的控件位置。消除 59 帧停顿仍需用新 APK 在 753 / 820A 实车采集帧时间及调用栈确认。

## 5. 权限与签名

权限声明、授予回读、无 ADB 验收和 MFi 身份导入统一由[753 车机权限与无 ADB 实施清单](ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md)维护；本节不再复制清单。

## 6. 手机侧要求

- 仪表导航提示（箭头、距离、车道）需 iOS 17.4+；仪表地图画面系统自 iOS 16.4 起；高德另需 iOS 17.4+ 且 iPhone 12 或更新。
- 无线连接需 iPhone Wi-Fi 与蓝牙均开。
- 首次配对建议走无线（见第 4 节「连接」）。

## 7. 验证矩阵

按场景核对版本和设备。[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)记录 2026-11-14 用户确认收尾的范围。收尾后保留当时实际执行的项目及未覆盖条件。新证据按[登记步骤](cookbook/recipes/record-verification.md)更新。

| 标记 | 证据范围 |
| --- | --- |
| 实车／实车部分 | 本车实际观察到的结果，部分验证只覆盖备注中的步骤 |
| 台架／模拟器 | 对照设备、合成输入或回放，设备和输入以该行记录为准 |
| 用户确认 OK | 该范围已收尾，保留原始测试条件 |
| 待验 | 缺少对应的目标车机结果，可能已有源码、单测或预览依据 |

通话挂断、到达条和导航播报分别见[三项验收记录](RUST_CORE_REMAINING.zh-CN.md#通话仪表到达条与导航播报)。

| 功能 | 状态 | 版本 / 日期 | 备注 |
| --- | --- | --- | --- |
| 高德路口放大图叠加 | 台架 | CoPlay v10 台架包，2026-12-04 | OP3car／API 28 固定横屏，真实 Q-iPhone 无线 CarPlay，沿望京高德总部至 798 艺术中心的内置轨迹回放。阜安东路前，仪表重现中控的左转放大图，原有转向箭头和车道提示保持可见。过该路口后，仪表自动收起放大图并继续显示宏泰东街引导。按用户指示完成该路口验证后结束回放，提交版微调尺寸和位置后未再上台架复测。 |
| 无线 CarPlay 基本连接、画面、触摸、音乐 | 实车 | v142 车测包 2026-11-08 | 日常使用基线 |
| USB 连接（插线只充电 / 开关后切有线） | 实车 | v122 2026-11-04 | 当时观察到卡顿、取消授权回退问题；2026-11-14 更新：用户确认当前状态 OK、本轮收尾停止补测，不再作为待核项（同排 Rust 原生 NCM 行）。 |
| Rust 原生 NCM FD 快路径／重连 | 台架 | v149／#104，2026-11-13，小米 8＋真实 iPhone | native USB I/O、历史 4 次拔插及修复后 3 轮重启已有证据；原 CSV 另确认 156 秒有线采样。2026-11-14 用户确认当前状态 OK，本轮已收尾（见[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)）；本轮不追加补测。 |
| 电话接打、通话中音乐导航暂停与恢复 | 实车 | 2026-11-01 | 通话音质实验选项不在内 |
| Rust AAudio 音乐／导航与关闭时序 | 实车 | v149 含 `d16ed0a1`，2026-11-13 | [实车审计](https://github.com/jianyun8023/coplay-ecarx/issues/96#issuecomment-6841704520)确认正常关闭、无 PAUSING flush 错误；不覆盖后来 #111 的通话输出失败恢复／真实 AEC 瞬态。 |
| Rust Siri／通话与 echo 恢复 | 台架部分 | v149，2026-11-12／13，小米 8＋真实 iPhone | [真实 Siri 与运营商通话已过](https://github.com/jianyun8023/coplay-ecarx/issues/96#issuecomment-6842219271)；#111 已由用户确认 OK，停止补验；312 采样帧欠载仅保留历史观察，方控 Siri 属单列场景。 |
| 仪表封面图片、导航车道、可视区域 | 实车 | v108 及之前 | 历史批次只记录隐藏路径；2026-11-14 用户确认 HUD／车道及双屏生命周期 OK，停止补验 |
| 仪表显隐三指手势 / `stopUI`·`showUI` | 实车 | v110 2026-11-01 | 17 次请求 15 次状态变化对应 |
| 导航接管（停包 / 恢复 / 异常退出恢复） | 模拟器 | v109 | 历史模拟器证据保留；HUD／车道已由用户确认 OK，不再追加核验 |
| 三家地图仪表显示 | 模拟器回放 | v109 | 高德真实车道帧未采到 |
| 平台权限授予 | 实车 | 2026-11-02 | 完整重启、USB/VPN 原生授权效果、方向盘服务绑定待验 |
| 日夜「跟随车机」立即切换 | 实车 | v136 2026-11-08 | 6 次遮挡传感器，25 ms 内下发 |
| 日夜选项精简、冷启动推测 | 用户确认 OK | 2026-11-14；历史 v143 | 日夜初始化已收尾，不再重复核验 |
| 开机解锁即启动、等待桌面批次 | 实车部分 | v134 2026-11-07 | 批次等待机制有实车依据；整体冷启动验收未做 |
| 开机热点不被车机 Wi-Fi 关掉 | 待验 | v134 | 依据来自 10-31/11-06/11-07 日志 |
| 熄火开门后点亮屏幕自动重连 | 台架 | v143，小米 8 | 实车待验 |
| 暂停音乐两个开关（主驾门 / 熄火） | 实车 | v141 | 两项都能触发 |
| 导航声音跟随 iPhone 与车机 | 待验 | v134 | 通路选择依据实车时序 |
| 蓝牙媒体让位（A2DP_SINK） | 用户确认 OK | 2026-11-14，默认开启 | 既有报告记录策略接受及媒体断开；用户确认收尾，不再追加恢复或共存测试 |
| 方向盘语音键短按（直接接管模式） | 实车部分 | v134 | 后台 Siri 唤醒受控验证未做 |
| 方向盘键 HY 模式（READ_LOGS） | 实车部分 | 2026-11-01 | 已回读授权，观察到 155/303 并发。312/303 缺对照，后台 Siri 唤醒与识别未完成受控验证 |
| 麦克风 Policy 生命周期 | 待验 | | 本车预期拒绝后直接录音 |
| RFCOMM 预连接并行、局部恢复 | 待验 | v124+ | 预期省约 235 ms，需 A/B |
| 高通低延迟解码 | 实车功能通过；无可测收益 | v150，2026-11-14，默认关闭 | [#99 实车对照](https://github.com/jianyun8023/coplay-ecarx/issues/99#issuecomment-6872722131)：下发／撤销和起播正常；驱动未回报生效，延迟无可测收益，不承诺硬件低延迟能力。 |
| 保留系统栏时的前台布局 | 待验 | | Robolectric 截图，非车机 |
| 公开 Release 应用内更新 | 实车 | v143→v144 2026-11-09 | |
| 开机 `BOOT_COMPLETED` 恢复 DiPlay 暂停的原厂导航 | 模拟器 | PR #70 2026-11-10，Android 9 模拟器 | 覆盖自启关闭、解锁后已导航两条路径；广播 `goAsync` 持有仅有单测；实车待验；桌面卡片绑定不恢复 |
| 启动指标（开机 / 进程 / 代次分组，首帧与稳定帧） | 台架 | PR #70 2026-11-10，小米 8 + 模拟器 | 开机计数与 PID 落盘为真实数据，首帧检查点为注入数据；实车冷启动 p50/p95 未采 |
| 原生视频配置／首包顺序（#113、#114） | 台架 | 2026-11-14，小米 8／API 35／ARM64 | #113 16 项设备回归、同 APK native 交替对照与 300.334 秒观察，及 #114 配置失败交错回归均在小米 8 通过（见[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)）。不测物理显示延迟，也不替代本车组合验收。 |
| PASCD 真实车速源／SDK ABI | 实车接口部分 | #101；v150 日志，2026-11-14 | Ultra 车速、旧日志非零回调、HY 挡位来源和固件映射已复核；当前 8 次车速注册及默认 rate 行为有据。24 项定向测试通过，含未发送批次清空及 VHAL 重连回归；缺当前 PASCD 动态输出与真实服务恢复证据，[范围及最小补测](benchmarks/vehicle-speed-2026-11-14.md)。SDK 接口已由用户确认 OK，不再追加核验。 |
| 通话挂断先停下行旧轨再关麦与恢复模式（#127） | 台架 | 2026-11-18，小米 8／ARM64 | 挂断后 12 ms 释放通话轨、348 ms 恢复 `MODE_NORMAL`、1,098 ms 起播 48 kHz 媒体轨，AudioFlinger 欠载与缓冲超时为 0；实车声学待验。 |
| 仪表地图到达时间与剩余条（#129、`78abe4d5`） | 待验 | v153+，2026-11-20 | V3 空角定位（避开底部状态栏 `H` 与右侧菜单 `G`）、24 小时制、跟随地图日夜模式与开关实时生效已有单测与渲染预览；实车待验。 |
| 导航播报默认 ECARX 12/20 与 12/1 回退（#132） | 待验 | `dev`，2026-11-20 | [NavigationAudioAttributes.create](../shared/src/main/kotlin/run/jianyun/coplay/media/NavigationAudioAttributes.kt) 请求导航用途 12、内容类型 20。构造抛出 `IllegalArgumentException` 或返回的内容类型不是 20 时改用语音类型 1。实际响度与切换待验。 |

Rust 核心迁移已完成；当前剩余项以[验收矩阵](RUST_CORE_REMAINING.zh-CN.md)为准。#96／#98／#99 均已关闭，其历史通过按被测版本保留，关闭本身不把本表“待验”改为通过。

## 8. 证据索引（本地工作区 `lyno-carplay/`，不随仓库分发）

| 位置 | 内容 |
| --- | --- |
| `jimu-ext/extract/20261031-092437/framework/` | `ecarx.adapterapi.jar`（SHA-256 `f4704d7d…`）、`ecarx.gkui.openapi.impl.jar`（`e77681de…`） |
| `jimu-ext/extract/20261031-092357/com.ecarx.sdk.openapi/XSFOpenAPISerivce.apk` | 麦克风仲裁服务端（`59c773d7…`） |
| `analysis/20261101-hy-vs-diplay/`、`analysis/20261101-oem-widget/` | 停包 vs 纠偏对照、桌面卡片绑定复测 |
| `analysis/20261101-nav-coverage/` | 三家地图回放、复合掉头缺陷 |
| `analysis/20261101-bench/` | 三家地图 0x5201/0x5204 频率台架 |
| `analysis/20261102-amap-16.25.2-carplay-ipa/` | 高德不发车道的静态分析 |
| `analysis/hywebview-361-20261030/` | HY 3.6.1 媒体轮询、dashboard 协议 |
| `analysis/dcytools113-20261029/sources/` | HY 停包机制源码 |
| `reports/20261202-hydcy-autostart/` | HY 系「修复系统开机自启」、`persist.app.enable` 与两套 AMS 启动策略的反编译/日志证据 |
| `jimu-ext/extract/max-20261121-150933/system/etc/app_ecarx_policy.xml`、`appblocklist.xml`、`vendor/etc/selinux/vendor_sepolicy.cil` | 启动策略白名单原文与 SELinux 放行规则（`app_ecarx_policy.xml` SHA-256 `c17d07b6…5814`，与实车一致） |
| `handoff-support/emulator-lab/mock/results/internal-navigation-takeover-20261030/` | 75 s 台架停包对照 |
| `logs/cap-v104-20261031-session1/` | 权限回读、导航距离纠偏边界 |
| `logs/cap-v109-20261101-session1/` | v109/v110 仪表显隐、方控、音乐暂停 |
| `logs/real-car-20261031/`、`new-1107-log/` | 实车日志 |
| `artifacts/` | 各版本 APK 与验证记录 |
| 仓库内 `docs/verification/navigation-v109/` | 可分发的回放结果 |

## 9. 相关文档

- 决策：[导航接管路线](NAVIGATION_TAKEOVER_DECISION.zh-CN.md)、[开机启动优先级与系统应用边界](STARTUP_PRIORITY_AND_SYSTEM_APP.zh-CN.md)
- 接口细节：[ECARX SDK 与麦克风 Policy](ECARX_SDK_CONTEXT.zh-CN.md)、[车机媒体接管方](MEDIACENTER_BACKENDS.md)、[蓝牙媒体让位](BLUETOOTH_MEDIA_YIELD.md)
- 权限：[753 车机权限与无 ADB 实施清单](ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md)
- 连接：[RFCOMM 建链与 iAP2 局部恢复](RFCOMM_LOCAL_RECOVERY.zh-CN.md)、[启动耗时采样](CARPLAY_STARTUP_SAMPLING.zh-CN.md)
- 按日期的验证记录、试车清单与 2026-11-10 设计评审已移出仓库，放在本地工作区（仓库外上层目录 `lyno-carplay/docs/repo-moved-20261111/`）；结论以第 7 节验证矩阵为准。
