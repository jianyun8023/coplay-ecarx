pub const STABLE_SESSION_MILLIS: i64 = 60_000;

fn retry_delay(attempts: i32, tunnel: bool) -> i64 {
    if tunnel {
        return 15_000;
    }
    2_000i64
        .wrapping_mul(1i64.wrapping_shl(attempts.min(4) as u32))
        .min(30_000)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum StartupFailure {
    HotspotNotReady,
    FirstTcpTimeout,
    HotspotConfiguration,
    BluetoothUnusable,
    WifiDirectBesideHotspot,
}
#[derive(Clone, Copy, Debug, Default)]
pub struct FailureFacts {
    pub usb_pairing: bool,
    pub wifi_reset: bool,
    pub retry_forbidden: bool,
    pub wireless_unavailable: bool,
    pub startup: Option<StartupFailure>,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RecoveryAction {
    Retry,
    StartupRetry,
    StartupStop,
    UserAction,
    WifiReset,
    UsbPairing,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RecoveryDecision {
    pub action: RecoveryAction,
    pub requires_user_action: bool,
}
pub fn recovery_decision(facts: FailureFacts) -> RecoveryDecision {
    let action = if facts.usb_pairing {
        RecoveryAction::UsbPairing
    } else if facts.wifi_reset {
        RecoveryAction::WifiReset
    } else if facts.retry_forbidden || facts.wireless_unavailable {
        RecoveryAction::UserAction
    } else {
        match facts.startup {
            Some(StartupFailure::HotspotNotReady | StartupFailure::FirstTcpTimeout) => {
                RecoveryAction::StartupRetry
            }
            Some(_) => RecoveryAction::StartupStop,
            None => RecoveryAction::Retry,
        }
    };
    RecoveryDecision {
        action,
        requires_user_action: facts.usb_pairing
            || facts.retry_forbidden
            || facts.wireless_unavailable,
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RetryResult {
    Startup,
    Tunnel,
    Ordinary,
    Exhausted,
}
#[derive(Clone, Copy, Debug)]
pub enum RetryEvent {
    ScheduleStartup,
    ScheduleTunnel,
    ScheduleOrdinary,
    ResetAttempts,
    ResetStartup,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RetrySnapshot {
    pub attempts: i32,
    pub startup_retries: u8,
    pub result: RetryResult,
}
pub struct RetryState {
    snapshot: RetrySnapshot,
}
impl RetryState {
    pub fn from_snapshot(snapshot: RetrySnapshot) -> Self {
        Self { snapshot }
    }
    pub fn snapshot(&self) -> RetrySnapshot {
        self.snapshot
    }
    pub fn apply(&mut self, event: RetryEvent) {
        let state = &mut self.snapshot;
        state.result = match event {
            RetryEvent::ScheduleStartup if state.startup_retries >= 5 => RetryResult::Exhausted,
            RetryEvent::ScheduleStartup => {
                state.attempts = state.attempts.wrapping_add(1);
                state.startup_retries += 1;
                RetryResult::Startup
            }
            RetryEvent::ScheduleTunnel | RetryEvent::ScheduleOrdinary => {
                state.attempts = state.attempts.wrapping_add(1);
                if matches!(event, RetryEvent::ScheduleTunnel) {
                    RetryResult::Tunnel
                } else {
                    RetryResult::Ordinary
                }
            }
            RetryEvent::ResetAttempts => {
                state.attempts = 0;
                RetryResult::Startup
            }
            RetryEvent::ResetStartup => {
                state.startup_retries = 0;
                RetryResult::Startup
            }
        };
    }
    pub fn delay_millis(&self) -> Option<i64> {
        match self.snapshot.result {
            RetryResult::Startup => Some(retry_delay(
                i32::from(self.snapshot.startup_retries) - 1,
                false,
            )),
            RetryResult::Tunnel => Some(retry_delay(self.snapshot.attempts.wrapping_sub(1), true)),
            RetryResult::Ordinary => {
                Some(retry_delay(self.snapshot.attempts.wrapping_sub(1), false))
            }
            RetryResult::Exhausted => None,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ControlSnapshot {
    pub reports: u32,
    pub lost: bool,
}
#[derive(Clone, Copy, Debug)]
pub enum ControlEvent {
    Running,
    Lost,
}
pub struct ControlRecovery {
    snapshot: ControlSnapshot,
}
impl ControlRecovery {
    pub fn from_snapshot(snapshot: ControlSnapshot) -> Self {
        Self { snapshot }
    }
    pub fn snapshot(&self) -> ControlSnapshot {
        self.snapshot
    }
    pub fn apply(&mut self, event: ControlEvent) {
        match event {
            ControlEvent::Running => {
                self.snapshot.reports = self.snapshot.reports.wrapping_add(1);
                self.snapshot.lost = false;
            }
            ControlEvent::Lost => self.snapshot.lost = true,
        }
    }
    pub fn recovered_since(&self, snapshot: ControlSnapshot) -> bool {
        self.snapshot.reports != snapshot.reports && !self.snapshot.lost
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct MenuFailureDecision {
    pub replace: bool,
    pub stop: bool,
}
pub fn retain_menu_failure(existing_manual: bool, incoming_manual: bool) -> MenuFailureDecision {
    MenuFailureDecision {
        replace: !existing_manual,
        stop: incoming_manual,
    }
}
#[derive(Clone, Copy, Debug, Default)]
pub struct MenuExitFacts {
    pub has_failure: bool,
    pub startup: bool,
    pub manual: bool,
    pub wifi_reset: bool,
    pub reconnect: bool,
    pub wireless: bool,
    pub handshake: bool,
    pub recovery_pending: bool,
    pub has_controller: bool,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MenuExit {
    ReplayFailure,
    HandshakeInProgress,
    Restart,
    StartIfReady,
}
pub fn select_menu_exit(facts: MenuExitFacts) -> MenuExit {
    if facts.has_failure
        && (((facts.startup || facts.manual) && !facts.reconnect)
            || (facts.wifi_reset && (!facts.reconnect || facts.wireless)))
    {
        MenuExit::ReplayFailure
    } else if facts.handshake {
        MenuExit::HandshakeInProgress
    } else if (facts.reconnect || facts.recovery_pending) && facts.has_controller {
        MenuExit::Restart
    } else {
        MenuExit::StartIfReady
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RetainedHandshake {
    None,
    Retained,
    Consumed,
}
#[derive(Clone, Copy, Debug)]
pub enum HandshakeEvent {
    Keep,
    Foreground,
    Failed,
}
impl RetainedHandshake {
    pub fn apply(self, event: HandshakeEvent) -> Self {
        match event {
            HandshakeEvent::Keep => Self::Retained,
            HandshakeEvent::Foreground => Self::None,
            HandshakeEvent::Failed if self == Self::Retained => Self::Consumed,
            HandshakeEvent::Failed => Self::None,
        }
    }
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct FailureSnapshot {
    pub startup_generation: i32,
    pub stopped: bool,
    pub duplicate: bool,
}
#[derive(Clone, Copy, Debug)]
pub enum FailureEvent {
    Stop,
    Resume,
    Startup(i32),
    ClearDuplicate,
}
pub struct FailureState {
    snapshot: FailureSnapshot,
}
impl FailureState {
    pub fn from_snapshot(snapshot: FailureSnapshot) -> Self {
        Self { snapshot }
    }
    pub fn snapshot(&self) -> FailureSnapshot {
        self.snapshot
    }
    pub fn apply(&mut self, event: FailureEvent) {
        self.snapshot.duplicate = false;
        match event {
            FailureEvent::Stop => self.snapshot.stopped = true,
            FailureEvent::Resume => self.snapshot.stopped = false,
            FailureEvent::Startup(generation) => {
                self.snapshot.duplicate = self.snapshot.startup_generation == generation;
                self.snapshot.startup_generation = generation;
            }
            FailureEvent::ClearDuplicate => {}
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub enum UsbStopEvent {
    Stop(i32),
    Clear,
}
pub fn update_usb_stop(stopped: &mut Option<i32>, event: UsbStopEvent) {
    *stopped = match event {
        UsbStopEvent::Stop(generation) => Some(generation),
        UsbStopEvent::Clear => None,
    };
}
pub fn usb_stopped_matches(stopped: Option<i32>, generation: i32) -> bool {
    stopped == Some(generation)
}
#[derive(Clone, Copy, Debug)]
pub struct UsbTakeoverFacts {
    pub saved_wireless: bool,
    pub wireless_setup_present: bool,
    pub auto_takeover: bool,
    pub default_mode_usb: bool,
}
pub fn should_take_over_usb(facts: UsbTakeoverFacts) -> bool {
    facts.auto_takeover
        || facts.default_mode_usb
        || !facts.saved_wireless
        || !facts.wireless_setup_present
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum UsbState {
    Idle,
    Reenumerating,
}
#[derive(Clone, Copy, Debug)]
pub enum UsbEvent {
    Waiting,
    Running,
    Failed,
    Disconnected,
}
impl UsbState {
    pub fn apply(self, event: UsbEvent) -> Self {
        match event {
            UsbEvent::Waiting => Self::Reenumerating,
            _ => Self::Idle,
        }
    }
    pub fn delay_millis(self, takeover: bool) -> Option<i64> {
        takeover.then_some(if self == Self::Reenumerating {
            10_000
        } else {
            2_000
        })
    }
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum UsbFallback {
    Defer,
    Stop,
    Start,
    Restart,
}
pub fn select_usb_fallback(menu: bool, saved_wireless: bool, has_controller: bool) -> UsbFallback {
    if menu {
        UsbFallback::Defer
    } else if !saved_wireless {
        UsbFallback::Stop
    } else if has_controller {
        UsbFallback::Restart
    } else {
        UsbFallback::Start
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ordinary_retries_keep_backoff_without_an_attempt_limit() {
        assert_eq!(
            (0..7).map(|n| retry_delay(n, false)).collect::<Vec<_>>(),
            vec![2_000, 4_000, 8_000, 16_000, 30_000, 30_000, 30_000]
        );
        assert_eq!(retry_delay(i32::MAX, false), 30_000);
        for n in [0, 1, 4, 100] {
            assert_eq!(retry_delay(n, true), 15_000);
        }
    }
}
