use carplay_core::session::watchdog::{
    elapsed, phase_budget, remaining, start_again, Effect, Event, Kind, Phase, StartAgain,
    TimerDecision, Watchdog, WatchdogSnapshot,
};
use jni_sys::{jboolean, jclass, jint, jlong, jlongArray, JNIEnv};
use std::ptr::null_mut;

const WORDS: usize = 10;
fn phase(value: i64) -> Option<Phase> {
    match value {
        0 => Some(Phase::RfcommConnected),
        1 => Some(Phase::CsmEstablished),
        2 => Some(Phase::MfiAuthenticated),
        3 => Some(Phase::WirelessCarplayAvailable),
        4 => Some(Phase::TransportIdentified),
        5 => Some(Phase::StartSessionSent),
        6 => Some(Phase::TunnelEstablished),
        _ => None,
    }
}
fn encode(state: &Watchdog) -> [i64; WORDS] {
    let snapshot = state.snapshot();
    [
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
    ]
}
fn decode(words: [i64; WORDS]) -> Option<Watchdog> {
    if !(0..=2).contains(&words[0])
        || !(0..32).contains(&words[1])
        || words[2] != words[2] as i32 as i64
        || !(-1..=6).contains(&words[3])
        || !(0..=1).contains(&words[5])
        || !(0..=1).contains(&words[7])
    {
        return None;
    }
    Some(Watchdog::from_snapshot(WatchdogSnapshot {
        kind: match words[0] {
            1 => Kind::FirstTcp,
            2 => Kind::Bootstrap,
            _ => Kind::WiredStart,
        },
        finished: words[1] & 1 != 0,
        armed: words[1] & 2 != 0,
        rearmed: words[1] & 4 != 0,
        held: words[1] & 8 != 0,
        success: words[1] & 16 != 0,
        generation: words[2] as i32,
        reached: phase(words[3]),
        checkpoint_at_nanos: words[4],
        start_sent: words[5] != 0,
        start_sent_at_nanos: words[6],
        accepted: words[7] != 0,
        accepted_at_nanos: words[8],
        timeout_millis: words[9],
    }))
}
fn effect_words(effect: Effect) -> [i64; 7] {
    if let Some(decision) = effect.timer_check {
        return [
            match decision {
                TimerDecision::Ignore => 0,
                TimerDecision::Expire => 1,
                TimerDecision::CheckSecondRequest => 2,
            },
            0,
            0,
            0,
            0,
            0,
            0,
        ];
    }
    [
        effect.cancel as i64
            | ((effect.arm.is_some() as i64) << 1)
            | ((effect.timeout as i64) << 2)
            | ((effect.hold as i64) << 3)
            | ((effect.progress as i64) << 4)
            | ((effect.duplicate as i64) << 5)
            | ((effect.accepted as i64) << 6)
            | ((effect.log_success as i64) << 7)
            | ((effect.first_accept as i64) << 9),
        effect.arm.map(|arm| arm.delay_millis).unwrap_or(0),
        effect.arm.map(|arm| arm.generation as i64).unwrap_or(0),
        effect.elapsed_millis,
        effect.reached.map(|phase| phase as i64).unwrap_or(0),
        effect.missing.map(|phase| phase as i64).unwrap_or(0),
        effect.at_nanos,
    ]
}

