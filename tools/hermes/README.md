# Hermes 仓库治理

从仓库根目录执行 `mise run hermes`。该入口运行宿主侧检查，Gradle 和 APK 检查使用各自的入口。

| 目录 | 职责 | 入口 |
| --- | --- | --- |
| [architecture](architecture/) | Rust/Kotlin 职责与 JNI 规则、生产包与模块分层、Gradle 编译和运行时依赖图 | `mise run architecture`、`mise run check:android-deps` |
| [portability](portability/) | Rust core 的 AST、Cargo 依赖闭包、Android JNI 导出基线 | `mise run portability`、`mise run native` |
| [quality](quality/) | Detekt 与 Android Lint 变体比较。Rustfmt 和 Clippy 覆盖主 workspace、platform-smoke 和 Hermes | `mise run detekt`、`mise run lint:rust`、`mise run quality:lint-report` |
| [source](source/) | Git 跟踪文件中的凭据和制品，以及商业范围清单与 SPDX 标记的一致性 | `mise run check:public`、`mise run check:licenses` |
| [artifacts](artifacts/) | APK 校验、Rust Android 产物来源回执和 Gradle JNI staging | `mise run check:apk <debug\|public> <abi> <apk>`、`mise run native` |
| [release](release/) | 每个 ABI 的应用内更新清单与纯文本更新说明 | Release workflow |
| [diagnostics](diagnostics/) | Gradle 测试超时及线程诊断、断线自动重连的 logcat 采集 | `mise run test:watchdog`、`mise run collect:logcat` |
| [fixtures](fixtures/) | 可独立复现的配对协议测试向量 | `mise run test:pair-vectors` |
| [ci](ci/) | 工作流语法、变更分类、Hermes 回归样例 | `mise run check:ci` |

Hermes 的命令通过一个 Rust 工具分派到各自的职责模块。固定语法保留 ast-grep，依赖关系用 Cargo 或 Gradle 的解析结果，APK 规则直接检查文件。Rust AST 能区分常见的导入和局部变量，名称遮蔽、间接别名、宏展开和跨函数行为需要编译器语义或契约测试。 [架构验收条件](../../docs/architecture/rust-core.md#rust-核心可移植性不变量)

分层检查用 Tree-sitter 解析 Kotlin 的包、导入、限定名和类型别名，用 syn 检查 Rust 协议代码对媒体模块的引用。基线按规则、文件和依赖记录已有耦合，扫描仍逐条报告。修复依赖时在同一次改动删除相应基线行。新依赖和失效的基线行都会使 CI 失败。 [分层基线](architecture/layer-baseline.tsv) · [规则说明](../../docs/architecture/rules.md#可执行的架构规则)

常规 PR 始终运行工作流、公开源码和许可证清单检查。纯文档改动跳过 Android 构建，打进 APK 的许可证材料变动仍会触发构建。许可证检查列出历史例外供复核，新增范围差异会失败。

`mise run build:check` 生成 app 和 shared 的 Debug、Release Lint XML，`mise run quality:lint-report` 输出基线提示和未过滤规则的数量。报告用于复查变体差异，基线条目是否失效仍按实际代码核对。
