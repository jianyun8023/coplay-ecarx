pub mod fingerprint;
pub mod glyph;
pub mod matcher;
pub mod strip;
pub mod table;

use crate::frame::Gray;
use glyph::{Family, Slot};
use strip::Rect;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Lane {
    pub number: i32,
    pub icon_id: i32,
    pub family: &'static str,
    pub code: &'static str,
    pub dirs: Vec<&'static str>,
    pub highlight: Vec<&'static str>,
    pub recommended: bool,
}

#[derive(Clone, Debug)]
pub struct Bar {
    pub rect: Rect,
    pub offset_x: isize,
    pub slots: usize,
    pub lanes: Vec<Lane>,
}

const SHAPE_DIRS: &[(&str, &[&str])] = &[
    ("0", &["straight"]),
    ("1", &["left"]),
    ("2", &["left", "straight"]),
    ("3", &["right"]),
    ("4", &["straight", "right"]),
    ("5", &["uturn"]),
    ("6", &["left", "right"]),
    ("7", &["straight", "left", "right"]),
    ("8", &["uturn"]),
    ("9", &["straight", "uturn"]),
    ("a", &["straight", "uturn"]),
    ("b", &["left", "uturn"]),
    ("c", &["right", "uturn"]),
    ("d", &["straight"]),
    ("e", &["left", "uturn"]),
    ("10", &["straight", "left", "uturn"]),
    ("11", &["right", "uturn"]),
    ("12", &["left", "right", "uturn"]),
    ("13", &["straight", "right", "uturn"]),
    ("14", &["left", "uturn"]),
];

const TYPE_SHAPES: &[&str] = &["15", "16", "17", "18", "19", "64"];

fn rec_dir(rec: &str) -> Option<&'static str> {
    match rec {
        "0" => Some("straight"),
        "1" => Some("left"),
        "3" => Some("right"),
        "5" | "8" => Some("uturn"),
        _ => None,
    }
}

pub fn split_code(code: &str) -> Option<(&'static str, &str)> {
    for &t in TYPE_SHAPES {
        if code.starts_with(t) {
            return Some((t, ""));
        }
    }
    let mut candidates = Vec::new();
    for len in [2usize, 1] {
        if code.len() >= len && code.is_char_boundary(len) {
            let head = &code[..len];
            if let Some(&(shape, dirs)) = SHAPE_DIRS.iter().find(|&&(s, _)| s == head) {
                let rest = &code[len..];
                let consistent = !rest.is_empty()
                    && (rest == shape || rec_dir(rest).is_some_and(|d| dirs.contains(&d)));
                candidates.push((shape, rest, consistent));
            }
        }
    }
    if let Some(&(shape, rest, _)) = candidates.iter().find(|&&(_, _, ok)| ok) {
        return Some((shape, rest));
    }
    if let Some(&(shape, rest, _)) = candidates.iter().find(|&&(_, rest, _)| rest.is_empty()) {
        return Some((shape, rest));
    }
    candidates.first().map(|&(shape, rest, _)| (shape, rest))
}

pub fn decode_semantics(family: Family, code: &str) -> (Vec<&'static str>, Vec<&'static str>) {
    if TYPE_SHAPES
        .iter()
        .any(|t| code == *t || (family == Family::Front && code.starts_with(t)))
    {
        return (Vec::new(), Vec::new());
    }
    match family {
        Family::Back => {
            let dirs = SHAPE_DIRS
                .iter()
                .find(|&&(s, _)| s == code)
                .map(|&(_, d)| d.to_vec())
                .unwrap_or_default();
            (dirs, Vec::new())
        }
        Family::Front => {
            let Some((shape, rec)) = split_code(code) else {
                return (Vec::new(), Vec::new());
            };
            let Some(&(_, dirs_slice)) = SHAPE_DIRS.iter().find(|&&(s, _)| s == shape) else {
                return (Vec::new(), Vec::new());
            };
            let dirs = dirs_slice.to_vec();
            let highlight = if rec.is_empty() {
                Vec::new()
            } else if rec == shape {
                dirs.clone()
            } else if let Some(h) = rec_dir(rec) {
                vec![h]
            } else {
                Vec::new()
            };
            (dirs, highlight)
        }
    }
}

pub fn dirs_of(code: &str) -> Vec<&'static str> {
    decode_semantics(Family::Front, code).0
}