unsafe fn invalid(env: *mut JNIEnv) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        (f.ThrowNew.unwrap())(env, class, c"Invalid startup watchdog value".as_ptr());
    }
}
unsafe fn read(env: *mut JNIEnv, token: jlongArray) -> Option<Watchdog> {
    let f = &**env;
    if token.is_null() || (f.GetArrayLength.unwrap())(env, token) != WORDS as jint {
        invalid(env);
        return None;
    }
    let mut words = [0; WORDS];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, WORDS as jint, words.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    let state = decode(words);
    if state.is_none() {
        invalid(env);
    }
    state
}
unsafe fn array(env: *mut JNIEnv, values: &[i64]) -> jlongArray {
    let f = &**env;
    let array = (f.NewLongArray.unwrap())(env, values.len() as jint);
    if !array.is_null() {
        (f.SetLongArrayRegion.unwrap())(env, array, 0, values.len() as jint, values.as_ptr());
    }
    array
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeStartupWatchdog_create(
    env: *mut JNIEnv,
    _class: jclass,
    kind: jint,
    now: jlong,
    timeout: jlong,
) -> jlongArray {
    if !(0..=2).contains(&kind) {
        invalid(env);
        return null_mut();
    }
    let kind = match kind {
        1 => Kind::FirstTcp,
        2 => Kind::Bootstrap,
        _ => Kind::WiredStart,
    };
    array(env, &encode(&Watchdog::new(kind, now, timeout)))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeStartupWatchdog_finished(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
) -> jboolean {
    read(env, token).map(|s| s.finished()).unwrap_or(false) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeStartupWatchdog_event(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    event: jint,
    value: jint,
    time: jlong,
    condition: jboolean,
) -> jlongArray {
    let Some(mut state) = read(env, token) else {
        return null_mut();
    };
    if matches!(event, 6 | 14) && !(0..=6).contains(&value) {
        invalid(env);
        return null_mut();
    }
    let event = match event {
        1 => Some(Event::FirstStart),
        2 => Some(Event::BeginSecondRequest),
        3 => Some(Event::Finish),
        4 => Some(Event::CheckTimer { generation: value }),
        5 => Some(Event::ResolveTimer {
            can_send_second_request: condition != 0,
        }),
        6 => phase(value as i64).map(|phase| Event::Checkpoint {
            phase,
            at_nanos: time,
        }),
        7 => Some(Event::BootstrapTimer { generation: value }),
        8 => Some(Event::StartSent { at_nanos: time }),
        9 => Some(Event::ArmFirstTcp),
        10 => Some(Event::Accepted {
            at_nanos: time,
            current: condition != 0,
        }),
        11 => Some(Event::BeginSuccess),
        12 => Some(Event::CommitSuccess),
        13 => Some(Event::FirstTcpTimer),
        14 => phase(value as i64).map(|phase| Event::ScheduleCheckpoint { phase }),
        15 => Some(Event::Rearm),
        _ => None,
    };
    let effect = effect_words(event.map(|event| state.apply(event)).unwrap_or_default());
    ((**env).SetLongArrayRegion.unwrap())(env, token, 0, WORDS as jint, encode(&state).as_ptr());
    if ((**env).ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    array(env, &effect)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeStartupWatchdog_budget(
    _env: *mut JNIEnv,
    _class: jclass,
    missing: jint,
) -> jlong {
    phase(missing as i64).map(phase_budget).unwrap_or(0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeStartupWatchdog_elapsed(
    _env: *mut JNIEnv,
    _class: jclass,
    start: jlong,
    now: jlong,
) -> jlong {
    elapsed(start, now)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeStartupWatchdog_remaining(
    _env: *mut JNIEnv,
    _class: jclass,
    timeout: jlong,
    start: jlong,
    now: jlong,
) -> jlong {
    remaining(timeout, start, now)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeStartupWatchdog_bluetoothStall(
    _env: *mut JNIEnv,
    _class: jclass,
    reached: jint,
) -> jboolean {
    (reached == 0) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeStartupWatchdog_startAgain(
    _env: *mut JNIEnv,
    _class: jclass,
    now: jlong,
    start: jlong,
    opened: jlong,
    has_opened: jboolean,
    active: jboolean,
    connection_attempt: jboolean,
) -> jint {
    match start_again(
        now,
        start,
        (has_opened != 0).then_some(opened),
        active != 0,
        connection_attempt != 0,
    ) {
        StartAgain::Wait => 0,
        StartAgain::Send => 1,
        StartAgain::Stop => 2,
    }
}
