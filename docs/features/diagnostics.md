# 7. 诊断

[返回功能与使用说明](../FEATURES.zh-CN.md)

**权限检查**：进入 **设置 → 系统与关于 → 诊断 → 权限检查**，可查看平台签名、应用 UID、各项权限的实际授予和功能访问状态。支持只读刷新；未授予与系统未提供分开显示，检查结果也会加入导出报告。

## 7.1 保存诊断报告

**怎么用**：**设置 → 系统与关于 → 诊断 → 保存诊断报告**。报告包含连接、仪表、媒体、按键的关键判定行，可在没有 ADB 的车机上直接导出。

![v142 实车诊断设置](../screenshots/38-car-diagnostics-v142.png)

可保存到默认位置、选择保存位置，或在手机上取得报告；导出后确认拿到文件。复现前可开「调试日志」补充细节。普通模式会合并重复握手、音频、权限与 MQTT 记录，健康统计降低频率，关键变化与失败仍保留；日志变少不代表没有发生播报。报告不会自动上传。

日志的绝对时间使用 UTC，包含日期和毫秒，例如 `2026-12-12T02:15:30.123Z`。导出文件名含构建号和 UTC 时间。报告列出导出端的版本、构建号与源代码提交，`buildMatch` 标示每段会话日志是否来自同一构建。旧会话日志保留原来的时间字段，文件段标记 `timestamps=legacy`。

同一份报告可能包含升级前的会话。要区分两次连接或确认失败阶段，按[诊断报告定位步骤](../cookbook/recipes/trace-connection.md)核对每段日志。

## 7.2 报告里值得先看的行

