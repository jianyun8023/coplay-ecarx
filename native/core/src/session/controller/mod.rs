//! Controller generations, permission/re-enumeration budgets, transport adoption and teardown plans.
//! The JVM retains SDK objects; this value contains the only active lifecycle/decision state.
pub mod dashboard;

/// Number of leading words in the opaque token that carry scalar state.
#[cfg(test)]
pub(crate) const HEADER: usize = 14;
#[cfg(test)]
const CLOSED: i64 = 1;
#[cfg(test)]
const PERMISSION: i64 = 2;
#[cfg(test)]
const VPN_BOUND: i64 = 4;
#[cfg(test)]
const RADIO_RETURN: i64 = 8;
#[cfg(test)]
const PREREQUISITE_FAILED: i64 = 16;
#[cfg(test)]
const WIRED_ACTIVE: i64 = 32;

/// Lifecycle stage the controller is in. Replaces the raw `header[2]` code.
///
/// The codes match `ControllerLifecycleCore.query(1)` (phase) and the stage values
/// passed to `decide` decisions 4/6, so they stay stable across the JNI boundary.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Phase {
    /// Newly created controller: no handshake started yet.
    Initial,
    /// MFi authentication over the wired link (`beginMfi`).
    Mfi,
    /// Wireless handshake (`beginWireless`).
    Wireless,
    /// Wired iPhone identification (`beginIphone`).
    Iphone,
    /// Wired re-enumeration after a recoverable failure (`beginReenumeration`).
    Reenumeration,
    /// Data paths opened (`beginDataPaths`).
    DataPaths,
    /// Wired control channel established (`beginWiredControl`).
    WiredControl,
}

#[cfg(test)]
impl Phase {
    fn code(self) -> i64 {
        match self {
            Phase::Initial => 0,
            Phase::Mfi => 1,
            Phase::Wireless => 2,
            Phase::Iphone => 3,
            Phase::Reenumeration => 4,
            Phase::DataPaths => 5,
            Phase::WiredControl => 6,
        }
    }

    fn from_code(code: i64) -> Option<Self> {
        Some(match code {
            0 => Phase::Initial,
            1 => Phase::Mfi,
            2 => Phase::Wireless,
            3 => Phase::Iphone,
            4 => Phase::Reenumeration,
            5 => Phase::DataPaths,
            6 => Phase::WiredControl,
            _ => return None,
        })
    }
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

/// Event codes crossing the JNI boundary (`NativeCarPlayController_event`).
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

#[cfg(test)]
impl EventCode {
    const ALL: [EventCode; 23] = [
        EventCode::BeginMfi,
        EventCode::BeginIphone,
        EventCode::BeginWireless,
        EventCode::BeginClose,
        EventCode::BeginReenumeration,
        EventCode::BeginDataPaths,
        EventCode::BeginWiredControl,
        EventCode::ResetIphoneDiscovery,
        EventCode::ResetPermissionClaim,
        EventCode::ClaimPermission,
        EventCode::PermissionDenied,
        EventCode::InvalidateAvailability,
        EventCode::InvalidatePermission,
        EventCode::InvalidateWireless,
        EventCode::AwaitRadioReturn,
        EventCode::ConsumeRadioReturn,
        EventCode::ReportPrerequisiteFailure,
        EventCode::SessionActive,
        EventCode::StartSent,
        EventCode::BeginVpnBind,
        EventCode::VpnBindFailed,
        EventCode::BeginVpnUnbind,
        EventCode::IphoneNotListed,
    ];

    fn code(self) -> i64 {
        match self {
            EventCode::BeginMfi => 1,
            EventCode::BeginIphone => 2,
            EventCode::BeginWireless => 3,
            EventCode::BeginClose => 4,
            EventCode::BeginReenumeration => 5,
            EventCode::BeginDataPaths => 6,
            EventCode::BeginWiredControl => 7,
            EventCode::ResetIphoneDiscovery => 8,
            EventCode::ResetPermissionClaim => 9,
            EventCode::ClaimPermission => 10,
            EventCode::PermissionDenied => 11,
            EventCode::InvalidateAvailability => 12,
            EventCode::InvalidatePermission => 13,
            EventCode::InvalidateWireless => 14,
            EventCode::AwaitRadioReturn => 15,
            EventCode::ConsumeRadioReturn => 16,
            EventCode::ReportPrerequisiteFailure => 17,
            EventCode::SessionActive => 18,
            EventCode::StartSent => 19,
            EventCode::BeginVpnBind => 20,
            EventCode::VpnBindFailed => 21,
            EventCode::BeginVpnUnbind => 22,
            EventCode::IphoneNotListed => 23,
        }
    }

