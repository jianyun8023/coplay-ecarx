#!/usr/bin/env python3
import glob
import os
import subprocess
from pathlib import Path
import numpy as np
from PIL import Image

CRATE_DIR = Path(__file__).resolve().parent.parent
ASSETS = Path(os.environ["LANE_VISION_ASSETS"])
OUT = Path(os.environ.get("LANE_VISION_TABLE_OUT", str(CRATE_DIR / "src/lane/table.rs")))

GRID = 10
RENDER_CELL = 44


def soft_channels(path: str, is_day: bool):
    im = Image.open(path).convert("RGBA").resize((RENDER_CELL, RENDER_CELL), Image.Resampling.BILINEAR)
    a = np.asarray(im).astype(np.float32)
    alpha = a[:, :, 3] / 255.0
    luma = a[:, :, :3].max(axis=2)
    if is_day:
        contrast = alpha * np.clip((245.0 - luma) / 245.0, 0.0, 1.0)
    else:
        contrast = alpha * (luma / 255.0)
    occ = np.clip((contrast - 0.10) / 0.14, 0.0, 1.0)
    rec = np.clip((contrast - 0.38) / 0.34, 0.0, 1.0)
    return occ, rec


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
        channels = b"".join(
            np.floor(channel * 255.0 + 0.5).astype(np.uint8).tobytes()
            for channel in (occ, rec)
        )
        entries.append((family, code, channels))
    entries.sort(key=lambda e: (e[0], len(e[1]), e[1]))
    return entries


def write_banks(night, day):
    assert len(night) == len(day) == 81
    rows = []
    data = bytearray()
    for (family, code, aspect, cells), (other, key, day_aspect, day_cells) in zip(night, day):
        assert (family, code) == (other, key)
        assert len(cells) == len(day_cells) == GRID * GRID * 2
        rows.append(f'    (Family::{family}, "{code}", [{aspect}, {day_aspect}]),')
        data.extend(cells)
        data.extend(day_cells)
    binary = OUT.with_suffix(".bin")
    binary.write_bytes(data)
    keys = "\n".join(rows)
    OUT.write_text(f"""use super::glyph::Family;

pub const GRID: usize = {GRID};
pub const DESC_LEN: usize = GRID * GRID * 2;

#[derive(Clone, Copy)]
pub struct Glyph {{
    pub family: Family,
    pub code: &'static str,
    pub aspect_q7: u8,
    pub cells: [u8; DESC_LEN],
}}

const KEYS: [(Family, &str, [u8; 2]); {len(rows)}] = [
{keys}
];

const fn bank(theme: usize) -> [Glyph; KEYS.len()] {{
    let cells: &[u8; KEYS.len() * 2 * DESC_LEN] = include_bytes!("{binary.name}");
    let mut glyphs = [Glyph {{
        family: Family::Back,
        code: "",
        aspect_q7: 0,
        cells: [0; DESC_LEN],
    }}; KEYS.len()];
    let mut i = 0;
    while i < KEYS.len() {{
        let (family, code, aspects) = KEYS[i];
        let offset = (2 * i + theme) * DESC_LEN;
        let (_, remaining) = cells.split_at(offset);
        let (descriptor, _) = remaining.split_at(DESC_LEN);
        let mut values = [0; DESC_LEN];
        values.copy_from_slice(descriptor);
        glyphs[i] = Glyph {{ family, code, aspect_q7: aspects[theme], cells: values }};
        i += 1;
    }}
    glyphs
}}

pub static GLYPHS_NIGHT: [Glyph; KEYS.len()] = bank(0);
pub static GLYPHS_DAY: [Glyph; KEYS.len()] = bank(1);
pub use GLYPHS_NIGHT as GLYPHS;
""")


def main():
    night = load_bank(is_day=False)
    day = load_bank(is_day=True)
    assert len(night) == 81, f"expected 81 night glyphs, got {len(night)}"
    assert len(day) == 81, f"expected 81 day glyphs, got {len(day)}"

    entries = night + day
    payload = b"".join(channels for _, _, channels in entries)
    descriptors = subprocess.check_output(
        [
            "mise", "exec", "--", "cargo", "run", "--quiet", "--locked", "--release",
            "--manifest-path", str(CRATE_DIR.parent / "Cargo.toml"),
            "-p", "nav-vision", "--bin", "lane-descriptor",
        ],
        input=payload,
        cwd=CRATE_DIR.parent.parent,
    ).decode().splitlines()
    generated = []
    for (family, code, _), line in zip(entries, descriptors, strict=True):
        aspect, values = line.split(";")
        cells = [int(value) for value in values.split(",")]
        generated.append((family, code, int(aspect), cells))
    night, day = generated[:len(night)], generated[len(night):]

    write_banks(night, day)


if __name__ == "__main__":
    main()
