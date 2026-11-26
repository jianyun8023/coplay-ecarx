use carplay_core::protocols::mqtt;
use jni_sys::*;
use std::ptr::{null, null_mut};

const HEALTH_SLOTS: usize = 12;

fn health_snapshot(words: [i64; HEALTH_SLOTS]) -> mqtt::HealthSnapshot {
    mqtt::HealthSnapshot {
        connect_attempts: words[0],
        connections: words[1],
        connect_failures: words[2],
        publish_attempts: words[3],
        pubacks: words[4],
        publish_failures: words[5],
        puback_timeouts: words[6],
        subacks: words[7],
        subscriptions_accepted: words[8],
        subscriptions_rejected: words[9],
        unexpected_disconnects: words[10],
        socket_timeouts: words[11],
    }
}
fn health_words(state: mqtt::HealthSnapshot) -> [i64; HEALTH_SLOTS] {
    [
        state.connect_attempts,
        state.connections,
        state.connect_failures,
        state.publish_attempts,
        state.pubacks,
        state.publish_failures,
        state.puback_timeouts,
        state.subacks,
        state.subscriptions_accepted,
        state.subscriptions_rejected,
        state.unexpected_disconnects,
        state.socket_timeouts,
    ]
}
fn projection(values: [i64; 5]) -> mqtt::projection::Projection {
    mqtt::projection::Projection::restore(mqtt::projection::ProjectionSnapshot {
        wanted: values[0] != 0,
        published: (values[1] >= 0).then_some(values[1] != 0),
        touched: values[2] != 0,
        queued: values[3] != 0,
        packet_id: values[4],
    })
}
fn projection_words(state: &mqtt::projection::Projection) -> [i64; 5] {
    let state = state.snapshot();
    [
        i64::from(state.wanted),
        state.published.map(i64::from).unwrap_or(-1),
        i64::from(state.touched),
        i64::from(state.queued),
        state.packet_id,
    ]
}

const OBSERVER_SLOTS: usize = 61;

fn observer_snapshot(words: [i64; OBSERVER_SLOTS]) -> mqtt::observer::ObserverSnapshot {
    let topic = |index: usize| {
        let start = 1 + index * 5;
        mqtt::observer::TopicSnapshot {
            count: words[start],
            seen: words[start + 1],
            reported: words[start + 2],
            reported_count: words[start + 3],
            retained: words[start + 4] != 0,
        }
    };
    mqtt::observer::ObserverSnapshot {
        sequence: words[0],
        map_action: topic(0),
        fullscreen_map_action: topic(1),
        ongoing_action: topic(2),
        fullscreen_map_event: topic(3),
        ongoing_event: topic(4),
        next_turn: topic(5),
        icon: topic(6),
        lane_support: topic(7),
        projection: topic(8),
        heartbeat: topic(9),
        distance: topic(10),
        eta: topic(11),
    }
}
fn observer_words(state: &mqtt::observer::ObserverSnapshot) -> [i64; OBSERVER_SLOTS] {
    let mut words = [0; OBSERVER_SLOTS];
    words[0] = state.sequence;
    for (index, topic) in mqtt::observer::TOPICS.into_iter().enumerate() {
        let state = state.topic(topic);
        let start = 1 + index * 5;
        words[start..start + 5].copy_from_slice(&[
            state.count,
            state.seen,
            state.reported,
            state.reported_count,
            i64::from(state.retained),
        ]);
    }
    words
}

