use std::collections::VecDeque;

use ::nav_vision::lane::fingerprint::Fingerprint;
use ::nav_vision::lane::strip::{self, Rect};
use ::nav_vision::lane::{Bar, RecognitionFailure};

use crate::vehicle::frame::Gray;

const CAPACITY: usize = 4;
const REUSE_NS: i64 = 1_000_000_000;
const REGION_NS: i64 = 2_000_000_000;
const FULL_SEARCH_NS: i64 = 3_000_000_000;

pub type Outcome = Result<Bar, RecognitionFailure>;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Analysis {
    Full,
    Region,
    Reused,
    Skipped,
}

impl Analysis {
    pub fn code(self) -> i32 {
        match self {
            Self::Full => 1,
            Self::Region => 2,
            Self::Reused => 3,
            Self::Skipped => 4,
        }
    }
}

struct Entry {
    bar: Bar,
    print: Fingerprint,
    recognized_at_ns: i64,
    verified: bool,
}

#[derive(Default)]
pub struct LaneAnalyzer {
    entries: VecDeque<Entry>,
    full_search_at_ns: Option<i64>,
}

fn within(at_ns: i64, since_ns: i64, limit_ns: i64) -> bool {
    (0..limit_ns).contains(&at_ns.wrapping_sub(since_ns))
}

fn same_lanes(a: &Bar, b: &Bar) -> bool {
    a.slots == b.slots && a.lanes == b.lanes
}

fn near(a: Rect, b: Rect) -> bool {
    let tolerance = (a.h / 16).max(2);
    a.x.abs_diff(b.x) <= tolerance
        && a.y.abs_diff(b.y) <= tolerance
        && a.w.abs_diff(b.w) <= tolerance
        && a.h.abs_diff(b.h) <= tolerance
}

impl LaneAnalyzer {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn analyze(&mut self, at_ns: i64, image: &Gray) -> (Outcome, Analysis) {
        self.analyze_with(
            at_ns,
            image,
            ::nav_vision::lane::recognize_detailed,
            ::nav_vision::lane::recognize_near,
        )
    }

    fn analyze_with(
        &mut self,
        at_ns: i64,
        image: &Gray,
        full: impl FnOnce(&Gray) -> Outcome,
        region: impl FnOnce(&Gray, Rect) -> Option<Outcome>,
    ) -> (Outcome, Analysis) {
        let refs = strip::frame_refs(image);
        if let Some(index) = self.entries.iter().position(|entry| {
            entry.verified
                && within(at_ns, entry.recognized_at_ns, REUSE_NS)
                && entry.print.matches(image, refs)
        }) {
            let entry = self.entries.remove(index).expect("index from position");
            let bar = entry.bar.clone();
            self.entries.push_front(entry);
            return (Ok(bar), Analysis::Reused);
        }
        let recent = self
            .entries
            .front()
            .filter(|entry| within(at_ns, entry.recognized_at_ns, REGION_NS))
            .map(|entry| entry.bar.rect);
        let searched = self
            .full_search_at_ns
            .is_some_and(|at| within(at_ns, at, FULL_SEARCH_NS));
        if let (Some(rect), true) = (recent, searched) {
            match region(image, rect) {
                Some(Ok(bar)) => {
                    self.remember(at_ns, image, refs, &bar);
                    return (Ok(bar), Analysis::Region);
                }
                Some(Err(failure)) => return (Err(failure), Analysis::Region),
                None => {}
            }
        }
        let outcome = full(image);
        self.full_search_at_ns = Some(at_ns);
        if let Ok(bar) = &outcome {
            self.remember(at_ns, image, refs, bar);
        }
        (outcome, Analysis::Full)
    }

    fn remember(&mut self, at_ns: i64, image: &Gray, refs: (u8, u8), bar: &Bar) {
        let Some(print) = Fingerprint::around_strip(image, bar.rect, refs) else {
            return;
        };
        let previous = self
            .entries
            .iter()
            .position(|entry| same_lanes(&entry.bar, bar) && near(entry.bar.rect, bar.rect))
            .and_then(|index| self.entries.remove(index));
        let verified = previous.is_some_and(|entry| entry.print.matches(image, refs));
        self.entries.push_front(Entry {
            bar: bar.clone(),
            print,
            recognized_at_ns: at_ns,
            verified,
        });
        self.entries.truncate(CAPACITY);
    }

