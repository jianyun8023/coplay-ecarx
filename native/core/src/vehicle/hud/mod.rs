const WANTED: usize = 0;
const RELEASE: usize = 1;
const START_ATTEMPTS: usize = 2;
const START_COUNTDOWN: usize = 3;
const COUNTDOWN: usize = 4;
const ATTEMPTS: usize = 5;
const REFRESH: usize = 6;
const OPTION: usize = 7;
const VISIBLE: usize = 8;
const AUTO_SHOW: usize = 9;
const GUIDANCE: usize = 10;
const ACTIVE: usize = 11;
const TOUCHED: usize = 12;
const FALLBACK: usize = 13;
const FAST_SECONDS: i32 = 2;
const FAST_ATTEMPTS: i32 = 30;
const SLOW_SECONDS: i32 = 10;
const LANE_CURSOR_REQUIRED: i64 = i64::MAX;

#[derive(Debug, PartialEq, Clone)]
pub struct Guidance {
    pub turn_id: i32,
    pub distance_to_next_meters: i64,
    pub distance_to_destination_meters: i64,
    pub eta_remaining_seconds: i32,
    pub driving_direction: i32,
    pub status: i32,
    pub mute_state: i32,
    pub day_night_mode: i32,
    pub road: Vec<u16>,
}
#[derive(Debug, PartialEq, Eq, Clone)]
pub struct Lane {
    pub number: i32,
    pub icon_id: i32,
}

#[derive(Debug, PartialEq, Eq)]
pub enum LanePlan {
    Unchanged,
    Clear,
    Publish(Vec<Lane>),
}

#[derive(Debug, PartialEq, Eq)]
pub enum MapIntent {
    NoRoute,
    Shown,
    Hidden,
}

#[derive(Debug, PartialEq, Eq)]
pub enum Refresh {
    None,
    Current,
    Forced,
}

#[derive(Debug, PartialEq, Eq)]
pub struct StopPlan {
    pub needed: bool,
    pub sdk: bool,
    pub card: bool,
    pub arrows: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PresentationSnapshot {
    pub wanted: bool,
    pub release_stale: bool,
    pub startup_attempts: i32,
    pub startup_countdown: i32,
    pub countdown: i32,
    pub attempts: i32,
    pub ticks_since_refresh: i32,
    pub option: i32,
    pub visible: bool,
    pub auto_show: bool,
    pub guidance_active: bool,
    pub hud_active: bool,
    pub output_touched: bool,
}

pub struct Hud {
    scalar: [i64; 14],
    vision: crate::vehicle::lane_vision::LaneVision,
    lane_vision_capture_active: bool,
    lane_vision_publish_allowed: bool,
    cache: Vec<(i32, Option<Vec<Lane>>)>,
    selected: Option<Vec<Lane>>,
    applied_lanes: Option<Vec<Lane>>,
    applied_guidance: Option<Guidance>,
    destination: Option<Vec<u16>>,
}
impl Default for Hud {
    fn default() -> Self {
        Self {
            scalar: [0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0, 0, 0, -1],
            vision: crate::vehicle::lane_vision::LaneVision::new(Default::default()),
            lane_vision_capture_active: false,
            lane_vision_publish_allowed: true,
            cache: Vec::new(),
            selected: None,
            applied_lanes: None,
            applied_guidance: None,
            destination: Some(Vec::new()),
        }
    }
}
impl Hud {
    pub fn presentation_snapshot(&self) -> PresentationSnapshot {
        PresentationSnapshot {
            wanted: self.scalar[WANTED] != 0,
            release_stale: self.scalar[RELEASE] != 0,
            startup_attempts: self.scalar[START_ATTEMPTS] as i32,
            startup_countdown: self.scalar[START_COUNTDOWN] as i32,
            countdown: self.scalar[COUNTDOWN] as i32,
            attempts: self.scalar[ATTEMPTS] as i32,
            ticks_since_refresh: self.scalar[REFRESH] as i32,
            option: self.scalar[OPTION] as i32,
            visible: self.scalar[VISIBLE] != 0,
            auto_show: self.scalar[AUTO_SHOW] != 0,
            guidance_active: self.scalar[GUIDANCE] != 0,
            hud_active: self.scalar[ACTIVE] != 0,
            output_touched: self.scalar[TOUCHED] != 0,
        }
    }

