use crate::table::{Glyph, DESC_LEN, GLYPHS_DAY, GLYPHS_NIGHT, GRID};

pub const NORM_H: usize = 44;
// 等效 128 维 0..255 量纲的单槽与整条均值拒识门限
pub const MAX_SLOT_DIST: f32 = 430.0;
pub const MAX_MEAN_DIST: f32 = 350.0;
const OCC_BOX_MIN: u8 = 38;

#[derive(Clone)]
pub struct Descriptor {
    pub aspect_q7: u8,
    pub cells: [u8; DESC_LEN],
}

fn sample_bilinear(src: &[u8], w: usize, h: usize, x: f32, y: f32) -> f32 {
    let x = x.clamp(0.0, (w - 1) as f32);
    let y = y.clamp(0.0, (h - 1) as f32);
    let x0 = x.floor() as usize;
    let y0 = y.floor() as usize;
    let x1 = (x0 + 1).min(w - 1);
    let y1 = (y0 + 1).min(h - 1);
    let fx = x - x0 as f32;
    let fy = y - y0 as f32;
    let p00 = src[y0 * w + x0] as f32 * (1.0 / 255.0);
    let p10 = src[y0 * w + x1] as f32 * (1.0 / 255.0);
    let p01 = src[y1 * w + x0] as f32 * (1.0 / 255.0);
    let p11 = src[y1 * w + x1] as f32 * (1.0 / 255.0);
    let top = p00 * (1.0 - fx) + p10 * fx;
    let bottom = p01 * (1.0 - fx) + p11 * fx;
    top * (1.0 - fy) + bottom * fy
}

fn normalized(
    src: &[u8],
    w: usize,
    h: usize,
    bx: (usize, usize, usize, usize),
) -> (Vec<f32>, usize, usize) {
    let (x0, y0, bw, bh) = bx;
    let nh = NORM_H;
    let nw = ((bw * nh + bh / 2) / bh).max(1);
    let mut out = vec![0f32; nw * nh];
    for y in 0..nh {
        for x in 0..nw {
            let sx = x0 as f32 + (x as f32 + 0.5) * bw as f32 / nw as f32 - 0.5;
            let sy = y0 as f32 + (y as f32 + 0.5) * bh as f32 / nh as f32 - 0.5;
            out[y * nw + x] = sample_bilinear(src, w, h, sx, sy);
        }
    }
    (out, nw, nh)
}

pub fn descriptor_soft(occ: &[u8], rec: &[u8], width: usize, height: usize) -> Option<Descriptor> {
    if width == 0 || height == 0 {
        return None;
    }
    let mut x0 = width;
    let mut x1 = 0usize;
    let mut y0 = height;
    let mut y1 = 0usize;
    let mut thr = OCC_BOX_MIN;
    for candidate_thr in [OCC_BOX_MIN, 20u8] {
        thr = candidate_thr;
        x0 = width;
        x1 = 0;
        y0 = height;
        y1 = 0;
        for y in 0..height {
            for x in 0..width {
                if occ[y * width + x] >= thr {
                    x0 = x0.min(x);
                    x1 = x1.max(x);
                    y0 = y0.min(y);
                    y1 = y1.max(y);
                }
            }
        }
        if x0 <= x1 && y0 <= y1 {
            break;
        }
    }
    let _ = thr;
    if x0 > x1 || y0 > y1 {
        return None;
    }
    let bw = x1 - x0 + 1;
    let bh = y1 - y0 + 1;
    let aspect_q7 = ((bw as f32 / bh.max(1) as f32) * 128.0)
        .round()
        .clamp(1.0, 255.0) as u8;
    let bx = (x0, y0, bw, bh);
    let mut cells = [0u8; DESC_LEN];
    let per_channel = GRID * GRID;
    for channel in 0..2 {
        let src = if channel == 0 { occ } else { rec };
        let (grid, nw, nh) = normalized(src, width, height, bx);
        for i in 0..GRID {
            for j in 0..GRID {
                let ya = i * nh / GRID;
                let yb = ((i + 1) * nh / GRID).max(ya + 1);
                let xa = j * nw / GRID;
                let xb = ((j + 1) * nw / GRID).max(xa + 1);
                let mut sum = 0f32;
                let mut n = 0usize;
                for y in ya..yb.min(nh) {
                    for x in xa..xb.min(nw) {
                        sum += grid[y * nw + x];
                        n += 1;
                    }
                }
                let v = if n == 0 { 0.0 } else { sum / n as f32 };
                cells[channel * per_channel + i * GRID + j] = (v * 255.0).round() as u8;
            }
        }
    }
    Some(Descriptor { aspect_q7, cells })
}

pub fn descriptor(ink: &[bool], rec: &[bool], width: usize, height: usize) -> [u8; DESC_LEN] {
    let occ_u8: Vec<u8> = ink.iter().map(|&b| if b { 255 } else { 0 }).collect();
    let rec_u8: Vec<u8> = rec.iter().map(|&b| if b { 255 } else { 0 }).collect();
    descriptor_soft(&occ_u8, &rec_u8, width, height)
        .map(|d| d.cells)
        .unwrap_or([0u8; DESC_LEN])
}