    pub fn clear(&mut self) {
        self.entries.clear();
        self.full_search_at_ns = None;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use ::nav_vision::lane::Lane;
    use std::cell::Cell;

    const MS: i64 = 1_000_000;
    const LEFT: Rect = Rect {
        x: 100,
        y: 200,
        w: 320,
        h: 64,
    };
    const RIGHT: Rect = Rect {
        x: 1300,
        y: 460,
        w: 320,
        h: 64,
    };

    fn frame() -> Gray {
        let (width, height) = (1920, 1080);
        let mut data = vec![40u8; width * height];
        data[..width * 20].fill(250);
        data[width * 20..width * 40].fill(5);
        Gray {
            width,
            height,
            data,
        }
    }

    fn paint(g: &mut Gray, rect: Rect, value: u8) {
        for y in rect.y..rect.y + rect.h {
            g.data[y * g.width + rect.x..y * g.width + rect.x + rect.w].fill(value);
        }
    }

    fn with_strip(rect: Rect, glyph: u8) -> Gray {
        let mut g = frame();
        paint(&mut g, rect, 90);
        paint(
            &mut g,
            Rect {
                x: rect.x + 20,
                y: rect.y + 10,
                w: 40,
                h: 40,
            },
            glyph,
        );
        g
    }

    fn bar(rect: Rect, code: &'static str) -> Bar {
        Bar {
            rect,
            offset_x: 0,
            slots: 1,
            lanes: vec![Lane {
                number: 1,
                icon_id: 15,
                family: "front",
                code,
                dirs: vec!["straight"],
                highlight: vec!["straight"],
                recommended: true,
            }],
        }
    }

    struct Probe {
        full: Cell<usize>,
        region: Cell<usize>,
    }

    impl Probe {
        fn new() -> Self {
            Self {
                full: Cell::new(0),
                region: Cell::new(0),
            }
        }

        fn run(
            &self,
            analyzer: &mut LaneAnalyzer,
            at_ns: i64,
            image: &Gray,
            full: Outcome,
            region: Outcome,
        ) -> (Outcome, Analysis) {
            analyzer.analyze_with(
                at_ns,
                image,
                |_| {
                    self.full.set(self.full.get() + 1);
                    full
                },
                |_, _| {
                    self.region.set(self.region.get() + 1);
                    match region {
                        Ok(bar) => Some(Ok(bar)),
                        Err(RecognitionFailure::UnsupportedLane) => {
                            Some(Err(RecognitionFailure::UnsupportedLane))
                        }
                        Err(_) => None,
                    }
                },
            )
        }

        fn feed(
            &self,
            analyzer: &mut LaneAnalyzer,
            at_ns: i64,
            image: &Gray,
            full: Outcome,
            region: Outcome,
        ) -> Analysis {
            self.run(analyzer, at_ns, image, full, region).1
        }

        fn counts(&self) -> (usize, usize) {
            (self.full.get(), self.region.get())
        }
    }

    fn lanes(outcome: &Outcome) -> Option<&'static str> {
        outcome.as_ref().ok().map(|bar| bar.lanes[0].code)
    }

    #[test]
    fn a_strip_is_reused_only_after_two_agreeing_recognitions_of_stable_pixels() {
        let mut analyzer = LaneAnalyzer::new();
        let probe = Probe::new();
        let image = with_strip(LEFT, 250);
        let rejected = Err(RecognitionFailure::Rejected);
        let (first, how) = probe.run(
            &mut analyzer,
            0,
            &image,
            Ok(bar(LEFT, "00")),
            rejected.clone(),
        );
        assert_eq!((lanes(&first), how), (Some("00"), Analysis::Full));
        let (second, how) = probe.run(
            &mut analyzer,
            200 * MS,
            &image,
            Ok(bar(LEFT, "00")),
            Ok(bar(LEFT, "00")),
        );
        assert_eq!((lanes(&second), how), (Some("00"), Analysis::Region));
        let (third, how) = probe.run(&mut analyzer, 400 * MS, &image, rejected.clone(), rejected);
        assert_eq!((lanes(&third), how), (Some("00"), Analysis::Reused));
        assert_eq!(probe.counts(), (1, 1));
    }

    #[test]
    fn changed_pixels_are_recognized_again_inside_the_known_strip_first() {
        let mut analyzer = LaneAnalyzer::new();
        let probe = Probe::new();
        let stable = with_strip(LEFT, 250);
        for at in [0, 200 * MS] {
            probe.feed(
                &mut analyzer,
                at,
                &stable,
                Ok(bar(LEFT, "00")),
                Ok(bar(LEFT, "00")),
            );
        }
        let changed = with_strip(LEFT, 120);
        let (outcome, how) = probe.run(
            &mut analyzer,
            400 * MS,
            &changed,
            Ok(bar(LEFT, "0")),
            Ok(bar(LEFT, "0")),
        );
        assert_eq!((lanes(&outcome), how), (Some("0"), Analysis::Region));
        let (outcome, how) = probe.run(
            &mut analyzer,
            600 * MS,
            &changed,
            Err(RecognitionFailure::Rejected),
            Err(RecognitionFailure::Rejected),
        );
        assert_eq!(how, Analysis::Full);
        assert!(outcome.is_err(), "one region result is not yet verified");
        assert_eq!(probe.counts(), (2, 3));
    }

