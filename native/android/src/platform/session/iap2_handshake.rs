use carplay_core::session::iap2_handshake::{
    inspect_rejection, omittable_messages, Deadline, DeadlineClock, DeadlineEffect, DeadlineKind,
    DeadlineSnapshot, Event, Handshake, HandshakeSnapshot, KeepAlivePlan, Kind, MessageAction,
    OmissionFacts, RejectionParameter, Setup, StartAgain, TransportWait, WifiPlan, WiredStage,
    WirelessStage,
};
use jni_sys::{
    jboolean, jbyteArray, jclass, jint, jintArray, jlong, jlongArray, jobjectArray, JNIEnv,
};
use std::ptr::null_mut;

use std::collections::HashSet;

fn decode_setup(value: i64) -> Option<Setup> {
    match value {
        0 => Some(Setup::Complete),
        1 => Some(Setup::Authenticate),
        2 => Some(Setup::Power),
        3 => Some(Setup::Subscribe),
        _ => None,
    }
}
fn decode_wired_stage(value: i64) -> Option<WiredStage> {
    match value {
        0 => Some(WiredStage::Initial),
        1 => Some(WiredStage::Authenticated),
        2 => Some(WiredStage::Subscribed),
        3 => Some(WiredStage::StartSent),
        _ => None,
    }
}
fn decode_wireless_stage(value: i64) -> Option<WirelessStage> {
    match value {
        0 => Some(WirelessStage::Initial),
        1 => Some(WirelessStage::Authenticated),
        2 => Some(WirelessStage::Subscribed),
        3 => Some(WirelessStage::PreTransportWifi),
        4 => Some(WirelessStage::StartSent),
        5 => Some(WirelessStage::TransportIdentified),
        6 => Some(WirelessStage::PostTransportWifi),
        _ => None,
    }
}
fn decode_kind(value: i64) -> Option<Kind> {
    match value {
        0 => Some(Kind::Identification),
        1 => Some(Kind::Authentication),
        2 => Some(Kind::Wired),
        3 => Some(Kind::Wireless),
        _ => None,
    }
}
trait HandshakeToken: Sized {
    fn encode(&self) -> Vec<i64>;
    fn decode(words: &[i64]) -> Option<Self>;
}
impl HandshakeToken for Handshake {
    fn encode(&self) -> Vec<i64> {
        match &self.snapshot() {
            HandshakeSnapshot::Identification {
                ready,
                accepted,
                retried,
                omitted,
            } => {
                let mut words = vec![0, *ready as i64, *accepted as i64, *retried as i64];
                words.extend(omitted.iter().map(|&id| id as i64));
                words
            }
            HandshakeSnapshot::Authentication { accepted } => vec![1, *accepted as i64],
            HandshakeSnapshot::Wired {
                stage,
                setup,
                forwarded,
                starts,
                again_decided,
                again_pending,
            } => vec![
                2,
                *stage as i64,
                *setup as i64,
                *forwarded as i64,
                *starts as i64,
                *again_decided as i64,
                *again_pending as i64,
            ],
            HandshakeSnapshot::Wireless {
                stage,
                setup,
                forwarded,
                wifi,
                starts,
                pre_wifi,
                post_wifi,
                transport_seen,
                available_seen,
                unavailable_seen,
            } => vec![
                3,
                *stage as i64,
                *setup as i64,
                *forwarded as i64,
                *wifi as i64,
                *starts as i64,
                *pre_wifi as i64,
                *post_wifi as i64,
                *transport_seen as i64
                    | ((*available_seen as i64) << 1)
                    | ((*unavailable_seen as i64) << 2),
            ],
        }
    }
    fn decode(words: &[i64]) -> Option<Self> {
        Some(Self::from_snapshot(match *words.first()? {
            0 if words.len() >= 4 && words[1..4].iter().all(|v| (0..=1).contains(v)) => {
                let mut seen = HashSet::new();
                let mut omitted = Vec::new();
                for &id in &words[4..] {
                    let id = i32::try_from(id).ok()?;
                    if !seen.insert(id) {
                        return None;
                    }
                    omitted.push(id);
                }
                HandshakeSnapshot::Identification {
                    ready: words[1] != 0,
                    accepted: words[2] != 0,
                    retried: words[3] != 0,
                    omitted,
                }
            }
            1 if words.len() == 2 && (0..=1).contains(&words[1]) => {
                HandshakeSnapshot::Authentication {
                    accepted: words[1] != 0,
                }
            }
            2 if words.len() == 7
                && (0..=3).contains(&words[1])
                && words[5..7].iter().all(|v| (0..=1).contains(v)) =>
            {
                HandshakeSnapshot::Wired {
                    stage: decode_wired_stage(words[1])?,
                    setup: decode_setup(words[2])?,
                    forwarded: i32::try_from(words[3]).ok()?,
                    starts: i32::try_from(words[4]).ok()?,
                    again_decided: words[5] != 0,
                    again_pending: words[6] != 0,
                }
            }
            3 if words.len() == 9 && (0..=6).contains(&words[1]) && (0..8).contains(&words[8]) => {
                HandshakeSnapshot::Wireless {
                    stage: decode_wireless_stage(words[1])?,
                    setup: decode_setup(words[2])?,
                    forwarded: i32::try_from(words[3]).ok()?,
                    wifi: i32::try_from(words[4]).ok()?,
                    starts: i32::try_from(words[5]).ok()?,
                    pre_wifi: i32::try_from(words[6]).ok()?,
                    post_wifi: i32::try_from(words[7]).ok()?,
                    transport_seen: words[8] & 1 != 0,
                    available_seen: words[8] & 2 != 0,
                    unavailable_seen: words[8] & 4 != 0,
                }
            }
            _ => return None,
        }))
    }
}