type GlyphMatcher = fn(&matcher::Descriptor, bool) -> Option<(&'static table::Glyph, f32, f32)>;

enum RoiMatch {
    Recognized(Bar, f32),
    Rejected,
    Degraded,
}

const NEIGHBOR_INK_RATIO: f32 = 0.25;
const NEIGHBOR_WEAK_RATIO: f32 = 0.4;
const NEIGHBOR_MIN_VISIBLE: f32 = 0.1;
const NEIGHBOR_ROW_RATIO: f32 = 0.45;
const NEIGHBOR_HALF_WIDTH: f32 = 0.35;

fn inside_mask(r: Rect, x: usize, y: usize) -> bool {
    let (pad_x, pad_y) = strip::mask_pad(r.w, r.h);
    x >= r.x + pad_x && x + pad_x < r.x + r.w && y >= r.y + pad_y && y + pad_y < r.y + r.h
}

fn neighbor_crop(
    g: &Gray,
    rect: Rect,
    m: &strip::Masks,
    context: &[Rect],
    (xa, xb): (usize, usize),
    (y0, y1): (usize, usize),
) -> (Vec<u8>, Vec<u8>, usize) {
    let w = xb - xa;
    let mut known = 0usize;
    let mut occ = vec![0u8; w * (y1 - y0)];
    let mut rec = vec![0u8; w * (y1 - y0)];
    for y in y0..y1 {
        for x in xa..xb {
            let i = (y - y0) * w + (x - xa);
            if inside_mask(rect, x, y) {
                let j = (y - rect.y) * rect.w + (x - rect.x);
                occ[i] = m.occ_u8[j];
                rec[i] = m.rec_u8[j];
                known += 1;
            } else if context.iter().any(|&r| inside_mask(r, x, y)) {
                occ[i] = m.occ_of(g.at(x, y));
                rec[i] = m.rec_of(g.at(x, y));
                known += 1;
            }
        }
    }
    (occ, rec, known)
}

#[allow(clippy::too_many_arguments)]
fn lane_block_continues(
    g: &Gray,
    rect: Rect,
    m: &strip::Masks,
    cand: &strip::GridCandidate,
    band: (usize, usize),
    context: &[Rect],
    best_match: GlyphMatcher,
    slot_limit: f32,
) -> bool {
    let mut lane_ink: Vec<usize> = cand
        .boxes
        .iter()
        .map(|b| {
            (b.y..b.y + b.h)
                .flat_map(|y| &m.occ_u8[y * rect.w + b.x..y * rect.w + b.x + b.w])
                .filter(|&&v| v >= 38)
                .count()
        })
        .collect();
    lane_ink.sort_unstable();
    let min_ink = lane_ink[lane_ink.len() / 2] as f32 * NEIGHBOR_INK_RATIO;
    let (band_y, band_h) = band;
    let y0 = rect.y + band_y;
    let y1 = (y0 + band_h).min(g.height);
    let span = |lo: f32, hi: f32| -> Option<(usize, usize)> {
        let lo = (rect.x as f32 + lo).round();
        let hi = (rect.x as f32 + hi).round();
        if hi <= 0.0 {
            return None;
        }
        let xa = lo.max(0.0) as usize;
        let xb = (hi as usize).min(g.width);
        (xb > xa).then_some((xa, xb))
    };

    let first = cand.c0;
    let last = cand.c0 + (cand.slots as f32 - 1.0) * cand.cell;
    for (edge, step) in [(first, -cand.cell), (last, cand.cell)] {
        for k in 1..=strip::MAX_LANES {
            let center = edge + k as f32 * step;
            let half = NEIGHBOR_HALF_WIDTH * cand.cell;
            let Some(window) = span(center - half, center + half) else {
                break;
            };
            let (occ, _, known) = neighbor_crop(g, rect, m, context, window, (y0, y1));
            let w = window.1 - window.0;
            let visible = known as f32 / occ.len().max(1) as f32;
            if visible < NEIGHBOR_MIN_VISIBLE {
                if std::env::var_os("LANE_VISION_DEBUG").is_some() {
                    eprintln!("    neighbor x={window:?} visible={visible:.2} too small");
                }
                break;
            }
            let min_ink = (min_ink * visible).max(8.0);
            let ink = occ.iter().filter(|&&v| v >= 38).count();
            let rows = occ
                .chunks(w)
                .filter(|row| row.iter().any(|&v| v >= 38))
                .count();
            if std::env::var_os("LANE_VISION_DEBUG").is_some() {
                eprintln!(
                    "    neighbor x={window:?} ink={ink} min={min_ink:.0} rows={rows}/{band_h} visible={visible:.2}"
                );
            }
            if (ink as f32) < min_ink * NEIGHBOR_WEAK_RATIO
                || (rows as f32) < band_h as f32 * NEIGHBOR_ROW_RATIO
            {
                break;
            }
            let half = 0.5 * cand.cell;
            let Some(slot_span) = span(center - half, center + half) else {
                return true;
            };
            let (occ, rec, _) = neighbor_crop(g, rect, m, context, slot_span, (y0, y1));
            let skippable =
                matcher::descriptor_soft(&occ, &rec, slot_span.1 - slot_span.0, y1 - y0)
                    .and_then(|desc| best_match(&desc, m.dark))
                    .is_some_and(|(glyph, dist, _)| {
                        dist <= slot_limit
                            && glyph::slot(glyph.family, glyph.code) == Some(Slot::Skip)
                    });
            if skippable {
                continue;
            }
            if ink as f32 >= min_ink {
                return true;
            }
            break;
        }
    }
    false
}

fn evaluate_roi_scored(
    g: &Gray,
    rect: Rect,
    refs: (u8, u8),
    softened: bool,
    compensate: bool,
    context: &[Rect],
) -> RoiMatch {
    const SOFT_SLOT_LIMIT: f32 = 400.0;
    const SOFT_MEAN_LIMIT: f32 = 360.0;
    const SOFT_MATCH_MARGIN: f32 = 29.0;
    const STRICT_SKIP_LIMIT: f32 = 360.0;
    const SOFT_SKIP_LIMIT: f32 = 285.0;
    const MAX_CENTER_OFFSET: f32 = 0.20;
    const MIN_OUTER_GAP_CELLS: f32 = 0.6;
    const MIN_VISIBLE_CONTRAST: f32 = 0.28;

    if rect.w < 24 || rect.h < 20 || rect.x + rect.w > g.width || rect.y + rect.h > g.height {
        return RoiMatch::Rejected;
    }
    let m = strip::masks_for_match(g, rect, refs, compensate);
    if compensate && m.dark {
        return RoiMatch::Rejected;
    }
    if softened && !m.rec.iter().any(|&pixel| pixel) {
        return RoiMatch::Rejected;
    }
    let nominal_h = if compensate {
        (g.width * 70 + 960) / 1920
    } else {
        rect.h
    };
    let candidates = strip::grid_candidates_scaled(&m.occ_u8, rect.w, rect.h, nominal_h);
    if candidates.is_empty() {
        return RoiMatch::Rejected;
    }

    let debug = std::env::var_os("LANE_VISION_DEBUG").is_some();
    let best_match = if softened {
        matcher::best_softened
    } else {
        matcher::best_for_theme
    };
    let mut best_bar: Option<(Bar, f32)> = None;
    let (slot_limit, mean_limit) = if softened {
        (SOFT_SLOT_LIMIT, SOFT_MEAN_LIMIT)
    } else {
        (matcher::MAX_SLOT_DIST, matcher::MAX_MEAN_DIST)
    };

    for cand in candidates {
        let left = cand.boxes.first().map_or(0, |b| b.x);
        let right = cand.boxes.last().map_or(0, |b| rect.w - b.x - b.w);
        let center_off = left.abs_diff(right) as f32 / (2 * rect.w) as f32;
        let shifted = center_off > MAX_CENTER_OFFSET;
        if shifted {
            let gap = left.min(right);
            if softened || cand.slots < 2 || (gap as f32) < cand.cell * MIN_OUTER_GAP_CELLS {
                continue;
            }
            let outer = if left < right {
                0..gap
            } else {
                rect.w - gap..rect.w
            };
            if m.ink
                .chunks_exact(rect.w)
                .take(rect.h / 2)
                .any(|row| row[outer.clone()].contains(&true))
            {
                continue;
            }
        }
        if debug {
            eprintln!(
                "  grid cand slots={} c0={:.1} boxes={:?}",
                cand.slots, cand.c0, cand.boxes
            );
        }
        let mut ys: Vec<usize> = cand.boxes.iter().map(|b| b.y).collect();
        let mut hs: Vec<usize> = cand.boxes.iter().map(|b| b.h).collect();
        ys.sort_unstable();
        hs.sort_unstable();
        let median_y0 = ys[ys.len() / 2];
        let median_h = hs[hs.len() / 2].max(1);

        let mut lanes = Vec::with_capacity(cand.boxes.len());
        let mut number = 0;
        let mut dist_sum = 0f32;
        let mut matched_slots = 0usize;
        let mut visible_ink = false;
        let mut sparse_ink = false;
        let mut visible_marker = false;
        let mut rejected = false;

        for b in &cand.boxes {
            let crop_slot = |cy: usize, ch: usize, thin: bool| -> Option<matcher::Descriptor> {
                let ch = ch.min(rect.h.saturating_sub(cy));
                let (x0, width) = if thin {
                    let center = cand.c0 + matched_slots as f32 * cand.cell;
                    let start = (center - cand.cell * 0.5).round().max(0.0) as usize;
                    let end = ((center + cand.cell * 0.5).round() as usize).min(rect.w);
                    (start, end.saturating_sub(start))
                } else {
                    (b.x, b.w)
                };
                if ch == 0 || width == 0 {
                    return None;
                }
                let mut so = vec![0u8; width * ch];
                let mut sr = vec![0u8; width * ch];
                for y in 0..ch {
                    for x in 0..width {
                        let idx = (cy + y) * rect.w + (x0 + x);
                        so[y * width + x] = if thin {
                            m.thin_ink(g.at(rect.x + x0 + x, rect.y + cy + y))
                        } else {
                            m.occ_u8[idx]
                        };
                        sr[y * width + x] = m.rec_u8[idx];
                    }
                }
                matcher::descriptor_soft(&so, &sr, width, ch)
            };

            let Some(desc) = crop_slot(b.y, b.h, false) else {
                rejected = true;
                break;
            };
            let Some(mut hit) = best_match(&desc, m.dark) else {
                rejected = true;
                break;
            };

            if b.h > median_h + 5 {
                let ry = median_y0.max(b.y).min((b.y + b.h).saturating_sub(median_h));
                if let Some(rdesc) = crop_slot(ry, median_h, false) {
                    if let Some(rhit) = best_match(&rdesc, m.dark) {
                        if rhit.1 < hit.1 {
                            hit = rhit;
                        }
                    }
                }
            }

            if !softened
                && !m.dark
                && hit.0.family == Family::Back
                && hit.0.code == "16"
                && hit.1 <= slot_limit
                && hit.1 > STRICT_SKIP_LIMIT
                && hit.2 >= SOFT_MATCH_MARGIN
            {
                if let Some(retry) =
                    crop_slot(b.y, b.h, true).and_then(|desc| best_match(&desc, m.dark))
                {
                    if retry.0.code == hit.0.code
                        && retry.0.family == hit.0.family
                        && retry.1 <= STRICT_SKIP_LIMIT
                        && retry.2 >= SOFT_MATCH_MARGIN
                    {
                        hit = retry;
                    }
                }
            }
            let (glyph, dist, margin) = hit;
            if debug {
                eprintln!(
                    "    slot {:?} -> {:?} {} d={:.1} margin={:.1}",
                    b, glyph.family, glyph.code, dist, margin
                );
            }
            if dist > slot_limit || (softened && margin < SOFT_MATCH_MARGIN) {
                rejected = true;
                break;
            }
            if softened && glyph.family == Family::Front {
                let strong = (b.y..b.y + b.h)
                    .flat_map(|y| &m.rec[y * rect.w + b.x..y * rect.w + b.x + b.w])
                    .filter(|&&on| on)
                    .count();
                if strong < b.h / 4 {
                    rejected = true;
                    break;
                }
            }
            dist_sum += dist;
            matched_slots += 1;

            let slot = glyph::slot(glyph.family, glyph.code);
            let marker =
                m.dark && glyph.family == Family::Back && slot == Some(Slot::Skip) && dist < margin;
            if !visible_ink && (matches!(slot, Some(Slot::Icon(_))) || marker) {
                let minimum = b.h.max(4);
                let contrast = MIN_VISIBLE_CONTRAST * m.denom;
                let strong = (b.y..b.y + b.h)
                    .flat_map(|y| &g.row(rect.y + y)[rect.x + b.x..rect.x + b.x + b.w])
                    .filter(|&&v| {
                        let difference = if m.dark {
                            f32::from(v) - f32::from(m.bg)
                        } else {
                            f32::from(m.bg) - f32::from(v)
                        };
                        difference >= contrast
                    })
                    .take(minimum)
                    .count();
                if marker {
                    visible_marker |= strong == minimum;
                } else {
                    sparse_ink |= strong >= (b.h / 4).max(4);
                    visible_ink = strong == minimum;
                }
            }
            match slot {
                Some(Slot::Icon(icon_id)) => {
                    number += 1;
                    let (dirs, highlight) = decode_semantics(glyph.family, glyph.code);
                    lanes.push(Lane {
                        number,
                        icon_id,
                        family: if glyph.family == Family::Front {
                            "front"
                        } else {
                            "back"
                        },
                        code: glyph.code,
                        dirs,
                        highlight,
                        recommended: glyph.family == Family::Front,
                    });
                }
                Some(Slot::Skip) => {
                    if dist
                        > if softened {
                            SOFT_SKIP_LIMIT
                        } else {
                            STRICT_SKIP_LIMIT
                        }
                    {
                        rejected = true;
                        break;
                    }
                }
                Some(Slot::Degrade) | None => {
                    if dist < 260.0 {
                        return RoiMatch::Degraded;
                    }
                    rejected = true;
                    break;
                }
            }
        }

        visible_ink |= sparse_ink && lanes.iter().any(|lane| lane.dirs.is_empty());
        visible_ink |= visible_marker
            && lanes
                .iter()
                .all(|lane| !lane.recommended && lane.code == "13");
        if rejected
            || matched_slots == 0
            || lanes.is_empty()
            || !visible_ink
            || (shifted && lanes.len() < 2)
            || ((softened || shifted) && !lanes.iter().any(|lane| lane.recommended))
        {
            continue;
        }
        let mean_dist = dist_sum / matched_slots as f32;
        if mean_dist > mean_limit {
            continue;
        }
        if lane_block_continues(
            g,
            rect,
            &m,
            &cand,
            (median_y0, median_h),
            context,
            best_match,
            slot_limit,
        ) {
            if debug {
                eprintln!("    truncated: neighbor slot still has glyph ink");
            }
            continue;
        }
        let cost = mean_dist + cand.resid * 45.0 + center_off * 90.0;
        if best_bar.as_ref().is_none_or(|(_, best_c)| cost < *best_c) {
            best_bar = Some((
                Bar {
                    rect,
                    offset_x: (left as isize - right as isize) / 2,
                    slots: cand.slots,
                    lanes,
                },
                cost,
            ));
        }
    }

    match best_bar {
        Some((bar, cost)) => RoiMatch::Recognized(bar, cost),
        None => RoiMatch::Rejected,
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RecognitionFailure {
    NoStrip,
    Rejected,
    UnsupportedLane,
}

pub fn recognize_roi(g: &Gray, rect: Rect) -> Option<Bar> {
    recognize_roi_detailed(g, rect).ok()
}

fn recognize_roi_detailed(g: &Gray, rect: Rect) -> Result<Bar, RecognitionFailure> {
    recognize_strips(g, strip::frame_refs(g), &[rect])
}

pub fn recognize(g: &Gray) -> Option<Bar> {
    recognize_detailed(g).ok()
}

pub fn recognize_detailed(g: &Gray) -> Result<Bar, RecognitionFailure> {
    if let Ok(spec) = std::env::var("LANE_VISION_RECT") {
        let v: Vec<usize> = spec
            .split(',')
            .filter_map(|t| {
                t.trim()
                    .parse::<f32>()
                    .ok()
                    .map(|v| v.round().max(0.0) as usize)
            })
            .collect();
        if v.len() == 4 {
            return recognize_roi_detailed(
                g,
                Rect {
                    x: v[0],
                    y: v[1],
                    w: v[2],
                    h: v[3],
                },
            );
        }
    }
    recognize_strips(g, strip::frame_refs(g), &strip::find_strips(g))
}

pub fn recognize_near(g: &Gray, previous: Rect) -> Option<Result<Bar, RecognitionFailure>> {
    let near = strip::Neighbourhood::around(g, previous)?;
    let row = 2 * previous.y + previous.h;
    let strips: Vec<Rect> = near
        .strips(g)
        .into_iter()
        .filter(|rect| (2 * rect.y + rect.h).abs_diff(row) <= previous.h * 2 / 3)
        .collect();
    if strips.is_empty() || strips.iter().any(|&rect| near.reaches_cut_edge(rect)) {
        return None;
    }
    match recognize_strips(g, strip::frame_refs(g), &strips) {
        Ok(bar) => Some(Ok(bar)),
        Err(RecognitionFailure::UnsupportedLane) => Some(Err(RecognitionFailure::UnsupportedLane)),
        Err(_) => None,
    }
}

fn recognize_strips(g: &Gray, refs: (u8, u8), all: &[Rect]) -> Result<Bar, RecognitionFailure> {
    let debug = std::env::var_os("LANE_VISION_DEBUG").is_some();
    if all.is_empty() {
        return Err(RecognitionFailure::NoStrip);
    }
    let mut candidates = all.to_vec();
    for (compensate, softened) in [(false, false), (false, true), (true, false), (true, true)] {
        if compensate && g.width * 70 >= 58 * 1920 {
            break;
        }
        let mut winner: Option<(Bar, f32)> = None;
        for &rect in &candidates {
            if debug {
                eprintln!(
                    "candidate {:?} softened={softened} compensate={compensate}",
                    rect
                );
            }
            match evaluate_roi_scored(g, rect, refs, softened, compensate, all) {
                RoiMatch::Recognized(bar, cost) => {
                    let rank_cost = cost - (bar.lanes.len().min(6) as f32) * 8.0;
                    if winner
                        .as_ref()
                        .is_none_or(|(_, best_c)| rank_cost < *best_c)
                    {
                        winner = Some((bar, rank_cost));
                    }
                }
                RoiMatch::Rejected => {}
                RoiMatch::Degraded => return Err(RecognitionFailure::UnsupportedLane),
            }
        }
        if let Some((bar, _)) = winner {
            return Ok(bar);
        }
        if softened || compensate {
            continue;
        }
        candidates = all
            .iter()
            .copied()
            .filter(|r| {
                let edge_slack = r.h / 8;
                !all.iter().any(|wider| {
                    wider.w >= r.w + r.h / 2
                        && wider.x <= r.x + edge_slack
                        && wider.x + wider.w + edge_slack >= r.x + r.w
                        && wider.h.abs_diff(r.h) <= r.h / 5
                        && (2 * wider.y + wider.h).abs_diff(2 * r.y + r.h) <= r.h / 3
                })
            })
            .collect();
    }
    Err(RecognitionFailure::Rejected)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn front_and_back_11_decode_to_distinct_semantics() {
        let (f_dirs, f_hi) = decode_semantics(Family::Front, "11");
        assert_eq!(f_dirs, vec!["left"]);
        assert_eq!(f_hi, vec!["left"]);

        let (b_dirs, b_hi) = decode_semantics(Family::Back, "11");
        assert_eq!(b_dirs, vec!["right", "uturn"]);
        assert!(b_hi.is_empty());
    }

    #[test]
    fn compound_four_char_and_partial_highlight_codes_decode_cleanly() {
        assert_eq!(
            decode_semantics(Family::Front, "1010"),
            (
                vec!["straight", "left", "uturn"],
                vec!["straight", "left", "uturn"]
            )
        );
        assert_eq!(
            decode_semantics(Family::Front, "148"),
            (vec!["left", "uturn"], vec!["uturn"])
        );
        assert_eq!(
            decode_semantics(Family::Front, "40"),
            (vec!["straight", "right"], vec!["straight"])
        );
        assert_eq!(
            decode_semantics(Family::Front, "43"),
            (vec!["straight", "right"], vec!["right"])
        );
        assert_eq!(decode_semantics(Family::Back, "16"), (vec![], vec![]));
        assert_eq!(decode_semantics(Family::Front, "1919"), (vec![], vec![]));
    }

    #[test]
    fn all_eighty_one_glyphs_have_valid_slot_mapping() {
        for g in table::GLYPHS_NIGHT.iter() {
            assert!(
                glyph::slot(g.family, g.code).is_some(),
                "unmapped {:?}:{}",
                g.family,
                g.code
            );
        }
        for g in table::GLYPHS_DAY.iter() {
            assert!(
                glyph::slot(g.family, g.code).is_some(),
                "unmapped day {:?}:{}",
                g.family,
                g.code
            );
        }
    }

    fn stamp_fixture_glyph(
        img: &mut Gray,
        code: &str,
        fam: Family,
        cx: usize,
        y_top: usize,
        fg_white: u8,
    ) {
        let index = match (fam, code) {
            (Family::Back, "0") => 0,
            (Family::Back, "1") => 1,
            (Family::Back, "3") => 2,
            (Family::Front, "00") => 3,
            (Family::Front, "11") => 4,
            (Family::Front, "33") => 5,
            (Family::Front, "61") => 6,
            _ => panic!("missing fixture glyph"),
        };
        let glyphs: &[u8; 7 * (table::DESC_LEN + 1)] =
            include_bytes!("../../tests/fixtures/lane-test-glyphs.bin");
        let stride = table::DESC_LEN + 1;
        let glyph = &glyphs[index * stride..(index + 1) * stride];
        let aspect = glyph[0];
        let cells = &glyph[1..];
        let bh = 43usize;
        let bw = ((bh as f32 * aspect as f32 / 128.0).round() as usize).max(8);
        let x0 = cx - bw / 2;
        for dy in 0..bh {
            let gy = ((dy as f32 + 0.5) * table::GRID as f32 / bh as f32 - 0.5)
                .clamp(0.0, (table::GRID - 1) as f32);
            let y0i = gy.floor() as usize;
            let y1i = (y0i + 1).min(table::GRID - 1);
            let fy = gy - y0i as f32;
            for dx in 0..bw {
                let gx = ((dx as f32 + 0.5) * table::GRID as f32 / bw as f32 - 0.5)
                    .clamp(0.0, (table::GRID - 1) as f32);
                let x0i = gx.floor() as usize;
                let x1i = (x0i + 1).min(table::GRID - 1);
                let fx = gx - x0i as f32;
                let bilerp = |off: usize| -> f32 {
                    let p00 = cells[off + y0i * table::GRID + x0i] as f32 / 255.0;
                    let p10 = cells[off + y0i * table::GRID + x1i] as f32 / 255.0;
                    let p01 = cells[off + y1i * table::GRID + x0i] as f32 / 255.0;
                    let p11 = cells[off + y1i * table::GRID + x1i] as f32 / 255.0;
                    (p00 * (1.0 - fx) + p10 * fx) * (1.0 - fy) + (p01 * (1.0 - fx) + p11 * fx) * fy
                };
                let occ = bilerp(0);
                let rec = bilerp(table::GRID * table::GRID);
                if occ >= 0.42 {
                    let alpha = if rec >= 0.38 { 1.0 } else { 0.30 };
                    img.data[(y_top + dy) * img.width + (x0 + dx)] =
                        (alpha * fg_white as f32).round() as u8;
                }
            }
        }
    }

    #[test]
    fn unhighlighted_lanes_stay_unhighlighted_without_a_frame_color_reference() {
        let rect = Rect {
            x: 0,
            y: 0,
            w: 280,
            h: 69,
        };
        let mut frame = Gray {
            width: rect.w,
            height: rect.h,
            data: vec![0; rect.w * rect.h],
        };
        for (code, cx) in [("0", 97), ("1", 140), ("3", 183)] {
            stamp_fixture_glyph(&mut frame, code, Family::Back, cx, 15, 252);
        }
        let night = recognize_roi(&frame, rect).expect("night lane bar");
        for pixel in &mut frame.data {
            *pixel = 245 - *pixel;
        }
        let day = recognize_roi(&frame, rect).expect("day lane bar");
        for bar in [night, day] {
            let codes: Vec<_> = bar.lanes.iter().map(|lane| lane.code).collect();
            assert_eq!(codes, ["0", "1", "3"]);
            assert!(bar
                .lanes
                .iter()
                .all(|lane| !lane.recommended && lane.highlight.is_empty()));
        }
    }

    #[test]
    fn translucent_day_card_preserves_gray_lanes_and_partial_highlights() {
        let rect = Rect {
            x: 0,
            y: 0,
            w: 280,
            h: 69,
        };
        let mut frame = Gray {
            width: rect.w,
            height: rect.h,
            data: vec![0; rect.w * rect.h],
        };
        for (code, family, center) in [
            ("0", Family::Back, 97),
            ("11", Family::Front, 140),
            ("61", Family::Front, 183),
        ] {
            stamp_fixture_glyph(&mut frame, code, family, center, 15, 252);
        }
        for pixel in &mut frame.data {
            *pixel = match *pixel {
                0 => 207,
                252 => 0,
                _ => 169,
            };
        }
        let bar = recognize_roi(&frame, rect).expect("daytime dashboard lanes");
        let codes: Vec<_> = bar.lanes.iter().map(|lane| lane.code).collect();
        assert_eq!(codes, ["0", "11", "61"]);
        assert!(!bar.lanes[0].recommended);
        assert_eq!(bar.lanes[2].dirs, ["left", "right"]);
        assert_eq!(bar.lanes[2].highlight, ["left"]);
    }

    #[test]
    fn faded_recommendations_are_not_republished_as_gray_lanes() {
        let rect = Rect {
            x: 0,
            y: 20,
            w: 280,
            h: 69,
        };
        let mut frame = Gray {
            width: 280,
            height: 100,
            data: vec![0; 280 * 100],
        };
        frame.data[..280 * 10].fill(255);
        for center in [97, 140, 183] {
            stamp_fixture_glyph(&mut frame, "00", Family::Front, center, 35, 252);
        }
        let initial = recognize_roi(&frame, rect).expect("visible recommendations");
        assert_eq!(initial.lanes.len(), 3);
        assert!(initial.lanes.iter().all(|lane| lane.recommended));
        for pixel in &mut frame.data[280 * 20..] {
            *pixel /= 4;
        }
        assert!(recognize_roi(&frame, rect).is_none());
        frame.data[50 * 280 + 140] = 255;
        assert!(recognize_roi(&frame, rect).is_none());
        for pixel in frame.data[280 * 20..]
            .iter_mut()
            .filter(|p| **p != 0)
            .take(20)
        {
            *pixel = 78;
        }
        assert!(recognize_roi(&frame, rect).is_none());
    }

    #[test]
    fn shifted_group_needs_clear_space_beyond_the_outer_arrow() {
        let rect = Rect {
            x: 0,
            y: 0,
            w: 572,
            h: 70,
        };
        for left in [true, false] {
            let mut frame = Gray {
                width: rect.w,
                height: rect.h,
                data: vec![0; rect.w * rect.h],
            };
            let column = |x| if left { x } else { rect.w - 1 - x };
            for center in [50, 93, 136] {
                stamp_fixture_glyph(&mut frame, "11", Family::Front, column(center), 15, 252);
            }
            for pixel in &mut frame.data {
                *pixel = if *pixel == 0 { 207 } else { 0 };
            }
            for y in 33..rect.h {
                for x in 0..7 + (y - 33) / 2 {
                    frame.data[y * rect.w + column(x)] = 130;
                }
            }
            let bar = recognize_roi(&frame, rect).expect("complete shifted group");
            assert_eq!(bar.slots, 3);
            assert_eq!(bar.offset_x < 0, left);
            assert_eq!(bar.lanes.len(), 3);
            assert!(bar.lanes.iter().all(|lane| lane.code == "11"));

            for y in 26..33 {
                for x in 0..y - 18 {
                    frame.data[y * rect.w + column(x)] = 0;
                }
            }
            assert!(recognize_roi(&frame, rect).is_none());
        }
    }

    #[test]
    fn moving_bar_cannot_publish_its_first_visible_lane() {
        let rect = Rect {
            x: 0,
            y: 0,
            w: 280,
            h: 69,
        };
        let mut frame = Gray {
            width: 280,
            height: 69,
            data: vec![0; 280 * 69],
        };
        for center in [97, 140, 183] {
            stamp_fixture_glyph(&mut frame, "00", Family::Front, center, 15, 252);
        }
        assert_eq!(
            recognize_roi(&frame, rect)
                .expect("complete bar")
                .lanes
                .len(),
            3
        );
        let original = frame.data.clone();
        frame.data.fill(0);
        for y in 0..frame.height {
            frame.data[y * 280 + 160..(y + 1) * 280]
                .copy_from_slice(&original[y * 280..y * 280 + 120]);
        }
        assert!(recognize_roi(&frame, rect).is_none());
    }

    #[test]
    fn blurred_bar_keeps_lane_semantics_and_rejects_a_faded_retry() {
        let rect = Rect {
            x: 0,
            y: 0,
            w: 280,
            h: 69,
        };
        let mut frame = Gray {
            width: rect.w,
            height: rect.h,
            data: vec![0; rect.w * rect.h],
        };
        for (code, family, center) in [
            ("0", Family::Back, 97),
            ("11", Family::Front, 140),
            ("61", Family::Front, 183),
        ] {
            stamp_fixture_glyph(&mut frame, code, family, center, 15, 252);
        }

        for _ in 0..3 {
            let original = frame.data.clone();
            for y in 1..rect.h - 1 {
                for x in 1..rect.w - 1 {
                    let i = y * rect.w + x;
                    let filtered = 4 * u16::from(original[i])
                        + u16::from(original[i - 1])
                        + u16::from(original[i + 1])
                        + u16::from(original[i - rect.w])
                        + u16::from(original[i + rect.w]);
                    frame.data[i] = (filtered / 8) as u8;
                }
            }
        }

        let recovered = recognize_roi(&frame, rect).expect("blurred lane bar");
        let codes: Vec<_> = recovered.lanes.iter().map(|lane| lane.code).collect();
        assert_eq!(codes, ["0", "11", "61"]);
        assert_eq!(recovered.lanes[2].highlight, ["left"]);

        for pixel in &mut frame.data {
            *pixel /= 4;
        }
        let refs = strip::frame_refs(&frame);
        assert!(matches!(
            evaluate_roi_scored(&frame, rect, refs, true, false, &[]),
            RoiMatch::Rejected
        ));
    }

    #[test]
    fn roi_that_cuts_through_a_lane_is_rejected_instead_of_truncated() {
        let mut frame = Gray {
            width: 320,
            height: 69,
            data: vec![0; 320 * 69],
        };
        for (code, family, center) in [
            ("0", Family::Back, 97),
            ("00", Family::Front, 140),
            ("00", Family::Front, 183),
            ("3", Family::Back, 226),
        ] {
            stamp_fixture_glyph(&mut frame, code, family, center, 15, 252);
        }
        let full = recognize_roi(
            &frame,
            Rect {
                x: 0,
                y: 0,
                w: 320,
                h: 69,
            },
        )
        .expect("full bar");
        let codes: Vec<_> = full.lanes.iter().map(|lane| lane.code).collect();
        assert_eq!(codes, ["0", "00", "00", "3"]);

        for width in [222, 226, 230] {
            let cut = recognize_roi(
                &frame,
                Rect {
                    x: 0,
                    y: 0,
                    w: width,
                    h: 69,
                },
            );
            assert!(
                cut.is_none(),
                "width {width}: {:?}",
                cut.map(|bar| bar.lanes)
            );
        }
    }

    #[test]
    fn wide_frame_finds_lower_bar_from_bottom_edge_alone() {
        let mut frame = Gray {
            width: 1920,
            height: 880,
            data: vec![48; 1920 * 880],
        };
        for y in 0..669 {
            frame.data[y * 1920 + 147..y * 1920 + 639].fill(0);
        }
        assert!(recognize(&frame).is_none());
        for (code, cx) in [("11", 350), ("00", 393), ("33", 436)] {
            stamp_fixture_glyph(&mut frame, code, Family::Front, cx, 615, 252);
        }
        let bar = recognize(&frame).unwrap();
        assert_eq!(
            bar.lanes.iter().map(|l| l.code).collect::<Vec<_>>(),
            ["11", "00", "33"]
        );
        let nearby = recognize_near(&frame, bar.rect).unwrap().unwrap();
        assert_eq!(nearby.lanes, bar.lanes);
    }

    #[test]
    fn side_bands_do_not_displace_the_centered_grid() {
        let rect = Rect {
            x: 0,
            y: 0,
            w: 320,
            h: 69,
        };
        let mut frame = Gray {
            width: rect.w,
            height: rect.h,
            data: vec![0; rect.w * rect.h],
        };
        for row in frame.data.chunks_exact_mut(rect.w) {
            row[..34].fill(250);
            row[rect.w - 34..].fill(250);
        }
        assert!(recognize_roi(&frame, rect).is_none());
        for (code, cx) in [("11", 117), ("00", 160), ("33", 203)] {
            stamp_fixture_glyph(&mut frame, code, Family::Front, cx, 14, 252);
        }
        let bar = recognize_roi(&frame, rect).unwrap();
        assert_eq!(bar.slots, 3);
        assert_eq!(
            bar.lanes.iter().map(|l| l.code).collect::<Vec<_>>(),
            ["11", "00", "33"]
        );
    }

    #[test]
    fn full_frame_auto_detects_bottom_dock_and_dashboard_and_rejects_blank() {
        let mut frame = Gray {
            width: 1920,
            height: 968,
            data: vec![38u8; 1920 * 968],
        };
        for i in 0..16000 {
            frame.data[i] = 250;
        }
        for y in 180..250 {
            for x in 32..512 {
                frame.data[y * 1920 + x] = 0;
            }
        }
        let c0 = 272usize - 43;
        stamp_fixture_glyph(&mut frame, "0", Family::Back, c0, 194, 252);
        stamp_fixture_glyph(&mut frame, "00", Family::Front, c0 + 43, 194, 252);
        stamp_fixture_glyph(&mut frame, "33", Family::Front, c0 + 86, 194, 252);

        let strips = strip::find_strips(&frame);
        assert!(
            !strips.is_empty(),
            "find_strips should find bottom-dock card"
        );
        let bar = recognize(&frame).unwrap_or_else(|| {
            let r = Rect {
                x: 32,
                y: 180,
                w: 480,
                h: 70,
            };
            let m = strip::masks(&frame, r);
            let gc = strip::grid_candidates(&m.occ_u8, r.w, r.h);
            panic!(
                "strips={:?} dark={} bg={} gc={:?}",
                strips, m.dark, m.bg, gc
            )
        });
        assert_eq!(bar.lanes.len(), 3);
        assert_eq!(bar.lanes[0].code, "0");
        assert!(!bar.lanes[0].recommended);
        assert_eq!(bar.lanes[1].code, "00");
        assert!(bar.lanes[1].recommended);
        assert_eq!(bar.lanes[2].code, "33");
        assert_eq!(bar.lanes[2].dirs, vec!["right"]);

        let mut empty_card = Gray {
            width: 1920,
            height: 968,
            data: vec![38u8; 1920 * 968],
        };
        for y in 180..250 {
            for x in 148..638 {
                empty_card.data[y * 1920 + x] = 0;
            }
        }
        assert!(recognize(&empty_card).is_none());
    }
}
