use crate::frame::{percentile, Gray};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Rect {
    pub x: usize,
    pub y: usize,
    pub w: usize,
    pub h: usize,
}

pub struct Masks {
    pub ink: Vec<bool>,
    pub rec: Vec<bool>,
    pub occ_u8: Vec<u8>,
    pub rec_u8: Vec<u8>,
    pub dark: bool,
    pub bg: u8,
    pub denom: f32,
    gain: f32,
}

impl Masks {
    pub fn occ_of(&self, v: u8) -> u8 {
        occupancy(self.contrast_of(v) * self.gain)
    }

    pub(super) fn thin_ink(&self, v: u8) -> u8 {
        occupancy(self.contrast_of(v) * 1.2)
    }

    pub fn rec_of(&self, v: u8) -> u8 {
        (((self.contrast_of(v) - 0.38) / 0.34).clamp(0.0, 1.0) * 255.0).round() as u8
    }

    fn contrast_of(&self, v: u8) -> f32 {
        let v = f32::from(v);
        let bg = f32::from(self.bg);
        let diff = if self.dark { v - bg } else { bg - v };
        (diff / self.denom).clamp(0.0, 1.0)
    }
}

fn occupancy(contrast: f32) -> u8 {
    (((contrast - 0.10) / 0.14).clamp(0.0, 1.0) * 255.0).round() as u8
}

fn occupancy_gain(bg: u8, denom: f32) -> f32 {
    const DAY_GRAY: f32 = 169.0;
    const DAY_BACKGROUND: f32 = 245.0;
    if f32::from(bg) <= DAY_GRAY {
        return 1.0;
    }
    let gray_contrast = (DAY_BACKGROUND - DAY_GRAY) / DAY_BACKGROUND;
    (gray_contrast * denom / (f32::from(bg) - DAY_GRAY)).clamp(1.0, 2.0)
}

pub fn mask_pad(w: usize, h: usize) -> (usize, usize) {
    let pad_y = if h >= 58 {
        (h / 13).clamp(4, 6)
    } else if h >= 44 {
        2
    } else {
        0
    };
    let pad_x = if w >= 100 { (w / 90).clamp(3, 6) } else { 0 };
    (pad_x, pad_y)
}

#[derive(Clone, Debug)]
pub struct GridCandidate {
    pub slots: usize,
    pub c0: f32,
    pub cell: f32,
    pub resid: f32,
    pub boxes: Vec<Rect>,
}

const CELL_PER_STRIP_H: f32 = 43.25 / 69.0;
const PAD_PER_CELL: f32 = 8.5 / 43.25;
pub const MAX_LANES: usize = 8;
const GRID_RESID_MAX: f32 = 0.45;
const STRONG_EDGE: u8 = 16;
const WEAK_EDGE: u8 = 6;

pub fn frame_refs(g: &Gray) -> (u8, u8) {
    let mut hist = [0usize; 256];
    let mut total = 0usize;
    let step_y = (g.height / 240).max(1);
    let step_x = (g.width / 320).max(1);
    let mut y = 0;
    while y < g.height {
        let mut x = 0;
        while x < g.width {
            hist[g.at(x, y) as usize] += 1;
            total += 1;
            x += step_x;
        }
        y += step_y;
    }
    if total == 0 {
        return (0, 255);
    }
    (
        percentile(&hist, total, 0.005),
        percentile(&hist, total, 0.995),
    )
}

pub fn masks(g: &Gray, r: Rect) -> Masks {
    let (glo, ghi) = frame_refs(g);
    masks_with_refs(g, r, glo, ghi)
}

