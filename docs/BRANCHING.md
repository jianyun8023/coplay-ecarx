# CoPlay 分支与发布

本仓库的默认分支是 `dev`。功能、修复和文档变更基于这个分支开发。用 `git ls-remote --symref origin HEAD` 可核对远端默认分支及其最新提交。

[Android 检查](../.github/workflows/android.yml)由拉取请求、向 `dev`、`coplay` 或 `main` 推送以及手动运行触发。拉取请求执行快速检查。`dev` 合并后的代码推送还会执行 Android Lint、类型感知 Detekt、R8 和 JNI 检查。合并后请按提交号确认完整检查结果，详见[构建与验证](BUILD.md#github-release-automation)。

CoPlay 的应用版本由 `:app` 声明。仓库附带的 GitHub 发布流程在 Release 发布或手动触发时运行，发布事件会检查标签 `v<versionCode>` 与 APK 内的版本号一致。默认交付 ARM64 包及 `coplay-update.json`。历史 DiPlay 的版本号属于另一条发布线。[应用版本](../app/build.gradle.kts) · [发布配置](../.github/workflows/release.yml) · [构建与产物校验](BUILD.md#github-release-automation)
