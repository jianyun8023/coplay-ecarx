# 可执行的架构规则

[返回技术架构](../ARCHITECTURE.zh-CN.md)

在仓库根目录运行 `mise run architecture`。本地与 CI 使用 `mise.toml` 固定的 Rust 和 ast-grep。脚本先运行 ast-grep 规则样例和 Hermes 的路径、依赖样例，再扫描 `app`、`shared` 两个 Android 模块、`native`、`tools`、`scripts` 和根目录的 Gradle Kotlin 脚本。检查输出文件、行号、规则 ID 和修复方向。架构规则不读取基线或豁免文件，任何违规都会使任务失败；必要的例外写在规则的 `ignores` 或匹配条件里，并配合法样例。PR 的 `kotlin_static` 任务运行同一入口，其结果计入 `check`。

## 问题分级

harness 的修改授权遵循 [AGENTS.md](../../AGENTS.md#检查)。核查报告保留工具原始 severity、门禁结果与源码证据，按实际影响给出以下优先级；工具告警等级不直接决定缺陷优先级。

| 优先级 | 依据 | 处理 |
| --- | --- | --- |
| P0 | 已证实的严重安全问题、数据损坏或核心功能广泛不可用 | 立即处理，并保留复现与回归证据 |
| P1 | 已证实的功能、可靠性缺陷或未获豁免的核心架构越界 | 优先修复；说明触发条件、影响与检测覆盖 |
| P2 | 基线漂移、维护债或有具体依据但尚未证实的风险 | 区分已确认事实与待核实假设，安排复核 |
| Info | 等价写法、可读性、风格或可选优化 | 非阻断，不因告警数量升级 |

报告注明提交、变体、工具版本与证据来源；复用旧报告时说明与当前源码的差异。Lint 未匹配基线项可能来自代码删除、路径或分析范围变化，不直接视为已修复；Debug 与 Release 共用基线时须核对双方命中情况。未过滤告警表示当前报告中的发现，只有与前次同口径扫描比较后才能称为新增。既有基线命中表示存量债务仍存在，不代表架构已完全合规。

## 架构规则

| 规则 ID | 拦截的写法 | 修复位置 |
| --- | --- | --- |
| `dp-rust-crate-root` | 在 `native/core/src/lib.rs` 添加业务实现、兼容模块或重导出 | 根文件只声明五个核心模块。实现放入所属模块，调用方使用其路径。 |
| `dp-rust-platform-crate-root` | 在 `native/android/src/lib.rs` 添加业务根别名、重导出或实现 | 根文件只声明 `platform`，适配直接使用 `carplay_core` 的模块路径。 |
| `dp-rust-module-path` | 在 core、Android 或 platform-smoke 源码用 `#[path]` 或条件路径属性指向别处的文件 | 按实际目录声明子模块，使源码位置反映归属。 |
| `dp-rust-protocol-unsafe` | 在 `native/core/src/protocols/` 算法文件中写 `unsafe` 块、函数或实现 | 在 `native/android/src/platform/protocols/` 的 JNI 适配层处理裸指针，算法接收切片或类型化的值；核心不保留 JNI 豁免。 |
| `dp-jni-panic` | 在 `Java_*` 或 `JNI_OnLoad` 函数体直接使用 `panic!`、`todo!`、`unimplemented!`、`expect`、`expect_err`，或对变量及调用结果使用 `unwrap()`。JNI 函数表字段和同步原语的锁中毒路径沿用现有约定。 | 发布构建使用 `panic = "abort"`。按入口契约返回错误或设置 Java 异常。 |
| `dp-jni-helper-abort` | Android Rust 生产适配器及其辅助函数显式调用 `panic!`、`unreachable!`、`todo!`、`unimplemented!` 或运行时断言 | 在边界返回错误或抛 Java 异常。索引、锁中毒及间接调用行为由契约测试验证。 |
| `dp-session-thread` | 在 Rust `session` 中直接引用 `thread::sleep` 或 `thread::spawn` | 状态机返回期限或动作，Android 宿主负责等待和执行。 |
| `dp-receiver-close` | 在音频、缓冲音频或视频接收器中直接引用 `libc::close` | 启动返回零时由 Kotlin 回收 socket FD，启动成功后由 `platform::stream` 释放。 |
| `dp-host-jni` | 在 `app` 生产 Kotlin 中声明 `external fun` | 将绑定放在 `shared` 的对应 owner，宿主调用其 Kotlin 接口。 |
| `dp-core-loader` | 在 `NativeMedia.kt` 以外直接调用 JVM 加载器加载字面量 `"carplay_media"` | 由 `NativeMedia` 缓存加载结果，绑定使用 `requireAvailable()`。 |
| `dp-core-fallback` | 在生产 Kotlin 中引用 `NativeMedia.available`（含 `check`／`require` 断言或保存为状态） | 核心调用统一走 `requireAvailable()`，保留原始加载异常的 cause 链；测试源集的可用性探针不受限，SDK 编解码能力仍由平台判断。 |
| `dp-test-oracle` | 在生产 Kotlin 中导入或直接引用 `org.bouncycastle`、`org.concentus` | 使用生产配对或 Opus 接口，独立参照放在测试源集。 |
| `dp-source-comment-rust`、`dp-source-comment-kotlin`、`dp-source-comment-java`、`dp-source-comment-c`、`dp-source-comment-python`、`dp-source-comment-shell` | 自有源码中的解释性注释，包括 KDoc、Javadoc、rustdoc 和 Python docstring。范围是 `native`、`app/src`、`shared/src`、`tools`、`scripts` 和根目录 Gradle Kotlin 脚本；vendored 的 SpeexDSP 与 Concentus 不检查 | 删除注释，行为依据写入 `docs/decisions/` 对应领域，用法写入 README。允许 SPDX 许可证头、第三方署名（`Copyright`、`Source:`、`License:`）、shebang、`# shellcheck` 指令，以及 `unsafe fn` 上 `clippy::missing_safety_doc` 要求的、以 `/// # Safety` 开头的文档段。XML、Groovy Gradle 和 AIDL 不在 ast-grep 支持范围内，按[注释策略](../DECISIONS.zh-CN.md#注释策略)人工核对。 |
| `dp-rust-parse` | 架构扫描的 Rust 文件无法被 syn 解析 | 架构门禁失败并给出文件和行号。修复语法或核对 syn 支持范围。 |
| `dp-kotlin-parse-incomplete` | Tree-sitter 返回的语法树存在可定位的 ERROR 或 missing 节点 | 架构门禁失败并写出 incomplete 报告。核对语法库覆盖与编译结果。 |
| `dp-jni-signature` | 已编译 JVM native 方法的参数、返回值或 static/instance 接收者与 Rust 或 C 声明不同 | 修复契约 owner；`mise run check:jni` 对比 Debug/Release。`jobject` 校验引用 ABI，具体对象类与引用寿命由适配器和运行测试验证。 |
| `dp-jni-callback` | Rust 查找的类或声明的成员在编译字节码中缺失或签名不匹配 | 核对本地 JNI 调用和 JVM 声明的类名、成员名、描述符及静态性。 |
| `dp-jni-api28` | Rust 声明的 Android SDK 成员与 API 28 桩不符 | 核对应用的最低 SDK 以及 API 调用的降级路径。 |
| `dp-jni-raw-lookup` | 现有分发函数之外直接调用 `GetMethodID`、`GetStaticMethodID` 或 `GetFieldID` | JVM 成员用 `jni_member!` 声明，标准平台类用 `jni_platform_lookup!`，使 `check:jni` 和 `check:jni-r8` 能比对查找目标。 |
| `dp-jni-dynamic-class` | 现有分发器之外的 `FindClass` 使用运行时拼接的名字 | 传入 C 字符串字面量，便于比对编译字节码和 R8 产物。 |
| `dp-jni-r8` | 优化后的 Release DEX 缺少 Rust 查找所需的符号 | 核对 Release 保留规则和查找方式，运行 `mise run check:jni-r8`。此任务同时比对 DEX 与 mapping 的 R8 产物 ID。 |
| `dp-jni-unbound-export` | Rust 导出在当前编译变体没有对应 JVM 声明 | P2 复核存量导出，保留既有导出基线，不能擅自删除 ABI。 |
| `dp-kotlin-package-path` | 生产 Kotlin 的 `package` 与源码根下的目录不符 | 移动文件或更正包声明，使路径反映归属。 |
| `dp-app-adapter-boundary` | 装配和适配器目录之外的生产 Kotlin 直接引用具体适配器 | 在 `app/AppServices` 选型，调用方使用 `port` 契约或接收已装配的依赖。 |
| `dp-app-port-adapter-boundary` | `port` 或 `adapter` 引用装配、页面或导航 | 端口声明契约，适配器实现契约，装配层连接依赖。 |
| `dp-app-shared-ui-boundary` | `ui/components`、`ui/theme`、`ui/tokens` 引用页面、装配或导航 | 通用控件通过参数或回调消费由页面拥有的状态。 |
| `dp-app-ui-token-layer` | `ui/tokens` 引用组件或主题 | 样式值和密度换算由 tokens 提供，组件和主题消费它们。 |
| `dp-app-overlay-home` | `ui/overlay` 引用首页内部实现 | 使用公共视图、主题或由宿主传入的动作。 |
| `dp-app-home-composition` | `ui/home` 直接引用 `AppServices` | 宿主把所需的值、回调或端口传给首页。 |
| `dp-app-settings-composition` | `ui/settings` 直接引用 `AppServices` | 宿主把所需的值、回调或端口传给设置页。 |
| `dp-app-update-host` | `update` 引用主 Activity 或 `AppServices` | 更新协调器接收 Android context 与更新回调，宿主负责导航。 |
| `dp-shared-network-orchestration` | `:shared` 的 `network` 引用 `orchestration` | 网络适配负责执行 Android 动作，通过事件或窄契约与编排交换状态。 |
| `dp-shared-platform-orchestration` | `:shared` 中编排包之外的生产代码引用 `orchestration`，其中网络包由专门规则检查 | 由编排提供下层需要的值或窄契约。这样经由第三个包的依赖也会在进入编排包时被拦截。 |
| `dp-kotlin-shared-internal-fixture` | `:app` 测试或共享 fixture 引用 `testCoreInternal` 的声明 | 可复用契约放在 `testCore`，`testCoreInternal` 由 `:shared` 测试使用。 |
| `dp-rust-protocol-media` | Rust core 的 `protocols` 引用 `media` | 调用方把有类型的媒体能力传给协议层。媒体可以复用 plist 和加密原语。 |
| `dp-rust-protocol-session` | Rust core 的 `protocols` 引用 `session` | 调用方把协议输入传给协议层。 |
| `dp-rust-transport-upper-layer` | Rust core 的 `transport` 引用 `media` 或 `session` | 传输返回可移植的帧与状态，由调用方处理。 |
| `dp-gradle-project-layer` | Android Debug 或 Release 的编译或运行时类路径解析到未允许的工程模块，含传递依赖和 `compileOnly` | `:app` 可依赖 `:shared`。`:shared` 独立于仓库内其他 Android 模块。运行 `mise run check:android-deps`。 |
| `dp-gradle-test-library` | Android Debug 或 Release 的编译或运行时类路径解析到 `org.bouncycastle` 或 Concentus | 独立测试参照只放在测试源集依赖中；源码层面的引用由 `dp-test-oracle` 拦截。运行 `mise run check:android-deps`。 |
| `dp-gradle-runtime-notice` | `:app` 的 Debug 或 Release 外部运行时组件与 NOTICE 的坐标不一致或存在重复 | 核对 Gradle 锁及实际归档许可证。更新 NOTICE 后运行 `mise run check:android-deps`。 |

Kotlin 分层规则按变体检查 `app`、`shared` 两个模块的 `main`、`debug`、`release`，识别显式引用、导入、构造器引用、顶层 `typealias` 链及反射调用里的项目类名常量。反射检查将内部类二进制名中的 `$` 归一化为点号。测试扫描覆盖 `test`、`androidTest`、`testCore`、`testCoreInternal` 和 `testCoreShadows`，其中 `testCoreInternal` 仅索引供可见性检查使用的顶层声明。Rust AST 覆盖分组导入、相对路径和能按表达式解析的宏参数。运行时服务绑定与跨函数行为由对应契约测试验证。新增规则应同时添加违规样例与合法近似写法。 [规则与测试](../../tools/hermes/architecture/)

`CarPlayController` 在服务连接成功时为 `CarPlayVpnService` 绑定网络层的 `VpnAttachmentState` 契约。同一服务实例首次执行 attach 时创建代际状态，重绑沿用该实例的状态。Rust 代际管理继续通过 `orchestration.NativeCarPlayController` 的 JNI 导出访问。
