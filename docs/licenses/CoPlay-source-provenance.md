# CoPlay 商业选项的源码范围与来源

更新于 2026-12-02。具体授权条件和完整路径以 [CoPlay-Commercial.txt](CoPlay-Commercial.txt) 为准。本记录解释列入范围的依据，不代替第三方许可，也不为整个应用提供闭源发行许可。

## 已提交的第一批

`fcf0b113582f14e239876b8ad8ee78355da41df5` 记录了 34 个文件的商业选项：22 个经历史复核的本地原创文件，以及 12 个按行为契约编写的实现文件（其中两个是新辅助文件）。本地驾驶舱和控件的 automotive 样式、测量、选择项绘制保留。维护者已确认本地新增 UI 由本人或其有权代表的团队独立编写。

## 后续 12 文件

本次以 `fcf0b113` 为基线核对剩余 12 文件。官方 DiPlay `v0.2.22` 标签指向 `28d6002ba00320f0ba745212160b08759e4f60b9`；本地通过 `50e7ec3a`、`38dd0645` 集成该版本。该快照是外部来源，不能因其进入本地历史而认作本地创作。[官方标签记录](https://api.github.com/repos/shihabal3amri/DiPlay/git/ref/tags/v0.2.22)

下列三个文件保留正文。商业选项针对已核实的本地实现；兼容标识及成员仍保留来源记录。

| 文件 | 本地实现依据 | 兼容来源与排除范围 |
| --- | --- | --- |
| `navigation/Screen.kt` | `6b75f1cb` 新增密封路由类型及两类解码，`660f9cc2` 接入 Activity；内部启动路由源于本地 `bd4fc35f` | 五个外部 Intent 页面值源于上游 `b85e257c`。公开输入兼容不等于重新许可上游入口实现 |
| `ui/home/HomeViewState.kt` | `e9038a19` 新增本地首页字段；`c9d7546e` 新增两个本地缓存；`d72bdc9c` 增加车道缓存及完整网关刷新方法 | `homeCardTitle`、`homeConnectionHint`、`homeLastProblem` 三个可空 TextView 声明分别可追至上游 `19649861`、`4dc1085d`。快照类型和被调组件不在本文件权利范围内 |
| `UsbTakeoverPolicy.kt` | `c365bd70` 新增本地连接设置策略与测试；`d05467de` 改为宿主转发 | 范围限于本地设置桥接及说明，不包含被调用的 Kotlin/JNI/Rust 实现 |

另九个文件由未读取目标当前或历史实现的代理，根据调用方、测试和协调者提供的兼容要求重新声明或实现：

| 文件组 | 保持的契约 | 原来源记录 |
| --- | --- | --- |
| `AppearanceState`、`DiagnosticsViewState`、`SessionViewState` | 观察清理回调、视图句柄、连接状态及默认值 | 旧成员见于上游 `df33f207`、公开根 `3b67c80b`、`799693af`；独立状态容器由本地抽取引入 |
| `SettingsViewState`、`SetupState`、`WindowKeyLearning` | 搜索任务、滚动恢复、引导返回、学习角色及回调；保持每实例任务列表 | 部分成员来自旧 Activity；任务与导轨数据含本地 `4971c39f`、`e9038a19`、`066502e6`；当前引导起点由本地 `46b7e599` 选择 |
| `OverlayState` | 可替换的 USB 操作工厂使用 applicationContext，保持操作和对话框生命周期接口 | 旧工厂表达式与成员见于上游 `8633aae3`；权限操作实现未搬入本文件 |
| `SettingsCategoryPresentation`、`SettingsInformationArchitecture` | 类别/分区枚举、六个入口顺序、分组和资源对应 | 原映射组织及分区注释来自 `2f5ec11e` 等上游提交；当前六类分组与部分标题含本地 `c9b7a529` 改动。旧注释不再使用，图片和字符串资源单独归属 |

协调者曾读取原实现，并提供必要的类型、默认值、资源关联及行为约束。此过程不是经认证的净室实现。兼容声明和直接映射可能与旧实现相同；字段重排、语法差异或相似度降低不构成授权依据。本记录不宣称任何沿用的接口标识是新的原创表达。版权对表达与功能的区分参见 [WIPO 说明](https://www.wipo.int/en/web/copyright/protection)；对具体内容的保护性判断仍取决于适用规则。

## 设置、手机页面和 C 辅助库

以 `c8adc96c` 为基线继续处理了以下实现。实现代理未读取目标旧正文；输入是调用方、现有测试、公开平台接口，以及协调者提供的行为契约。协调者曾读取旧正文并复核行为，例如 I2C 遇到 EINTR 时的重试、热点配置保存和设置滚动恢复。此过程不等于经认证的净室实现，也不以代码差异大小作为权利依据。

| 范围 | 本批处理 | 保持的边界 |
| --- | --- | --- |
| `SettingsPageController.kt`、`SettingsWidgetsController.kt` | 重新实现设置类别、搜索、权限说明和选项控件的协调 | 保留已有本地控件、驾驶舱样式和设置提供者；被调实现各自保留来源 |
| `ConnectionSetupController.kt`、`PageShellRenderer.kt` | 重新实现连接引导、系统设置跳转和页面构建、滚动/焦点恢复 | 继续使用既有连接状态机、热点 API 和首页布局，不重新许可这些依赖 |
| `settings-backup.html`、`settings-code.html` | 根据本地 HTTP 服务、备份编解码和更新入口重新实现手机页面 | 保持下载、导入、诊断、访问码和语言行为，服务端另行归属 |
| 两份 C 与 `Android.mk`、`Application.mk` | 根据 Kotlin JNI 签名及公开 JNI/Linux 接口重新实现热点频率读取和 I2C 传输 | 保留 API 24 和三个 ABI；标准接口、构建声明相同不被主张为新的原创表达 |

六个 C 预编译库均来自本批源码，使用 NDK `28.2.13676358` 的两轮构建逐字一致。ELF、导出符号及模拟系统调用下的真实 Kotlin/JNI 边界已核对；未完成实车复测。当前哈希和构建方式见 [JNI 记录](../../shared/src/main/jniLibs/NOTICE.md)。这些库的替换不改变 Kotlin 调用方或 Rust 接收核心的许可。

## 图形资源

维护者确认当前本地素材使用 ChatGPT 生成。本批保留本地驾驶舱、车辆卡片、胎压图等位图；该确认不追溯覆盖上游历史图片，也不提供第三方商标授权。

旧的 20 个设置图标改用固定于 Google `material-design-icons` 提交 `10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7` 的 Apache-2.0 图形；11 个导航资源名改为已有 Material Symbols 的别名。12 个原有 Material Symbols 路径也逐一对应官方 SVG，仅补充来源。保留 Apache-2.0 全文及 [图标来源声明](dependencies/Material-icons-NOTICE.txt)，这些图形不属于商业源码选项。

`ic_coplay.xml` 是本地 CoPlay 品牌矢量，正文保持不变；新的通知图由该图形转换为白色单色轮廓。两者列入明确的商业选项，保留原 GPL-3.0-only 选项。未引用的测试 PCM、商店图、占位图及两个旧设置图标已删除。`widget_navigation_background.xml` 仅保留矩形、填色、圆角的基本声明并单列记录，不将此记录表述为清理完所有资源或获得商标许可。

## 投影宿主与剩余页面控制器

以 `a250655ca91d74914b988bac55daf53e88172d04` 为基线，继续替换以下 12 个文件。先由审查者从旧实现、调用方和现有测试整理行为、公开声明及界面契约，再交给未读取目标旧正文的实现代理。协调者审查新实现，并补核线程调度、权限状态、可见性、布局及诊断字段等兼容要求。保留现有本地驾驶舱组件、资源和样式；不将改换文件头或文字相似度作为许可依据。

| 范围 | 替换内容 | 保持的边界 |
| --- | --- | --- |
| `CarPlayHostActivity.kt` | 投影宿主的 Activity 生命周期、显示输出、输入、权限协调、等待界面及会话接管 | 继续调用现有会话、连接恢复和媒体 owner，不搬入或重新许可其实现 |
| `AppearanceController.kt`、`InputController.kt`、`OverlayController.kt`、`WheelKeyController.kt` | 外观观察、窗口输入、USB 权限及方向盘设置和学习协调 | 保留已有本地控件与平台服务、学习结果调度和权限分支 |
| `DisplaySettingsController.kt`、`SettingsSections.kt`、`SessionController.kt` | 显示设置、设置分区和连接入口、状态展示 | 持久化、后台会话、连接诊断及硬件操作仍由原有 owner 提供 |
| `AboutUpdateController.kt`、`DiagnosticsController.kt`、`HomePageRenderer.kt`、`AppDialogs.kt` | 关于/更新/备份/身份导入、诊断导出、首页装配和对话框 | 复用本地驾驶舱、控件和服务公开接口，保留现有交互及几何尺寸 |

`HomePageRenderer` 的大量驾驶舱代码本就属于本地实现，但旧热点提示判断仍有上游来源，因此没有直接给整个旧文件换许可。`AppDialogs` 的本地控件样式与旧平台主题包装亦分别核对；其旧独立文件可追至上游 `e9e28411`，该时点根许可为 GPL，不能仅因调用方属于 AGPL 界面而把该文件改标为 AGPL。新 `CarPlayHostActivity` 与 `AppDialogs` 保留 GPL-3.0-only 开源选项，其余十个文件保留 AGPL-3.0-only，并提供明确限定的商业选项。

该过程记录不是经认证的净室实现或整包商业合规结论。必要接口、资源标识和行为兼容仍记录其来源；原历史、归属声明和已授予的开源权利继续保留。`CarPlayBackgroundSession`、`CoPlaySessionService`、共享 `CarPlayController`、独立 I2C/视频 Activity 及接收核心不在此次替换范围。

## Speex C 适配器

以 `0e83b3046948d990135f34f1928abf9ae3956ad1` 为基线独立替换 `shared/src/main/jni/speex_echo.c` 与 `speex_echo.h`。旧 C 适配器可经 `570f12ff` 追到 DiPlay 的 `speex_echo_jni.c`，其正文不能由 SpeexDSP 的宽松许可覆盖。本次实现代理未读取旧目标正文、历史或差异，只使用 SpeexDSP 公共 API/头文件、项目媒体职责规则及审查者提供的功能契约。审查者读取过旧实现，并负责行为与产物对照；该流程不是经认证的净室实现。

新适配器用一个不透明句柄拥有两个 DSP 状态及连续的输入/输出工作区，完整初始化后才返回句柄；分配、第三方构造或配置显式失败均由统一析构回收已取得资源。预处理状态先于它引用的回声状态释放，正常处理复用工作区而不分配堆内存。Rust 既有 `Drop` 继续管理句柄生命周期，Kotlin 既有同步边界继续串行使用，不增加第二套状态、工厂或策略层。

保持三个 C ABI、单声道 PCM16LE 原地处理、参考样本计量、首帧外字节、250 ms 尾部及 -40/-15 dB 抑制；30 ms 对齐仍由 Rust 完成。空指针或短帧在进入 DSP 前返回，保持输入和后续状态。校准参数、公共 ABI 和可观察行为不是本次主张的新原创表达，商业选项仅覆盖新写的这两个路径。SpeexDSP、KISS FFT、Rust capture 及接收核心不在此次商业范围内，原历史与授权继续保留。

新旧适配器在固定 SpeexDSP 下，以 16/24/48 kHz 和 5/10/20 ms 的九种配置各运行 60 个连续非零帧，540 帧输出逐字一致。主机 ASan/UBSan 检查覆盖未对齐 PCM、奇数尾部、无效帧不影响后续状态及适配器资源失败回收；此证据不代表供应商库内部任意 OOM 可恢复，也不等于新的实车回声效果验证。

## bplist 与 RTSP

以 `b21705f04ec5eac64d48eed5ab7d2a858d084c15` 为基线，独立替换以下九个生产路径：

- `native/src/protocols/bplist/mod.rs`、`jni.rs`；
- `native/src/protocols/rtsp/mod.rs`、`jni.rs`；
- `shared/src/main/kotlin/run/jianyun/coplay/airplay/` 下的 `BplistCodec.kt`、`NativeBplist.kt`、`RtspMessage.kt`、`RtspInput.kt`、`NativeRtsp.kt`。

旧 bplist 与 RTSP Rust 实现分别由 `57369165`、`de448386` 等迁移提交承接原 Kotlin 协议实现，不能因为改用 Rust 就视为已脱离上游来源。本次审查者读取旧实现、调用方及测试，把公开接口、字节行为、类型、异常及状态提交边界整理为功能契约。两个实现代理没有读取目标旧正文、历史或差异，也没有读取旧 Kotlin 参考算法；根据契约、非目标消费者接口和公开 JNI 文档编写新实现。审查者另行对照兼容性。此流程不是经认证的净室审查，代码结构差异、文件移动和文字相似度不作为授权依据。

保留 bplist 的对象顺序、整数与日期转换、UTF-16 平台边界、128 层编码深度、32 层解码深度及工作/载荷预算；JNI 同时保留其他协议和媒体 owner 所需的 Java 对象转换与对象身份。RTSP 保留报头/正文限额、宽容解析、ASCII 替换、有序响应、每 reader 的密文/明文残留及同步关闭。必要的公开标识、DTO 声明、标准字节和兼容行为不被主张为本次新表达。

bplist 新编码器在同一输出缓冲中回填对象引用，JNI 用明确的 Wire/Dto 模式共用集合遍历，局部引用随作用域释放；JDK 类和方法仅在一次转换内按需绑定并复用。RTSP 的 `Input::deliver` 将完整请求借给 JNI，整批 DTO 成功物化后才提交明文消费。两者保持原有职责边界，没有新增全局缓存、锁或另一套协议模型。

九个新实现提供 `GPL-3.0-only OR LicenseRef-CoPlay-Commercial`。两个 Rust owner 原有的 12 条 bplist 与 4 条 RTSP 测试移至各自 `tests.rs`，保留测试正文及原 GPL 来源；其中 LIVI 黄金向量继续保留固定版本及署名。旧 Kotlin 参考算法和其他测试亦不纳入商业清单。测试用于检验兼容，不是生产实现来源，也不因独立替换而获得商业重许可。

该批 bplist/RTSP 替换不包含 `ControlCipher`；其后续处理见下一节。其他协议/会话/媒体 owner、平台公共实现、第三方依赖或整个 Rust 接收器不在该批范围。所有旧版本的归属和已授予权利继续保留。

## ControlCipher

以 `66b338c4c774d852c188e1ae3bd6a9af4aec3658` 为基线，独立替换 `native/src/protocols/control_cipher/{mod,jni}.rs` 以及共享 Kotlin 的 `ControlCipher.kt`、`NativeControlCipher.kt`。旧 Rust owner 由 `c5c3952e` 承接 Kotlin 实现，换语言或现有依赖的宽松许可不能替代其来源处理。

审查者读取旧目标、调用方及测试后提供帧格式、API、异常、计数推进和关闭同步契约。两个实现代理未读取旧目标正文、历史、差异或旧 Kotlin 参考算法。核心实现者读过非目标 `protocols::crypto` 的包装 API 与正文；新核心根据契约与 ring 公共 API 独立编写，直接依赖已经声明的 ring，不调用或复制该包装。JNI 直接使用 jni-sys；Kotlin 保留核心可用性检查与既有 RTSP 入口。必要的接口声明、协议字节、nonce 布局和状态行为不被主张为新表达。此流程不是经认证的净室审查，组合接收器不因此获得闭源许可。

Rust owner 独占两方向预绑定密钥与计数，在本次调用的输出缓冲中就地完成 AEAD；只在单帧成功后推进该方向计数。接收不完整帧保持零消费，错误不返回本次部分明文，但此前已成功帧的计数保留。Kotlin 的同一对象 monitor 保护读、写、RTSP 借用和幂等关闭；不增加注册中心、全局锁、策略框架或另一套会话状态。

四个新文件提供 `GPL-3.0-only OR LicenseRef-CoPlay-Commercial`。原有七项 Rust 测试移到 `control_cipher/tests.rs`，仅显式补入测试 fixture 所需依赖，保留原断言、GPL 与 LIVI 向量署名；原 Kotlin 参考及其测试也不在商业清单。`protocols::crypto`、配对、会话及平台其他 owner、ring/jni-sys 自身均保留各自来源和许可，先前版本的授权不撤销。

## crypto与配对

以 `06c3b993f76331ce8dc0f2995ee172edafb04041` 为行为与来源基线，独立替换 16 个生产路径：Rust `crypto/{mod,jni}.rs`、`pair_verify/{mod,jni}.rs`、`pair_setup/{mod,jni,srp}.rs`、`tlv8.rs`；共享 Kotlin 的 `AirPlayCrypto`、`NativeCrypto`、`PairVerify`、`NativePairVerify`、`PairSetup`、`NativePairSetup`、`PairingStore` 与 `AirPlayIdentity`。旧 crypto 和配对核心曾经 `bba5d2c4`、`934fee77` 等提交迁移或扩展，迁移本身不是权利清理依据。

审查者读取旧目标、调用方和测试，整理 API、数学关系、字节行为、异常、部分提交及回调重入契约。crypto 和配对实现代理未读取其分配目标的旧正文、历史、差异或旧 Kotlin 参考算法；使用契约、非目标消费者和公开库 API 编写。crypto 的消费者检索曾命中 `data_stream` 测试中的两处 StreamKey 调用上下文，未读取该测试模块或把旧测试算法作为实现来源。两位实现者此前都把 `AirPlayIdentity` 作为非目标依赖读过，因此该模型另交给未读取其旧实现的代理，按数据类、别名、十六进制及随机身份行为契约实现。协调者与审查者复核最终结果。此来源分工不是经认证的净室审查；必要标识、标准算法、数学常量及兼容行为不被主张为新表达。

crypto 集中提供有确定长度的签名、验签和派生原语，JNI 负责平台数组、范围、字符及异常转换；媒体继续复用预绑定 StreamKey 原地解密，成功不另分配帧缓冲，认证失败清除明文区域并保留标签。DER/raw 转换完整检查结构后再检查整数，保持既有异常顺序。TLV8 显式追踪相邻分片，不把分隔或非连续重复字段误合并。

PairVerify 分离本次协商材料与保留的验证结果，保持失败握手不清空旧结果及 M1 的部分提交顺序。PairSetup 用 `Step::Save` 返回待执行的存储动作，携带本次请求的密钥快照；JNI 在回调期间不持有状态锁或借用，活动原生强引用保证回调重入或 close 后外层 M6 仍可正确结束。Kotlin 只串行管理句柄；延迟创建、关闭与未创建状态用两个私有哨兵表示，没有第二套引用计数。SRP 使用现有 num-bigint，模幂仍为 variable-time；不增加加密依赖、全局注册中心或通用策略框架。身份十六进制明确调用 Kotlin 标准库，不依赖尚未清理的同包工具实现。

16 个新生产文件提供 `GPL-3.0-only OR LicenseRef-CoPlay-Commercial`。原 17 项 Rust 测试移至四个 `tests.rs`，只适配导入、私有状态布局和测试熵注入；保留原断言、GPL 以及 LIVI 署名。三个 SRP/完整握手 fixture 字节不变，旧 Kotlin 参考和其他测试也不在商业清单。固定秘密只由测试代码注入；生产使用系统随机源。保存回调内再次协商新密钥的设备测试补充覆盖外层旧密钥与后续新密钥分别生效。

本批实施期间，设置页会话另将 `cd2186d6` 合入 `coplay`，其 UI、资源和 DESIGN 改动保留，不属于本批加密替换。第三方库仍按现有完整声明分发；`NativeMedia`、MFiSAP/auth_setup、会话、媒体、传输及其他未列出的实现未获得本批商业选项，旧版本的许可与署名继续保留。

## 开机接收器设置

`e2f7edc3` 新增 `BootReceiverSettings.kt` 和 `BootReceiverSettingsTest.kt`，两者在新增时声明 `AGPL-3.0-only OR LicenseRef-CoPlay-Commercial`。设置实现调用 Android 公开 `PackageManager` API 查询和启用本应用的接收器。测试使用 Robolectric 和 Mockito 验证清单默认值、组件状态回读和失败处理。

## 范围边界

完整清单现有 103 个路径，包括 79 个 Kotlin 文件、14 个 Rust 文件、2 个 HTML 页面、3 个 C 文件、1 个 C 头文件、2 个 NDK 构建文件及 2 个本地品牌矢量。该数量只覆盖已逐项处理的清单，不能用于推导整个 UI 或 APK 已脱离上游许可。其他未列入清单的 Kotlin/JNI 调用方、会话 owner、Rust 接收核心和协议移植、厂商声明及其他素材仍需按各自来源处理。不能通过查找不到 AGPL 文件头来认定这些问题消失。

以下两个路径已有双许可 SPDX 头，仍在 [Hermes 例外清单](../../tools/hermes/source/commercial-header-exceptions.txt) 中等待权利复核。

| 路径 | Git 来源 |
| --- | --- |
| `app/src/main/kotlin/run/jianyun/coplay/CarPlayHostSessionFactory.kt` | `a6387cd4` 从投屏宿主的启动流程拆出准备和装配逻辑，当时位于 `mobile` 模块。复核范围包括该提交父版本中的 `CarPlayHostActivity.kt` 对应代码。 |
| `native/android/src/platform/protocols/secure_random.rs` | `ae8b175d` 在原生平台层加入调用 ring `SystemRandom` 的适配器，`96f3595e` 将其移到 Android crate。 |

保留 GPL/AGPL 全文、原项目归属和现有源码交付说明；先前授予的开源使用权不被撤销。商业选项不向第三方自动授予许可，亦不向任何上游贡献者主张权利。