    pub(crate) fn from_code(code: i64) -> Option<Self> {
        Self::ALL.into_iter().find(|&event| event.code() == code)
    }
}

#[cfg(test)]
/// Decision codes crossing the JNI boundary (`NativeCarPlayController_decide`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum DecisionCode {
    WiredCurrent,
    CanStartWireless,
    CanRestartWireless,
    PermissionPollCurrent,
    AvailabilityPollCurrent,
    ReenumerationCurrent,
    PlatformGrantCurrent,
    FailureCurrent,
    StatusCurrent,
    ControlLoopTimeout,
}

#[cfg(test)]
impl DecisionCode {
    const ALL: [DecisionCode; 10] = [
        DecisionCode::WiredCurrent,
        DecisionCode::CanStartWireless,
        DecisionCode::CanRestartWireless,
        DecisionCode::PermissionPollCurrent,
        DecisionCode::AvailabilityPollCurrent,
        DecisionCode::ReenumerationCurrent,
        DecisionCode::PlatformGrantCurrent,
        DecisionCode::FailureCurrent,
        DecisionCode::StatusCurrent,
        DecisionCode::ControlLoopTimeout,
    ];

    fn code(self) -> i64 {
        match self {
            DecisionCode::WiredCurrent => 0,
            DecisionCode::CanStartWireless => 1,
            DecisionCode::CanRestartWireless => 2,
            DecisionCode::PermissionPollCurrent => 3,
            DecisionCode::AvailabilityPollCurrent => 4,
            DecisionCode::ReenumerationCurrent => 5,
            DecisionCode::PlatformGrantCurrent => 6,
            DecisionCode::FailureCurrent => 7,
            DecisionCode::StatusCurrent => 8,
            DecisionCode::ControlLoopTimeout => 9,
        }
    }

    pub(crate) fn from_code(code: i64) -> Option<Self> {
        Self::ALL
            .into_iter()
            .find(|&decision| decision.code() == code)
    }
}

/// Key-event codes crossing the JNI boundary (`NativeCarPlayController_key`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum KeyEventCode {
    GrantPending,
    ClaimPlatformGrant,
    PlatformGrantStarted,
    PlatformGrantFinished,
}

#[cfg(test)]
impl KeyEventCode {
    const ALL: [KeyEventCode; 4] = [
        KeyEventCode::GrantPending,
        KeyEventCode::ClaimPlatformGrant,
        KeyEventCode::PlatformGrantStarted,
        KeyEventCode::PlatformGrantFinished,
    ];

    fn code(self) -> i64 {
        match self {
            KeyEventCode::GrantPending => 0,
            KeyEventCode::ClaimPlatformGrant => 1,
            KeyEventCode::PlatformGrantStarted => 2,
            KeyEventCode::PlatformGrantFinished => 3,
        }
    }

