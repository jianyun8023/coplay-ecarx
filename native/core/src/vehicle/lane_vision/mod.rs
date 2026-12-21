pub mod analysis;
pub mod glyph;

pub use ::nav_vision::junction::material::JunctionCue;
pub use analysis::{Analysis, LaneAnalyzer};

use ::nav_vision::junction::{self, Bounds};
use ::nav_vision::lane::strip::Rect;

use crate::vehicle::frame::{Gray, Rgba};
use crate::vehicle::{hud::Lane, lane_icon, route_guidance};
use glyph::{Family, Slot};

#[derive(Debug, PartialEq, Eq)]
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
            ::nav_vision::lane::split_code(code).map_or(code, |(shape, _)| shape)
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
    Occluded,
}

type Recognition = Result<::nav_vision::lane::Bar, VisionReason>;

pub struct LaneFrame {
    pub image: Gray,
    pub junction_window: Option<Bounds>,
    full_screen_junction: bool,
    junction_cue: JunctionCue,
    recognition: Option<Recognition>,
}

impl LaneFrame {
    pub fn new(image: Gray, source: &Rgba<'_>, collect_materials: bool) -> Self {
        let (junction, junction_window) = junction::find_with_dashboard_window(source);
        Self {
            image,
            junction_window,
            full_screen_junction: junction.is_some() && junction_window.is_none(),
            junction_cue: if collect_materials {
                junction::material::probe(source, junction.map(|j| j.kind))
            } else {
                JunctionCue::None
            },
            recognition: None,
        }
    }

    pub fn analyze(&mut self, analyzer: Option<&mut LaneAnalyzer>, at_ns: i64) -> Option<Analysis> {
        if self.recognition.is_some() {
            return None;
        }
        let (recognition, analysis) = self.recognize(analyzer, at_ns);
        self.recognition = Some(recognition);
        Some(analysis)
    }

    fn recognize(
        &self,
        analyzer: Option<&mut LaneAnalyzer>,
        at_ns: i64,
    ) -> (Recognition, Analysis) {
        if self.junction_window.is_some() {
            return (Err(VisionReason::NoStrip), Analysis::Skipped);
        }
        let (outcome, analysis) = match analyzer {
            Some(analyzer) => analyzer.analyze(at_ns, &self.image),
            None => (
                ::nav_vision::lane::recognize_detailed(&self.image),
                Analysis::Full,
            ),
        };
        (outcome.map_err(reason), analysis)
    }

    fn recognition(&self) -> Recognition {
        self.recognition
            .clone()
            .unwrap_or_else(|| self.recognize(None, 0).0)
    }
}

impl From<Gray> for LaneFrame {
    fn from(image: Gray) -> Self {
        Self {
            image,
            junction_window: None,
            full_screen_junction: false,
            junction_cue: JunctionCue::None,
            recognition: None,
        }
    }
}

fn reason(failure: ::nav_vision::lane::RecognitionFailure) -> VisionReason {
    match failure {
        ::nav_vision::lane::RecognitionFailure::NoStrip => VisionReason::NoStrip,
        ::nav_vision::lane::RecognitionFailure::Rejected => VisionReason::Rejected,
        ::nav_vision::lane::RecognitionFailure::UnsupportedLane => VisionReason::UnsupportedLane,
    }
}

