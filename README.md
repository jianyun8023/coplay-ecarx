<div align="center">
  <img src="docs/screenshots/coplay-icon.png" width="80" height="80" alt="CoPlay Icon" />
  <h1>CoPlay</h1>
  <p><strong>面向领克 01 ／ 亿咖通 ECARX 753（高通 820A）车机的无线与有线 Apple CarPlay 座舱应用</strong></p>

  <p>
    <a href="https://github.com/jianyun8023/coplay-ecarx/actions/workflows/android.yml"><img src="https://github.com/jianyun8023/coplay-ecarx/actions/workflows/android.yml/badge.svg" alt="Android Checks" /></a>
    <a href="https://github.com/jianyun8023/coplay-ecarx/releases"><img src="https://img.shields.io/github/v/release/jianyun8023/coplay-ecarx?label=Release&color=0069ED" alt="GitHub Release" /></a>
    <img src="https://img.shields.io/badge/Android-9%20(API%2028)-3DDC84" alt="Android 9 API 28" />
    <img src="https://img.shields.io/badge/Target-ECARX%20753%20%2F%20820A%20(arm64--v8a)-C09F70" alt="ECARX 753 820A" />
    <img src="https://img.shields.io/badge/Core-Rust%20%2B%20Kotlin-DEA584" alt="Rust + Kotlin" />
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0%20%2F%20AGPL--3.0-blue" alt="License" /></a>
  </p>

  <p>
    <strong>简体中文</strong> · <a href="README.zh-TW.md">繁體中文</a> · <a href="#english">English</a>
  </p>
  <p>
    <a href="https://github.com/jianyun8023/coplay-ecarx/releases/latest"><strong>下载最新版</strong></a> ·
    <a href="docs/USER-GUIDE.zh-CN.md">车主使用说明</a> ·
    <a href="docs/FEATURES.zh-CN.md">功能与使用说明</a> ·
    <a href="BUILD.md">移植版构建与签名</a> ·
    <a href="docs/ARCHITECTURE.zh-CN.md">技术架构</a> ·
    <a href="docs/RUST_CORE_REMAINING.zh-CN.md">当前验收矩阵</a> ·
    <a href="docs/README.md">文档索引</a>
  </p>
</div>

---

**安装提示**　首次安装请先准备 MFi 认证身份，公开 APK 不内置认证文件。已安装同签名 CoPlay 的用户可直接覆盖升级，保留设置和认证身份。

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/cockpit-home-dark-api28.webp">
  <source media="(prefers-color-scheme: light)" srcset="docs/screenshots/cockpit-home-light-api28.webp">
  <img alt="CoPlay 座舱主页预览" src="docs/screenshots/cockpit-home-dark-api28.webp" width="100%">
</picture>

首页同时显示连接状态、转向和车道、音乐进度与四项车辆读数。点击「打开 CarPlay」即可回到投屏。

| 日间 | 夜间 |
| :---: | :---: |
| ![启动与连接 · 日间](docs/screenshots/startup-light-api28.webp) | ![启动与连接 · 夜间](docs/screenshots/startup-dark-api28.webp) |
| ![连接设置 · 日间](docs/screenshots/settings-connection-light-api28.webp) | ![连接设置 · 夜间](docs/screenshots/settings-connection-dark-api28.webp) |

首页为 OP3Car 台架实机截图（Android 9，1920 × 1080）。启动页与设置页由 Android 9 界面测试生成（1920 × 944）。 [对比日夜首页](docs/screenshots/cockpit-home-api28.webp) · [实车验证进度](docs/RUST_CORE_REMAINING.zh-CN.md)

## 项目简介

**CoPlay** 让你在领克车机上使用 iPhone 的无线／有线 CarPlay 导航、音乐、Siri 与通话。项目专为**亿咖通（ECARX）753 系统版本**（领克高通骁龙 820A 平台，Android 9 / API 28）定制，当前在 **2021 款领克 01** 上验证，其他同平台车机的适配情况请查看[验收矩阵](docs/RUST_CORE_REMAINING.zh-CN.md)。