pub fn masks_with_refs(g: &Gray, r: Rect, global_lo: u8, global_hi: u8) -> Masks {
    let w = r.w.min(g.width.saturating_sub(r.x));
    let h = r.h.min(g.height.saturating_sub(r.y));
    let total = w * h;
    if total == 0 {
        return Masks {
            ink: Vec::new(),
            rec: Vec::new(),
            occ_u8: Vec::new(),
            rec_u8: Vec::new(),
            dark: true,
            bg: 0,
            denom: 1.0,
            gain: 1.0,
        };
    }

    let (pad_x, pad_y) = mask_pad(w, h);

    let mut hist = [0usize; 256];
    let mut inner_total = 0usize;
    for y in pad_y..h.saturating_sub(pad_y) {
        for x in pad_x..w.saturating_sub(pad_x) {
            hist[g.at(r.x + x, r.y + y) as usize] += 1;
            inner_total += 1;
        }
    }
    if inner_total == 0 {
        for y in 0..h {
            for x in 0..w {
                hist[g.at(r.x + x, r.y + y) as usize] += 1;
                inner_total += 1;
            }
        }
    }

    let bg = percentile(&hist, inner_total, 0.5);
    let local_lo = percentile(&hist, inner_total, 0.003);
    let local_hi = percentile(&hist, inner_total, 0.997);
    let dark = bg < 135;

    let headroom = f32::from(if dark { 255 - bg } else { bg });
    let observed_contrast = if dark {
        let fg = global_hi.max(local_hi) as f32;
        fg - bg as f32
    } else {
        let fg = global_lo.min(local_lo) as f32;
        bg as f32 - fg
    };
    let denom = observed_contrast.max(100.0).max(headroom * 0.88);
    let gain = occupancy_gain(bg, denom);

    let mut ink = vec![false; total];
    let mut rec = vec![false; total];
    let mut occ_u8 = vec![0u8; total];
    let mut rec_u8 = vec![0u8; total];

    for y in pad_y..h.saturating_sub(pad_y) {
        let mut row_ink = 0usize;
        for x in pad_x..w.saturating_sub(pad_x) {
            let v = g.at(r.x + x, r.y + y) as f32;
            let contrast = if dark {
                ((v - bg as f32) / denom).clamp(0.0, 1.0)
            } else {
                ((bg as f32 - v) / denom).clamp(0.0, 1.0)
            };
            let rec_f = ((contrast - 0.38) / 0.34).clamp(0.0, 1.0);
            let idx = y * w + x;
            let ou = occupancy(contrast * gain);
            let ru = (rec_f * 255.0).round() as u8;
            occ_u8[idx] = ou;
            rec_u8[idx] = ru;
            ink[idx] = ou >= 38;
            rec[idx] = ru >= 110 && ink[idx];
            if ink[idx] {
                row_ink += 1;
            }
        }
        if w >= 160 && row_ink * 100 >= w * 58 {
            for x in pad_x..w.saturating_sub(pad_x) {
                let idx = y * w + x;
                occ_u8[idx] = 0;
                rec_u8[idx] = 0;
                ink[idx] = false;
                rec[idx] = false;
            }
        }
    }

    if gain > 1.0 && pad_x > 0 {
        for left in [true, false] {
            let mut limit = (h / 3).min(w / 2 - pad_x);
            for y in (h / 3..h - pad_y).rev() {
                let mut span = 0;
                while span < limit {
                    let inset = pad_x + span;
                    let x = if left { inset } else { w - 1 - inset };
                    let i = y * w + x;
                    if !ink[i] {
                        break;
                    }
                    ink[i] = false;
                    rec[i] = false;
                    occ_u8[i] = 0;
                    rec_u8[i] = 0;
                    span += 1;
                }
                if span == 0 {
                    break;
                }
                limit = span;
            }
        }
    }

    Masks {
        ink,
        rec,
        occ_u8,
        rec_u8,
        dark,
        bg,
        denom,
        gain,
    }
}

fn row_stats(g: &Gray, x0: usize, x1: usize, y: usize) -> (i32, i32) {
    if y >= g.height || x1 <= x0 {
        return (0, 255);
    }
    let mut hist = [0usize; 256];
    let mut n = 0usize;
    let step = ((x1 - x0) / 96).max(1);
    let mut x = x0;
    while x < x1 {
        hist[g.at(x, y) as usize] += 1;
        n += 1;
        x += step;
    }
    if n == 0 {
        return (0, 255);
    }
    let p25 = percentile(&hist, n, 0.25) as i32;
    let p50 = percentile(&hist, n, 0.50) as i32;
    let p75 = percentile(&hist, n, 0.75) as i32;
    (p50, p75 - p25)
}

fn margins_flat_and_consistent(g: &Gray, r: Rect) -> bool {
    if r.w < 60 || r.h < 36 || r.x + r.w > g.width || r.y + r.h > g.height {
        return false;
    }
    let inset_x = (r.w / 10).clamp(8, 32);
    let x0 = r.x + inset_x;
    let x1 = r.x + r.w - inset_x;
    if x1 <= x0 + 20 {
        return false;
    }
    let dy = (r.h / 11).clamp(4, 8);
    let (m_top1, iqr_top1) = row_stats(g, x0, x1, r.y + dy);
    let (m_top2, iqr_top2) = row_stats(g, x0, x1, r.y + dy + 2);
    let (m_bot1, iqr_bot1) = row_stats(g, x0, x1, r.y + r.h - 1 - dy);
    let (m_bot2, iqr_bot2) = row_stats(g, x0, x1, r.y + r.h - 3 - dy);

    let top_iqr = iqr_top1.min(iqr_top2);
    let bot_iqr = iqr_bot1.min(iqr_bot2);
    let top_med = (m_top1 + m_top2) / 2;
    let bot_med = (m_bot1 + m_bot2) / 2;
    top_iqr <= 18 && bot_iqr <= 18 && (top_med - bot_med).abs() <= 18
}

