pub mod glyph;

pub use ::lane_vision::gray::Gray;
use ::lane_vision::Bar;

use crate::vehicle::hud::Lane;
use glyph::{Family, Slot};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LaneSource {
    Protocol,
    Vision,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ResolvedLanes {
    pub source: LaneSource,
    pub lanes: Vec<Lane>,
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

impl LaneVisionPreview {
    fn from_bar(frame: &Gray, bar: &Bar) -> Self {
        let rect = bar.rect;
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
        let lanes = bar
            .lanes
            .iter()
            .map(|lane| PreviewLane {
                icon_id: lane.icon_id,
                directions: direction_mask(&lane.dirs),
                highlighted: direction_mask(&lane.highlight),
                recommended: lane.recommended,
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

fn direction_mask(directions: &[&str]) -> i32 {
    directions.iter().fold(0, |mask, direction| {
        mask | match *direction {
            "left" => 1,
            "straight" => 2,
            "right" => 4,
            "uturn" => 8,
            _ => 0,
        }
    })
}

pub struct LaneVision {
    enabled: bool,
    confirm_frames: u8,
    fresh_ns: i64,
    candidate: Vec<Lane>,
    hits: u8,
    last_frame_ns: Option<i64>,
    accepted: Option<(Vec<Lane>, i64)>,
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
            hits: 0,
            last_frame_ns: None,
            accepted: None,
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
        let (_, at_ns) = self.accepted.as_ref()?;
        if now_ns.wrapping_sub(*at_ns) >= self.fresh_ns {
            return None;
        }
        self.preview.as_ref()
    }

    pub fn is_amap(source_app: &str) -> bool {
        source_app.contains("高德") || source_app.eq_ignore_ascii_case("amap")
    }

    pub fn feed(&mut self, at_ns: i64, source_app: &str, glyphs: &[(Family, &str)]) -> bool {
        if !self.start_frame(source_app) {
            return false;
        }
        let mut lanes = Vec::with_capacity(glyphs.len());
        let mut number = 0;
        for (family, code) in glyphs {
            match glyph::slot(*family, code) {
                Some(Slot::Icon(icon_id)) => {
                    number += 1;
                    lanes.push(Lane { number, icon_id });
                }
                Some(Slot::Skip) => {}
                Some(Slot::Degrade) | None => {
                    self.clear();
                    return false;
                }
            }
        }
        self.preview = None;
        self.confirm(at_ns, lanes)
    }

    pub fn feed_image(&mut self, at_ns: i64, source_app: &str, image: Option<&Gray>) -> bool {
        if !self.start_frame(source_app) {
            return false;
        }
        let bar = image.and_then(::lane_vision::recognize);
        let lanes = bar
            .as_ref()
            .map(|bar| {
                bar.lanes
                    .iter()
                    .map(|lane| Lane {
                        number: lane.number,
                        icon_id: lane.icon_id,
                    })
                    .collect()
            })
            .unwrap_or_default();
        let confirmed = self.confirm(at_ns, lanes);
        self.preview = if self.preview_enabled && confirmed {
            image
                .zip(bar.as_ref())
                .map(|(image, bar)| LaneVisionPreview::from_bar(image, bar))
        } else {
            None
        };
        confirmed
    }

    fn start_frame(&mut self, source_app: &str) -> bool {
        if !self.enabled {
            return false;
        }
        self.frames = self.frames.wrapping_add(1);
        if !Self::is_amap(source_app) {
            self.clear();
            return false;
        }
        true
    }

    fn confirm(&mut self, at_ns: i64, lanes: Vec<Lane>) -> bool {
        if lanes.is_empty() {
            self.clear();
            return false;
        }
        if self
            .last_frame_ns
            .is_some_and(|last| at_ns.wrapping_sub(last) >= self.fresh_ns)
        {
            self.clear();
        }
        self.last_frame_ns = Some(at_ns);
        if lanes == self.candidate {
            self.hits = self.hits.saturating_add(1);
        } else {
            self.accepted = None;
            self.candidate = lanes;
            self.hits = 1;
        }
        if self.hits >= self.confirm_frames {
            self.accepted = Some((self.candidate.clone(), at_ns));
            self.published = self.published.wrapping_add(1);
            true
        } else {
            false
        }
    }

    pub fn resolved(&self, now_ns: i64) -> Option<ResolvedLanes> {
        let (lanes, at_ns) = self.accepted.as_ref()?;
        if now_ns.wrapping_sub(*at_ns) >= self.fresh_ns {
            return None;
        }
        Some(ResolvedLanes {
            source: LaneSource::Vision,
            lanes: lanes.clone(),
        })
    }

    pub fn clear(&mut self) {
        self.candidate.clear();
        self.hits = 0;
        self.last_frame_ns = None;
        self.accepted = None;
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
        let lanes = v.resolved(200).unwrap().lanes;
        assert_eq!(lanes.len(), 4);
        assert_eq!(
            lanes[0],
            Lane {
                number: 1,
                icon_id: 15
            }
        );
        assert_eq!(
            lanes[3],
            Lane {
                number: 4,
                icon_id: 3
            }
        );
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
        let bar = Bar {
            rect: ::lane_vision::strip::Rect {
                x: 1,
                y: 1,
                w: 3,
                h: 2,
            },
            slots: 1,
            lanes: vec![::lane_vision::Lane {
                number: 1,
                icon_id: 33,
                family: "front",
                code: "43",
                dirs: vec!["straight", "right"],
                highlight: vec!["right"],
                recommended: true,
            }],
        };
        let mut v = vision();
        v.set_preview_enabled(true);
        let lanes = [Lane {
            number: 1,
            icon_id: 33,
        }];
        assert!(!v.confirm(0, lanes.to_vec()));
        assert!(v.preview(0).is_none());
        assert!(v.confirm(1, lanes.to_vec()));
        v.preview = Some(LaneVisionPreview::from_bar(&frame, &bar));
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
        assert_eq!(v.resolved(300).unwrap().lanes.len(), 1);
    }

    #[test]
    fn missing_unknown_and_changed_strip_withdraw_an_accepted_result() {
        for changed in [vec![], vec![(Front, "1818")], vec![(Front, "00")]] {
            let mut v = vision();
            assert!(!v.feed(10, "高德地图", &bar()));
            assert!(v.feed(20, "高德地图", &bar()));
            assert!(v.resolved(21).is_some());
            assert!(!v.feed(22, "高德地图", &changed));
            assert!(v.resolved(23).is_none());
        }

        let mut v = vision();
        v.feed(10, "高德地图", &bar());
        v.feed(20, "高德地图", &bar());
        assert!(!v.feed(21, "Apple Maps", &bar()));
        assert!(v.resolved(22).is_none());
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