CoPlay 使用独立应用包名 `run.jianyun.coplay`（调试包 `.dev`），可与旧版 DiPlay 并排安装共存。[GitHub Releases](https://github.com/jianyun8023/coplay-ecarx/releases) 提供公开发布包及历史 DiPlay 版本记录。

## 核心特性

- **原生车规级宽屏座舱**：针对 1920×1080 车机横屏设计大字号、低密度原生视图，支持夜间（哑光炭灰＋香槟金）与日间（冷白＋亮蓝）双主题，可自动跟随车机日夜状态或车外光线。首页同屏汇集连接控制、实时转向与车道指引、专辑封面播控及 4 项可自定义原车车况（油量、续航、车速、车门、胎压等），并提供车机桌面导航卡片、悬浮球与三指下滑快捷浮层。
- **仪表盘（DIM）与 HUD 深度联动**：支持将 CarPlay 转向箭头、剩余距离、道路名、到达时间及有效车道指引实时投送至原车仪表与 HUD；支持独立副屏仪表地图（关闭／导航时显示／始终显示）与仪表安全区可视化拖拽校准；支持「CoPlay 直接接管」与「Android 标准（兼容 HYWebview）」双媒体集成模式同步歌名与封面。
- **稳定无线重连与原车音频协同**：支持车载热点（自动拉起热点、优先 5 GHz、默认保持车机 Wi-Fi 关闭防扫网断流）、同局域网已有 Wi-Fi 及 USB 有线连接；支持随车启动与蓝牙自动回连；方向盘语音键支持直接短／长按或 HY 模拟键唤醒 Siri；CarPlay 期间可仅停用原车蓝牙媒体、保留原车蓝牙电话栈，导航播报压低音乐或混音跟随车机与 iPhone。
- **Rust 核心与零 ADB 架构**：AirPlay／RTSP／bplist、配对与控制流加解密、MFiSAP、iAP2、USB NCM 转发、音视频缓冲调度与会话恢复全部由跨平台 **Rust 核心（`carplay-core`）** 实现，Kotlin 薄宿主仅负责 Android UI 与系统适配；ECARX 接口通过运行时反射与动态代理调用，编译与单测无需私有厂商 JAR；**运行、权限检查与故障恢复全程不依赖 ADB**。内置局域网扫码备份设置、扫码导出脱敏诊断报告及应用内签名校验更新。

## 环境与前置要求

| 项目 | 要求与说明 |
| --- | --- |
| **适用车机** | 亿咖通 **ECARX 753**（高通 820A，`arm64-v8a`，Android 9 / API 28）。默认仅发布 ARM64 安装包；`armeabi-v7a` 与 `x86_64` 为按需显式构建（`-PcoplayAbis=...`），其他 Android 版本仅用于开发调试。 |
| **平台签名与权限** | 仪表投送、媒体中心接管、系统级自动热点等能力需匹配目标车机的平台签名证书，详见[构建与签名说明](BUILD.md)与[权限清单](docs/ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md)。 |
| **iOS 版本门槛** | **仪表与 HUD 转向／距离／车道提示**需 **iOS 17.4+**（走导航元数据通道）；**仪表副屏地图画面**系统自 **iOS 16.4+** 支持，高德地图另要求 **iOS 17.4+ 且 iPhone 12 或更新机型**。 |
| **MFi 认证身份** | 公开发布的 GitHub Actions Release APK **不内置** MFi 认证身份。全新安装或清除数据后，需在 **设置 → 系统与关于**导入自备的 `identity.pk8` 与 `certificate.p7b`（或配置受支持的硬件／远程认证后端）。 |

## 快速上手与升级必读

完整连接步骤、日常设置和排错指南请阅读 **[车主使用说明](docs/USER-GUIDE.zh-CN.md)**；各项功能的生效前提与实测边界见 **[功能与使用说明](docs/FEATURES.zh-CN.md)**。

1. **首次连接优先使用无线配对**：开启 iPhone 蓝牙与 Wi-Fi，先与车机蓝牙配对，在 CoPlay **设置 → 连接**选择「车载热点（推荐）」并保存热点信息后点击连接。若本车 CarPlay 记录首次是通过 USB 建立的，改用无线前须先在 iPhone「设置 → 通用 → CarPlay 车载」中删除本车记录，再重新走无线配对。已配置无线时，插入 USB 默认不抢占无线会话（可在 **连接 → 自动连接**调整）。
2. **自动热点保护与开机直达**：开启自动热点后默认启用「保持车机 Wi-Fi 关闭」，避免车机后台扫描 Wi-Fi 导致热点中断（iPhone 的 Wi-Fi 仍须保持开启）；关闭该保护项时，若当前正使用热点投屏，车机 Wi-Fi 延至下次车辆启动恢复。开机自动连接与桌面等待行为见[启动说明](docs/STARTUP_PRIORITY_AND_SYSTEM_APP.zh-CN.md)。
3. **覆盖升级切勿先卸载**：同包名（`run.jianyun.coplay`）、同签名且 `versionCode` 不低于已安装版本时直接覆盖安装即可，应用设置与私有目录中的离线 MFi 身份会自动保留。**不要先卸载旧包或清除应用数据。**
4. **问题反馈与诊断**：遇到连接、声音或仪表异常时，请停车后前往 **设置 → 系统与关于 → 诊断**运行权限检查、保存诊断报告或用手机扫码下载脱敏报告。

## 常用设置速查

| 场景需求 | 设置路径与操作 |
| --- | --- |
| **仪表和 HUD 导航提示** | **设置 → 导航与仪表 → 亿咖通导航**，开启「HUD／仪表导航提示」。手机提供的车道指引随提示输出，仪表地图可单独关闭 |
| **高德车道与路口放大图** | **系统与关于 → 工程实验室 → 显示（实验性）**，开启「高德车道辅助识别」补充缺失的车道提示。如需在仪表地图显示大图，再开启「高德路口放大图」。见[识别与排查](docs/features/cluster-navigation.md#高德车道辅助识别与路口放大图) |
| **仪表歌曲信息与封面** | **设置 → 音频 → 车机媒体集成**，选择「CoPlay 直接接管」或「Android 标准」，歌曲信息与封面随所选后端输出 |
| **日夜模式自动切换** | 亿咖通车机默认「跟随车机」；需按环境光切换可在 **设置 → 显示 → 显示与性能** 选择「跟随车外光线」（App 自身外观可在 **系统与关于**独立设置） |
| **音乐走 CarPlay、保留原车蓝牙电话** | **设置 → 音频 → 音频路由 → 声音异常排查**，开启「CarPlay 期间停用蓝牙媒体」，关闭「通过车辆蓝牙播放 CarPlay 音频」 |
| **导航压低音乐或混音播报** | **设置 → 音频 → 音频路由**，默认开启「导航声音跟随 iPhone 和车机」；手机地图内选播报模式，车机调节导航音量，修改开关后重连生效 |
| **开机自动无线连接** | **设置 → 连接 → 自动连接**，按需开启「车机启动后打开」与连接方式，选定目标 iPhone，并在车载热点中保存配置、开启自动热点 |
| **方向盘语音键唤醒 Siri** | **设置 → 车辆与操控 → 方向盘按键**，开启「方向盘唤醒 Siri」：直接接管模式可选短按／长按；HY 代理模式选 `155/156` 或 `312/303`（不提供按键学习；未连接 CarPlay 或通话中不接管；独立 Siri 快捷方式不受总开关影响） |
| **车载通话** | 在 CarPlay 画面接听／挂断，通话音频走 CarPlay，音乐与导航自动避让；车机原厂电话界面与仪表电话卡属于车机独立蓝牙电话栈 |

> **与 HYWebview（`com.hyphp.hywebview`，适配版本 3.6.1）配合说明**：选择「CoPlay 直接接管」时，请在 HY 中关闭媒体接管及同一语音键的方控接管；选择 HY 代理模式时，请在 CoPlay 与 HY 方向盘设置中选择同一组 Siri 模拟按键（`155/156` 或 `312/303`）。设置项提示需要重连时，重新连接后生效。

## 技术架构与源码构建

| 模块 | 职责边界 |
| --- | --- |
| `native/core`（`carplay-core`） | 平台无关 Rust 核心库：AirPlay／RTSP／bplist、配对加密与 MFiSAP、iAP2、NCM、音视频队列与时钟、导航与车辆状态转换。 |
| `native/android`（`carplay-android`） | Android JNI／NDK／OS 适配层，产出 `libcarplay_media.so`，桥接编解码器、AAudio／AudioTrack 与系统文件描述符。 |
| `shared/` · `app/` | Kotlin 平台适配与原生 Android Views 座舱宿主：UI、生命周期、蓝牙／热点、USB／VPN、存储及运行时反射调用的 ECARX 车机接口。 |
| `tools/hermes/` | 仓库治理、架构分层与 Rust 可移植性门禁、JNI 签名与 R8 契约校验、许可证与发布前预检工具。 |

仓库通过 [`mise.toml`](mise.toml) 固定 JDK 21、Rust `1.97.1`、Android SDK／NDK `28.2.13676358` 与静态检查工具版本。编译与单元测试无需任何 ECARX 厂商 JAR：

```sh
mise trust
mise run setup
mise run build    # 构建并核验 ARM64 原生库，打包 Debug APK
mise run test     # 顺序运行工具链、Rust 核心与 Android/JVM 单元测试
```

- **平台签名、`.env` 与本地车测身份注入**：见 **[移植版构建说明（BUILD.md）](BUILD.md)**
- **Mise 任务表、多 ABI 编译与 CI 流程**：见 **[通用构建指南（docs/BUILD.md）](docs/BUILD.md)**
- **模块分层、所有权与厂商接口笔记**：见 **[技术架构](docs/ARCHITECTURE.zh-CN.md)** · **[SDK 适配说明](docs/ECARX_SDK_CONTEXT.zh-CN.md)** · **[753 平台笔记](docs/ECARX_753_PLATFORM_NOTES.zh-CN.md)**

## 致谢、许可与免责声明

- 本项目源自 [DiPlay](https://github.com/shihabal3amri/DiPlay)、[DiPlay-ECARX](https://github.com/jiopia/DiPlay-ECARX) 和 [xcertplay](https://github.com/shilapi/xcertplay)，接收端及相关修改保留 **GNU GPL-3.0** 许可；部分界面改编自 [DiAuto](https://github.com/shihabal3amri/DiAuto)，保留 **GNU AGPL-3.0** 许可。完整许可、修改记录与第三方组件声明见 [LICENSE](LICENSE)、[NOTICE.md](NOTICE.md) 和 [docs/THIRD_PARTY_NOTICES.md](docs/THIRD_PARTY_NOTICES.md)（亦可在应用内「设置 → 系统与关于 → 开源许可与源码」离线查阅）。
- Based on LIVI by Lasse Heitgres (https://github.com/f-io/LIVI)
- CarPlay、AirPlay 及相关标识属于 Apple Inc.；领克（Lynk & Co）、吉利（Geely）、亿咖通（ECARX）及相关标识属于各自权利人。CoPlay 为独立开源项目，与 Apple、领克、吉利、亿咖通无隶属、赞助或背书关系。

---

## English

**CoPlay** brings wireless and wired Apple CarPlay (navigation, music, Siri and calls) to Lynk & Co head units running **ECARX system version 753** (Qualcomm Snapdragon 820A, Android 9 / API 28). Validated on the **2021 Lynk & Co 01**; compatibility with other 753 head units may vary.

CoPlay uses the independent application ID `run.jianyun.coplay` (`.dev` for debug builds) and can be installed side-by-side with prior DiPlay installations. Public packages and historical DiPlay releases are available on [GitHub Releases](https://github.com/jianyun8023/coplay-ecarx/releases); ongoing hardware validation is tracked in the [acceptance matrix](docs/RUST_CORE_REMAINING.zh-CN.md).

[Download the latest ARM64 release](https://github.com/jianyun8023/coplay-ecarx/releases/latest) · [Compare the day and night dashboards](docs/screenshots/cockpit-home-api28.webp)

The day and night dashboards were captured on the OP3Car test bench running Android 9. Startup and settings previews come from UI tests. Public APKs require your own MFi identity. To keep your settings and identity, install the same-signed update over the existing app.

### Key Highlights

- **Driver-Focused Automotive Cockpit**: High-contrast, large-type native Android Views layout (`1920×1080` landscape) with Dark (matte charcoal & champagne gold) and Light themes that follow the head unit or ambient light. Combines connection controls, live turn-by-turn & lane guidance, Now Playing artwork, and 4 customizable vehicle telemetry tiles on one screen, plus launcher widgets, a floating shortcut bubble and a three-finger swipe-down quick control sheet.
- **Instrument Cluster (DIM) & HUD Integration**: Streams turn arrows, distance, road names, ETA and active lane guidance to the ECARX cluster and HUD; supports independent cluster map video (Off / When navigating / Always) with draggable safe-area calibration, and song metadata/artwork via **CoPlay direct** or **Android standard** (HYWebview-compatible) backends.
- **Seamless Wireless & Factory Audio Coexistence**: Supports built-in car hotspot (auto-start with 5 GHz preference and automatic head-unit Wi-Fi client suppression), Existing Wi-Fi / Same LAN and USB. Supports boot auto-connect, steering-wheel Siri (direct short/long press or HY simulated keys), Bluetooth media yield while keeping factory Bluetooth phone calls, and navigation audio ducking/mixing.
- **Rust Core & Zero-ADB Runtime**: Protocols (AirPlay/RTSP/bplist, pairing/crypto, MFiSAP, iAP2, USB NCM), media pipelines and session recovery run in a portable **Rust core (`carplay-core`)** behind a thin Kotlin Android host. ECARX vendor APIs are accessed via runtime reflection and dynamic proxies (no vendor JAR required to build or test), and **runtime, permissions and recovery never depend on ADB**. Includes LAN QR settings backup, redacted diagnostic export and verified in-app updates.

### Requirements & Quick Notes

- **Target ABI & Signature**: Releases ship the `arm64-v8a` APK by default (`armeabi-v7a` and `x86_64` are opt-in via `-PcoplayAbis=...` and are not built or tested by default). Vehicle-level permissions require the matching platform signature; see [permissions](docs/ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md) and [port build notes](BUILD.md).
- **iOS Thresholds**: **Cluster/HUD turn, distance and lane metadata requires iOS 17.4+**; **cluster map video** is supported by iOS from **16.4+**, while Amap additionally requires **iOS 17.4+ and iPhone 12 or later**.
- **MFi Credentials & In-Place Updates**: Public GitHub Actions release APKs bundle **no** MFi credentials. On a fresh install or after clearing data, import `identity.pk8` and `certificate.p7b` under **Settings → System & about**. Update in place with the same package ID, signing key and an equal or higher `versionCode` to preserve settings and stored credentials—**do not uninstall first**.
- **First Pairing & USB**: Pair wirelessly first. If the car's CarPlay record on the iPhone was originally created over USB, delete it on the iPhone before pairing wirelessly. With wireless configured, USB insertion does not take over by default (**Settings → Connection → Automatic connection**). See the [English install guide](docs/INSTALL.md), [owner's guide (zh-CN)](docs/USER-GUIDE.zh-CN.md), [feature guide (zh-CN)](docs/FEATURES.zh-CN.md) and [startup notes (zh-CN)](docs/STARTUP_PRIORITY_AND_SYSTEM_APP.zh-CN.md).

### Quick Settings Reference

| Feature | Settings Path |
| --- | --- |
| **Cluster & HUD navigation** | Enable “HUD and cluster guidance” under **Settings → Navigation & cluster → ECARX navigation**. Phone-provided lane guidance follows this setting independently of the instrument map. |
| **AMap lanes and junctions** | Under **System & about → Engineering lab → Display (experimental)**, enable “AMap lane assistance” to fill gaps in lane data. Then enable “AMap junction images” to see junctions on the instrument map. |
| **Song info & artwork** | **Settings → Audio → Vehicle media integration**: choose “CoPlay direct” or “Android standard” |
| **Day/night appearance** | Defaults to “Follow the head unit” on ECARX; choose “Follow outside light” under **Settings → Display → Display and performance** |
| **CarPlay music + factory BT calls** | **Settings → Audio → Audio routing → Sound troubleshooting**: enable “Pause Bluetooth media for CarPlay” and disable “CarPlay audio over the car's Bluetooth” |
| **Navigation prompts & volume** | **Settings → Audio → Audio routing**: “Navigation sound follows the iPhone and the car” is on by default; choose prompt mode on the iPhone, adjust nav volume in the car, and reconnect after changing the switch |
| **Startup auto-connect & hotspot** | **Settings → Connection → Automatic connection** & **Connection setup → Car hotspot**: automatic hotspot startup defaults to “Keep the car Wi-Fi off” (turn off when the car needs external Wi-Fi; restored on next boot if hotspot is active) |
| **Steering-wheel Siri** | **Settings → Vehicle & controls → Steering-wheel keys**: enable “Wake Siri with the voice key”; direct mode picks short/long press, HY proxy (`com.hyphp.hywebview` 3.6.1) picks matching `155/156` or `312/303` keys (disable HY media/key takeover when using CoPlay direct; inactive outside CarPlay or during calls) |
| **Diagnostics & reports** | **Settings → System & about → Diagnostics → Save diagnostic report** |

### Development & License

Toolchains are pinned with [`mise.toml`](mise.toml) (`mise trust && mise run setup && mise run build && mise run test`). See the [build guide](docs/BUILD.md), [UI design spec](DESIGN.md), [SDK context](docs/ECARX_SDK_CONTEXT.zh-CN.md) and [documentation index](docs/README.md).

Derived from [DiPlay](https://github.com/shihabal3amri/DiPlay), [DiPlay-ECARX](https://github.com/jiopia/DiPlay-ECARX) and [xcertplay](https://github.com/shilapi/xcertplay) (GPL-3.0), with UI portions adapted from [DiAuto](https://github.com/shihabal3amri/DiAuto) (AGPL-3.0). Based on LIVI by Lasse Heitgres (https://github.com/f-io/LIVI). See [LICENSE](LICENSE), [NOTICE.md](NOTICE.md) and [docs/THIRD_PARTY_NOTICES.md](docs/THIRD_PARTY_NOTICES.md). CarPlay, Lynk & Co, Geely and ECARX are trademarks of their respective owners; this project is independent and unaffiliated.