    pub(crate) fn from_code(code: i64) -> Option<Self> {
        Self::ALL.into_iter().find(|&event| event.code() == code)
    }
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
    CloseWifiScanPause,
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
    P2pStart,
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

/// Named replacement for the opaque 14-word `header` array plus the two grant vectors.
///
/// Field order mirrors the wire layout: booleans map to single bits, generation
/// counters are `i32` values that wrap (matching the old `bump` behaviour), and
/// the two trailing `usize` counts are derived from the grant vectors on encode.
/// Value snapshot for platform persistence; the owner remains the only transition authority.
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
    /// `header[0]` bit 0: wireless handshake instead of wired.
    wireless: bool,
    /// `header[0]` bit 1: vehicle location reporting is available.
    location: bool,
    /// `header[1]` bit 0: session has begun closing.
    closed: bool,
    /// `header[1]` bit 1: a permission claim is outstanding.
    permission: bool,
    /// `header[1]` bit 2: the VPN transport is attached.
    vpn_bound: bool,
    /// `header[1]` bit 3: a radio-return wait is pending.
    radio_return: bool,
    /// `header[1]` bit 4: a prerequisite failure has already been reported.
    prerequisite_failed: bool,
    /// `header[1]` bit 5: wired session is currently active.
    wired_active: bool,
    /// `header[2]`: lifecycle stage.
    phase: Phase,
    /// `header[3]`: diagnostic run generation.
    diagnostic_run: i32,
    /// `header[4]`: wireless generation.
    wireless_generation: i32,
    /// `header[5]`: availability generation.
    availability_generation: i32,
    /// `header[6]`: permission generation.
    permission_generation: i32,
    /// `header[7]`: wired re-enumeration attempts.
    reenumeration_attempts: i32,
    /// `header[8]`: whether a wired StartSession was sent.
    wired_start_sent: bool,
    /// `header[9]`: monotonic time (ns) of the wired StartSession send.
    wired_start_sent_at_nanos: i64,
    /// `header[10]`: whether a USB-discovery wait is in progress.
    reenumeration_waiting: bool,
    /// `header[11]`: monotonic time (ms) the USB-discovery wait started.
    reenumeration_started_at: i64,
    /// `header[12]` count and payload: keys already claimed from the platform.
    grant_attempts: Vec<Vec<u16>>,
    /// `header[13]` count and payload: keys whose platform grant is pending.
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

    /// Validation ranges are unchanged from the previous raw-header contract.
    #[cfg(test)]
    fn valid_header(h: &[i64; HEADER]) -> bool {
        (0..4).contains(&h[0])
            && (0..64).contains(&h[1])
            && (0..=6).contains(&h[2])
            && h[3..8].iter().all(|&v| v == v as i32 as i64)
            && (0..=1).contains(&h[8])
            && (0..=1).contains(&h[10])
            && h[12] >= 0
            && h[13] >= 0
    }

    #[cfg(test)]
    fn from_header(
        header: &[i64; HEADER],
        grant_attempts: Vec<Vec<u16>>,
        pending_grants: Vec<Vec<u16>>,
    ) -> Option<Self> {
        Some(Self {
            wireless: header[0] & 1 != 0,
            location: header[0] & 2 != 0,
            closed: header[1] & CLOSED != 0,
            permission: header[1] & PERMISSION != 0,
            vpn_bound: header[1] & VPN_BOUND != 0,
            radio_return: header[1] & RADIO_RETURN != 0,
            prerequisite_failed: header[1] & PREREQUISITE_FAILED != 0,
            wired_active: header[1] & WIRED_ACTIVE != 0,
            phase: Phase::from_code(header[2])?,
            diagnostic_run: header[3] as i32,
            wireless_generation: header[4] as i32,
            availability_generation: header[5] as i32,
            permission_generation: header[6] as i32,
            reenumeration_attempts: header[7] as i32,
            wired_start_sent: header[8] != 0,
            wired_start_sent_at_nanos: header[9],
            reenumeration_waiting: header[10] != 0,
            reenumeration_started_at: header[11],
            grant_attempts,
            pending_grants,
        })
    }

    #[cfg(test)]
    pub(crate) fn decode(words: &[i64]) -> Option<Self> {
        let header: [i64; HEADER] = words.get(..HEADER)?.try_into().ok()?;
        if !Self::valid_header(&header) {
            return None;
        }
        let mut cursor = HEADER;
        let mut sets = [Vec::new(), Vec::new()];
        for (set, &count) in sets.iter_mut().zip(&header[12..14]) {
            if count as u64 > words.len().saturating_sub(cursor) as u64 {
                return None;
            }
            for _ in 0..count {
                let length = *words.get(cursor)?;
                cursor += 1;
                if length < 0 || length as u64 > words.len().saturating_sub(cursor) as u64 {
                    return None;
                }
                let end = cursor + length as usize;
                let mut key = Vec::new();
                for &unit in &words[cursor..end] {
                    key.push(u16::try_from(unit).ok()?);
                }
                if set.contains(&key) {
                    return None;
                }
                set.push(key);
                cursor = end;
            }
        }
        if cursor != words.len() {
            return None;
        }
        let [grant_attempts, pending_grants] = sets;
        Self::from_header(&header, grant_attempts, pending_grants)
    }