pub fn distance(a: &[u8; DESC_LEN], b: &[u8; DESC_LEN]) -> f32 {
    let mut acc = 0f32;
    for i in 0..DESC_LEN {
        let d = a[i] as f32 - b[i] as f32;
        acc += d * d;
    }
    // 缩放到旧 128 维等价量纲，便于保持 0..450 门限直观性
    (acc * (128.0 / DESC_LEN as f32)).sqrt()
}

fn shape_distance(cell_sum: f32, aspect: u8, glyph: &Glyph) -> f32 {
    let mut score = cell_sum * (128.0 / DESC_LEN as f32);
    let aspect_diff = (f32::from(aspect) - f32::from(glyph.aspect_q7)).abs();
    if aspect_diff > 12.0 {
        let penalty = (aspect_diff - 12.0) * 5.0;
        score += penalty * penalty;
    }
    score.sqrt()
}

pub fn distance_with_aspect(desc: &Descriptor, glyph: &Glyph) -> f32 {
    let distance = desc
        .cells
        .iter()
        .zip(&glyph.cells)
        .map(|(&sample, &template)| {
            let difference = f32::from(sample) - f32::from(template);
            difference * difference
        })
        .sum();
    shape_distance(distance, desc.aspect_q7, glyph)
}

// 两个通道各自保留；用整数存储 5 点低通结果的 8 倍，避免量化两次。
const fn soften(cells: &[u8; DESC_LEN]) -> [u16; DESC_LEN] {
    let mut filtered = [0; DESC_LEN];
    let mut i = 0;
    while i < DESC_LEN {
        let x = i % GRID;
        let y = (i / GRID) % GRID;
        let above = if y == 0 { i } else { i - GRID };
        let below = if y + 1 == GRID { i } else { i + GRID };
        let left = if x == 0 { i } else { i - 1 };
        let right = if x + 1 == GRID { i } else { i + 1 };
        filtered[i] = 4 * cells[i] as u16
            + cells[above] as u16
            + cells[below] as u16
            + cells[left] as u16
            + cells[right] as u16;
        i += 1;
    }
    filtered
}

const fn soften_bank<const N: usize>(bank: &[Glyph; N]) -> [[u16; DESC_LEN]; N] {
    let mut filtered = [[0; DESC_LEN]; N];
    let mut i = 0;
    while i < N {
        filtered[i] = soften(&bank[i].cells);
        i += 1;
    }
    filtered
}

static SOFT_NIGHT: [[u16; DESC_LEN]; GLYPHS_NIGHT.len()] = soften_bank(&GLYPHS_NIGHT);
static SOFT_DAY: [[u16; DESC_LEN]; GLYPHS_DAY.len()] = soften_bank(&GLYPHS_DAY);

pub fn best_for_theme(desc: &Descriptor, dark: bool) -> Option<(&'static Glyph, f32, f32)> {
    best_with_metric(dark, |_, glyph| distance_with_aspect(desc, glyph))
}

pub(crate) fn best_softened(desc: &Descriptor, dark: bool) -> Option<(&'static Glyph, f32, f32)> {
    let filtered = soften(&desc.cells);
    let bank = if dark { &SOFT_NIGHT } else { &SOFT_DAY };
    best_with_metric(dark, |index, glyph| {
        let mut raw_sum = 0u32;
        let mut soft_sum = 0u32;
        for i in 0..DESC_LEN {
            let raw = i32::from(desc.cells[i]) - i32::from(glyph.cells[i]);
            let soft = i32::from(filtered[i]) - i32::from(bank[index][i]);
            raw_sum += (raw * raw) as u32;
            soft_sum += (soft * soft) as u32;
        }
        let distance = 0.25 * raw_sum as f32 + (0.75 / 64.0) * soft_sum as f32;
        shape_distance(distance, desc.aspect_q7, glyph)
    })
}

fn best_with_metric(
    dark: bool,
    distance: impl Fn(usize, &Glyph) -> f32,
) -> Option<(&'static Glyph, f32, f32)> {
    let bank = if dark { &GLYPHS_NIGHT } else { &GLYPHS_DAY };
    let mut winner: Option<(&'static Glyph, f32)> = None;
    let mut second = f32::MAX;
    for (i, glyph) in bank.iter().enumerate() {
        let d = distance(i, glyph);
        match winner {
            None => winner = Some((glyph, d)),
            Some((_, best_d)) if d < best_d => {
                second = best_d;
                winner = Some((glyph, d));
            }
            _ if d < second => {
                second = d;
            }
            _ => {}
        }
    }
    winner.map(|(g, d)| (g, d, (second - d).max(0.0)))
}

pub fn best(cells: &[u8; DESC_LEN]) -> Option<(&'static Glyph, f32)> {
    let mut winner: Option<(&'static Glyph, f32)> = None;
    for glyph in GLYPHS_NIGHT.iter() {
        let d = distance(cells, &glyph.cells);
        if winner.is_none_or(|(_, best)| d < best) {
            winner = Some((glyph, d));
        }
    }
    winner
}
