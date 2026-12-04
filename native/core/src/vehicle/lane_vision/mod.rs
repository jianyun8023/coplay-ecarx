pub mod glyph;

pub use ::lane_vision::gray::Gray;
use ::lane_vision::strip::Rect;

use crate::vehicle::{hud::Lane, lane_icon, route_guidance};
use glyph::{Family, Slot};

#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct RecognizedLane {
    guidance: route_guidance::Lane,
    icon_id: i32,
    has_edge_line: bool,
}

impl RecognizedLane {
    fn new(
        index: i32,
        code: &str,
        directions: &[&str],
        highlighted: &[&str],
        recommended: bool,
        icon_id: i32,
    ) -> Self {
        let shape = if recommended {
            ::lane_vision::split_code(code).map_or(code, |(shape, _)| shape)
        } else {
            code
        };
        let angle = |direction: &str| match direction {
            "left" => -90,
            "straight" => 0,
            "right" => 90,
            "uturn" if matches!(shape, "8" | "a" | "c" | "14") => 180,
            "uturn" => -180,
            _ => unreachable!("unknown lane direction: {direction}"),
        };
        let highlight = match highlighted {
            [direction] => Some(angle(direction)),
            _ => None,
        };
        let angles = directions
            .iter()
            .map(|direction| angle(direction))
            .filter(|&angle| Some(angle) != highlight)
            .collect();
        Self {
            guidance: route_guidance::Lane {
                index,
                status: if recommended { 2 } else { 0 },
                highlight,
                angles,
            },
            icon_id,
            has_edge_line: matches!(shape, "d" | "e"),
        }
    }

    pub(super) fn guidance(&self) -> &route_guidance::Lane {
        &self.guidance
    }