    pub fn restore_presentation(&mut self, snapshot: PresentationSnapshot) {
        self.scalar[WANTED] = snapshot.wanted as i64;
        self.scalar[RELEASE] = snapshot.release_stale as i64;
        self.scalar[START_ATTEMPTS] = snapshot.startup_attempts as i64;
        self.scalar[START_COUNTDOWN] = snapshot.startup_countdown as i64;
        self.scalar[COUNTDOWN] = snapshot.countdown as i64;
        self.scalar[ATTEMPTS] = snapshot.attempts as i64;
        self.scalar[REFRESH] = snapshot.ticks_since_refresh as i64;
        self.scalar[OPTION] = snapshot.option as i64;
        self.scalar[VISIBLE] = snapshot.visible as i64;
        self.scalar[AUTO_SHOW] = snapshot.auto_show as i64;
        self.scalar[GUIDANCE] = snapshot.guidance_active as i64;
        self.scalar[ACTIVE] = snapshot.hud_active as i64;
        self.scalar[TOUCHED] = snapshot.output_touched as i64;
    }
    pub fn discard_lanes_before(&mut self, index: i32) {
        self.cache.retain(|(i, _)| *i >= index);
    }
    pub fn cached_lane_indices(&self) -> Vec<i32> {
        self.cache.iter().map(|(i, _)| *i).collect()
    }
    pub fn selected_lanes(&self) -> Option<&[Lane]> {
        self.selected.as_deref()
    }
    pub fn applied_lanes(&self) -> Option<&[Lane]> {
        self.applied_lanes.as_deref()
    }
    pub fn commit_lanes(&mut self, lanes: Option<Vec<Lane>>) {
        self.applied_lanes = lanes;
    }
    pub fn applied_guidance(&self) -> Option<&Guidance> {
        self.applied_guidance.as_ref()
    }
    pub fn commit_guidance(&mut self, guidance: Option<Guidance>) {
        self.applied_guidance = guidance;
    }
    pub fn destination(&self) -> Option<&[u16]> {
        self.destination.as_deref()
    }
    pub fn commit_destination(&mut self, destination: Option<Vec<u16>>) {
        self.destination = destination;
    }
    pub fn cruise(&self, enabled: bool, connected: bool) -> bool {
        self.scalar[GUIDANCE] == 0 && self.scalar[VISIBLE] != 0 && enabled && connected
    }
    pub fn intent(&self, cruise: bool, connected: bool) -> MapIntent {
        if self.scalar[GUIDANCE] == 0 {
            if self.cruise(cruise, connected) {
                MapIntent::Shown
            } else {
                MapIntent::NoRoute
            }
        } else if self.scalar[VISIBLE] != 0 {
            MapIntent::Shown
        } else {
            MapIntent::Hidden
        }
    }
    pub fn option(&mut self, option: i32, idle_wanted: bool) -> Option<bool> {
        if !(1..=3).contains(&option) {
            return None;
        }
        self.scalar[OPTION] = option as i64;
        Some(match option {
            1 => {
                if self.scalar[GUIDANCE] != 0 {
                    self.scalar[AUTO_SHOW] != 0
                } else {
                    idle_wanted
                }
            }
            2 => true,
            _ => false,
        })
    }
    pub fn visibility(&mut self, show: bool) {
        self.scalar[VISIBLE] = show as i64;
        if !show {
            self.scalar[WANTED] = 0;
        }
    }
    pub fn accept_presentation(&mut self, show: bool) {
        self.scalar[RELEASE] = 0;
        self.scalar[WANTED] = show as i64;
        if !show {
            self.scalar[ATTEMPTS] = 0;
            self.scalar[COUNTDOWN] = 0;
        }
    }
    pub fn start_guidance(&mut self, auto: bool, cruising: bool) {
        self.scalar[GUIDANCE] = 1;
        self.scalar[AUTO_SHOW] = (auto || cruising) as i64;
        self.scalar[VISIBLE] = match self.scalar[OPTION] {
            2 => 1,
            3 => 0,
            _ => self.scalar[AUTO_SHOW],
        };
    }
    pub fn idle_visibility(&mut self, wanted: bool) {
        if self.scalar[GUIDANCE] == 0 && !(2..=3).contains(&self.scalar[OPTION]) {
            self.scalar[VISIBLE] = wanted as i64;
        }
    }
    pub fn due(&mut self, startup: bool, platform_ready: bool) -> i32 {
        let (countdown, attempts) = if startup {
            if self.scalar[RELEASE] == 0 || self.scalar[GUIDANCE] != 0 || !platform_ready {
                return 0;
            }
            (START_COUNTDOWN, START_ATTEMPTS)
        } else {
            if self.scalar[WANTED] == 0 || !platform_ready {
                return 0;
            }
            (COUNTDOWN, ATTEMPTS)
        };
        if self.scalar[countdown] > 0 {
            self.scalar[countdown] -= 1;
            return 0;
        }
        let interval = if self.scalar[attempts] < FAST_ATTEMPTS as i64 {
            FAST_SECONDS
        } else {
            SLOW_SECONDS
        };
        self.scalar[countdown] = (interval - 1) as i64;
        interval
    }
    pub fn finished(&mut self, startup: bool, interval: i32, success: bool) -> bool {
        if interval == 0 {
            self.scalar[ATTEMPTS] = 1;
            self.scalar[COUNTDOWN] = self.scalar[COUNTDOWN].max((FAST_SECONDS - 1) as i64);
            return false;
        }
        let field = if startup { START_ATTEMPTS } else { ATTEMPTS };
        self.scalar[field] = (self.scalar[field] as i32).wrapping_add(1) as i64;
        let count = self.scalar[field];
        if startup {
            if success {
                self.scalar[RELEASE] = 0;
            }
            success || count == 1 || count == (FAST_ATTEMPTS + 1) as i64
        } else {
            count == 1 || interval == SLOW_SECONDS && count % 6 == 0
        }
    }
    pub fn refresh(&mut self, missing_turn: bool) -> Refresh {
        self.scalar[REFRESH] = (self.scalar[REFRESH] as i32).wrapping_add(1) as i64;
        if self.scalar[REFRESH] >= 5 {
            self.scalar[REFRESH] = 0;
            Refresh::Forced
        } else if self.scalar[GUIDANCE] != 0 && missing_turn {
            Refresh::Current
        } else {
            Refresh::None
        }
    }
    pub fn cache(&mut self, index: i32, group: Option<Vec<Lane>>, turn: i32, cursor: i32) {
        let previous = self.cache.iter_mut().find(|(i, _)| *i == index);
        if self.scalar[FALLBACK] == LANE_CURSOR_REQUIRED
            || previous.as_ref().is_none_or(|(_, p)| *p != group)
        {
            self.scalar[FALLBACK] = if turn >= 0 { turn as i64 } else { -1 };
        }
        if let Some((_, value)) = previous {
            *value = group;
        } else {
            self.cache.push((index, group));
        }
        if self.cache.len() > 32 {
            let discard = self.cache.iter().position(|(i, _)| *i != cursor).unwrap();
            self.cache.remove(discard);
        }
    }
    pub fn clear_cache(&mut self, reset_fallback: bool, keep_prefetched: bool) {
        self.vision.clear();
        self.selected = None;
        if keep_prefetched {
            self.scalar[FALLBACK] = LANE_CURSOR_REQUIRED;
        } else {
            self.cache.clear();
            if reset_fallback {
                self.scalar[FALLBACK] = -1;
            }
        }
    }
    pub fn lane_vision_enabled(&self) -> bool {
        self.vision.enabled()
    }

