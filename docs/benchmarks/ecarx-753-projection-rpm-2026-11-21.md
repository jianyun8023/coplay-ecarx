# ECARX 753 实车投屏、仪表显示与发动机转速

2026-11-21，DCY11 / ECARX 753 / 820A，Android 9（API 28）。实车显示枚举与车辆属性来自只读 ADB 查询。原厂应用链路来自车机 ROM 里的 APK；当时没有启动一场新的原厂 HiCar 或高德投屏会话。

## 原厂 HiCar 到中控

`com.ecarx.hmi.HiCarActivity` 持有中控 `SurfaceView`。手机已连接且 Surface 就绪后，`HiCarService` 通过华为 HiCar SDK 把 Surface 放进 `DeviceInfo`，交给 `com.huawei.dmsdpdevice.DMSDPService`。DMSDP 管理会话，通过 `IPlayerSink.setHiSightSurface` 将同一个 Surface 交给 `com.huawei.hisight/.service.PlayerSinkService`，再调用播放。

`com.huawei.hisight` 通过独立的媒体 socket 接收编码视频，创建 `video/avc` 的 `MediaCodec`，将 HMI 的 Surface 配为解码目标。ROM 同时包含 Java Socket 和 JNI FtSocket 接收实现，具体会话的选路尚未实测。APK 中的 `DimManager` 另外更新仪表电话与媒体信息。

复核入口为 `/system/app/HMI/HMI.apk` 中的 `HiCarActivity.surfaceCreated`、`HiCarService.startProjection` 与 HiCar SDK 的 `DmsdpAdapter`；`/system/app/HwDMSDPDevice/HwDMSDPDevice.apk` 中的 `DMSDPService.setDeviceInfo` 和 `IPlayerSink` 调用；`/system/priv-app/HiSight/HiSight.apk` 中的 `PlayerSinkService.setHiSightSurface` 和 H.264 解码器。

## 原厂高德到仪表

1. ROM 高德 `/system/priv-app/AmapAuto/AmapAuto.apk` 为 `6.1.7.603411`。`assets/res/HmiRes/MultipleScreen.json` 将 `InstrumentPannelLarge` 配为 1920×720、独立渲染、`SurfaceRenderType=1`、`WindowId=1001`。高德按 `1001 - 1000` 选择 Android Display 1。
2. 高德在 Display 1 上创建 `Presentation`，将 `PresentationMapView` 的 `SurfaceHolder.getSurface()` 交给 `nativeSurfaceCreated`。`libInstrumentPannelLarge.so` 通过高德引擎的 `CreateExtensionDisplay` 建立副屏渲染。地图像素由高德进程生成。
3. ROM `/vendor/priv-app/XSFNaviService2/XSFNaviService2.apk` 为 v36 `V2023-08-08_374436f`。原厂 `NaviDashboardManager` 检查副屏能力与地图状态，缓存将首帧事件 `DASHBOARD_FIRST_DRAW=116` 计入就绪判断。随后调用 `setPresentationToDimSwitch(1, "com.autonavi.amapauto", "com.autonavi.amapauto", show)`，让仪表选中或隐藏这路显示。
4. `INaviInteraction` 另送箭头、距离、ETA、车道等导航字段。`se.cevt.dimsupportservice` 注册 `dim_support_service`，其 MQTT 实现将 `fullscreenmap` 发布为 `showMap` 或 `hideMap`，将 `phoneprojection` 发布为来源状态。[平台接口和主题记录](../ECARX_753_PLATFORM_NOTES.zh-CN.md)

实车 `dumpsys display` 显示 Display 0 为 1920×1080 内置屏，Display 1 为 1920×720@60 HDMI，并带 `FLAG_PRESENTATION`。`dumpsys SurfaceFlinger` 将 Display 1 列为 `External Screen`、`hwcId=1`、`layerStack=1`。实车进程有 `surfaceflinger` 与 `android.hardware.graphics.composer@2.1-service`，dump 的 `hwcomposer.msm8996.so` 和 `libsdmcore.so` 分别包含外屏合成及 HDMI 提交入口。当前可见的 DiPlay Surface 属现场运行的替代应用。原厂 HiCar 是否另有仪表视频分支，以及仪表接收实体 HDMI 后的内部合成，仍缺原厂会话或仪表侧证据。

