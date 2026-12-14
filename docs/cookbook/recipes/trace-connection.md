# 从诊断报告定位一次连接

适用于连接失败、长时间等待画面或 USB 拔出后没有恢复无线。准备好复现时间、当时的连接方式和[导出的诊断报告](../../features/diagnostics.md#71-保存诊断报告)。车机上无需 ADB。

## 选对日志段

1. 记下报告头的版本、构建号和提交。再搜索 `Log file scope=`，逐段检查日志头。`latest` 和 `history` 只区分文件新旧。
2. 按下表核对 [DiagnosticBuild.relationToLog](../../../app/src/main/kotlin/run/jianyun/coplay/DiagnosticBuild.kt) 的结果。导出报告时安装的版本可能与复现时不同。
3. 用复现时间和实际传输方式定位同一轮连接。标有 `timestamps=UTC` 的段先换算时区。`timestamps=legacy` 保留原时间格式，无法对齐时分开记录。

| buildMatch | 如何处理 |
| --- | --- |
| `same` | 版本、构建号与提交匹配。继续核对复现时间和连接代次 |
| `different` | 至少有一项不符。引用该段自己的版本信息，单独记录 |
| `unknown` | 缺少可核对的信息。保留未知字段，不能用报告头补齐 |

## 找到最后成功的一步

| 现象 | 在同一轮连接里查什么 | 下一步 |
| --- | --- | --- |
| 插线后仍走无线 | `transport=wireless` 或 `transport=wired` | 核对 [USB 自动接管开关](../../features/connection.md#24-usb-与无线连接)。已配置无线时默认只充电 |
| 无线握手停住 | `bootstrap phase=`、`bootstrap stall` 和 `wireless-carplay-update` | 收到 `available=false` 时查[手机拒绝无线的处理](../../features/connection.md#25-连接失败原因怎么看)。只看到超时就记录最后阶段 |
| 已连接但没有画面 | `Wireless startup metrics` 中的首帧和稳定帧 | 按[启动采样](../../CARPLAY_STARTUP_SAMPLING.zh-CN.md)核对开机、进程、控制器和代次。缺失值保留为 `unknown` |
| 拔线后停住 | `USB fallback pending`、`USB detached: wireless preference` | 对照[重枚举和回退条件](../../architecture/session-lifecycle.md#usb-接管与回退)，检查是否还有 Apple USB 设备 |

## 验证与失败处理

输出一条可核对的摘要，写明设备、构建、复现时间、传输方式、最后成功阶段和首个失败现象。一次重连另起一条，避免把前次握手和后次首帧拼在一起。

找不到目标段时，先确认文件已保存，再按[诊断指南](../../features/diagnostics.md)开启调试日志重现。无法重现时保留证据缺口。按[隐私说明](../../PRIVACY.md)处理报告，仓库只保留脱敏摘要。需要更新验收结果时继续看[登记验证证据](record-verification.md)。