    pub fn lane_vision_frame_deadline_ns(&self, captured_at_ns: i64) -> i64 {
        self.vision.frame_deadline_ns(captured_at_ns)
    }

    pub fn lane_vision_next_deadline_ns(&self, now_ns: i64) -> Option<i64> {
        self.vision.next_deadline_ns(now_ns)
    }

    pub fn lane_vision_status(&self, now_ns: i64) -> crate::vehicle::lane_vision::LaneVisionStatus {
        self.vision.status(now_ns)
    }

    pub fn set_lane_vision_enabled(&mut self, enabled: bool) {
        self.vision.set_enabled(enabled);
    }

    pub fn set_lane_vision_capture_active(&mut self, active: bool) {
        self.lane_vision_capture_active = active;
        if !active {
            self.vision.clear();
        }
    }

    pub fn set_lane_vision_outputs(&mut self, preview: bool, publish: bool) {
        if publish && !self.lane_vision_publish_allowed {
            self.vision.clear();
        }
        self.lane_vision_publish_allowed = publish;
        self.vision.set_preview_enabled(preview);
    }

    pub fn lane_vision_preview(
        &self,
        now_ns: i64,
    ) -> Option<&crate::vehicle::lane_vision::LaneVisionPreview> {
        self.vision.preview(now_ns)
    }