pub struct LaneVisionStatus {
    pub junction_cue: JunctionCue,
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

fn covers(window: Bounds, strip: Rect) -> bool {
    let width = (window.x + window.width)
        .min(strip.x + strip.w)
        .saturating_sub(window.x.max(strip.x));
    let height = (window.y + window.height)
        .min(strip.y + strip.h)
        .saturating_sub(window.y.max(strip.y));
    width * height * 5 >= strip.w * strip.h * 4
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

const MISSED_MATCH_GRACE_NS: i64 = 500_000_000;
const JUNCTION_PROCESSING_GRACE_NS: i64 = 500_000_000;

struct ConfirmedLanes {
    lanes: Vec<RecognizedLane>,
    strip: Option<Rect>,
    matched_at_ns: i64,
    full_screen_junction: bool,
    occluded_at_ns: Option<i64>,
}

pub struct LaneVision {
    enabled: bool,
    confirm_frames: u8,
    fresh_ns: i64,
    candidate: Vec<RecognizedLane>,
    candidate_grid: Option<(usize, isize)>,
    hits: u8,
    last_frame_ns: Option<i64>,
    confirmed: Option<ConfirmedLanes>,
    reason: VisionReason,
    junction_cue: JunctionCue,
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
            candidate_grid: None,
            hits: 0,
            last_frame_ns: None,
            confirmed: None,
            reason: VisionReason::None,
            junction_cue: JunctionCue::None,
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
                    let (directions, highlighted) =
                        ::nav_vision::lane::decode_semantics(*family, code);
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
                Some(Slot::Degrade) | None => return self.miss(VisionReason::UnsupportedLane),
            }
        }
        if lanes.is_empty() {
            return self.miss(VisionReason::NoStrip);
        }
        self.confirm(at_ns, lanes, None)
    }

    pub fn feed_image(&mut self, at_ns: i64, source_app: &str, frame: Option<&LaneFrame>) -> bool {
        use VisionReason::{FrameUnavailable, NoStrip, Occluded, Rejected};
        if !self.start_frame(at_ns, source_app) {
            return false;
        }
        let Some(frame) = frame else {
            return self.miss(FrameUnavailable);
        };
        self.junction_cue = frame.junction_cue;
        let width = frame.image.width;
        let window = frame.junction_window;
        let reason = match frame.recognition() {
            Err(reason @ (Rejected | NoStrip)) => reason,
            Err(reason) => return self.miss(reason),
            Ok(bar) => {
                let lanes = bar
                    .lanes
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
                    .collect();
                return self.confirm(at_ns, lanes, Some((frame, &bar)));
            }
        };
        if let (Some(w), Some(c)) = (window, &mut self.confirmed) {
            if c.strip
                .is_some_and(|r| covers(w, r) || (r.x + r.w <= width / 2 && w.x >= width * 3 / 5))
            {
                c.occluded_at_ns = Some(at_ns);
                return self.miss(Occluded);
            }
        }
        self.miss(reason)
    }

    fn miss(&mut self, reason: VisionReason) -> bool {
        if reason == VisionReason::UnsupportedLane {
            self.confirmed = None;
            self.preview = None;
        }
        self.candidate.clear();
        self.candidate_grid = None;
        self.hits = 0;
        self.reason = reason;
        false
    }

    fn start_frame(&mut self, at_ns: i64, source_app: &str) -> bool {
        if !self.enabled {
            return false;
        }
        if !Self::is_amap(source_app) {
            self.clear();
            return false;
        }
        if let Some(last) = self.last_frame_ns {
            if at_ns.wrapping_sub(last) <= 0 {
                return false;
            }
            if self.resolved(at_ns).is_none() {
                self.confirmed = None;
                self.preview = None;
                if self.frame_deadline_ns(last).wrapping_sub(at_ns) <= 0 {
                    self.clear();
                }
            }
        }
        self.last_frame_ns = Some(at_ns);
        self.junction_cue = JunctionCue::None;
        self.frames = self.frames.wrapping_add(1);
        true
    }

    fn confirm(
        &mut self,
        at_ns: i64,
        lanes: Vec<RecognizedLane>,
        crop: Option<(&LaneFrame, &::nav_vision::lane::Bar)>,
    ) -> bool {
        if self.confirmed.as_ref().is_none_or(|c| c.lanes != lanes) {
            let stable = match (self.candidate_grid, crop) {
                (Some((slots, offset_x)), Some((_, bar))) => {
                    let tolerance = bar.rect.h / 3;
                    slots == bar.slots
                        && (bar.offset_x.unsigned_abs() <= tolerance
                            || offset_x.abs_diff(bar.offset_x) <= tolerance)
                }
                (None, None) => true,
                _ => false,
            };
            let same = stable && lanes == self.candidate;
            self.reason = if self.confirmed.is_some() || (!same && !self.candidate.is_empty()) {
                VisionReason::CandidateChanged
            } else {
                VisionReason::None
            };
            self.hits = if same { self.hits.saturating_add(1) } else { 1 };
            if self.hits < self.confirm_frames {
                self.candidate_grid = crop.map(|(_, bar)| (bar.slots, bar.offset_x));
                self.candidate = lanes;
                return false;
            }
        }
        self.candidate.clear();
        self.candidate_grid = None;
        let crop = crop.map(|(frame, bar)| (frame, bar.rect));
        self.preview = crop
            .filter(|_| self.preview_enabled)
            .map(|(frame, rect)| LaneVisionPreview::from_crop(&frame.image, rect, &lanes));
        self.confirmed = Some(ConfirmedLanes {
            lanes,
            strip: crop.map(|(_, rect)| rect),
            matched_at_ns: at_ns,
            full_screen_junction: crop.is_some_and(|(frame, r)| {
                frame.full_screen_junction && r.x + r.w <= frame.image.width / 2
            }),
            occluded_at_ns: None,
        });
        self.hits = 0;
        self.reason = VisionReason::None;
        self.published = self.published.wrapping_add(1);
        true
    }

    fn confirmed_deadline_ns(&self) -> Option<i64> {
        use VisionReason::{NoStrip, Occluded, Rejected};
        let c = self.confirmed.as_ref()?;
        let matched = c.matched_at_ns;
        let grace = self.fresh_ns.min(MISSED_MATCH_GRACE_NS);
        let junction = |at| {
            self.frame_deadline_ns(at)
                .wrapping_add(self.fresh_ns.min(JUNCTION_PROCESSING_GRACE_NS))
        };
        let full = c.full_screen_junction && c.occluded_at_ns.is_none();
        Some(match self.reason {
            Occluded => junction(c.occluded_at_ns?),
            VisionReason::None | NoStrip | Rejected if full => junction(matched),
            VisionReason::None => self.frame_deadline_ns(matched),
            NoStrip | Rejected => c.occluded_at_ns.unwrap_or(matched).wrapping_add(grace),
            _ => matched.wrapping_add(grace),
        })
    }

    pub(super) fn resolved(&self, now_ns: i64) -> Option<&[RecognizedLane]> {
        self.confirmed
            .as_ref()
            .zip(self.confirmed_deadline_ns())
            .filter(|(_, deadline)| deadline.wrapping_sub(now_ns) > 0)
            .map(|(confirmed, _)| confirmed.lanes.as_slice())
    }

    pub fn next_deadline_ns(&self, now_ns: i64) -> Option<i64> {
        [
            self.confirmed_deadline_ns(),
            self.last_frame_ns.map(|at| self.frame_deadline_ns(at)),
        ]
        .into_iter()
        .flatten()
        .filter(|deadline| deadline.wrapping_sub(now_ns) > 0)
        .min_by_key(|deadline| deadline.wrapping_sub(now_ns))
    }

    pub fn status(&self, now_ns: i64) -> LaneVisionStatus {
        let frame_age_ns = self.last_frame_ns.map(|at| now_ns.wrapping_sub(at).max(0));
        let confirmed_lanes = self.resolved(now_ns).map_or(0, <[RecognizedLane]>::len);
        let confirmed_status = confirmed_lanes > 0
            && matches!(self.reason, VisionReason::None | VisionReason::Occluded);
        let phase = if confirmed_lanes > 0 {
            VisionPhase::Confirmed
        } else if frame_age_ns.is_none() {
            VisionPhase::Waiting
        } else if frame_age_ns.is_some_and(|age| age >= self.fresh_ns) {
            VisionPhase::Stalled
        } else if self.hits > 0 {
            VisionPhase::Confirming
        } else {
            VisionPhase::Searching
        };
        LaneVisionStatus {
            junction_cue: if phase == VisionPhase::Stalled {
                JunctionCue::None
            } else {
                self.junction_cue
            },
            phase,
            reason: self.reason,
            frame_age_ns,
            matching_frames: if confirmed_status {
                self.confirm_frames
            } else {
                self.hits
            },
            required_frames: self.confirm_frames,
            candidate_lanes: if confirmed_status {
                confirmed_lanes
            } else {
                self.candidate.len()
            },
            confirmed_lanes,
        }
    }

    pub fn clear(&mut self) {
        self.junction_cue = JunctionCue::None;
        self.candidate.clear();
        self.candidate_grid = None;
        self.hits = 0;
        self.last_frame_ns = None;
        self.confirmed = None;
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
        for glyph in &::nav_vision::lane::table::GLYPHS_NIGHT {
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

    fn accepted_strip(x: usize, full_screen: bool) -> LaneVision {
        let mut v = vision();
        assert!(!v.feed(10, "高德地图", &bar()));
        assert!(v.feed(20, "高德地图", &bar()));
        let c = v.confirmed.as_mut().unwrap();
        c.strip = Some(Rect { x, ..STRIP });
        c.full_screen_junction = full_screen;
        v
    }

    const STRIP: Rect = Rect {
        x: 200,
        y: 90,
        w: 100,
        h: 20,
    };

    fn covered_frame(window: Option<Bounds>) -> LaneFrame {
        LaneFrame {
            image: Gray {
                width: 320,
                height: 180,
                data: vec![0; 320 * 180],
            },
            junction_window: window,
            full_screen_junction: false,
            junction_cue: JunctionCue::None,
            recognition: None,
        }
    }

    fn analyzed_frame(lanes: &[(&'static str, bool)]) -> LaneFrame {
        let mut frame = LaneFrame::from(Gray {
            width: 320,
            height: 180,
            data: vec![0; 320 * 180],
        });
        frame.recognition = Some(Ok(::nav_vision::lane::Bar {
            rect: STRIP,
            offset_x: 0,
            slots: lanes.len(),
            lanes: lanes
                .iter()
                .enumerate()
                .map(|(index, &(code, recommended))| ::nav_vision::lane::Lane {
                    number: index as i32 + 1,
                    icon_id: if recommended { 15 } else { 0 },
                    family: if recommended { "front" } else { "back" },
                    code,
                    dirs: vec!["straight"],
                    highlight: if recommended {
                        vec!["straight"]
                    } else {
                        Vec::new()
                    },
                    recommended,
                })
                .collect(),
        }));
        frame
    }

    #[test]
    fn analyzed_frames_feed_the_stored_result() {
        let mut v = vision();
        let frame = analyzed_frame(&[("00", true), ("0", false)]);
        assert!(!v.feed_image(10, "AMap", Some(&frame)));
        assert!(v.feed_image(20, "AMap", Some(&frame)));
        let lanes = v.resolved(20).unwrap();
        assert_eq!(lanes.len(), 2);
        assert_eq!(lanes[0].guidance().status, 2);
        assert_eq!(lanes[1].guidance().status, 0);
    }

    fn grid(frame: &mut LaneFrame) -> &mut ::nav_vision::lane::Bar {
        frame.recognition.as_mut().unwrap().as_mut().unwrap()
    }

    #[test]
    fn slide_ending_at_card_center_confirms_without_an_extra_sample() {
        let mut v = vision();
        let mut frame = analyzed_frame(&[("00", true), ("0", false)]);
        grid(&mut frame).offset_x = -21;
        assert!(!v.feed_image(0, "AMap", Some(&frame)));
        grid(&mut frame).offset_x = 1;
        assert!(v.feed_image(200_000_000, "AMap", Some(&frame)));
    }

    #[test]
    fn sliding_partial_group_does_not_replace_confirmed_lanes() {
        let mut v = vision();
        let full = analyzed_frame(&[("00", true), ("0", false), ("0", false)]);
        let mut shorter = analyzed_frame(&[("00", true), ("0", false)]);
        assert!(!v.feed_image(0, "AMap", Some(&full)));
        assert!(v.feed_image(200_000_000, "AMap", Some(&full)));
        assert!(!v.feed_image(400_000_000, "AMap", Some(&shorter)));
        grid(&mut shorter).offset_x += 12;
        assert!(!v.feed_image(600_000_000, "AMap", Some(&shorter)));
        assert_eq!(v.resolved(600_000_000).unwrap().len(), 3);
        grid(&mut shorter).offset_x += 2;
        assert!(v.feed_image(800_000_000, "AMap", Some(&shorter)));
        assert_eq!(v.resolved(800_000_000).unwrap().len(), 2);
    }

    #[test]
    fn changed_skip_slots_restart_confirmation() {
        let mut v = vision();
        let mut frame = analyzed_frame(&[("00", true), ("0", false)]);
        assert!(!v.feed_image(0, "AMap", Some(&frame)));
        grid(&mut frame).slots += 1;
        assert!(!v.feed_image(200_000_000, "AMap", Some(&frame)));
        assert!(v.resolved(200_000_000).is_none());
        assert!(v.feed_image(400_000_000, "AMap", Some(&frame)));
    }

    #[test]
    fn analysis_matches_recognition_at_feed_time() {
        let mut lazy = vision();
        let mut eager = vision();
        let mut analyzed = covered_frame(None);
        assert_eq!(analyzed.analyze(None, 0), Some(Analysis::Full));
        assert!(matches!(
            analyzed.recognition,
            Some(Err(VisionReason::NoStrip))
        ));
        let mut cached = covered_frame(None);
        let mut analyzer = LaneAnalyzer::new();
        assert_eq!(cached.analyze(Some(&mut analyzer), 0), Some(Analysis::Full));
        assert!(matches!(
            cached.recognition,
            Some(Err(VisionReason::NoStrip))
        ));
        let mut stored = analyzed_frame(&[("00", true)]);
        assert_eq!(stored.analyze(Some(&mut analyzer), 1), None);
        assert!(matches!(&stored.recognition, Some(Ok(bar)) if bar.lanes.len() == 1));
        for at in [10, 20] {
            lazy.feed_image(at, "AMap", Some(&covered_frame(None)));
            eager.feed_image(at, "AMap", Some(&analyzed));
            let (a, b) = (lazy.status(at), eager.status(at));
            assert_eq!((a.phase, a.reason), (b.phase, b.reason));
        }
    }

    #[test]
    fn a_junction_pane_is_not_searched_for_lanes() {
        let pane = Some(window(205, 40, 100, 90));
        let mut analyzer = LaneAnalyzer::new();
        for analyzer in [Some(&mut analyzer), None] {
            let mut frame = covered_frame(pane);
            assert_eq!(frame.analyze(analyzer, 0), Some(Analysis::Skipped));
            assert!(matches!(
                frame.recognition,
                Some(Err(VisionReason::NoStrip))
            ));
        }
        let mut v = accepted_strip(200, false);
        let mut skipped = covered_frame(pane);
        skipped.analyze(None, 30);
        assert!(!v.feed_image(30, "AMap", Some(&skipped)));
        assert_eq!(v.status(31).reason, VisionReason::Occluded);
        assert_eq!(v.status(31).confirmed_lanes, 4);
    }

    fn window(x: usize, y: usize, width: usize, height: usize) -> Bounds {
        Bounds {
            x,
            y,
            width,
            height,
        }
    }

    fn sample(v: &mut LaneVision, at: i64, bounds: Option<Bounds>) {
        let frame = covered_frame(bounds);
        assert!(!v.feed_image(at, "AMap", Some(&frame)));
    }

    fn cover(v: &mut LaneVision, at: i64) {
        sample(v, at, Some(window(205, 40, 100, 90)));
    }

    fn assert_expiry(v: &LaneVision, at: i64) {
        assert!(v.resolved(at - 1).is_some());
        assert!(v.resolved(at).is_none());
    }

    #[test]
    fn dashboard_window_over_the_confirmed_strip_keeps_the_lanes() {
        let mut v = accepted_strip(200, false);
        let published = v.published();
        cover(&mut v, 30);
        assert_eq!(v.resolved(31).map(<[_]>::len), Some(4));
        assert_eq!(v.status(31).reason, VisionReason::Occluded);
        cover(&mut v, FRESH);
        assert!(v.resolved(FRESH + FRESH / 2).is_some());
        assert_eq!(v.published(), published);

        sample(&mut v, FRESH + 1, None);
        assert_expiry(&v, FRESH + MISSED_MATCH_GRACE_NS);
        assert_eq!(v.status(FRESH + 2).reason, VisionReason::NoStrip);
    }

    #[test]
    fn switching_from_a_left_strip_to_a_right_junction_keeps_same_turn_lanes() {
        let mut v = accepted_strip(25, false);

        cover(&mut v, 30);
        assert_eq!(v.status(30).reason, VisionReason::Occluded);
        assert_eq!(v.status(30).confirmed_lanes, 4);

        sample(&mut v, 40, None);
        assert_eq!(v.status(40).reason, VisionReason::NoStrip);
        assert_expiry(&v, 30 + MISSED_MATCH_GRACE_NS);

        v.clear();
        cover(&mut v, 50);
        assert_eq!(v.status(50).confirmed_lanes, 0);
    }

    #[test]
    fn full_screen_junction_survives_the_animation_until_the_right_window_is_seen() {
        let mut v = accepted_strip(25, true);
        sample(&mut v, 400_000_000, None);
        assert_eq!(v.status(600_000_000).confirmed_lanes, 4);
        assert_eq!(
            v.next_deadline_ns(1_450_000_000),
            Some(20 + FRESH + JUNCTION_PROCESSING_GRACE_NS)
        );

        cover(&mut v, 600_000_000);
        assert_eq!(v.status(600_000_000).reason, VisionReason::Occluded);
    }

    #[test]
    fn full_screen_junction_survives_processing_delay_without_renewing_a_miss() {
        let mut v = accepted_strip(25, true);

        let deadline = 20 + FRESH + JUNCTION_PROCESSING_GRACE_NS;
        assert!(v.resolved(1_396_000_000).is_some());
        sample(&mut v, 279_000_000, None);
        sample(&mut v, 971_000_000, None);
        assert_eq!(v.next_deadline_ns(1_300_000_000), Some(deadline));
        assert_expiry(&v, deadline);

        v.clear();
        cover(&mut v, 1_100_000_000);
        assert!(v.resolved(1_100_000_000).is_none());
    }

    #[test]
    fn confirmed_occlusion_can_resume_within_the_processing_grace() {
        let mut v = accepted_strip(200, false);
        cover(&mut v, 100);
        let stalled = 100 + FRESH + 39_000_000;
        assert!(v.resolved(stalled).is_some());
        cover(&mut v, stalled);
        assert_eq!(
            v.status(stalled + 425_000_000).reason,
            VisionReason::Occluded
        );
        assert_eq!(v.status(stalled + 425_000_000).confirmed_lanes, 4);

        let late = stalled + FRESH + JUNCTION_PROCESSING_GRACE_NS;
        assert!(v.resolved(late).is_none());
        cover(&mut v, late + 1);
        assert!(v.resolved(late + 1).is_none());
    }

    #[test]
    fn matching_full_screen_lanes_can_resume_from_occlusion_after_a_gap() {
        let mut v = accepted_strip(200, false);
        cover(&mut v, 100);
        let resumed = 100 + FRESH + 39_000_000;
        assert!(v.feed(resumed, "AMap", &bar()));
        assert_eq!(v.status(resumed).reason, VisionReason::None);
        assert_eq!(v.status(resumed).confirmed_lanes, 4);
        assert!(v.resolved(resumed + FRESH).is_none());
    }

    #[test]
    fn lanes_are_only_kept_for_a_fresh_confirmed_strip_under_the_window() {
        let elsewhere = Some(window(0, 0, 150, 90));
        let partly = Some(window(250, 40, 100, 90));
        for window in [None, elsewhere, partly] {
            let mut v = accepted_strip(200, false);
            sample(&mut v, 30, window);
            assert_eq!(v.status(31).reason, VisionReason::NoStrip);
            assert!(v.resolved(31).is_some());
            assert!(v.resolved(20 + MISSED_MATCH_GRACE_NS).is_none());
        }

        let mut stale = accepted_strip(200, false);
        let late = 20 + FRESH;
        cover(&mut stale, late);
        assert!(stale.resolved(late).is_none());

        let mut pending = vision();
        assert!(!pending.feed(10, "高德地图", &bar()));
        cover(&mut pending, 20);
        assert!(pending.resolved(21).is_none());
        assert_eq!(pending.status(21).candidate_lanes, 0);

        let mut glyphs_only = vision();
        assert!(!glyphs_only.feed(10, "高德地图", &bar()));
        assert!(glyphs_only.feed(20, "高德地图", &bar()));
        cover(&mut glyphs_only, 30);
        assert_eq!(glyphs_only.status(31).reason, VisionReason::NoStrip);
        assert!(glyphs_only.resolved(20 + MISSED_MATCH_GRACE_NS).is_none());
    }

    #[test]
    fn a_covered_frame_interrupts_confirmation_of_a_different_strip() {
        let mut v = accepted_strip(200, false);
        let different = [(Front, "00")];
        assert!(!v.feed(100, "AMap", &different));
        cover(&mut v, 200);
        assert_eq!(v.status(200).reason, VisionReason::Occluded);
        assert!(!v.feed(300, "AMap", &different));
        assert_eq!(v.resolved(300).map(<[_]>::len), Some(4));
        assert!(v.feed(400, "AMap", &different));
        assert_eq!(v.resolved(400).map(<[_]>::len), Some(1));
    }

    #[test]
    fn strip_counts_as_covered_when_most_of_it_is_inside_the_window() {
        let pane = window(1349, 217, 545, 347);
        let strip = |x, y, w| Rect { x, y, w, h: 70 };
        assert!(covers(pane, strip(1321, 407, 579)));
        assert!(!covers(pane, strip(127, 557, 538)));
        assert!(!covers(pane, strip(1321, 560, 579)));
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
        v.preview = Some(LaneVisionPreview::from_crop(
            &frame,
            rect,
            v.resolved(1).unwrap(),
        ));
        let preview = v.preview(1).unwrap();
        assert_eq!((preview.width, preview.height), (3, 2));
        assert_eq!(preview.pixels, [6, 7, 8, 11, 12, 13]);
        assert_eq!(preview.lanes[0].directions, 2 | 4);
        assert_eq!(preview.lanes[0].highlighted, 4);
        assert!(v.preview(FRESH + 1).is_none());
        v.feed_image(200_000_001, "AMap", None);
        assert_eq!(
            v.preview(200_000_001).unwrap().pixels,
            [6, 7, 8, 11, 12, 13]
        );
        assert!(v.preview(MISSED_MATCH_GRACE_NS + 1).is_none());
        v.set_preview_enabled(false);
        assert!(v.preview(200_000_001).is_none());
        assert!(v.resolved(200_000_001).is_some());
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
    fn unsuccessful_samples_do_not_extend_the_last_confirmed_match() {
        const SAMPLE_NS: i64 = 200_000_000;
        for reason in [VisionReason::NoStrip, VisionReason::Rejected] {
            let mut v = vision();
            v.feed(0, "AMap", &bar());
            assert!(v.feed(SAMPLE_NS, "AMap", &bar()));
            let expires = SAMPLE_NS + MISSED_MATCH_GRACE_NS;
            for at in [2 * SAMPLE_NS, 3 * SAMPLE_NS] {
                assert!(v.start_frame(at, "AMap"));
                assert!(!v.miss(reason));
                let status = v.status(at);
                assert_eq!(status.confirmed_lanes, 4);
                assert_eq!(status.matching_frames, 0);
                assert_eq!(status.reason, reason);
                assert_eq!(v.next_deadline_ns(at), Some(expires));
            }
            assert!(v.resolved(expires - 1).is_some());
            assert!(v.resolved(expires).is_none());
            assert!(!v.feed(4 * SAMPLE_NS, "AMap", &bar()));
            assert!(v.resolved(4 * SAMPLE_NS).is_none());
            assert!(v.feed(5 * SAMPLE_NS, "AMap", &bar()));
        }
    }

    #[test]
    fn a_matching_sample_recovers_from_a_single_miss_without_a_clear() {
        let mut v = vision();
        v.feed(0, "AMap", &bar());
        assert!(v.feed(200_000_000, "AMap", &bar()));
        assert!(!v.feed(400_000_000, "AMap", &[]));
        assert!(v.resolved(400_000_000).is_some());
        assert!(v.feed(600_000_000, "AMap", &bar()));
        assert_eq!(v.status(600_000_000).matching_frames, 2);
        assert_eq!(v.status(600_000_000).reason, VisionReason::None);
        assert_eq!(v.next_deadline_ns(600_000_000), Some(600_000_000 + FRESH));
    }

    #[test]
    fn an_unsupported_strip_or_a_different_source_withdraws_immediately() {
        for (source, glyphs) in [("AMap", vec![(Front, "1818")]), ("Apple Maps", bar())] {
            let mut v = vision();
            v.feed(0, "AMap", &bar());
            assert!(v.feed(200_000_000, "AMap", &bar()));
            assert!(!v.feed(400_000_000, "AMap", &[]));
            assert!(v.resolved(400_000_000).is_some());
            assert!(!v.feed(600_000_000, source, &glyphs));
            assert!(v.resolved(600_000_000).is_none());
        }
    }

    #[test]
    fn changed_strips_require_two_matching_frames_and_misses_break_confirmation() {
        let mut v = vision();
        v.feed(0, "AMap", &bar());
        v.feed(100, "AMap", &bar());
        let other = [(Front, "00")];
        assert!(!v.feed(200, "AMap", &other));
        assert_eq!(v.resolved(201).unwrap().len(), 4);
        assert_eq!(v.status(201).reason, VisionReason::CandidateChanged);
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
        assert!(v.resolved(301).is_some());
        assert_eq!(v.status(301).matching_frames, 0);
        assert_eq!(v.next_deadline_ns(301), Some(200 + MISSED_MATCH_GRACE_NS));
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
        v.feed_image(3, "AMap", Some(&LaneFrame::from(blank)));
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
