use carplay_core::session::controller::dashboard::{
    Dashboard, DashboardDecision, DashboardEvent, DashboardSnapshot,
};
use carplay_core::session::controller::{
    configuration, dashboard, expected_control_close, handoff_in_progress, timing_policy,
    wireless_close_plan, ConfigurationAction, ControlCloseFacts, ControllerState,
    ControllerStateSnapshot, Decision, Event, EventResult, KeyEventCode, Phase, Proof, ProofEvent,
    ProofSnapshot, TeardownAction, TimingPolicy, Vpn, VpnAttach, VpnEffect, VpnEvent, VpnSnapshot,
    WirelessCloseAction,
};

use jni_sys::{
    jboolean, jclass, jint, jintArray, jlong, jlongArray, jobjectArray, jstring, JNIEnv,
};
use std::ptr::null_mut;

const HEADER: usize = 14;
const CLOSED: i64 = 1;
const PERMISSION: i64 = 2;
const VPN_BOUND: i64 = 4;
const RADIO_RETURN: i64 = 8;
const PREREQUISITE_FAILED: i64 = 16;
const WIRED_ACTIVE: i64 = 32;

trait ControllerStateToken: Sized {
    fn valid_header(h: &[i64; HEADER]) -> bool;
    fn from_header(
        header: &[i64; HEADER],
        grant_attempts: Vec<Vec<u16>>,
        pending_grants: Vec<Vec<u16>>,
    ) -> Option<Self>;
    fn decode(words: &[i64]) -> Option<Self>;
    fn decode_header(words: &[i64]) -> Option<Self>;
    fn encode(&self) -> Vec<i64>;
}

impl ControllerStateToken for ControllerState {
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

    fn from_header(
        header: &[i64; HEADER],
        grant_attempts: Vec<Vec<u16>>,
        pending_grants: Vec<Vec<u16>>,
    ) -> Option<Self> {
        Some(Self::from_snapshot(ControllerStateSnapshot {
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
        }))
    }

    fn decode(words: &[i64]) -> Option<Self> {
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

    fn decode_header(words: &[i64]) -> Option<Self> {
        let header: [i64; HEADER] = words.get(..HEADER)?.try_into().ok()?;
        if !Self::valid_header(&header) {
            return None;
        }
        Self::from_header(&header, Vec::new(), Vec::new())
    }

    fn encode(&self) -> Vec<i64> {
        let state = self.snapshot();
        let mut header = [0; HEADER];
        header[0] = state.wireless as i64 | ((state.location as i64) << 1);
        let mut flags = 0;
        if state.closed {
            flags |= CLOSED;
        }
        if state.permission {
            flags |= PERMISSION;
        }
        if state.vpn_bound {
            flags |= VPN_BOUND;
        }
        if state.radio_return {
            flags |= RADIO_RETURN;
        }
        if state.prerequisite_failed {
            flags |= PREREQUISITE_FAILED;
        }
        if state.wired_active {
            flags |= WIRED_ACTIVE;
        }
        header[1] = flags;
        header[2] = state.phase.code();
        header[3] = i64::from(state.diagnostic_run);
        header[4] = i64::from(state.wireless_generation);
        header[5] = i64::from(state.availability_generation);
        header[6] = i64::from(state.permission_generation);
        header[7] = i64::from(state.reenumeration_attempts);
        header[8] = state.wired_start_sent as i64;
        header[9] = state.wired_start_sent_at_nanos;
        header[10] = state.reenumeration_waiting as i64;
        header[11] = state.reenumeration_started_at;
        header[12] = state.grant_attempts.len() as i64;
        header[13] = state.pending_grants.len() as i64;
        let mut words = header.to_vec();
        for key in state.grant_attempts.iter().chain(&state.pending_grants) {
            words.push(key.len() as i64);
            words.extend(key.iter().map(|&unit| unit as i64));
        }
        words
    }
}

trait VpnToken: Sized {
    fn decode(words: &[i64]) -> Option<Self>;
    fn encode(&self) -> [i64; 2];
}

impl VpnToken for Vpn {
    fn decode(words: &[i64]) -> Option<Self> {
        let [active, generation] = words.get(..2)?.try_into().ok()?;
        if !(0..=1).contains(&active) || generation != generation as i32 as i64 {
            return None;
        }
        Some(Self::from_snapshot(VpnSnapshot {
            active: active != 0,
            generation: generation as i32,
        }))
    }