    pub fn lane_vision_guidance(
        &self,
        now_ns: i64,
    ) -> impl Iterator<Item = &crate::vehicle::route_guidance::Lane> {
        self.vision
            .resolved(now_ns)
            .into_iter()
            .flatten()
            .map(|lane| lane.guidance())
    }

    pub fn lane_vision_frame(
        &mut self,
        at_ns: i64,
        source_app: &str,
        glyphs: &[(crate::vehicle::lane_vision::glyph::Family, &str)],
    ) -> bool {
        self.lane_vision_capture_active && self.vision.feed(at_ns, source_app, glyphs)
    }

    pub fn lane_vision_image(
        &mut self,
        at_ns: i64,
        source_app: &str,
        frame: Option<&crate::vehicle::lane_vision::LaneFrame>,
    ) {
        if self.lane_vision_capture_active {
            self.vision.feed_image(at_ns, source_app, frame);
        }
    }

    pub fn lanes_with_vision(
        &mut self,
        now_ns: i64,
        force: bool,
        cursor: Option<i32>,
        showing: Option<bool>,
        turn: Option<i32>,
        enabled: Option<bool>,
    ) -> LanePlan {
        let plan = self.lanes(force, cursor, showing, turn, enabled);
        if !self.lane_vision_capture_active
            || !self.lane_vision_publish_allowed
            || !self.lane_output_open(enabled)
            || self.selected.is_some()
        {
            if !self.vision.preview_enabled() {
                self.vision.clear();
            }
            return plan;
        }
        let Some(resolved) = self.vision.resolved(now_ns) else {
            return plan;
        };
        let wanted: Vec<_> = resolved.iter().map(|lane| lane.dim_lane()).collect();
        self.plan_lane_publication(force, Some(&wanted))
    }

    fn lane_output_open(&self, enabled: Option<bool>) -> bool {
        self.scalar[GUIDANCE] != 0 && self.scalar[ACTIVE] != 0 && enabled == Some(true)
    }

    pub fn lanes(
        &mut self,
        force: bool,
        cursor: Option<i32>,
        showing: Option<bool>,
        turn: Option<i32>,
        enabled: Option<bool>,
    ) -> LanePlan {
        if self.scalar[GUIDANCE] == 0 {
            return LanePlan::Unchanged;
        }
        self.selected = if showing == Some(false) {
            None
        } else if let Some(cursor) = cursor {
            self.cache
                .iter()
                .find(|(i, _)| *i == cursor)
                .and_then(|(_, v)| v.clone())
        } else if let Some(turn) = turn.filter(|&turn| {
            self.cache.len() == 1
                && (self.scalar[FALLBACK] < 0
                    || Some(self.scalar[FALLBACK]) == Some(i64::from(turn)))
        }) {
            self.scalar[FALLBACK] = i64::from(turn);
            self.cache[0].1.clone()
        } else {
            None
        };
        if enabled.is_none() {
            return LanePlan::Unchanged;
        }
        let wanted = self
            .selected
            .as_deref()
            .filter(|_| enabled == Some(true) && self.scalar[ACTIVE] != 0);
        self.plan_lane_publication(force, wanted)
    }