    /// Fast path for read-only gates: validates and decodes only the scalar header.
    #[cfg(test)]
    pub(crate) fn decode_header(words: &[i64]) -> Option<Self> {
        let header: [i64; HEADER] = words.get(..HEADER)?.try_into().ok()?;
        if !Self::valid_header(&header) {
            return None;
        }
        Self::from_header(&header, Vec::new(), Vec::new())
    }

    #[cfg(test)]
    pub(crate) fn encode(&self) -> Vec<i64> {
        let mut header = [0; HEADER];
        header[0] = self.wireless as i64 | ((self.location as i64) << 1);
        let mut flags = 0;
        if self.closed {
            flags |= CLOSED;
        }
        if self.permission {
            flags |= PERMISSION;
        }
        if self.vpn_bound {
            flags |= VPN_BOUND;
        }
        if self.radio_return {
            flags |= RADIO_RETURN;
        }
        if self.prerequisite_failed {
            flags |= PREREQUISITE_FAILED;
        }
        if self.wired_active {
            flags |= WIRED_ACTIVE;
        }
        header[1] = flags;
        header[2] = self.phase.code();
        header[3] = i64::from(self.diagnostic_run);
        header[4] = i64::from(self.wireless_generation);
        header[5] = i64::from(self.availability_generation);
        header[6] = i64::from(self.permission_generation);
        header[7] = i64::from(self.reenumeration_attempts);
        header[8] = self.wired_start_sent as i64;
        header[9] = self.wired_start_sent_at_nanos;
        header[10] = self.reenumeration_waiting as i64;
        header[11] = self.reenumeration_started_at;
        header[12] = self.grant_attempts.len() as i64;
        header[13] = self.pending_grants.len() as i64;
        let mut words = header.to_vec();
        for key in self.grant_attempts.iter().chain(&self.pending_grants) {
            words.push(key.len() as i64);
            words.extend(key.iter().map(|&unit| unit as i64));
        }
        words
    }

    /// Bump an `i32` generation field with wrapping arithmetic, returning the new value.
    fn bump(field: &mut i32) -> i64 {
        *field = field.wrapping_add(1);
        i64::from(*field)
    }

    fn wired_current(&self, run: i64) -> bool {
        !self.closed
            && i64::from(self.diagnostic_run) == run
            && matches!(self.phase, Phase::DataPaths | Phase::WiredControl)
    }

    #[cfg(test)]
    pub(crate) fn query(&self, field: i32) -> i64 {
        match field {
            0 => self.closed as i64,
            1 => self.phase.code(),
            2 => i64::from(self.diagnostic_run),
            3 => i64::from(self.wireless_generation),
            4 => i64::from(self.availability_generation),
            5 => i64::from(self.permission_generation),
            6 => i64::from(self.reenumeration_attempts),
            7 => self.wired_active as i64,
            8 => self.wired_start_sent as i64,
            9 => self.wired_start_sent_at_nanos,
            10 => self.vpn_bound as i64,
            _ => 0,
        }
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
            // Startup progress requires an open controller. WiredControl also keeps its
            // current-run/DataPaths-or-WiredControl gate below; other starts allow any phase.
            // BeginClose/BeginVpnUnbind are teardown, not startup. Invalidations and
            // cleanup reports must still run after BeginClose, with their existing semantics.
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
                // Discovery reset follows the phase/run commit, matching platform callback order.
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
                // First absence starts a monotonic USB-discovery wait.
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
            vec![
                CloseWirelessStack,
                CloseWifiScanPause,
                CloseMux,
                CloseMfi,
                CloseLocation,
            ]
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
        TimingPolicy::P2pStart => 20_000,
        TimingPolicy::WirelessControl => 300_000,
        TimingPolicy::VpnConnect => 10_000,
        TimingPolicy::WirelessTransport => 60_000,
        TimingPolicy::HotspotHeadStart => 35_000,
        TimingPolicy::RfcommPreconnectMargin => 2_000,
        TimingPolicy::ReenumerationWait => 10_000,
        TimingPolicy::IphoneNotListed => 20_000,
        TimingPolicy::ExecutorClose => 2_000,
        TimingPolicy::WiredStart => 30_000, // wired start watchdog: no AirPlay session after carplay-start-session
        TimingPolicy::WiredStartHold => 45_000, // wired start watchdog held once while the second start request can still go out
    }
}