unsafe fn bytes(env: *mut JNIEnv, array: jbyteArray) -> Vec<u8> {
    let f = &**env;
    let mut out = vec![0; (f.GetArrayLength.unwrap())(env, array) as usize];
    (f.GetByteArrayRegion.unwrap())(env, array, 0, out.len() as i32, out.as_mut_ptr().cast());
    out
}
unsafe fn array(env: *mut JNIEnv, value: &[u8]) -> jbyteArray {
    let f = &**env;
    let out = (f.NewByteArray.unwrap())(env, value.len() as i32);
    if !out.is_null() {
        (f.SetByteArrayRegion.unwrap())(env, out, 0, value.len() as i32, value.as_ptr().cast());
    }
    out
}
unsafe fn text(env: *mut JNIEnv, value: jstring) -> Vec<u16> {
    let f = &**env;
    if value.is_null() {
        return Vec::new();
    }
    let p = (f.GetStringChars.unwrap())(env, value, null_mut());
    if p.is_null() {
        return Vec::new();
    }
    let out =
        std::slice::from_raw_parts(p, (f.GetStringLength.unwrap())(env, value) as usize).to_vec();
    (f.ReleaseStringChars.unwrap())(env, value, p);
    out
}
unsafe fn string(env: *mut JNIEnv, value: &[u16]) -> jstring {
    ((**env).NewString.unwrap())(env, value.as_ptr(), value.len() as i32)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_connectPacket(
    env: *mut JNIEnv,
    _: jclass,
    client: jbyteArray,
) -> jbyteArray {
    array(env, &mqtt::connect(&bytes(env, client)))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_publishPacket(
    env: *mut JNIEnv,
    _: jclass,
    id: jint,
    topic: jbyteArray,
    payload: jbyteArray,
) -> jbyteArray {
    array(
        env,
        &mqtt::publish(id, &bytes(env, topic), &bytes(env, payload)),
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_frame(
    env: *mut JNIEnv,
    _: jclass,
    kind: jint,
    body: jbyteArray,
) -> jbyteArray {
    array(env, &mqtt::frame(kind as u8, &bytes(env, body)))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_mqttString(
    env: *mut JNIEnv,
    _: jclass,
    value: jbyteArray,
) -> jbyteArray {
    let mut out = Vec::new();
    mqtt::string(&mut out, &bytes(env, value));
    array(env, &out)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_jsonEscape(
    env: *mut JNIEnv,
    _: jclass,
    value: jstring,
) -> jstring {
    string(env, &mqtt::escape(&text(env, value)))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_ack(
    env: *mut JNIEnv,
    _: jclass,
    header: jint,
    body: jbyteArray,
    packet_id: jint,
) -> jint {
    if body.is_null() {
        return -1;
    }
    let body = bytes(env, body);
    if packet_id < 0 {
        if header & 0xf0 == 0x20 && body.last() == Some(&0) {
            0
        } else {
            -1
        }
    } else if header & 0xf0 == 0x40 && body.len() >= 2 {
        u16::from_be_bytes([body[0], body[1]]) as i32
    } else {
        -1
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_readPacket(
    env: *mut JNIEnv,
    _: jclass,
    input: jobject,
    maximum: jint,
) -> jobjectArray {
    let f = &**env;
    let class = (f.GetObjectClass.unwrap())(env, input);
    let read = (jni_platform_lookup!("java/io/InputStream", f.GetMethodID.unwrap()))(
        env,
        class,
        c"read".as_ptr(),
        c"()I".as_ptr(),
    );
    let read_bytes = (jni_platform_lookup!("java/io/InputStream", f.GetMethodID.unwrap()))(
        env,
        class,
        c"read".as_ptr(),
        c"([BII)I".as_ptr(),
    );
    if read.is_null() || read_bytes.is_null() {
        return null_mut();
    }
    let header = (f.CallIntMethodA.unwrap())(env, input, read, null());
    if header < 0 || (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    let (mut size, mut multiplier) = (0, 1);
    loop {
        let digit = (f.CallIntMethodA.unwrap())(env, input, read, null());
        if digit < 0 || (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
        if maximum < 0 {
            return null_mut();
        }
        match mqtt::length_digit(
            &mut size,
            &mut multiplier,
            digit as u8,
            maximum.max(0) as usize,
        ) {
            None => return null_mut(),
            Some(true) => break,
            Some(false) => {}
        }
    }
    let body = (f.NewByteArray.unwrap())(env, size as i32);
    if body.is_null() {
        return null_mut();
    }
    let mut offset = 0;
    while offset < size {
        let count = (f.CallIntMethodA.unwrap())(
            env,
            input,
            read_bytes,
            [
                jvalue { l: body },
                jvalue { i: offset as i32 },
                jvalue {
                    i: (size - offset) as i32,
                },
            ]
            .as_ptr(),
        );
        if count < 0 || (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
        offset += count as usize;
    }
    let object = (f.FindClass.unwrap())(env, c"java/lang/Object".as_ptr());
    let integer = (f.FindClass.unwrap())(env, c"java/lang/Integer".as_ptr());
    if object.is_null() || integer.is_null() {
        return null_mut();
    }
    let init = (jni_platform_lookup!("java/lang/Integer", f.GetMethodID.unwrap()))(
        env,
        integer,
        c"<init>".as_ptr(),
        c"(I)V".as_ptr(),
    );
    if init.is_null() {
        return null_mut();
    }
    let number = (f.NewObjectA.unwrap())(env, integer, init, [jvalue { i: header }].as_ptr());
    let result = (f.NewObjectArray.unwrap())(env, 2, object, null_mut());
    if result.is_null() || number.is_null() {
        return null_mut();
    }
    (f.SetObjectArrayElement.unwrap())(env, result, 0, number);
    (f.SetObjectArrayElement.unwrap())(env, result, 1, body);
    result
}

unsafe fn utf(env: *mut JNIEnv, value: &str) -> jstring {
    string(env, &value.encode_utf16().collect::<Vec<_>>())
}
unsafe fn objects(env: *mut JNIEnv, size: usize) -> jobjectArray {
    let f = &**env;
    let class = (f.FindClass.unwrap())(env, c"java/lang/Object".as_ptr());
    if class.is_null() {
        return null_mut();
    }
    (f.NewObjectArray.unwrap())(env, size as i32, class, null_mut())
}
unsafe fn token(env: *mut JNIEnv, slots: &[i64], strings: usize) -> jobjectArray {
    let f = &**env;
    let out = objects(env, strings + 1);
    let data = (f.NewLongArray.unwrap())(env, slots.len() as i32);
    if out.is_null() || data.is_null() {
        return null_mut();
    }
    (f.SetLongArrayRegion.unwrap())(env, data, 0, slots.len() as i32, slots.as_ptr());
    (f.SetObjectArrayElement.unwrap())(env, out, 0, data);
    out
}
unsafe fn slots<const N: usize>(env: *mut JNIEnv, owner: jobjectArray) -> (jlongArray, [i64; N]) {
    let f = &**env;
    let array = (f.GetObjectArrayElement.unwrap())(env, owner, 0);
    let mut values = [0; N];
    (f.GetLongArrayRegion.unwrap())(env, array, 0, N as i32, values.as_mut_ptr());
    (array, values)
}
unsafe fn store(env: *mut JNIEnv, array: jlongArray, values: &[i64]) {
    ((**env).SetLongArrayRegion.unwrap())(env, array, 0, values.len() as i32, values.as_ptr());
}
unsafe fn io_error(env: *mut JNIEnv, message: &'static str) {
    let f = &**env;
    let class = (f.FindClass.unwrap())(env, c"java/io/IOException".as_ptr());
    if !class.is_null() {
        (f.ThrowNew.unwrap())(
            env,
            class,
            std::ffi::CString::new(message).unwrap().as_ptr(),
        );
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_projectionCreate(
    env: *mut JNIEnv,
    _: jclass,
) -> jobjectArray {
    token(
        env,
        &projection_words(&mqtt::projection::Projection::new()),
        1,
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_projectionUpdate(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    wanted: jboolean,
) -> jint {
    let (array, values) = slots(env, owner);
    let mut state = projection(values);
    let result = state.update(wanted != 0);
    store(env, array, &projection_words(&state));
    match result {
        mqtt::projection::Update::Unchanged => 0,
        mqtt::projection::Update::Coalesced => 1,
        mqtt::projection::Update::Enqueue => 2,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_projectionPlan(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
) -> jstring {
    let (array, values) = slots(env, owner);
    let mut state = projection(values);
    let result = state.plan();
    store(env, array, &projection_words(&state));
    result
        .map(|target| utf(env, target.wire_name()))
        .unwrap_or(null_mut())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_projectionCommit(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    published: jstring,
) {
    let (array, values) = slots(env, owner);
    let mut state = projection(values);
    state.commit(
        text(env, published)
            .iter()
            .copied()
            .eq(mqtt::projection::NAVIGATION.encode_utf16()),
    );
    store(env, array, &projection_words(&state));
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_projectionPacketId(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
) -> jint {
    let (array, values) = slots(env, owner);
    let mut state = projection(values);
    let id = state.packet_id();
    store(env, array, &projection_words(&state));
    id
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_projectionOngoing(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    on: jboolean,
    destination: jstring,
) -> jstring {
    let f = &**env;
    let payload = mqtt::projection::ongoing(on != 0, &text(env, destination));
    let previous = (f.GetObjectArrayElement.unwrap())(env, owner, 1);
    if !previous.is_null() && text(env, previous) == payload {
        return null_mut();
    }
    let result = string(env, &payload);
    if !result.is_null() {
        (f.SetObjectArrayElement.unwrap())(env, owner, 1, result);
    }
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_projectionDescription(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    wanted_only: jboolean,
) -> jstring {
    let (_, values) = slots(env, owner);
    let state = projection(values);
    utf(
        env,
        &if wanted_only != 0 {
            state.wanted().into()
        } else {
            state.description()
        },
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_projectionPayload(
    env: *mut JNIEnv,
    _: jclass,
    published: jstring,
) -> jstring {
    utf(
        env,
        &format!(
            "{{\"statusType\":\"{}\"}}",
            String::from_utf16_lossy(&text(env, published))
        ),
    )
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_observerCreate(
    env: *mut JNIEnv,
    _: jclass,
) -> jobjectArray {
    token(env, &[0; OBSERVER_SLOTS], mqtt::observer::TOPICS.len())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_observerClear(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
) {
    let f = &**env;
    let (array, _) = slots::<{ OBSERVER_SLOTS }>(env, owner);
    store(env, array, &[0; OBSERVER_SLOTS]);
    for i in 1..=mqtt::observer::TOPICS.len() {
        (f.SetObjectArrayElement.unwrap())(env, owner, i as i32, null_mut());
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_observerReport(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    now: jlong,
) -> jstring {
    let (_, words) = slots::<{ OBSERVER_SLOTS }>(env, owner);
    let state = observer_snapshot(words);
    let mut lines = Vec::new();
    for (i, topic) in mqtt::observer::TOPICS.iter().enumerate() {
        let previous = ((**env).GetObjectArrayElement.unwrap())(env, owner, i as i32 + 1);
        let s = state.topic(*topic);
        let topic = topic.name();
        lines.push(if previous.is_null() {
            format!("{topic} count=0")
        } else {
            format!(
                "{topic} count={} ageMs={} retained={} {}",
                s.count,
                now.wrapping_sub(s.seen),
                s.retained,
                String::from_utf16_lossy(&text(env, previous))
            )
        });
    }
    utf(env, &lines.join("\n"))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_observerConnack(
    env: *mut JNIEnv,
    _: jclass,
    header: jint,
    body: jbyteArray,
) -> jboolean {
    (header == 0x20 && !body.is_null() && bytes(env, body) == [0, 0]) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_observerSubscribe(
    env: *mut JNIEnv,
    _: jclass,
) -> jbyteArray {
    array(env, &mqtt::observer::subscribe())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_observerSuback(
    env: *mut JNIEnv,
    _: jclass,
    body: jbyteArray,
    health: jlongArray,
) -> jobjectArray {
    let mqtt::observer::SubscriptionAck { accepted, denied } =
        match mqtt::observer::suback(&bytes(env, body)) {
            Ok(result) => result,
            Err(message) => {
                io_error(env, message.message());
                return null_mut();
            }
        };
    if health.is_null() || ((**env).GetArrayLength.unwrap())(env, health) != HEALTH_SLOTS as i32 {
        io_error(env, "Invalid MQTT health token");
        return null_mut();
    }
    let mut counters = [0; HEALTH_SLOTS];
    ((**env).GetLongArrayRegion.unwrap())(
        env,
        health,
        0,
        HEALTH_SLOTS as i32,
        counters.as_mut_ptr(),
    );
    let mut state = health_snapshot(counters);
    state.subscribed(accepted);
    store(env, health, &health_words(state));
    let f = &**env;
    let class = (f.FindClass.unwrap())(env, c"java/lang/String".as_ptr());
    if class.is_null() {
        return null_mut();
    }
    let result = (f.NewObjectArray.unwrap())(env, 3, class, null_mut());
    if result.is_null() {
        return null_mut();
    }
    let status = format!("subscribed={accepted}/{}", mqtt::observer::TOPICS.len());
    for (i, text) in [
        status.clone(),
        format!("mqtt {status} denied={denied}"),
        (accepted == 0).to_string(),
    ]
    .iter()
    .enumerate()
    {
        let value = utf(env, text);
        if value.is_null() {
            return null_mut();
        }
        (f.SetObjectArrayElement.unwrap())(env, result, i as i32, value);
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_health(
    env: *mut JNIEnv,
    _: jclass,
    token: jlongArray,
    event: jint,
) -> jstring {
    let f = &**env;
    if token.is_null()
        || (f.GetArrayLength.unwrap())(env, token) != HEALTH_SLOTS as i32
        || !(0..=9).contains(&event)
    {
        io_error(env, "Invalid MQTT health token/event");
        return null_mut();
    }
    let mut state = [0; HEALTH_SLOTS];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, HEALTH_SLOTS as i32, state.as_mut_ptr());
    let mut state = health_snapshot(state);
    if event == 0 {
        return utf(env, &state.report());
    }
    let event = match event {
        1 => mqtt::HealthEvent::ConnectAttempt,
        2 => mqtt::HealthEvent::Connected,
        3 => mqtt::HealthEvent::ConnectFailed,
        4 => mqtt::HealthEvent::PublishAttempt,
        5 => mqtt::HealthEvent::Puback,
        6 => mqtt::HealthEvent::PublishFailed,
        7 => mqtt::HealthEvent::PubackTimeout,
        8 => mqtt::HealthEvent::UnexpectedDisconnect,
        9 => mqtt::HealthEvent::SocketTimeout,
        _ => unreachable!("validated MQTT health event"),
    };
    state.record(event);
    store(env, token, &health_words(state));
    null_mut()
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_observerPublication(
    env: *mut JNIEnv,
    _: jclass,
    header: jint,
    body: jbyteArray,
) -> jobjectArray {
    let data = bytes(env, body);
    let publication = match mqtt::observer::publication(header, &data) {
        Ok(Some(value)) => value,
        Ok(None) => return null_mut(),
        Err(message) => {
            io_error(env, message.message());
            return null_mut();
        }
    };
    let f = &**env;
    let result = objects(env, 3);
    let topic = utf(env, publication.topic.name());
    let payload = array(env, publication.payload);
    let class = (f.FindClass.unwrap())(env, c"java/lang/Boolean".as_ptr());
    if result.is_null() || topic.is_null() || payload.is_null() || class.is_null() {
        return null_mut();
    }
    let init = (jni_platform_lookup!("java/lang/Boolean", f.GetMethodID.unwrap()))(
        env,
        class,
        c"<init>".as_ptr(),
        c"(Z)V".as_ptr(),
    );
    if init.is_null() {
        return null_mut();
    }
    let retained = (f.NewObjectA.unwrap())(
        env,
        class,
        init,
        [jvalue {
            z: publication.retained as u8,
        }]
        .as_ptr(),
    );
    if retained.is_null() {
        return null_mut();
    }
    for (i, value) in [topic, payload, retained].into_iter().enumerate() {
        (f.SetObjectArrayElement.unwrap())(env, result, i as i32, value);
    }
    result
}

unsafe fn json_value(
    env: *mut JNIEnv,
    json: jobject,
    field: &str,
    null_is_missing: bool,
) -> Option<Vec<u16>> {
    let f = &**env;
    if json.is_null() || (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    let class = (f.GetObjectClass.unwrap())(env, json);
    let is_null = jni_member!(
        method,
        "org/json/JSONObject",
        c"isNull",
        c"(Ljava/lang/String;)Z",
        f.GetMethodID.unwrap(),
        env,
        class
    );
    let get = jni_member!(
        method,
        "org/json/JSONObject",
        c"optString",
        c"(Ljava/lang/String;)Ljava/lang/String;",
        f.GetMethodID.unwrap(),
        env,
        class
    );
    if is_null.is_null() || get.is_null() {
        return None;
    }
    let key = utf(env, field);
    if key.is_null() {
        return None;
    }
    let missing = null_is_missing
        && (f.CallBooleanMethodA.unwrap())(env, json, is_null, [jvalue { l: key }].as_ptr()) != 0;
    let result = if missing || (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        let value = (f.CallObjectMethodA.unwrap())(env, json, get, [jvalue { l: key }].as_ptr());
        let result = if value.is_null() {
            None
        } else {
            Some(text(env, value))
        };
        (f.DeleteLocalRef.unwrap())(env, value);
        result
    };
    (f.DeleteLocalRef.unwrap())(env, key);
    (f.DeleteLocalRef.unwrap())(env, class);
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_observerObserve(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    topic: jstring,
    json: jobject,
    empty: jboolean,
    retained: jboolean,
    now: jlong,
    debug: jboolean,
) -> jstring {
    let f = &**env;
    let topic = String::from_utf16_lossy(&text(env, topic));
    let Some(index) = mqtt::observer::TOPICS
        .iter()
        .position(|t| t.name() == topic)
    else {
        return null_mut();
    };
    let summary = if empty != 0 {
        "empty".into()
    } else if json.is_null() {
        "invalid-json".into()
    } else {
        let mut periodicity = -1;
        let mut lanes = 0;
        let class = (f.GetObjectClass.unwrap())(env, json);
        if index == 9 {
            let get = jni_member!(
                method,
                "org/json/JSONObject",
                c"optInt",
                c"(Ljava/lang/String;I)I",
                f.GetMethodID.unwrap(),
                env,
                class
            );
            if get.is_null() {
                return null_mut();
            }
            let key = utf(env, "periodicity");
            if key.is_null() {
                return null_mut();
            }
            periodicity = (f.CallIntMethodA.unwrap())(
                env,
                json,
                get,
                [jvalue { l: key }, jvalue { i: -1 }].as_ptr(),
            );
        } else if index == 7 {
            let get = jni_member!(
                method,
                "org/json/JSONObject",
                c"optJSONArray",
                c"(Ljava/lang/String;)Lorg/json/JSONArray;",
                f.GetMethodID.unwrap(),
                env,
                class
            );
            if get.is_null() {
                return null_mut();
            }
            let key = utf(env, "lanes");
            if key.is_null() {
                return null_mut();
            }
            let items =
                (f.CallObjectMethodA.unwrap())(env, json, get, [jvalue { l: key }].as_ptr());
            if !items.is_null() {
                let class = (f.GetObjectClass.unwrap())(env, items);
                let length = jni_member!(
                    method,
                    "org/json/JSONArray",
                    c"length",
                    c"()I",
                    f.GetMethodID.unwrap(),
                    env,
                    class
                );
                let item = jni_member!(
                    method,
                    "org/json/JSONArray",
                    c"optJSONObject",
                    c"(I)Lorg/json/JSONObject;",
                    f.GetMethodID.unwrap(),
                    env,
                    class
                );
                if length.is_null() || item.is_null() {
                    return null_mut();
                }
                let size = (f.CallIntMethodA.unwrap())(env, items, length, null());
                for i in 0..size {
                    let lane =
                        (f.CallObjectMethodA.unwrap())(env, items, item, [jvalue { i }].as_ptr());
                    if json_value(env, lane, "icon", false)
                        .is_some_and(|v| !mqtt::observer::blank(&v))
                    {
                        lanes += 1;
                    }
                    (f.DeleteLocalRef.unwrap())(env, lane);
                    if (f.ExceptionCheck.unwrap())(env) != 0 {
                        return null_mut();
                    }
                }
            }
        }
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
        mqtt::observer::summary(
            mqtt::observer::TOPICS[index],
            |field| json_value(env, json, field, true),
            periodicity,
            lanes,
        )
    };
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    let (array, words) = slots::<{ OBSERVER_SLOTS }>(env, owner);
    let mut state = observer_snapshot(words);
    let old = (f.GetObjectArrayElement.unwrap())(env, owner, index as i32 + 1);
    let previous = (!old.is_null()).then(|| String::from_utf16_lossy(&text(env, old)));
    let detail = if debug != 0 && !json.is_null() && matches!(index, 5 | 10) {
        format!(
            " distance={}",
            mqtt::observer::distance(&json_value(env, json, "distance", false).unwrap_or_default())
        )
    } else {
        String::new()
    };
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    let line = mqtt::observer::observe(
        &mut state,
        mqtt::observer::TOPICS[index],
        previous.as_deref(),
        &summary,
        retained != 0,
        now,
        debug != 0,
        &detail,
    );
    let summary = utf(env, &summary);
    if summary.is_null() {
        return null_mut();
    }
    store(env, array, &observer_words(&state));
    (f.SetObjectArrayElement.unwrap())(env, owner, index as i32 + 1, summary);
    line.map(|s| utf(env, &s)).unwrap_or(null_mut())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_observerKey(
    env: *mut JNIEnv,
    _: jclass,
    topic: jstring,
    summary: jstring,
) -> jstring {
    utf(
        env,
        &mqtt::observer::key(
            &String::from_utf16_lossy(&text(env, topic)),
            &String::from_utf16_lossy(&text(env, summary)),
        ),
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_observerRetryMillis(
    _: *mut JNIEnv,
    _: jclass,
) -> jlong {
    mqtt::observer::RETRY_MS
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_publishReply(
    env: *mut JNIEnv,
    _: jclass,
    header: jint,
    body: jbyteArray,
    packet_id: jint,
) -> jstring {
    let body = if body.is_null() {
        None
    } else {
        Some(bytes(env, body))
    };
    let acked = body
        .as_ref()
        .filter(|b| header & 0xf0 == 0x40 && b.len() >= 2)
        .map(|b| u16::from_be_bytes([b[0], b[1]]) as i32)
        .unwrap_or(-1);
    let result = if acked == packet_id {
        "ok".into()
    } else if body.is_none() {
        "no puback".into()
    } else {
        format!("puback={acked} wanted={packet_id}")
    };
    string(env, &result.encode_utf16().collect::<Vec<_>>())
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeEcarxMqtt_publishLoop(
    env: *mut JNIEnv,
    _: jclass,
    host: jobject,
    topic: jstring,
    payload: jstring,
) -> jstring {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 16) < 0 {
        return null_mut();
    }
    let run = || -> jstring {
        let class = (f.GetObjectClass.unwrap())(env, host);
        let connect = jni_member!(
            method,
            "run/jianyun/coplay/hud/EcarxProjectionChannel",
            c"mqttConnect",
            c"()Z",
            f.GetMethodID.unwrap(),
            env,
            class
        );
        let reason = jni_member!(
            method,
            "run/jianyun/coplay/hud/EcarxProjectionChannel",
            c"mqttConnectReason",
            c"()Ljava/lang/String;",
            f.GetMethodID.unwrap(),
            env,
            class
        );
        let publish = jni_member!(
            method,
            "run/jianyun/coplay/hud/EcarxProjectionChannel",
            c"mqttPublish",
            c"(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
            f.GetMethodID.unwrap(),
            env,
            class
        );
        let drop = jni_member!(
            method,
            "run/jianyun/coplay/hud/EcarxProjectionChannel",
            c"mqttDrop",
            c"()V",
            f.GetMethodID.unwrap(),
            env,
            class
        );
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
        let mut result = null_mut();
        for _ in 0..2 {
            let connected = (f.CallBooleanMethodA.unwrap())(env, host, connect, null());
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return null_mut();
            }
            if connected == 0 {
                return (f.CallObjectMethodA.unwrap())(env, host, reason, null());
            }
            result = (f.CallObjectMethodA.unwrap())(
                env,
                host,
                publish,
                [jvalue { l: topic }, jvalue { l: payload }].as_ptr(),
            );
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return null_mut();
            }
            if text(env, result) == [111, 107] {
                return result;
            }
            (f.CallVoidMethodA.unwrap())(env, host, drop, null());
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return null_mut();
            }
        }
        result
    };
    let result = run();
    (f.PopLocalFrame.unwrap())(env, result)
}