fn edge_peaks(g: &Gray, cx0: usize, y: usize, out: &mut [u8]) {
    if y < 2 || y + 2 >= g.height {
        out.fill(0);
        return;
    }
    let span = cx0..cx0 + out.len();
    let above2 = &g.row(y - 2)[span.clone()];
    let above = &g.row(y - 1)[span.clone()];
    let center = &g.row(y)[span.clone()];
    let below = &g.row(y + 1)[span.clone()];
    let below2 = &g.row(y + 2)[span];
    for (i, peak) in out.iter_mut().enumerate() {
        let cur = center[i]
            .abs_diff(above[i])
            .max(below[i].abs_diff(above[i]));
        let prev = above[i].abs_diff(above2[i]);
        let next = below2[i].abs_diff(below[i]);
        *peak = if cur >= prev && cur >= next { cur } else { 0 };
    }
}

fn edge_runs(peaks: &[u8], thr: u8, min_len: usize) -> Vec<(usize, usize)> {
    let cw = peaks.len();
    let mut out = Vec::new();
    let mut start: Option<usize> = None;
    let mut gap = 0usize;
    for (dx, &peak) in peaks.iter().enumerate() {
        if peak >= thr {
            if start.is_none() {
                start = Some(dx);
            }
            gap = 0;
        } else if let Some(s0) = start {
            gap += 1;
            if gap > 4 {
                let end = dx - gap;
                if end + 1 >= s0 + min_len {
                    out.push((s0, end));
                }
                start = None;
                gap = 0;
            }
        }
    }
    if let Some(s0) = start {
        let end = cw - 1 - gap.min(cw - 1);
        if end >= s0 && end + 1 >= s0 + min_len {
            out.push((s0, end));
        }
    }
    out
}

fn edge_runs_within(
    peaks: &[u8],
    spans: &[(usize, usize)],
    thr: u8,
    min_len: usize,
) -> Vec<(usize, usize)> {
    spans
        .iter()
        .flat_map(|&(s, e)| {
            edge_runs(&peaks[s..=e], thr, min_len)
                .into_iter()
                .map(move |(a, b)| (s + a, s + b))
        })
        .collect()
}

fn expand_card_x(g: &Gray, cand: Rect, max_w: usize) -> Rect {
    let dy = (cand.h / 10).clamp(5, 9);
    let yt1 = (cand.y + dy).min(g.height - 1);
    let yt2 = (cand.y + dy + 2).min(g.height - 1);
    let yb1 = (cand.y + cand.h - 1 - dy).min(g.height - 1);
    let yb2 = (cand.y + cand.h - 3 - dy).min(g.height - 1);

    let inset = (cand.w / 8).clamp(8, 28);
    let (mt, _) = row_stats(
        g,
        cand.x + inset,
        (cand.x + cand.w - inset).max(cand.x + inset + 1),
        yt1,
    );
    let (mb, _) = row_stats(
        g,
        cand.x + inset,
        (cand.x + cand.w - inset).max(cand.x + inset + 1),
        yb1,
    );
    let tol = 24i32;

    let col_ok = |x: usize| -> bool {
        let vt = (g.at(x, yt1) as i32 + g.at(x, yt2) as i32) / 2;
        let vb = (g.at(x, yb1) as i32 + g.at(x, yb2) as i32) / 2;
        (vt - mt).abs() <= tol && (vb - mb).abs() <= tol
    };

    let mut x0 = cand.x;
    let mut x1 = cand.x + cand.w - 1;
    let mut bad = 0usize;
    let mut x = x0;
    while x > 0 && (x1 - x + 1) < max_w {
        x -= 1;
        if col_ok(x) {
            x0 = x;
            bad = 0;
        } else {
            bad += 1;
            if bad >= 3 {
                break;
            }
        }
    }
    bad = 0;
    x = x1;
    while x + 1 < g.width && (x + 1 - x0 + 1) <= max_w {
        x += 1;
        if col_ok(x) {
            x1 = x;
            bad = 0;
        } else {
            bad += 1;
            if bad >= 3 {
                break;
            }
        }
    }
    Rect {
        x: x0,
        y: cand.y,
        w: x1 - x0 + 1,
        h: cand.h,
    }
}

fn push_dedup(out: &mut Vec<Rect>, cand: Rect) {
    for r in out.iter_mut() {
        if r.y.abs_diff(cand.y) < 12
            && r.x.abs_diff(cand.x) < 36
            && r.w.abs_diff(cand.w) < 48
            && (r.x + r.w).abs_diff(cand.x + cand.w) < 36
            && r.h.abs_diff(cand.h) <= r.h.min(cand.h) / 14
        {
            if cand.w > r.w {
                *r = cand;
            }
            return;
        }
    }
    out.push(cand);
}

