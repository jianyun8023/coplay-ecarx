# CoPlay 分支与发布

功能、修复和文档变更以默认分支 `dev` 为基线。用 `git ls-remote --symref origin HEAD` 核对远端默认分支，用 `git status --short --branch` 确认本地分支与未提交改动。

## 检查范围

[Android 检查工作流](../.github/workflows/android.yml)按触发事件选择任务。合并后按提交号查看 `check` 汇总结果及实际执行的任务。

| 触发事件 | 检查范围 |
| --- | --- |
| 拉取请求（含纯文档变更） | 快速检查，覆盖仓库规则、Rust、Kotlin 静态规则、JVM 测试和 ARM64 调试包 |
| 向 `dev`、`coplay` 或 `main` 推送 | 先按变更路径分类。普通文档推送可跳过耗时任务，仍会报告 `check`。需要构建时运行完整检查 |
| 手动运行 Android 检查 | 完整检查，在快速检查基础上增加多 ABI 原生构建、Android Lint、类型感知 Detekt、R8、JNI 校验和覆盖率报告 |

[Hermes 分类规则](../tools/hermes/ci/mod.rs)将许可与随包声明视为构建输入。即使只改了 `NOTICE.md`、`docs/THIRD_PARTY_NOTICES.md` 或 `docs/licenses/` 下的文件，也会触发完整检查。`app/`、`shared/` 和 `native/` 下的 Markdown 同样适用。

## 发布与核对

[应用模块](../app/build.gradle.kts)声明 CoPlay 版本。发布 GitHub Release 时，[发布工作流](../.github/workflows/release.yml)核对标签 `v<versionCode>`，通过产物预检后将文件附到该 Release。手动运行同一工作流只上传 Actions 构建产物。

默认交付 ARM64 APK 和应用内更新清单 `coplay-update.json`。核对来源时查看 `SOURCE-REVISION.txt` 中的提交，校验下载文件时使用 `SHA256SUMS.txt`。详见[构建与产物校验](BUILD.md#github-release-automation)。

[CoPlay 发布页](https://github.com/jianyun8023/coplay-ecarx/releases)与 [DiPlay 历史版本](../CHANGELOG.md)分别编号。