    fn encode(&self) -> [i64; 2] {
        let state = self.snapshot();
        [state.active as i64, i64::from(state.generation)]
    }
}

trait ProofToken: Sized {
    fn decode(words: &[i64]) -> Option<Self>;
    fn encode(&self) -> [i64; 2];
}

impl ProofToken for Proof {
    fn decode(words: &[i64]) -> Option<Self> {
        let [generation, flags] = words.get(..2)?.try_into().ok()?;
        if generation != generation as i32 as i64 || !(0..16).contains(&flags) {
            return None;
        }
        Some(Self::from_snapshot(ProofSnapshot {
            generation: generation as i32,
            opened: flags & 8 != 0,
            active_session: flags & 1 != 0,
            authenticated: flags & 2 != 0,
            rendered: flags & 4 != 0,
        }))
    }

    fn encode(&self) -> [i64; 2] {
        let state = self.snapshot();
        let mut flags = 0;
        if state.opened {
            flags |= 8;
        }
        if state.active_session {
            flags |= 1;
        }
        if state.authenticated {
            flags |= 2;
        }
        if state.rendered {
            flags |= 4;
        }
        [i64::from(state.generation), flags]
    }
}

trait DashboardToken: Sized {
    fn decode(words: &[i64]) -> Option<Self>;
    fn encode(&self) -> Vec<i64>;
}

impl DashboardToken for Dashboard {
    fn decode(words: &[i64]) -> Option<Self> {
        if words.len() < 4
            || words[0] != words[0] as i32 as i64
            || !words[1..4].iter().all(|v| (0..=1).contains(v))
            || (words[3] == 0 && words.len() != 4)
            || !words[4..].iter().all(|v| (0..=65535).contains(v))
        {
            return None;
        }
        Some(Self::from_snapshot(DashboardSnapshot {
            epoch: words[0] as i32,
            shown: words[1] != 0,
            physical: words[2] != 0,
            accepted_url: (words[3] != 0).then(|| words[4..].iter().map(|&v| v as u16).collect()),
        }))
    }

    fn encode(&self) -> Vec<i64> {
        let state = self.snapshot();
        let mut words = vec![
            state.epoch as i64,
            state.shown as i64,
            state.physical as i64,
            state.accepted_url.is_some() as i64,
        ];
        if let Some(url) = &state.accepted_url {
            words.extend(url.iter().map(|&unit| unit as i64));
        }
        words
    }
}

trait PhaseCode: Sized {
    fn code(self) -> i64;
    fn from_code(code: i64) -> Option<Self>;
}

impl PhaseCode for Phase {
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

#[derive(Clone, Copy)]
enum EventCode {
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

trait EventCodeCode: Sized {
    const ALL: [EventCode; 23];
    fn code(self) -> i64;
    fn from_code(code: i64) -> Option<Self>;
}

impl EventCodeCode for EventCode {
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

