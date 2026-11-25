//! Startup watchdog state and timer decisions. Kotlin owns scheduled/cancel callbacks and clocks.

const WORDS: usize = 10;
const CANCEL: i64 = 1;
const ARM: i64 = 2;
const TIMEOUT: i64 = 4;
const HOLD: i64 = 8;
const PROGRESS: i64 = 16;
const DUPLICATE: i64 = 32;
const ACCEPTED: i64 = 64;
const LOG_SUCCESS: i64 = 128;
const FIRST_ACCEPT: i64 = 512;
const FINISHED: i64 = 1;
const ARMED: i64 = 2;
const REARMED: i64 = 4;
const HELD: i64 = 8;
const SUCCESS: i64 = 16;
type RawEffect = [i64; 7];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind {
    WiredStart,
    FirstTcp,
    Bootstrap,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Phase {
    RfcommConnected,
    CsmEstablished,
    MfiAuthenticated,
    WirelessCarplayAvailable,
    TransportIdentified,
    StartSessionSent,
    TunnelEstablished,
}
impl Phase {
    fn from_index(value: i64) -> Option<Self> {
        match value {
            0 => Some(Self::RfcommConnected),
            1 => Some(Self::CsmEstablished),
            2 => Some(Self::MfiAuthenticated),
            3 => Some(Self::WirelessCarplayAvailable),
            4 => Some(Self::TransportIdentified),
            5 => Some(Self::StartSessionSent),
            6 => Some(Self::TunnelEstablished),
            _ => None,
        }
    }
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct WatchdogSnapshot {
    pub kind: Kind,
    pub finished: bool,
    pub armed: bool,
    pub rearmed: bool,
    pub held: bool,
    pub success: bool,
    pub generation: i32,
    pub reached: Option<Phase>,
    pub checkpoint_at_nanos: i64,
    pub start_sent: bool,
    pub start_sent_at_nanos: i64,
    pub accepted: bool,
    pub accepted_at_nanos: i64,
    pub timeout_millis: i64,
}
#[derive(Clone, Copy, Debug)]
pub enum Event {
    FirstStart,
    BeginSecondRequest,
    Finish,
    CheckTimer { generation: i32 },
    ResolveTimer { can_send_second_request: bool },
    Checkpoint { phase: Phase, at_nanos: i64 },
    BootstrapTimer { generation: i32 },
    StartSent { at_nanos: i64 },
    ArmFirstTcp,
    Accepted { at_nanos: i64, current: bool },
    BeginSuccess,
    CommitSuccess,
    FirstTcpTimer,
    ScheduleCheckpoint { phase: Phase },
    Rearm,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TimerDecision {
    Ignore,
    Expire,
    CheckSecondRequest,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Arm {
    pub delay_millis: i64,
    pub generation: i32,
}
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Effect {
    pub cancel: bool,
    pub arm: Option<Arm>,
    pub timeout: bool,
    pub hold: bool,
    pub progress: bool,
    pub duplicate: bool,
    pub accepted: bool,
    pub log_success: bool,
    pub first_accept: bool,
    pub timer_check: Option<TimerDecision>,
    pub elapsed_millis: i64,
    pub reached: Option<Phase>,
    pub missing: Option<Phase>,
    pub at_nanos: i64,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum StartAgain {
    Wait,
    Send,
    Stop,
}

pub struct Watchdog {
    words: [i64; WORDS],
}
impl Watchdog {
    pub fn new(kind: Kind, now: i64, timeout: i64) -> Self {
        Self {
            words: [kind as i64, 0, 0, -1, now, 0, 0, 0, 0, timeout],
        }
    }
    pub fn snapshot(&self) -> WatchdogSnapshot {
        WatchdogSnapshot {
            kind: match self.words[0] {
                1 => Kind::FirstTcp,
                2 => Kind::Bootstrap,
                _ => Kind::WiredStart,
            },
            finished: self.has(FINISHED),
            armed: self.has(ARMED),
            rearmed: self.has(REARMED),
            held: self.has(HELD),
            success: self.has(SUCCESS),
            generation: self.words[2] as i32,
            reached: Phase::from_index(self.words[3]),
            checkpoint_at_nanos: self.words[4],
            start_sent: self.words[5] != 0,
            start_sent_at_nanos: self.words[6],
            accepted: self.words[7] != 0,
            accepted_at_nanos: self.words[8],
            timeout_millis: self.words[9],
        }
    }
    pub fn from_snapshot(snapshot: WatchdogSnapshot) -> Self {
        Self {
            words: [
                snapshot.kind as i64,
                snapshot.finished as i64
                    | ((snapshot.armed as i64) << 1)
                    | ((snapshot.rearmed as i64) << 2)
                    | ((snapshot.held as i64) << 3)
                    | ((snapshot.success as i64) << 4),
                snapshot.generation as i64,
                snapshot.reached.map(|phase| phase as i64).unwrap_or(-1),
                snapshot.checkpoint_at_nanos,
                snapshot.start_sent as i64,
                snapshot.start_sent_at_nanos,
                snapshot.accepted as i64,
                snapshot.accepted_at_nanos,
                snapshot.timeout_millis,
            ],
        }
    }
    pub fn finished(&self) -> bool {
        self.has(FINISHED)
    }
    pub fn apply(&mut self, event: Event) -> Effect {
        let (code, value, time, condition) = match event {
            Event::FirstStart => (1, 0, 0, false),
            Event::BeginSecondRequest => (2, 0, 0, false),
            Event::Finish => (3, 0, 0, false),
            Event::CheckTimer { generation } => (4, generation, 0, false),
            Event::ResolveTimer {
                can_send_second_request,
            } => (5, 0, 0, can_send_second_request),
            Event::Checkpoint { phase, at_nanos } => (6, phase as i32, at_nanos, false),
            Event::BootstrapTimer { generation } => (7, generation, 0, false),
            Event::StartSent { at_nanos } => (8, 0, at_nanos, false),
            Event::ArmFirstTcp => (9, 0, 0, false),
            Event::Accepted { at_nanos, current } => (10, 0, at_nanos, current),
            Event::BeginSuccess => (11, 0, 0, false),
            Event::CommitSuccess => (12, 0, 0, false),
            Event::FirstTcpTimer => (13, 0, 0, false),
            Event::ScheduleCheckpoint { phase } => (14, phase as i32, 0, false),
            Event::Rearm => (15, 0, 0, false),
        };
        let raw = self.event(code, value, time, condition);
        if matches!(event, Event::CheckTimer { .. }) {
            return Effect {
                timer_check: Some(match raw[0] {
                    1 => TimerDecision::Expire,
                    2 => TimerDecision::CheckSecondRequest,
                    _ => TimerDecision::Ignore,
                }),
                ..Effect::default()
            };
        }
        let flags = raw[0];
        Effect {
            cancel: flags & CANCEL != 0,
            arm: (flags & ARM != 0).then_some(Arm {
                delay_millis: raw[1],
                generation: raw[2] as i32,
            }),
            timeout: flags & TIMEOUT != 0,
            hold: flags & HOLD != 0,
            progress: flags & PROGRESS != 0,
            duplicate: flags & DUPLICATE != 0,
            accepted: flags & ACCEPTED != 0,
            log_success: flags & LOG_SUCCESS != 0,
            first_accept: flags & FIRST_ACCEPT != 0,
            timer_check: None,
            elapsed_millis: raw[3],
            reached: if flags != 0
                && matches!(
                    event,
                    Event::Checkpoint { .. } | Event::BootstrapTimer { .. }
                ) {
                Phase::from_index(raw[4])
            } else {
                None
            },
            missing: if flags & TIMEOUT != 0 && matches!(event, Event::BootstrapTimer { .. }) {
                Phase::from_index(raw[5])
            } else {
                None
            },
            at_nanos: raw[6],
        }
    }
    fn has(&self, flag: i64) -> bool {
        self.words[1] & flag != 0
    }
    fn arm(&mut self, delay: i64, flags: i64) -> RawEffect {
        self.words[2] = (self.words[2] as i32).wrapping_add(1) as i64;
        [flags | ARM, delay, self.words[2], 0, 0, 0, 0]
    }
    fn event(&mut self, event: i32, value: i32, time: i64, condition: bool) -> RawEffect {
        match event {
            1 => {
                // Wired first StartSession.
                if self.has(ARMED | FINISHED) {
                    return [0; 7];
                }
                self.words[1] |= ARMED;
                self.arm(self.words[9], 0)
            }
            2 => {
                // Begin the once-only second request, before cancelling its predecessor.
                if !self.has(ARMED) || self.has(FINISHED | REARMED) {
                    return [0; 7];
                }
                self.words[1] |= REARMED;
                [CANCEL | ACCEPTED, 0, 0, 0, 0, 0, 0]
            }
            3 => {
                if self.has(FINISHED) {
                    return [0; 7];
                }
                self.words[1] |= FINISHED;
                [CANCEL | ACCEPTED, 0, 0, 0, 0, 0, 0]
            }
            4 => {
                // Only an eligible timer may sample the platform's second-request predicate.
                let decision = if self.has(FINISHED) || self.words[2] as i32 != value {
                    0
                } else if !self.has(HELD | REARMED) {
                    2
                } else {
                    1
                };
                [decision, 0, 0, 0, 0, 0, 0]
            }
            5 => {
                if condition {
                    self.words[1] |= HELD;
                    self.arm(45_000i64.wrapping_sub(self.words[9]), HOLD)
                } else {
                    self.words[1] |= FINISHED;
                    [TIMEOUT, 0, 0, 0, 0, 0, 0]
                }
            }
            6 => {
                // Bootstrap checkpoint commit precedes the platform log callback.
                if self.has(FINISHED) {
                    return [0; 7];
                }
                let highest = self.words[3];
                if highest >= value as i64 {
                    return [DUPLICATE, 0, 0, 0, highest, 0, 0];
                }
                let elapsed = elapsed(self.words[4], time);
                self.words[3] = value as i64;
                self.words[4] = time;
                [PROGRESS, 0, 0, elapsed, value as i64, 0, 0]
            }
            7 => {
                // Capture the stall and finish before sampling the injected clock.
                let reached = self.words[3];
                if self.has(FINISHED) || self.words[2] as i32 != value || !(0..6).contains(&reached)
                {
                    return [0; 7];
                }
                self.words[1] |= FINISHED;
                [TIMEOUT, 0, 0, 0, reached, reached + 1, self.words[4]]
            }
            8 => {
                if self.has(FINISHED) || self.words[5] != 0 {
                    return [0; 7];
                }
                self.words[5] = 1;
                self.words[6] = time;
                [PROGRESS, 0, 0, 0, 0, 0, time]
            }
            9 => {
                // Called after the StartSession log; acceptance may already have won there.
                if self.has(SUCCESS) || self.words[7] != 0 {
                    return [0; 7];
                }
                [ARM, self.words[9], 0, 0, 0, 0, self.words[6]]
            }
            10 => {
                if self.has(FINISHED) || !condition {
                    return [0; 7];
                }
                let first = self.words[7] == 0;
                if first {
                    self.words[7] = 1;
                    self.words[8] = time;
                }
                [
                    CANCEL | ACCEPTED | if first { FIRST_ACCEPT } else { 0 },
                    0,
                    0,
                    0,
                    0,
                    0,
                    time,
                ]
            }
            11 => {
                if self.has(FINISHED) {
                    return [0; 7];
                }
                [
                    ACCEPTED | if !self.has(SUCCESS) { LOG_SUCCESS } else { 0 },
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                ]
            }
            12 => {
                self.words[1] |= SUCCESS;
                [CANCEL | ACCEPTED, 0, 0, 0, 0, 0, 0]
            }
            13 => {
                if self.has(FINISHED | SUCCESS) || self.words[7] != 0 || self.words[5] == 0 {
                    return [0; 7];
                }
                self.words[1] |= FINISHED;
                [TIMEOUT, 0, 0, 0, 0, 0, self.words[6]]
            }
            14 => {
                // Bootstrap timer policy runs after its log, preserving callback/reentry order.
                match value {
                    6 => {
                        self.words[1] |= FINISHED;
                        [CANCEL, 0, 0, 0, 0, 0, 0]
                    }
                    5 => {
                        self.words[2] = (self.words[2] as i32).wrapping_add(1) as i64;
                        [CANCEL, 0, 0, 0, 0, 0, 0]
                    }
                    _ => {
                        let delay = budget(value + 1);
                        if delay <= 0 {
                            [0; 7]
                        } else {
                            self.arm(delay, CANCEL)
                        }
                    }
                }
            }
            15 => self.arm(self.words[9], 0),
            _ => [0; 7],
        }
    }
}

pub(crate) fn budget(missing: i32) -> i64 {
    match missing {
        1 => 45_000,
        2 => 30_000,
        3 => 65_000,
        4 | 5 => 45_000,
        _ => 0,
    }
}
pub fn elapsed(start: i64, now: i64) -> i64 {
    now.wrapping_sub(start).max(0) / 1_000_000
}
pub fn remaining(timeout: i64, start: i64, now: i64) -> i64 {
    timeout
        .wrapping_sub(now.wrapping_sub(start) / 1_000_000)
        .max(0)
}

pub fn start_again(
    now: i64,
    start: i64,
    opened: Option<i64>,
    active: bool,
    connection_attempt: bool,
) -> StartAgain {
    if active || connection_attempt {
        return StartAgain::Stop;
    }
    let Some(opened) = opened else {
        return StartAgain::Wait;
    };
    if opened.wrapping_sub(start) < 0 {
        StartAgain::Stop
    } else if now.wrapping_sub(opened) < 2_000_000_000 {
        StartAgain::Wait
    } else {
        StartAgain::Send
    }
}

pub fn phase_budget(missing: Phase) -> i64 {
    budget(missing as i32)
}

#[cfg(test)]
mod budget_tests {
    use super::budget;

    /// The single source of truth the Kotlin `Iap2BootstrapPolicy` reads for its phase budgets.
    #[test]
    fn bootstrap_budget_table_matches_the_published_phase_limits() {
        assert_eq!(budget(1), 45_000);
        assert_eq!(budget(2), 30_000);
        assert_eq!(budget(3), 65_000);
        assert_eq!(budget(4), 45_000);
        assert_eq!(budget(5), 45_000);
        assert_eq!(budget(0), 0);
        assert_eq!(budget(6), 0);
    }
}
