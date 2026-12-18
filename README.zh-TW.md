<div align="center">
  <img src="docs/screenshots/coplay-icon.png" width="80" height="80" alt="CoPlay Icon" />
  <h1>CoPlay</h1>
  <p><strong>面向領克 01 ／ 億咖通 ECARX 753（高通 820A）車機的無線與有線 Apple CarPlay 座艙應用程式</strong></p>

  <p>
    <a href="https://github.com/jianyun8023/coplay-ecarx/actions/workflows/android.yml"><img src="https://github.com/jianyun8023/coplay-ecarx/actions/workflows/android.yml/badge.svg" alt="Android Checks" /></a>
    <a href="https://github.com/jianyun8023/coplay-ecarx/releases"><img src="https://img.shields.io/github/v/release/jianyun8023/coplay-ecarx?label=Release&color=0069ED" alt="GitHub Release" /></a>
    <img src="https://img.shields.io/badge/Android-9%20(API%2028)-3DDC84" alt="Android 9 API 28" />
    <img src="https://img.shields.io/badge/Target-ECARX%20753%20%2F%20820A%20(arm64--v8a)-C09F70" alt="ECARX 753 820A" />
    <img src="https://img.shields.io/badge/Core-Rust%20%2B%20Kotlin-DEA584" alt="Rust + Kotlin" />
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0%20%2F%20AGPL--3.0-blue" alt="License" /></a>
  </p>

  <p>
    <a href="README.md">简体中文</a> · <strong>繁體中文</strong> · <a href="README.md#english">English</a>
  </p>
  <p>
    <a href="https://github.com/jianyun8023/coplay-ecarx/releases/latest"><strong>下載最新版</strong></a> ·
    <a href="docs/USER-GUIDE.zh-CN.md">車主使用說明（簡中）</a> ·
    <a href="docs/FEATURES.zh-CN.md">功能與使用說明（簡中）</a> ·
    <a href="BUILD.md">移植版建置與簽章</a> ·
    <a href="docs/ARCHITECTURE.zh-CN.md">技術架構</a> ·
    <a href="docs/RUST_CORE_REMAINING.zh-CN.md">目前驗收矩陣</a> ·
    <a href="docs/README.md">文件索引</a>
  </p>
</div>

---

**安裝提示**　首次安裝請先準備 MFi 認證身分，公開 APK 未內含認證檔。已安裝相同簽章 CoPlay 的使用者可直接覆蓋升級，保留設定與認證身分。

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/screenshots/cockpit-home-dark-api28.webp">
  <source media="(prefers-color-scheme: light)" srcset="docs/screenshots/cockpit-home-light-api28.webp">
  <img alt="CoPlay 座艙主頁預覽" src="docs/screenshots/cockpit-home-dark-api28.webp" width="100%">
</picture>

首頁同時顯示連線狀態、轉向與車道、音樂進度及四項車輛讀數。點選「開啟 CarPlay」即可回到投影畫面。

| 日間 | 夜間 |
| :---: | :---: |
| ![啟動與連線 · 日間](docs/screenshots/startup-light-api28.webp) | ![啟動與連線 · 夜間](docs/screenshots/startup-dark-api28.webp) |
| ![連線設定 · 日間](docs/screenshots/settings-connection-light-api28.webp) | ![連線設定 · 夜間](docs/screenshots/settings-connection-dark-api28.webp) |

首頁為 OP3Car 測試機實際截圖（Android 9，1920 × 1080）。啟動頁與設定頁由 Android 9 介面測試產生（1920 × 944）。 [比較日夜首頁](docs/screenshots/cockpit-home-api28.webp) · [實車驗證進度](docs/RUST_CORE_REMAINING.zh-CN.md)

## 專案簡介

**CoPlay** 讓你在領克車機上使用 iPhone 的無線／有線 CarPlay 導航、音樂、Siri 與通話。專為**億咖通（ECARX）753 系統版本**（領克高通驍龍 820A 平台，Android 9 / API 28）打造，目前於 **2021 款領克 01** 驗證，其他同平台車機的相容性請參閱[驗收矩陣](docs/RUST_CORE_REMAINING.zh-CN.md)。

