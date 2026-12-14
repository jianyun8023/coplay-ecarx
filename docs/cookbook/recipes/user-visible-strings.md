# 新增或修改用户可见字符串

- **适用场景**：新增/修改 Android 界面文案、设置项、按钮、提示、对话框文字。
- **前置条件**：无；纯字符串改动不需要设备。
- **影响模块**：`app/`（必要时 `shared/`）。
- **权威文档**：[界面与设置指南](../../agent-guides/UI_AND_SETTINGS.md)、[AGENTS.md](../../../AGENTS.md)。

## 步骤

1. **选择 key**：沿用现有命名前缀。设置项使用 `settings_` 前缀（`SettingsTranslationsTest` 只检查这些 key 的跨语言覆盖）。
2. **默认英文**：在 `app/src/main/res/values/strings.xml` 添加或修改字符串。
3. **简体中文**：同步 `app/src/main/res/values-zh-rCN/strings.xml`。
4. **繁体中文**：同步 `app/src/main/res/values-zh-rTW/strings.xml`。
   - `TraditionalChineseTranslationsTest` 要求所有用户可见 key 与英文 key 集合一致；非用户可见字符串用 `translatable="false"` 排除。
   - 设置项还必须满足 `SettingsTranslationsTest` 的占位符一致性。
5. **占位符**：各语言使用相同的格式参数（如 `%1$s`、`%2$d`）；保持参数编号、类型和使用次数，按译文需要调整带编号参数的位置。
6. **转义**：注意 `&amp;`、`&lt;`、`&gt;`、单引号/双引号、换行 `\n`；不要在 XML 中新增解释性注释（仓库只保留 SPDX、第三方归属和工具指令）。
7. **共享模块**。改动 `shared/` 中的文案时，同步更新对应语言资源。

## 验证

纯字符串改动、且没有 key/占位符/行为/布局变化时，按 [AGENTS.md](../../../AGENTS.md) 只需：

```sh
git diff --check
```

并人工检查内容、引用、语言目录和转义；不运行 Gradle、lint 或 APK 构建。

如果新增/删除 key、改变占位符，或同时改了行为/布局，运行相关翻译测试：

```sh
mise run gradle :app:testDebugUnitTest \
  --tests 'run.jianyun.coplay.SettingsTranslationsTest' \
  --tests 'run.jianyun.coplay.TraditionalChineseTranslationsTest'
```

两个测试应通过。根据测试范围补做人工核对。

| 测试 | 实际检查范围 |
| --- | --- |
| [SettingsTranslationsTest](../../../app/src/test/kotlin/run/jianyun/coplay/SettingsTranslationsTest.kt) | app 默认资源里的 `settings_` 键在各语言目录齐全，编号的字符串和整数占位符集合一致 |
| [TraditionalChineseTranslationsTest](../../../app/src/test/kotlin/run/jianyun/coplay/TraditionalChineseTranslationsTest.kt) | app 和 shared 中可翻译的 `string` 键与繁中一致，格式参数排序后逐项比较，忽略 `%%` 和 `%n` |

这两项测试没有完整覆盖简中非设置文案及 shared 的简中资源。逐项对照英文检查遗漏、参数重复和译意。

## 失败处理

- **缺 key**：补齐 `values-zh-rCN/` 与 `values-zh-rTW/`。仅确实无需翻译的内部常量可在默认资源标记 `translatable="false"`。
- **占位符不一致**：按英文原文修正各语言参数，不要通过改测试绕过。
- 如果测试找不到资源，请通过 Gradle 运行 `:app:testDebugUnitTest`。`SettingsTranslationsTest` 读取 `src/main/res`，`TraditionalChineseTranslationsTest` 还会读取 `../shared`。

## 备注

- 用户可见字符串同时维护默认、简中、繁中三个目录；缺少繁中会被测试拦截。
- 不要为字符串改动顺手调整布局或颜色；界面样式遵循 [首页设计](../../../DESIGN.md) 和 `CoPlayTokens`。
- 文案与实际行为冲突时，先核对调用方和功能分册。行为变更单独确认范围。