| 关键词 | 说明 |
| --- | --- |
| `Cluster map:` / `Cluster lifecycle:` / `DIM guidance started` | 仪表画面、宿主生命周期与 DIM 导航是否真的起来了 |
| `transport=wireless` / `transport=wired` | 当前实际走的通路 |
| `USB fallback pending` / `USB detached: wireless preference` | USB 拔出后的回落判定 |
| `iap2 rx=0x4e0d wireless-carplay-update available=false/true` | iPhone 是否同意无线 CarPlay（false = iPhone 侧拒绝） |
| `iap2 no wireless transport after 60000ms` / `wireless CarPlay never started` | 60 秒等待窗口到点，界面已给出明确失败原因 |
| `bootstrap phase=` / `bootstrap stall` | 握手到达和缺失的阶段；与超时提示一起区分蓝牙链路、认证或手机未响应 |
| `Wireless startup timeline` / `LAUNCHER_FIRST_BATCH` | 开机、热点、握手、首帧及稳定帧的开机后时间点；`LAUNCHER_FIRST_BATCH_MISSED` 表示未等到桌面首批服务广播 |
| `Wireless startup metrics` | 按开机、进程、控制器和连接代次汇总首帧与稳定帧耗时；缺少证据显示 `unknown`，口径见[启动采样](../CARPLAY_STARTUP_SAMPLING.zh-CN.md) |
| `Car Wi-Fi client:` / `softApClients=` | 车机 Wi-Fi 保存状态、热点保护开关和热点客户端数；结合握手日志判断手机是否接入，`unknown`／`unavailable` 不等于零客户端 |
| `navigationFollowsIphone=` / `Audio: navigation route=` | 导航是否跟随手机，以及 `car`／`music` 实际通道，结合手机地图的压低／共存模式判断 |
| `Car volume groups` / `Android music` | 保存报告时车机媒体和导航的档位、混入音乐时的相对衰减，以及 Android 音乐流的档位和静音状态。两种档位不一定使用同一刻度 |
| `Focus primary` / `Audio: focus volume` | `outputGains` 显示焦点协调器记录的各输出音量系数，`MEDIA=0.2` 表示音乐降至两成，`MEDIA=1.0` 表示应用焦点逻辑未降音。对照 `target` 和 `accepted` 查恢复请求是否被接受。无法据此测出功放实际响度 |
| `Focus navigation` | `iphoneDuck` 是手机的降音请求状态，`heldMs` 是本次导航焦点已持有的时间。`navigationOutputs` 列出当前导航通路、是否检测到声音和目标衰减值 |
| `Audio reselect` | 仅在 CoPlay 已接入 ECARX 媒体中心时可用，每次确认只请求一次，不调节系统音量。对照操作前和约 6 秒后的状态，车机接受请求后仍需试听确认 |
| `Audio: stream start` / `Audio: stream stop` | 按流类型核对启动、同类替换（`setup-replaced`）、拆流（`teardown`）和会话结束（`session-closed`）。拆流时手机的播放元数据仍可能显示播放中 |
| `Audio: levels` / `Audio: phone duck` | 对照手机压低请求、焦点事件与车机音量档位。档位异步读取，`eventAt` 为触发时间，行首为采样时间。`globalMusicActive` 包含其他应用 |
| `Audio: output` / `Audio outputs` | 音乐与导航的 `inputPeak16` 为解码后、应用增益前的窗口峰值，0 表示静音，32768 为满幅，`none` 表示没有样本。只记录数值。结合写入帧数 `written`、播放进度 `advanced`、路由和增益定位，无法推断扬声器实际响度 |
| `car hotspot still off; waiting for the car to turn it back on` | 熄火下车后在等车机恢复热点，属于预期的被动等待，见 [2.2](connection.md#22-自动连接) |
| `Screen, car power and media commands` | 屏幕与主屏电源、整车使用模式、车门、音频焦点、iPhone 播放状态与每条媒体命令的来源；`Music pause trigger=` 记录暂停开关是否发出 |
| `Night guess … basis=` / `CarPlay switched … reason=` | 冷启动日夜推测的依据和每次切换的原因 |
| `Video: decoder=` / `Video stream=111: decoder=` | 主屏与仪表各自的解码器和尺寸（v147 起仪表行带 `stream=111`，仪表应为 `size=1920x720`） |
| `software decoder fallback` / `available again` | 硬件解码器被拒后改用软件解码，以及之后切回硬件 |
| `video fanout` / `mirrors share this decoder` | 仪表地图同时显示在别处时共享解码器的绘制统计，每 5 分钟一行 |
| `QTI low-latency fallback … for this session` / `decoder kept, no frame queued yet` | 高通低延迟回退的范围，以及冷启动溢出时保留了解码器 |

## 7.3 排错表

| 现象 | 最可能的原因 | 动作 |
| --- | --- | --- |
| 仪表没有箭头 | 「HUD／仪表导航提示」没开，或车机未识别为亿咖通 | 确认卡片存在 → 开启开关 → 重新开始一次导航 |
| 开了镜像后箭头/歌曲没了 | 整屏镜像盖住了仪表卡片 | 关闭「整屏镜像到仪表」 |
| 声道不对、音乐从手机出 | 蓝牙媒体让位与"通过车辆蓝牙播放"配置冲突 | 按 [4.2](media-audio.md#42-蓝牙媒体让位默认开启) 重设后重连 |
| 导航无声、音乐过低或播报时顿一下 | 播报模式、导航音量或声音通路不合适 | 确认「导航声音跟随 iPhone 和车机」已开启并重连，核对手机播报模式和车机导航音量，见 [4.4](media-audio.md#44-导航播报与音量) |
| CarPlay 音乐和导航同时持续很轻 | 需区分应用降音、手机输出和车机媒体通路 | 停车后先调低音量，保持音乐播放并保存报告。在 ECARX 车机上等通话、Siri 和播报结束，点「设置 → 系统与关于 → 诊断 → 重新选择 CoPlay 音源」。试听 10 秒后再保存报告，记下是否恢复 |
| 焦点、导航音量或导航音频流设置不见了 | 跟随 iPhone 和车机时隐藏手动项 | 优先在车机调导航音量；需手动排查时先关闭跟随开关 |
| 车机不自动连接其他 Wi-Fi | 自动热点默认保持车机 Wi-Fi 客户端关闭 | 关闭「保持车机 Wi-Fi 关闭」；CarPlay 正用热点时延后到下次车辆启动恢复 |
| 冷启动后仍停在首页或 Siri 键无反应 | 配置未满足直达条件，或车机服务尚未启动 | 核对 [2.2](connection.md#22-自动连接) 的条件；从冷启动记录到异常，保存报告并注明短按／长按 |
| 插线仍切走无线 | USB 自动接管开启，或默认连接方式为 USB | 在 **连接 → 自动连接**核对两个设置；关闭接管仍异常时保存报告 |
| 日夜不跟车 | 车机没有日夜信号，退回了系统 | 保存诊断报告，查看 `Vehicle day/night backend=` 和 `reason=`；临时可改用「定时切换」 |
| 无线一直卡在连接 | iPhone 拒绝或未发起传输 | 看 [2.5](connection.md#25-连接失败原因怎么看) 的提示文案 |
| 先用 USB 连过，之后改走无线就一直卡 | iPhone 上这台车的记录是有线建立的，iOS 拒绝无线 | 删掉 iPhone 里的本车记录 → 重新配对 → **第一次走无线** |
| 拔了 USB 没回到无线 | 无线可能未开启；首次 USB 建立的本车记录也会阻止无线连接 | 确认无线已开启；如首次通过 USB 建立记录，按上一行移除并重配 |
| 熄火下车再上车后一直「连接中」 | 在等车机恢复蓝牙或热点 | 等车机蓝牙、热点恢复即可；要立即重连就返回 CoPlay（会取消等待）再连接；超过 1 分钟仍不出画面时保存报告 |
| 更新提示下载失败或读不到更新说明 | GitHub 或加速站不可达 | **设置 → 系统与关于 → 下载来源** 换一个来源后重试 |
| 首页提示没有认证身份 | 公开包不含 MFi 身份，或清除过数据 | 按 [1.4](../FEATURES.zh-CN.md#14-安装升级与认证身份) 导入身份文件 |
| 挂断后音乐/导航声没恢复 | 通话状态没被清掉（音频模式仍非正常）或焦点未回归 | 重新连接一次 CarPlay；若复现，保存诊断报告并记录时间点 |

## 7.4 车道识别素材

[操作步骤](../USER-GUIDE.zh-CN.md#车道识别素材)适用于识别为亿咖通的车机。采集与设置备份、日志报告分开，开关仅在本次连接有效。每次开启按构建号、提交和 UTC 时间建立一批。下载包按批次和事件分目录，包含主屏 PNG 及 `event.txt`，可按任务号和采样时间对照识别状态、箭头、缺帧及恢复情况。

已确认的车道丢失、停顿或发生变化时，保留前后最多 4 张画面。同一任务 5 秒内重复触发会合并。正常识别结果发生变化时最多每分钟留 1 张参考图。手动标记保留最近画面及 3 秒内的后续样本，按画面采集时间至少间隔 0.5 秒取样。识别停顿时保留停顿前的证据，收到新画面后才能再次手动标记。帧相同只保存一次，采样中断时记录可用的时间信息。

素材放在应用私有目录，跨行程和版本合计最多 256 MiB。预计写入超限时按完整事件淘汰旧素材，先将已有素材降至 224 MiB 以内，手动标记的事件优先保留。写入会导致可用空间低于 1 GiB 时停止采集。下载时逐文件生成 ZIP，传输中断、退出页面或未确认清理均保留原件，后续仍参与轮换。

---