现场 `ecarx.naviservice` 和高德均有 `/data/app` 更新版。上述原厂结论以 ROM APK 为准。一加 3T 自研环境的 Launcher `projection` 通过 `EMBED_MAP` 把 Launcher 的 Surface 交给 DiPlay 地图副流，属于测试方案。[Launcher 接口](../LAUNCHER_INTEGRATION.md)

## 发动机转速

| 路径 | 实车和固件证据 |
| --- | --- |
| 标准 VHAL | `CarPropertyManager` 的 `ENGINE_RPM` 为 `291504901`（`0x11600305`），小端字节为 `05 03 60 11`，全局 area `0`、只读 Float、单位 r/min。实车属性表声明 1–10 Hz。这版车机的读取权限 `android.car.permission.CAR_ENGINE_DETAILED` 为 `signature\|privileged`。Ultra 参考 `eee32046` 请求 5 Hz。11 月 10 日的 v146 日志有 8 次初读、13 次回读，全为 `0.0`，该日志缺少同步的原车仪表转速参考。 |
| ECARX AdaptAPI 与 EMS | SDK `ISensor` 有 `SENSOR_TYPE_RPM=1050880`（`0x100900`）。实车 `/system/framework/ecarx.adapterapi.jar` 提供 `registerListener` 和 `getSensorLatestValue`。`SensorImpl.isSensorSupported` 没有转速分支，返回 `notavailable`，与探针结果一致。`car.rpm` 是参考资料所用的自动任务键。11 月 9 日 v141 另外尝试的 EMS `com.ecarx.xui.adaptapi.vehicle.Vehicle` 在应用进程中 7 次报 `ClassNotFoundException`。 |
| LG/吉利 VHAL 插件 | dump 的 32 位 `vendor/lib/plugins/vhal/libvhal_geely.so` 在 `0x0dbf56–0x0dbfc6` 构造 `ENGINE_RPM` 配置并给初始 Float 写入 `0.0`。这是历史零值的一个合理解释。运行服务由 `vendor.lge.hardware.automotive.vehicle.common@2.0-service` 承载，`vendor/lib64/plugins/vhal/libvhal_geely.so` 读取被拒绝，尚未取得其代码及实车动态更新证据。 |
| 车辆消息规则 | `vendor/lib/plugins/vnet/libvnetmicom_geely.so` 和 `libvnsaccessor.so` 是厂商消息与信号通路。`message_rules.json` 有 349 条规则，包括 `VehSpdLgt` 车速事件，没有找到对应转速事件名。`generic_rules.json` 和 `did_data.json` 也未识别出 RPM 映射。`ILgeVehicle/default` 另有厂商 Binder，现有导出未定位到独立的 RPM getter；普通 ADB 无法连接该 HAL 执行调试查询。 |
| 厂商候选属性 `0x21701090` | 通过 `android.car.ICar` 的 `CarPropertyManager` 读取与订阅成功，`status=0` 且时间戳推进。原厂 `GeelyVehicleProperty` 将十进制 560992400 定义为 `PA_DI_EngFuCnsFild`，是燃油消耗字段。两轮 `PublicAttrValue.int32_data` 样本分别为 72,800–75,600 与 84,000–87,200，原始单位待核。积木自动任务的导出表将它标作“发动机转速”，该标注与原厂定义不同；原文件照存。 |

### 实车动态复核

