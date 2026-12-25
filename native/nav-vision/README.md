# nav-vision

从 CarPlay 投屏画面识别导航界面元素，默认构建 Rust 库 `nav_vision`。CoPlay 的 [ECARX 导航链路](../../docs/agent-guides/VEHICLE.md#hud-and-route-guidance)通过 `carplay-core` 把它静态链接到车机的 `libcarplay_media.so`，并传入解码后的画面。本 crate 只做无状态的像素识别，确认、时限和发布由 `carplay-core` 的 `vehicle::lane_vision` 与 `vehicle::junction_image` 负责。

| 模块 | 内容 |
| --- | --- |
| `frame` | 灰度帧 `Gray`、带行跨度的 RGBA 视图 `Rgba`，启用 `image-io` 时读取 PNG 和 JPEG |
| `lane` | 高德车道条，输出车道数、方向、推荐分支和 ECARX 图标号 |
| `junction` | 高德路口图的裁切框与缩采样，覆盖全屏布局和仪表盘右侧窗格 |

`lane::recognize(&Gray)` 自动定位车道条，`lane::recognize_roi(&Gray, Rect)` 使用给定区域。每个箭头以占用通道的加权中心和二阶矩归一化尺寸，将占用与推荐笔画按双线性权重累计到 10×10 网格，裁框外按零背景处理。模板和输入共用同一 Rust 描述子函数。首轮拒识后仍保留现有的特征平滑重试及推荐笔画、候选分差和车道完整性门限。日夜字形表来自高德车道图标的量化对比度特征，仓库内保存数值表。图像矩方案已完成固定 1080p 离线回归和 OP3-Car 视频性能回归，接受条件、过渡延迟、历史截断帧的拒识及尚未测量的车机显示时间见[决策记录](../../docs/decisions/connection.zh-CN.md#车道字形的图像矩归一化)。

`junction::find(&Rgba)` 返回路口图类型和裁切框：全屏布局在左半边按示意图或实景图内容查找，仪表盘布局的右侧窗格按固定窗口边框查找，没有边框时按贴满分栏或嵌在卡片内的示意图查找。`junction::dashboard_window` 只查右侧窗口，供车道识别判断遮挡。`junction::downsample` 按给定宽度上限缩采样。识别依据见[决策记录](../../docs/decisions/connection.zh-CN.md#高德路口放大图识别)。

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

生成字形表需要已有的日夜字形素材。提供素材目录后运行 `LANE_VISION_ASSETS="<glyph-dir>" uv run --with numpy --with pillow native/nav-vision/tools/gen_table.py`，同时生成字形索引 `table.rs` 与按夜间、日间交错排列的描述数据 `table.bin`。然后用 `mise exec -- cargo fmt --manifest-path native/Cargo.toml -p nav-vision` 格式化。

生成器通过 `mise exec -- cargo run` 调用 `lane-descriptor`，一次传入全部字形的 44×44 占用和推荐通道，避免 Python 与运行时各自实现归一化。生成器使用与运行时相同的占用对比度起点 0.10，并在调用 Rust 前量化为 u8。

`tests/fixtures/sharp-lane-card.png` 是问题原图的无缩放灰度卡片裁剪。ROI 测试覆盖固定 1920×1080 下的两个位置、日夜反相以及全帧、邻近区域、显式 ROI 三种入口，检查方向、分支高亮和图标号。`lane-test-glyphs.bin` 固定了 v14（`b0f4ea3bf`）七个旧测试字形的宽高比及 200 个网格值，保持已有合成测试的像素输入不随识别模板重生成而变化。

`tests/fixtures/moving-lane-card.png` 来自长回放中的无缩放灰度车道条裁剪，仅保留箭头、未划线槽及卡片边缘。测试把完整卡片放在左右搜索走廊的边界上，防止搜索区域截断卡片后误触发偏移拒识。合成测试另覆盖淡出、孤立亮点和只露出第一条车道的滑入过程。
