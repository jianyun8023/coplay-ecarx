use super::presence::{MediaPresence, PresenceEvent};
use super::publication::PublicationHold;

pub const PAUSE_CONFIRM_MS: i64 = 2_000;
pub const MAX_PAUSE_SENDS: u8 = 2;
pub const CONFIRM_REVOKE_MS: i64 = 100;
pub const RESUME_SUSTAIN_MS: i64 = 1_200;
pub const ELAPSED_ADVANCE_MIN_MS: i64 = 500;
pub const MAX_SUSTAIN_CHECKS: u8 = 2;
pub const RECONNECT_SETTLE_MS: i64 = 5_000;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum OwnershipPhase {
    #[default]
    Active,
    Held,
    Pausing,
    Suspended {
        confirmed: bool,
    },
    ResumeCandidate,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum ObservedPlayback {
    #[default]
    Unknown,
    Paused,
    Playing,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TimerKind {
    PauseTimeout,
    SustainCheck,
    SettleCheck,
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct NowPlayingFact {
    pub playing: bool,
    pub elapsed_ms: Option<i64>,
    pub title: Option<Vec<u16>>,
    pub album: Option<Vec<u16>>,
    pub artist: Option<Vec<u16>>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum OwnershipEvent {
    FocusLost,
    NowPlaying(NowPlayingFact),
    MediaStreamStarted,
    MediaStreamEnded,
    Timer { kind: TimerKind, generation: i64 },
    UserResume,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct OwnershipFacts {
    pub scheduler_suspended: bool,
    pub now_ms: i64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TimerRequest {
    pub kind: TimerKind,
    pub delay_ms: i64,
    pub generation: i64,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct OwnershipEffects {
    pub send_pause: bool,
    pub send_play: bool,
    pub schedule: Option<TimerRequest>,
    pub resume_output: bool,
    pub reclaim: bool,
    pub yield_source: bool,
    pub presence_changed: bool,
    pub suspend_output: bool,
    pub session_reset: bool,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct OwnershipSnapshot {
    pub phase: OwnershipPhase,
    pub pause_sends: u8,
    pub generation: i64,
    pub since_ms: i64,
    pub elapsed_baseline_ms: Option<i64>,
    pub sustain_checks: u8,
    pub stream_started: bool,
    pub last_playing: ObservedPlayback,
    pub last_elapsed_ms: Option<i64>,
    pub track_key: u64,
    pub awaiting_unsuspend: bool,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct MediaOwnership {
    state: OwnershipSnapshot,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct OwnershipView {
    pub ownership: Option<MediaOwnership>,
    pub presence: MediaPresence,
}

impl OwnershipView {
    pub fn held(&self) -> bool {
        self.presence.displaced() || self.ownership.is_some_and(|owner| !owner.active())
    }

    pub fn yielded(&self, scheduler_suspended: bool) -> bool {
        self.held() || scheduler_suspended
    }

    pub fn publication_hold(&self) -> PublicationHold {
        if self.held() {
            PublicationHold::Hold
        } else {
            PublicationHold::Normal
        }
    }

    pub fn auto_play_allowed(&self) -> bool {
        !self.held()
    }
}

fn track_key(fact: &NowPlayingFact) -> u64 {
    let mut hash = 0xcbf2_9ce4_8422_2325u64;
    let mut mix = |unit: u64| {
        hash ^= unit;
        hash = hash.wrapping_mul(0x0000_0100_0000_01b3);
    };
    for field in [&fact.title, &fact.album, &fact.artist] {
        match field {
            None => mix(0x1_0000),
            Some(text) => {
                mix(0x2_0000 | text.len() as u64);
                text.iter().for_each(|&unit| mix(u64::from(unit)));
            }
        }
    }
    hash
}

impl MediaOwnership {
    pub fn start(presence: MediaPresence, facts: OwnershipFacts) -> (Self, OwnershipEffects) {
        let mut ownership = Self::default();
        let mut effects = OwnershipEffects::default();
        if presence.displaced() {
            ownership.state.phase = OwnershipPhase::Held;
            effects.suspend_output = true;
            effects.yield_source = true;
            ownership.schedule(&mut effects, TimerKind::SettleCheck, RECONNECT_SETTLE_MS);
        } else if facts.scheduler_suspended {
            ownership.unsuspend(&mut effects, Unsuspend::Reset);
        }
        (ownership, effects)
    }

    pub fn end(presence: MediaPresence) -> OwnershipEffects {
        OwnershipEffects {
            session_reset: !presence.displaced(),
            ..OwnershipEffects::default()
        }
    }

    pub fn output_attached(presence: MediaPresence) -> OwnershipEffects {
        OwnershipEffects {
            suspend_output: presence.displaced(),
            ..OwnershipEffects::default()
        }
    }

    pub fn from_snapshot(state: OwnershipSnapshot) -> Self {
        Self { state }
    }

    pub fn snapshot(&self) -> OwnershipSnapshot {
        self.state
    }

    pub fn active(&self) -> bool {
        self.state.phase == OwnershipPhase::Active
    }

    pub fn step(
        &mut self,
        presence: &mut MediaPresence,
        event: OwnershipEvent,
        facts: OwnershipFacts,
    ) -> OwnershipEffects {
        let mut effects = OwnershipEffects::default();
        if !facts.scheduler_suspended {
            self.state.awaiting_unsuspend = false;
        }
        if self.active()
            && facts.scheduler_suspended
            && !self.state.awaiting_unsuspend
            && event != OwnershipEvent::UserResume
        {
            self.focus_lost(presence, facts, &mut effects);
        }
        match event {
            OwnershipEvent::FocusLost => {
                if self.active() {
                    self.focus_lost(presence, facts, &mut effects);
                }
            }
            OwnershipEvent::NowPlaying(fact) => self.now_playing(fact, facts, &mut effects),
            OwnershipEvent::MediaStreamStarted => match self.state.phase {
                OwnershipPhase::Held => self.begin_pausing(&mut effects),
                OwnershipPhase::ResumeCandidate => self.state.stream_started = true,
                _ => {}
            },
            OwnershipEvent::MediaStreamEnded => match self.state.phase {
                OwnershipPhase::Pausing
                | OwnershipPhase::Suspended { confirmed: false }
                | OwnershipPhase::ResumeCandidate => self.confirm(facts.now_ms),
                _ => {}
            },
            OwnershipEvent::Timer { kind, generation } => {
                if generation == self.state.generation {
                    self.timer(kind, presence, facts, &mut effects);
                }
            }
            OwnershipEvent::UserResume => {
                if !self.active() {
                    self.resume(presence, &mut effects);
                } else if facts.scheduler_suspended {
                    self.unsuspend(&mut effects, Unsuspend::Output);
                }
                effects.send_play = true;
            }
        }
        effects
    }

    fn schedule(&mut self, effects: &mut OwnershipEffects, kind: TimerKind, delay_ms: i64) {
        self.state.generation = self.state.generation.wrapping_add(1);
        effects.schedule = Some(TimerRequest {
            kind,
            delay_ms,
            generation: self.state.generation,
        });
    }

    fn unsuspend(&mut self, effects: &mut OwnershipEffects, how: Unsuspend) {
        self.state.awaiting_unsuspend = true;
        match how {
            Unsuspend::Output => effects.resume_output = true,
            Unsuspend::Reset => effects.session_reset = true,
        }
    }

    fn focus_lost(
        &mut self,
        presence: &mut MediaPresence,
        facts: OwnershipFacts,
        effects: &mut OwnershipEffects,
    ) {
        effects.yield_source = true;
        effects.send_pause = true;
        effects.presence_changed |= presence.apply(PresenceEvent::Displace);
        self.state.pause_sends = 1;
        self.state.awaiting_unsuspend = false;
        if self.state.last_playing == ObservedPlayback::Paused {
            self.confirm(facts.now_ms);
        } else {
            self.state.phase = OwnershipPhase::Pausing;
            self.schedule(effects, TimerKind::PauseTimeout, PAUSE_CONFIRM_MS);
        }
    }

    fn begin_pausing(&mut self, effects: &mut OwnershipEffects) {
        self.state.phase = OwnershipPhase::Pausing;
        self.state.pause_sends = 1;
        effects.send_pause = true;
        self.schedule(effects, TimerKind::PauseTimeout, PAUSE_CONFIRM_MS);
    }

    fn confirm(&mut self, now_ms: i64) {
        self.state.phase = OwnershipPhase::Suspended { confirmed: true };
        self.state.since_ms = now_ms;
    }

    fn resume(&mut self, presence: &mut MediaPresence, effects: &mut OwnershipEffects) {
        self.state.phase = OwnershipPhase::Active;
        self.state.pause_sends = 0;
        self.state.sustain_checks = 0;
        self.state.stream_started = false;
        self.unsuspend(effects, Unsuspend::Output);
        effects.reclaim = true;
        effects.presence_changed |= presence.apply(PresenceEvent::Resume);
    }

    fn now_playing(
        &mut self,
        fact: NowPlayingFact,
        facts: OwnershipFacts,
        effects: &mut OwnershipEffects,
    ) {
        let previous = self.state.last_playing;
        let key = track_key(&fact);
        let track_changed = key != self.state.track_key;
        self.state.last_playing = if fact.playing {
            ObservedPlayback::Playing
        } else {
            ObservedPlayback::Paused
        };
        self.state.last_elapsed_ms = fact.elapsed_ms;
        self.state.track_key = key;
        match self.state.phase {
            OwnershipPhase::Active => {}
            OwnershipPhase::Held => {
                if fact.playing {
                    self.begin_pausing(effects);
                }
            }
            OwnershipPhase::Pausing | OwnershipPhase::Suspended { confirmed: false } => {
                if !fact.playing {
                    self.confirm(facts.now_ms);
                }
            }
            OwnershipPhase::Suspended { confirmed: true } => {
                if !fact.playing {
                    self.state.since_ms = facts.now_ms;
                } else if previous == ObservedPlayback::Paused {
                    if facts.now_ms.saturating_sub(self.state.since_ms) < CONFIRM_REVOKE_MS {
                        self.state.phase = OwnershipPhase::Pausing;
                        self.schedule(effects, TimerKind::PauseTimeout, PAUSE_CONFIRM_MS);
                    } else {
                        self.state.phase = OwnershipPhase::ResumeCandidate;
                        self.state.since_ms = facts.now_ms;
                        self.state.elapsed_baseline_ms = fact.elapsed_ms;
                        self.state.sustain_checks = 0;
                        self.state.stream_started = false;
                        self.schedule(effects, TimerKind::SustainCheck, RESUME_SUSTAIN_MS);
                    }
                }
            }
            OwnershipPhase::ResumeCandidate => {
                if !fact.playing {
                    self.confirm(facts.now_ms);
                } else if track_changed {
                    self.state.elapsed_baseline_ms = fact.elapsed_ms;
                }
            }
        }
    }

    fn timer(
        &mut self,
        kind: TimerKind,
        presence: &mut MediaPresence,
        facts: OwnershipFacts,
        effects: &mut OwnershipEffects,
    ) {
        match (self.state.phase, kind) {
            (OwnershipPhase::Pausing, TimerKind::PauseTimeout) => {
                if self.state.pause_sends < MAX_PAUSE_SENDS {
                    self.state.pause_sends += 1;
                    effects.send_pause = true;
                    self.schedule(effects, TimerKind::PauseTimeout, PAUSE_CONFIRM_MS);
                } else {
                    self.state.phase = OwnershipPhase::Suspended { confirmed: false };
                }
            }
            (OwnershipPhase::ResumeCandidate, TimerKind::SustainCheck) => {
                let playing = self.state.last_playing == ObservedPlayback::Playing;
                let advanced = matches!(
                    (self.state.elapsed_baseline_ms, self.state.last_elapsed_ms),
                    (Some(from), Some(to)) if to.saturating_sub(from) >= ELAPSED_ADVANCE_MIN_MS
                );
                if playing && (advanced || self.state.stream_started) {
                    self.resume(presence, effects);
                } else if self.state.sustain_checks + 1 < MAX_SUSTAIN_CHECKS {
                    self.state.sustain_checks += 1;
                    self.schedule(effects, TimerKind::SustainCheck, RESUME_SUSTAIN_MS);
                } else if playing {
                    self.resume(presence, effects);
                } else {
                    self.confirm(facts.now_ms);
                }
            }
            (OwnershipPhase::Held, TimerKind::SettleCheck) => {
                if self.state.last_playing != ObservedPlayback::Playing {
                    self.confirm(facts.now_ms);
                    self.state.last_playing = ObservedPlayback::Paused;
                }
            }
            _ => {}
        }
    }
}

#[derive(Clone, Copy)]
enum Unsuspend {
    Output,
    Reset,
}

#[cfg(test)]
mod tests {
    use super::*;

    fn facts(now_ms: i64, scheduler_suspended: bool) -> OwnershipFacts {
        OwnershipFacts {
            scheduler_suspended,
            now_ms,
        }
    }

    fn playing(playing: bool, elapsed_ms: Option<i64>, title: &str) -> OwnershipEvent {
        OwnershipEvent::NowPlaying(NowPlayingFact {
            playing,
            elapsed_ms,
            title: Some(title.encode_utf16().collect()),
            album: None,
            artist: None,
        })
    }

    struct Session {
        ownership: MediaOwnership,
        presence: MediaPresence,
        now: i64,
        suspended: bool,
    }

    impl Session {
        fn start(presence: MediaPresence) -> (Self, OwnershipEffects) {
            let (ownership, effects) = MediaOwnership::start(presence, facts(1_000, false));
            (
                Self {
                    ownership,
                    presence,
                    now: 1_000,
                    suspended: presence.displaced(),
                },
                effects,
            )
        }
        fn active() -> Self {
            Self::start(MediaPresence::Present).0
        }
        fn step(&mut self, event: OwnershipEvent) -> OwnershipEffects {
            self.ownership
                .step(&mut self.presence, event, facts(self.now, self.suspended))
        }
        fn at(&mut self, now: i64, event: OwnershipEvent) -> OwnershipEffects {
            self.now = now;
            self.step(event)
        }
        fn fire(&mut self, effects: OwnershipEffects) -> OwnershipEffects {
            let timer = effects.schedule.expect("timer scheduled");
            self.now += timer.delay_ms;
            self.step(OwnershipEvent::Timer {
                kind: timer.kind,
                generation: timer.generation,
            })
        }
        fn phase(&self) -> OwnershipPhase {
            self.ownership.snapshot().phase
        }
        fn view(&self) -> OwnershipView {
            OwnershipView {
                ownership: Some(self.ownership),
                presence: self.presence,
            }
        }
        fn lose_focus_while_playing(&mut self) -> OwnershipEffects {
            self.step(playing(true, Some(0), "a"));
            self.suspended = true;
            self.step(OwnershipEvent::FocusLost)
        }
        fn confirm_pause(&mut self) {
            self.lose_focus_while_playing();
            self.at(self.now + 300, playing(false, Some(10_000), "a"));
            assert_eq!(self.phase(), OwnershipPhase::Suspended { confirmed: true });
        }
    }

    #[test]
    fn focus_lost_sends_pause_yields_and_displaces_once() {
        let mut session = Session::active();
        let effects = session.lose_focus_while_playing();
        assert!(effects.yield_source && effects.send_pause && effects.presence_changed);
        assert!(!effects.reclaim && !effects.resume_output && !effects.send_play);
        let timer = effects.schedule.unwrap();
        assert_eq!(
            (timer.kind, timer.delay_ms),
            (TimerKind::PauseTimeout, PAUSE_CONFIRM_MS)
        );
        assert_eq!(session.phase(), OwnershipPhase::Pausing);
        assert!(session.presence.displaced());
        assert!(!session.view().auto_play_allowed());
        assert_eq!(session.view().publication_hold(), PublicationHold::Hold);
    }

    #[test]
    fn focus_lost_while_already_paused_is_confirmed() {
        let mut session = Session::active();
        session.step(playing(false, Some(0), "a"));
        session.suspended = true;
        let effects = session.step(OwnershipEvent::FocusLost);
        assert!(effects.send_pause && effects.yield_source && effects.schedule.is_none());
        assert_eq!(
            session.phase(),
            OwnershipPhase::Suspended { confirmed: true }
        );
        assert_eq!(session.ownership.snapshot().pause_sends, 1);
    }

    #[test]
    fn repeated_focus_lost_adds_no_pause() {
        let mut session = Session::active();
        session.lose_focus_while_playing();
        for _ in 0..3 {
            assert_eq!(
                session.step(OwnershipEvent::FocusLost),
                OwnershipEffects::default()
            );
        }
        session.step(playing(false, None, "a"));
        assert_eq!(
            session.step(OwnershipEvent::FocusLost),
            OwnershipEffects::default()
        );
    }

    #[test]
    fn pause_retry_once_then_unconfirmed_suspends() {
        let mut session = Session::active();
        let first = session.lose_focus_while_playing();
        let retry = session.fire(first);
        assert!(retry.send_pause);
        let last = session.fire(retry);
        assert!(!last.send_pause && last.schedule.is_none());
        assert_eq!(
            session.phase(),
            OwnershipPhase::Suspended { confirmed: false }
        );
        assert_eq!(session.ownership.snapshot().pause_sends, MAX_PAUSE_SENDS);
    }

    #[test]
    fn stale_timer_generation_or_kind_changes_nothing() {
        let mut session = Session::active();
        let first = session.lose_focus_while_playing().schedule.unwrap();
        let before = session.ownership;
        assert_eq!(
            session.step(OwnershipEvent::Timer {
                kind: TimerKind::PauseTimeout,
                generation: first.generation - 1,
            }),
            OwnershipEffects::default()
        );
        assert_eq!(
            session.step(OwnershipEvent::Timer {
                kind: TimerKind::SustainCheck,
                generation: first.generation,
            }),
            OwnershipEffects::default()
        );
        assert_eq!(session.ownership, before);
    }

    #[test]
    fn flicker_revoke_keeps_pause_budget() {
        let mut session = Session::active();
        let first = session.lose_focus_while_playing();
        let retry = session.fire(first);
        assert!(retry.send_pause);
        session.at(session.now + 10, playing(false, None, "a"));
        let revoked = session.at(session.now + 50, playing(true, None, "b"));
        assert!(!revoked.send_pause);
        assert_eq!(session.phase(), OwnershipPhase::Pausing);
        let timeout = session.fire(revoked);
        assert!(!timeout.send_pause);
        assert_eq!(
            session.phase(),
            OwnershipPhase::Suspended { confirmed: false }
        );
    }

    #[test]
    fn stream_end_confirm_with_sustained_true_never_resumes() {
        let mut session = Session::active();
        session.lose_focus_while_playing();
        session.step(OwnershipEvent::MediaStreamEnded);
        assert_eq!(
            session.phase(),
            OwnershipPhase::Suspended { confirmed: true }
        );
        for _ in 0..5 {
            session.now += 1_000;
            assert_eq!(
                session.step(playing(true, Some(session.now), "a")),
                OwnershipEffects::default()
            );
        }
        assert_eq!(
            session.phase(),
            OwnershipPhase::Suspended { confirmed: true }
        );
    }

    #[test]
    fn resume_requires_real_edge_after_confirmation() {
        let mut session = Session::active();
        session.confirm_pause();
        let candidate = session.at(session.now + 500, playing(true, Some(10_000), "a"));
        assert_eq!(session.phase(), OwnershipPhase::ResumeCandidate);
        assert_eq!(candidate.schedule.unwrap().kind, TimerKind::SustainCheck);
        assert!(!candidate.resume_output && !candidate.reclaim);
        session.at(session.now + 600, playing(true, Some(10_700), "a"));
        let resumed = session.fire(candidate);
        assert!(resumed.resume_output && resumed.reclaim && resumed.presence_changed);
        assert!(!resumed.send_play && !resumed.send_pause);
        assert!(session.ownership.active() && !session.presence.displaced());
        assert_eq!(
            session.step(playing(true, Some(11_000), "a")),
            OwnershipEffects::default()
        );
    }

    #[test]
    fn sustain_resume_by_stream_start() {
        let mut session = Session::active();
        session.confirm_pause();
        let candidate = session.at(session.now + 500, playing(true, None, "a"));
        session.step(OwnershipEvent::MediaStreamStarted);
        assert!(session.fire(candidate).resume_output);
        assert!(session.ownership.active());
    }

    #[test]
    fn sustain_bounded_two_checks() {
        let mut session = Session::active();
        session.confirm_pause();
        let candidate = session.at(session.now + 500, playing(true, None, "a"));
        let second = session.fire(candidate);
        assert!(!second.resume_output);
        assert_eq!(second.schedule.unwrap().kind, TimerKind::SustainCheck);
        assert_eq!(session.ownership.snapshot().sustain_checks, 1);
        let resumed = session.fire(second);
        assert!(resumed.resume_output && resumed.reclaim);
        assert!(session.ownership.active());
    }

    #[test]
    fn candidate_false_or_stream_end_returns_suspended() {
        let mut session = Session::active();
        session.confirm_pause();
        let candidate = session.at(session.now + 500, playing(true, None, "a"));
        session.at(session.now + 100, playing(false, None, "a"));
        assert_eq!(
            session.phase(),
            OwnershipPhase::Suspended { confirmed: true }
        );
        assert_eq!(session.fire(candidate), OwnershipEffects::default());
        let again = session.at(session.now + 500, playing(true, None, "a"));
        session.step(OwnershipEvent::MediaStreamEnded);
        assert_eq!(
            session.phase(),
            OwnershipPhase::Suspended { confirmed: true }
        );
        assert_eq!(session.fire(again), OwnershipEffects::default());
    }

    #[test]
    fn track_change_rebaselines_elapsed() {
        let mut session = Session::active();
        session.confirm_pause();
        let candidate = session.at(session.now + 500, playing(true, Some(90_000), "a"));
        session.step(playing(true, Some(0), "b"));
        assert_eq!(session.ownership.snapshot().elapsed_baseline_ms, Some(0));
        session.step(playing(true, Some(200), "b"));
        let check = session.fire(candidate);
        assert!(!check.resume_output);
        assert_eq!(session.phase(), OwnershipPhase::ResumeCandidate);
    }

    #[test]
    fn unconfirmed_ignores_sustained_true_accepts_late_confirmation() {
        let mut session = Session::active();
        let first = session.lose_focus_while_playing();
        let retry = session.fire(first);
        session.fire(retry);
        assert_eq!(
            session.step(playing(true, None, "a")),
            OwnershipEffects::default()
        );
        assert_eq!(
            session.phase(),
            OwnershipPhase::Suspended { confirmed: false }
        );
        session.step(playing(false, None, "a"));
        assert_eq!(
            session.phase(),
            OwnershipPhase::Suspended { confirmed: true }
        );
        let mut late = Session::active();
        let first = late.lose_focus_while_playing();
        let retry = late.fire(first);
        late.fire(retry);
        late.step(OwnershipEvent::MediaStreamEnded);
        assert_eq!(late.phase(), OwnershipPhase::Suspended { confirmed: true });
    }

    #[test]
    fn user_resume_from_every_non_active_state_plays() {
        let mut held = Session::start(MediaPresence::Displaced).0;
        let mut pausing = Session::active();
        pausing.lose_focus_while_playing();
        let mut confirmed = Session::active();
        confirmed.confirm_pause();
        let mut unconfirmed = Session::active();
        let first = unconfirmed.lose_focus_while_playing();
        let retry = unconfirmed.fire(first);
        unconfirmed.fire(retry);
        let mut candidate = Session::active();
        candidate.confirm_pause();
        candidate.at(candidate.now + 500, playing(true, None, "a"));
        for session in [
            &mut held,
            &mut pausing,
            &mut confirmed,
            &mut unconfirmed,
            &mut candidate,
        ] {
            assert!(session.view().held());
            let effects = session.step(OwnershipEvent::UserResume);
            assert!(effects.resume_output && effects.reclaim && effects.send_play);
            assert!(!effects.send_pause && !effects.yield_source);
            assert!(session.ownership.active());
            assert!(!session.presence.displaced() && !session.view().held());
            assert_eq!(session.ownership.snapshot().pause_sends, 0);
            assert_eq!(
                session.step(playing(true, None, "a")),
                OwnershipEffects::default()
            );
        }
    }

    #[test]
    fn user_resume_in_active_with_suspended_scheduler_resumes_output() {
        let mut session = Session::active();
        session.suspended = true;
        let effects = session.step(OwnershipEvent::UserResume);
        assert_eq!(
            effects,
            OwnershipEffects {
                send_play: true,
                resume_output: true,
                ..OwnershipEffects::default()
            }
        );
        assert!(session.ownership.active() && !session.presence.displaced());
        assert_eq!(
            session.step(playing(true, None, "a")),
            OwnershipEffects::default()
        );
        let plain = Session::active().step(OwnershipEvent::UserResume);
        assert_eq!(
            plain,
            OwnershipEffects {
                send_play: true,
                ..OwnershipEffects::default()
            }
        );
    }

    #[test]
    fn active_idle_has_no_timeout() {
        let mut session = Session::active();
        session.step(playing(true, Some(0), "a"));
        session.step(playing(false, Some(10), "a"));
        session.step(OwnershipEvent::MediaStreamEnded);
        for kind in [
            TimerKind::PauseTimeout,
            TimerKind::SustainCheck,
            TimerKind::SettleCheck,
        ] {
            let effects = session.at(
                session.now + 3_600_000,
                OwnershipEvent::Timer {
                    kind,
                    generation: session.ownership.snapshot().generation,
                },
            );
            assert_eq!(effects, OwnershipEffects::default());
        }
        assert!(session.ownership.active());
    }

    #[test]
    fn scheduler_suspended_fact_in_active_acts_as_focus_lost() {
        let mut session = Session::active();
        session.step(playing(true, None, "a"));
        session.suspended = true;
        let effects = session.step(OwnershipEvent::MediaStreamStarted);
        assert!(effects.send_pause && effects.yield_source);
        assert_eq!(session.phase(), OwnershipPhase::Pausing);
        assert!(session.presence.displaced());
    }

    #[test]
    fn awaiting_unsuspend_lasts_until_the_scheduler_reports_full() {
        let mut session = Session::active();
        session.confirm_pause();
        session.step(OwnershipEvent::UserResume);
        assert_eq!(
            session.step(playing(true, None, "a")),
            OwnershipEffects::default()
        );
        session.suspended = false;
        session.step(playing(true, None, "a"));
        session.suspended = true;
        assert!(session.step(playing(true, None, "a")).send_pause);
    }

    #[test]
    fn first_observation_is_baseline() {
        let mut session = Session::active();
        assert_eq!(
            session.ownership.snapshot().last_playing,
            ObservedPlayback::Unknown
        );
        assert_eq!(
            session.step(playing(true, Some(5), "a")),
            OwnershipEffects::default()
        );
        assert_eq!(
            session.ownership.snapshot().last_playing,
            ObservedPlayback::Playing
        );
        assert_eq!(
            session.step(playing(false, Some(5), "a")),
            OwnershipEffects::default()
        );
    }

    #[test]
    fn present_session_start_with_suspended_scheduler_resets_and_ignores_the_stale_fact() {
        let mut presence = MediaPresence::Present;
        let (mut ownership, effects) = MediaOwnership::start(presence, facts(7, true));
        assert!(ownership.active());
        assert_eq!(
            effects,
            OwnershipEffects {
                session_reset: true,
                ..OwnershipEffects::default()
            }
        );
        assert_eq!(
            ownership.step(&mut presence, playing(true, None, "a"), facts(8, true)),
            OwnershipEffects::default()
        );
        assert!(ownership.active() && !presence.displaced());
        let (_, clean) = MediaOwnership::start(MediaPresence::Present, facts(7, false));
        assert_eq!(clean, OwnershipEffects::default());
    }

    #[test]
    fn displaced_session_start_holds_and_suspends_output() {
        let (session, effects) = Session::start(MediaPresence::Displaced);
        assert_eq!(session.phase(), OwnershipPhase::Held);
        assert!(effects.suspend_output && effects.yield_source);
        assert!(!effects.send_pause && !effects.session_reset && !effects.presence_changed);
        let timer = effects.schedule.unwrap();
        assert_eq!(
            (timer.kind, timer.delay_ms),
            (TimerKind::SettleCheck, RECONNECT_SETTLE_MS)
        );
        assert!(!session.view().auto_play_allowed());
        assert!(session.view().yielded(false));
        assert_eq!(session.view().publication_hold(), PublicationHold::Hold);
    }

    #[test]
    fn held_auto_resume_is_paused_then_requires_real_edge() {
        let (mut session, start) = Session::start(MediaPresence::Displaced);
        let paused = session.at(1_500, playing(true, Some(0), "a"));
        assert!(paused.send_pause && !paused.yield_source && !paused.resume_output);
        assert_eq!(session.phase(), OwnershipPhase::Pausing);
        assert_eq!(session.fire(start), OwnershipEffects::default());
        session.at(1_800, playing(false, Some(300), "a"));
        assert_eq!(
            session.phase(),
            OwnershipPhase::Suspended { confirmed: true }
        );
        session.at(4_000, playing(true, Some(300), "a"));
        assert_eq!(session.phase(), OwnershipPhase::ResumeCandidate);
        let mut stream = Session::start(MediaPresence::Displaced).0;
        assert!(stream.step(OwnershipEvent::MediaStreamStarted).send_pause);
        assert_eq!(stream.phase(), OwnershipPhase::Pausing);
    }

    #[test]
    fn held_settle_without_playing_confirms() {
        let (mut session, start) = Session::start(MediaPresence::Displaced);
        assert_eq!(session.fire(start), OwnershipEffects::default());
        assert_eq!(
            session.phase(),
            OwnershipPhase::Suspended { confirmed: true }
        );
        assert_eq!(
            session.ownership.snapshot().last_playing,
            ObservedPlayback::Paused
        );
        session.at(session.now + 200, playing(true, None, "a"));
        assert_eq!(session.phase(), OwnershipPhase::ResumeCandidate);
    }

    #[test]
    fn held_default_false_first_frame_is_not_confirmation() {
        let (mut session, start) = Session::start(MediaPresence::Displaced);
        assert_eq!(
            session.at(1_100, playing(false, None, "a")),
            OwnershipEffects::default()
        );
        assert_eq!(session.phase(), OwnershipPhase::Held);
        assert!(session.at(1_200, playing(true, None, "a")).send_pause);
        assert_eq!(session.phase(), OwnershipPhase::Pausing);
        assert_eq!(session.fire(start), OwnershipEffects::default());
    }

    #[test]
    fn user_resume_from_held_reclaims_and_plays() {
        let (mut session, start) = Session::start(MediaPresence::Displaced);
        let effects = session.step(OwnershipEvent::UserResume);
        assert!(effects.resume_output && effects.reclaim && effects.send_play);
        assert!(effects.presence_changed && session.ownership.active());
        assert_eq!(session.fire(start), OwnershipEffects::default());
        assert!(session.view().auto_play_allowed());
    }

    #[test]
    fn session_end_resets_only_a_present_scheduler() {
        assert_eq!(
            MediaOwnership::end(MediaPresence::Present),
            OwnershipEffects {
                session_reset: true,
                ..OwnershipEffects::default()
            }
        );
        assert_eq!(
            MediaOwnership::end(MediaPresence::Displaced),
            OwnershipEffects::default()
        );
    }

    #[test]
    fn a_new_output_starts_suspended_only_while_displaced() {
        assert_eq!(
            MediaOwnership::output_attached(MediaPresence::Present),
            OwnershipEffects::default()
        );
        assert_eq!(
            MediaOwnership::output_attached(MediaPresence::Displaced),
            OwnershipEffects {
                suspend_output: true,
                ..OwnershipEffects::default()
            }
        );
    }

    #[test]
    fn displacement_survives_session_end_and_holds_the_next_session() {
        let mut session = Session::active();
        session.lose_focus_while_playing();
        let presence = session.presence;
        assert!(presence.displaced());
        assert!(!MediaOwnership::end(presence).session_reset);
        let (next, effects) = MediaOwnership::start(presence, facts(9, true));
        assert_eq!(next.snapshot().phase, OwnershipPhase::Held);
        assert!(effects.suspend_output && !effects.session_reset);
    }

    #[test]
    fn view_without_ownership_follows_presence() {
        let present = OwnershipView {
            ownership: None,
            presence: MediaPresence::Present,
        };
        assert!(!present.held() && present.auto_play_allowed());
        assert_eq!(present.publication_hold(), PublicationHold::Normal);
        assert!(!present.yielded(false) && present.yielded(true));
        let displaced = OwnershipView {
            ownership: None,
            presence: MediaPresence::Displaced,
        };
        assert!(displaced.held() && !displaced.auto_play_allowed());
        assert_eq!(displaced.publication_hold(), PublicationHold::Hold);
    }
}
