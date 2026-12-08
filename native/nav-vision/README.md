# nav-vision

从 CarPlay 投屏画面识别导航界面元素，默认构建 Rust 库 `nav_vision`。CoPlay 的 [ECARX 导航链路](../../docs/agent-guides/VEHICLE.md#hud-and-route-guidance)通过 `carplay-core` 把它静态链接到车机的 `libcarplay_media.so`，并传入解码后的画面。本 crate 只做无状态的像素识别，确认、时限和发布由 `carplay-core` 的 `vehicle::lane_vision` 与 `vehicle::junction_image` 负责。

| 模块 | 内容 |
| --- | --- |
| `frame` | 灰度帧 `Gray`、带行跨度的 RGBA 视图 `Rgba`，启用 `image-io` 时读取 PNG 和 JPEG |
| `lane` | 高德车道条，输出车道数、方向、推荐分支和 ECARX 图标号 |
| `junction` | 高德路口图的裁切框与缩采样，覆盖全屏布局和仪表盘右侧窗格 |

`lane::recognize(&Gray)` 自动定位车道条，`lane::recognize_roi(&Gray, Rect)` 使用给定区域。首轮使用原始字形匹配，拒识后在可见推荐笔画、候选分差和车道完整性满足门限时，使用平滑特征重试。日夜字形表来自高德车道图标的量化对比度特征，仓库内保存数值表。

`junction::find(&Rgba)` 返回路口图类型和裁切框：全屏布局在左半边按示意图或实景图内容查找，仪表盘布局的右侧窗格按固定窗口边框查找。`junction::dashboard_window` 只查右侧窗口，供车道识别判断遮挡。`junction::downsample` 按给定宽度上限缩采样。识别依据见[决策记录](../../docs/decisions/connection.zh-CN.md#高德路口放大图识别)。

## 构建与测试

在仓库根目录运行。

```sh
mise exec -- cargo test --locked --manifest-path native/Cargo.toml -p nav-vision
mise exec -- cargo build --locked --release --manifest-path native/Cargo.toml -p nav-vision --lib
```

离线截图调试可启用 `image-io`，构建支持 PNG 和 JPEG 的命令行工具。`lane` 子命令支持 `--roi x,y,w,h` 和 `--debug`，`junction` 子命令输出路口图类型和裁切框。

```sh
mise exec -- cargo build --locked --release --manifest-path native/Cargo.toml -p nav-vision --features image-io --bin nav-vision
native/target/release/nav-vision lane screenshot.png --json
native/target/release/nav-vision junction screenshot.png --json
```

有外部基准图时，用实际数据目录替换 `<analysis-dir>`。

```sh
LANE_VISION_ANALYSIS_DIR="<analysis-dir>" mise exec -- cargo test --locked --manifest-path native/Cargo.toml -p nav-vision --features image-io --test roi -- --ignored
uv run native/nav-vision/tools/eval_benchmark.py --analysis-dir "<analysis-dir>"
```

评测脚本在 `REAL_INDEX_OVERRIDES` 中修正 `capture-20261129/index.json` 的 3 处已人工核实的旧采集器标签，原始标注文件保持不变。`f_20261129-210555.png` 实为 4 条白色直行，旧采集器左边界裁掉了第 1 条；`f_20261129-210928.png` 与 `f_20261129-210958.png` 实有 5 条车道，旧采集器未定位到车道条。ROI 模式兼容旧标注框，`210555` 的旧框截断第 1 条车道，识别器按截断规则拒识，计为 1 次 miss。

生成字形表需要已有的日夜字形素材。提供素材目录后运行 `LANE_VISION_ASSETS="<glyph-dir>" uv run --with numpy --with pillow native/nav-vision/tools/gen_table.py`，然后用 `mise exec -- cargo fmt --manifest-path native/Cargo.toml -p nav-vision` 格式化。