/// Attachment operations; integer JNI selectors belong to the platform.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum VpnEvent {
    /// Decide whether this owner needs a new attachment.
    PrepareAttach,
    /// Commit a successful attach and advance the generation.
    BeginAttach,
    /// Commit a released attach and advance the generation.
    Release,
    /// Whether the stored attachment is active for this generation and owner.
    Current,
    /// Whether the stored generation matches.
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

#[cfg(test)]
impl VpnEvent {
    const ALL: [VpnEvent; 5] = [
        VpnEvent::PrepareAttach,
        VpnEvent::BeginAttach,
        VpnEvent::Release,
        VpnEvent::Current,
        VpnEvent::Matches,
    ];

    fn code(self) -> i64 {
        match self {
            VpnEvent::PrepareAttach => 0,
            VpnEvent::BeginAttach => 1,
            VpnEvent::Release => 2,
            VpnEvent::Current => 3,
            VpnEvent::Matches => 4,
        }
    }

    pub(crate) fn from_code(code: i64) -> Option<Self> {
        Self::ALL.into_iter().find(|&event| event.code() == code)
    }
}

/// The service's attachment generation is independent of the controller run generation.
/// Value snapshot for platform persistence; the owner remains the only transition authority.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct VpnSnapshot {
    pub active: bool,
    pub generation: i32,
}

pub struct Vpn {
    active: bool,
    generation: i32,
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

    /// Wire token `[active, generation]`.
    #[cfg(test)]
    pub(crate) fn decode(words: &[i64]) -> Option<Self> {
        let [active, generation] = words.get(..2)?.try_into().ok()?;
        if !(0..=1).contains(&active) || generation != generation as i32 as i64 {
            return None;
        }
        Some(Self {
            active: active != 0,
            generation: generation as i32,
        })
    }

    #[cfg(test)]
    pub(crate) fn encode(&self) -> [i64; 2] {
        [self.active as i64, i64::from(self.generation)]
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

/// Event codes crossing the JNI boundary (`NativeCarPlayController_proofEvent`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ProofEvent {
    /// Open a handshake epoch and reset the confirmation factors.
    Begin,
    /// Bind a session; clears stale confirmation factors but keeps the epoch open.
    Activate,
    /// Record the authenticated factor and confirm if both factors are present.
    Authenticated,
    /// Record the rendered factor and confirm if both factors are present.
    Rendered,
    /// End the session for a matching generation; keeps the epoch open.
    End,
    /// Forget the epoch and every factor.
    Clear,
    /// Whether a session is bound for this generation.
    HasActiveSession,
    /// Whether a frame has rendered for a bound session of this generation.
    HasRenderedFrame,
}

#[cfg(test)]
impl ProofEvent {
    const ALL: [ProofEvent; 8] = [
        ProofEvent::Begin,
        ProofEvent::Activate,
        ProofEvent::Authenticated,
        ProofEvent::Rendered,
        ProofEvent::End,
        ProofEvent::Clear,
        ProofEvent::HasActiveSession,
        ProofEvent::HasRenderedFrame,
    ];

    fn code(self) -> i64 {
        match self {
            ProofEvent::Begin => 0,
            ProofEvent::Activate => 1,
            ProofEvent::Authenticated => 2,
            ProofEvent::Rendered => 3,
            ProofEvent::End => 4,
            ProofEvent::Clear => 5,
            ProofEvent::HasActiveSession => 6,
            ProofEvent::HasRenderedFrame => 7,
        }
    }

    pub(crate) fn from_code(code: i64) -> Option<Self> {
        Self::ALL.into_iter().find(|&event| event.code() == code)
    }
}

/// Generation-scoped connection proof with two confirmation factors.
///
/// The wire token `[generation, flags]` packs four bits; they are named fields
/// here: `opened` (bit 3), `active_session` (bit 0), `authenticated` (bit 1) and
/// `rendered` (bit 2). Confirmation requires both factors plus an open epoch.
/// Value snapshot for platform persistence; the owner remains the only transition authority.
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
    /// Handshake epoch opened by `Begin`; cleared when confirmation succeeds.
    opened: bool,
    /// A session was bound by `Activate`; gates `Authenticated` and `HasActiveSession`.
    active_session: bool,
    /// Authenticated report observed (one confirmation factor).
    authenticated: bool,
    /// Rendered-frame report observed (the other confirmation factor).
    rendered: bool,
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