    #[test]
    fn a_region_miss_falls_back_to_the_full_search() {
        let mut analyzer = LaneAnalyzer::new();
        let probe = Probe::new();
        probe.feed(
            &mut analyzer,
            0,
            &with_strip(LEFT, 250),
            Ok(bar(LEFT, "00")),
            Err(RecognitionFailure::Rejected),
        );
        let moved = with_strip(RIGHT, 250);
        let (outcome, how) = probe.run(
            &mut analyzer,
            200 * MS,
            &moved,
            Ok(bar(RIGHT, "00")),
            Err(RecognitionFailure::Rejected),
        );
        assert_eq!((outcome.unwrap().rect, how), (RIGHT, Analysis::Full));
        let (outcome, how) = probe.run(
            &mut analyzer,
            400 * MS,
            &with_strip(LEFT, 250),
            Ok(bar(LEFT, "00")),
            Err(RecognitionFailure::NoStrip),
        );
        assert_eq!((outcome.unwrap().rect, how), (LEFT, Analysis::Full));
        assert_eq!(probe.counts(), (3, 2));
    }

    #[test]
    fn an_unsupported_lane_near_the_known_strip_is_final() {
        let mut analyzer = LaneAnalyzer::new();
        let probe = Probe::new();
        probe.feed(
            &mut analyzer,
            0,
            &with_strip(LEFT, 250),
            Ok(bar(LEFT, "00")),
            Err(RecognitionFailure::Rejected),
        );
        let (outcome, how) = probe.run(
            &mut analyzer,
            200 * MS,
            &with_strip(LEFT, 120),
            Ok(bar(LEFT, "00")),
            Err(RecognitionFailure::UnsupportedLane),
        );
        assert_eq!(
            (outcome.unwrap_err(), how),
            (RecognitionFailure::UnsupportedLane, Analysis::Region)
        );
        assert_eq!(probe.counts(), (1, 1));
    }

    #[test]
    fn reuse_expires_one_second_after_the_last_recognition() {
        let mut analyzer = LaneAnalyzer::new();
        let probe = Probe::new();
        let image = with_strip(LEFT, 250);
        for at in [0, 200 * MS] {
            probe.feed(
                &mut analyzer,
                at,
                &image,
                Ok(bar(LEFT, "00")),
                Ok(bar(LEFT, "00")),
            );
        }
        let (_, how) = probe.run(
            &mut analyzer,
            1_199 * MS,
            &image,
            Ok(bar(LEFT, "00")),
            Ok(bar(LEFT, "00")),
        );
        assert_eq!(how, Analysis::Reused);
        let (_, how) = probe.run(
            &mut analyzer,
            1_200 * MS,
            &image,
            Ok(bar(LEFT, "00")),
            Ok(bar(LEFT, "00")),
        );
        assert_eq!(
            how,
            Analysis::Region,
            "an expired reuse searches near the strip first"
        );
        let (_, how) = probe.run(
            &mut analyzer,
            1_400 * MS,
            &image,
            Ok(bar(LEFT, "00")),
            Ok(bar(LEFT, "00")),
        );
        assert_eq!(how, Analysis::Reused);
        assert_eq!(probe.counts(), (1, 2));
    }

    #[test]
    fn the_known_strip_is_only_searched_for_two_seconds() {
        let mut analyzer = LaneAnalyzer::new();
        let probe = Probe::new();
        probe.feed(
            &mut analyzer,
            0,
            &with_strip(LEFT, 250),
            Ok(bar(LEFT, "00")),
            Err(RecognitionFailure::Rejected),
        );
        let (_, how) = probe.run(
            &mut analyzer,
            1_999 * MS,
            &with_strip(LEFT, 120),
            Ok(bar(LEFT, "0")),
            Err(RecognitionFailure::Rejected),
        );
        assert_eq!(how, Analysis::Full, "an undecided region search falls back");
        let (_, how) = probe.run(
            &mut analyzer,
            3_999 * MS,
            &with_strip(LEFT, 90),
            Ok(bar(LEFT, "00")),
            Ok(bar(LEFT, "00")),
        );
        assert_eq!(
            how,
            Analysis::Full,
            "no strip was recognized in the last two seconds"
        );
        assert_eq!(probe.counts(), (3, 1));
    }

