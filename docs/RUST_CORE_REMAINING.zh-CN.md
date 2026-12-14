# Rust 核心验收矩阵

按各行的提交、日期和被测包判断适用范围。历史 DiPlay 与 CoPlay 分别编号，手机台架结果仅覆盖所列设备和场景。

**源码层面的完整 Rust 核心迁移已由 [PR #97](https://github.com/jianyun8023/coplay-ecarx/pull/97) 及后续边界收敛提交合入 `dev`。** 当前架构与职责边界见[技术架构](ARCHITECTURE.zh-CN.md)和 `docs/agent-guides/`；已关闭的 [#96](https://github.com/jianyun8023/coplay-ecarx/issues/96)、[#98](https://github.com/jianyun8023/coplay-ecarx/issues/98)、[#99](https://github.com/jianyun8023/coplay-ecarx/issues/99) 以及 2026-11-12～11-17 的逐批迁移流水账仅作历史记录（见 Git 历史与本地工作区归档），不作为当前待办清单。

**2026-11-14 用户确认收尾**：真实 SDK 接口、189.6 秒启动记录、导航音量键、日夜初始化、蓝牙媒体让位、HUD／车道、双屏生命周期、#111 echo 引用切换及 v148／v150 性能记录均已确认 OK，不再安排重复核验、追加回放或故障注入；历史日志范围和条件跳过结果保持原样，不改写成新执行的测试。

## 当前验收矩阵

按问题查对应的被测包。新增记录时参照[登记验证证据](cookbook/recipes/record-verification.md)。

- [连接、宿主与 USB](#连接宿主与-usb)
- [界面、设置与配件身份](#界面设置与配件身份)
- [音视频、车辆与仪表](#音视频车辆与仪表)
- [通话、仪表到达条与导航播报](#通话仪表到达条与导航播报)
- [原生边界、协议与诊断](#原生边界协议与诊断)

### 连接、宿主与 USB

| 范围 | 已有证据 | 当前边界与下一步 |
| --- | --- | --- |
| 宿主交接断线、媒体 JNI 缓存与等待页配色（`594f6a07`，2026-11-27） | OP3-Car／API 28／ARM64，固定 1920×1080 横屏。调试包 `1.0.0-dev-594f6a07` 的设备与本地 SHA-256 一致，原有正式包未覆盖。23 项媒体设备测试通过（0 失败、0 跳过），其中 [AAC 往返](../shared/src/androidTest/kotlin/run/jianyun/coplay/media/DownlinkAacDeviceTest.kt#L57-L95)用 Android `MediaCodec` 解码，经 JNI 读取 `BufferInfo` 并输出 PCM。真机探针确认：一次会话结束通知足以让新宿主清除连接状态并进入重建；旧通知不影响替换会话；无人接管时后台清理且拒绝接管正在停止的会话。深浅等待页背景和文字色符合预期，深色保留 `#0D0E11`。 | 探针使用未启动网络连接的合成 AirPlay 会话，只验证到重连流程启动。真实 iPhone 无线断开、重新连上并恢复画面仍待实测。 |
| USB NCM 缓冲与独立 Opus JNI 编码（2026-11-27） | 588 项 Rust 测试、11 项非 Android 平台测试通过。ARM64 原生库通过 JNI 导出校验；OP3-Car／API 28 上 17 项 NCM 核心用例、7 项 Opus 编码与麦克风用例通过，涵盖 NTB16 字节、短包 padding、拆合包、重同步和 PCM／Opus 采集。 | NCM 台架用例使用构造的 USB 数据和 I/O 结果；真实 iPhone 有线会话及其 CPU／吞吐对比待验。 |
| Host 资源释放、重连任务与媒体热路径（2026-11-27） | 基于 `89b6ee1e` 的本次工作区修复；103 项 app、55 项 shared 定向测试和 586 项 Rust 测试通过，architecture／portability／Rust fmt／Clippy 通过。OP3-Car／API 28／ARM64 固定 1920×1080：最终 debug 产物通过 28 项媒体设备测试（0 失败、0 跳过）、[Host 探针](../app/src/androidTest/kotlin/run/jianyun/coplay/HostLifecycleDeviceProbe.kt)的 10 轮 recreate/finish 与 2 项后台断开/接管。Debug、release、shared 测试 APK 内的原生库 SHA-256 均为 `f658f018d721f5bfe15ee30476e0fc00fad9b36f54773cb3083d80f86a51e1ec`。签名 release `1.0.0-car-test-high-fixes` 已覆盖安装并启动，设备 APK 与本地产物 SHA-256 均为 `36ef4d4ec007f644759d68ba8a4706c3d9639c1a58119f9cb1ddffbbc6b832b3`。 | 本轮按用户范围完成台架自动化；后台资源场景使用真实但未启动连接的 controller/sink。未验收真实 iPhone 断线重连、长时实车负载或 CPU／帧时长改善幅度；设备媒体测试使用 debug 测试宿主，release 验证签名安装、启动及相同原生库。复跑方法见[测试指南](TESTING.md#host-lifecycle-device-probe)。 |
| 原生 USB NCM／重连 | 2026-11-13 小米 8 接真实 iPhone，4 次主动拔插、#104 修复后 3 轮应用重启均恢复首帧，另有 156 秒有线采样。CoPlay 首版固定使用 Rust NCM，启动失败释放 USB／tun 并报告错误。2026-11-23 通过 248 项定向 JVM 测试、6 项 Rust NCM 用例、移动端 lint 和 ARM64 release 签名校验。 | 一加 3T 当天留存的 8 份 CoPlay 日志只有无线启动记录。目标 ECARX 固件上的原生有线起播与长时运行仍缺直接记录。 |

### 界面、设置与配件身份

| 范围 | 已有证据 | 当前边界与下一步 |
| --- | --- | --- |
| 投屏快捷控制 | CoPlay 1.0.0 ARM64 release 已覆盖安装到一加 3T，设备 APK 和本地 SHA-256 均为 `917b16968f8d3331f7c3351aa57aa960494fd138029bccc6a8087882dd3aa48a`。45 项定向测试通过，含[半透明底色上的文字对比度、控件尺寸与点击](../app/src/test/kotlin/run/jianyun/coplay/CoPlayLargeControlsTest.kt)及[深浅主题截图](../app/src/test/kotlin/run/jianyun/coplay/CoPlayUiScreenshotsTest.kt)。台架在无线 CarPlay 导航画面上实测了三指下滑、点击 × 关闭和再次打开。 | 753 实车驾驶位可读性待验。 |
| 设置页与车机媒体集成 | CoPlay 1.0.0 ARM64 release 已在一加 3T OP3-Car 覆盖安装，设备包与本地包 SHA-256 均为 `f1bd7cfa81be413679465b2a0eab422464445100ba63dfd834fdd215c4811fed`。已打开设置并核对配对手机控件。166 项定向 JVM 测试及移动端 lint 通过，覆盖深浅色布局、六项分类、返回与搜索、Android 标准模式下 HY 补发默认关闭、手动开启及备份恢复。 | HY 仪表实际显示、ECARX 实车昼夜可读性待验。 |
| 首版设置 | CoPlay 1.0.0 ARM64 release（SHA-256 `4468a5a9c8ea2e51611ad7072818a41cb401067c8ad6356c816668b9f8da3d6c`）已在一加 3T OP3-Car 覆盖安装，设备包哈希一致。真机打开设置后，已核对四种应用启动行为以及默认折叠的 USB 接入选项。148 项定向 JVM 测试通过，覆盖备份往返、多项音视频更改共用一次重连提示、桌面地图开关和启动策略。 | 已连接 iPhone 时确认重连后的音视频效果、ECARX 桌面地图实车显示待验。 |
| 首版设置清理 | CoPlay 1.0.0 ARM64 release 已在一加 3T OP3-Car 覆盖安装，设备与本地 APK 的 SHA-256 均为 `9a8ad20d337fd9b893b23cfb3d2f1566e083e31bbb55fcd1314f82992f42b584`。设置页成功打开并显示连接、显示和音频分类。194 项定向 JVM 测试及移动端 lint 通过，覆盖当前备份字段、分辨率回退、热点选择和仪表地图百分比。 | iPhone 会话内的画面和音频效果、ECARX 桌面与仪表地图实车输出待验。 |
| CoPlay 配件身份 | CoPlay 1.0.0 ARM64 release（SHA-256 `65fe4885c5ace51a8f76f64bc7e2808ee93aa9766740513889948f2a74ab06b5`）已在一加 3T OP3-Car 覆盖安装并启动。JVM 测试核对了有线、无线 iAP2 声明中的 `run.jianyun.coplay` 和四个 HID 名称。一加 3T 上的 [HID](../shared/src/androidTest/kotlin/run/jianyun/coplay/airplay/NativeHidDeviceTest.kt) 与 [车辆识别](../shared/src/androidTest/kotlin/run/jianyun/coplay/transport/NativeVehicleIdentificationDeviceTest.kt) 原生用例共 9 项通过。 | 新序列号前缀 `COPLAY-` 下的既有 iPhone 重连、首次配对、触控、方向盘输入和通话音频待实车验证。 |
| Android 首页展示 | [首页截图测试](../app/src/test/kotlin/run/jianyun/coplay/CoPlayUiScreenshotsTest.kt) 覆盖 Android 9 深浅主题、1920×944／1080、放大字体和连接状态切换。宽屏右栏由导航／媒体与车辆信息按 60∶40 分配高度，窄屏按两行展示车辆指标。胎压按俯视图中的四个物理轮位显示。 | 753 实车上的布局、触控、低油量事件、保养里程与四轮胎压读数待复核。 |

### 音视频、车辆与仪表

| 范围 | 已有证据 | 当前边界与下一步 |
| --- | --- | --- |
| AAudio 关闭 | v149 含 `d16ed0a1` 已在 ECARX／API 28 实车通过：音乐和导航使用 AAudio，正常拆除，未复现 PAUSING flush 错误（[#96 实车审计](https://github.com/jianyun8023/coplay-ecarx/issues/96#issuecomment-6841704520)）。 | 已验证，不因版本变动笼统重开已通过项目。#111 亦已收尾。 |
| Siri、通话、echo 恢复 | 小米 8＋真实 iPhone 已通过 Siri 语音／播放恢复和约 16 秒运营商通话（[#96 勘误](https://github.com/jianyun8023/coplay-ecarx/issues/96#issuecomment-6842219271)）；#111 echo reference 切换已由用户确认收尾。 | 历史通话轨 312 采样帧（48 kHz 约 6.5 ms）保留为观察记录；方控 Siri 属单列场景。 |
| PASCD 车速源／真实 SDK ABI | #101 已接生产；Ultra 车速源、旧日志非零回调、HY 挡位映射及 24 项本地回归（含未 drain 批次清空与 VHAL 重连）已复核，见[车速与挡位复核](benchmarks/vehicle-speed-2026-11-14.md)。SDK 接口已确认 OK。 | 缺当前包非零速度／时间戳／挡位到 PASCD 的实车端到端记录，以及 AdaptAPI／VHAL 真实服务中断恢复。 |
| 视频首包／配置失败交错（#113、#114） | #113 小米 8 16 项设备回归与 300.334 秒会话观察通过；#114 修复旧配置失败误丢新配置唯一首帧并删除 Java MediaCodec 备用循环（v150 实车 18/18 次走原生路径），小米 8 39 项设备自动化通过。 | 未测物理显示延迟、目标 ECARX／API 28 长时间组合及非 ARM64 运行时，不替代后续批次实车验收。 |
| 点击图标后的动画停顿／批量送帧时间戳 | 2026-11-24 在 CoPlay `101dfdad` 工作区修复同批多个 MediaCodec 输入共享时间戳的问题；[时间戳回归](../native/core/src/media/video/pacing.rs)修复前 3 项失败，修复后视频核心 30 项通过。ARM64 原生构建及 JNI 校验通过；OP3-Car／API 28／高通台架的 [12 项启动恢复](../shared/src/androidTest/kotlin/run/jianyun/coplay/media/NativeVideoStartupDeviceTest.kt)和 [3 项原生视频路由](../shared/src/androidTest/kotlin/run/jianyun/coplay/media/NativeVideoRouteDeviceTest.kt)全部通过、无跳过。 | 用户确认 CoPlay 和 DiPlay v154 都有卡顿；DiPlay v154 非平滑视频分支也存在该时间戳路径。本轮修改当前 CoPlay 源码，尚无同一故障时段的 v154 日志与实车修复前后对照，不能据台架通过认定录屏中的所有停顿已消除。 |
| 导航音量键 | 2026-11-14 用户明确确认此项 OK，本地单测覆盖按键配对与路由回退。 | 已收尾，不再列为当前待办。 |
| 双屏／HUD／生命周期 | 历史 v149 实车有 cluster 首帧，#98/#113 台架有双路接收与渲染；HUD／车道与双屏生命周期已由用户确认收尾。 | 原记录覆盖范围保持不变，不追加重复回放。 |
| QTI low-latency 与 v149 观察项 | [#99 v150 实车对照](https://github.com/jianyun8023/coplay-ecarx/issues/99#issuecomment-6872722131)已验证低延迟开关下发／撤销与起播正常，但延迟无可测收益且驱动未回报生效，保持默认关闭。 | #99 08:24 Host 暂停与 3.2 秒到达间隙仅保留观察，不认定当前回归。 |

### 通话、仪表到达条与导航播报

以下三项属于历史 v153+ 范围。对应设备、时序与版本见[平台验证矩阵](ECARX_753_PLATFORM_NOTES.zh-CN.md#7-验证矩阵)。

| 范围 | 已有证据 | 当前边界与下一步 |
| --- | --- | --- |
| [通话挂断](features/voice-controls.md#54-电话接听挂断与声音避让实车已验证)（#127） | 2026-11-18 小米 8 台架记录了先停旧轨、再关麦和恢复音频模式的过程，采样期间零欠载。 | ECARX 753／820A 的挂断听感与媒体恢复待验。历史接打电话与声音避让记录单独保留。 |
| [仪表地图](features/cluster-navigation.md#34-仪表地图与三指飞屏)到达条（#129，`78abe4d5`） | V3 空角定位、24 小时制、日夜跟随和开关切换有单测与渲染预览。 | 目标仪表上的遮挡与可读性待验。双屏生命周期已收尾。 |
| [导航播报](features/media-audio.md#44-导航播报与音量)（#131、#132） | #131 回退 #126 导航音量握手开关。#132 移除试听，默认请求 ECARX 12/20，拒绝时回退 12/1。 | 目标车机两条通路的播报与切换效果待验。导航音量键已收尾。 |

### 原生边界、协议与诊断

| 范围 | 已有证据 | 当前边界与下一步 |
| --- | --- | --- |
| JNI 边界迁移、可移植性与双 crate（2026-11-25） | 全部 598 个 `Java_*` + `JNI_OnLoad` 已迁入 `native/android/src/platform/`；核心 `native/core` 零 `jni_sys`/`target_os`/反向 platform 引用，`tools/hermes/portability/core-portability-allowlist.txt` 已空（72→0）；Z1 边界审计 V1–V6 修复后复审 PASS（`docs/audit/Z1-BOUNDARY-AUDIT.zh-CN.md`）；C1 拆成 `carplay-core`（rlib）+ `carplay-android`（同名 `libcarplay_media.so`），核心依赖闭包无 JNI，`native/platform-smoke` 在清空 Android 环境与独立 target 下证明核心源码/构建/依赖零修改（core 525 项、smoke 11 项）；`cargo tree -p carplay-core` 无 `carplay-android`/`jni-sys`。三分支 ABI 均 598：arm64-v8a、armeabi-v7a、x86_64。host JVM 2119 项 0 失败；architecture 13 组、portability 118 文件 0 违规。签名 ARM64 release 重建并覆盖安装到一加 3T（APK SHA-256 `5a269f9711d59cd721292feea6702df768ed8dcd9493010154b1d2caca1a9a45`，设备包哈希一致，数据保留）。 | **核心独立性是本项验收目标，Linux 专属运行时测试不作为要求**。发布附件（licenses.zip/源码归档/checksums）留给 release workflow 在打 tag 时生成；实车/设备运行时验收（无线 CarPlay、媒体/恢复矩阵）仍后置；§7 审计 7 项【未决】需外部材料。 |
| Rust 工作区与平台适配 | 当前[工作区](../native/Cargo.toml)包含 `carplay-android`、`carplay-core` 和 `nav-vision`。默认成员为 `carplay-core`，Android 产物为 `libcarplay_media.so`。详见[库与构建](architecture/rust-core.md#61-库与构建)。 | `mise run test:core` 无 SDK/NDK 依赖；三个包的主机测试用 `mise run test:rust`，包含 `nav-vision/image-io`。Linux NCM/receiver、非 Android 适配、Android vpipe 和设备验收分别取证，不以目录拆分推定通过。非 Android 适配使用独立的 `native/platform-smoke` workspace／lock，须单独运行 `mise run test:platform-smoke`；CI 结果仍须由实际 workflow 运行确认。 |
| API 28 JNI 与媒体包寿命（2026-11-26） | 一加 3T OP3-Car 保持 1920×1080 横屏，ARM64 和 ARMv7 分别通过 27 项 `:shared` 设备测试，0 失败、0 跳过。包含加密视频接收、缓冲音频收发及关闭、原生音频路由、AAC／MediaCodec、从已释放包装对象保留 JNI 调用期间的包引用。两套原生库 SHA-256 分别为 `25ee2b0260600cdb79faec8d29e9945a53c579bd5d0b7d0540e916d1a07a79f7`、`849088a97d943a4b8f39c5efa52ae9ed583e5798d2ea719ba6d951f59a4fda8f`。x86_64 已构建并比对 JNI 导出。 | x86_64 端上运行、753 实车有线长时运行及厂商服务恢复继续按下方场景验收。 |
| 独立协议样本 | 保留数学参考、旧实现差分及已登记的外部向量；2026-11-17 已为 PairVerify／PairSetup 补齐独立参考完整 transcript 逐字节断言，见[协议样本清单](PROTOCOL_VECTORS.zh-CN.md)。 | 来源为独立参考实现而非第三方抓包；如需第三方互通证据仍需外部发布向量或已知密钥抓包。 |
| 默认模式诊断（#124） | 小米 8 实测包为 `versionCode=150`，交付编号随后升至 151。两轮无线连接、退出导出及短时日志量（约 3.28 KB/min）见[默认模式诊断实测](benchmarks/default-diagnostics-mi8-2026-11-15.md)。 | 实车导航、外部恢复与长时负载下的报告完整性待车测验收。 |
| 架构边界与静态门禁（#128、#130） | 2026-11-19/20 完成 7 项边界修复（具名首帧/采样事件、单点 duck 解释、Lockdown 具名动作与 5-word 长度校验、跨会话按类型屏幕配置准入、隧道接管时发布、16 处 `requireAvailable()` 异常链）并落地 10 条 ast-grep 架构门禁 + detekt/clippy/rustfmt CI 检查；`db508105` 修复 R8 保留原生视频事件回调。 | 主机测试与静态规则全绿；实车/双机交接与长时运行仍需车测补验。 |

当前平台接口与固件验收另见 [ECARX 平台验证矩阵](ECARX_753_PLATFORM_NOTES.zh-CN.md#7-验证矩阵)。新增结果须注明源码／包、环境、场景和未覆盖范围；原始日志、认证资产和设备标识留在本地工作区，不提交仓库。
