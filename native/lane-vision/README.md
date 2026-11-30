# lane-vision

从 CarPlay 画面识别高德车道条，输出车道数、方向、推荐分支和 ECARX 图标号。这个 Rust 包是 `native` workspace 的成员，可独立运行和测试。CoPlay 的 [ECARX 导航链路](../../docs/agent-guides/VEHICLE.md#hud-and-route-guidance)在实验特性开启时调用此包。

`recognize(&Gray)` 自动定位车道条，`recognize_roi(&Gray, Rect)` 使用给定区域。首轮使用原始字形匹配，拒识后在可见推荐笔画、候选分差和车道完整性满足门限时，使用平滑特征重试。日夜字形表来自高德车道图标的量化对比度特征，仓库内保存数值表。

## 构建与测试

在仓库根目录运行。

```sh
mise exec -- cargo test --locked --manifest-path native/Cargo.toml -p lane-vision
mise exec -- cargo build --locked --release --manifest-path native/Cargo.toml -p lane-vision
native/target/release/lane-vision screenshot.png --json
```

命令行支持 PNG、JPEG、`--roi x,y,w,h` 和 `--debug`。有外部基准图时，用实际数据目录替换 `<analysis-dir>`。

```sh
LANE_VISION_ANALYSIS_DIR="<analysis-dir>" mise exec -- cargo test --locked --manifest-path native/Cargo.toml -p lane-vision --test roi -- --ignored
uv run native/lane-vision/tools/eval_benchmark.py --analysis-dir "<analysis-dir>"
```

生成字形表需要已有的日夜字形素材。提供素材目录后运行 `LANE_VISION_ASSETS="<glyph-dir>" uv run --with numpy --with pillow native/lane-vision/tools/gen_table.py`，然后用 `mise exec -- cargo fmt --manifest-path native/Cargo.toml -p lane-vision` 格式化。
