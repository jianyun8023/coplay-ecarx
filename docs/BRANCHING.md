# CoPlay 分支与发布

本仓库的默认分支是 `coplay`。功能、修复和文档变更基于这个分支开发。用 `git ls-remote --symref origin HEAD` 可核对远端默认分支及其最新提交。

检查和发布由不同事件触发。当前仓库中的 Android 工作流对 pull request 和手动运行开放，push 过滤器列的是 `main` 和 `dev`。向 `coplay` 推送后，可从提交或流水线记录确认实际检查结果。[Android 检查配置](../.github/workflows/android.yml)

CoPlay 的应用版本由 `:mobile` 声明。仓库附带的 GitHub 发布流程在 Release 发布或手动触发时运行，发布事件会检查标签 `v<versionCode>` 与 APK 内的版本号一致。默认交付 ARM64 包及 `coplay-update.json`。历史 DiPlay 的版本号属于另一条发布线。[应用版本](../mobile/build.gradle.kts) · [发布配置](../.github/workflows/release.yml) · [构建与产物校验](BUILD.md#github-release-automation)
