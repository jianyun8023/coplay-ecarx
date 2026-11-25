# Hermes 仓库治理

从仓库根目录执行 `mise run hermes`。该入口依次运行工作流与工具测试、源码、许可证、架构、可移植性、Detekt 和 Rust lint；任一检查失败即停止。Gradle、APK、设备诊断与发布使用各自的入口。完整命令帮助：`mise exec -- cargo run --quiet --locked --manifest-path tools/hermes/Cargo.toml -- --help`。

| 目录 | 职责 | 入口 |
| --- | --- | --- |
| [architecture](architecture/) | Rust/Kotlin 职责与 JNI 规则、生产包与模块分层、Gradle 编译和运行时依赖图 | `mise run architecture`、`mise run check:android-deps` |
| [portability](portability/) | Rust core 的 AST、Cargo 依赖闭包、Android JNI 导出基线 | `mise run portability`、`mise run native` |
| [quality](quality/) | Detekt 与 Android Lint 变体比较。Rustfmt 和 Clippy 覆盖主 workspace、platform-smoke 和 Hermes | `mise run detekt`、`mise run lint:rust`、`mise run quality:lint-report` |
| [source](source/) | Git 跟踪文件中的凭据和制品，以及商业范围清单与 SPDX 标记的一致性 | `mise run check:public`、`mise run check:licenses` |
| [artifacts](artifacts/) | APK 校验、Rust Android 产物来源回执和 Gradle JNI staging | `mise run check:apk <debug\|public> <abi> <apk>`、`mise run native` |
| [release](release/) | 每个 ABI 的应用内更新清单与纯文本更新说明 | Release workflow |
| [diagnostics](diagnostics/) | Gradle 测试超时及线程诊断、断线自动重连的 logcat 采集 | `mise run test:watchdog`、`mise run collect:logcat` |
| [fixtures](fixtures/) | 可独立复现的配对协议测试向量，只读校验与显式生成 | `mise run test:pair-vectors`、`mise run generate:pair-vectors` |
| [ci](ci/) | 工作流语法、变更分类、Hermes 回归样例 | `mise run check:ci` |

Hermes 的命令通过一个 Rust 工具分派到各自的职责模块。固定语法保留 ast-grep，依赖关系用 Cargo 或 Gradle 的解析结果，APK 规则直接检查文件。Rust AST 能区分常见的导入和局部变量，名称遮蔽、间接别名、宏展开和跨函数行为需要编译器语义或契约测试。 [架构验收条件](../../docs/architecture/rust-core.md#rust-核心可移植性不变量)

分层检查用 Tree-sitter 解析 Kotlin 的包、导入、限定名和类型别名，用 syn 检查 Rust 协议代码对媒体模块的引用。基线按规则、文件和依赖记录已有耦合，扫描仍逐条报告。修复依赖时在同一次改动删除相应基线行。新依赖和失效的基线行都会使 CI 失败。 [分层基线](architecture/layer-baseline.tsv) · [规则说明](../../docs/architecture/rules.md#可执行的架构规则)

常规 PR 始终运行工作流、公开源码和许可证清单检查。纯文档改动跳过 Android 构建；`app/`、`shared/`、`samples/`、`native/` 中的 Markdown 仍视为模块输入，覆盖打包声明、测试资源和原生回执输入。仓库根目录的许可证、NOTICE 与 `docs/licenses/`、第三方声明变动也会触发构建。PR 使用 merge base，push 使用两端差异；无法读取差异时执行构建。许可证检查列出历史例外供复核，新增范围差异会失败。

公开 APK 校验除 ABI、ELF 和凭据外，还逐字节核对 `shared/build.gradle` 中的许可证打包来源：9 份固定材料与 `docs/licenses/dependencies/` 的全部文件。缺失和内容不一致均报出具体资产。`native-inputs` 的 `fingerprint` 接受 `--root`，`stamp` 接受 `--root/--inputs/--abi/--source`，`verify` 接受 `--root/--inputs/--abis`，`stage` 另接受 `--output`；错误子命令参数会被拒绝，`--abis` 使用逗号分隔。

Logcat 的 `--serial` 支持 USB/模拟器序列号和 `host:port`；网络端点使用 `adb connect` 重连，所有设备都须通过 `get-state` 才开始采集。测试 watchdog 使用独立进程会话，超时保存证据并仅清理本次所属进程。两者的回归测试使用模拟进程，不依赖设备。

`test:pair-vectors` 对独立生成结果与已签入文件进行字节比较，缺失或不同即失败，不改写文件。需要更新向量时显式运行 `generate:pair-vectors [目录]` 并审核差异。`mise run test:tooling` 覆盖所有 Rust 工具模块、命令行退出码、临时 Git 仓库、模拟 APK/ADB/Gradle 与配对向量；设备行为、实际 APK、Gradle 解析依赖和远端 workflow 仍需对应入口验证。

`mise run quality:lint-report` 通过一次 Hermes 调用为 app、shared、maphost 分别生成 `build/reports/hermes/*-android-lint.md`。报告保留 XML 路径、Lint 版本、基线提示和原始 severity，汇总未过滤告警并提示版本差异。缺失输入显示为未验证，不计为零；其它模块仍会生成报告。XML 损坏或读取失败会带输入路径报错。自定义双变体比较仍可使用 `lint-report <debug.xml> <release.xml> <report.md>`，该入口要求两份输入完整。

报告不修改基线，也不替代 Lint 门禁。变体覆盖和 CI 产物见 [BUILD](../../docs/BUILD.md#mise-tasks)；核查结论和优先级遵循[问题分级](../../docs/architecture/rules.md#问题分级)。
