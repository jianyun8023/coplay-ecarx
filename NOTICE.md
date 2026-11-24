# 修改与归属声明（NOTICE）

本文件记录本仓库相对于上游所做的修改，并保留上游与第三方的署名要求。
**再分发本仓库或其修改版时，请一并保留本文件**，以及 [`docs/THIRD_PARTY_NOTICES.md`](docs/THIRD_PARTY_NOTICES.md) 中列出的全部声明。

---

## 一、这是什么

本仓库是 **DiPlay** 的修改版；DiPlay 本身是 **xcertplay** 的修改版。

| 项目 | 说明 | 许可 |
| --- | --- | --- |
| [xcertplay](https://github.com/shilapi/xcertplay) | 原始 Android 车机 CarPlay 接收端实现（作者 shilapi） | GNU GPL-3.0 |
| [DiPlay](https://github.com/shihabal3amri/DiPlay) | 在其之上构建、面向车机的发行版（作者 shihabal3amri） | GNU GPL-3.0 |
| **本仓库** | 面向领克 01 / 亿咖通 ECARX 753 车机的移植版 | 按组件保留 GPL-3.0、AGPL-3.0 及第三方许可 |

接收端及按 GPL 发布的修改适用根目录 [`LICENSE`](LICENSE)；DiAuto 派生界面保留 AGPL-3.0 约束，见第四节。
当前驾驶舱已有大量本地新写实现。经维护者确认 UI 权属、核对来源及按功能契约独立实现，明确清单内的 101 个路径提供商业选项：77 个 Kotlin、14 个 Rust、2 个 HTML、3 个 C、1 个 C 头文件、2 个 NDK 构建文件和 2 个本地品牌矢量。它们保留各自 AGPL-3.0-only 或 GPL-3.0-only 开源选项，并提供 `LicenseRef-CoPlay-Commercial`，范围及条件见
[`CoPlay-Commercial.txt`](docs/licenses/CoPlay-Commercial.txt)，逐项依据见[来源记录](docs/licenses/CoPlay-source-provenance.md)。该选项不覆盖上游实现、被调用组件或未列出的素材，也不表示整个 APK 已可闭源分发。Google Material 图标单独保留 Apache-2.0。
[GPLv3 第 13 条](https://www.gnu.org/licenses/gpl.en.html#section13)允许与 AGPLv3 作品组合，GPL 部分仍保留 GPL 条款，AGPL 的网络交互源码要求适用于组合；不能把 AGPL 部分统一改标为 GPL。

第三方资产、商标和从固件恢复的声明不因进入本仓库而自动获得 GPL 授权。来源与待核对范围见第三方声明；未使用的 GKUI Policy 恢复声明模块已移除。

## 二、修改声明（GPL-3.0 第 5 条要求）

- **本仓库经过修改**，不是 DiPlay 或 xcertplay 的原始版本。
- **修改者**：本仓库的维护者，见 git 提交者信息（`git log`）。
- **修改日期**：起始于 **2026-10-09**（首个本地提交），其后持续修改；准确日期见 git 提交历史。
- **修改内容**：完整记录见 [`CHANGELOG.md`](CHANGELOG.md) 与 git 历史，概要如下——
  - 面向领克 / ECARX 调整功能入口；维护当前平台实现与上游作者归属；
  - 新增面向 ECARX 车机的适配与修复，按序标记为 `fix1` … `fix10`，含：ECARX DIM 仪表投送、
    车机权限声明与参数修正、RTP 时钟探针与 Opus 编码器支持、通话回声参考、音频焦点与路由、
    **蓝牙 profile 级让出（保留 iAP2 握手）**、**车机品牌化**（品牌名统一为 `Lynk&Co`，并移除设置里的
    「自定义车机图标 / 品牌名」入口，改为只读卡片）等；
  - 两个小型 C 辅助库（`liblocal_hotspot_radio.so`、`libcoplay_i2c.so`）随仓库提供预编译 `.so`（无需在普通 Gradle 构建中跑 `ndk-build`）；CarPlay 协议与媒体核心 `libcarplay_media.so` 已迁至 Rust（`native`），从源码构建需 Rust `1.97.1` 与 Android NDK `28.2.13676358`（见 [`docs/BUILD.md`](docs/BUILD.md)）；
  - 依据功能契约与 SpeexDSP 公共 API 独立替换 Speex C 适配器及其头文件，集中管理回声状态和帧工作区，保持 C ABI 与回声校准；SpeexDSP、KISS FFT 和 Rust 接收核心仍保留各自许可；
  - 依据审查者提供的功能契约独立替换 bplist/RTSP 的四个 Rust 实现及五个 Kotlin 门面，保留线序、数值与字符转换、解码预算和收包生命周期；旧测试与 LIVI 向量单独保留原许可及署名，其他接收核心组件不在此次商业范围内；
  - 按同样的契约分工独立替换 ControlCipher 的两个 Rust 文件及两个 Kotlin 门面；新核心直接使用既有 ring 公共 API，保留控制/事件分帧、双向计数及关闭同步，原测试与向量继续保留原许可；
  - 独立替换 crypto、PairVerify、PairSetup/SRP、TLV8 及其 Kotlin 门面、配对存储和身份模型，共 16 个生产文件；统一加密原语边界，将存储回调与握手状态修改分开，保留重入关闭、部分提交、媒体原地解密及原有测试来源；
  - DIM/navigation、方控、日夜跟随和音场读取恢复为运行时反射与动态代理；移除 AdaptAPI 编译 JAR 和 Gradle 依赖，编译与单测改用独立接口夹具；
  - 删除未使用的 GKUI Policy 恢复声明模块、旧下载站及 Pages 自动部署；APK 补充离线许可全文与版权声明，发布附件提供同一提交的源码归档；
  - 平台签名改用 AOSP 默认 platform 密钥（本车机固件为 `test-keys`，厂商未更换该密钥），
    以取得清单中 `signature` 级权限——见 [`BUILD.md`](BUILD.md)。
- ★ 本仓库**不是**上游的官方发布，维护者与上游作者**无隶属、赞助或背书关系**；
  本仓库的改动**不代表上游立场**，也不向上游提交。

## 三、凭据与签名密钥（重要）

- 本仓库（源码）**不包含** CarPlay 认证所需的 MFi accessory 身份（私钥与证书），
  也**不包含**任何 Android 签名密钥。这两者都由构建时从仓库外注入，详见 [`BUILD.md`](BUILD.md)。
- 当前公开 Actions Release 构建不注入 MFi 身份；Android 签名密钥只用于签署 APK，不随 APK 分发。本地独立车测包可通过显式外部输入带入认证身份。
- 上游公开说明（原文见 [`docs/THIRD_PARTY_NOTICES.md`](docs/THIRD_PARTY_NOTICES.md) 的
  *Experimental authentication data* 一节）：其预览版 APK 内嵌的是一套**从公开 Carlinkit C2Air
  固件中恢复的**证书/密钥对，**并非**为该上游项目新签发的 Apple 凭据，也不作为项目源码再许可；
  其能否持续被接受、是否适合公开分发，**均未定论**。这段描述针对上游历史实验包，不代表当前本仓库的公开 APK 含有该身份。
- ⇒ 由本仓库构建出的 APK 若内嵌了任何身份文件，**其中的私钥可被任何人提取**。
  这是该路径固有的性质，不是疏漏；请据此判断你是否要分发这些产物。

## 四、第三方署名

接收端上游署名（xcertplay / LIVI / Showcase）、界面（DiAuto，**AGPL-3.0**）、CarPlay 图标、
运行时依赖（AndroidX、Kotlin、Material、Guava、JmDNS、SLF4J、ZXing）、测试用 Bouncy Castle、原生回声消除（SpeexDSP）等
完整名单、许可类型与原文位置，见：

- [`docs/THIRD_PARTY_NOTICES.md`](docs/THIRD_PARTY_NOTICES.md)
- `docs/licenses/`（含 `DiAuto-AGPL-3.0.txt` 与 `docs/licenses/dependencies/`）

## 五、商标与免责

CarPlay、AirPlay 及相关标识属于 **Apple Inc.**；Lynk&Co / 领克、Geely / 吉利、ECARX / 亿咖通及其标识属于各自权利人。本项目与这些厂商无隶属、赞助或背书关系，也不是 Apple 认证产品。

协议配置中现有的 `Lynk&Co` manufacturer / model / oemLabel 是适配代码的设备描述，不是原厂出品、商标使用许可或 MFi 认证的证明。第三方图片、图标的授权须分别核对。

各开源组件按相应许可中的免责条款分发；GPL-3.0 第 15、16 条及 AGPL-3.0 中的免责条款见许可原文。安装到车辆上进行测试的风险由使用者自行承担。

---

## Modifications notice (English summary)

This repository is a **modified version** of [DiPlay](https://github.com/shihabal3amri/DiPlay),
which is itself a modified version of [xcertplay](https://github.com/shilapi/xcertplay).
Both are licensed under GNU GPL-3.0.

- **Modifier**: the maintainer of this repository (see the git commit metadata).
- **Date of modification**: from **2026-10-09** onward; see the git history for exact dates.
- **Nature of the changes**: ECARX-specific entry points and behavior added; upstream attribution retained. ECARX head-unit
  adaptation and fixes added (marked `fix1`…`fix10`), including head-unit branding -- the
  upstream custom car-icon/name setting was removed in favour of a read-only card; the two small C
  helper libraries (`liblocal_hotspot_radio.so`, `libcoplay_i2c.so`) are checked in as prebuilt
  binaries while the Rust CarPlay core (`libcarplay_media.so`) is built and verified from source with
  Rust `1.97.1` and Android NDK `28.2.13676358`; release signing switched to the
  AOSP default platform key so that `signature`-level permissions are granted on this head unit.
  AdaptAPI access now uses runtime reflection and dynamic proxies without a vendor compilation JAR.
  Details in `CHANGELOG.md`, `README.md` and `BUILD.md`.

This is **not** an official release of either upstream project, and it implies **no affiliation
with or endorsement by** their authors. The source repository contains **no MFi accessory
identity and no Android signing key**. Current public CI APKs contain no MFi identity.
The recovered Carlinkit identity described upstream belongs to historical preview experiments;
it is not an assertion about the contents or provenance of current APKs. An identity explicitly
injected for a local car-test build is extractable by APK recipients. If you redistribute this repository or a modified
version of it, **keep this file** and the notices listed in `docs/THIRD_PARTY_NOTICES.md`.

Receiver code retains GPLv3; the DiAuto-derived UI retains AGPLv3.
The original CoPlay source files listed in `docs/licenses/CoPlay-Commercial.txt` also
offer a scoped commercial option; it does not relicense the combined application.
GPLv3 section 13 permits this combination without relicensing the AGPL portions.
These licenses do not grant rights to third-party trademarks, assets or recovered vendor declarations.

CarPlay and AirPlay marks belong to Apple Inc. Lynk & Co, Geely and ECARX marks belong to their
respective owners. This project is independent and is not Apple-certified.