    fn plan_lane_publication(&self, force: bool, wanted: Option<&[Lane]>) -> LanePlan {
        let Some(wanted) = wanted else {
            return if self.applied_lanes.is_some() {
                LanePlan::Clear
            } else {
                LanePlan::Unchanged
            };
        };
        if !force && Some(wanted) == self.applied_lanes.as_deref() {
            return LanePlan::Unchanged;
        }
        LanePlan::Publish(wanted.to_vec())
    }
    pub fn clear_lanes(&mut self, force: bool, keep_prefetched: bool) -> bool {
        let needs_clear = force || self.selected.is_some() || self.applied_lanes.is_some();
        self.clear_cache(true, keep_prefetched);
        needs_clear
    }
    pub fn stop_plan(&self, navi: bool, card: bool, arrows: bool) -> StopPlan {
        let needed = self.scalar[TOUCHED] != 0;
        StopPlan {
            needed,
            sdk: needed && navi,
            card: needed && navi && card,
            arrows: needed && navi && arrows,
        }
    }
    pub fn stopped(&mut self) {
        self.vision.clear();
        self.applied_guidance = None;
        self.scalar[REFRESH] = 0;
        self.scalar[ACTIVE] = 0;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn retry_phases_commit_after_calls_and_never_clear_while_guiding() {
        let mut h = Hud::default();
        h.scalar[RELEASE] = 1;
        assert_eq!(h.due(true, false), 0);
        for attempt in 1..=31 {
            let interval = if attempt <= 30 { 2 } else { 10 };
            assert_eq!(h.due(true, true), interval);
            assert_eq!(
                h.finished(true, interval, false),
                attempt == 1 || attempt == 31
            );
            for _ in 1..interval {
                assert_eq!(h.due(true, true), 0);
            }
        }
        h.scalar[GUIDANCE] = 1;
        assert_eq!(h.due(true, true), 0);
        h.accept_presentation(true);
        assert_eq!(h.scalar[RELEASE], 0);
        h.scalar[COUNTDOWN] = 8;
        h.finished(false, 0, false);
        assert_eq!(h.scalar[COUNTDOWN], 8);
        h.accept_presentation(false);
        assert_eq!(h.scalar[GUIDANCE], 1);
        assert_eq!(h.scalar[ATTEMPTS], 0);
    }
    #[test]
    fn vision_fallback_respects_switch_and_hud_gates() {
        use crate::vehicle::lane_vision::glyph::Family::Front;
        let mut h = Hud::default();
        h.scalar[GUIDANCE] = 1;
        h.scalar[ACTIVE] = 1;
        let bar = [(Front, "00")];

        assert!(!h.lane_vision_enabled());
        assert!(!h.lane_vision_frame(0, "高德地图", &bar));
        assert_eq!(
            h.lanes_with_vision(0, false, None, None, None, Some(true)),
            LanePlan::Unchanged
        );

        h.set_lane_vision_enabled(true);
        assert!(!h.lane_vision_frame(5, "高德地图", &bar));
        h.set_lane_vision_capture_active(true);
        assert!(!h.lane_vision_frame(10, "高德地图", &bar));
        assert!(h.lane_vision_frame(20, "高德地图", &bar));
        assert!(matches!(
            h.lanes_with_vision(30, false, None, None, None, Some(true)),
            LanePlan::Publish(_)
        ));
        assert!(matches!(
            h.lanes_with_vision(40, false, None, Some(false), None, Some(true)),
            LanePlan::Publish(_)
        ));

        assert_eq!(
            h.lanes_with_vision(50, false, None, None, None, Some(false)),
            LanePlan::Unchanged
        );
        h.scalar[ACTIVE] = 0;
        assert_eq!(
            h.lanes_with_vision(60, false, None, None, None, Some(true)),
            LanePlan::Unchanged
        );
        h.scalar[ACTIVE] = 1;

        let protocol = vec![Lane {
            number: 1,
            icon_id: 16,
        }];
        h.cache(0, Some(protocol.clone()), 0, 0);
        assert_eq!(
            h.lanes_with_vision(70, false, Some(0), None, None, Some(true)),
            LanePlan::Publish(protocol)
        );

        h.lane_vision_frame(71, "高德地图", &bar);
        h.lane_vision_frame(72, "高德地图", &bar);
        h.applied_lanes = Some(vec![Lane {
            number: 1,
            icon_id: 16,
        }]);
        assert_eq!(
            h.lanes_with_vision(73, false, Some(0), None, None, Some(true)),
            LanePlan::Unchanged
        );

        h.clear_lanes(true, false);
        assert!(!matches!(
            h.lanes_with_vision(80, false, None, None, None, Some(true)),
            LanePlan::Publish(_)
        ));
    }

    #[test]
    fn cluster_lane_preview_does_not_enable_dim_publication() {
        use crate::vehicle::lane_vision::glyph::Family::Front;
        let mut h = Hud::default();
        h.scalar[GUIDANCE] = 1;
        h.scalar[ACTIVE] = 1;
        h.set_lane_vision_enabled(true);
        h.set_lane_vision_capture_active(true);
        h.set_lane_vision_outputs(true, false);
        let bar = [(Front, "00")];
        h.lane_vision_frame(10, "高德地图", &bar);
        assert!(h.lane_vision_frame(20, "高德地图", &bar));
        assert_eq!(
            h.lanes_with_vision(21, false, None, None, None, Some(true)),
            LanePlan::Unchanged
        );

        h.set_lane_vision_outputs(true, true);
        assert!(!h.lane_vision_frame(22, "高德地图", &bar));
        assert!(h.lane_vision_frame(23, "高德地图", &bar));
        assert!(matches!(
            h.lanes_with_vision(24, false, None, None, None, Some(true)),
            LanePlan::Publish(_)
        ));
    }

    #[test]
    fn visual_lanes_clear_at_the_miss_deadline_or_immediately_when_sampling_stops() {
        use crate::vehicle::lane_vision::glyph::Family::Front;
        let mut h = Hud::default();
        h.scalar[GUIDANCE] = 1;
        h.scalar[ACTIVE] = 1;
        h.set_lane_vision_enabled(true);
        let bar = [(Front, "00")];
        let showing = Some(false);
        for (at, stop_sampling) in [(10, true), (30, false)] {
            h.set_lane_vision_capture_active(true);
            h.lane_vision_frame(at, "高德地图", &bar);
            assert_eq!(h.lane_vision_guidance(at).count(), 0);
            assert_eq!(
                h.lanes_with_vision(at, false, Some(0), showing, Some(0), Some(true)),
                LanePlan::Unchanged
            );
            h.lane_vision_frame(at + 1, "高德地图", &bar);
            assert_eq!(
                h.lane_vision_guidance(at + 1).next(),
                Some(&crate::vehicle::route_guidance::Lane {
                    index: 0,
                    status: 2,
                    highlight: Some(0),
                    angles: vec![],
                })
            );
            let LanePlan::Publish(data) =
                h.lanes_with_vision(at + 1, false, Some(0), showing, Some(0), Some(true))
            else {
                panic!("expected a confirmed visual candidate");
            };
            h.applied_lanes = Some(data);
            h.lane_vision_frame(at + 2, "高德地图", &[]);
            assert_eq!(
                h.lanes_with_vision(at + 2, false, Some(0), showing, Some(0), Some(true)),
                LanePlan::Unchanged
            );
            let clear_at = if stop_sampling {
                h.set_lane_vision_capture_active(false);
                at + 2
            } else {
                h.lane_vision_next_deadline_ns(at + 2).unwrap()
            };
            assert_eq!(
                h.lanes_with_vision(clear_at, false, Some(0), showing, Some(0), Some(true)),
                LanePlan::Clear
            );
            assert_eq!(h.lane_vision_guidance(clear_at).count(), 0);
            h.applied_lanes = None;
        }
    }

    #[test]
    fn lane_cache_protects_cursor_and_does_not_reuse_an_old_fallback_at_the_next_turn() {
        let mut h = Hud::default();
        h.scalar[GUIDANCE] = 1;
        h.scalar[ACTIVE] = 1;
        h.cache(
            7,
            Some(vec![Lane {
                number: 1,
                icon_id: 42,
            }]),
            1,
            -1,
        );
        assert_eq!(
            h.lanes(false, None, None, Some(1), Some(true)),
            LanePlan::Publish(vec![Lane {
                number: 1,
                icon_id: 42
            }])
        );
        h.applied_lanes = Some(vec![Lane {
            number: 1,
            icon_id: 42,
        }]);
        assert_eq!(
            h.lanes(false, None, None, Some(2), Some(true)),
            LanePlan::Clear
        );
        h.cache(
            7,
            Some(vec![Lane {
                number: 1,
                icon_id: 42,
            }]),
            2,
            -1,
        );
        assert_eq!(
            h.lanes(false, None, None, Some(2), Some(true)),
            LanePlan::Clear
        );
        for i in 8..80 {
            h.cache(
                i,
                Some(vec![Lane {
                    number: 1,
                    icon_id: i,
                }]),
                2,
                7,
            );
        }
        assert_eq!(h.cache.len(), 32);
        assert_eq!(h.cache[0].0, 7);
        assert_eq!(
            h.lanes(true, Some(7), None, None, Some(true)),
            LanePlan::Publish(vec![Lane {
                number: 1,
                icon_id: 42
            }])
        );
        assert_eq!(
            h.lanes(true, Some(7), Some(false), None, Some(true)),
            LanePlan::Clear
        );
    }
}