    pub(super) fn dim_lane(&self) -> Lane {
        let guidance = &self.guidance;
        let icon_id = if self.has_edge_line {
            self.icon_id
        } else {
            lane_icon::for_lane(guidance.status, &guidance.angles, guidance.highlight)
                .unwrap_or(self.icon_id)
        };
        Lane {
            number: guidance.index + 1,
            icon_id,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct LaneVisionConfig {
    pub enabled: bool,
    pub confirm_frames: u8,
    pub fresh_ns: i64,
}

impl Default for LaneVisionConfig {
    fn default() -> Self {
        Self {
            enabled: false,
            confirm_frames: 2,
            fresh_ns: 1_000_000_000,
        }
    }
}

pub struct LaneVisionPreview {
    pub width: usize,
    pub height: usize,
    pub pixels: Vec<u8>,
    pub lanes: Vec<PreviewLane>,
}

pub struct PreviewLane {
    pub icon_id: i32,
    pub directions: i32,
    pub highlighted: i32,
    pub recommended: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum VisionPhase {
    Waiting,
    Searching,
    Confirming,
    Confirmed,
    Holding,
    Expired,
    Stalled,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum VisionReason {
    None,
    FrameUnavailable,
    NoStrip,
    Rejected,
    UnsupportedLane,
    CandidateChanged,
}

pub struct LaneVisionStatus {
    pub phase: VisionPhase,
    pub reason: VisionReason,
    pub frame_age_ns: Option<i64>,
    pub matching_frames: u8,
    pub required_frames: u8,
    pub candidate_lanes: usize,
    pub confirmed_lanes: usize,
}

impl LaneVisionPreview {
    fn from_crop(frame: &Gray, rect: Rect, recognized: &[RecognizedLane]) -> Self {
        let sample_step = rect.w.div_ceil(320).max(rect.h.div_ceil(64)).max(1);
        let width = rect.w.div_ceil(sample_step);
        let height = rect.h.div_ceil(sample_step);
        let mut pixels = Vec::with_capacity(width * height);
        for y in (rect.y..rect.y + rect.h).step_by(sample_step) {
            pixels.extend(
                frame.row(y)[rect.x..rect.x + rect.w]
                    .iter()
                    .step_by(sample_step),
            );
        }
        let lanes = recognized
            .iter()
            .map(|lane| {
                let guidance = &lane.guidance;
                let directions = guidance
                    .angles
                    .iter()
                    .copied()
                    .chain(guidance.highlight)
                    .fold(0, |mask, angle| mask | direction_bit(angle));
                let recommended = guidance.status == 2;
                let highlighted = guidance
                    .highlight
                    .map_or(if recommended { directions } else { 0 }, direction_bit);
                PreviewLane {
                    icon_id: lane.icon_id,
                    directions,
                    highlighted,
                    recommended,
                }
            })
            .collect();
        Self {
            width,
            height,
            pixels,
            lanes,
        }
    }
}

fn direction_bit(angle: i32) -> i32 {
    match angle {
        -90 => 1,
        0 => 2,
        90 => 4,
        -180 | 180 => 8,
        _ => 0,
    }
}

pub struct LaneVision {
    enabled: bool,
    confirm_frames: u8,
    fresh_ns: i64,
    candidate: Vec<RecognizedLane>,
    accepted: Vec<RecognizedLane>,
    hits: u8,
    last_frame_ns: Option<i64>,
    accepted_at_ns: Option<i64>,
    holding: bool,
    reason: VisionReason,
    preview_enabled: bool,
    preview: Option<LaneVisionPreview>,
    frames: u64,
    published: u64,
}

impl LaneVision {
    pub fn new(config: LaneVisionConfig) -> Self {
        Self {
            enabled: config.enabled,
            confirm_frames: config.confirm_frames.max(1),
            fresh_ns: config.fresh_ns,
            candidate: Vec::new(),
            accepted: Vec::new(),
            hits: 0,
            last_frame_ns: None,
            accepted_at_ns: None,
            holding: false,
            reason: VisionReason::None,
            preview_enabled: false,
            preview: None,
            frames: 0,
            published: 0,
        }
    }

    pub fn enabled(&self) -> bool {
        self.enabled
    }

    pub fn set_enabled(&mut self, enabled: bool) {
        self.enabled = enabled;
        if !enabled {
            self.clear();
        }
    }

    pub fn set_preview_enabled(&mut self, enabled: bool) {
        self.preview_enabled = enabled;
        if !enabled {
            self.preview = None;
        }
    }

    pub fn preview_enabled(&self) -> bool {
        self.preview_enabled
    }

    pub fn preview(&self, now_ns: i64) -> Option<&LaneVisionPreview> {
        self.resolved(now_ns)?;
        self.preview.as_ref()
    }

    pub fn is_amap(source_app: &str) -> bool {
        source_app.contains("高德") || source_app.eq_ignore_ascii_case("amap")
    }

    pub fn frame_deadline_ns(&self, captured_at_ns: i64) -> i64 {
        captured_at_ns.wrapping_add(self.fresh_ns)
    }

    pub fn feed(&mut self, at_ns: i64, source_app: &str, glyphs: &[(Family, &str)]) -> bool {
        if !self.start_frame(at_ns, source_app) {
            return false;
        }
        let mut lanes = Vec::with_capacity(glyphs.len());
        for (family, code) in glyphs {
            match glyph::slot(*family, code) {
                Some(Slot::Icon(icon_id)) => {
                    let (directions, highlighted) = ::lane_vision::decode_semantics(*family, code);
                    lanes.push(RecognizedLane::new(
                        lanes.len() as i32,
                        code,
                        &directions,
                        &highlighted,
                        *family == Family::Front,
                        icon_id,
                    ));
                }
                Some(Slot::Skip) => {}
                Some(Slot::Degrade) | None => {
                    return self.confirm(at_ns, Vec::new(), VisionReason::UnsupportedLane);
                }
            }
        }
        let confirmed = self.confirm(at_ns, lanes, VisionReason::NoStrip);
        if confirmed {
            self.preview = None;
        }
        confirmed
    }

    pub fn feed_image(&mut self, at_ns: i64, source_app: &str, image: Option<&Gray>) -> bool {
        if !self.start_frame(at_ns, source_app) {
            return false;
        }
        let result = image
            .ok_or(VisionReason::FrameUnavailable)
            .and_then(|image| {
                ::lane_vision::recognize_detailed(image).map_err(|failure| match failure {
                    ::lane_vision::RecognitionFailure::NoStrip => VisionReason::NoStrip,
                    ::lane_vision::RecognitionFailure::Rejected => VisionReason::Rejected,
                    ::lane_vision::RecognitionFailure::UnsupportedLane => {
                        VisionReason::UnsupportedLane
                    }
                })
            });
        let reason = result.as_ref().err().copied().unwrap_or(VisionReason::None);
        let bar = result.ok();
        let lanes = bar
            .as_ref()
            .map(|bar| {
                bar.lanes
                    .iter()
                    .map(|lane| {
                        RecognizedLane::new(
                            lane.number - 1,
                            lane.code,
                            &lane.dirs,
                            &lane.highlight,
                            lane.recommended,
                            lane.icon_id,
                        )
                    })
                    .collect()
            })
            .unwrap_or_default();
        let confirmed = self.confirm(at_ns, lanes, reason);
        if self.preview_enabled && confirmed {
            self.preview = image
                .zip(bar.as_ref())
                .map(|(image, bar)| LaneVisionPreview::from_crop(image, bar.rect, &self.accepted));
        }
        confirmed
    }

    fn start_frame(&mut self, at_ns: i64, source_app: &str) -> bool {
        if !self.enabled {
            return false;
        }
        if !Self::is_amap(source_app) {
            self.clear();
            return false;
        }
        if self
            .last_frame_ns
            .is_some_and(|last| at_ns.wrapping_sub(last) <= 0)
        {
            return false;
        }
        self.frames = self.frames.wrapping_add(1);
        true
    }

    fn confirm(&mut self, at_ns: i64, lanes: Vec<RecognizedLane>, reason: VisionReason) -> bool {
        if self
            .last_frame_ns
            .is_some_and(|last| self.frame_deadline_ns(last).wrapping_sub(at_ns) <= 0)
        {
            self.clear();
        }
        if self
            .accepted_deadline_ns()
            .is_some_and(|deadline| deadline.wrapping_sub(at_ns) <= 0)
        {
            if self.candidate == self.accepted {
                self.candidate.clear();
                self.hits = 0;
            }
            self.accepted.clear();
            self.accepted_at_ns = None;
            self.preview = None;
        }
        self.last_frame_ns = Some(at_ns);
        self.holding = !self.accepted.is_empty() && lanes != self.accepted;
        self.reason = if lanes.is_empty() {
            reason
        } else if self.holding {
            VisionReason::CandidateChanged
        } else {
            VisionReason::None
        };
        if lanes.is_empty() {
            self.candidate.clear();
            self.hits = 0;
            return false;
        }
        if lanes == self.candidate {
            self.hits = self.hits.saturating_add(1);
        } else {
            self.candidate = lanes;
            self.hits = 1;
        }
        if self.candidate == self.accepted {
            self.hits = self.confirm_frames;
        }
        if self.hits >= self.confirm_frames {
            self.hits = self.confirm_frames;
            self.accepted.clone_from(&self.candidate);
            self.accepted_at_ns = Some(at_ns);
            self.holding = false;
            self.reason = VisionReason::None;
            self.published = self.published.wrapping_add(1);
            true
        } else {
            false
        }
    }

    pub(super) fn resolved(&self, now_ns: i64) -> Option<&[RecognizedLane]> {
        (self.accepted_deadline_ns()?.wrapping_sub(now_ns) > 0).then_some(self.accepted.as_slice())
    }

    fn accepted_deadline_ns(&self) -> Option<i64> {
        self.accepted_at_ns.map(|at| {
            at.wrapping_add(if self.holding {
                self.fresh_ns.min(500_000_000)
            } else {
                self.fresh_ns
            })
        })
    }

    pub fn next_deadline_ns(&self, now_ns: i64) -> Option<i64> {
        [
            self.accepted_deadline_ns(),
            self.last_frame_ns.map(|at| self.frame_deadline_ns(at)),
        ]
        .into_iter()
        .flatten()
        .filter(|deadline| deadline.wrapping_sub(now_ns) > 0)
        .min_by_key(|deadline| deadline.wrapping_sub(now_ns))
    }

    pub fn status(&self, now_ns: i64) -> LaneVisionStatus {
        let frame_age_ns = self.last_frame_ns.map(|at| now_ns.wrapping_sub(at).max(0));
        let phase = if self.resolved(now_ns).is_some() {
            if self.holding {
                VisionPhase::Holding
            } else {
                VisionPhase::Confirmed
            }
        } else if frame_age_ns.is_none() {
            VisionPhase::Waiting
        } else if frame_age_ns.is_some_and(|age| age >= self.fresh_ns) {
            VisionPhase::Stalled
        } else if self.hits > 0 {
            VisionPhase::Confirming
        } else if self.accepted_at_ns.is_some() {
            VisionPhase::Expired
        } else {
            VisionPhase::Searching
        };
        LaneVisionStatus {
            phase,
            reason: self.reason,
            frame_age_ns,
            matching_frames: self.hits,
            required_frames: self.confirm_frames,
            candidate_lanes: self.candidate.len(),
            confirmed_lanes: self.resolved(now_ns).map_or(0, <[RecognizedLane]>::len),
        }
    }

    pub fn clear(&mut self) {
        self.candidate.clear();
        self.accepted.clear();
        self.hits = 0;
        self.last_frame_ns = None;
        self.accepted_at_ns = None;
        self.holding = false;
        self.reason = VisionReason::None;
        self.preview = None;
    }

    pub fn frames(&self) -> u64 {
        self.frames
    }

    pub fn published(&self) -> u64 {
        self.published
    }
}

#[cfg(test)]
mod tests {
    use super::glyph::Family::{Back, Front};
    use super::*;

    const FRESH: i64 = 1_000_000_000;

    fn bar() -> Vec<(Family, &'static str)> {
        vec![
            (Back, "16"),
            (Front, "00"),
            (Front, "00"),
            (Front, "00"),
            (Back, "3"),
        ]
    }

    fn vision() -> LaneVision {
        LaneVision::new(LaneVisionConfig {
            enabled: true,
            confirm_frames: 2,
            fresh_ns: FRESH,
        })
    }

    #[test]
    fn unmarked_slot_is_skipped_and_remaining_lanes_are_renumbered() {
        let mut v = vision();
        assert!(!v.feed(0, "高德地图", &bar()));
        assert!(v.feed(100, "高德地图", &bar()));
        let lanes = v.resolved(200).unwrap();
        assert_eq!(lanes.len(), 4);
        assert_eq!(
            lanes[0].dim_lane(),
            Lane {
                number: 1,
                icon_id: 15
            }
        );
        assert_eq!(
            lanes[3].dim_lane(),
            Lane {
                number: 4,
                icon_id: 3
            }
        );
    }

    #[test]
    fn vision_uses_the_same_lane_fields_as_a_5204_update() {
        use crate::vehicle::route_guidance::{lane_update, LaneUpdate};

        let body: Vec<_> = "00 06 00 00 00 2a 00 06 00 01 00 00
            00 15 00 02 00 06 00 00 00 00 00 05 00 01 00 00 06 00 02 ff a6
            00 15 00 02 00 06 00 00 00 01 00 05 00 01 00 00 06 00 02 00 00
            00 1b 00 02 00 06 00 00 00 02 00 05 00 01 02 00 06 00 02 00 00 00 06 00 03 00 5a"
            .split_whitespace()
            .map(|byte| u8::from_str_radix(byte, 16).unwrap())
            .collect();
        let Some(LaneUpdate::Lanes { lanes: phone, .. }) = lane_update(&body) else {
            panic!("expected native lane guidance");
        };
        let mut v = vision();
        let glyphs = [(Back, "1"), (Back, "0"), (Front, "43")];
        assert!(!v.feed(0, "AMap", &glyphs));
        assert!(v.feed(1, "AMap", &glyphs));
        let recognized = v.resolved(1).unwrap();
        assert!(recognized.iter().map(|lane| &lane.guidance).eq(&phone));
        assert_eq!(
            recognized[2].dim_lane(),
            Lane {
                number: 3,
                icon_id: 33
            }
        );
    }

    #[test]
    fn standard_lane_fields_preserve_every_recognized_dim_icon() {
        let mut v = vision();
        for glyph in &::lane_vision::table::GLYPHS_NIGHT {
            let Some(Slot::Icon(icon_id)) = glyph::slot(glyph.family, glyph.code) else {
                continue;
            };
            v.clear();
            let glyphs = [(glyph.family, glyph.code)];
            assert!(!v.feed(0, "AMap", &glyphs));
            assert!(v.feed(1, "AMap", &glyphs));
            let lane = &v.resolved(1).unwrap()[0];
            assert_eq!(lane.dim_lane().icon_id, icon_id, "{}", glyph.code);
        }

        v.clear();
        let glyphs = [(Front, "44"), (Front, "148"), (Front, "1919")];
        assert!(!v.feed(0, "AMap", &glyphs));
        assert!(v.feed(1, "AMap", &glyphs));
        let lanes = v.resolved(1).unwrap();
        assert_eq!(lanes[0].guidance.status, 2);
        assert_eq!(lanes[0].guidance.angles, [0, 90]);
        assert_eq!(lanes[0].guidance.highlight, None);
        assert_eq!(lanes[1].guidance.angles, [-90]);
        assert_eq!(lanes[1].guidance.highlight, Some(180));
        assert!(lanes[2].guidance.angles.is_empty());
        assert_eq!(lanes[2].guidance.highlight, None);
    }

    #[test]
    fn dedicated_glyph_degrades_the_whole_bar_instead_of_guessing() {
        let mut v = vision();
        let with_dedicated = vec![(Front, "1818"), (Front, "00")];
        assert!(!v.feed(0, "高德地图", &with_dedicated));
        assert!(!v.feed(100, "高德地图", &with_dedicated));
        assert!(v.resolved(200).is_none());
    }

    #[test]
    fn preview_crops_the_detected_bar_and_clears_when_disabled_or_stale() {
        let frame = Gray {
            width: 5,
            height: 4,
            data: (0..20).collect(),
        };
        let rect = Rect {
            x: 1,
            y: 1,
            w: 3,
            h: 2,
        };
        let mut v = vision();
        v.set_preview_enabled(true);
        let glyphs = [(Front, "43")];
        assert!(!v.feed(0, "AMap", &glyphs));
        assert!(v.preview(0).is_none());
        assert!(v.feed(1, "AMap", &glyphs));
        v.preview = Some(LaneVisionPreview::from_crop(&frame, rect, &v.candidate));
        let preview = v.preview(1).unwrap();
        assert_eq!((preview.width, preview.height), (3, 2));
        assert_eq!(preview.pixels, [6, 7, 8, 11, 12, 13]);
        assert_eq!(preview.lanes[0].directions, 2 | 4);
        assert_eq!(preview.lanes[0].highlighted, 4);
        assert!(v.preview(FRESH + 1).is_none());
        v.set_preview_enabled(false);
        assert!(v.preview(1).is_none());
        assert!(v.resolved(1).is_some());
    }

    #[test]
    fn experimental_switch_defaults_off() {
        let mut v = LaneVision::new(LaneVisionConfig::default());
        assert!(!v.enabled());
        assert!(!v.feed(0, "高德地图", &bar()));
        assert!(v.resolved(0).is_none());
        v.set_enabled(true);
        assert!(!v.feed(10, "高德地图", &bar()));
        assert!(v.feed(20, "高德地图", &bar()));
        assert!(v.resolved(30).is_some());
        v.set_enabled(false);
        assert!(v.resolved(40).is_none());
    }

    #[test]
    fn non_amap_navigation_is_ignored() {
        let mut v = vision();
        for step in 0..5 {
            assert!(!v.feed(step, "Apple Maps", &bar()));
        }
        assert!(v.resolved(100).is_none());
        assert_eq!(v.published(), 0);
    }

    #[test]
    fn a_gap_requires_two_fresh_frames_again() {
        let mut v = vision();
        assert!(!v.feed(0, "AMap", &bar()));
        assert!(v.feed(1, "AMap", &bar()));
        assert!(!v.feed(FRESH + 1, "AMap", &bar()));
        assert!(v.resolved(FRESH + 1).is_none());
        assert!(v.feed(FRESH + 2, "AMap", &bar()));
    }

    #[test]
    fn confirmation_window_requires_matching_frames() {
        let mut v = vision();
        assert!(!v.feed(0, "高德地图", &bar()));
        assert!(v.resolved(10).is_none());
        let other = vec![(Front, "00")];
        assert!(!v.feed(100, "高德地图", &other));
        assert!(v.resolved(150).is_none());
        assert!(v.feed(200, "高德地图", &other));
        assert_eq!(v.resolved(300).unwrap().len(), 1);
    }

    #[test]
    fn missing_unknown_and_changed_strip_hold_only_until_the_last_supported_frame_plus_500ms() {
        for changed in [vec![], vec![(Front, "1818")], vec![(Front, "00")]] {
            let mut v = vision();
            assert!(!v.feed(10, "高德地图", &bar()));
            assert!(v.feed(20, "高德地图", &bar()));
            assert!(v.resolved(21).is_some());
            assert!(!v.feed(22, "高德地图", &changed));
            assert_eq!(v.resolved(23).unwrap().len(), 4);
            assert_eq!(v.status(23).phase, VisionPhase::Holding);
            assert_eq!(v.status(23).confirmed_lanes, 4);
            assert_eq!(v.next_deadline_ns(23), Some(500_000_020));
            assert!(!v.feed(400_000_020, "高德地图", &[]));
            assert!(v.resolved(500_000_019).is_some());
            assert!(v.resolved(500_000_020).is_none());
            assert_eq!(v.status(500_000_020).confirmed_lanes, 0);
            assert!(!v.feed(500_000_021, "高德地图", &bar()));
            assert!(v.feed(500_000_022, "高德地图", &bar()));
        }

        let mut v = vision();
        v.feed(10, "高德地图", &bar());
        v.feed(20, "高德地图", &bar());
        assert!(!v.feed(21, "Apple Maps", &bar()));
        assert!(v.resolved(22).is_none());
    }

    #[test]
    fn a_single_miss_or_different_frame_does_not_interrupt_the_confirmed_bar() {
        for changed in [vec![], vec![(Front, "00")]] {
            let mut v = vision();
            v.feed(0, "AMap", &bar());
            v.feed(200_000_000, "AMap", &bar());
            assert!(!v.feed(400_000_000, "AMap", &changed));
            assert!(v.feed(600_000_000, "AMap", &bar()));
            assert_eq!(v.status(600_000_001).phase, VisionPhase::Confirmed);
            assert_eq!(v.resolved(600_000_001).unwrap().len(), 4);
            assert_eq!(v.next_deadline_ns(600_000_001), Some(1_600_000_000));
        }
    }

    #[test]
    fn two_new_matching_frames_replace_without_a_clear_and_misses_break_confirmation() {
        let mut v = vision();
        v.feed(0, "AMap", &bar());
        v.feed(100, "AMap", &bar());
        let other = [(Front, "00")];
        assert!(!v.feed(200, "AMap", &other));
        assert_eq!(v.resolved(201).unwrap().len(), 4);
        assert!(!v.feed(300, "AMap", &[]));
        assert!(!v.feed(400, "AMap", &other));
        assert!(v.feed(500, "AMap", &other));
        assert_eq!(v.resolved(501).unwrap().len(), 1);
    }

    #[test]
    fn duplicate_and_out_of_order_frames_do_not_confirm_or_extend_a_deadline() {
        let mut v = vision();
        assert!(!v.feed(100, "AMap", &bar()));
        assert!(!v.feed(100, "AMap", &bar()));
        assert!(!v.feed(99, "AMap", &bar()));
        assert_eq!(v.status(101).matching_frames, 1);
        assert!(v.feed(200, "AMap", &bar()));
        assert!(!v.feed(200, "AMap", &[]));
        assert_eq!(v.next_deadline_ns(201), Some(200 + FRESH));
        assert!(!v.feed(300, "AMap", &[]));
        assert!(!v.feed(200, "AMap", &bar()));
        assert_eq!(v.next_deadline_ns(301), Some(500_000_200));
    }

    #[test]
    fn diagnostics_distinguish_missing_image_missing_strip_and_pending_confirmation() {
        let mut v = vision();
        assert_eq!(v.status(0).phase, VisionPhase::Waiting);
        v.feed_image(1, "AMap", None);
        assert_eq!(v.status(2).reason, VisionReason::FrameUnavailable);
        let blank = Gray {
            width: 128,
            height: 64,
            data: vec![0; 128 * 64],
        };
        v.feed_image(3, "AMap", Some(&blank));
        assert_eq!(v.status(4).reason, VisionReason::NoStrip);
        assert_eq!(v.status(4).phase, VisionPhase::Searching);
        v.feed(5, "AMap", &bar());
        assert_eq!(v.status(6).phase, VisionPhase::Confirming);
        assert_eq!(v.status(FRESH + 5).phase, VisionPhase::Stalled);
        assert_eq!(v.next_deadline_ns(FRESH + 5), None);
    }

    #[test]
    fn stale_result_expires_and_clear_drops_it() {
        let mut v = vision();
        assert!(!v.feed(0, "高德地图", &bar()));
        assert!(v.feed(100, "高德地图", &bar()));
        assert!(v.resolved(FRESH - 1).is_some());
        assert!(v.resolved(FRESH + 100).is_none());
        assert!(!v.feed(2 * FRESH, "高德地图", &bar()));
        assert!(v.feed(2 * FRESH + 1, "高德地图", &bar()));
        assert!(v.feed(2 * FRESH + 10, "高德地图", &bar()));
        v.clear();
        assert!(v.resolved(2 * FRESH + 20).is_none());
    }
}
