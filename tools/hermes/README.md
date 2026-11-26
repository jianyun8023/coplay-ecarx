# Hermes 仓库治理

从仓库根目录执行 `mise run hermes`。该入口依次运行工作流与工具测试、源码、许可证、架构、可移植性、Detekt 和 Rust lint；任一检查失败即停止。Gradle、APK、设备诊断与发布使用各自的入口。完整命令帮助：`mise exec -- cargo run --quiet --locked --manifest-path tools/hermes/Cargo.toml -- --help`。

| 目录 | 职责 | 入口 |
| --- | --- | --- |
| [architecture](architecture/) | Rust/Kotlin 职责与 JNI 规则、生产分层、Gradle 依赖图与运行时 NOTICE | `mise run architecture`、`mise run check:android-deps` |
| [portability](portability/) | Rust core 的 AST、Cargo 依赖闭包、Android JNI 导出基线 | `mise run portability`、`mise run native` |
| [quality](quality/) | Detekt 与 Android Lint 变体比较。Rustfmt 和 Clippy 覆盖主 workspace、platform-smoke 和 Hermes | `mise run detekt`、`mise run lint:rust`、`mise run quality:lint-report` |
| [source](source/) | Git 跟踪文件中的凭据和制品，以及商业范围清单与 SPDX 标记的一致性 | `mise run check:public`、`mise run check:licenses` |
| [artifacts](artifacts/) | APK 校验、Rust Android 产物来源回执和 Gradle JNI staging | `mise run check:apk <debug\|public> <abi> <apk>`、`mise run native` |
| [release](release/) | 每个 ABI 的应用内更新清单与纯文本更新说明 | Release workflow |
| [diagnostics](diagnostics/) | Gradle 测试超时及线程诊断、断线自动重连的 logcat 采集 | `mise run test:watchdog`、`mise run collect:logcat` |
| [fixtures](fixtures/) | 可独立复现的配对协议测试向量，只读校验与显式生成 | `mise run test:pair-vectors`、`mise run generate:pair-vectors` |
| [ci](ci/) | 工作流语法、变更分类、Hermes 回归样例 | `mise run check:ci` |

