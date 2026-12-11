use super::table::{Glyph, DESC_LEN, GLYPHS_DAY, GLYPHS_NIGHT, GRID};

pub const MAX_SLOT_DIST: f32 = 430.0;
pub const MAX_MEAN_DIST: f32 = 350.0;

#[derive(Clone)]
pub struct Descriptor {
    pub aspect_q7: u8,
    pub cells: [u8; DESC_LEN],
}

pub fn descriptor_soft(occ: &[u8], rec: &[u8], width: usize, height: usize) -> Option<Descriptor> {
    if width == 0 || height == 0 {
        return None;
    }
    let mut mass = 0.0f32;
    let mut sx = 0.0f32;
    let mut sy = 0.0f32;
    let mut sx2 = 0.0f32;
    let mut sy2 = 0.0f32;
    for y in 0..height {
        for x in 0..width {
            let value = f32::from(occ[y * width + x]);
            let px = x as f32 + 0.5;
            let py = y as f32 + 0.5;
            mass += value;
            sx += px * value;
            sy += py * value;
            sx2 += px * px * value;
            sy2 += py * py * value;
        }
    }
    if mass == 0.0 {
        return None;
    }
    let cx = sx / mass;
    let cy = sy / mass;
    let sigma_x = (sx2 / mass - cx * cx).max(0.25).sqrt();
    let sigma_y = (sy2 / mass - cy * cy).max(0.25).sqrt();
    let aspect_q7 = (sigma_x / sigma_y * 128.0).round().clamp(1.0, 255.0) as u8;
    let mut sums = [[0.0f32; GRID * GRID]; 2];
    let cell_area = (4.0 * sigma_x / GRID as f32) * (4.0 * sigma_y / GRID as f32);
    for y in 0..height {
        let fy = (y as f32 + 0.5 - cy) * GRID as f32 / (4.0 * sigma_y) + GRID as f32 * 0.5 - 0.5;
        let iy = fy.floor() as isize;
        let dy = fy - iy as f32;
        for x in 0..width {
            let fx =
                (x as f32 + 0.5 - cx) * GRID as f32 / (4.0 * sigma_x) + GRID as f32 * 0.5 - 0.5;
            let ix = fx.floor() as isize;
            let dx = fx - ix as f32;
            let pixel = y * width + x;
            for (gy, wy) in [(iy, 1.0 - dy), (iy + 1, dy)] {
                if !(0..GRID as isize).contains(&gy) {
                    continue;
                }
                for (gx, wx) in [(ix, 1.0 - dx), (ix + 1, dx)] {
                    if !(0..GRID as isize).contains(&gx) {
                        continue;
                    }
                    let index = gy as usize * GRID + gx as usize;
                    let weight = wy * wx;
                    sums[0][index] += f32::from(occ[pixel]) * weight;
                    sums[1][index] += f32::from(rec[pixel]) * weight;
                }
            }
        }
    }
    let mut cells = [0u8; DESC_LEN];
    for channel in 0..2 {
        for index in 0..GRID * GRID {
            cells[channel * GRID * GRID + index] =
                (sums[channel][index] / cell_area).round().clamp(0.0, 255.0) as u8;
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn zero_padding_does_not_change_a_lane_descriptor() {
        let (width, height) = (12, 18);
        let mut occupancy = vec![0u8; width * height];
        let mut recommended = occupancy.clone();
        for y in 0..height {
            for x in 0..width {
                if (5..=6).contains(&x) || (y < 5 && x.abs_diff(6) <= y) {
                    occupancy[y * width + x] = 255;
                    recommended[y * width + x] = 255;
                } else if (7..=9).contains(&y) && x > 6 {
                    occupancy[y * width + x] = 192;
                }
            }
        }
        let original = descriptor_soft(&occupancy, &recommended, width, height).unwrap();
        let (padded_width, padded_height) = (27, 31);
        let mut padded_occ = vec![0; padded_width * padded_height];
        let mut padded_rec = padded_occ.clone();
        for y in 0..height {
            let from = y * width;
            let to = (y + 5) * padded_width + 7;
            padded_occ[to..to + width].copy_from_slice(&occupancy[from..from + width]);
            padded_rec[to..to + width].copy_from_slice(&recommended[from..from + width]);
        }
        let padded =
            descriptor_soft(&padded_occ, &padded_rec, padded_width, padded_height).unwrap();
        assert_eq!(original.aspect_q7, padded.aspect_q7);
        assert_eq!(original.cells, padded.cells);
    }
}
