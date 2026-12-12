pub mod dashboard;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Phase {
    Initial,
    Mfi,
    Wireless,
    Iphone,
    Reenumeration,
    DataPaths,
    WiredControl,
}

#[derive(Clone, Copy, Debug)]
pub enum Event {
    BeginMfi,
    BeginIphone,
    BeginWireless,
    BeginClose,
    BeginReenumeration,
    BeginDataPaths,
    BeginWiredControl { run: i64 },
    ResetIphoneDiscovery,
    ResetPermissionClaim,
    ClaimPermission,
    PermissionDenied,
    InvalidateAvailability,
    InvalidatePermission,
    InvalidateWireless,
    AwaitRadioReturn,
    ConsumeRadioReturn,
    ReportPrerequisiteFailure,
    SessionActive { active: bool },
    StartSent { at_nanos: i64, sent: bool },
    BeginVpnBind,
    VpnBindFailed,
    BeginVpnUnbind,
    IphoneNotListed { now_millis: i64 },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum EventResult {
    Completed,
    Accepted(bool),
    Generation(i32),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum EventCode {
    BeginMfi,
    BeginIphone,
    BeginWireless,
    BeginClose,
    BeginReenumeration,
    BeginDataPaths,
    BeginWiredControl,
    ResetIphoneDiscovery,
    ResetPermissionClaim,
    ClaimPermission,
    PermissionDenied,
    InvalidateAvailability,
    InvalidatePermission,
    InvalidateWireless,
    AwaitRadioReturn,
    ConsumeRadioReturn,
    ReportPrerequisiteFailure,
    SessionActive,
    StartSent,
    BeginVpnBind,
    VpnBindFailed,
    BeginVpnUnbind,
    IphoneNotListed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum KeyEventCode {
    GrantPending,
    ClaimPlatformGrant,
    PlatformGrantStarted,
    PlatformGrantFinished,
}

#[derive(Clone, Copy, Debug)]
pub enum Decision {
    WiredCurrent {
        run: i64,
    },
    CanStartWireless {
        expected: Option<i64>,
        previous_failed: bool,
    },
    CanRestartWireless {
        same: bool,
        running: bool,
    },
    PermissionPollCurrent {
        generation: i64,
        mfi: bool,
    },
    AvailabilityPollCurrent {
        phase: Option<Phase>,
        generation: i64,
    },
    ReenumerationCurrent {
        attempt: i64,
        generation: i64,
    },
    PlatformGrantCurrent {
        phase: Option<Phase>,
        generation: i64,
    },
    FailureCurrent {
        generation: Option<i64>,
    },
    StatusCurrent {
        generation: Option<i64>,
        current: bool,
        failed: bool,
        live_run: bool,
        same: bool,
    },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TeardownAction {
    CloseWirelessStack,
    CloseCsm,
    CloseMux,
    DetachVpn,
    CloseMfi,
    CloseLocation,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WirelessCloseAction {
    TerminateWatchdogs,
    CloseDiagnostics,
    ClearConnectionProof,
    ClearIapTunnelHandler,
    DetachAirplayService,
    CloseTunnels,
    CloseBluetooth,
    CloseHotspot,
    TakeBonjour,
    ClearEndpoint,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ConfigurationAction {
    Use,
    UseWithoutAppleEthernet,
    RequestTransition,
    Reject,
}

#[derive(Clone, Copy, Debug)]
pub enum TimingPolicy {
    PermissionTimeout,
    PermissionPoll,
    AvailabilityPoll,
    WirelessHandoff,
    HotspotStart,
    WirelessControl,
    VpnConnect,
    WirelessTransport,
    HotspotHeadStart,
    RfcommPreconnectMargin,
    ReenumerationWait,
    IphoneNotListed,
    ExecutorClose,
    WiredStart,
    WiredStartHold,
}

#[derive(Clone, Copy, Debug)]
pub struct ControlCloseFacts {
    pub authentication_complete: bool,
    pub wireless_active: bool,
    pub tunnel_ready: bool,
    pub io_error: bool,
    pub interrupted_io: bool,
    pub connection_failure: bool,
    pub startup_failure: bool,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ControllerStateSnapshot {
    pub wireless: bool,
    pub location: bool,
    pub closed: bool,
    pub permission: bool,
    pub vpn_bound: bool,
    pub radio_return: bool,
    pub prerequisite_failed: bool,
    pub wired_active: bool,
    pub phase: Phase,
    pub diagnostic_run: i32,
    pub wireless_generation: i32,
    pub availability_generation: i32,
    pub permission_generation: i32,
    pub reenumeration_attempts: i32,
    pub wired_start_sent: bool,
    pub wired_start_sent_at_nanos: i64,
    pub reenumeration_waiting: bool,
    pub reenumeration_started_at: i64,
    pub grant_attempts: Vec<Vec<u16>>,
    pub pending_grants: Vec<Vec<u16>>,
}

pub struct ControllerState {
    wireless: bool,
    location: bool,
    closed: bool,
    permission: bool,
    vpn_bound: bool,
    radio_return: bool,
    prerequisite_failed: bool,
    wired_active: bool,
    phase: Phase,
    diagnostic_run: i32,
    wireless_generation: i32,
    availability_generation: i32,
    permission_generation: i32,
    reenumeration_attempts: i32,
    wired_start_sent: bool,
    wired_start_sent_at_nanos: i64,
    reenumeration_waiting: bool,
    reenumeration_started_at: i64,
    grant_attempts: Vec<Vec<u16>>,
    pending_grants: Vec<Vec<u16>>,
}

impl ControllerState {
    pub fn from_snapshot(snapshot: ControllerStateSnapshot) -> Self {
        Self {
            wireless: snapshot.wireless,
            location: snapshot.location,
            closed: snapshot.closed,
            permission: snapshot.permission,
            vpn_bound: snapshot.vpn_bound,
            radio_return: snapshot.radio_return,
            prerequisite_failed: snapshot.prerequisite_failed,
            wired_active: snapshot.wired_active,
            phase: snapshot.phase,
            diagnostic_run: snapshot.diagnostic_run,
            wireless_generation: snapshot.wireless_generation,
            availability_generation: snapshot.availability_generation,
            permission_generation: snapshot.permission_generation,
            reenumeration_attempts: snapshot.reenumeration_attempts,
            wired_start_sent: snapshot.wired_start_sent,
            wired_start_sent_at_nanos: snapshot.wired_start_sent_at_nanos,
            reenumeration_waiting: snapshot.reenumeration_waiting,
            reenumeration_started_at: snapshot.reenumeration_started_at,
            grant_attempts: snapshot.grant_attempts,
            pending_grants: snapshot.pending_grants,
        }
    }

    pub fn snapshot(&self) -> ControllerStateSnapshot {
        ControllerStateSnapshot {
            wireless: self.wireless,
            location: self.location,
            closed: self.closed,
            permission: self.permission,
            vpn_bound: self.vpn_bound,
            radio_return: self.radio_return,
            prerequisite_failed: self.prerequisite_failed,
            wired_active: self.wired_active,
            phase: self.phase,
            diagnostic_run: self.diagnostic_run,
            wireless_generation: self.wireless_generation,
            availability_generation: self.availability_generation,
            permission_generation: self.permission_generation,
            reenumeration_attempts: self.reenumeration_attempts,
            wired_start_sent: self.wired_start_sent,
            wired_start_sent_at_nanos: self.wired_start_sent_at_nanos,
            reenumeration_waiting: self.reenumeration_waiting,
            reenumeration_started_at: self.reenumeration_started_at,
            grant_attempts: self.grant_attempts.clone(),
            pending_grants: self.pending_grants.clone(),
        }
    }

    pub fn new(wireless: bool, location: bool) -> Self {
        Self {
            wireless,
            location,
            closed: false,
            permission: false,
            vpn_bound: false,
            radio_return: false,
            prerequisite_failed: false,
            wired_active: false,
            phase: Phase::Initial,
            diagnostic_run: 0,
            wireless_generation: 0,
            availability_generation: 0,
            permission_generation: 0,
            reenumeration_attempts: 0,
            wired_start_sent: false,
            wired_start_sent_at_nanos: 0,
            reenumeration_waiting: false,
            reenumeration_started_at: 0,
            grant_attempts: Vec::new(),
            pending_grants: Vec::new(),
        }
    }

    fn bump(field: &mut i32) -> i64 {
        *field = field.wrapping_add(1);
        i64::from(*field)
    }

    fn wired_current(&self, run: i64) -> bool {
        !self.closed
            && i64::from(self.diagnostic_run) == run
            && matches!(self.phase, Phase::DataPaths | Phase::WiredControl)
    }

    pub fn apply(&mut self, event: Event) -> EventResult {
        let (code, value, present) = match event {
            Event::BeginMfi => (EventCode::BeginMfi, 0, false),
            Event::BeginIphone => (EventCode::BeginIphone, 0, false),
            Event::BeginWireless => (EventCode::BeginWireless, 0, false),
            Event::BeginClose => (EventCode::BeginClose, 0, false),
            Event::BeginReenumeration => (EventCode::BeginReenumeration, 0, false),
            Event::BeginDataPaths => (EventCode::BeginDataPaths, 0, false),
            Event::BeginWiredControl { run } => (EventCode::BeginWiredControl, run, false),
            Event::ResetIphoneDiscovery => (EventCode::ResetIphoneDiscovery, 0, false),
            Event::ResetPermissionClaim => (EventCode::ResetPermissionClaim, 0, false),
            Event::ClaimPermission => (EventCode::ClaimPermission, 0, false),
            Event::PermissionDenied => (EventCode::PermissionDenied, 0, false),
            Event::InvalidateAvailability => (EventCode::InvalidateAvailability, 0, false),
            Event::InvalidatePermission => (EventCode::InvalidatePermission, 0, false),
            Event::InvalidateWireless => (EventCode::InvalidateWireless, 0, false),
            Event::AwaitRadioReturn => (EventCode::AwaitRadioReturn, 0, false),
            Event::ConsumeRadioReturn => (EventCode::ConsumeRadioReturn, 0, false),
            Event::ReportPrerequisiteFailure => (EventCode::ReportPrerequisiteFailure, 0, false),
            Event::SessionActive { active } => (EventCode::SessionActive, 0, active),
            Event::StartSent { at_nanos, sent } => (EventCode::StartSent, at_nanos, sent),
            Event::BeginVpnBind => (EventCode::BeginVpnBind, 0, false),
            Event::VpnBindFailed => (EventCode::VpnBindFailed, 0, false),
            Event::BeginVpnUnbind => (EventCode::BeginVpnUnbind, 0, false),
            Event::IphoneNotListed { now_millis } => {
                (EventCode::IphoneNotListed, now_millis, false)
            }
        };
        let result = self.event(code, value, present);
        match code {
            EventCode::BeginWireless
            | EventCode::BeginReenumeration
            | EventCode::InvalidateAvailability
            | EventCode::InvalidatePermission
            | EventCode::InvalidateWireless => EventResult::Generation(result as i32),
            EventCode::BeginMfi
            | EventCode::BeginIphone
            | EventCode::BeginClose
            | EventCode::BeginDataPaths
            | EventCode::BeginWiredControl
            | EventCode::ClaimPermission
            | EventCode::ConsumeRadioReturn
            | EventCode::ReportPrerequisiteFailure
            | EventCode::BeginVpnBind
            | EventCode::BeginVpnUnbind
            | EventCode::IphoneNotListed => EventResult::Accepted(result != 0),
            _ => EventResult::Completed,
        }
    }

    fn event(&mut self, event: EventCode, value: i64, present: bool) -> i64 {
        match event {
            EventCode::BeginMfi
            | EventCode::BeginIphone
            | EventCode::BeginWireless
            | EventCode::BeginReenumeration
            | EventCode::BeginDataPaths
            | EventCode::BeginWiredControl
            | EventCode::BeginVpnBind
                if self.closed =>
            {
                0
            }
            EventCode::BeginMfi => {
                self.phase = Phase::Mfi;
                1
            }
            EventCode::BeginIphone => {
                Self::bump(&mut self.diagnostic_run);
                self.phase = Phase::Iphone;
                1
            }
            EventCode::BeginWireless => {
                Self::bump(&mut self.diagnostic_run);
                Self::bump(&mut self.availability_generation);
                self.phase = Phase::Wireless;
                Self::bump(&mut self.wireless_generation)
            }
            EventCode::BeginClose => {
                if self.closed {
                    0
                } else {
                    self.closed = true;
                    1
                }
            }
            EventCode::BeginReenumeration => {
                self.phase = Phase::Reenumeration;
                Self::bump(&mut self.reenumeration_attempts)
            }
            EventCode::BeginDataPaths => {
                self.phase = Phase::DataPaths;
                1
            }
            EventCode::BeginWiredControl => {
                if self.wired_current(value) {
                    self.phase = Phase::WiredControl;
                    1
                } else {
                    0
                }
            }
            EventCode::ResetIphoneDiscovery => {
                self.grant_attempts.clear();
                self.pending_grants.clear();
                self.reenumeration_attempts = 0;
                self.reenumeration_waiting = false;
                0
            }
            EventCode::ResetPermissionClaim => {
                self.permission = false;
                0
            }
            EventCode::ClaimPermission => {
                let claim = !self.permission;
                self.permission = true;
                claim as i64
            }
            EventCode::PermissionDenied => {
                self.permission = true;
                0
            }
            EventCode::InvalidateAvailability => Self::bump(&mut self.availability_generation),
            EventCode::InvalidatePermission => Self::bump(&mut self.permission_generation),
            EventCode::InvalidateWireless => Self::bump(&mut self.wireless_generation),
            EventCode::AwaitRadioReturn => {
                self.radio_return = true;
                0
            }
            EventCode::ConsumeRadioReturn => {
                let pending = self.radio_return;
                self.radio_return = false;
                pending as i64
            }
            EventCode::ReportPrerequisiteFailure => {
                let first = !self.prerequisite_failed;
                self.prerequisite_failed = true;
                first as i64
            }
            EventCode::SessionActive => {
                self.wired_active = present;
                0
            }
            EventCode::StartSent => {
                self.wired_start_sent = present;
                self.wired_start_sent_at_nanos = value;
                0
            }
            EventCode::BeginVpnBind => {
                let bind = !self.vpn_bound;
                self.vpn_bound = true;
                bind as i64
            }
            EventCode::VpnBindFailed => {
                self.vpn_bound = false;
                0
            }
            EventCode::BeginVpnUnbind => {
                let unbind = self.vpn_bound;
                self.vpn_bound = false;
                unbind as i64
            }
            EventCode::IphoneNotListed => {
                if !self.reenumeration_waiting {
                    self.reenumeration_waiting = true;
                    self.reenumeration_started_at = value;
                }
                (value.wrapping_sub(self.reenumeration_started_at)
                    >= timing_policy(TimingPolicy::IphoneNotListed)) as i64
            }
        }
    }

    pub fn permits(&self, decision: Decision) -> bool {
        match decision {
            Decision::WiredCurrent { run } => self.wired_current(run),
            Decision::CanStartWireless {
                expected,
                previous_failed,
            } => {
                !self.closed
                    && expected
                        .is_none_or(|generation| generation == i64::from(self.wireless_generation))
                    && !previous_failed
            }
            Decision::CanRestartWireless { same, running } => !self.closed && same && running,
            Decision::PermissionPollCurrent { generation, mfi } => {
                !self.closed
                    && generation == i64::from(self.permission_generation)
                    && (!mfi || self.phase == Phase::Mfi)
            }
            Decision::AvailabilityPollCurrent { phase, generation } => {
                !self.closed
                    && phase == Some(self.phase)
                    && generation == i64::from(self.availability_generation)
            }
            Decision::ReenumerationCurrent {
                attempt,
                generation,
            } => {
                !self.closed
                    && self.phase == Phase::Reenumeration
                    && attempt == i64::from(self.reenumeration_attempts)
                    && generation == i64::from(self.availability_generation)
            }
            Decision::PlatformGrantCurrent { phase, generation } => {
                !self.closed
                    && phase == Some(self.phase)
                    && generation == i64::from(self.permission_generation)
            }
            Decision::FailureCurrent { generation } => {
                !self.closed
                    && generation
                        .is_none_or(|generation| generation == i64::from(self.wireless_generation))
            }
            Decision::StatusCurrent {
                generation,
                current,
                failed,
                live_run,
                same,
            } => {
                !self.closed
                    && current
                    && generation.is_none_or(|generation| {
                        generation == i64::from(self.wireless_generation) && (failed || live_run)
                    })
                    && !same
            }
        }
    }

    pub fn control_loop_timeout(&self) -> i64 {
        if !self.wireless {
            i64::MAX
        } else if self.location {
            24 * 60 * 60 * 1000
        } else {
            5 * 60 * 1000
        }
    }

    pub fn key(&mut self, event: KeyEventCode, key: Vec<u16>) -> bool {
        match event {
            KeyEventCode::GrantPending => self.pending_grants.contains(&key),
            KeyEventCode::ClaimPlatformGrant => {
                if self.grant_attempts.contains(&key) {
                    false
                } else {
                    self.grant_attempts.push(key);
                    true
                }
            }
            KeyEventCode::PlatformGrantStarted => {
                if !self.pending_grants.contains(&key) {
                    self.pending_grants.push(key);
                }
                true
            }
            KeyEventCode::PlatformGrantFinished => {
                if let Some(index) = self.pending_grants.iter().position(|k| k == &key) {
                    self.pending_grants.remove(index);
                }
                true
            }
        }
    }

    pub fn teardown_plan(&self) -> Vec<TeardownAction> {
        use TeardownAction::*;
        if self.wireless {
            vec![CloseWirelessStack, CloseMux, CloseMfi, CloseLocation]
        } else {
            vec![CloseCsm, CloseMux, DetachVpn, CloseMfi, CloseLocation]
        }
    }
}

pub fn wireless_close_plan(current: bool) -> Vec<WirelessCloseAction> {
    use WirelessCloseAction::*;
    let mut actions = vec![TerminateWatchdogs, CloseDiagnostics, ClearConnectionProof];
    if current {
        actions.push(ClearIapTunnelHandler);
    }
    actions.extend([
        DetachAirplayService,
        CloseTunnels,
        CloseBluetooth,
        CloseHotspot,
        TakeBonjour,
        ClearEndpoint,
    ]);
    actions
}

pub fn handoff_in_progress(requested: bool, tunnel: bool, session: bool) -> bool {
    requested || tunnel || session
}
pub fn expected_control_close(facts: ControlCloseFacts) -> bool {
    facts.authentication_complete
        && facts.wireless_active
        && facts.tunnel_ready
        && facts.io_error
        && !facts.interrupted_io
        && !facts.connection_failure
        && !facts.startup_failure
}
pub fn configuration(
    found: bool,
    mode: bool,
    started: bool,
    tried: i32,
    maximum: i32,
) -> ConfigurationAction {
    if found && mode && started && tried == 0 {
        ConfigurationAction::RequestTransition
    } else if found && mode {
        ConfigurationAction::Use
    } else if found && tried > 0 {
        ConfigurationAction::UseWithoutAppleEthernet
    } else if tried < maximum {
        ConfigurationAction::RequestTransition
    } else {
        ConfigurationAction::Reject
    }
}

pub fn timing_policy(policy: TimingPolicy) -> i64 {
    match policy {
        TimingPolicy::PermissionTimeout => 120_000,
        TimingPolicy::PermissionPoll => 500,
        TimingPolicy::AvailabilityPoll => 2_000,
        TimingPolicy::WirelessHandoff => 45_000,
        TimingPolicy::HotspotStart => 60_000,
        TimingPolicy::WirelessControl => 300_000,
        TimingPolicy::VpnConnect => 10_000,
        TimingPolicy::WirelessTransport => 60_000,
        TimingPolicy::HotspotHeadStart => 35_000,
        TimingPolicy::RfcommPreconnectMargin => 2_000,
        TimingPolicy::ReenumerationWait => 10_000,
        TimingPolicy::IphoneNotListed => 20_000,
        TimingPolicy::ExecutorClose => 2_000,
        TimingPolicy::WiredStart => 30_000,
        TimingPolicy::WiredStartHold => 45_000,
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum VpnEvent {
    PrepareAttach,
    BeginAttach,
    Release,
    Current,
    Matches,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum VpnAttach {
    StaleOwner,
    Attach,
    AlreadyAttached,
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum VpnEffect {
    Prepare(VpnAttach),
    Generation(i32),
    Matches(bool),
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct VpnSnapshot {
    pub active: bool,
    pub generation: i32,
}

pub struct Vpn {
    active: bool,
    generation: i32,
}

impl Default for Vpn {
    fn default() -> Self {
        Self::new()
    }
}

impl Vpn {
    pub fn from_snapshot(snapshot: VpnSnapshot) -> Self {
        Self {
            active: snapshot.active,
            generation: snapshot.generation,
        }
    }

    pub fn snapshot(&self) -> VpnSnapshot {
        VpnSnapshot {
            active: self.active,
            generation: self.generation,
        }
    }

    pub fn new() -> Self {
        Self {
            active: false,
            generation: 0,
        }
    }

    pub fn apply(&mut self, event: VpnEvent, generation: i32, current: bool) -> VpnEffect {
        let result = self.event(event, generation, current);
        match event {
            VpnEvent::PrepareAttach => VpnEffect::Prepare(match result {
                0 => VpnAttach::StaleOwner,
                1 => VpnAttach::Attach,
                _ => VpnAttach::AlreadyAttached,
            }),
            VpnEvent::BeginAttach | VpnEvent::Release => VpnEffect::Generation(result),
            VpnEvent::Current | VpnEvent::Matches => VpnEffect::Matches(result != 0),
        }
    }

    fn event(&mut self, event: VpnEvent, generation: i32, current: bool) -> i32 {
        match event {
            VpnEvent::PrepareAttach => {
                if !current {
                    0
                } else if self.active {
                    2
                } else {
                    1
                }
            }
            VpnEvent::BeginAttach => {
                self.active = true;
                self.generation = self.generation.wrapping_add(1);
                self.generation
            }
            VpnEvent::Release => {
                self.active = false;
                self.generation = self.generation.wrapping_add(1);
                self.generation
            }
            VpnEvent::Current => (self.active && self.generation == generation && current) as i32,
            VpnEvent::Matches => (self.generation == generation) as i32,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ProofEvent {
    Begin,
    Activate,
    Authenticated,
    Rendered,
    End,
    Clear,
    HasActiveSession,
    HasRenderedFrame,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ProofSnapshot {
    pub generation: i32,
    pub opened: bool,
    pub active_session: bool,
    pub authenticated: bool,
    pub rendered: bool,
}

pub struct Proof {
    generation: i32,
    opened: bool,
    active_session: bool,
    authenticated: bool,
    rendered: bool,
}

impl Default for Proof {
    fn default() -> Self {
        Self::new()
    }
}

impl Proof {
    pub fn from_snapshot(snapshot: ProofSnapshot) -> Self {
        Self {
            generation: snapshot.generation,
            opened: snapshot.opened,
            active_session: snapshot.active_session,
            authenticated: snapshot.authenticated,
            rendered: snapshot.rendered,
        }
    }

    pub fn snapshot(&self) -> ProofSnapshot {
        ProofSnapshot {
            generation: self.generation,
            opened: self.opened,
            active_session: self.active_session,
            authenticated: self.authenticated,
            rendered: self.rendered,
        }
    }

    pub fn new() -> Self {
        Self {
            generation: -1,
            opened: false,
            active_session: false,
            authenticated: false,
            rendered: false,
        }
    }

    pub fn event(&mut self, event: ProofEvent, generation: i32, same_session: bool) -> bool {
        match event {
            ProofEvent::Begin => {
                self.generation = generation;
                self.opened = true;
                self.active_session = false;
                self.authenticated = false;
                self.rendered = false;
                true
            }
            ProofEvent::Activate => {
                if self.generation != generation || same_session {
                    return false;
                }
                self.active_session = true;
                self.authenticated = false;
                self.rendered = false;
                true
            }
            ProofEvent::Authenticated => {
                if self.generation != generation || !self.active_session {
                    return false;
                }
                self.authenticated = true;
                self.confirm()
            }
            ProofEvent::Rendered => {
                if self.generation != generation || !same_session {
                    return false;
                }
                self.rendered = true;
                self.confirm()
            }
            ProofEvent::End => {
                if self.generation != generation || !same_session {
                    return false;
                }
                self.active_session = false;
                self.authenticated = false;
                self.rendered = false;
                true
            }
            ProofEvent::Clear => {
                self.generation = -1;
                self.opened = false;
                self.active_session = false;
                self.authenticated = false;
                self.rendered = false;
                true
            }
            ProofEvent::HasActiveSession => self.generation == generation && self.active_session,
            ProofEvent::HasRenderedFrame => {
                self.generation == generation && self.active_session && self.rendered
            }
        }
    }

    fn confirm(&mut self) -> bool {
        if !(self.opened && self.authenticated && self.rendered) {
            return false;
        }
        self.opened = false;
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wired_start_watchdog_limits_come_from_the_timing_policy() {
        assert_eq!(timing_policy(TimingPolicy::WiredStart), 30_000);
        assert_eq!(timing_policy(TimingPolicy::WiredStartHold), 45_000);
    }

    const PHASES: [Phase; 7] = [
        Phase::Initial,
        Phase::Mfi,
        Phase::Wireless,
        Phase::Iphone,
        Phase::Reenumeration,
        Phase::DataPaths,
        Phase::WiredControl,
    ];

    #[test]
    fn invalidation_wraps_the_open_controller_generation() {
        let mut state = ControllerState::new(false, false);
        state.wireless_generation = i32::MAX;
        assert_eq!(
            state.event(EventCode::InvalidateWireless, 0, false),
            i64::from(i32::MIN)
        );
        assert_eq!(state.snapshot().wireless_generation, i32::MIN);
    }

    #[test]
    fn closed_controller_rejects_repeated_startup_events_in_every_phase() {
        for wireless in [false, true] {
            for phase in PHASES {
                let mut state = ControllerState::new(wireless, true);
                state.phase = phase;
                state.diagnostic_run = i32::MAX;
                state.wireless_generation = i32::MAX;
                state.availability_generation = i32::MAX;
                state.permission_generation = i32::MAX;
                state.reenumeration_attempts = i32::MAX;
                state.permission = true;
                state.radio_return = true;
                state.wired_active = true;
                state.wired_start_sent = true;
                state.wired_start_sent_at_nanos = i64::MAX;
                state.reenumeration_waiting = true;
                state.reenumeration_started_at = i64::MAX;
                state.grant_attempts.push(vec![1]);
                state.pending_grants.push(vec![1]);
                assert_eq!(state.event(EventCode::BeginClose, 0, false), 1);
                let closed = state.snapshot();

                for event in [
                    EventCode::BeginMfi,
                    EventCode::BeginIphone,
                    EventCode::BeginWireless,
                    EventCode::BeginReenumeration,
                    EventCode::BeginDataPaths,
                    EventCode::BeginWiredControl,
                    EventCode::BeginVpnBind,
                ] {
                    for _ in 0..2 {
                        assert_eq!(state.event(event, i64::from(i32::MAX), true), 0);
                        assert_eq!(
                            state.snapshot(),
                            closed,
                            "{event:?} after close in {phase:?}"
                        );
                    }
                }
            }
        }
    }

    #[test]
    fn open_startup_events_preserve_phase_transitions_and_wrapping_counters() {
        let max = i32::MAX;
        let min = i32::MIN;
        for phase in PHASES {
            for (event, next_phase, result, counters) in [
                (EventCode::BeginMfi, Phase::Mfi, 1, [max; 5]),
                (
                    EventCode::BeginIphone,
                    Phase::Iphone,
                    1,
                    [min, max, max, max, max],
                ),
                (
                    EventCode::BeginWireless,
                    Phase::Wireless,
                    min,
                    [min, min, min, max, max],
                ),
                (
                    EventCode::BeginReenumeration,
                    Phase::Reenumeration,
                    min,
                    [max, max, max, max, min],
                ),
                (EventCode::BeginDataPaths, Phase::DataPaths, 1, [max; 5]),
            ] {
                let mut state = ControllerState::new(false, false);
                state.phase = phase;
                state.diagnostic_run = i32::MAX;
                state.wireless_generation = i32::MAX;
                state.availability_generation = i32::MAX;
                state.permission_generation = i32::MAX;
                state.reenumeration_attempts = i32::MAX;
                let mut expected = state.snapshot();
                expected.phase = next_phase;
                [
                    expected.diagnostic_run,
                    expected.wireless_generation,
                    expected.availability_generation,
                    expected.permission_generation,
                    expected.reenumeration_attempts,
                ] = counters;
                assert_eq!(state.event(event, 0, false), i64::from(result));
                assert_eq!(state.snapshot(), expected, "{event:?} from phase {phase:?}");
            }
        }
    }

    #[test]
    fn open_wired_control_and_vpn_bind_keep_their_existing_gates() {
        for phase in PHASES {
            let mut state = ControllerState::new(false, false);
            state.phase = phase;
            state.diagnostic_run = 7;
            let before = state.snapshot();
            assert_eq!(state.event(EventCode::BeginWiredControl, 6, false), 0);
            assert_eq!(state.snapshot(), before, "stale run in phase {phase:?}");

            let accepted = matches!(state.phase, Phase::DataPaths | Phase::WiredControl);
            for _ in 0..2 {
                assert_eq!(
                    state.event(EventCode::BeginWiredControl, 7, false),
                    accepted as i64
                );
                if accepted {
                    assert_eq!(state.phase, Phase::WiredControl);
                } else {
                    assert_eq!(state.snapshot(), before);
                }
            }

            assert_eq!(state.event(EventCode::BeginVpnBind, 0, false), 1);
            assert!(state.vpn_bound);
            let bound = state.snapshot();
            assert_eq!(state.event(EventCode::BeginVpnBind, 0, false), 0);
            assert_eq!(state.snapshot(), bound);
        }
    }

    #[test]
    fn closed_controller_still_invalidates_each_generation_with_wrapping() {
        let mut state = ControllerState::new(true, false);
        state.event(EventCode::BeginWireless, 0, false);
        state.wireless_generation = i32::MAX;
        state.availability_generation = i32::MAX;
        state.permission_generation = i32::MAX;
        state.event(EventCode::BeginClose, 0, false);
        let mut expected = state.snapshot();
        for event in [
            EventCode::InvalidateWireless,
            EventCode::InvalidateAvailability,
            EventCode::InvalidatePermission,
        ] {
            for generation in [i32::MIN, i32::MIN + 1] {
                match event {
                    EventCode::InvalidateWireless => expected.wireless_generation = generation,
                    EventCode::InvalidateAvailability => {
                        expected.availability_generation = generation
                    }
                    EventCode::InvalidatePermission => expected.permission_generation = generation,
                    _ => unreachable!(),
                }
                assert_eq!(state.event(event, 0, false), i64::from(generation));
                assert_eq!(state.snapshot(), expected);
            }
        }
    }

    #[test]
    fn closed_controller_still_accepts_idempotent_cleanup_and_completion() {
        for (vpn_cleanup, first_result) in [
            (EventCode::BeginVpnUnbind, 1),
            (EventCode::VpnBindFailed, 0),
        ] {
            let mut state = ControllerState::new(false, false);
            state.event(EventCode::BeginIphone, 0, false);
            state.event(EventCode::BeginReenumeration, 0, false);
            state.event(EventCode::IphoneNotListed, i64::MAX, false);
            state.event(EventCode::ClaimPermission, 0, false);
            state.event(EventCode::AwaitRadioReturn, 0, false);
            state.event(EventCode::SessionActive, 0, true);
            state.event(EventCode::StartSent, i64::MAX, true);
            state.event(EventCode::BeginVpnBind, 0, false);
            state.key(KeyEventCode::ClaimPlatformGrant, vec![1]);
            state.key(KeyEventCode::PlatformGrantStarted, vec![1]);
            state.key(KeyEventCode::PlatformGrantStarted, vec![2]);
            assert_eq!(state.event(EventCode::BeginClose, 0, false), 1);
            let closed = state.snapshot();
            assert_eq!(state.event(EventCode::BeginClose, 0, false), 0);
            assert_eq!(state.snapshot(), closed);

            for (event, result) in [
                (vpn_cleanup, first_result),
                (EventCode::ResetPermissionClaim, 0),
                (EventCode::ConsumeRadioReturn, 1),
                (EventCode::SessionActive, 0),
                (EventCode::StartSent, 0),
            ] {
                assert_eq!(state.event(event, 0, false), result);
                let cleaned = state.snapshot();
                assert_eq!(state.event(event, 0, false), 0);
                assert_eq!(state.snapshot(), cleaned, "repeat {event:?}");
            }
            assert!(!state.vpn_bound);
            assert!(!state.permission);
            assert!(!state.radio_return);
            assert!(!state.wired_active);
            assert!(!state.wired_start_sent);
            assert_eq!(state.wired_start_sent_at_nanos, 0);

            for _ in 0..2 {
                assert!(state.key(KeyEventCode::PlatformGrantFinished, vec![1]));
                assert_eq!(state.pending_grants, vec![vec![2]]);
                assert_eq!(state.grant_attempts, vec![vec![1]]);
            }
            assert_eq!(state.event(EventCode::ResetIphoneDiscovery, 0, false), 0);
            assert!(state.grant_attempts.is_empty());
            assert!(state.pending_grants.is_empty());
            assert_eq!(state.reenumeration_attempts, 0);
            assert!(!state.reenumeration_waiting);
            let cleaned = state.snapshot();
            assert_eq!(state.event(EventCode::ResetIphoneDiscovery, 0, false), 0);
            assert_eq!(state.snapshot(), cleaned);
            assert!(state.closed);
            assert_eq!(state.phase, Phase::Reenumeration);
        }
    }
}