    #[test]
    fn region_recognition_needs_a_recent_full_search() {
        let mut analyzer = LaneAnalyzer::new();
        let probe = Probe::new();
        let mut at = 0;
        let mut glyph = 100u8;
        probe.feed(
            &mut analyzer,
            at,
            &with_strip(LEFT, glyph),
            Ok(bar(LEFT, "00")),
            Ok(bar(LEFT, "00")),
        );
        let mut hows = Vec::new();
        for _ in 0..18 {
            at += 200 * MS;
            glyph += 5;
            let (_, how) = probe.run(
                &mut analyzer,
                at,
                &with_strip(LEFT, glyph),
                Ok(bar(LEFT, "00")),
                Ok(bar(LEFT, "00")),
            );
            hows.push(how);
        }
        assert_eq!(hows.iter().filter(|&&how| how == Analysis::Full).count(), 1);
        assert_eq!(
            hows[14],
            Analysis::Full,
            "the full search is refreshed every three seconds"
        );
    }

    #[test]
    fn the_queue_keeps_recent_layouts_and_drops_the_oldest() {
        let mut analyzer = LaneAnalyzer::new();
        let probe = Probe::new();
        let left = with_strip(LEFT, 250);
        let right = with_strip(RIGHT, 250);
        for at in [0, 100 * MS] {
            probe.feed(
                &mut analyzer,
                at,
                &left,
                Ok(bar(LEFT, "00")),
                Ok(bar(LEFT, "00")),
            );
        }
        for at in [200 * MS, 300 * MS] {
            probe.feed(
                &mut analyzer,
                at,
                &right,
                Ok(bar(RIGHT, "33")),
                Err(RecognitionFailure::Rejected),
            );
        }
        let (outcome, how) = probe.run(
            &mut analyzer,
            400 * MS,
            &left,
            Err(RecognitionFailure::Rejected),
            Err(RecognitionFailure::Rejected),
        );
        assert_eq!((lanes(&outcome), how), (Some("00"), Analysis::Reused));
        for (i, x) in [500usize, 700, 900, 1100].into_iter().enumerate() {
            let rect = Rect { x, ..RIGHT };
            let image = with_strip(rect, 250);
            probe.feed(
                &mut analyzer,
                (500 + 10 * i as i64) * MS,
                &image,
                Ok(bar(rect, "0")),
                Err(RecognitionFailure::Rejected),
            );
        }
        assert_eq!(analyzer.entries.len(), CAPACITY);
        assert!(analyzer
            .entries
            .iter()
            .all(|entry| entry.bar.lanes[0].code == "0"));
    }

    #[test]
    fn failures_are_not_cached_and_clear_forgets_everything() {
        let mut analyzer = LaneAnalyzer::new();
        let probe = Probe::new();
        let image = with_strip(LEFT, 250);
        for at in [0, 200 * MS] {
            let (outcome, how) = probe.run(
                &mut analyzer,
                at,
                &image,
                Err(RecognitionFailure::NoStrip),
                Err(RecognitionFailure::NoStrip),
            );
            assert_eq!(
                (outcome.unwrap_err(), how),
                (RecognitionFailure::NoStrip, Analysis::Full)
            );
        }
        for at in [400 * MS, 600 * MS] {
            probe.feed(
                &mut analyzer,
                at,
                &image,
                Ok(bar(LEFT, "00")),
                Ok(bar(LEFT, "00")),
            );
        }
        analyzer.clear();
        let (_, how) = probe.run(
            &mut analyzer,
            800 * MS,
            &image,
            Ok(bar(LEFT, "00")),
            Ok(bar(LEFT, "00")),
        );
        assert_eq!(how, Analysis::Full);
        assert_eq!(probe.counts(), (4, 1));
    }

    #[test]
    fn clocks_running_backwards_do_not_reuse() {
        let mut analyzer = LaneAnalyzer::new();
        let probe = Probe::new();
        let image = with_strip(LEFT, 250);
        for at in [1_000 * MS, 1_200 * MS] {
            probe.feed(
                &mut analyzer,
                at,
                &image,
                Ok(bar(LEFT, "00")),
                Ok(bar(LEFT, "00")),
            );
        }
        let (_, how) = probe.run(
            &mut analyzer,
            900 * MS,
            &image,
            Ok(bar(LEFT, "00")),
            Ok(bar(LEFT, "00")),
        );
        assert_eq!(how, Analysis::Full);
    }

    #[test]
    fn analysis_codes_are_stable_for_the_jni_boundary() {
        assert_eq!(
            [Analysis::Full, Analysis::Region, Analysis::Reused].map(Analysis::code),
            [1, 2, 3]
        );
    }
}