fn omission_facts(counts: &[i32]) -> OmissionFacts {
    OmissionFacts {
        malformed_payloads: counts.iter().step_by(2).any(|&count| count > 0),
        omitted_messages: counts.iter().skip(1).step_by(2).any(|&count| count > 0),
    }
}
fn deadline_kind(kind: i64) -> Option<DeadlineKind> {
    match kind {
        0 => Some(DeadlineKind::Identification),
        1 => Some(DeadlineKind::Authentication),
        2 => Some(DeadlineKind::Wireless),
        _ => None,
    }
}
fn deadline_words(value: &Deadline) -> [i64; 3] {
    let snapshot = value.snapshot();
    let (clock, pending) = match snapshot.clock {
        DeadlineClock::Pending { timeout_millis } => (timeout_millis, true),
        DeadlineClock::Started { deadline_nanos } => (deadline_nanos, false),
    };
    [
        snapshot.kind as i64,
        pending as i64 | ((snapshot.extended as i64) << 1),
        clock,
    ]
}
fn deadline_effect(effect: DeadlineEffect) -> [i64; 2] {
    match effect {
        DeadlineEffect::Remaining(millis) => [0, millis],
        DeadlineEffect::ReadClock => [1, 0],
        DeadlineEffect::KeepAlive(KeepAlivePlan::Extended) => [2, 0],
        DeadlineEffect::KeepAlive(KeepAlivePlan::Expired) => [3, 0],
    }
}