Hermes 的命令通过一个 Rust 工具分派到各自的职责模块。固定语法保留 ast-grep，依赖关系用 Cargo 或 Gradle 的解析结果，APK 规则直接检查文件。Rust AST 能区分常见的导入和局部变量，名称遮蔽、间接别名、宏展开和跨函数行为需要编译器语义或契约测试。 [架构验收条件](../../docs/architecture/rust-core.md#rust-核心可移植性不变量)

分层检查用 Tree-sitter 解析 Kotlin 的包、导入、限定名和类型别名，用 syn 检查 Rust 协议代码对媒体模块的引用。唯一的 VPN 桥接依赖仍在报告中列出。新增违规、未获准的基线条目和失效的基线条目均会使 CI 失败。 [分层基线](architecture/layer-baseline.tsv) · [规则说明](../../docs/architecture/rules.md#可执行的架构规则)

常规 PR 始终运行工作流、配对向量、公开源码和许可证清单检查。纯文档改动跳过 Android 构建；`app/`、`shared/`、`samples/`、`native/` 中的 Markdown 仍视为模块输入，覆盖打包声明、测试资源和原生回执输入。仓库根目录的许可证、NOTICE 与 `docs/licenses/`、第三方声明变动也会触发构建。PR 使用 merge base，push 使用两端差异；无法读取差异时执行构建。许可证检查列出历史例外供复核，新增范围差异会失败。

公开 APK 校验除 ABI、ELF 和凭据外，还逐字节核对 `shared/build.gradle` 中的许可证打包来源：9 份固定材料与 `docs/licenses/dependencies/` 的全部文件。缺失和内容不一致均报出具体资产。`native-inputs` 的 `fingerprint` 接受 `--root`，`stamp` 接受 `--root/--inputs/--abi/--source`，`verify` 接受 `--root/--inputs/--abis`，`stage` 另接受 `--output`；错误子命令参数会被拒绝，`--abis` 使用逗号分隔。

Logcat 的 `--serial` 支持 USB/模拟器序列号和 `host:port`；网络端点使用 `adb connect` 重连，所有设备都须通过 `get-state` 才开始采集。测试 watchdog 使用独立进程会话，超时保存证据并仅清理本次所属进程。两者的回归测试使用模拟进程，不依赖设备。

`test:pair-vectors` 对独立生成结果与已签入文件进行字节比较，缺失或不同即失败，不改写文件。需要更新向量时显式运行 `generate:pair-vectors [目录]` 并审核差异。`mise run test:tooling` 覆盖所有 Rust 工具模块、命令行退出码、临时 Git 仓库、模拟 APK/ADB/Gradle 与配对向量；设备行为、实际 APK、Gradle 解析依赖和远端 workflow 仍需对应入口验证。

`mise run quality:lint-report` 为 app、shared、maphost 分别比较 Debug 和 Release，生成 `build/reports/hermes/*-android-lint.md`。报告保留 XML 路径、Lint 版本、基线提示和原始 severity，汇总未过滤告警并提示版本差异。缺失输入显示为未验证，不计为零；其它模块仍会生成报告。XML 损坏或读取失败会带输入路径报错。自定义双变体比较仍可使用 `lint-report <debug.xml> <release.xml> <report.md>`，该入口要求两份输入完整。 [Android Lint 门禁](../../docs/decisions/native-build.zh-CN.md#android-lint-门禁与基线)

报告不修改基线，也不替代 Lint 门禁。变体覆盖和 CI 产物见 [BUILD](../../docs/BUILD.md#mise-tasks)；核查结论和优先级遵循[问题分级](../../docs/architecture/rules.md#问题分级)。

`mise run hermes:audit [任务…]` 顺序执行独立检查，某项失败仍继续，输出 `build/reports/hermes/audit.json` 与逐项日志，保留退出码、耗时、未选任务的 skipped 状态和未能执行的 unverified 状态；最终仍返回失败。默认任务与 `hermes` 相同，可显式选择 Android 依赖、类型分析、基线核对、JNI 或协议向量任务。`passed` 表示该任务的门禁通过；扫描覆盖限制须同时查看对应报告。

架构、Lint、基线核对、类型版 Detekt 和 JNI 报告使用共同的 JSON 发现结构：规则、原始 severity、P0/P1/P2/Info 优先级、分级依据、状态、位置与稳定指纹。自动分析不会认定 P0；未复核的 Lint/Detekt 风险暂列 P2，确定的架构越界和 JNI 签名不一致列 P1，历史耦合、未绑定导出和基线漂移列 P2。优先级不改变已有工具门禁。其它检查保留原始日志和执行结果，不从日志中的 warning 字样推断缺陷等级。

报告记录生成时间、当时的 workspace commit/dirty 状态和输入哈希；导入旧 XML 时，这不是原始扫描的提交证明。Lint 输入损坏会重写 Markdown 和 JSON 为失败状态，缺失输入为未完成，避免复用旧成功报告。`mise run quality:diff <旧.json> <新.json> <差异.json>` 仅在完整性、范围、工具版本和已记录配置一致时输出 `new-in-report`、`existing` 与缺席指纹；不兼容时写出 unverified 并返回失败。行号移动不改变指纹，相同发现的数量仍参与比较。报告新增或缺席不等于缺陷引入或修复。

分层扫描覆盖 `::Constructor` 经通配导入和 typealias 的引用。捕获到 Tree-sitter 的 ERROR 或 missing 节点时，架构门禁返回失败，JSON 标记 incomplete 并保留已识别的边界违规。修复时一并核对语法库覆盖与 Kotlin 编译结果。

`mise run quality:baseline-audit` 使用 build 目录中的空基线运行 app/shared 的 Debug/Release Lint，生成 `lint-full-*.xml` 和 `*-lint-baseline.json`，不修改签入基线。每条基线按规则、消息和路径与各变体完整报告作精确比较，标记 observed-exact、not-observed-exact 或 unverified。Lint 自身还有模糊匹配，因此 not-observed-exact 仅是复核候选；两个变体均完整后才讨论清理。该任务编译和扫描 Android 输入；发现存量告警不阻断，执行或输入失败仍返回失败。

`mise run quality:detekt-typed` 从实际 Kotlin 编译任务取得三个模块 Debug/Release 的源码、类路径与 JVM target，用固定的 Detekt 2.0.0-alpha.6 K2 分析，输出 `detekt-typed.json`、逐变体 Checkstyle XML、SARIF 和日志。`mise run check:detekt-typed` 在同一报告上拦截 [8 条已清理的规则](quality/typed.rs)，Android 与 Release CI 均执行此门禁。`UnsafeCallOnNullableType` 继续随报告复核。`mise run detekt` 使用同版轻量分析，阻断生产源集中的缺陷级规则告警。

`mise run check:jni` 编译 shared Debug/Release 和 `testCore` 的 `NativeVideoTiming`，用 JDK `javap` 描述符双向核对 JVM 声明与 Rust 导出，分别输出 `jni-debug.json`、`jni-release.json`。检查同时核对 Rust 字面量引用的项目类名、`jni_member!` 声明的构造器、方法和字段，以及 `jni_throw_class!` 的异常类名和构造器。C JNI 的 JVM 方法通过现有 C 声明确认归属，ABI 另由 `native:prebuilt` 验证。无 JVM 声明的 Rust 导出作为 P2 报告，导出基线独立约束删除。宿主专用 ncm fixture 不参与 Android 契约。

`mise run check:jni-r8` 构建并验证 Release DEX，使用同次 R8 mapping 定位从接收对象获取的类。直接按名查找的项目类和描述符里的项目类型必须保留原始二进制名称。抽象类和接口的实例方法须声明为 `virtual_method`，检查会跟踪 DEX 中的继承与接口实现，并验证每个具体接收者可以解析的方法。结果写入 `jni-r8.json`。同一工作区刚完成 Release 构建时，使用 `mise run check:jni-r8 --existing` 直接检查产物。构建模式、`check:jni` 和类型版 Detekt 任务均接收追加的 Gradle 参数。

Rust 中的应用和 Android SDK 成员查找须经 `jni_member!` 声明名称和描述符。Java 标准库查找使用 `jni_platform_lookup!`，已登记的底层分发器可访问原始 JNI 函数表。两条 JNI 检查都会扫描这一约束。运行时对象语义由对应契约测试验证。

APK 检查验证包中每个 `.so` 的 ELF class、machine 和共享库类型，并要求存在 `libcarplay_media.so`。`mise run release:preflight <v版本号> <发布目录>` 复用 CI 的签名（API 28）、applicationId、版本/文件名、ABI、公开资产及许可证字节检查，并校验更新清单、mapping/source/licenses 等附件与 SHA256SUMS；同时运行源码、许可证和预编译 JNI 检查。该任务只验证已准备的目录，不签名、不发布。更新清单拒绝不支持/重复的 ABI 与非 `v<versionCode>` 标签。

Logcat 可加 `--duration 秒`、`--max-bytes 字节`，后者限制跨重连累计保存的 logcat 正文字节；状态记录 totalBytes 与 stopReason。停止后仍需回收本次 adb 进程，最多等待既有的 5 秒清理期限。stderr 和状态文件不计入正文限额。