- 操作员报告发动机怠速约 800 r/min。临时探针获授 `CAR_ENGINE_DETAILED`，读到两次 `value=0.0`、`status=0`、`timestampNs=0`。AdaptAPI 回报 `1050880` 为 `notavailable`。厂商 SDK 随后的后台访问因缺 `CAR_VENDOR_EXTENSION` 使该探针退出，后续窗口只使用 VHAL。
- 操作员报告空挡踩油门后开始第二个窗口。车机日志时钟 15:52:50.623–15:52:58.139 内，VHAL 5 Hz 订阅注册成功，8 次直接读取仍全为 `value=0.0`、`status=0`、`timestampNs=0`，收到 0 次变化回调。未同步记录踩油门的具体时间或仪表峰值。采样结束后已确认卸载临时探针。
- 15:56:36 与 15:56:38 补读的样本中，VHAL 机油温度为 `101.0`、机油液位原始值为 `2`、挡位原始值为 `4`，状态为 `0`，时间戳均为 `0`。32 位 VHAL 插件还将机油温度的初始 Float 写为 `101.0`，本轮无法把这些值当作实时数据。`IGNITION_STATE` 返回权限拒绝并要求 `android.car.permission.CAR_POWER`。Android `CarDiagnosticManager.isLiveFrameSupported()` 实车返回 `false`。采样后已确认卸载临时探针。
- 同一版 `ISensor` 声明了刹车深度 `1053440`、油门深度 `1053696`、冷却液温度 `1052416`、发动机状态 `2102784` 和启停状态 `2103040`。这五个编号在本机 `SensorImpl.isSensorSupported` 同样落入 `notavailable` 分支。

`status=0` 表示属性值被标为可用。这一轮实际交付的是带零时间戳的零值，符合插件初始化值的特征。两条应用接口目前都未提供该车的有效动态转速。独立只读参考可用车辆支持的 OBD-II Mode 01 PID `0C`，本轮未接入适配器。[Android ENGINE_RPM](https://developer.android.com/reference/android/car/VehiclePropertyIds#ENGINE_RPM) · [ELM327L 诊断示例](https://www.elmelectronics.com/wp-content/uploads/2016/07/ELM327L_Data_Sheet.pdf)

## 采集记录

- `jimu-ext/extract/20261121-145152/` 是探测器 `framework` 批次。清单报告 435 个成功、0 失败。
- `jimu-ext/adb-system-20261121-2lexSm/` 是普通 ADB 的系统、厂商、OEM、ODM 和应用配套文件归档。文件索引记录 2,055 个 `.so` 路径与 92 个 JAR，`runtime-services.txt` 保存 Binder、HAL 和进程快照，`*.stderr.log` 记录权限缺口。
- `jimu-ext/extract/max-20261121-150838/diagnostics.txt` 记录 LynoMaxDump 的 `uid=1000` 与 `system_app`。实车 ADB 复查仍为 `uid=2000`、SELinux `Enforcing`。`jimu-ext/extract/max-20261121-150933/` 收到 4,085 个文件（约 1.66 GiB），另有 548 条权限拒绝、462 条软链接记录，无上传失败或残留 `.part`。
- `jimu-ext/dcy11-runtime-20261121/README.md` 索引后续八组运行状态、CarService 枚举及逐项读取、AdaptAPI 方法探测、燃油属性两轮样本和积木自动任务的原始文件。实车注册了 918 个车辆属性，探针可见 912 个；尝试 605 个可读属性／区域组合，604 个有返回值，1 个返回 null。两份车机 Download 导出的校验值已核对。
- Home-M4 历史日志位于 `logs/v141-cartest-20261108/logcat-20261109-220006.txt` 与 `logs/car-v146-20261110-1415/DiPlay-20261110-221840-094.txt`。实车 `splash` 分区仍不可读，已检查的两份原车主题包中未找到启动动画。
- 用于静态核对的 32 位 `libvhal_geely.so` SHA-256 为 `33b2abc186554f3ac2e209eff216837341798bf782d0f6735702d3541eac50ab`，`message_rules.json` SHA-256 为 `51db2f2b2173fc187ca93f7d7576d9bf768d245a7fdaa01e5644e495b7b550ea`。