fn strips_in_corridor(g: &Gray, corridor: Rect, scale: f32, out: &mut Vec<Rect>) {
    let min_w = ((195.0 * scale).round() as usize).max(80);
    let max_w = ((610.0 * scale).round() as usize).min(g.width);
    let min_h = ((52.0 * scale).round() as usize).max(28);
    let max_h = ((84.0 * scale).round() as usize).max(min_h + 4);
    let nom_h = ((70.0 * scale).round() as usize).clamp(min_h, max_h);
    if max_w < min_w || corridor.h <= min_h + 4 {
        return;
    }

    let mut peaks = vec![0u8; corridor.w * corridor.h];
    for (dy, row) in peaks.chunks_exact_mut(corridor.w).enumerate() {
        edge_peaks(g, corridor.x, corridor.y + dy, row);
    }
    let mut weak: Vec<Vec<(usize, usize)>> = peaks
        .chunks_exact(corridor.w)
        .map(|row| edge_runs(row, WEAK_EDGE, min_w))
        .collect();
    let strong: Vec<Vec<(usize, usize)>> = peaks
        .chunks_exact(corridor.w)
        .zip(&weak)
        .map(|(row, spans)| edge_runs_within(row, spans, STRONG_EDGE, min_w))
        .collect();
    if g.height * 2 < g.width {
        let mut band = vec![0u8; corridor.w];
        for (dy, block) in peaks
            .windows(3 * corridor.w)
            .step_by(corridor.w)
            .enumerate()
        {
            if weak[dy..dy + 3].iter().any(|r| !r.is_empty()) {
                continue;
            }
            for (x, value) in band.iter_mut().enumerate() {
                *value = block[x]
                    .max(block[x + corridor.w])
                    .max(block[x + corridor.w * 2]);
            }
            weak[dy + 1] = edge_runs(&band, WEAK_EDGE, min_w);
        }
    }
    for rows in [strong, weak] {
        for y0 in 0..corridor.h.saturating_sub(min_h) {
            if rows[y0].is_empty() {
                continue;
            }
            let y1_hi = (y0 + max_h).min(corridor.h - 1);
            for y1 in (y0 + min_h)..=y1_hi {
                if rows[y1].is_empty() {
                    continue;
                }
                for &(s0, e0) in &rows[y0] {
                    for &(s1, e1) in &rows[y1] {
                        let lo = s0.max(s1);
                        let hi = e0.min(e1);
                        if hi <= lo {
                            continue;
                        }
                        let ow = hi - lo + 1;
                        if !(min_w..=max_w).contains(&ow) {
                            continue;
                        }
                        let has_mid_divider = ((y0 + 10)..y1.saturating_sub(9)).any(|ym| {
                            rows[ym].iter().any(|&(sm, em)| {
                                let mlo = sm.max(lo);
                                let mhi = em.min(hi);
                                mhi > mlo && (mhi - mlo + 1) * 10 >= ow * 8
                            })
                        });
                        if has_mid_divider {
                            continue;
                        }
                        let raw_cand = Rect {
                            x: corridor.x + lo,
                            y: corridor.y + y0,
                            w: ow,
                            h: y1 - y0 + 1,
                        };
                        let cand = expand_card_x(g, raw_cand, max_w);
                        if margins_flat_and_consistent(g, cand) {
                            push_dedup(out, cand);
                        }
                    }
                }
            }
        }

        for (dy, row) in rows.iter().enumerate() {
            for &(s0, e0) in row {
                let ow = e0 - s0 + 1;
                if !(min_w..=max_w).contains(&ow) {
                    continue;
                }
                if corridor.y + dy + nom_h <= g.height {
                    let raw_down = Rect {
                        x: corridor.x + s0,
                        y: corridor.y + dy,
                        w: ow,
                        h: nom_h,
                    };
                    let down = expand_card_x(g, raw_down, max_w);
                    if margins_flat_and_consistent(g, down) {
                        push_dedup(out, down);
                    }
                }
                if dy + 1 >= nom_h {
                    let raw_up = Rect {
                        x: corridor.x + s0,
                        y: corridor.y + dy + 1 - nom_h,
                        w: ow,
                        h: nom_h,
                    };
                    let up = expand_card_x(g, raw_up, max_w);
                    if margins_flat_and_consistent(g, up) {
                        push_dedup(out, up);
                    }
                }
            }
        }
    }
}

fn search_scale(g: &Gray) -> f32 {
    (g.width as f32 / 1920.0).clamp(0.45, 2.5)
}

fn search_corridors(g: &Gray) -> Vec<Rect> {
    if g.width < 240 || g.height < 120 {
        return Vec::new();
    }
    [
        Rect {
            x: g.width / 100,
            y: g.height * 7 / 100,
            w: g.width * 46 / 100,
            h: (g.height * 76 / 100).max(g.width * 3 / 8) - g.height * 7 / 100,
        },
        Rect {
            x: g.width * 54 / 100,
            y: g.height * 20 / 100,
            w: g.width * 45 / 100,
            h: g.height * 46 / 100,
        },
    ]
    .into_iter()
    .map(|c| Rect {
        w: c.w.min(g.width.saturating_sub(c.x)),
        h: c.h.min(g.height.saturating_sub(c.y)),
        ..c
    })
    .filter(|c| c.w > 100 && c.h > 50)
    .collect()
}

