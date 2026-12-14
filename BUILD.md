# 构建 CoPlay 领克 01 / ECARX 753 移植版

> 通用流程（模块选择、Android Studio 用法、单元测试与 lint）见本仓库 [`docs/BUILD.md`](docs/BUILD.md)。
> **本文只讲本移植版特有的那几件事**——尤其是签名与 MFi 身份，这两件决定了产物能不能用。
> Gradle 命令在仓库根目录（有 `gradlew` 与 `settings.gradle.kts` 的那层）执行；凭据下载、转换与证书核对在仓库外的同一目录完成。

---

## 0. 先读：三个输入决定你能不能跑起来

| 输入 | 必需？ | 不给会怎样 |
| --- | --- | --- |
| **Android 签名密钥** | Release 签名必需；车机平台权限需匹配该车机平台证书 | 普通 Debug 可用默认调试签名构建，但不具备相同平台签名的权限 |
| **MFi 运行时认证后端** | 独立 CarPlay 连接必需，源码编译和单测不需要 | 公开 APK 默认不内置身份；新安装需另行配置认证身份或支持的硬件认证后端 |
| 平台工具链（JDK / SDK / Build-Tools） | 必需 | 编不过 |

**本仓库（源码）不含上面任何一项。** 三者都要你自己准备，且**都不能提交进 Git**。

ECARX 接口通过运行时反射和动态代理调用。编译和单测**不需要厂商 JAR、私有 Maven 仓库或额外 SDK 下载**；车机提供运行实现。未使用的 GKUI Policy 恢复声明模块已删除。见 [SDK 说明](docs/ECARX_SDK_CONTEXT.zh-CN.md)。

---

## 1. 工具链与原生库前置

仓库通过 [mise.toml](mise.toml) 固定 JDK 21 LTS、Rust、Node.js、Android 命令行工具、CMake、Python、ast-grep 和 detekt 的具体版本；SDK 平台、Build-Tools 与 NDK 包版本也在该文件维护。Android Studio 的 Gradle JDK 选择 `mise exec -- printenv JAVA_HOME` 输出的路径。主应用最低 API 28，正式环境是 Android 9，较高版本用于测试。

准备好主机 C/C++ 编译器后，在仓库根目录运行下列命令。已有 SDK 且包含 `cmdline-tools/17.0` 时，可先用 `mise link android-sdk@17.0 /已有的/Android/SDK` 复用。

```sh
mise trust
mise run setup
mise run build
mise run test
```