CoPlay 使用獨立套件名稱 `run.jianyun.coplay`（除錯版 `.dev`），可與舊版 DiPlay 並存安裝。[GitHub Releases](https://github.com/jianyun8023/coplay-ecarx/releases) 提供公開發佈包與舊版 DiPlay 歷史發行紀錄。

## 核心特性

- **原生車規級寬螢幕座艙**：針對 1920×1080 橫向車機螢幕設計大字級、低密度原生介面，支援夜間（啞光炭灰＋香檳金）與日間（冷白＋亮藍）雙主題，可自動跟隨車機日夜狀態或車外光線。主頁同畫面整合連線控制、即時轉向與車道指引、專輯封面播控及 4 項可自訂原車車況（油量、續航、車速、車門、胎壓等），並提供車機桌面導航小工具、懸浮球與三指下滑快捷控制面板。
- **儀表板（DIM）與 HUD 深度聯動**：支援將 CarPlay 轉向箭頭、剩餘距離、道路名稱、預計到達與有效車道指引即時投送至原車儀表與 HUD；支援獨立副螢幕儀表地圖（關閉／導航時顯示／始終顯示）與儀表安全區域拖曳校準；支援「CoPlay 直接接管」與「Android 標準（相容 HYWebview）」雙媒體整合模式輸出歌名與封面。
- **穩定無線重連與原車音訊協同**：支援車載熱點（自動開啟熱點、優先 5 GHz、預設保持車機 Wi-Fi 關閉防止掃描斷線）、既有 Wi-Fi 同網段及 USB 有線連線；支援隨車啟動與藍牙自動回連；方向盤語音鍵支援直接短／長按或 HY 模擬按鍵喚醒 Siri；CarPlay 期間可僅停用原車藍牙媒體並保留原車藍牙電話，導航播報壓低音樂或共同播報跟隨車機與 iPhone。
- **Rust 核心與零 ADB 架構**：AirPlay／RTSP／bplist、配對與控制流加解密、MFiSAP、iAP2、USB NCM、音訊與視訊排程及連線恢復均由跨平台 **Rust 核心（`carplay-core`）** 驅動，Kotlin 薄宿主僅負責 Android 介面與系統適配；ECARX 介面透過執行時反射及動態代理存取，編譯與單元測試不需要廠商 JAR；**執行、權限檢查與恢復全程不依賴 ADB**。內建區域網路掃碼備份設定、掃碼匯出脫敏診斷報告與應用程式內簽章校驗更新。

## 環境與前置條件

| 項目 | 要求與說明 |
| --- | --- |
| **適用車機** | 億咖通 **ECARX 753**（高通 820A，`arm64-v8a`，Android 9 / API 28）。預設僅發佈 ARM64 APK；`armeabi-v7a` 與 `x86_64` 改為按需顯式建置（`-PcoplayAbis=...`），其他 Android 版本僅用於除錯。 |
| **平台簽章與權限** | 儀表投送、媒體整合、系統級自動熱點等能力需匹配車機平台簽章憑證，詳見[建置與簽章說明](BUILD.md)與[權限清單](docs/ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md)。 |
| **iOS 版本門檻** | **儀表與 HUD 轉向／距離／車道提示**需 **iOS 17.4+**（導航中繼資料通道）；**儀表地圖畫面**系統自 **iOS 16.4+** 支援，高德地圖另要求 **iOS 17.4+ 且 iPhone 12 或更新機型**。 |
| **MFi 認證身分** | 公開 GitHub Actions Release APK **不內建** MFi 認證身分。全新安裝或清除資料後，需在 **設定 → 系統與關於**匯入自備的 `identity.pk8` 與 `certificate.p7b`（或設定支援的硬體／遠端認證後端）。 |

## 快速上手與升級必讀

詳細連線步驟、日常設定與排錯請見 **[車主使用說明](docs/USER-GUIDE.zh-CN.md)**；功能邊界與實車截圖記錄見 **[功能與使用說明](docs/FEATURES.zh-CN.md)**（兩份皆為簡體中文）。

1. **首次連線建議優先使用無線配對**：開啟 iPhone 藍牙與 Wi-Fi 並與車機藍牙配對，在 CoPlay **設定 → 連線**選擇「車載熱點（推薦）」儲存設定後連線。若本車 CarPlay 紀錄首次透過 USB 建立，改無線前須先在 iPhone CarPlay 設定中刪除本車紀錄，再重新進行無線配對。已設定無線時，插入 USB 預設不接管（開關位於 **連線 → 自動連線**）。
2. **自動熱點保護與開機啟動**：開啟自動熱點後預設啟用「保持車機 Wi-Fi 關閉」（iPhone 的 Wi-Fi 仍須保持開啟）；關閉保護項時，若 CarPlay 正在使用熱點，車機 Wi-Fi 延至下次車輛啟動恢復。開機直達 CarPlay 與桌面等待行為見[啟動說明](docs/STARTUP_PRIORITY_AND_SYSTEM_APP.zh-CN.md)。
3. **覆蓋升級切勿先解除安裝**：同套件名稱（`run.jianyun.coplay`）、同簽章且版本號不低於已安裝版本時直接覆蓋安裝即可，設定與私有目錄內的離線 MFi 身分會自動保留。**不要先解除安裝。**
4. **問題回報與診斷**：遇到異常時，請於駐車狀態下前往 **設定 → 系統與關於 → 診斷**執行權限檢查、儲存診斷報告或用手機掃碼下載報告。

## 常用設定速查

| 功能需求 | 需要開啟或調整的設定 |
| --- | --- |
| **儀表和 HUD 導航提示** | **設定 → 導航與儀表 → 億咖通導航**，開啟「HUD／儀表導航提示」。手機提供的車道指引隨提示輸出，儀表地圖可單獨關閉 |
| **高德車道與路口放大圖** | **系統與關於 → 工程實驗室 → 顯示（實驗性）**，開啟「高德車道輔助辨識」補充缺少的車道提示。如需在儀表地圖顯示大圖，再開啟「高德路口放大圖」。見[辨識與排查（簡體中文）](docs/features/cluster-navigation.md#高德车道辅助识别与路口放大图) |
| **歌曲資訊和封面** | **設定 → 音訊 → 車機媒體整合**，選擇「CoPlay 直接接管」或「Android 標準」，歌曲資訊與封面隨所選後端輸出 |
| **日夜模式自動切換** | 億咖通車機預設「跟隨車機」；需依環境光切換可在 **設定 → 顯示 → 顯示與效能** 選擇「跟隨車外光線」（App 外觀可於 **系統與關於**獨立設定） |
| **音樂走 CarPlay、保留藍牙電話** | **設定 → 音訊 → 音訊路由 → 聲音異常排查**，開啟「CarPlay 期間停用藍牙媒體」，關閉「透過車輛藍牙播放 CarPlay 音訊」 |
| **導航壓低音樂或共同播報** | **設定 → 音訊 → 音訊路由**，預設開啟「導航聲音跟隨 iPhone 和車機」；手機地圖選播報方式，車機調導航音量，修改開關後重新連線生效 |
| **開機自動連線** | **設定 → 連線 → 自動連線**，開啟啟動開關並選擇無線與目標 iPhone；車機熱點需儲存設定並按需開啟自動熱點 |
| **方向盤語音鍵喚醒 Siri** | **設定 → 車輛與操控 → 方向盤按鍵**，開啟「方向盤喚醒 Siri」：直接接管模式選短按／長按；HY 代理模式選 `155/156` 或 `312/303`（不提供按鍵學習；未連線 CarPlay 或通話中不接管；既有 Siri 捷徑不受總開關影響） |
| **在車機上接打電話** | 在 CarPlay 畫面接聽／掛斷，聲音走 CarPlay，音樂與導航自動避讓；車機電話畫面與儀表電話卡屬於原車獨立電話堆疊 |

> **與 HYWebview（`com.hyphp.hywebview`，適配版本 3.6.1）配合說明**：選擇「CoPlay 直接接管」時，請在 HY 關閉媒體接管及同一語音鍵的方控接管；選擇 HY 代理模式時，請在兩邊選擇相同的 Siri 模擬按鍵（`155/156` 或 `312/303`）。修改設定後請依畫面提示重新連線。

## 開發與建置參考

倉庫透過 [`mise.toml`](mise.toml) 固定 JDK 21、Rust `1.97.1`、Android SDK／NDK `28.2.13676358` 與檢查工具版本（`mise trust && mise run setup && mise run build && mise run test`）。詳見：[介面設計規範](DESIGN.md)、[移植版建置與簽章說明](BUILD.md)、[通用建置指南](docs/BUILD.md)、[技術架構](docs/ARCHITECTURE.zh-CN.md)、[SDK 適配說明](docs/ECARX_SDK_CONTEXT.zh-CN.md)與[文件索引](docs/README.md)。

## 致謝、授權與免責聲明

- 基於 [DiPlay](https://github.com/shihabal3amri/DiPlay)、[DiPlay-ECARX](https://github.com/jiopia/DiPlay-ECARX) 和 [xcertplay](https://github.com/shilapi/xcertplay)（GNU GPL-3.0），部分介面改編自 [DiAuto](https://github.com/shihabal3amri/DiAuto)（GNU AGPL-3.0）。完整授權與第三方聲明見 [LICENSE](LICENSE)、[NOTICE.md](NOTICE.md) 及 [docs/THIRD_PARTY_NOTICES.md](docs/THIRD_PARTY_NOTICES.md)。
- Based on LIVI by Lasse Heitgres (https://github.com/f-io/LIVI)
- CarPlay 及相關標識屬於 Apple Inc.；本專案與 Apple、領克、吉利、億咖通無隸屬、贊助或背書關係。