    fn from_code(code: i64) -> Option<Self> {
        Self::ALL.into_iter().find(|&event| event.code() == code)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum DecisionCode {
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

trait DecisionCodeCode: Sized {
    const ALL: [DecisionCode; 10];
    fn code(self) -> i64;
    fn from_code(code: i64) -> Option<Self>;
}

impl DecisionCodeCode for DecisionCode {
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

    fn from_code(code: i64) -> Option<Self> {
        Self::ALL
            .into_iter()
            .find(|&decision| decision.code() == code)
    }
}

trait KeyEventCodeCode: Sized {
    const ALL: [KeyEventCode; 4];
    fn code(self) -> i64;
    fn from_code(code: i64) -> Option<Self>;
}

impl KeyEventCodeCode for KeyEventCode {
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

    fn from_code(code: i64) -> Option<Self> {
        Self::ALL.into_iter().find(|&event| event.code() == code)
    }
}

trait VpnEventCode: Sized {
    const ALL: [VpnEvent; 5];
    fn code(self) -> i64;
    fn from_code(code: i64) -> Option<Self>;
}

impl VpnEventCode for VpnEvent {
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

    fn from_code(code: i64) -> Option<Self> {
        Self::ALL.into_iter().find(|&event| event.code() == code)
    }
}

trait ProofEventCode: Sized {
    const ALL: [ProofEvent; 8];
    fn code(self) -> i64;
    fn from_code(code: i64) -> Option<Self>;
}

impl ProofEventCode for ProofEvent {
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

    fn from_code(code: i64) -> Option<Self> {
        Self::ALL.into_iter().find(|&event| event.code() == code)
    }
}

#[derive(Clone, Copy)]
enum DashboardTransition {
    CommitSelection,
    CommitRestore,
    BeginVisibility,
    CommitVisibility,
    SetPhysicalVisible,
    Close,
}

trait DashboardTransitionCode: Sized {
    const ALL: [DashboardTransition; 6];
    fn code(self) -> i64;
    fn from_code(code: i64) -> Option<Self>;
}

impl DashboardTransitionCode for DashboardTransition {
    const ALL: [DashboardTransition; 6] = [
        DashboardTransition::CommitSelection,
        DashboardTransition::CommitRestore,
        DashboardTransition::BeginVisibility,
        DashboardTransition::CommitVisibility,
        DashboardTransition::SetPhysicalVisible,
        DashboardTransition::Close,
    ];

    fn code(self) -> i64 {
        match self {
            DashboardTransition::CommitSelection => 0,
            DashboardTransition::CommitRestore => 1,
            DashboardTransition::BeginVisibility => 2,
            DashboardTransition::CommitVisibility => 3,
            DashboardTransition::SetPhysicalVisible => 4,
            DashboardTransition::Close => 5,
        }
    }

    fn from_code(code: i64) -> Option<Self> {
        Self::ALL
            .into_iter()
            .find(|&operation| operation.code() == code)
    }
}

#[derive(Clone, Copy)]
enum DashboardQuery {
    Selection,
    Visibility,
    CommitResult,
}

trait DashboardQueryCode: Sized {
    const ALL: [DashboardQuery; 3];
    fn code(self) -> i64;
    fn from_code(code: i64) -> Option<Self>;
}

impl DashboardQueryCode for DashboardQuery {
    const ALL: [DashboardQuery; 3] = [
        DashboardQuery::Selection,
        DashboardQuery::Visibility,
        DashboardQuery::CommitResult,
    ];

    fn code(self) -> i64 {
        match self {
            DashboardQuery::Selection => 0,
            DashboardQuery::Visibility => 1,
            DashboardQuery::CommitResult => 3,
        }
    }

    fn from_code(code: i64) -> Option<Self> {
        Self::ALL
            .into_iter()
            .find(|&operation| operation.code() == code)
    }
}

unsafe fn invalid(env: *mut JNIEnv) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        (f.ThrowNew.unwrap())(env, class, c"Invalid controller lifecycle value".as_ptr());
    }
}
unsafe fn long_array(env: *mut JNIEnv, values: &[i64]) -> jlongArray {
    let f = &**env;
    let array = (f.NewLongArray.unwrap())(env, values.len() as jint);
    if !array.is_null() {
        (f.SetLongArrayRegion.unwrap())(env, array, 0, values.len() as jint, values.as_ptr());
    }
    array
}
unsafe fn int_array(env: *mut JNIEnv, values: &[i32]) -> jintArray {
    let f = &**env;
    let array = (f.NewIntArray.unwrap())(env, values.len() as jint);
    if !array.is_null() {
        (f.SetIntArrayRegion.unwrap())(env, array, 0, values.len() as jint, values.as_ptr());
    }
    array
}
unsafe fn value_array(env: *mut JNIEnv, owner: jobjectArray) -> Option<jlongArray> {
    let f = &**env;
    if owner.is_null() || (f.GetArrayLength.unwrap())(env, owner) != 1 {
        invalid(env);
        return None;
    }
    let array = (f.GetObjectArrayElement.unwrap())(env, owner, 0);
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    if array.is_null() {
        invalid(env);
        None
    } else {
        Some(array)
    }
}
unsafe fn read(env: *mut JNIEnv, owner: jobjectArray) -> Option<ControllerState> {
    let array = value_array(env, owner)?;
    let f = &**env;
    let size = (f.GetArrayLength.unwrap())(env, array);
    if size < HEADER as jint {
        invalid(env);
        return None;
    }
    let mut words = vec![0; size as usize];
    (f.GetLongArrayRegion.unwrap())(env, array, 0, size, words.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    let state = ControllerState::decode(&words);
    if state.is_none() {
        invalid(env);
    }
    state
}
unsafe fn save(env: *mut JNIEnv, owner: jobjectArray, state: &ControllerState) {
    let array = long_array(env, &state.encode());
    if !array.is_null() {
        ((**env).SetObjectArrayElement.unwrap())(env, owner, 0, array);
    }
}
unsafe fn read_header(env: *mut JNIEnv, owner: jobjectArray) -> Option<ControllerState> {
    let array = value_array(env, owner)?;
    let f = &**env;
    if (f.GetArrayLength.unwrap())(env, array) < HEADER as jint {
        invalid(env);
        return None;
    }
    let mut header = [0; HEADER];
    (f.GetLongArrayRegion.unwrap())(env, array, 0, HEADER as jint, header.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    let state = ControllerState::decode_header(&header);
    if state.is_none() {
        invalid(env);
    }
    state
}
unsafe fn pair(env: *mut JNIEnv, token: jlongArray) -> Option<[i64; 2]> {
    let f = &**env;
    if token.is_null() || (f.GetArrayLength.unwrap())(env, token) != 2 {
        invalid(env);
        return None;
    }
    let mut words = [0; 2];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, 2, words.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(words)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_create(
    env: *mut JNIEnv,
    _class: jclass,
    wireless: jboolean,
    location: jboolean,
) -> jlongArray {
    long_array(
        env,
        &ControllerState::new(wireless != 0, location != 0).encode(),
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_query(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
    field: jint,
) -> jlong {
    read_header(env, owner)
        .map(|state| {
            let snapshot = state.snapshot();
            match field {
                0 => snapshot.closed as i64,
                1 => snapshot.phase.code(),
                2 => snapshot.diagnostic_run as i64,
                3 => snapshot.wireless_generation as i64,
                4 => snapshot.availability_generation as i64,
                5 => snapshot.permission_generation as i64,
                6 => snapshot.reenumeration_attempts as i64,
                7 => snapshot.wired_active as i64,
                8 => snapshot.wired_start_sent as i64,
                9 => snapshot.wired_start_sent_at_nanos,
                10 => snapshot.vpn_bound as i64,
                _ => 0,
            }
        })
        .unwrap_or(0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_event(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
    event: jint,
    value: jlong,
    present: jboolean,
) -> jlong {
    let Some(mut state) = read(env, owner) else {
        return 0;
    };
    let result = match EventCode::from_code(event as i64) {
        Some(code) => {
            let event = match code {
                EventCode::BeginMfi => Event::BeginMfi,
                EventCode::BeginIphone => Event::BeginIphone,
                EventCode::BeginWireless => Event::BeginWireless,
                EventCode::BeginClose => Event::BeginClose,
                EventCode::BeginReenumeration => Event::BeginReenumeration,
                EventCode::BeginDataPaths => Event::BeginDataPaths,
                EventCode::BeginWiredControl => Event::BeginWiredControl { run: value },
                EventCode::ResetIphoneDiscovery => Event::ResetIphoneDiscovery,
                EventCode::ResetPermissionClaim => Event::ResetPermissionClaim,
                EventCode::ClaimPermission => Event::ClaimPermission,
                EventCode::PermissionDenied => Event::PermissionDenied,
                EventCode::InvalidateAvailability => Event::InvalidateAvailability,
                EventCode::InvalidatePermission => Event::InvalidatePermission,
                EventCode::InvalidateWireless => Event::InvalidateWireless,
                EventCode::AwaitRadioReturn => Event::AwaitRadioReturn,
                EventCode::ConsumeRadioReturn => Event::ConsumeRadioReturn,
                EventCode::ReportPrerequisiteFailure => Event::ReportPrerequisiteFailure,
                EventCode::SessionActive => Event::SessionActive {
                    active: present != 0,
                },
                EventCode::StartSent => Event::StartSent {
                    at_nanos: value,
                    sent: present != 0,
                },
                EventCode::BeginVpnBind => Event::BeginVpnBind,
                EventCode::VpnBindFailed => Event::VpnBindFailed,
                EventCode::BeginVpnUnbind => Event::BeginVpnUnbind,
                EventCode::IphoneNotListed => Event::IphoneNotListed { now_millis: value },
            };
            match state.apply(event) {
                EventResult::Completed => 0,
                EventResult::Accepted(accepted) => accepted as i64,
                EventResult::Generation(generation) => i64::from(generation),
            }
        }
        None => 0,
    };
    save(env, owner, &state);
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_decide(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
    decision: jint,
    value: jlong,
    other: jlong,
    facts: jlong,
) -> jlong {
    let Some(state) = read_header(env, owner) else {
        return 0;
    };
    let Some(decision) = DecisionCode::from_code(decision as i64) else {
        return 0;
    };
    let decision = match decision {
        DecisionCode::WiredCurrent => Decision::WiredCurrent { run: value },
        DecisionCode::CanStartWireless => Decision::CanStartWireless {
            expected: (facts & 1 != 0).then_some(value),
            previous_failed: facts & 2 != 0,
        },
        DecisionCode::CanRestartWireless => Decision::CanRestartWireless {
            same: facts & 1 != 0,
            running: facts & 2 != 0,
        },
        DecisionCode::PermissionPollCurrent => Decision::PermissionPollCurrent {
            generation: value,
            mfi: facts & 1 != 0,
        },
        DecisionCode::AvailabilityPollCurrent => Decision::AvailabilityPollCurrent {
            phase: Phase::from_code(value),
            generation: other,
        },
        DecisionCode::ReenumerationCurrent => Decision::ReenumerationCurrent {
            attempt: value,
            generation: other,
        },
        DecisionCode::PlatformGrantCurrent => Decision::PlatformGrantCurrent {
            phase: Phase::from_code(value),
            generation: other,
        },
        DecisionCode::FailureCurrent => Decision::FailureCurrent {
            generation: (facts & 1 != 0).then_some(value),
        },
        DecisionCode::StatusCurrent => Decision::StatusCurrent {
            generation: (facts & 2 != 0).then_some(value),
            current: facts & 1 != 0,
            failed: facts & 4 != 0,
            live_run: facts & 8 != 0,
            same: facts & 16 != 0,
        },
        DecisionCode::ControlLoopTimeout => return state.control_loop_timeout(),
    };
    state.permits(decision) as i64
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_key(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
    event: jint,
    key: jstring,
) -> jboolean {
    let Some(mut state) = read(env, owner) else {
        return 0;
    };
    let f = &**env;
    if key.is_null() {
        invalid(env);
        return 0;
    }
    let size = (f.GetStringLength.unwrap())(env, key);
    let mut units = vec![0; size as usize];
    (f.GetStringRegion.unwrap())(env, key, 0, size, units.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    let result = match KeyEventCode::from_code(event as i64) {
        Some(code) => state.key(code, units),
        None => false,
    };
    save(env, owner, &state);
    result as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_wirelessDecision(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    operation: jint,
    facts: jint,
) -> jint {
    super::wireless_state::decision(token, operation, facts)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_timingPolicy(
    _env: *mut JNIEnv,
    _class: jclass,
    field: jint,
) -> jlong {
    let policy = match field {
        0 => TimingPolicy::PermissionTimeout,
        1 => TimingPolicy::PermissionPoll,
        2 => TimingPolicy::AvailabilityPoll,
        3 => TimingPolicy::WirelessHandoff,
        4 => TimingPolicy::HotspotStart,
        6 => TimingPolicy::WirelessControl,
        7 => TimingPolicy::VpnConnect,
        8 => TimingPolicy::WirelessTransport,
        9 => TimingPolicy::HotspotHeadStart,
        10 => TimingPolicy::RfcommPreconnectMargin,
        11 => TimingPolicy::ReenumerationWait,
        12 => TimingPolicy::IphoneNotListed,
        13 => TimingPolicy::ExecutorClose,
        14 => TimingPolicy::WiredStart,
        15 => TimingPolicy::WiredStartHold,
        _ => return 0,
    };
    timing_policy(policy)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_permissionDeadline(
    _env: *mut JNIEnv,
    _class: jclass,
    now: jlong,
) -> jlong {
    now.wrapping_add(timing_policy(TimingPolicy::PermissionTimeout).wrapping_mul(1_000_000))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_permissionExpired(
    _env: *mut JNIEnv,
    _class: jclass,
    deadline: jlong,
    now: jlong,
) -> jboolean {
    (now >= deadline) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_teardownPlan(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
) -> jintArray {
    let Some(state) = read(env, owner) else {
        return null_mut();
    };
    int_array(
        env,
        &state
            .teardown_plan()
            .into_iter()
            .map(|action| match action {
                TeardownAction::CloseWirelessStack => 1,
                TeardownAction::CloseCsm => 3,
                TeardownAction::CloseMux => 4,
                TeardownAction::DetachVpn => 5,
                TeardownAction::CloseMfi => 6,
                TeardownAction::CloseLocation => 7,
            })
            .collect::<Vec<_>>(),
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_wirelessClosePlan(
    env: *mut JNIEnv,
    _class: jclass,
    current: jboolean,
) -> jintArray {
    int_array(
        env,
        &wireless_close_plan(current != 0)
            .into_iter()
            .map(|action| match action {
                WirelessCloseAction::TerminateWatchdogs => 1,
                WirelessCloseAction::CloseDiagnostics => 2,
                WirelessCloseAction::ClearConnectionProof => 3,
                WirelessCloseAction::ClearIapTunnelHandler => 4,
                WirelessCloseAction::DetachAirplayService => 5,
                WirelessCloseAction::CloseTunnels => 6,
                WirelessCloseAction::CloseBluetooth => 7,
                WirelessCloseAction::CloseHotspot => 8,
                WirelessCloseAction::TakeBonjour => 9,
                WirelessCloseAction::ClearEndpoint => 10,
            })
            .collect::<Vec<_>>(),
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_handoff(
    _env: *mut JNIEnv,
    _class: jclass,
    requested: jboolean,
    tunnel: jboolean,
    session: jboolean,
) -> jboolean {
    handoff_in_progress(requested != 0, tunnel != 0, session != 0) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_expectedControlClose(
    _env: *mut JNIEnv,
    _class: jclass,
    stage: jint,
    facts: jint,
) -> jboolean {
    expected_control_close(ControlCloseFacts {
        authentication_complete: stage == 3,
        wireless_active: facts & 1 != 0,
        tunnel_ready: facts & 2 != 0,
        io_error: facts & 4 != 0,
        interrupted_io: facts & 8 != 0,
        connection_failure: facts & 16 != 0,
        startup_failure: facts & 32 != 0,
    }) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_configuration(
    _env: *mut JNIEnv,
    _class: jclass,
    found: jboolean,
    mode: jboolean,
    started: jboolean,
    tried: jint,
    maximum: jint,
) -> jint {
    match configuration(found != 0, mode != 0, started != 0, tried, maximum) {
        ConfigurationAction::Use => 0,
        ConfigurationAction::UseWithoutAppleEthernet => 1,
        ConfigurationAction::RequestTransition => 2,
        ConfigurationAction::Reject => 3,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_configurationFallback(
    _env: *mut JNIEnv,
    _class: jclass,
    found: jboolean,
    mode: jboolean,
    started: jboolean,
) -> jboolean {
    (found != 0 && (mode == 0 || started != 0)) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_vpnCreate(
    env: *mut JNIEnv,
    _class: jclass,
) -> jlongArray {
    long_array(env, &Vpn::new().encode())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_vpnQuery(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    field: jint,
) -> jint {
    let Some(words) = pair(env, token) else {
        return 0;
    };
    let Some(state) = Vpn::decode(&words) else {
        invalid(env);
        return 0;
    };
    if field == 0 {
        state.snapshot().active as jint
    } else {
        state.snapshot().generation
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_vpnEvent(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    event: jint,
    generation: jint,
    current: jboolean,
) -> jint {
    let Some(words) = pair(env, token) else {
        return 0;
    };
    let Some(mut state) = Vpn::decode(&words) else {
        invalid(env);
        return 0;
    };
    let result = match VpnEvent::from_code(event as i64) {
        Some(code) => match state.apply(code, generation, current != 0) {
            VpnEffect::Prepare(VpnAttach::StaleOwner) => 0,
            VpnEffect::Prepare(VpnAttach::Attach) => 1,
            VpnEffect::Prepare(VpnAttach::AlreadyAttached) => 2,
            VpnEffect::Generation(generation) => generation,
            VpnEffect::Matches(matches) => matches as jint,
        },
        None => 0,
    };
    ((**env).SetLongArrayRegion.unwrap())(env, token, 0, 2, state.encode().as_ptr());
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_proofCreate(
    env: *mut JNIEnv,
    _class: jclass,
) -> jlongArray {
    long_array(env, &Proof::new().encode())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeCarPlayController_proofEvent(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    event: jint,
    generation: jint,
    same_session: jboolean,
) -> jboolean {
    let Some(words) = pair(env, token) else {
        return 0;
    };
    let Some(mut proof) = Proof::decode(&words) else {
        invalid(env);
        return 0;
    };
    let result = match ProofEvent::from_code(event as i64) {
        Some(code) => proof.event(code, generation, same_session != 0),
        None => false,
    };
    ((**env).SetLongArrayRegion.unwrap())(env, token, 0, 2, proof.encode().as_ptr());
    result as jboolean
}

unsafe fn dashboard_read(env: *mut JNIEnv, token: jlongArray) -> Option<dashboard::Dashboard> {
    let f = &**env;
    if token.is_null() {
        invalid(env);
        return None;
    }
    let size = (f.GetArrayLength.unwrap())(env, token);
    let mut words = vec![0; size as usize];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, size, words.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    let state = dashboard::Dashboard::decode(&words);
    if state.is_none() {
        invalid(env);
    }
    state
}

unsafe fn dashboard_url(env: *mut JNIEnv, url: jstring) -> Option<Vec<u16>> {
    if url.is_null() {
        return None;
    }
    let f = &**env;
    let size = (f.GetStringLength.unwrap())(env, url);
    let mut units = vec![0; size as usize];
    (f.GetStringRegion.unwrap())(env, url, 0, size, units.as_mut_ptr());
    Some(units)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeControllerDashboard_create(
    env: *mut JNIEnv,
    _class: jclass,
    url: jstring,
) -> jlongArray {
    long_array(
        env,
        &dashboard::Dashboard::new(dashboard_url(env, url)).encode(),
    )
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeControllerDashboard_transition(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    operation: jint,
    url: jstring,
    first: jboolean,
    second: jboolean,
    stream: jint,
) -> jlongArray {
    let Some(mut state) = dashboard_read(env, token) else {
        return null_mut();
    };
    if let Some(operation) = DashboardTransition::from_code(operation as i64) {
        let url = dashboard_url(env, url);
        state.apply(match operation {
            DashboardTransition::CommitSelection => DashboardEvent::CommitSelection {
                url,
                sent: first != 0,
                current: second != 0,
            },
            DashboardTransition::CommitRestore => DashboardEvent::CommitRestore {
                sent: first != 0,
                current: second != 0,
                stream,
            },
            DashboardTransition::BeginVisibility => DashboardEvent::BeginVisibility {
                same_stream: first != 0,
            },
            DashboardTransition::CommitVisibility => {
                DashboardEvent::CommitVisibility { shown: first != 0 }
            }
            DashboardTransition::SetPhysicalVisible => DashboardEvent::SetPhysicalVisible {
                visible: first != 0,
                closed: second != 0,
            },
            DashboardTransition::Close => DashboardEvent::Close,
        });
    }
    long_array(env, &state.encode())
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeControllerDashboard_query(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    operation: jint,
    first: jboolean,
    second: jboolean,
) -> jlong {
    let Some(state) = dashboard_read(env, token) else {
        return 0;
    };
    match DashboardQuery::from_code(operation as i64) {
        Some(operation) => state.permits(match operation {
            DashboardQuery::Selection => DashboardDecision::Selection {
                same_stream: first != 0,
            },
            DashboardQuery::Visibility => DashboardDecision::Visibility {
                shown: first != 0,
                same_stream: second != 0,
            },
            DashboardQuery::CommitResult => DashboardDecision::CommitResult {
                sent: first != 0,
                current: second != 0,
            },
        }) as i64,
        None => 0,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeControllerDashboard_acceptedUrl(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
) -> jstring {
    let Some(state) = dashboard_read(env, token) else {
        return null_mut();
    };
    let Some(units) = state.accepted_url() else {
        return null_mut();
    };
    ((**env).NewString.unwrap())(env, units.as_ptr(), units.len() as jint)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeControllerDashboard_route(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    same_stream: jboolean,
    stream: jint,
    url: jstring,
    closed: jboolean,
) -> jlong {
    dashboard_read(env, token)
        .map(|state| {
            state
                .route(
                    same_stream != 0,
                    stream,
                    dashboard_url(env, url).as_deref(),
                    closed != 0,
                )
                .map(i64::from)
                .unwrap_or(0x1_0000_0000)
        })
        .unwrap_or(0x1_0000_0000)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeControllerDashboard_permits(
    env: *mut JNIEnv,
    _class: jclass,
    url: jstring,
    physical: jboolean,
    stream: jint,
    shown: jboolean,
    closed: jboolean,
) -> jboolean {
    dashboard::permits(
        dashboard_url(env, url).as_deref(),
        physical != 0,
        stream,
        shown != 0,
        closed != 0,
    ) as jboolean
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn controller_token_preserves_the_header_and_utf16_grants() {
        let mut state = ControllerState::new(true, true);
        for event in [
            Event::BeginMfi,
            Event::BeginWireless,
            Event::BeginDataPaths,
            Event::SessionActive { active: true },
            Event::StartSent {
                at_nanos: 12345,
                sent: true,
            },
            Event::AwaitRadioReturn,
            Event::ReportPrerequisiteFailure,
            Event::BeginVpnBind,
            Event::InvalidateAvailability,
            Event::InvalidatePermission,
        ] {
            state.apply(event);
        }
        state.key(KeyEventCode::ClaimPlatformGrant, vec![0, 0xd800]);
        state.key(KeyEventCode::PlatformGrantStarted, vec![0xdc00, 0xffff]);

        let mut words = state.encode();
        assert_eq!(&words[..3], &[3, 60, 5]);
        assert_eq!(&words[8..10], &[1, 12345]);
        assert_eq!(&words[12..], &[1, 1, 2, 0, 0xd800, 2, 0xdc00, 0xffff]);
        let mut expected = state.snapshot();
        assert_eq!(
            ControllerState::decode(&words).unwrap().snapshot(),
            expected
        );
        expected.grant_attempts.clear();
        expected.pending_grants.clear();
        assert_eq!(
            ControllerState::decode_header(&words).unwrap().snapshot(),
            expected
        );

        words[2] = 7;
        assert!(ControllerState::decode(&words).is_none());
        assert!(ControllerState::decode_header(&words).is_none());
    }

    #[test]
    fn android_operation_codes_preserve_boundaries_and_the_reserved_dashboard_query() {
        macro_rules! bounds {
            ($kind:ident, $low:literal => $first:ident, $high:literal => $last:ident) => {
                assert!($kind::from_code($low - 1).is_none());
                assert!(matches!($kind::from_code($low), Some($kind::$first)));
                assert!(matches!($kind::from_code($high), Some($kind::$last)));
                assert!($kind::from_code($high + 1).is_none());
            };
        }
        bounds!(EventCode, 1 => BeginMfi, 23 => IphoneNotListed);
        bounds!(DecisionCode, 0 => WiredCurrent, 9 => ControlLoopTimeout);
        bounds!(KeyEventCode, 0 => GrantPending, 3 => PlatformGrantFinished);
        bounds!(VpnEvent, 0 => PrepareAttach, 4 => Matches);
        bounds!(ProofEvent, 0 => Begin, 7 => HasRenderedFrame);
        bounds!(Phase, 0 => Initial, 6 => WiredControl);
        bounds!(DashboardTransition, 0 => CommitSelection, 5 => Close);

        assert!(matches!(
            DashboardQuery::from_code(0),
            Some(DashboardQuery::Selection)
        ));
        assert!(matches!(
            DashboardQuery::from_code(1),
            Some(DashboardQuery::Visibility)
        ));
        assert!(DashboardQuery::from_code(2).is_none());
        assert!(matches!(
            DashboardQuery::from_code(3),
            Some(DashboardQuery::CommitResult)
        ));
        assert!(DashboardQuery::from_code(4).is_none());
    }

    #[test]
    fn proof_flag_encoding_matches_the_original_bitfield() {
        let mut proof = Proof::new();
        assert_eq!(proof.encode(), [-1, 0]);
        assert!(proof.event(ProofEvent::Begin, 5, false));
        assert_eq!(proof.encode(), [5, 8]);
        assert!(!proof.event(ProofEvent::Authenticated, 5, false));
        assert_eq!(proof.encode(), [5, 8]);
        assert!(proof.event(ProofEvent::Activate, 5, false));
        assert_eq!(proof.encode(), [5, 9]);
        assert!(!proof.event(ProofEvent::Authenticated, 5, false));
        assert_eq!(proof.encode(), [5, 11]);
        assert!(proof.event(ProofEvent::Rendered, 5, true));
        assert_eq!(proof.encode(), [5, 7]);
        assert!(proof.event(ProofEvent::HasActiveSession, 5, false));
        assert!(proof.event(ProofEvent::HasRenderedFrame, 5, false));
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
    fn vpn_token_preserves_the_active_flag_and_wrapping_generation() {
        let mut vpn = Vpn::new();
        assert_eq!(vpn.encode(), [0, 0]);
        assert_eq!(
            vpn.apply(VpnEvent::PrepareAttach, 0, false),
            VpnEffect::Prepare(VpnAttach::StaleOwner)
        );
        assert_eq!(
            vpn.apply(VpnEvent::PrepareAttach, 0, true),
            VpnEffect::Prepare(VpnAttach::Attach)
        );
        assert_eq!(
            vpn.apply(VpnEvent::BeginAttach, 0, true),
            VpnEffect::Generation(1)
        );
        assert_eq!(vpn.encode(), [1, 1]);
        assert_eq!(
            vpn.apply(VpnEvent::PrepareAttach, 0, true),
            VpnEffect::Prepare(VpnAttach::AlreadyAttached)
        );
        assert_eq!(
            vpn.apply(VpnEvent::Current, 1, true),
            VpnEffect::Matches(true)
        );
        assert_eq!(
            vpn.apply(VpnEvent::Current, 2, true),
            VpnEffect::Matches(false)
        );
        assert_eq!(
            vpn.apply(VpnEvent::Release, 0, true),
            VpnEffect::Generation(2)
        );
        assert_eq!(vpn.encode(), [0, 2]);

        let mut vpn = Vpn::decode(&[0, i64::from(i32::MAX - 1)]).unwrap();
        assert_eq!(
            vpn.apply(VpnEvent::BeginAttach, 0, true),
            VpnEffect::Generation(i32::MAX)
        );
        for generation in [i32::MIN, i32::MIN + 1] {
            assert_eq!(
                vpn.apply(VpnEvent::Release, 0, false),
                VpnEffect::Generation(generation)
            );
            assert_eq!(vpn.encode(), [0, i64::from(generation)]);
        }
    }
}