`mise run sdk` 准备 Platform-Tools、Android API 37 和 Build-Tools 36.0.0。`mise run ndk` 还会安装 NDK 28.2.13676358。首次安装按 sdkmanager 提示确认许可。`mise run build` 自动完成这些步骤，再构建并核验 ARM64 原生库，最后用 Gradle Wrapper 打包。`mise run test` 顺序运行 Python 工具、Rust 和 Android JVM 测试；`mise run architecture`、`mise run detekt` 可独立运行。完整入口见[任务表](docs/BUILD.md#mise-tasks)，多 ABI 构建见[原生库准备](docs/BUILD.md#prepare-rust-android-inputs)。

以下 Gradle 命令统一用 `mise run gradle` 执行，确保终端无需预先激活 mise 也能使用固定工具链。Gradle Wrapper 继续管理 Gradle 本身；Android Studio、主机 C/C++ 编译器仍由系统提供。`.env` 的签名与认证输入继续由 Gradle 读取，mise 不会向所有任务加载它。

**国内网络**：`repo.maven.apache.org` / `dl.google.com` 可能不可达，需在 `settings.gradle.kts` 或 `init.gradle` 里配镜像，否则首次同步会长时间卡住。

---

## 2. 第一步：取 AOSP 默认 platform 密钥

### 为什么

目标车机的平台证书已与下面给出的 AOSP 默认 platform 证书指纹核对。`test-keys` 字样本身不足以证明平台签名相同；应比较该车机的实际证书。
只有证书匹配，才满足相应 `signature` 权限的签名条件；其他权限、服务及硬件是否可用仍需在应用诊断中核对。

> ⚠️ 该密钥对**是公开的**，就在 AOSP 源码树里，任何人都能取得。所以「保密」在这里毫无意义；
> 但也因此：**只在你自己的车机上这么用**。

### 下载

AOSP 源码树中的位置：`build/target/product/security/platform.pk8`（私钥，PKCS#8 DER）与
`platform.x509.pem`（证书）。

以下下载、转换和指纹核对命令在仓库外执行，完成后回到仓库根目录运行 Gradle。

```sh
# 规范来源（aosp-mirror 只读镜像）
curl -LO https://raw.githubusercontent.com/aosp-mirror/platform_build/master/target/product/security/platform.pk8
curl -LO https://raw.githubusercontent.com/aosp-mirror/platform_build/master/target/product/security/platform.x509.pem

# 也可直接从任意 AOSP 检出里复制：
#   build/target/product/security/platform.{pk8,x509.pem}
```

### 转成 Gradle 能用的 keystore

```sh
openssl pkcs8 -inform DER -nocrypt -in platform.pk8 -out platform.key.pem
openssl pkcs12 -export -in platform.x509.pem -inkey platform.key.pem \
        -name aosp-platform -out platform.p12 -passout pass:android
keytool -importkeystore -srckeystore platform.p12 -srcstoretype PKCS12 \
        -srcstorepass android -destkeystore platform.jks \
        -deststorepass android -destkeypass android -alias aosp-platform
```

★ **转换本身即校验**：`pkcs12 -export` 在公私钥不匹配时会直接报错。它成功，就说明 `pk8` 与 `pem` 确是同一对。
（`keytool` 可能警告 `MD5withRSA 已弃用`——AOSP 默认密钥年代久远，属正常，不影响签名。）

### 校验证书指纹

```sh
keytool -list -v -keystore platform.jks -storepass android | grep SHA256
```

应当看到（与本车机 `framework-res` 相同）：

```text
SHA256: C8:A2:E9:BC:CF:59:7C:2F:B6:DC:66:BE:E2:93:FC:13:F2:FC:47:EC:77:BC:6B:2B:0D:52:C1:1F:51:19:2A:B8
```

指纹对不上 ⇒ 车机固件换过密钥，本移植版这套权限方案**不适用于该车机**，不要继续。

---

## 3. 第二步：准备 MFi 运行时资产

### 为什么必需

CarPlay 需要可用的认证后端。使用公开 APK 时，可在安装后[导入本地身份](docs/FEATURES.zh-CN.md#14-安装升级与认证身份)。只有本地车测需要预置身份时，才为该次构建指定 `COPLAY_AUTH_ASSETS_DIR`。收到这类 APK 的人可以提取身份文件。

身份只在首次启动时从 APK 复制到应用私有目录 `no_backup/offline-mfi/`，之后一律从磁盘读取。所以同包名、同签名的公开 Release 覆盖升级会保留它，见下文「首装与升级」。全新安装或清除应用数据后，需要重新首装带身份的本地包，或在「设置 › 高级 › MFi 证书与签名目标」中导入 `identity.pk8` 与 `certificate.p7b`（应用会先校验私钥与证书匹配，再原子替换）。身份和签名密钥应位于仓库外，并由提供者核对其使用、再分发权限。

### 目录结构

```text
runtime-assets/
└── offline-mfi/
    ├── identity.pk8      # PKCS#8 DER 私钥
    └── certificate.p7b   # Apple 签发的证书链（PKCS#7）
```

用 `COPLAY_AUTH_ASSETS_DIR` 指向这个目录（**绝对路径**）。

### 四条获取路径

| 路径 | 说明 |
| --- | --- |
| **实体 MFi 芯片 + CH341 I2C 桥** | 上游作者的开源转接板：<https://github.com/shilapi/ch341-to-mfi-chip> |
| **板载 I2C 直连 MFi 芯片** | 直接把芯片接在车机的 `/dev/i2c-N` 上 |
| **Remote MFi 服务** | 把一台远程服务当作 MFi 芯片调用（上游 README 的 `Remote MFI` 一节） |
| **离线身份文件** | 即上面那两个文件。上游部分历史实验包曾使用公开 Carlinkit 固件中恢复的身份；当前本仓库公开 APK 不内置它们 |

> **本地身份输入的边界**：确认所提供文件的来源与使用权限。任何拿到内置身份的 APK 的人都能提取其私钥；分享这样的 APK 同时也会分享身份。上游历史实验身份的来源说明不代表所有本地输入均来自该固件，也不授予再分发许可。

### 构建检查

当前 `app/build.gradle.kts` 的行为是：

1. `:app:assembleStandaloneDebug` 与 `:app:assembleStandaloneRelease` 要求显式设置 `COPLAY_AUTH_ASSETS_DIR`，并检查两个身份文件存在且非空。
   `:app:assembleDebug` 和 `:app:assembleRelease` 不要求身份输入；Release 仍需要 Android 签名配置。
2. `rejectBundledCredentials` 白名单：APK 打包时会拒绝白名单之外的一切凭据容器
   （`*.pk8` / `*.p7b` / `*.key` / …），防止凭据被误塞进仓库或产物。
3. 只请求 `test*` 或 `kover*` 任务时忽略 `COPLAY_AUTH_ASSETS_DIR`（含 `.env`）。同时请求组装或其他任务时，这条例外不适用。

**普通 Debug 和 Release 任务也会读取身份目录。** [应用构建脚本](app/build.gradle.kts)先读环境变量，未设置时回退到根目录的 `.env`。若其中已有路径，`unset COPLAY_AUTH_ASSETS_DIR` 会重新启用该路径。构建无内置身份的包时，给命令显式传入空字符串。

### 用 `.env` 保存本地输入

签名与 MFi 身份也可以写进仓库根目录的 `.env`，省去每次 `export`。`.env` 已被 `.gitignore` 忽略，提交的模板是 [`.env.example`](.env.example)：

```sh
cp -n .env.example .env
# 填好绝对路径后直接构建，不用再设环境变量
mise run gradle :app:assembleStandaloneRelease
```

Android 签名与 MFi 输入独立配置。Debug 默认使用调试签名，Release 需要有效签名配置。公开发布工作流签署 APK，并显式清空 MFi 输入。

---

## 4. 第三步：构建

```sh
# Release：使用与已安装车测包一致的平台签名
export ANDROID_KEYSTORE_PATH=/absolute/path/to/platform.jks
export ANDROID_KEYSTORE_PASSWORD=android
export ANDROID_KEY_ALIAS=aosp-platform
export ANDROID_KEY_PASSWORD=android
COPLAY_AUTH_ASSETS_DIR="" mise run gradle :app:assembleRelease
# → app/build/outputs/apk/release/CoPlay-v<versionCode>-arm64-v8a-release.apk（默认仅 ARM64；加 -PcoplayAbis=arm64-v8a,armeabi-v7a,x86_64 可按需打出多 ABI）

# 普通源码 Debug
COPLAY_AUTH_ASSETS_DIR="" mise run gradle :app:assembleDebug
# → app/build/outputs/apk/debug/CoPlay-v<versionCode>-arm64-v8a-debug.apk

# 仅在本地独立车测时显式注入身份
COPLAY_AUTH_ASSETS_DIR=/absolute/path/to/runtime-assets mise run gradle :app:assembleStandaloneDebug
# → app/build/outputs/apk/debug/CoPlay-v<versionCode>-arm64-v8a-debug.apk

# 首装包：Release 包名 + 身份，之后由 GitHub 公开 Release 覆盖升级（签名变量同上）
COPLAY_AUTH_ASSETS_DIR=/absolute/path/to/runtime-assets mise run gradle :app:assembleStandaloneRelease
# → app/build/outputs/apk/release/CoPlay-v<versionCode>-arm64-v8a-release.apk（含身份，不要分享）
```

Release 默认开启 R8 代码与资源优化，主应用保留名称和源码调试信息供诊断使用。
构建后保存对应的 `app/build/outputs/mapping/release/mapping.txt`；内联、类合并后的堆栈仍需它还原。
GitHub Release 附带 `CoPlay-v<versionCode>-mapping.txt`，并将它纳入 `SHA256SUMS.txt`，详见 [构建说明](docs/BUILD.md#build-a-release-apk)。

### 首装与升级

1. 使用公开 Release 时，安装后按[车主手册](docs/USER-GUIDE.zh-CN.md#安装mfi-与备份)配置认证。若使用含身份的本地 `assembleStandaloneRelease` 首装包，先打开一次 CoPlay，让应用将身份写入 `no_backup/offline-mfi/`。
2. 此后在「设置 → 系统与关于」检查更新，或手动安装 GitHub Release 中对应本机 ABI 的 `CoPlay-v<versionCode>-<abi>-release.apk`。公开包不含身份，沿用磁盘上的那份。
3. 应用内更新只对 Release 包名 `run.jianyun.coplay` 开启，读取 `jianyun8023/coplay-ecarx` 最新 Release 的 `coplay-update.json`（CI 生成，含 tag、各 ABI 的 APK 名与 Release 正文作为更新说明；按本机 ABI 选对应平台的包）。Release tag 必须是 `v<versionCode>`（CI 会校验），比安装的 versionCode 大才算新版本。发布后再改 Release 正文不会更新 `coplay-update.json`，需重新生成并上传清单，手动运行工作流只生成 Actions 产物。国内网络可在「设置 → 系统与关于 → 下载来源」选加速站或自动切换。
4. 首装包的 versionCode 不能高于随后要装的公开 Release，否则 Android 拒绝降级。
5. 不要卸载或清除数据；身份丢失时用设置里的导入功能恢复。

- 应用包名：release = `run.jianyun.coplay`；debug = `run.jianyun.coplay.dev`（**两个是不同应用，可共存**）。
- ⚠️ **构建路径优先用纯 ASCII**。包含中文的路径会让 `dexdump` / `apktool` **静默失败**
  （返回码 0 但没有输出），也会触发 AGP 的路径检查。

---

## 5. 第四步：校验产物

先选定一个具体 APK，替换下面的版本号；本轮车机／小米 8 验证优先使用 ARM64。
以下为 Linux／macOS 命令；Windows 的 Build-Tools 可执行文件分别是 `apksigner.bat` 和 `aapt2.exe`。

```sh
BT="$ANDROID_HOME/build-tools/36.0.0"
APK="app/build/outputs/apk/release/CoPlay-v<versionCode>-arm64-v8a-release.apk"

# ① 签名证书是不是那一把
"$BT/apksigner" verify --print-certs "$APK" \
    | grep "SHA-256 digest"
#   期望 c8a2e9bc…92ab8

# ② 版本号 / 包名 / 权限声明
"$BT/aapt2" dump badging "$APK" \
    | grep -E "^package|uses-permission.*(BLUETOOTH|car\.|ecarx|cevt)"

# ③ 公开源码构建应无身份文件；显式本地车测包才应包含所选两个文件
unzip -l "$APK" | grep -i offline-mfi

# ④ 确认产物里没有夹带私钥
unzip -l "$APK" | grep -iE "\.jks|\.keystore|\.p12|\.pem"
#   期望：无输出
```

发布前建议把上面四条跑一遍。项目开发中还用了两个不随仓库分发的自检脚本（DEX 字符串池基线、
类集合差异），它们依赖本机的真机转储与历史 APK，因此没有放进仓库；正常构建不需要它们。

---

## 6. 签名与权限的关系（原理）

背下来这三条，能避免绝大多数误判：

1. **安装校验的是 APK 内的证书链，不是私钥。** 私钥只在签名那一刻用一次，**从不随 APK 分发**。
   ⇒ 「别人没有签名私钥」不影响本项目的 APK 安装。
2. **平台级权限取决于「证书是否等于 `framework-res` 的证书」**，与密钥是否保密无关。
3. **换证书就不能覆盖安装。** 同一包名应继续使用原签名以保留设置和私有认证数据；签名不同的包不能直接覆盖。不要为解决签名不匹配而先卸载现有应用。

因此，应以本车实际平台证书与应用诊断中的授权状态为准，保持升级时签名一致。签名匹配不能证明某个厂商服务或硬件接口已经实现。

---

## 7. 常见问题

| 现象 | 原因 / 处理 |
| --- | --- |
| 能装但车机交互功能全无 | 没用 platform 密钥签名 ⇒ 见第 2 节 |
| 能装但 CarPlay 连不上 | 缺 MFi 身份，或身份文件不对 ⇒ 见第 3 节 |
| `assembleStandaloneDebug` 报缺少认证文件 | `COPLAY_AUTH_ASSETS_DIR` 路径不对，或两个文件缺失/为空 |
| 覆盖安装被拒（`INSTALL_FAILED_UPDATE_INCOMPATIBLE`） | 使用与现有应用一致的签名重新构建，保留已安装应用和数据 |
| Gradle 报 Kotlin 编译错误但源码没问题 | 增量缓存损坏 ⇒ `mise run gradle --stop` 后删 `build/` |
| `dexdump` / `apktool` 无输出 | 路径含中文 ⇒ 换纯 ASCII 路径 |
| Gradle 同步卡在下载 | 国内网络 ⇒ 配 Maven 镜像 |
| 装了 EasyPlay 又想装 CoPlay | **两者只能装一个**，先卸载另一个；强停会残留 USB 授权 |

---

## 8. 不要做的事

- ❌ **不要**把 `runtime-assets/`（MFi 身份）或任何签名 keystore 提交进 Git。
  仓库的 `.gitignore` 已硬排除 `*.jks` `*.keystore` `*.pk8` `*.p7b` `*.p12` `*.pem` `*.key` `*.apk` `*.aab`，
  但**未跟踪文件仍可能被 `git add -A` 带进来**——提交前请再确认一次。
- ❌ **不要**为了绕开凭据检查去改 `rejectBundledCredentials` 或 `assembleStandaloneDebug` 的闸门。
- ❌ **不要**把预编译 APK 附到源码仓库里当作「源码发布」——两者性质不同，说明也不同（见 README 第二节）。
- ❌ **不要**用这套密钥去签别人的设备要用的应用。
- ❌ **不要**在 Gradle 运行时改源码。

---

## 9. 交付前检查清单

- [ ] `apksigner verify --print-certs` 的 SHA-256 = `C8:A2:E9:BC:…:2A:B8`
- [ ] 公开 Release 的 `unzip -l` 中没有 `assets/offline-mfi/` 或任何认证身份；显式本地车测包的两个文件与外部输入一致
- [ ] `unzip -l` 里**没有** `.jks` / `.keystore` / `.p12` / `.pem`
- [ ] 版本号已递增（`versionCode` / `versionName`），且与上一个发布版本不同
- [ ] 复核类型增删符合本次改动；不打包厂商实现或测试夹具
- [ ] `git status` 干净、`.gitattributes` 已钉死换行符
- [ ] Release 说明准确声明实际认证输入；当前公开构建不内置 MFi 身份
- [ ] 随二进制提供源码归档、GPL/AGPL 许可全文及适用第三方声明；APK 已打包 `assets/licenses/`，可从「关于 → 许可证与源码」离线查看。Actions 发布附件包含 `CoPlay-licenses.zip`、`CoPlay-source.tar.gz`、`SOURCE-REVISION.txt` 与校验和；本地修改包还须提供实际使用的修改后源码，见 [第三方声明](docs/THIRD_PARTY_NOTICES.md)
