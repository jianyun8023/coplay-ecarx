# SECTION 7：Release 只读审计取证

> **历史审计**　结论限于下述提交和当时可读的产物。文末未决项保留当时缺少的证据。核对其他版本时，按[发布构建](../BUILD.md#build-a-release-apk)确认包身份，并查阅[第三方声明](../THIRD_PARTY_NOTICES.md)及[来源记录](../licenses/CoPlay-source-provenance.md)。

审计日期：2026-11-24（Asia/Singapore）。仓库：`coplay-ecarx` 本地检出；分支：`coplay`；主要取证基线（开始读取时 HEAD）：`35fd40904dbbeab9c7472a8d3f48e12861370df4`。下文“当前 HEAD”均指该取证基线，避免与并发提交混淆。

本次唯一写入为本文件。未修改代码、依赖、许可证正文、构建配置或 `docs/TESTING.md`；未运行 Gradle、构建、测试、依赖解析、联网请求或 Git 写命令。证据来自当前文件、只读 Git 历史及审计前已有的本地构建产物。下文命令以仓库根目录为工作目录；“后续取证”命令均未执行。

审计开始时已有 ` M docs/TESTING.md`；其 SHA-256 在审计中复核仍为 `56d98fb8a238c6d2e9c678341f6fa8b4c8c849f2f879f28be4c9c0c4c1e98f8a`。过程中另观察到其他会话修改媒体指南及 AAudio/AAC/renderer 的 Rust JNI 边界。文档复核时 HEAD 已推进为 `9a0ab37655e203752056d94a8c17ded2aa993580`；只读 `git diff --name-only 35fd40904dbbeab9c7472a8d3f48e12861370df4 9a0ab37655e203752056d94a8c17ded2aa993580` 仅列 portability allowlist、MEDIA 指南及 AAudio/platform 文件，未改变本次 AIDL、资源、notices、Gradle 声明证据。这些不是本次审计所写或提交；本记录不是整个工作区的原子快照。

## 取证口径

| 层次 | 本文含义 | 不能据此推出的结论 |
| --- | --- | --- |
| 当前生产输入 | `main` 源码/资源及所有 variant 注册的生成输入，沿 `:mobile → :shared` 依赖核对 | 每个类、方法、资源都在优化后的 APK 中保留 |
| 当前测试输入 | `test`、`testCore`、`testCoreInternal`、`testCoreShadows`、`androidTest` 或 Rust `#[cfg(test)]` | 属于 release runtime；`androidTest` 的测试 APK也不等于应用 release APK |
| 仓库文档/历史 | 当前非打包目录，或仅能从旧 Git 提交取回的文件 | 已随当前 APK 分发 |
| 既有构建产物 | 当前磁盘上的 generated Java、mapping、APK | 已证明由上述 HEAD 和当前未提交文件构建 |
| 【未决】 | 本地证据不足、未执行解析，或缺少来源/授权材料 | 已确认侵权、已获得授权、或已完成发布验收 |

核心构建证据：`settings.gradle.kts:23–26` 注册 `mobile/shared/maphost`；`mobile/build.gradle.kts:119` 为 `implementation(project(":shared"))`；`build.gradle.kts:8–15` 对 application release 开启 optimization。`samples/maphost/build.gradle.kts:1–24` 是独立示例 application，未声明对 shared 的依赖，不应将 mobile 清单直接套用到它。

## A. Geely AIDL 接口

### A.1 文件清单与发布边界

“两套”在当前源码树中的实际结果是**同一包内两个接口文件**，不是两套 main/test 副本。普通检索及包含隐藏/忽略文件、排除 Git/缓存/构建输出的复核均得到以下两个路径；未找到 test AIDL。

```sh
rg --files -g '*.aidl' -g '!**/build/**' -g '!.gradle-home/**' -g '!**/.gradle/**'
rg --files --hidden --no-ignore -g '*.aidl' -g '!**/.git/**' \
  -g '!.gradle-home/**' -g '!**/.gradle/**' -g '!**/build/**' -g '!**/target/**'
```

```text
shared/src/main/aidl/com/geely/lib/oneosapi/input/IInputManager.aidl
shared/src/main/aidl/com/geely/lib/oneosapi/input/IInputListener.aidl
```

| 接口全名 / Java 包 | 声明与源码集 | 实现、调用点 | release 边界 |
| --- | --- | --- | --- |
| `com.geely.lib.oneosapi.input.IInputManager`；Java 包 `com.geely.lib.oneosapi.input` | `shared/src/main/aidl/com/geely/lib/oneosapi/input/IInputManager.aidl:1–12`，`main`；首行标明从车机服务逆向得到，并要求 transaction 顺序匹配 | `mobile/src/main/kotlin/run/jianyun/coplay/GeelyWheelKeys.kt:11–12,44,94,122` 导入、通过 `Stub.asInterface(service)` 取得代理、注册监听；`:65` 注销 | **生产运行时代码输入，不是 `compileOnly`**。`shared/build.gradle:54–56` 开启 AIDL，mobile implementation 引用 shared。`.aidl` 是生成输入，不代表原始文本直接作为 APK asset；生成接口/Binder 代理及可达逻辑进入 release 编译/优化链 |
| `com.geely.lib.oneosapi.input.IInputListener`；Java 包同上 | `shared/src/main/aidl/com/geely/lib/oneosapi/input/IInputListener.aidl:1–11`，`main` | `GeelyWheelKeys.kt:95–109` 本地匿名对象继承 `IInputListener.Stub`，实现六个回调；`:122` 把它交给厂商服务 | 本地回调 Binder 属生产逻辑；生成类名/独立类是否最终保留受优化影响，不能把 `Stub` 一词解释成“仅编译期厂商 JAR” |

### A.2 方法与 transaction 顺序（两个接口分别编号）

以下 `FIRST+n` 指 `android.os.IBinder.FIRST_CALL_TRANSACTION + n`。AIDL 本身未写显式 transaction ID；顺序由声明及已有生成 Java 相互佐证。为避免把框架常量假设当作本次外部文档核验，使用偏移表达式作为取证值。

| 接口 | 声明序号 | 方法签名 | transaction | 声明行 / 已有 release 生成 Java 行 |
| --- | --- | --- | --- | --- |
| IInputManager | 1 | `boolean interceptKeyCode(int keyCode, String packageName)` | `FIRST+0` | `.aidl:7` / `.java:240` |
| IInputManager | 2 | `boolean releaseKeyCode(int keyCode, String packageName)` | `FIRST+1` | `.aidl:8` / `.java:241` |
| IInputManager | 3 | `void registerListener(IInputListener listener, String packageName, in int[] keyCodes)` | `FIRST+2` | `.aidl:9` / `.java:242` |
| IInputManager | 4 | `void unregisterListener(IInputListener listener, String packageName)` | `FIRST+3` | `.aidl:10` / `.java:243` |
| IInputManager | 5 | `int getControlIndex()` | `FIRST+4` | `.aidl:11` / `.java:244` |
| IInputListener | 1 | `void onKeyCodeEvent(int keyCode, int event, int softKeyFunction)` | `FIRST+0` | `.aidl:5` / `.java:260` |
| IInputListener | 2 | `void onShortClick(int keyCode, int softKeyFunction)` | `FIRST+1` | `.aidl:6` / `.java:261` |
| IInputListener | 3 | `void onHoldingPressStarted(int keyCode, int softKeyFunction)` | `FIRST+2` | `.aidl:7` / `.java:262` |
| IInputListener | 4 | `void onHoldingPressStopped(int keyCode, int softKeyFunction)` | `FIRST+3` | `.aidl:8` / `.java:263` |
| IInputListener | 5 | `void onLongPressTriggered(int keyCode, int softKeyFunction)` | `FIRST+4` | `.aidl:9` / `.java:264` |
| IInputListener | 6 | `void onDoubleClick(int keyCode, int softKeyFunction)` | `FIRST+5` | `.aidl:10` / `.java:265` |

表中生成文件的完整前缀是 `shared/build/generated/aidl_source_output_dir/release/out/com/geely/lib/oneosapi/input/`，文件名分别为 `IInputManager.java`、`IInputListener.java`。它们是审计前已有的构建中间产物，不是第二套受版本管理的 AIDL。取证命令与片段：

```sh
rg -n 'TRANSACTION_.*=' shared/build/generated/aidl_source_output_dir/release/out/com/geely/lib/oneosapi/input/IInputManager.java shared/build/generated/aidl_source_output_dir/release/out/com/geely/lib/oneosapi/input/IInputListener.java
```

```text
IInputManager.java:240: static final int TRANSACTION_interceptKeyCode = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
IInputManager.java:244: static final int TRANSACTION_getControlIndex = (android.os.IBinder.FIRST_CALL_TRANSACTION + 4);
IInputListener.java:260: static final int TRANSACTION_onKeyCodeEvent = (android.os.IBinder.FIRST_CALL_TRANSACTION + 0);
IInputListener.java:265: static final int TRANSACTION_onDoubleClick = (android.os.IBinder.FIRST_CALL_TRANSACTION + 5);
```

### A.3 声明、stub、厂商实现和本地封装分别记录

| 对象 | 证据 | 所属边界与判断 |
| --- | --- | --- |
| 两个 AIDL 声明 | 上表；`docs/THIRD_PARTY_NOTICES.md:139–141` 专门说明 reverse-engineered Binder declarations | 仓库保留的接口签名，不能等同厂商服务实现。文件未提供独立厂商再分发授权证明；来源固件版本、原始提取材料及权利依据【未决 A-1】 |
| AIDL 生成 `Default` / `Stub` / `Proxy` | 生成 `IInputManager.java:1–10,12–39,51–60` 标明 auto-generated，Default 返回默认值，Stub/Proxy 实现 Binder 桥接 | 生成的传输代码，不是厂商功能实现；实际 APK 可内联、合并或删除部分生成类 |
| 厂商服务 `com.geely.inputservice.InputService` | `GeelyWheelKeys.kt:36–37,76–79` 显式绑定外部组件；`docs/ECARX_753_PLATFORM_NOTES.zh-CN.md:70` 记载车机接口观察 | 车机固件运行时服务；本次源码检索未见它的实现进入项目。平台笔记是既有观察记录，本次未读取车机固件或做车机实验 |
| 本地封装 `run.jianyun.coplay.GeelyWheelKeys` | `GeelyWheelKeys.kt:34–161`；`CarPlayMediaSession.kt:205,235`；`CarPlayHostActivity.kt:1289,1334`（两者均位于 `mobile/src/main/kotlin/run/jianyun/coplay/`） | 负责绑定、注册、注销及转发短按/长按；属于 production main。当前封装未调用 manager 的 intercept/release/getControlIndex，不能因此改变它们的声明顺序 |
| ECARX AdaptAPI 反射适配 | `shared/src/main/kotlin/run/jianyun/coplay/hud/EcarxSwKeyIntercept.kt:14–25,81–93` | `com.ecarx.xui.adaptapi.input.Input/IKeyCallback` 是另一条反射路径，不能当成 Geely AIDL 第二套声明 |
| ECARX endpoint fixture | `shared/src/test/kotlin/com/ecarx/xui/adaptapi/input/Input.kt:1–39`；`shared/src/test/java/com/ecarx/xui/adaptapi/diminteraction/FixtureLog.java:10–17` | 当前测试源码，含本地记录/模拟行为；不是厂商服务。不是 main，也不是 `compileOnly` 生产桩 |
| 外部 AdaptAPI ABI 校验 JAR | `shared/build.gradle:60–69`；`shared/src/test/kotlin/run/jianyun/coplay/hud/EcarxAdaptapiAbiTest.kt:13–34` | 可选测试输入，通过系统属性和 URLClassLoader 读取。未配置时测试跳过；当前构建没有 vendor `compileOnly` JAR 依赖。历史编译 JAR 与当前可选测试输入应分开 |

### A.4 已有 release APK 佐证（不是当前提交发布验收）

本地文件：`mobile/build/outputs/apk/release/CoPlay-v1-arm64-v8a-release.apk`。SHA-256：`4b5db2afad08289cc9177fb0bd20a9ae8f2a471c10e2f96f8f249e096a62bd4e`。同目录 `output-metadata.json:7–21` 记录 applicationId `run.jianyun.coplay`、variant `release`、ABI `arm64-v8a`、versionName `1.0.0`，没有源码提交绑定信息。

```sh
unzip -p mobile/build/outputs/apk/release/CoPlay-v1-arm64-v8a-release.apk classes.dex | strings | rg 'com[./]geely[./]lib[./]oneosapi|GeelyWheelKeys'
```

```text
Lcom/geely/lib/oneosapi/input/IInputManager$Stub$Proxy;
Lcom/geely/lib/oneosapi/input/IInputManager$Stub;
Lcom/geely/lib/oneosapi/input/IInputManager;
Lrun/jianyun/coplay/GeelyWheelKeys$connection$1$onServiceConnected$registered$1;
com.geely.lib.oneosapi.input.IInputListener
```

以上为字符串命中的关键片段，不把 DEX 字符串出现单独当成类定义证明。已有 `mobile/build/outputs/mapping/release/mapping.txt:167331–167337` 另显示 listener Stub 被标成 `R8$$REMOVED$$CLASS$$231`，manager/Stub/Proxy 有映射；`:236688` 有本地回调类映射。这支持“优化后的形态不同于源码声明”，不能声称两个 Stub 必然以独立同名类完整存在。当前 HEAD 对应的实际发布包、mapping 与构建记录的一致性【未决 A-2】。

## B. 资源与第三方 notices

### B.1 APK 许可文本通路

| 输入 | 包内位置 / 使用点 | 结论 |
| --- | --- | --- |
| `LICENSE`、`NOTICE.md`、`docs/THIRD_PARTY_NOTICES.md`、AGPL/商业选项文本、`docs/licenses/dependencies/` 全目录、`docs/licenses/SOURCE.txt`、SpeexDSP COPYING、Concentus LICENSE、native NOTICE | `shared/build.gradle:15–29` 复制到生成目录的 `licenses/`，`:83–85` 为**所有 variant**注册 assets；`mobile/build.gradle.kts:119` 消费 shared | 配置将这些文本送入 release APK 的 `assets/licenses/`。文档被复制不代表文档提及的所有源码/素材都被复制 |
| 包内许可 UI | `mobile/src/main/kotlin/run/jianyun/coplay/AboutUpdateController.kt:126–142` 使用 `assets.list("licenses")` 和 `assets.open("licenses/$name")` | 离线读取实际 assets；不是只展示在线链接 |
| 已有 APK | `unzip -Z1` 列出 20 个 `assets/licenses/` 文件，包括 Material/JVM/BC/Concentus notices | 已有包可证这 20 个文件存在；未对一个新的当前 HEAD release 重新构建或验收 |

已有 APK 中 `assets/licenses/THIRD_PARTY_NOTICES.md` 与当前 `docs/THIRD_PARTY_NOTICES.md` 的 SHA-256 均为 `31cc6ba54ee534583229c284056b258cd1640e204637d0800cbed01e38bd2391`。这只证明该文本相同，不证明整个 APK 与 HEAD 对应。

### B.2 图标、位图与 Material 组件逐项对应

清单命令：`rg --files mobile/src/main/res -g 'ic_*.xml'` 得到 **85 个文件**（包含 adaptive-icon XML，不全是 VectorDrawable）；`rg --files mobile/src/main/res -g '*.png' -g '*.webp'` 得到 **31 个位图文件**。以下分别列来源与发布输入，未把不同来源统一归为 Material 或 ChatGPT。

| 项目 / 当前路径 | notices 对应 | 源集、引用证据与发布边界 | 覆盖判断 |
| --- | --- | --- | --- |
| 32 个 Material 图标：`mobile/src/main/res/drawable/ic_dp_*.xml` 中明确带来源的 20 个、`ic_turn_card_*.xml` 12 个 | `docs/THIRD_PARTY_NOTICES.md:119–122`；`docs/licenses/dependencies/Material-icons-NOTICE.txt:1–46`；Apache 全文 `docs/licenses/dependencies/Apache-2.0.txt` | main 资源。代表 `ic_dp_about.xml:3–5` 写明 Apache、Google URL、固定 revision 和转换说明 | notice 32 个名称与 32 个带 `Source: Google Material` 文件完全相等，未发现这组名称缺口/多余条目；未联网比对上游原始 SVG 字节 |
| `mobile/src/main/res/values/maneuver_drawables.xml:4–14` 的 11 个 `ic_maneuver_*` | Material notice `:11–12` 明确说明 alias | main 中引用对应 `ic_turn_card_*` | 不是另一套独立图像，不应重复计为 11 个新增第三方素材 |
| `ic_coplay.xml`、`ic_coplay_notification.xml`、`ic_coplay_launcher_foreground.xml`（drawable），以及 `drawable-v26/ic_coplay.xml`：4 个 | `THIRD_PARTY_NOTICES.md:110–117` | `mobile/src/main/AndroidManifest.xml:66,69` 引用 launcher；adaptive 文件 `:2–4` 引用 foreground；普通品牌/通知向量的声明见各文件开头 | notices 记录本地品牌与派生关系，明确商业选项仅覆盖两个具名向量，不能扩展至全部 launcher 文件 |
| `drawable/ic_cp_*.xml`：29 个；`drawable/ic_home_*.xml`：8 个；`drawable/ic_vehicle_{confirmation,top}.xml`：2 个 | UI 总述 `THIRD_PARTY_NOTICES.md:56–108`，当前 cockpit/vehicle artwork 来源陈述 `:123–125` | main。例 `ic_cp_clock.xml:1–6`、`ic_home_phone.xml:1–13` 有几何路径但没有逐文件来源/许可说明；这 39 个文件未命中 Material/Copyright/SPDX 字段 | 不能凭相似外观、目录或本地提交认定原创，也不能自动套用 32 个 Material 图标的 notice；逐文件来源映射【未决 B-1】 |
| `drawable/ic_settings_{phone,wifi,hotspot,network,plus}.xml`：5 个 | `THIRD_PARTY_NOTICES.md` 没有这五个文件的具名来源项 | `ic_settings_phone.xml:2–5` 写 asset pack v2；`docs/agent-guides/UI_AND_SETTINGS.md:55`、`DESIGN.md:177` 明确由用户提供素材包的 SVG 转换 | “用户提供”可证，不能据此证明第三方授权或将其归入 Google Material。原包文件与权利说明【未决 B-1】 |
| `drawable/ic_dp_{disconnect,media_next,media_pause,media_play,media_prev}.xml`：5 个 | 不在 Material notice 32 项中；文件本身无来源声明 | main 资源。媒体向量各文件 `:8` 有路径；`ic_dp_disconnect.xml:4–7` 为描边图形。检索当前 Kotlin/Java 调用未找到这些资源名 | 疑似来源追踪缺口；若确属第三方需另对应 notice。未引用不等于不在源集，也不能在未查资源表前断言 release 保留或删除。【未决 B-1、A-2】 |
| `drawable-nodpi/art_home_*.webp`：21 个；`drawable-mdpi/art_home_soft_shadow.9.png`：1 个 | `THIRD_PARTY_NOTICES.md:123–125` 记录维护者确认当前本地 cockpit/vehicle artwork 由 ChatGPT 生成，同时排除历史素材及商标授权 | `ui/components/CoPlayArtwork.kt:29,83–96,120,135–143` 引用 scenery/shadow/grain/edge/ambient/car/lighting；`ui/home/NavigationCard.kt:515` 引用 map；`ui/components/CockpitVisualViews.kt:679,696` 引用 album。以上 Kotlin 路径均在 `mobile/src/main/kotlin/run/jianyun/coplay/` | main 生产资源，不是历史附件。来源陈述有覆盖，但未附逐文件生成记录/原输入对应；不得扩大至所有旧图片。【未决 B-2】 |
| `drawable-nodpi/widget_factory_map_{dark,light}.webp`：2 个 | 没有具名第三方项；`mobile/src/main/res/values/widget_large.xml:12–13` 说明同一 CoPlay route illustration 的配色派生 | `values/widget_large.xml:13`、`values-night/widget_large.xml:10` alias；`NavigationWidget.kt:168` 引用（位于 mobile main Kotlin 包） | main 中现用资源；名称含 factory 不证明来自厂商。原图到派生图的材料【未决 B-2】 |
| `widget_navigation_{half,large}_preview.png`：默认、`zh-rCN`、`zh-rTW` 三组，共 6 个 | 没有逐文件素材/截图清单；UI 与当前 artwork 总述仅作背景 | `mobile/src/main/res/drawable-nodpi/`、`drawable-zh-rCN-nodpi/`、`drawable-zh-rTW-nodpi/`；`res/xml/navigation_widget_half_info.xml:7`、`navigation_widget_large_info.xml:7` 引用 `previewImage` | **放在 main 的组件预览资源**，不能因是“示例/预览”而认定 test-only。组合截图的源图和字体/图像来源映射【未决 B-2】 |
| `mobile/src/main/res/raw/ic_car_home.png`：1 个 | 当前 icon 一节说明 CoPlay 品牌和旧 `ic_carplay.png`，未具名覆盖此 PNG | `CarPlayHostSessionFactory.kt:220` 读取后作为 AirPlay 图标；`DisplaySettingsController.kt:200` 用作 fallback（同属 mobile main Kotlin 包） | **当前生产输入且有运行时调用**。`git log --follow` 可追至 2026-09-26，不能直接归到当前 ChatGPT cockpit 生成声明。原始图像、后续修改及权利依据【未决 B-2】 |
| `drawable/art_home_connection_{brand,connecting,mfi_required,waiting}.xml` | 当前 UI/artwork 总述，未列独立来源映射 | `mobile/src/main/kotlin/run/jianyun/coplay/SessionController.kt:328–333` 按连接状态引用；这 4 个不属于上述 `ic_*.xml` 计数 | main 生产输入；逐文件来源材料并入【未决 B-1】 |
| Material **组件库** `com.google.android.material:material` | `THIRD_PARTY_NOTICES.md:147`；`JVM-runtime-NOTICES.txt:92` 为 1.12.0 / Apache-2.0；Apache 全文随包 | `mobile/build.gradle.kts:125` 为 implementation；`mobile/src/main/res/layout/overlay_picture_panel.xml:2,230,240` 用 MaterialCardView/MaterialButton；`res/values/themes.xml:35` 用 Material3 theme | AAR 代码/资源是 release 依赖输入，与手工转换的 Material Symbols 图标分开；不能用 icon notice 代替组件依赖 notices |

Material 清单一致性证据（`diff` 无输出，退出码 0）：

```sh
awk '/^ic_/ {print $1}' docs/licenses/dependencies/Material-icons-NOTICE.txt | wc -l
# 32
rg -l 'Source: Google Material' mobile/src/main/res/drawable | wc -l
# 32
diff -u \
  <(awk '/^ic_/ {print $1}' docs/licenses/dependencies/Material-icons-NOTICE.txt | sort) \
  <(rg -l 'Source: Google Material' mobile/src/main/res/drawable | sed 's|.*/||; s/\.xml$//' | sort)
```

这项检查证明**当前文件声明与 notice 名称一一对应**，没有证明全部 85 个 `ic_*.xml` 都来自该上游，也没有对原始 SVG 进行网络校验。31 个位图的精确文件清单可用上面的 `rg --files` 重现；二进制文件无自然文本行号，因此以文件路径、调用行及历史提交作证。

### B.3 BC、Concentus、LIVI、vendor fixtures 与历史材料分别记录

| 对象 | 当前实物和配置证据 | 是否属于 release 输入 | notices 覆盖 / 差异 |
| --- | --- | --- | --- |
| Bouncy Castle 库与独立 oracle | `gradle/libs.versions.toml:11,26` 定义 1.79；`gradle/native-core-tests.gradle:31–34` 仅添加 testImplementation/shared androidTestImplementation；`shared/src/testCore/kotlin/run/jianyun/coplay/airplay/BouncyCryptoOracle.kt:5–18` 导入 BC | **库和 oracle 不是应用 release runtime**；androidTest 可含测试依赖 | `THIRD_PARTY_NOTICES.md:153,160–162` 区分测试；`docs/licenses/dependencies/Bouncy-Castle-LICENSE.txt` 因整目录复制而会进入 APK 的许可证文本。文本存在不证明 BC 类存在 |
| Concentus Java port | `shared/src/testCore/java/org/concentus/README.md:3–12` 固定源提交 `3885c4e46513ef0fc81fca100189e54f1714c6ca`；`gradle/native-core-tests.gradle:20–29` 只接入 test/androidTest | **Concentus 源码不进入应用 release**；当前仓库仍保留测试 oracle，不是仅 Git 历史 | `THIRD_PARTY_NOTICES.md:188–190` 对应；`shared/build.gradle:27` 特意复制其 LICENSE 为 `Concentus-LICENSE.txt`。这是比运行时清单更宽的许可包，不据此判定错误或删减 |
| LIVI bplist / ControlCipher / PairVerify / SRP 向量 | `native/src/protocols/bplist/tests.rs:1–5,60`；`control_cipher/tests.rs:1–12`；`pair_verify/tests.rs:1–4,87`；`pair_setup/srp/tests.rs:1–10` | Rust 测试：对应 `bplist/mod.rs:4–5`、`control_cipher/mod.rs:5–6`、`pair_verify/mod.rs:147–148`、`pair_setup/srp.rs:132–133` 均由 `#[cfg(test)]` 控制，不因路径在 `native/src` 就进入 release | `THIRD_PARTY_NOTICES.md:13–15,24–26,35–38,48–51` 保留来源、固定 revision 与测试范围。测试排除不抹除生产核心各自的来源/许可 |
| LIVI HID wire vector | `native/src/vehicle/hid.rs:118–127` 的测试模块、固定 revision；生产 descriptor/report 实现在同一文件其他部分 | **向量断言仅测试**；生产 HID 是另一对象，不能把整个文件都称 test-only | `THIRD_PARTY_NOTICES.md:15` 明确区分 HID 实现和 retained test references |
| Kotlin bplist / pairing fixtures | `shared/src/test/kotlin/run/jianyun/coplay/airplay/BplistCodecContractTest.kt:124`；`shared/src/test/resources/pairsetup-srp-golden.properties:1–4`；Rust `pair_setup/srp/tests.rs:8–10` 读取后者 | test 源集 / Rust test-only include；未见配置将这些 resources 接入 main assets | SRP 文件区分 LIVI N/group、salt/b 与本地生成 A/S/K/M1/M2，不能称作 LIVI 完整握手 transcript；`THIRD_PARTY_NOTICES.md:48–51` 对应 |
| ECARX/Android vendor fixtures | `shared/src/test/{java,kotlin}/com/ecarx/`；`shared/src/test/java/android/{car,cevt}/`；`mobile/src/test/kotlin/com/ecarx/xui/adaptapi/audio/audiofx/Audio.kt` | 当前单元测试代码，不是生产 main；未找到将这些目录提升为 main 的配置 | `THIRD_PARTY_NOTICES.md:130–132` 覆盖 endpoint fixtures。`shared/src/test/java/com/ecarx/sdk/policy/PolicyAPI.java:8–16` 明确为 recovered GKUI contract 的本地测试实现，不能误称“所有 policy 声明都已从当前仓库消失” |
| 旧 vendor 编译 JAR、`sdk/ecarx-policy` 模块 | `git log --diff-filter=D` 命中 `1968dd8490e8d28f30d0964c6c69e32e11fd78ef`；当前 settings 仅三个模块；main 中没有 `.jar/.aar` 输入 | **仅 Git 历史中的已移除对象**；与仍在 test 的 endpoint fixture、外部可选 ABI 测试 JAR 分开 | `THIRD_PARTY_NOTICES.md:134–137` 记录移除及未确立历史副本再分发授权，不是当前 APK 供应商依赖 |
| 历史 `ic_carplay.png`、旧 launcher 图片 | `git log --diff-filter=D`：`c9b7a529` 删除 `common/src/main/res/drawable/ic_carplay.png`、`asset/xcertplay*.png` 和旧 mipmap 图像 | 当前源集不含；仅历史，不把旧路径当作现存资源 | `THIRD_PARTY_NOTICES.md:112–116` 保留历史说明，是来源背景，不是当前 APK 物料表 |
| legacy placeholder/store 图、导航测试 PCM | `a250655c` 删除 `mobile/src/main/res/raw/placeholder_icon.png`、`shared/src/main/ic_launcher-playstore.png`、`shared/src/main/assets/navigation_test.pcm` | 当前 main 检索无这些文件；仅历史 | `THIRD_PARTY_NOTICES.md:125–126` 与当前树/删除记录一致 |
| 当前 `docs/screenshots/*` 与本地 `artifacts/*` | 图片位于文档/取证目录；`shared/build.gradle:18–28` 的文档复制清单不含它们；mobile 未把这些目录设成 res/assets | **当前非打包材料**，不等同只存在 Git 历史；不要和 main 内六张 widget preview 混淆 | 不能从文档截图的存在推断 APK 含该图片 |
| “retained upstream README archives / historical screenshot” 说明 | `THIRD_PARTY_NOTICES.md:248–250`；`git ls-files '*README*'` 仅得到根目录 README、README.zh-TW、docs/README、SpeexDSP/Concentus README；按 upstream/archive 名称检索未定位相应归档 | 没有据此找到 APK 输入 | **疑似陈旧/冗余叙述**；是否已更名、挪至普通文档或只在历史中，需确认具体指代【未决 B-3】。本次不修改 notices |

当前 main 的排除性检索与历史证据片段：

```sh
rg --files mobile/src/main shared/src/main -g '*.jar' -g '*.aar' -g '*.pcm' \
  -g '*ic_carplay*' -g '*placeholder_icon*' -g '*ic_launcher-playstore*' | wc -l
# 0（仅说明这些主源码目录中所列文件类型/名称未命中）
git log -6 --format='%h %ad %s' --date=short --diff-filter=D --name-only -- '*.png' '*.webp' '*.pcm'
```

```text
a250655c 2026-11-24 refactor: replace scoped settings, native helpers and legacy assets
mobile/src/main/res/raw/placeholder_icon.png
shared/src/main/assets/navigation_test.pcm
shared/src/main/ic_launcher-playstore.png
c9b7a529 2026-11-21 Rebrand CoPlay and focus on ECARX 753
common/src/main/res/drawable/ic_carplay.png
```

### B.4 其他 notices 的边界核对

| notices 项 | 对应实物与证据 | 本次结论 |
| --- | --- | --- |
| SpeexDSP / KISS FFT | `THIRD_PARTY_NOTICES.md:164–177`；`shared/src/main/jni/speexdsp/`、COPYING；`docs/licenses/dependencies/{SpeexDSP-source-NOTICES,KISS-FFT-LICENSE}.txt` | 生产 native 来源及文本，不应因目录含测试 oracle 就与 BC/Concentus 一并排除 |
| libopus / ring / RustCrypto 等 | `THIRD_PARTY_NOTICES.md:179–223`；`native/Cargo.toml:11–19`、`native/Cargo.lock`；`docs/licenses/dependencies/{Opus-COPYING,Rust-crates-LICENSES}.txt` | Rust native 依赖，不属于 Gradle runtime 锁；当前 native 制品通过 `shared/rust-android-inputs.gradle:28–42` 的验证/生成目录供给，不能只看旧 jniLibs 文件判断实际发布包 |
| Rust stdlib notices | `THIRD_PARTY_NOTICES.md:225–232`；`docs/licenses/dependencies/Rust-1.97.1-stdlib-NOTICES.txt`；`mise.toml:9` 固定工具链 | notice 自述含其他 target/build 信息，范围大于某个 ARM64 APK；属于明示的宽范围文本，不是每个条目都在 APK 内的证明 |
| 源码/许可证交付说明 | `THIRD_PARTY_NOTICES.md:254–271`；`docs/licenses/SOURCE.txt:9–28` | 声明发布时提供同提交源码、SOURCE-REVISION 和校验和；本次没有访问线上 Release，也未核验实际发布附件是否齐全。与 APK 本地输入检查分开，见 A-2 |

## C. Gradle 依赖锁状态（只记录，不升级）

### C.1 明确结论：仅有版本目录 + runtime notices 快照，未启用 Gradle dependency locking

| 检查对象 | 证据 | 判断 |
| --- | --- | --- |
| `gradle.lockfile` / 旧式 `*.lockfile` | 包含隐藏/忽略文件并排除 Git/缓存/构建/target 的 `rg --files` 计数为 0；受版本管理清单也无 Gradle dependency lockfile | 当前项目没有可见的 Gradle 依赖锁文件 |
| locking DSL / 启用命令 | 根、mobile、shared、maphost、gradle、scripts、CI、mise 配置检索 `dependencyLocking`、`lockAllConfigurations`、`activateDependencyLocking`、`deactivateDependencyLocking`、`lockMode`、`lockFile`、`write-locks`、`update-locks` 为 0 | 当前检查范围没有启用 dependency locking 的配置/脚本；不把缓存互斥 `.lock` 文件算成依赖锁 |
| 版本目录 | `gradle/libs.versions.toml:1–35` | 固定直接声明版本/别名，不固定完整传递解析结果 |
| runtime 快照 | `docs/licenses/dependencies/JVM-runtime-NOTICES.txt:3–8` | 2026-11-24，基线 `101dfdadf5ec1855ec425ac0885a96ffa6297531`，`:mobile:releaseRuntimeClasspath`，93 selected modules / 89 resolution entries / 84 distinct archives；**文本记录，不是 Gradle 锁输入** |
| HEAD 与快照基线 | 对两基线的构建声明文件执行只读 `git diff`；仅 `shared/build.gradle` 改动，为复制商业文本及测试堆大小 | 已查直接依赖声明未改变；这不保证重新解析一定相同，不代替解析记录。当前 HEAD 解析结果【未决 C-1】 |
| 原生锁与工具链版本 | `native/Cargo.lock` 存在；`native/Cargo.toml:11–19`；`gradle/native-core-tests.gradle:15` 使用 Cargo `--locked`；`mise.toml:7–20` 固定工具 | Cargo 锁属于 Rust，Wrapper/AGP/SDK/JDK 固定属于构建工具；**均不能作为 Gradle dependency locking 已启用的证据** |

实际检索命令与输出：

```sh
rg --files --hidden --no-ignore -g 'gradle.lockfile' -g '*.lockfile' \
  -g '!**/.git/**' -g '!.gradle-home/**' -g '!**/.gradle/**' \
  -g '!**/build/**' -g '!**/target/**' | wc -l
# 0
rg -n 'dependencyLocking|lockAllConfigurations|activateDependencyLocking|deactivateDependencyLocking|lockMode|lockFile|write-locks|update-locks' \
  build.gradle.kts settings.gradle.kts mobile/build.gradle.kts shared/build.gradle \
  shared/rust-android-inputs.gradle gradle samples/maphost/build.gradle.kts \
  gradle.properties mise.toml .github scripts -g '!*.jar' | wc -l
# 0
```

快照原文片段：

```text
Snapshot: 2026-11-24, source baseline 101dfdadf5ec1855ec425ac0885a96ffa6297531.
Configuration: :mobile:releaseRuntimeClasspath (debug selected the same modules).
93 selected modules, 89 artifact-resolution entries, 84 distinct external archives.
Metadata-only modules are included; this is not an inventory of surviving code
in an R8-processed APK.
```

### C.2 release runtime 关键直接依赖与声明来源

下表“快照值”仅转录 notices，**本次未重新解析**。版本目录简称 `VC = gradle/libs.versions.toml`；快照简称 `SN = docs/licenses/dependencies/JVM-runtime-NOTICES.txt`。

| 依赖坐标 / 模块 | 直接声明位置 | 版本声明 | 快照值 / 位置 |
| --- | --- | --- | --- |
| `project(":shared")` | `mobile/build.gradle.kts:119` implementation | 本地项目 | 不属于外部 Maven 坐标 |
| `androidx.activity:activity` | mobile `:120`，`libs.androidx.activity` | 1.8.0，VC `:5,20` | 1.8.0，SN `:15` |
| `androidx.core:core-ktx` | mobile `:121` | 1.19.0，VC `:3,18` | 1.19.0，SN `:31` |
| `androidx.lifecycle:lifecycle-runtime-ktx` | mobile `:122` | **2.6.1**，VC `:4,19` | **2.6.2**，SN `:51`；声明与选择不同，不推定升级原因，见 C-1 |
| `androidx.constraintlayout:constraintlayout` | mobile `:123` | 2.2.1，VC `:7,22` | 2.2.1，SN `:29` |
| `androidx.palette:palette-ktx` | mobile `:124` | 1.0.0，VC `:9,23` | 1.0.0，SN `:67` |
| `com.google.android.material:material` | mobile `:125` | 1.12.0，VC `:8,24` | 1.12.0，SN `:92` |
| `androidx.work:work-runtime` | mobile `:126` | 2.12.0，VC `:15,32` | 2.12.0，SN `:91` |
| `androidx.media3:media3-exoplayer` | mobile `:127` | 1.11.1，VC `:13,29` | 1.11.1，SN `:64` |
| `androidx.media3:media3-exoplayer-hls` | mobile `:128` | 1.11.1，VC `:13,30` | 1.11.1，SN `:63` |
| `androidx.media3:media3-ui` | mobile `:129` | 1.11.1，VC `:13,31` | 1.11.1，SN `:66` |
| `com.google.zxing:core` | mobile `:130` | 3.5.3，VC `:14,28` | 3.5.3，SN `:97` |
| `androidx.annotation:annotation` | `shared/build.gradle:89` implementation | 1.10.0，VC `:6,21` | annotation / annotation-jvm 1.10.0，SN `:17–18` |
| `org.jmdns:jmdns` | `shared/build.gradle:90` implementation；mobile `:136` 另有 testImplementation | 3.6.3，VC `:12,27` | 3.6.3，SN `:105`；不能因 mobile 的 test 声明而忽略 shared 的 runtime 引入 |

表内 mobile 行号均指 `mobile/build.gradle.kts`。

### C.3 关键间接/隐式依赖、测试与构建工具分开

| 类别 | 快照内容及位置 | 声明来源 / 未决边界 |
| --- | --- | --- |
| Kotlin 标准库 | `kotlin-stdlib:2.2.10`，SN `:99`；`kotlin-bom:1.8.22`，`:98` | 仓库未显式声明对应 runtime 版本；mobile 使用 AGP application 插件（`mobile/build.gradle.kts:2`、VC `:2,35`）。隐式/传递选择链需 dependencyInsight，不能把 BOM 版本当作 stdlib 版本 |
| Coroutines | core/core-jvm/android/BOM 1.9.0，SN `:100–103` | 无直接目录条目；具体传递来源/冲突选择【未决 C-1】 |
| Guava / annotations | Guava 33.3.1-android、failureaccess 1.0.2、empty listenablefuture 9999.0…，SN `:94–96`；Error Prone 2.15.0 `:93`；JetBrains 23.0.0 `:104`；JSpecify 1.0.0 `:106` | notices 记录，非项目直接 implementation 声明；当前解析链未核验 |
| SLF4J | `slf4j-api:2.0.7`，SN `:107`，MIT 全文与 embedded notice 见 `:109–133` | runtime 快照覆盖；未在本次重新解析 JmDNS 等依赖的传递图 |
| AndroidX 传递组件 | AppCompat 1.6.1 SN `:19–20`、Room 2.7.0 `:73–76`、SQLite 2.5.0 `:78–81`、Media3 辅助模块 `:58–65` 等 | 快照包含元数据模块与传递项；本次不把这些全部计为 APK 内存活类 |
| ViewBinding | `androidx.databinding:viewbinding:9.3.0`，SN `:37` | `mobile/build.gradle.kts:91–93` 开启；不是手动列在 dependencies 中的 implementation |
| 测试库 | BC 1.79；JUnit；Robolectric 4.17；Mockito 5.20.0；Android test runner 1.7.0 | `gradle/native-core-tests.gradle:31–34`、`mobile/build.gradle.kts:131–136`、`shared/build.gradle:91–94`；不列为 release runtime。Concentus 为测试源码，不是 Maven runtime artifact |
| 构建插件 | AGP 9.3.0、Kover 0.9.11 | VC `:2,35`、`build.gradle.kts:2–4`；插件版本与应用 runtime 版本分开，不属于依赖锁文件 |

## 【未决】清单与后续取证命令

以下是完整未决清单，不将“没有取证”写成“已经失败”。命令中的 `<…>`/变量需替换为**获准读取的既有本地材料**。本次未执行这里的 Gradle、APK 分析器或固件分析命令；不要求在此只读任务中执行。来源/授权证明需要原始材料，命令本身不能创造授权。

| 编号 | 未决事项 | 需要补齐的证据与命令 |
| --- | --- | --- |
| A-1 | 两个逆向 AIDL 对应的确切固件/服务版本、原始提取依据、声明的分发权利依据 | `git log --follow -p -- shared/src/main/aidl/com/geely/lib/oneosapi/input/IInputManager.aidl`；listener 路径同样执行。取得获准使用的厂商服务 APK 后：`shasum -a 256 "$vendor_apk"`；`apkanalyzer dex code --class 'com.geely.lib.oneosapi.input.IInputManager$Stub' "$vendor_apk"`；listener Stub 同样核对 transaction/descriptor；若现有材料已是反编译文本，用 `rg -n -e TRANSACTION_ -e onTransact -e DESCRIPTOR "$vendor_dump"`。另需固件版本记录和接口来源/许可文件；当前 app-owned fixture 不能代替这些证据 |
| A-2 | 当前 HEAD 实际 release APK、mapping、资源裁剪及源提交对应关系；AIDL/资源最终保留形态 | 对**已存在、能绑定提交的发布附件**执行 `cat "$release_dir/SOURCE-REVISION.txt"`、`shasum -a 256 "$release_apk"`，核对同批 SHA256SUMS；`unzip -Z1 "$release_apk"`；`apkanalyzer dex packages --defined-only "$release_apk"`；`apkanalyzer resources packages "$release_apk"` 确认包名，再用 `apkanalyzer resources configs --type drawable --package run.jianyun.coplay "$release_apk"` 获取配置名，将结果逐个填入 `apkanalyzer resources names --config "$resource_config" --type drawable --package run.jianyun.coplay "$release_apk"`（raw 类型另查）。将原资源名与同批资源优化映射、R8 mapping 对照；不能只按 ZIP 文件名或字符串缺失判断删除 |
| B-1 | 32 个明确 Material 项以外的图标来源/许可映射，尤其五个 `ic_dp_*`、五个设置包 SVG、本地 cockpit/home/vehicle/连接状态图形 | `git log --follow -p -- mobile/src/main/res/drawable/ic_dp_media_next.xml`；对表 B.2 各文件同样追溯；`nl -ba DESIGN.md`；`rg --files "$original_asset_pack" -g '*.svg' -g '*LICENSE*' -g '*NOTICE*'`，对获准原文件执行 `shasum -a 256` 并比较几何。需要原包、作者/生成记录、适用许可；不凭相似几何认定第三方来源。是否最终被 R8 删除另归 A-2 |
| B-2 | 31 个现存位图的逐文件来源，尤其历史 `ic_car_home.png`、factory map 派生、六张 widget preview；当前生成声明不能包揽历史 | `rg --files mobile/src/main/res -g '*.png' -g '*.webp'`；`git log --follow --name-status -- mobile/src/main/res/raw/ic_car_home.png`；`git log --follow --name-status -- mobile/src/main/res/drawable-nodpi/widget_factory_map_dark.webp`；preview/其他文件同样追溯；对原素材与当前文件执行 `shasum -a 256`。需要生成记录、源图、转换记录和授权说明；纯二进制 Git diff 不能单独证明来源 |
| B-3 | notices 所称 upstream README archives / historical screenshot 在当前树中的确切指代，疑似陈旧条目 | `git ls-files '*README*' '*upstream*' '*archive*' '*screenshot*'`；`git log --all --name-status -- '*README*' '*upstream*' '*archive*'`；再用 `git show '<commit>:<identified-path>'` 读取找到的对象。若只在历史中，应将该证据与当前 APK清单分开；本次不改 notices |
| C-1 | 当前 HEAD 的完整 releaseRuntimeClasspath 选择结果、Lifecycle 2.6.1→2.6.2 原因及隐式/传递依赖来源 | 在后续获准的隔离副本中、Wrapper/SDK/插件/依赖缓存齐备时执行下列离线命令。离线缺失也必须保留【未决】，不得在本任务自动改用联网解析。已有 notices 只能证明其记载的基线结果 |

C-1 的命令（**仅列出，未执行**）：

```sh
mise run --skip-deps --skip-tools gradle --offline --no-daemon \
  :mobile:dependencies --configuration releaseRuntimeClasspath
mise run --skip-deps --skip-tools gradle --offline --no-daemon \
  :mobile:dependencyInsight --configuration releaseRuntimeClasspath \
  --dependency androidx.lifecycle:lifecycle-runtime-ktx
mise run --skip-deps --skip-tools gradle --offline --no-daemon \
  :mobile:dependencyInsight --configuration releaseRuntimeClasspath \
  --dependency kotlin-stdlib
```

按需要将最后的 `--dependency` 分别替换为 `kotlinx-coroutines`、`guava`、`slf4j-api`、`room-runtime`，以取得声明链和选择原因。之所以列 `--skip-deps --skip-tools`：`mise.toml:56–59` 的 gradle task 依赖 sdk task，而 `:27–30` 会调用包安装脚本；本机 `mise run --help` 确认 `--skip-deps` 跳过任务依赖，`--skip-tools` 禁止自动安装缺失工具。仍须预先具备 Wrapper distribution 并在断网环境执行；`--offline` 不将 Gradle 变成无文件写入程序，所以这些命令只适用于后续隔离取证，不在本次工作区运行。不得加入 `--write-locks`、升级版本或刷新依赖。

## 本次交付检查

| 项目 | 结果 |
| --- | --- |
| 审计产物 | 仅新增 `docs/audit/SECTION7-RELEASE-AUDIT.zh-CN.md` |
| A 结论 | 两个 main AIDL 声明；本地生产 Binder 桥接与厂商服务、ECARX 测试夹具分别记录；不是 compileOnly vendor JAR |
| B 结论 | 32 个明确 Material 图标与 notice 名称匹配；其余资源逐组记录缺口；测试源码、包内许可文本、当前非打包文档、Git 历史分别记录 |
| C 结论 | **仅有版本目录 + runtime notices 快照；没有 Gradle dependency locking**；Cargo 锁单列；未重新解析 |
| 验证方式 | 已复核内容、路径/行号、清单与只读命令输出；`git diff --no-index --check /dev/null docs/audit/SECTION7-RELEASE-AUDIT.zh-CN.md` 无空白错误输出（新文件相对空文件存在差异，退出码 1）；未运行测试/构建 |