pub fn find_strips(g: &Gray) -> Vec<Rect> {
    let scale = search_scale(g);
    let mut out = Vec::new();
    for corridor in search_corridors(g) {
        strips_in_corridor(g, corridor, scale, &mut out);
    }
    without_nested(out)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Neighbourhood {
    area: Rect,
    corridor: Rect,
}

impl Neighbourhood {
    pub fn around(g: &Gray, previous: Rect) -> Option<Self> {
        let corridor = search_corridors(g)
            .into_iter()
            .map(|c| {
                if c.x > g.width / 2 {
                    Rect {
                        w: g.width - c.x,
                        ..c
                    }
                } else {
                    c
                }
            })
            .find(|c| {
                previous.x >= c.x
                    && previous.y >= c.y
                    && previous.x + previous.w <= c.x + c.w
                    && previous.y + previous.h <= c.y + c.h
            })?;
        let pad_x = previous.h * 2;
        let pad_y = previous.h;
        let x0 = previous.x.saturating_sub(pad_x).max(corridor.x);
        let y0 = previous.y.saturating_sub(pad_y).max(corridor.y);
        let x1 = (previous.x + previous.w + pad_x).min(corridor.x + corridor.w);
        let y1 = (previous.y + previous.h + pad_y).min(corridor.y + corridor.h);
        let area = Rect {
            x: x0,
            y: y0,
            w: x1 - x0,
            h: y1 - y0,
        };
        (area.w > 100 && area.h > 50).then_some(Self { area, corridor })
    }

    pub fn strips(&self, g: &Gray) -> Vec<Rect> {
        let mut out = Vec::new();
        strips_in_corridor(g, self.area, search_scale(g), &mut out);
        without_nested(out)
    }

    pub fn reaches_cut_edge(&self, rect: Rect) -> bool {
        let margin = (rect.h / 8).max(2);
        let (a, c) = (self.area, self.corridor);
        (a.x > c.x && rect.x <= a.x + margin)
            || (a.y > c.y && rect.y <= a.y + margin)
            || (a.x + a.w < c.x + c.w && rect.x + rect.w + margin >= a.x + a.w)
            || (a.y + a.h < c.y + c.h && rect.y + rect.h + margin >= a.y + a.h)
    }
}

fn without_nested(out: Vec<Rect>) -> Vec<Rect> {
    out.iter()
        .copied()
        .filter(|r| {
            !out.iter().any(|other| {
                if r.y.abs_diff(other.y) > r.h / 14
                    || r.h.abs_diff(other.h) > r.h / 14
                    || other.x > r.x
                    || other.x + other.w < r.x + r.w
                {
                    return false;
                }
                let extra_left = r.x - other.x;
                let extra_right = other.x + other.w - r.x - r.w;
                extra_left.max(extra_right) as f32 >= 2.0 * r.h as f32 * CELL_PER_STRIP_H
            })
        })
        .collect()
}

fn best_internal_phase(prof: &[f64], c0: f32, n: usize, cell: f32) -> f32 {
    if n <= 1 {
        return c0;
    }
    let w = prof.len();
    let max_shift = (0.45 * cell).max(1.0);
    let steps = (max_shift * 2.0).round() as i32;
    let mut best = c0;
    let mut best_cost = f64::MAX;

    for s in -steps..=steps {
        let d = s as f32 * 0.5;
        let c = c0 + d;
        let mut cost = 0.04 * (d.abs() as f64);
        let mut valid = true;
        for i in 1..n {
            let b = c + i as f32 * cell - cell / 2.0;
            if b < 2.0 || b >= (w.saturating_sub(2)) as f32 {
                valid = false;
                break;
            }
            let lo = (b - 1.5).round().max(0.0) as usize;
            let hi = ((b + 1.5).round() as usize + 1).min(w);
            for &v in &prof[lo..hi] {
                cost += v;
            }
        }
        if valid && cost < best_cost {
            best_cost = cost;
            best = c;
        }
    }
    best
}

fn slice_for_phase(
    occ_u8: &[u8],
    w: usize,
    h: usize,
    n: usize,
    c0: f32,
    cell: f32,
) -> Option<(usize, Vec<Rect>)> {
    let scale = (h as f32 / 69.0).clamp(0.45, 2.5);
    let min_w = ((12.0 * scale).floor() as usize).max(5);
    let max_w = ((46.0 * scale).ceil() as usize).max(min_w + 6);
    let max_spread = ((24.0 * scale).ceil() as usize).max(12);

    let mut boxes = Vec::with_capacity(n);
    let mut first_slot = None;
    for i in 0..n {
        let x0 = (c0 + i as f32 * cell - cell / 2.0).round().max(0.0) as usize;
        let x1 = ((c0 + i as f32 * cell + cell / 2.0).round() as usize).min(w);
        if x1 <= x0 || x1 - x0 < 4 {
            continue;
        }
        let mut y0 = h;
        let mut y1 = 0usize;
        let mut bx0 = x1;
        let mut bx1 = x0;
        let mut any = false;
        for thr in [38u8, 22u8] {
            y0 = h;
            y1 = 0;
            bx0 = x1;
            bx1 = x0;
            any = false;
            for y in 0..h {
                for x in x0..x1 {
                    if occ_u8[y * w + x] >= thr {
                        any = true;
                        y0 = y0.min(y);
                        y1 = y1.max(y);
                        bx0 = bx0.min(x);
                        bx1 = bx1.max(x);
                    }
                }
            }
            if any && (y1 - y0 + 1) >= ((18.0 * scale) as usize).max(8) {
                break;
            }
        }
        if !any {
            continue;
        }
        let first = *first_slot.get_or_insert(i);
        if i != first + boxes.len() {
            return None;
        }
        boxes.push(Rect {
            x: bx0,
            y: y0,
            w: bx1 - bx0 + 1,
            h: y1 - y0 + 1,
        });
    }

    let first_slot = first_slot?;
    if n - boxes.len() > 1 {
        return None;
    }

    let mut ws: Vec<usize> = boxes.iter().map(|b| b.w).collect();
    let mut hs: Vec<usize> = boxes.iter().map(|b| b.h).collect();
    ws.sort_unstable();
    hs.sort_unstable();
    let min_bw = *ws.first()?;
    let max_bw = *ws.last()?;
    if min_bw < min_w || max_bw > max_w || max_bw - min_bw > max_spread {
        return None;
    }
    let median_h = hs[hs.len() / 2] as f32 / h.max(1) as f32;
    let min_ratio = if boxes.len() == 1 { 0.30 } else { 0.47 };
    if !(min_ratio..=0.84).contains(&median_h) {
        return None;
    }
    Some((first_slot, boxes))
}

pub fn grid_candidates(occ_u8: &[u8], w: usize, h: usize) -> Vec<GridCandidate> {
    if w < 24 || h < 20 || occ_u8.len() < w * h {
        return Vec::new();
    }
    let cell = h as f32 * CELL_PER_STRIP_H;
    let pad = cell * PAD_PER_CELL;
    let mut prof = vec![0f64; w];
    for x in 0..w {
        let mut c = 0f64;
        for y in 0..h {
            c += occ_u8[y * w + x] as f64 * (1.0 / 255.0);
        }
        prof[x] = c;
    }
    let (pad_x, _) = mask_pad(w, h);
    for left in [true, false] {
        let col = |i: usize| if left { i } else { w - 1 - i };
        let mut end = pad_x;
        let mut top = false;
        let mut bottom = false;
        for i in pad_x..h.min(w / 2) {
            if i > end + 2 {
                break;
            }
            let x = col(i);
            if prof[x] >= 1.0 {
                end = i + 1;
                top |= occ_u8[(h / 10) * w + x] >= 38;
                bottom |= occ_u8[(h - h / 10 - 1) * w + x] >= 38;
            }
        }
        if top && bottom && end + h / 2 < w / 2 && (end..end + h / 2).all(|i| prof[col(i)] < 1.0) {
            for i in pad_x..end {
                prof[col(i)] = 0.0;
            }
        }
    }
    let peak = prof.iter().cloned().fold(0.0f64, f64::max);
    if peak < 2.5 {
        return Vec::new();
    }
    let gate = (peak * 0.07).max(1.1);
    let mut runs: Vec<(usize, usize)> = Vec::new();
    let mut start: Option<usize> = None;
    for (x, &v) in prof.iter().enumerate() {
        if v >= gate {
            if start.is_none() {
                start = Some(x);
            }
        } else if let Some(s) = start {
            runs.push((s, x - 1));
            start = None;
        }
    }
    if let Some(s) = start {
        runs.push((s, w - 1));
    }
    let mut merged: Vec<(usize, usize)> = Vec::new();
    for r in runs {
        if let Some(last) = merged.last_mut() {
            if (r.0 as f32 - last.1 as f32) <= 0.62 * cell {
                last.1 = r.1;
                continue;
            }
        }
        merged.push(r);
    }
    let Some((xl, xr)) = merged.into_iter().max_by(|a, b| {
        let sa: f64 = prof[a.0..=a.1].iter().sum();
        let sb: f64 = prof[b.0..=b.1].iter().sum();
        sa.partial_cmp(&sb).unwrap_or(std::cmp::Ordering::Equal)
    }) else {
        return Vec::new();
    };

    let block_w = (xr - xl + 1) as f32 + 2.0 * pad;
    let n_raw = block_w / cell;
    let n_primary = n_raw.round() as i32;

    let mut n_list = Vec::new();
    for dn in [0i32, 1, -1] {
        let nc = n_primary + dn;
        let max_r = if dn == 0 { GRID_RESID_MAX } else { 0.56 };
        if (1..=MAX_LANES as i32).contains(&nc) && (n_raw - nc as f32).abs() <= max_r {
            n_list.push((nc as usize, (n_raw - nc as f32).abs()));
        }
    }
    if n_list.is_empty() {
        return Vec::new();
    }

    let half = cell / 2.0;
    let slot_span = |cx: f32| {
        let a = (cx - half).round().max(0.0) as usize;
        let b = ((cx + half).round() as usize).min(w);
        a.min(b)..b
    };

    let mut out = Vec::new();
    for (base_n, resid) in n_list {
        let c_geo_init = (xl as f32 + xr as f32) * 0.5 - (base_n as f32 - 1.0) * cell * 0.5;
        let c_snap_init = best_internal_phase(&prof, c_geo_init, base_n, cell);

        let mut n = base_n;
        let mut c_base = c_snap_init;
        let mut masses: Vec<f64> = (0..n)
            .map(|i| prof[slot_span(c_base + i as f32 * cell)].iter().sum())
            .collect();
        masses.sort_by(|a, b| a.partial_cmp(b).unwrap_or(std::cmp::Ordering::Equal));
        let reference = masses[masses.len() / 2];
        if reference > 0.0 {
            let extend = |edge: f32, step: f32, remaining: usize| {
                let mut count = 0;
                for i in 1..=remaining {
                    let cx = edge + i as f32 * step;
                    if cx - half <= 1.0 || cx + half >= w as f32 - 1.0 {
                        break;
                    }
                    let span = slot_span(cx);
                    let mass = prof[span.clone()].iter().sum::<f64>();
                    if mass >= 0.18 * reference {
                        count = i;
                    } else if mass < 0.12 * reference
                        || occ_u8
                            .chunks_exact(w)
                            .filter(|row| row[span.clone()].iter().any(|&v| v >= 38))
                            .take(h / 4)
                            .count()
                            < h / 4
                    {
                        break;
                    }
                }
                count
            };
            let left = extend(c_base, -cell, MAX_LANES - n);
            let right = extend(c_base + (n - 1) as f32 * cell, cell, MAX_LANES - n - left);
            c_base -= left as f32 * cell;
            n += left + right;
        }
        let c_snap = best_internal_phase(&prof, c_base, n, cell);
        let c_geo = if n == base_n { c_geo_init } else { c_base };

        let centered_first_slot = (w as f32 - (n - 1) as f32 * cell) / 2.0;
        let centered_phase =
            ((centered_first_slot - c_geo).abs() <= cell * 0.55).then_some(centered_first_slot);
        for phase in [c_snap, c_geo, c_snap - 3.5, c_snap + 3.5]
            .into_iter()
            .chain(centered_phase)
        {
            if out
                .iter()
                .any(|g: &GridCandidate| g.slots == n && (g.c0 - phase).abs() < 1.2)
            {
                continue;
            }
            if let Some((first_slot, boxes)) = slice_for_phase(occ_u8, w, h, n, phase, cell) {
                let c0 = phase + first_slot as f32 * cell;
                let slots = boxes.len();
                if !out
                    .iter()
                    .any(|g| g.slots == slots && (g.c0 - c0).abs() < 1.2)
                {
                    out.push(GridCandidate {
                        slots,
                        c0,
                        cell,
                        resid,
                        boxes,
                    });
                }
            }
        }
    }
    out
}

pub fn grid_slots(ink: &[bool], w: usize, h: usize) -> Option<(Vec<Rect>, usize)> {
    let occ_u8: Vec<u8> = ink.iter().map(|&b| if b { 255 } else { 0 }).collect();
    grid_candidates(&occ_u8, w, h)
        .into_iter()
        .next()
        .map(|g| (g.boxes, g.slots))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn card_edges_and_lane_pitch_survive_candidate_deduplication() {
        let card = Rect {
            x: 120,
            y: 180,
            w: 530,
            h: 70,
        };
        let shifted = Rect {
            x: card.x + 27,
            y: card.y + 7,
            w: card.w + 18,
            ..card
        };
        let tall = Rect { h: 78, ..card };
        for other in [shifted, tall] {
            for (first, second) in [(card, other), (other, card)] {
                let mut out = vec![first];
                push_dedup(&mut out, second);
                assert_eq!(out, [first, second]);
            }
        }
    }

    #[test]
    fn nearby_edges_of_the_same_strip_keep_only_the_wider_crop() {
        let mut out = Vec::new();
        for inset in [3, 0, 1] {
            push_dedup(
                &mut out,
                Rect {
                    x: 85 + inset,
                    y: 119 + inset,
                    w: 355 - 2 * inset,
                    h: 47 + inset,
                },
            );
        }
        assert_eq!(out.len(), 1);
        assert_eq!(out[0].w, 355);
    }

    #[test]
    fn weak_slots_between_strong_groups_are_kept_in_the_grid() {
        let (w, h) = (320, 69);
        for reversed in [false, true] {
            let mut ink = vec![0u8; w * h];
            for (i, center) in [74, 117, 160, 203, 246].into_iter().enumerate() {
                let center = if reversed { w - center } else { center };
                let (half, value) = if i == 1 || i == 2 { (7, 50) } else { (9, 255) };
                for y in 14..55 {
                    ink[y * w + center - half..y * w + center + half].fill(value);
                }
            }
            let grids = grid_candidates(&ink, w, h);
            assert!(!grids.is_empty());
            assert!(grids.iter().all(|grid| grid.slots == 5));
        }
    }

    #[test]
    fn thin_horizontal_streak_does_not_connect_separate_groups() {
        let (w, h) = (320, 69);
        let mut ink = vec![0u8; w * h];
        for center in [74, 117, 203] {
            for y in 14..55 {
                ink[y * w + center - 9..y * w + center + 9].fill(255);
            }
        }
        for y in 32..36 {
            ink[y * w + 140..y * w + 180].fill(165);
        }
        let grids = grid_candidates(&ink, w, h);
        assert!(!grids.is_empty());
        assert!(grids.iter().all(|grid| grid.slots == 2));
    }

    fn reference_runs(
        g: &Gray,
        cx0: usize,
        cw: usize,
        y: usize,
        thr: i32,
        min_len: usize,
    ) -> Vec<(usize, usize)> {
        if y < 2 || y + 2 >= g.height {
            return Vec::new();
        }
        let mut out = Vec::new();
        let mut start: Option<usize> = None;
        let mut gap = 0usize;
        for dx in 0..cw {
            let x = cx0 + dx;
            let cur = (g.at(x, y) as i32 - g.at(x, y - 1) as i32)
                .abs()
                .max((g.at(x, y + 1) as i32 - g.at(x, y - 1) as i32).abs());
            let prev = (g.at(x, y - 1) as i32 - g.at(x, y - 2) as i32).abs();
            let next = (g.at(x, y + 2) as i32 - g.at(x, y + 1) as i32).abs();
            if cur >= thr && cur >= prev && cur >= next {
                if start.is_none() {
                    start = Some(dx);
                }
                gap = 0;
            } else if let Some(s0) = start {
                gap += 1;
                if gap > 4 {
                    let end = dx - gap;
                    if end + 1 >= s0 + min_len {
                        out.push((s0, end));
                    }
                    start = None;
                    gap = 0;
                }
            }
        }
        if let Some(s0) = start {
            let end = cw - 1 - gap.min(cw - 1);
            if end >= s0 && end + 1 >= s0 + min_len {
                out.push((s0, end));
            }
        }
        out
    }

    fn cards_with_noise(width: usize, height: usize, seed: u32) -> Gray {
        let mut state = seed;
        let mut data = Vec::with_capacity(width * height);
        for y in 0..height {
            for x in 0..width {
                state = state.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                let noise = (state >> 27) as u8;
                let card = (x / 37 + y / 23 + seed as usize).is_multiple_of(5);
                let edge = y % 41 < 2 || x.is_multiple_of(59);
                let base = match (card, edge) {
                    (true, _) => 210,
                    (false, true) => 30 + (x % 200) as u8,
                    _ => 60,
                };
                data.push(base.saturating_add(noise));
            }
        }
        Gray {
            width,
            height,
            data,
        }
    }

    #[test]
    fn edge_runs_match_the_per_pixel_scan() {
        for seed in 0..6 {
            let g = cards_with_noise(331, 97, seed);
            for (cx0, cw) in [(0, 331), (7, 260), (120, 211)] {
                let mut peaks = vec![0; cw];
                for y in 0..g.height {
                    edge_peaks(&g, cx0, y, &mut peaks);
                    for min_len in [1, 5, 80] {
                        for thr in [1u8, WEAK_EDGE, STRONG_EDGE, 40] {
                            assert_eq!(
                                edge_runs(&peaks, thr, min_len),
                                reference_runs(&g, cx0, cw, y, thr as i32, min_len),
                                "seed={seed} cx0={cx0} y={y} thr={thr} min_len={min_len}"
                            );
                        }
                        let weak = edge_runs(&peaks, WEAK_EDGE, min_len);
                        for thr in [WEAK_EDGE, STRONG_EDGE, 40] {
                            assert_eq!(
                                edge_runs_within(&peaks, &weak, thr, min_len),
                                edge_runs(&peaks, thr, min_len),
                                "seed={seed} cx0={cx0} y={y} thr={thr} min_len={min_len}"
                            );
                        }
                    }
                }
            }
        }
    }
}
