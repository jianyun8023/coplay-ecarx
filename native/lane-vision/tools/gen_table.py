#!/usr/bin/env python3
"""从高德 IPA 字形资源生成 Rust 量化特征表（日/夜各 81 项，纯数值常量，不含任何图片）。"""
import glob
import os
from pathlib import Path
import numpy as np
from PIL import Image

CRATE_DIR = Path(__file__).resolve().parent.parent
ASSETS = Path(os.environ["LANE_VISION_ASSETS"])
OUT = Path(os.environ.get("LANE_VISION_TABLE_OUT", str(CRATE_DIR / "src/table.rs")))

GRID = 10
NORM_H = 44
RENDER_CELL = 44  # 对应 108px 原始单元在 1920x1080 下的 ~43.25px 渲染尺度


def soft_channels(path: str, is_day: bool):
    im = Image.open(path).convert("RGBA").resize((RENDER_CELL, RENDER_CELL), Image.BILINEAR)
    a = np.asarray(im).astype(np.float32)
    alpha = a[:, :, 3] / 255.0
    luma = a[:, :, :3].max(axis=2)
    if is_day:
        # 日间 `_black` 字形合成在 ~245 浅底上的相对暗度对比度
        contrast = alpha * np.clip((245.0 - luma) / 245.0, 0.0, 1.0)
    else:
        # 夜间白字形合成在暗底上的相对亮度对比度
        contrast = alpha * (luma / 255.0)
    occ = np.clip((contrast - 0.11) / 0.14, 0.0, 1.0)
    rec = np.clip((contrast - 0.38) / 0.34, 0.0, 1.0)
    return occ, rec


def build_descriptor(occ: np.ndarray, rec: np.ndarray):
    ys, xs = np.nonzero(occ > 0.20)
    if len(ys) == 0:
        return None
    y0, y1 = int(ys.min()), int(ys.max()) + 1
    x0, x1 = int(xs.min()), int(xs.max()) + 1
    bh, bw = y1 - y0, x1 - x0
    aspect_q7 = int(np.clip(round((bw / max(1, bh)) * 128.0), 1, 255))

    box_o = occ[y0:y1, x0:x1]
    box_r = rec[y0:y1, x0:x1]

    def norm_channel(ch: np.ndarray) -> np.ndarray:
        h, w = ch.shape
        nh = NORM_H
        nw = max(1, round(w * nh / h))
        img = Image.fromarray(np.clip(np.round(ch * 255.0), 0, 255).astype(np.uint8))
        resized = img.resize((nw, nh), Image.BILINEAR)
        return np.asarray(resized).astype(np.float32) / 255.0

    no, nr = norm_channel(box_o), norm_channel(box_r)
    out = []
    for ch in (no, nr):
        h, w = ch.shape
        for i in range(GRID):
            ya = int(i * h / GRID)
            yb = max(ya + 1, int((i + 1) * h / GRID))
            for j in range(GRID):
                xa = int(j * w / GRID)
                xb = max(xa + 1, int((j + 1) * w / GRID))
                out.append(int(round(float(ch[ya:yb, xa:xb].mean()) * 255.0)))
    return aspect_q7, out


def load_bank(is_day: bool):
    entries = []
    for path in sorted(glob.glob(os.path.join(str(ASSETS), "*.png"))):
        name = os.path.basename(path)
        if is_day != ("_black" in name):
            continue
        family = code = None
        for prefix, fam in (("landfront_", "Front"), ("landback_", "Back")):
            if prefix in name:
                family = fam
                code = name.split(prefix)[1].split("_big")[0]
                if code.endswith("_black"):
                    code = code[: -len("_black")]
                break
        if not family or not code:
            continue
        occ, rec = soft_channels(path, is_day)
        built = build_descriptor(occ, rec)
        if built is None:
            continue
        aspect_q7, cells = built
        entries.append((family, code, aspect_q7, cells))
    entries.sort(key=lambda e: (e[0], len(e[1]), e[1]))
    return entries


def format_bank(const_name: str, entries):
    lines = [f"pub static {const_name}: [Glyph; {len(entries)}] = ["]
    for family, code, aspect_q7, cells in entries:
        c_str = ",".join(str(v) for v in cells)
        lines.append(
            f'    Glyph {{ family: Family::{family}, code: "{code}", aspect_q7: {aspect_q7}, cells: [{c_str}] }},'
        )
    lines.append("];")
    return lines


def main():
    night = load_bank(is_day=False)
    day = load_bank(is_day=True)
    assert len(night) == 81, f"expected 81 night glyphs, got {len(night)}"
    assert len(day) == 81, f"expected 81 day glyphs, got {len(day)}"

    desc_len = GRID * GRID * 2
    lines = [
        "use crate::glyph::Family;",
        "",
        f"pub const GRID: usize = {GRID};",
        f"pub const DESC_LEN: usize = {desc_len};",
        "",
        "pub struct Glyph {",
        "    pub family: Family,",
        "    pub code: &'static str,",
        "    pub aspect_q7: u8,",
        f"    pub cells: [u8; {desc_len}],",
        "}",
        "",
        *format_bank("GLYPHS_NIGHT", night),
        "",
        *format_bank("GLYPHS_DAY", day),
        "",
        "pub use GLYPHS_NIGHT as GLYPHS;",
    ]
    OUT.write_text("\n".join(lines) + "\n")
    print(f"generated night={len(night)} day={len(day)} desc_len={desc_len} -> {OUT}")


if __name__ == "__main__":
    main()