unsafe fn invalid(env: *mut JNIEnv) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        (f.ThrowNew.unwrap())(env, class, c"Invalid iAP2 handshake value".as_ptr());
    }
}
unsafe fn longs(env: *mut JNIEnv, array: jlongArray) -> Option<Vec<i64>> {
    let f = &**env;
    if array.is_null() {
        invalid(env);
        return None;
    }
    let size = (f.GetArrayLength.unwrap())(env, array);
    let mut words = vec![0; size as usize];
    (f.GetLongArrayRegion.unwrap())(env, array, 0, size, words.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(words)
    }
}
unsafe fn ints(env: *mut JNIEnv, array: jintArray) -> Option<Vec<i32>> {
    let f = &**env;
    if array.is_null() {
        invalid(env);
        return None;
    }
    let size = (f.GetArrayLength.unwrap())(env, array);
    let mut words = vec![0; size as usize];
    (f.GetIntArrayRegion.unwrap())(env, array, 0, size, words.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(words)
    }
}
unsafe fn long_array(env: *mut JNIEnv, words: &[i64]) -> jlongArray {
    let f = &**env;
    let array = (f.NewLongArray.unwrap())(env, words.len() as jint);
    if !array.is_null() {
        (f.SetLongArrayRegion.unwrap())(env, array, 0, words.len() as jint, words.as_ptr());
    }
    array
}
unsafe fn int_array(env: *mut JNIEnv, words: &[i32]) -> jintArray {
    let f = &**env;
    let array = (f.NewIntArray.unwrap())(env, words.len() as jint);
    if !array.is_null() {
        (f.SetIntArrayRegion.unwrap())(env, array, 0, words.len() as jint, words.as_ptr());
    }
    array
}
unsafe fn read(env: *mut JNIEnv, owner: jobjectArray) -> Option<Handshake> {
    let f = &**env;
    if owner.is_null() || (f.GetArrayLength.unwrap())(env, owner) != 1 {
        invalid(env);
        return None;
    }
    let array = (f.GetObjectArrayElement.unwrap())(env, owner, 0);
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    let words = longs(env, array)?;
    let state = Handshake::decode(&words);
    if state.is_none() {
        invalid(env);
    }
    state
}
unsafe fn save(env: *mut JNIEnv, owner: jobjectArray, state: &Handshake) {
    let value = long_array(env, &state.encode());
    if !value.is_null() {
        ((**env).SetObjectArrayElement.unwrap())(env, owner, 0, value);
    }
}
unsafe fn deadline(env: *mut JNIEnv, token: jlongArray) -> Option<Deadline> {
    let words = longs(env, token)?;
    if words.len() != 3 || !(0..=2).contains(&words[0]) || !(0..4).contains(&words[1]) {
        invalid(env);
        return None;
    }
    Some(Deadline::from_snapshot(DeadlineSnapshot {
        kind: deadline_kind(words[0])?,
        clock: if words[1] & 1 != 0 {
            DeadlineClock::Pending {
                timeout_millis: words[2],
            }
        } else {
            DeadlineClock::Started {
                deadline_nanos: words[2],
            }
        },
        extended: words[1] & 2 != 0,
    }))
}
unsafe fn save_deadline(env: *mut JNIEnv, token: jlongArray, value: &Deadline) {
    ((**env).SetLongArrayRegion.unwrap())(env, token, 0, 3, deadline_words(value).as_ptr());
}
unsafe fn wait(env: *mut JNIEnv, token: jlongArray) -> Option<TransportWait> {
    let words = longs(env, token)?;
    if words.len() != 2 {
        invalid(env);
        return None;
    }
    Some(TransportWait::new(words[0], words[1]))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_create(
    env: *mut JNIEnv,
    _class: jclass,
    kind: jint,
) -> jlongArray {
    let Some(kind) = decode_kind(kind as i64) else {
        invalid(env);
        return null_mut();
    };
    long_array(env, &Handshake::new(kind).encode())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_query(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
    field: jint,
) -> jlong {
    read(env, owner)
        .map(|state| match state.snapshot() {
            HandshakeSnapshot::Identification { accepted, .. }
            | HandshakeSnapshot::Authentication { accepted } => {
                if field == 10 {
                    accepted as i64
                } else {
                    0
                }
            }
            HandshakeSnapshot::Wired {
                stage,
                setup,
                forwarded,
                starts,
                again_pending,
                ..
            } => match field {
                0 => stage as i64,
                1 => forwarded as i64,
                2 => starts as i64,
                8 => setup as i64,
                9 => state.needs_start_again() as i64,
                12 => again_pending as i64,
                _ => 0,
            },
            HandshakeSnapshot::Wireless {
                stage,
                setup,
                forwarded,
                wifi,
                starts,
                pre_wifi,
                post_wifi,
                transport_seen,
                available_seen,
                unavailable_seen,
            } => match field {
                0 => stage as i64,
                1 => forwarded as i64,
                2 => starts as i64,
                3 => wifi as i64,
                4 => post_wifi as i64,
                5 => transport_seen as i64,
                6 => available_seen as i64,
                7 => unavailable_seen as i64,
                8 => setup as i64,
                11 => pre_wifi as i64,
                _ => 0,
            },
        })
        .unwrap_or(0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_event(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
    event: jint,
    value: jint,
    condition: jboolean,
) {
    let Some(mut state) = read(env, owner) else {
        return;
    };
    let event = match event {
        0 => Some(Event::LinkReady),
        1 => Some(Event::Authenticated),
        2 => Some(Event::Subscribed),
        3 => Some(Event::StartSent),
        4 => Some(Event::Forwarded),
        6 if value == 1 => Some(Event::WifiSent(WifiPlan::BeforeTransport)),
        6 if value == 2 => Some(Event::WifiSent(WifiPlan::AfterTransport)),
        7 => Some(Event::Availability(condition != 0)),
        8 => Some(Event::TransportReceived),
        9 => Some(Event::TransportParsed),
        10 => Some(Event::BeginIteration),
        11 => Some(Event::PowerSent),
        _ => None,
    };
    if !event.is_some_and(|event| state.apply(event)) {
        invalid(env);
        return;
    }
    save(env, owner, &state);
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_message(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
    id: jint,
) -> jint {
    let Some(mut state) = read(env, owner) else {
        return 0;
    };
    let action = match state.on_message(id) {
        MessageAction::IdentificationInfo => 1,
        MessageAction::IdentificationAccepted => 2,
        MessageAction::IdentificationRejected => 3,
        MessageAction::IdentificationUnexpected => 4,
        MessageAction::MfiCertificate => 5,
        MessageAction::MfiChallenge => 6,
        MessageAction::MfiAccepted => 7,
        MessageAction::MfiRejected => 8,
        MessageAction::MfiUnexpected => 9,
        MessageAction::CarplayAvailable => 10,
        MessageAction::WifiRequest => 11,
        MessageAction::WirelessAvailability => 12,
        MessageAction::Transport => 13,
        MessageAction::Location => 14,
        MessageAction::Vehicle => 15,
        MessageAction::Forward => 16,
        MessageAction::ControlNotReady => 17,
    };
    save(env, owner, &state);
    action
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_omitted(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
) -> jintArray {
    let Some(state) = read(env, owner) else {
        invalid(env);
        return null_mut();
    };
    let Some(omitted) = state.omitted() else {
        invalid(env);
        return null_mut();
    };
    int_array(env, omitted)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_rejected(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
    parameters: jintArray,
    ids: jintArray,
    counts: jintArray,
) -> jboolean {
    let Some(mut state) = read(env, owner) else {
        return 0;
    };
    let Some(parameters) = ints(env, parameters) else {
        return 0;
    };
    let Some(ids) = ints(env, ids) else {
        return 0;
    };
    let Some(counts) = ints(env, counts) else {
        return 0;
    };
    let accepted = state.rejected(omittable_messages(
        &parameters,
        &ids,
        omission_facts(&counts),
    ));
    save(env, owner, &state);
    accepted as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_wifiPlan(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
) -> jint {
    read(env, owner)
        .map(|s| match s.wifi_plan() {
            WifiPlan::None => 0,
            WifiPlan::BeforeTransport => 1,
            WifiPlan::AfterTransport => 2,
        })
        .unwrap_or(0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_startAgain(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
    decision: jint,
) -> jboolean {
    let Some(mut state) = read(env, owner) else {
        return 0;
    };
    if !(0..=2).contains(&decision) {
        invalid(env);
        return 0;
    }
    let decision = match decision {
        0 => StartAgain::Wait,
        1 => StartAgain::Send,
        _ => StartAgain::Stop,
    };
    let send = state.start_again(decision);
    save(env, owner, &state);
    send as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_boundPoll(
    env: *mut JNIEnv,
    _class: jclass,
    owner: jobjectArray,
    requested: jlong,
) -> jlong {
    read(env, owner)
        .map(|s| s.bound_poll(requested))
        .unwrap_or(0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_challengeValid(
    _env: *mut JNIEnv,
    _class: jclass,
    length: jint,
) -> jboolean {
    (1..=128).contains(&length) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_rejectionMetadata(
    env: *mut JNIEnv,
    _class: jclass,
    ids: jintArray,
    bodies: jobjectArray,
) -> jobjectArray {
    let Some(ids) = ints(env, ids) else {
        return null_mut();
    };
    let f = &**env;
    if bodies.is_null() || (f.GetArrayLength.unwrap())(env, bodies) != ids.len() as jint {
        invalid(env);
        return null_mut();
    }
    let mut payloads = Vec::new();
    for index in 0..ids.len() {
        let body: jbyteArray = (f.GetObjectArrayElement.unwrap())(env, bodies, index as jint);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
        if body.is_null() {
            invalid(env);
            return null_mut();
        }
        let size = (f.GetArrayLength.unwrap())(env, body);
        let mut bytes = vec![0u8; size as usize];
        (f.GetByteArrayRegion.unwrap())(env, body, 0, size, bytes.as_mut_ptr().cast());
        (f.DeleteLocalRef.unwrap())(env, body);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
        payloads.push(bytes);
    }
    let parameters: Vec<_> = ids
        .into_iter()
        .zip(&payloads)
        .map(|(id, payload)| RejectionParameter { id, payload })
        .collect();
    let metadata = inspect_rejection(&parameters);
    let mut rows = vec![Some(metadata.parameters)];
    for list in [metadata.sent, metadata.received] {
        rows.push(list.map(|list| {
            let mut row = vec![
                list.occurrences,
                list.empty_payloads,
                list.malformed_payloads,
                list.omitted_messages,
            ];
            row.extend(list.messages);
            row
        }));
    }
    let class = (f.FindClass.unwrap())(env, c"[I".as_ptr());
    if class.is_null() {
        return null_mut();
    }
    let array = (f.NewObjectArray.unwrap())(env, 3, class, null_mut());
    if array.is_null() {
        return null_mut();
    }
    for (index, value) in rows.iter().enumerate() {
        if let Some(values) = value {
            let row = int_array(env, values);
            if row.is_null() {
                return null_mut();
            }
            (f.SetObjectArrayElement.unwrap())(env, array, index as jint, row);
            (f.DeleteLocalRef.unwrap())(env, row);
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return null_mut();
            }
        }
    }
    array
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_omittable(
    env: *mut JNIEnv,
    _class: jclass,
    parameters: jintArray,
    ids: jintArray,
    counts: jintArray,
) -> jintArray {
    let Some(parameters) = ints(env, parameters) else {
        return null_mut();
    };
    let Some(ids) = ints(env, ids) else {
        return null_mut();
    };
    let Some(counts) = ints(env, counts) else {
        return null_mut();
    };
    omittable_messages(&parameters, &ids, omission_facts(&counts))
        .map(|ids| int_array(env, &ids))
        .unwrap_or(null_mut())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_deadlinePrepare(
    env: *mut JNIEnv,
    _class: jclass,
    kind: jint,
    timeout: jlong,
) -> jlongArray {
    let Some(kind) = deadline_kind(kind as i64) else {
        invalid(env);
        return null_mut();
    };
    long_array(env, &deadline_words(&Deadline::new(kind, timeout)))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_deadlineNeedsStart(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
) -> jboolean {
    deadline(env, token)
        .map(|s| s.needs_start())
        .unwrap_or(false) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_deadlineStart(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    now: jlong,
) {
    let Some(mut value) = deadline(env, token) else {
        return;
    };
    if !value.needs_start() {
        invalid(env);
        return;
    }
    value.start(now);
    save_deadline(env, token, &value);
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_deadlinePlan(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
) -> jlongArray {
    let Some(value) = deadline(env, token) else {
        return null_mut();
    };
    if value.needs_start() {
        invalid(env);
        return null_mut();
    }
    long_array(env, &deadline_effect(value.next()))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_deadlineAt(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    now: jlong,
) -> jlongArray {
    let Some(value) = deadline(env, token) else {
        return null_mut();
    };
    if value.needs_start() {
        invalid(env);
        return null_mut();
    }
    long_array(env, &deadline_effect(value.remaining_at(now)))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_deadlineKeepAlive(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    plan: jint,
    alive: jboolean,
) -> jlong {
    let Some(mut value) = deadline(env, token) else {
        return 0;
    };
    if value.snapshot().kind != DeadlineKind::Wireless
        || value.needs_start()
        || !matches!(plan, 2 | 3)
    {
        invalid(env);
        return 0;
    }
    let plan = if plan == 2 {
        KeepAlivePlan::Extended
    } else {
        KeepAlivePlan::Expired
    };
    let remaining = value.keep(plan, alive != 0);
    save_deadline(env, token, &value);
    remaining
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_waitCreate(
    env: *mut JNIEnv,
    _class: jclass,
    millis: jlong,
    now: jlong,
) -> jlongArray {
    long_array(env, &[millis, now])
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_waitNeedsClock(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    sent: jint,
    notified: jboolean,
) -> jboolean {
    wait(env, token)
        .map(|s| s.needs_clock(sent, notified != 0))
        .unwrap_or(false) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_waitExpired(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    sent: jint,
    notified: jboolean,
    now: jlong,
) -> jboolean {
    wait(env, token)
        .map(|s| s.expired(sent, notified != 0, now))
        .unwrap_or(false) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2Handshake_waitBound(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    requested: jlong,
    sent: jint,
    notified: jboolean,
    now: jlong,
) -> jlong {
    wait(env, token)
        .map(|s| s.bound(requested, sent, notified != 0, now))
        .unwrap_or(0)
}
