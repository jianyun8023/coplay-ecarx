pub mod glyph;
pub mod gray;
pub mod matcher;
pub mod strip;
pub mod table;

use glyph::{Family, Slot};
use gray::Gray;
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

// 相邻槽位的墨迹量相对同排车道中位墨迹量的下限，以及墨迹需覆盖的车道行高比例。
const NEIGHBOR_INK_RATIO: f32 = 0.25;
const NEIGHBOR_WEAK_RATIO: f32 = 0.4;
const NEIGHBOR_MIN_VISIBLE: f32 = 0.1;
const NEIGHBOR_ROW_RATIO: f32 = 0.45;
const NEIGHBOR_HALF_WIDTH: f32 = 0.35;

fn inside_mask(r: Rect, x: usize, y: usize) -> bool {
    let (pad_x, pad_y) = strip::mask_pad(r.w, r.h);
    x >= r.x + pad_x && x + pad_x < r.x + r.w && y >= r.y + pad_y && y + pad_y < r.y + r.h
}

/// 按条带内掩码或候选卡片内部像素取 `[xa, xb) × [y0, y1)` 的软占用与软高亮；
/// 卡片外的地图像素记为 0。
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

/// 车道块左右紧邻的槽位仍有字形墨迹时，说明条带框或网格切分截断了车道条。
/// 紧邻槽位若是可跳过字形（未划线、摩托），继续向外检查下一槽。
/// 框外像素只在其他候选卡片内部取值，卡片外的地图不参与判断。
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

    // 窗口以网格槽中心为准，避开首末字形自身的边缘与压缩光晕。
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
            // 槽位被框边或卡片外区域遮住一部分时，按可见比例折算墨迹下限。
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
            // 未划线字形中间留空、墨迹偏少，弱墨迹槽位只用来确认是否可跳过。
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
    context: &[Rect],
) -> RoiMatch {
    const SOFT_SLOT_LIMIT: f32 = 390.0;
    const SOFT_MEAN_LIMIT: f32 = 330.0;
    const SOFT_MATCH_MARGIN: f32 = 29.0;
    const SOFT_SKIP_LIMIT: f32 = 285.0;

    if rect.w < 24 || rect.h < 20 || rect.x + rect.w > g.width || rect.y + rect.h > g.height {
        return RoiMatch::Rejected;
    }
    let m = strip::masks_with_refs(g, rect, refs.0, refs.1);
    if softened && !m.rec.iter().any(|&pixel| pixel) {
        return RoiMatch::Rejected;
    }
    let candidates = strip::grid_candidates(&m.occ_u8, rect.w, rect.h);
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
        let mut rejected = false;

        for b in &cand.boxes {
            let crop_slot = |cy: usize, ch: usize| -> Option<matcher::Descriptor> {
                let ch = ch.min(rect.h.saturating_sub(cy));
                if ch == 0 || b.w == 0 {
                    return None;
                }
                let mut so = vec![0u8; b.w * ch];
                let mut sr = vec![0u8; b.w * ch];
                for y in 0..ch {
                    for x in 0..b.w {
                        let idx = (cy + y) * rect.w + (b.x + x);
                        so[y * b.w + x] = m.occ_u8[idx];
                        sr[y * b.w + x] = m.rec_u8[idx];
                    }
                }
                matcher::descriptor_soft(&so, &sr, b.w, ch)
            };

            let Some(desc) = crop_slot(b.y, b.h) else {
                rejected = true;
                break;
            };
            let Some(mut hit) = best_match(&desc, m.dark) else {
                rejected = true;
                break;
            };

            // 若单槽上下粘连外部噪点（b.h 明显高于同排中位高），对齐同排 median_y0 重试
            if b.h > median_h + 5 {
                let ry = median_y0.max(b.y).min((b.y + b.h).saturating_sub(median_h));
                if let Some(rdesc) = crop_slot(ry, median_h) {
                    if let Some(rhit) = best_match(&rdesc, m.dark) {
                        if rhit.1 < hit.1 {
                            hit = rhit;
                        }
                    }
                }
            }

            let (glyph, dist, margin) = hit;
            if debug {
                eprintln!(
                    "    slot {:?} -> {:?} {} d={:.1}",
                    b, glyph.family, glyph.code, dist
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

            match glyph::slot(glyph.family, glyph.code) {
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
                    // 模糊类型道和可跳过的占位字形相近，省略前需要更强证据。
                    if softened && dist > SOFT_SKIP_LIMIT {
                        rejected = true;
                        break;
                    }
                }
                Some(Slot::Degrade) | None => {
                    // 命中专用道 1818 等显式降级字形时，直接整条降级返回 None，不换其它错误相位硬凑
                    if dist < 260.0 {
                        return RoiMatch::Degraded;
                    }
                    rejected = true;
                    break;
                }
            }
        }

        if rejected
            || matched_slots == 0
            || lanes.is_empty()
            || (softened && !lanes.iter().any(|lane| lane.recommended))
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
        // 字形块在卡片内越居中越可信，惩罚偏心杂斑
        let bx_lo = cand.boxes.first().map(|b| b.x).unwrap_or(0) as f32;
        let bx_hi = cand.boxes.last().map(|b| b.x + b.w).unwrap_or(rect.w) as f32;
        let center_off =
            (((bx_lo + bx_hi) * 0.5) - (rect.w as f32 * 0.5)).abs() / rect.w.max(1) as f32;
        let cost = mean_dist + cand.resid * 45.0 + center_off * 90.0;
        if best_bar.as_ref().is_none_or(|(_, best_c)| cost < *best_c) {
            best_bar = Some((
                Bar {
                    rect,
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

pub fn recognize_roi(g: &Gray, rect: Rect) -> Option<Bar> {
    let refs = strip::frame_refs(g);
    let strict = evaluate_roi_scored(g, rect, refs, false, &[]);
    let result = if matches!(strict, RoiMatch::Rejected) {
        evaluate_roi_scored(g, rect, refs, true, &[])
    } else {
        strict
    };
    match result {
        RoiMatch::Recognized(bar, _) => Some(bar),
        RoiMatch::Rejected | RoiMatch::Degraded => None,
    }
}

pub fn recognize(g: &Gray) -> Option<Bar> {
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
            return recognize_roi(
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
    let refs = strip::frame_refs(g);
    let debug = std::env::var_os("LANE_VISION_DEBUG").is_some();
    let all = strip::find_strips(g);
    let mut candidates = all.clone();
    // 全帧先走原有排名。任一候选明确降级时整帧不出结果，否则有结果即结束，余下候选才进行二次匹配。
    for softened in [false, true] {
        let mut winner: Option<(Bar, f32)> = None;
        let mut retry = Vec::new();
        let mut degraded = false;
        for rect in candidates {
            if debug {
                eprintln!("candidate {:?} softened={softened}", rect);
            }
            match evaluate_roi_scored(g, rect, refs, softened, &all) {
                RoiMatch::Recognized(bar, cost) => {
                    // 多槽位轻微加分，防止单槽误匹配压过真实多车道卡
                    let rank_cost = cost - (bar.lanes.len().min(6) as f32) * 8.0;
                    if winner
                        .as_ref()
                        .is_none_or(|(_, best_c)| rank_cost < *best_c)
                    {
                        winner = Some((bar, rank_cost));
                    }
                }
                RoiMatch::Rejected if !softened => retry.push(rect),
                RoiMatch::Rejected => {}
                RoiMatch::Degraded => degraded = true,
            }
        }
        // 降级优先：同排窄框没切到专用道字形时，也不能把其余车道当成整条发布。
        if degraded {
            return None;
        }
        if winner.is_some() {
            return winner.map(|(bar, _)| bar);
        }
        if softened {
            return None;
        }
        // 宽框覆盖同排时，小框容易只返回局部车道。
        candidates = retry
            .iter()
            .copied()
            .filter(|r| {
                // 水平边缘检测会让同排候选的左右端点有几像素偏差。
                let edge_slack = r.h / 8;
                !retry.iter().any(|wider| {
                    wider.w >= r.w + r.h / 2
                        && wider.x <= r.x + edge_slack
                        && wider.x + wider.w + edge_slack >= r.x + r.w
                        && wider.h.abs_diff(r.h) <= r.h / 5
                        && (2 * wider.y + wider.h).abs_diff(2 * r.y + r.h) <= r.h / 3
                })
            })
            .collect();
    }
    None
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

    fn stamp_glyph_from_table(
        img: &mut Gray,
        code: &str,
        fam: Family,
        cx: usize,
        y_top: usize,
        fg_white: u8,
    ) {
        let g = table::GLYPHS_NIGHT
            .iter()
            .find(|g| g.family == fam && g.code == code)
            .expect("glyph in table");
        let bh = 43usize;
        let bw = ((bh as f32 * g.aspect_q7 as f32 / 128.0).round() as usize).max(8);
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
                    let p00 = g.cells[off + y0i * table::GRID + x0i] as f32 / 255.0;
                    let p10 = g.cells[off + y0i * table::GRID + x1i] as f32 / 255.0;
                    let p01 = g.cells[off + y1i * table::GRID + x0i] as f32 / 255.0;
                    let p11 = g.cells[off + y1i * table::GRID + x1i] as f32 / 255.0;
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
            stamp_glyph_from_table(&mut frame, code, Family::Back, cx, 15, 252);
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
    fn blurred_bar_recovers_only_with_visible_recommendation() {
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
            stamp_glyph_from_table(&mut frame, code, family, center, 15, 252);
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

        let refs = strip::frame_refs(&frame);
        assert!(matches!(
            evaluate_roi_scored(&frame, rect, refs, false, &[]),
            RoiMatch::Rejected
        ));
        let recovered = recognize_roi(&frame, rect).expect("blurred lane bar");
        let codes: Vec<_> = recovered.lanes.iter().map(|lane| lane.code).collect();
        assert_eq!(codes, ["0", "11", "61"]);
        assert_eq!(recovered.lanes[2].highlight, ["left"]);

        for pixel in &mut frame.data {
            *pixel /= 4;
        }
        let refs = strip::frame_refs(&frame);
        assert!(matches!(
            evaluate_roi_scored(&frame, rect, refs, true, &[]),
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
            stamp_glyph_from_table(&mut frame, code, family, center, 15, 252);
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

        // 框右缘落在第 4 条车道中间，不能只报前 3 条。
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
    fn full_frame_auto_detects_bottom_dock_and_dashboard_and_rejects_blank() {
        // 1) 1920x968 SurfaceView 画布 + 底部 Dock（卡片左移到 x=32）
        let mut frame = Gray {
            width: 1920,
            height: 968,
            data: vec![38u8; 1920 * 968],
        };
        for i in 0..16000 {
            frame.data[i] = 250; // 模拟顶栏/地图亮元素提供全局白参考
        }
        for y in 180..250 {
            for x in 32..512 {
                frame.data[y * 1920 + x] = 0;
            }
        }
        let c0 = 272usize - 43;
        stamp_glyph_from_table(&mut frame, "0", Family::Back, c0, 194, 252);
        stamp_glyph_from_table(&mut frame, "00", Family::Front, c0 + 43, 194, 252);
        stamp_glyph_from_table(&mut frame, "33", Family::Front, c0 + 86, 194, 252);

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

        // 2) 空卡片负样本必须返回 None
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