    /// Wire token `[generation, flags]` with `flags` in `0..16`.
    #[cfg(test)]
    pub(crate) fn decode(words: &[i64]) -> Option<Self> {
        let [generation, flags] = words.get(..2)?.try_into().ok()?;
        if generation != generation as i32 as i64 || !(0..16).contains(&flags) {
            return None;
        }
        Some(Self {
            generation: generation as i32,
            opened: flags & 8 != 0,
            active_session: flags & 1 != 0,
            authenticated: flags & 2 != 0,
            rendered: flags & 4 != 0,
        })
    }

    #[cfg(test)]
    pub(crate) fn encode(&self) -> [i64; 2] {
        let mut flags = 0;
        if self.opened {
            flags |= 8;
        }
        if self.active_session {
            flags |= 1;
        }
        if self.authenticated {
            flags |= 2;
        }
        if self.rendered {
            flags |= 4;
        }
        [i64::from(self.generation), flags]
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
        // Kotlin WiredStartWatchdog reads these indices; the values are the core's single source.
        assert_eq!(timing_policy(TimingPolicy::WiredStart), 30_000);
        assert_eq!(timing_policy(TimingPolicy::WiredStartHold), 45_000);
    }

    #[test]
    fn enum_codes_map_both_ways_and_reject_unknown_codes() {
        for code in 1..=23 {
            let event = EventCode::from_code(code).expect("known event code");
            assert_eq!(event.code(), code);
        }
        assert_eq!(EventCode::from_code(0), None);
        assert_eq!(EventCode::from_code(24), None);
        assert_eq!(EventCode::from_code(-1), None);

        for code in 0..=9 {
            let decision = DecisionCode::from_code(code).expect("known decision code");
            assert_eq!(decision.code(), code);
        }
        assert_eq!(DecisionCode::from_code(10), None);
        assert_eq!(DecisionCode::from_code(-1), None);

        for code in 0..=3 {
            let event = KeyEventCode::from_code(code).expect("known key-event code");
            assert_eq!(event.code(), code);
        }
        assert_eq!(KeyEventCode::from_code(4), None);
        assert_eq!(KeyEventCode::from_code(-1), None);

        for code in 0..=6 {
            let phase = Phase::from_code(code).expect("known phase code");
            assert_eq!(phase.code(), code);
        }
        assert_eq!(Phase::from_code(7), None);
    }

    #[test]
    fn encode_decode_roundtrip_preserves_every_field() {
        let mut state = ControllerState::new(true, true);
        state.event(EventCode::BeginMfi, 0, false);
        state.event(EventCode::BeginWireless, 0, false);
        state.event(EventCode::BeginDataPaths, 0, false);
        state.event(EventCode::SessionActive, 0, true);
        state.event(EventCode::StartSent, 12345, true);
        state.event(EventCode::AwaitRadioReturn, 0, false);
        state.event(EventCode::ReportPrerequisiteFailure, 0, false);
        state.event(EventCode::BeginVpnBind, 0, false);
        state.event(EventCode::InvalidateAvailability, 0, false);
        state.event(EventCode::InvalidatePermission, 0, false);
        state.key(
            KeyEventCode::ClaimPlatformGrant,
            "grant".encode_utf16().collect(),
        );
        state.key(
            KeyEventCode::PlatformGrantStarted,
            "pending".encode_utf16().collect(),
        );

        let words = state.encode();
        let decoded = ControllerState::decode(&words).expect("valid token");
        assert_eq!(decoded.encode(), words, "encode(decode(x)) must equal x");
        assert!(decoded.wireless);
        assert!(decoded.location);
        assert!(decoded.wired_active);
        assert!(decoded.wired_start_sent);
        assert_eq!(decoded.wired_start_sent_at_nanos, 12345);
        assert!(decoded.radio_return);
        assert!(decoded.prerequisite_failed);
        assert!(decoded.vpn_bound);
        assert_eq!(decoded.phase, Phase::DataPaths);
        assert_eq!(
            decoded.grant_attempts,
            vec!["grant".encode_utf16().collect::<Vec<_>>()]
        );
        assert_eq!(
            decoded.pending_grants,
            vec!["pending".encode_utf16().collect::<Vec<_>>()]
        );

        // Header-only decode must agree with the full decode for scalar gates.
        let header_only = ControllerState::decode_header(&words).expect("valid header");
        assert_eq!(header_only.phase.code(), decoded.phase.code());
        assert_eq!(header_only.query(1), decoded.query(1));
        assert_eq!(header_only.query(2), decoded.query(2));
    }

