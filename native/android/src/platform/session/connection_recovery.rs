use carplay_core::session::connection_recovery::{
    recovery_decision, retain_menu_failure, select_menu_exit, select_usb_fallback,
    should_take_over_usb, update_usb_stop, usb_stopped_matches, ControlEvent, ControlRecovery,
    ControlSnapshot, FailureEvent, FailureFacts, FailureSnapshot, FailureState, HandshakeEvent,
    MenuExit, MenuExitFacts, RecoveryAction, RetainedHandshake, RetryEvent, RetryResult,
    RetrySnapshot, RetryState, StartupFailure, UsbEvent, UsbFallback, UsbState, UsbStopEvent,
    UsbTakeoverFacts, STABLE_SESSION_MILLIS,
};
use jni_sys::{jboolean, jclass, jint, jlong, JNIEnv};

fn retry_read(token: i64) -> RetryState {
    let bits = token as u64;
    RetryState::from_snapshot(RetrySnapshot {
        attempts: bits as u32 as i32,
        startup_retries: ((bits >> 32) & 7) as u8,
        result: match (bits >> 35) & 3 {
            0 => RetryResult::Startup,
            1 => RetryResult::Tunnel,
            2 => RetryResult::Ordinary,
            _ => RetryResult::Exhausted,
        },
    })
}
fn control_read(token: i64) -> ControlRecovery {
    ControlRecovery::from_snapshot(ControlSnapshot {
        reports: token as u32,
        lost: token & (1 << 32) != 0,
    })
}
fn failure_read(token: i64) -> FailureState {
    FailureState::from_snapshot(FailureSnapshot {
        startup_generation: (token as u32 ^ u32::MAX) as i32,
        stopped: token & (1 << 32) != 0,
        duplicate: token & (1 << 33) != 0,
    })
}
fn usb_stop_read(token: i64) -> Option<i32> {
    (token & (1 << 32) != 0).then_some(token as i32)
}
fn usb_read(token: i64) -> UsbState {
    if token == 1 {
        UsbState::Reenumerating
    } else {
        UsbState::Idle
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_action(
    _env: *mut JNIEnv,
    _class: jclass,
    facts: jint,
    startup: jint,
) -> jint {
    // Menu deferral retains terminal failures even when the immediate action is a Wi-Fi reset.
    let decision = recovery_decision(FailureFacts {
        usb_pairing: facts & 1 != 0,
        wifi_reset: facts & 2 != 0,
        retry_forbidden: facts & 4 != 0,
        wireless_unavailable: facts & 8 != 0,
        startup: match startup {
            0 => Some(StartupFailure::HotspotNotReady),
            1 => Some(StartupFailure::FirstTcpTimeout),
            2 => Some(StartupFailure::HotspotConfiguration),
            3 => Some(StartupFailure::BluetoothUnusable),
            4 => Some(StartupFailure::WifiDirectBesideHotspot),
            _ => None,
        },
    });
    let action = match decision.action {
        RecoveryAction::Retry => 0,
        RecoveryAction::StartupRetry => 1,
        RecoveryAction::StartupStop => 2,
        RecoveryAction::UserAction => 3,
        RecoveryAction::WifiReset => 4,
        RecoveryAction::UsbPairing => 5,
    };
    action | if decision.requires_user_action { 8 } else { 0 }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_retryTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
) -> jlong {
    let event = match event {
        0 => RetryEvent::ScheduleStartup,
        1 => RetryEvent::ScheduleTunnel,
        2 => RetryEvent::ScheduleOrdinary,
        3 => RetryEvent::ResetAttempts,
        4 => RetryEvent::ResetStartup,
        _ => return token,
    };
    let mut state = retry_read(token);
    state.apply(event);
    let snapshot = state.snapshot();
    let result = match snapshot.result {
        RetryResult::Startup => 0,
        RetryResult::Tunnel => 1,
        RetryResult::Ordinary => 2,
        RetryResult::Exhausted => 3,
    };
    (snapshot.attempts as u32 as u64 | ((snapshot.startup_retries as u64) << 32) | (result << 35))
        as i64
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_retryQuery(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    field: jint,
) -> jlong {
    let state = retry_read(token);
    match field {
        0 => state.snapshot().attempts as i64,
        1 => state.snapshot().startup_retries as i64,
        2 => (state.snapshot().result == RetryResult::Exhausted) as i64,
        3 => state.delay_millis().unwrap_or(0),
        4 => STABLE_SESSION_MILLIS,
        _ => 0,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_stable(
    _env: *mut JNIEnv,
    _class: jclass,
    first: jlong,
    now: jlong,
) -> jboolean {
    (now.wrapping_sub(first) >= STABLE_SESSION_MILLIS) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_controlTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
) -> jlong {
    let event = match event {
        0 => ControlEvent::Running,
        1 => ControlEvent::Lost,
        _ => return token,
    };
    let mut state = control_read(token);
    state.apply(event);
    let snapshot = state.snapshot();
    // Loss preserves opaque upper bits just as the original boundary did.
    if matches!(event, ControlEvent::Lost) {
        token | (1i64 << 32)
    } else {
        snapshot.reports as i64 | ((snapshot.lost as i64) << 32)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_controlRecovered(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    snapshot: jlong,
) -> jboolean {
    control_read(token).recovered_since(control_read(snapshot).snapshot()) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_menuFailure(
    _env: *mut JNIEnv,
    _class: jclass,
    existing_manual: jboolean,
    incoming_manual: jboolean,
) -> jint {
    let decision = retain_menu_failure(existing_manual != 0, incoming_manual != 0);
    decision.replace as i32 | ((decision.stop as i32) << 1)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_menuExit(
    _env: *mut JNIEnv,
    _class: jclass,
    facts: jint,
) -> jint {
    let decision = select_menu_exit(MenuExitFacts {
        has_failure: facts & 1 != 0,
        startup: facts & 2 != 0,
        manual: facts & 4 != 0,
        wifi_reset: facts & 8 != 0,
        reconnect: facts & 16 != 0,
        wireless: facts & 32 != 0,
        handshake: facts & 64 != 0,
        recovery_pending: facts & 128 != 0,
        has_controller: facts & 256 != 0,
    });
    match decision {
        MenuExit::ReplayFailure => 0,
        MenuExit::HandshakeInProgress => 1,
        MenuExit::Restart => 2,
        MenuExit::StartIfReady => 3,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_backgroundTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
) -> jlong {
    let event = match event {
        0 => HandshakeEvent::Keep,
        1 => HandshakeEvent::Foreground,
        2 => HandshakeEvent::Failed,
        _ => return token,
    };
    let state = match token {
        1 => RetainedHandshake::Retained,
        2 => RetainedHandshake::Consumed,
        _ => RetainedHandshake::None,
    };
    match state.apply(event) {
        RetainedHandshake::None => 0,
        RetainedHandshake::Retained => 1,
        RetainedHandshake::Consumed => 2,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_backgroundConsumed(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
) -> jboolean {
    (token == 2) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_failureTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
    generation: jint,
) -> jlong {
    let event = match event {
        0 => FailureEvent::Stop,
        1 => FailureEvent::Resume,
        2 => FailureEvent::Startup(generation),
        _ => FailureEvent::ClearDuplicate,
    };
    let mut state = failure_read(token);
    state.apply(event);
    let snapshot = state.snapshot();
    let encoded = u64::from(snapshot.startup_generation as u32 ^ u32::MAX)
        | ((snapshot.stopped as u64) << 32)
        | ((snapshot.duplicate as u64) << 33);
    if matches!(event, FailureEvent::ClearDuplicate) {
        token & !(1 << 33)
    } else {
        encoded as i64
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_failureQuery(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    field: jint,
) -> jboolean {
    let snapshot = failure_read(token).snapshot();
    (match field {
        0 => snapshot.stopped,
        1 => snapshot.duplicate,
        _ => false,
    }) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_usbStopTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
    generation: jint,
) -> jlong {
    let event = match event {
        0 => UsbStopEvent::Stop(generation),
        1 => UsbStopEvent::Clear,
        _ => return token,
    };
    let mut stopped = usb_stop_read(token);
    update_usb_stop(&mut stopped, event);
    stopped
        .map(|generation| (u64::from(generation as u32) | (1 << 32)) as i64)
        .unwrap_or(0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_usbStopMatches(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    generation: jint,
) -> jboolean {
    usb_stopped_matches(usb_stop_read(token), generation) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_usbTakeover(
    _env: *mut JNIEnv,
    _class: jclass,
    facts: jint,
) -> jboolean {
    should_take_over_usb(UsbTakeoverFacts {
        saved_wireless: facts & 1 != 0,
        wireless_setup_present: facts & 2 != 0,
        auto_takeover: facts & 4 != 0,
        default_mode_usb: facts & 8 != 0,
    }) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_usbTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
) -> jlong {
    let event = match event {
        0 => UsbEvent::Waiting,
        1 => UsbEvent::Running,
        2 => UsbEvent::Failed,
        3 => UsbEvent::Disconnected,
        _ => return token,
    };
    match usb_read(token).apply(event) {
        UsbState::Idle => 0,
        UsbState::Reenumerating => 1,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_usbQuery(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    field: jint,
    takeover: jboolean,
) -> jlong {
    let state = usb_read(token);
    match field {
        0 => (state == UsbState::Reenumerating) as i64,
        1 => state.delay_millis(takeover != 0).unwrap_or(-1),
        _ => -1,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_usbFallbackAction(
    _env: *mut JNIEnv,
    _class: jclass,
    menu: jboolean,
    saved_wireless: jboolean,
    has_controller: jboolean,
) -> jint {
    match select_usb_fallback(menu != 0, saved_wireless != 0, has_controller != 0) {
        UsbFallback::Defer => 0,
        UsbFallback::Stop => 1,
        UsbFallback::Start => 2,
        UsbFallback::Restart => 3,
    }
}