    #[test]
    fn generation_bumps_wrap_as_i32_and_unknown_phase_is_rejected() {
        let mut state = ControllerState::new(false, false);
        state.wireless_generation = i32::MAX;
        assert_eq!(
            state.event(EventCode::InvalidateWireless, 0, false),
            i64::from(i32::MIN)
        );
        assert_eq!(state.query(3), i64::from(i32::MIN));

        let mut words = ControllerState::new(false, false).encode();
        words[2] = 7; // out of the valid 0..=6 phase range
        assert!(ControllerState::decode(&words).is_none());
        assert!(ControllerState::decode_header(&words).is_none());
    }

    #[test]
    fn closed_controller_rejects_repeated_startup_events_in_every_phase() {
        for wireless in [false, true] {
            for phase in 0..=6 {
                let mut state = ControllerState::new(wireless, true);
                state.phase = Phase::from_code(phase).unwrap();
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
                let closed = state.encode();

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
                        assert_eq!(state.encode(), closed, "{event:?} after close in {phase}");
                    }
                }
            }
        }
    }

    #[test]
    fn open_startup_events_preserve_phase_transitions_and_wrapping_counters() {
        let max = i64::from(i32::MAX);
        let min = i64::from(i32::MIN);
        for phase in 0..=6 {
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
                state.phase = Phase::from_code(phase).unwrap();
                state.diagnostic_run = i32::MAX;
                state.wireless_generation = i32::MAX;
                state.availability_generation = i32::MAX;
                state.permission_generation = i32::MAX;
                state.reenumeration_attempts = i32::MAX;
                let mut expected = state.encode();
                expected[2] = next_phase.code();
                expected[3..8].copy_from_slice(&counters);
                assert_eq!(state.event(event, 0, false), result);
                assert_eq!(state.encode(), expected, "{event:?} from phase {phase}");
            }
        }
    }

    #[test]
    fn open_wired_control_and_vpn_bind_keep_their_existing_gates() {
        for phase in 0..=6 {
            let mut state = ControllerState::new(false, false);
            state.phase = Phase::from_code(phase).unwrap();
            state.diagnostic_run = 7;
            let before = state.encode();
            assert_eq!(state.event(EventCode::BeginWiredControl, 6, false), 0);
            assert_eq!(state.encode(), before, "stale run in phase {phase}");

            let accepted = matches!(state.phase, Phase::DataPaths | Phase::WiredControl);
            for _ in 0..2 {
                assert_eq!(
                    state.event(EventCode::BeginWiredControl, 7, false),
                    accepted as i64
                );
                if accepted {
                    assert_eq!(state.phase, Phase::WiredControl);
                } else {
                    assert_eq!(state.encode(), before);
                }
            }

            assert_eq!(state.event(EventCode::BeginVpnBind, 0, false), 1);
            assert!(state.vpn_bound);
            let bound = state.encode();
            assert_eq!(state.event(EventCode::BeginVpnBind, 0, false), 0);
            assert_eq!(state.encode(), bound);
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
        let mut expected = state.encode();
        // Invalidations intentionally advance on every call, including repeated teardown.
        for (event, field) in [
            (EventCode::InvalidateWireless, 4),
            (EventCode::InvalidateAvailability, 5),
            (EventCode::InvalidatePermission, 6),
        ] {
            for generation in [i32::MIN, i32::MIN + 1] {
                expected[field] = i64::from(generation);
                assert_eq!(state.event(event, 0, false), i64::from(generation));
                assert_eq!(state.encode(), expected);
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
            let closed = state.encode();
            assert_eq!(state.event(EventCode::BeginClose, 0, false), 0);
            assert_eq!(state.encode(), closed);

            for (event, result) in [
                (vpn_cleanup, first_result),
                (EventCode::ResetPermissionClaim, 0),
                (EventCode::ConsumeRadioReturn, 1),
                (EventCode::SessionActive, 0),
                (EventCode::StartSent, 0),
            ] {
                assert_eq!(state.event(event, 0, false), result);
                let cleaned = state.encode();
                assert_eq!(state.event(event, 0, false), 0);
                assert_eq!(state.encode(), cleaned, "repeat {event:?}");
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
            let cleaned = state.encode();
            assert_eq!(state.event(EventCode::ResetIphoneDiscovery, 0, false), 0);
            assert_eq!(state.encode(), cleaned);
            assert!(state.closed);
            assert_eq!(state.phase, Phase::Reenumeration);
        }
    }

    #[test]
    fn vpn_and_proof_enum_codes_map_both_ways() {
        for code in 0..=4 {
            let event = VpnEvent::from_code(code).expect("known vpn code");
            assert_eq!(event.code(), code);
        }
        assert_eq!(VpnEvent::from_code(5), None);
        assert_eq!(VpnEvent::from_code(-1), None);

        for code in 0..=7 {
            let event = ProofEvent::from_code(code).expect("known proof code");
            assert_eq!(event.code(), code);
        }
        assert_eq!(ProofEvent::from_code(8), None);
        assert_eq!(ProofEvent::from_code(-1), None);
    }

    #[test]
    fn proof_flag_encoding_matches_the_original_bitfield() {
        // Mirrors the previous raw flag arithmetic: bit3 opened, bit0 active,
        // bit1 authenticated, bit2 rendered.
        let mut proof = Proof::new();
        assert_eq!(proof.encode(), [-1, 0]);
        assert!(proof.event(ProofEvent::Begin, 5, false));
        assert_eq!(proof.encode(), [5, 8]);
        // Authenticated is rejected before a session is activated.
        assert!(!proof.event(ProofEvent::Authenticated, 5, false));
        assert_eq!(proof.encode(), [5, 8]);
        // Activate keeps only the epoch bit and sets active_session.
        assert!(proof.event(ProofEvent::Activate, 5, false));
        assert_eq!(proof.encode(), [5, 9]);
        // Authenticated records its factor but does not confirm until Rendered.
        assert!(!proof.event(ProofEvent::Authenticated, 5, false));
        assert_eq!(proof.encode(), [5, 11]);
        // Rendered completes both factors and clears the epoch bit.
        assert!(proof.event(ProofEvent::Rendered, 5, true));
        assert_eq!(proof.encode(), [5, 7]);
        assert!(proof.event(ProofEvent::HasActiveSession, 5, false));
        assert!(proof.event(ProofEvent::HasRenderedFrame, 5, false));
        // End clears the session/factor bits but keeps the epoch bit.
        assert!(proof.event(ProofEvent::End, 5, true));
        assert_eq!(proof.encode(), [5, 0]);
        assert!(proof.event(ProofEvent::Clear, 0, false));
        assert_eq!(proof.encode(), [-1, 0]);
        assert_eq!(
            Proof::decode(&proof.encode()).unwrap().encode(),
            proof.encode()
        );
    }

    #[test]
    fn vpn_token_roundtrips_and_matches_original_generation_rules() {
        let mut vpn = Vpn::new();
        assert_eq!(vpn.encode(), [0, 0]);
        assert_eq!(vpn.event(VpnEvent::PrepareAttach, 0, false), 0);
        assert_eq!(vpn.event(VpnEvent::PrepareAttach, 0, true), 1);
        assert_eq!(vpn.event(VpnEvent::BeginAttach, 0, true), 1);
        assert_eq!(vpn.encode(), [1, 1]);
        assert_eq!(vpn.event(VpnEvent::PrepareAttach, 0, true), 2);
        assert_eq!(vpn.event(VpnEvent::Current, 1, true), 1);
        assert_eq!(vpn.event(VpnEvent::Current, 2, true), 0);
        assert_eq!(vpn.event(VpnEvent::Release, 0, true), 2);
        assert_eq!(vpn.encode(), [0, 2]);
        assert_eq!(Vpn::decode(&vpn.encode()).unwrap().encode(), vpn.encode());

        // Actual release remains valid after the controller owner is no longer current.
        // Each completion invalidates the attachment generation, even if already released.
        vpn.generation = i32::MAX - 1;
        assert_eq!(vpn.event(VpnEvent::BeginAttach, 0, true), i32::MAX);
        for generation in [i32::MIN, i32::MIN + 1] {
            assert_eq!(vpn.event(VpnEvent::Release, 0, false), generation);
            assert_eq!(vpn.encode(), [0, i64::from(generation)]);
        }
    }
}
