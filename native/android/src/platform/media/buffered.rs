//! Buffered audio JNI, receiver FD lifetime, waits and clocks; policy stays in the audio owner.

use crate::platform::jvm::Env;
use crate::platform::protocols::bplist;
use carplay_core::media::audio::buffered::{
    anchor_reply, control_plan, feedback_reply, ControlPlan,
};
#[cfg(any(target_os = "android", target_os = "linux"))]
use carplay_core::media::audio::buffered::{frame_length, open_packet, OpenedFrame};
use carplay_core::media::audio::buffered_state::engine::{
    Action, Barrier, Eligibility, Engine, EngineStep, Operation,
};
use carplay_core::media::audio::buffered_state::{BufferedAudio, Control};
#[cfg(any(target_os = "android", target_os = "linux"))]
use carplay_core::media::audio::queue::AudioPacket;
use carplay_core::media::packet::{self, shared_pool, Packet, PacketHandle};
#[cfg(any(target_os = "android", target_os = "linux"))]
use carplay_core::protocols::crypto::StreamKey;
use jni_sys::{
    jboolean, jbyteArray, jclass, jint, jlong, jlongArray, jobject, jstring, jvalue, JNIEnv,
};
use std::sync::{Arc, Condvar, Mutex};

struct Buffered {
    state: Mutex<BufferedAudio>,
    changed: Condvar,
}

unsafe fn control_field(env: *mut JNIEnv, map: jobject, name: &std::ffi::CStr) -> Option<jobject> {
    let f = &**env;
    let class = (f.GetObjectClass.unwrap())(env, map);
    if class.is_null() {
        return None;
    }
    let method = (f.GetMethodID.unwrap())(
        env,
        class,
        c"get".as_ptr(),
        c"(Ljava/lang/Object;)Ljava/lang/Object;".as_ptr(),
    );
    if method.is_null() {
        return None;
    }
    let key = (f.NewStringUTF.unwrap())(env, name.as_ptr());
    if key.is_null() {
        return None;
    }
    let value = (f.CallObjectMethodA.unwrap())(env, map, method, [jvalue { l: key }].as_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(value)
    }
}

unsafe fn control_number_long(env: *mut JNIEnv, value: jobject) -> Option<Option<i64>> {
    let f = &**env;
    let number = (f.FindClass.unwrap())(env, c"java/lang/Number".as_ptr());
    if number.is_null() {
        return None;
    }
    if value.is_null() || (f.IsInstanceOf.unwrap())(env, value, number) == 0 {
        return Some(None);
    }
    let method = (f.GetMethodID.unwrap())(env, number, c"longValue".as_ptr(), c"()J".as_ptr());
    if method.is_null() {
        return None;
    }
    let result = (f.CallLongMethodA.unwrap())(env, value, method, std::ptr::null());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(Some(result))
    }
}

unsafe fn control_number_double(env: *mut JNIEnv, value: jobject) -> Option<Option<f64>> {
    let f = &**env;
    let number = (f.FindClass.unwrap())(env, c"java/lang/Number".as_ptr());
    if number.is_null() {
        return None;
    }
    if value.is_null() || (f.IsInstanceOf.unwrap())(env, value, number) == 0 {
        return Some(None);
    }
    let method = (f.GetMethodID.unwrap())(env, number, c"doubleValue".as_ptr(), c"()D".as_ptr());
    if method.is_null() {
        return None;
    }
    let result = (f.CallDoubleMethodA.unwrap())(env, value, method, std::ptr::null());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(Some(result))
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_bufferedPlan(
    env: *mut JNIEnv,
    _class: jclass,
    method: jstring,
    body: jobject,
) -> jlongArray {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 24) < 0 {
        return std::ptr::null_mut();
    }
    let result = (|| -> Option<jlongArray> {
        let rtp = control_number_long(env, control_field(env, body, c"rtpTime")?)?;
        let rate = control_number_double(env, control_field(env, body, c"rate")?)?;
        let size = (f.GetStringLength.unwrap())(env, method);
        let mut units = vec![0u16; size as usize];
        (f.GetStringRegion.unwrap())(env, method, 0, size, units.as_mut_ptr());
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        let method = String::from_utf16_lossy(&units);
        let flush = if method == "FLUSHBUFFERED" {
            control_number_long(env, control_field(env, body, c"flushUntilTS")?)?
        } else {
            None
        };
        let plan = control_plan(&method, rtp, rate, flush);
        let words = match plan {
            ControlPlan::Noop => [0, 0, 0, 0],
            ControlPlan::SetRate { timestamp, rate } => {
                [1, timestamp.is_some() as i64, timestamp.unwrap_or(0), rate]
            }
            ControlPlan::Anchor => [2, 0, 0, 0],
            ControlPlan::Flush { timestamp } => [3, 1, timestamp, 0],
        };
        let out = (f.NewLongArray.unwrap())(env, words.len() as jint);
        if out.is_null() {
            return None;
        }
        (f.SetLongArrayRegion.unwrap())(env, out, 0, words.len() as jint, words.as_ptr());
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            None
        } else {
            Some(out)
        }
    })();
    (f.PopLocalFrame.unwrap())(env, result.unwrap_or(std::ptr::null_mut())) as jlongArray
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_bufferedCreate(
    _env: *mut JNIEnv,
    _class: jclass,
    sample_rate: jint,
) -> jlong {
    if sample_rate <= 0 {
        return 0;
    }
    Box::into_raw(Box::new(Arc::new(Buffered {
        state: Mutex::new(BufferedAudio::new(sample_rate as i64)),
        changed: Condvar::new(),
    }))) as jlong
}

unsafe fn owner<'a>(handle: jlong) -> &'a Arc<Buffered> {
    &*(handle as *const Arc<Buffered>)
}

unsafe fn write_longs(env: *mut JNIEnv, out: jni_sys::jlongArray, values: &[i64]) -> bool {
    ((**env).SetLongArrayRegion.unwrap())(env, out, 0, values.len() as i32, values.as_ptr());
    !Env(env).clear_exception()
}

/// The step's separately retained packet remains valid across a reentrant platform callback.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_bufferedNext(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    now_ns: jlong,
    out: jni_sys::jlongArray,
) -> jlong {
    if handle == 0 || Env(env).array_len(out) < 3 {
        return 0;
    }
    let owner = owner(handle);
    let step = owner.state.lock().unwrap().next(now_ns);
    owner.changed.notify_all();
    let Some(step) = step else {
        return 0;
    };
    if !write_longs(
        env,
        out,
        &[step.sample as i64, step.start as i64, step.generation],
    ) {
        packet::release(step.packet);
        return 0;
    }
    step.packet.as_ptr() as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_bufferedCommit(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    generation: jlong,
) -> jni_sys::jboolean {
    (handle != 0 && owner(handle).state.lock().unwrap().commit(generation)) as u8
}

/// op 0 GETANCHOR, 1 SETRATE, 2 FLUSH, 3 feedback. All times are sampled by the caller once.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_bufferedControl(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    op: jint,
    has_timestamp: jboolean,
    timestamp: jlong,
    rate: jint,
    ntp_seconds: jlong,
    ntp_fraction: jlong,
    now_ns: jlong,
    out: jni_sys::jlongArray,
) {
    if handle == 0 || Env(env).array_len(out) < 5 {
        return;
    }
    let owner = owner(handle);
    let mut state = owner.state.lock().unwrap();
    let timestamp = (has_timestamp != 0).then_some(timestamp as u32);
    let ntp = ((ntp_seconds as i128) << 32) + ntp_fraction as u32 as i128;
    let operation = match op {
        1 => Control::SetRate {
            timestamp,
            rate,
            ntp,
        },
        2 => Control::Flush { timestamp },
        3 => Control::Feedback,
        _ => Control::Anchor,
    };
    let snapshot = state.control(operation, now_ns);
    write_longs(
        env,
        out,
        &[
            snapshot.position.map(|p| p as i64).unwrap_or(-1),
            (snapshot.ntp >> 32) as i64,
            (snapshot.ntp & 0xffff_ffff) as i64,
            snapshot.rate as i64,
            snapshot.stop as i64,
        ],
    );
    owner.changed.notify_all();
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_bufferedAnchor(
    env: *mut JNIEnv,
    _: jclass,
    snapshot: jni_sys::jlongArray,
) -> jni_sys::jobject {
    let f = &**env;
    let mut values = [0; 5];
    (f.GetLongArrayRegion.unwrap())(env, snapshot, 0, 5, values.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 || values[0] < 0 {
        return std::ptr::null_mut();
    }
    let Some(map) = bplist::write_value(
        env,
        &anchor_reply(values[0] as u32, values[1], values[3] as i32),
    ) else {
        return std::ptr::null_mut();
    };
    let class = (f.FindClass.unwrap())(env, c"java/math/BigInteger".as_ptr());
    if class.is_null() {
        return std::ptr::null_mut();
    }
    let ctor = (f.GetMethodID.unwrap())(
        env,
        class,
        c"<init>".as_ptr(),
        c"(Ljava/lang/String;)V".as_ptr(),
    );
    if ctor.is_null() {
        return std::ptr::null_mut();
    }
    let fraction = ((values[2] as u32 as u64) << 32).to_string();
    let big = (f.NewObjectA.unwrap())(
        env,
        class,
        ctor,
        [jni_sys::jvalue {
            l: Env(env).string(&fraction),
        }]
        .as_ptr(),
    );
    if big.is_null() {
        return std::ptr::null_mut();
    }
    bplist::replace_map_value(env, map, "networkTimeFrac", big);
    map
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_bufferedFeedback(
    env: *mut JNIEnv,
    _: jclass,
    stream_type: jint,
    rate: jint,
    position: jlong,
    connection: jni_sys::jobject,
    ntp: jni_sys::jobject,
    now: jlong,
) -> jni_sys::jobject {
    let Some(map) = bplist::write_value(env, &feedback_reply(stream_type, rate, position, now))
    else {
        return std::ptr::null_mut();
    };
    if position >= 0 {
        bplist::replace_map_value(env, map, "streamConnectionID", connection);
        if ((**env).ExceptionCheck.unwrap())(env) != 0 {
            return std::ptr::null_mut();
        }
        bplist::replace_map_value(env, map, "timestamp", ntp);
    }
    map
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_bufferedDestroy(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jni_sys::jboolean {
    if handle == 0 {
        return 0;
    }
    let owner = Box::from_raw(handle as *mut Arc<Buffered>);
    let stop = owner.state.lock().unwrap().close();
    owner.changed.notify_all();
    stop as u8
}

#[cfg(any(target_os = "android", target_os = "linux"))]
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_bufferedStart(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    fd: jint,
    key: jbyteArray,
    callbacks: jni_sys::jobject,
) -> jlong {
    use crate::platform::stream::{self, Callbacks, Control};
    let e = Env(env);
    let mut bytes = [0u8; 32];
    if handle == 0 || fd < 0 || e.array_len(key) != 32 || !e.read_array(key, 0, &mut bytes) {
        return 0;
    }
    let Some(key) = StreamKey::new(&bytes) else {
        return 0;
    };
    let Some(callbacks) = Callbacks::new(e, callbacks) else {
        return 0;
    };
    let owner = owner(handle).clone();
    stream::spawn(
        e,
        "airplay-buffered-rx",
        Control::new(fd),
        callbacks,
        move |env, control, callbacks| {
            let Some(fd) = control.socket() else { return };
            let pool = shared_pool().clone();
            let (mut received_bytes, mut failures) = (0u64, 0u64);
            let mut window_start = carplay_core::media::stats::Clock::now_ns(
                &crate::platform::media::stats::SystemClock,
            );
            let error = (|| -> Result<(), String> {
            loop {
                if control.closed() { return Ok(()); }
                let mut prefix = [0u8; 2];
                if !stream::recv_exact(fd, prefix.as_mut_ptr(), 2).map_err(|e| e.to_string())? { return Ok(()); }
                let length = frame_length(prefix)?;
                let mut writer = pool.writer(length.payload);
                let mut packet = match stream::recv_exact(fd, writer.as_mut_ptr(), length.payload) {
                    // A successful exact read initialized the entire payload before returning.
                    Ok(true) => unsafe { writer.finish(length.payload) },
                    Ok(false) => { writer.recycle(); return Ok(()); }
                    Err(e) => { writer.recycle(); return Err(e.to_string()); }
                };
                let Some(opened) = open_packet(&key, &mut packet) else {
                    packet.recycle();
                    failures += 1;
                    if failures <= 3 { callbacks.log(env, 1, "Buffered audio: frame did not open"); }
                    continue;
                };
                let OpenedFrame::Audio { timestamp } = opened else { packet.recycle(); continue; };
                let frame = AudioPacket::from_handle(packet.into_handle(), timestamp, 0);
                received_bytes += length.wire as u64;
                let mut state = owner.state.lock().unwrap();
                while state.accepts(timestamp) && state.full(frame.size()) {
                    state = owner.changed.wait(state).unwrap();
                }
                if state.is_closed() { return Ok(()); }
                if !state.accepts(timestamp) { continue; }
                let delay_ms = state.push(frame);
                owner.changed.notify_all();
                let now = carplay_core::media::stats::Clock::now_ns(&crate::platform::media::stats::SystemClock);
                if now - window_start >= 10_000_000_000 {
                    let queued_seconds = state.queued_seconds();
                    drop(state);
                    callbacks.log(env, 0, &format!("Buffered audio: queued {queued_seconds} s, received {} kbit/s impl=rust",
                        received_bytes * 8 * 1_000_000 / ((now - window_start) as u64 / 1000) / 1000));
                    received_bytes = 0;
                    window_start = now;
                    state = owner.state.lock().unwrap();
                }
                // An interruptible timed wait paces intake without holding the queue lock.
                // Spurious wakes/control changes do not turn a paced fill into a burst.
                if delay_ms > 0 {
                    let _ = owner.changed.wait_timeout_while(state, std::time::Duration::from_millis(delay_ms as u64),
                        |state| !state.is_closed()).unwrap();
                }
            }
        })().err();
            if !control.closed() {
                callbacks.ended(env, error.as_deref());
            }
        },
    )
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_packetSize(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jint {
    packet::size(PacketHandle::from_ptr(handle as *mut Packet)) as jint
}

/// A pooled packet holding a copy of `length` bytes of `bytes`, for a Kotlin receiver's packet that
/// native code must read (Opus decoding); 0 on bad arguments.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_packetWrap(
    env: *mut JNIEnv,
    _class: jclass,
    bytes: jbyteArray,
    length: jint,
) -> jlong {
    let e = Env(env);
    if length < 0 || length as usize > e.array_len(bytes) {
        return 0;
    }
    let length = length as usize;
    let mut writer = shared_pool().writer(length);
    let f = &**env;
    (f.GetByteArrayRegion.unwrap())(env, bytes, 0, length as jint, writer.as_mut_ptr().cast());
    if e.clear_exception() {
        writer.recycle();
        return 0;
    }
    // GetByteArrayRegion initialized the requested prefix without a pending exception.
    let packet = writer.finish(length);
    packet.into_handle().as_ptr() as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_bufferedEngineCreate(
    env: *mut JNIEnv,
    _class: jclass,
) -> jlongArray {
    let f = &**env;
    let values = [engine_state(Engine::Idle), 0];
    let result = (f.NewLongArray.unwrap())(env, values.len() as jint);
    if !result.is_null() {
        (f.SetLongArrayRegion.unwrap())(env, result, 0, values.len() as jint, values.as_ptr());
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_bufferedEngineStep(
    env: *mut JNIEnv,
    _class: jclass,
    state: jlong,
    operation: jint,
    eligibility: jlong,
    facts: jint,
) -> jlongArray {
    let f = &**env;
    let Some(step) = engine_step(state, operation, eligibility, facts) else {
        let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
        if !class.is_null() {
            (f.ThrowNew.unwrap())(env, class, c"Invalid buffered engine value".as_ptr());
        }
        return std::ptr::null_mut();
    };
    let values = [
        engine_state(step.state),
        i64::from(step.action != Action::None),
        match step.barrier {
            Barrier::Unchanged => 0,
            Barrier::Clear => 1,
            Barrier::RetirementOnly => 2,
        },
        match step.old_eligibility {
            None => -1,
            Some(Eligibility::Eligible) => 0,
            Some(Eligibility::Retired) => 1,
        },
    ];
    let result = (f.NewLongArray.unwrap())(env, values.len() as jint);
    if !result.is_null() {
        (f.SetLongArrayRegion.unwrap())(env, result, 0, values.len() as jint, values.as_ptr());
    }
    result
}

fn engine_state(state: Engine) -> i64 {
    match state {
        Engine::Idle => 0,
        Engine::Installing => 1,
        Engine::Cancelled => 2,
        Engine::Retiring => 3,
    }
}

/// Validate opaque host values once before passing named facts to the core.
fn engine_step(state: i64, operation: i32, eligibility: i64, facts: i32) -> Option<EngineStep> {
    let state = match state {
        0 => Engine::Idle,
        1 => Engine::Installing,
        2 => Engine::Cancelled,
        3 => Engine::Retiring,
        _ => return None,
    };
    let eligibility = match eligibility {
        0 => Eligibility::Eligible,
        1 => Eligibility::Retired,
        _ => return None,
    };
    let mask = match operation {
        0 | 2 | 4 => 7,
        1 | 3 => 31,
        _ => return None,
    };
    if facts & !mask != 0 {
        return None;
    }
    let operation = match operation {
        0 => Operation::Preflight {
            closed: facts & 1 != 0,
            has_retiring_stream: facts & 2 != 0,
            cleanup_complete: facts & 4 != 0,
        },
        1 => Operation::Begin {
            closed: facts & 1 != 0,
            has_retiring_stream: facts & 2 != 0,
            cleanup_complete: facts & 4 != 0,
            has_previous_owner: facts & 8 != 0,
            same_owner_session: facts & 16 != 0,
        },
        2 => Operation::Cancel {
            matches_transition_session: facts & 1 != 0,
            has_candidate: facts & 2 != 0,
            has_registered_stream: facts & 4 != 0,
        },
        3 => Operation::Finish {
            close_returned_normally: facts & 1 != 0,
            has_retiring_stream: facts & 2 != 0,
            cleanup_complete: facts & 4 != 0,
            same_transition: facts & 8 != 0,
            closed: facts & 16 != 0,
        },
        4 => Operation::Cleanup {
            same_transition: facts & 1 != 0,
            has_retiring_stream: facts & 2 != 0,
            cleanup_complete: facts & 4 != 0,
        },
        _ => return None,
    };
    Some(state.step(operation, eligibility))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::mpsc;
    use std::time::Duration;

    #[test]
    fn engine_boundary_rejects_invalid_tokens_flags_and_preserves_numeric_rows() {
        for state in [i64::MIN, -1, 4, i64::MAX] {
            assert!(engine_step(state, 0, 0, 0).is_none());
        }
        for (operation, eligibility, facts) in
            [(0, 2, 0), (9, 0, 0), (0, 0, 8), (1, 0, 32), (2, 0, -1)]
        {
            assert!(engine_step(0, operation, eligibility, facts).is_none());
        }
        let begin = engine_step(0, 1, 0, 8).unwrap();
        assert_eq!(engine_state(begin.state), 1);
        assert_eq!(begin.action, Action::Accept);
        assert_eq!(begin.old_eligibility, Some(Eligibility::Retired));
        let cancel = engine_step(1, 2, 0, 3).unwrap();
        assert_eq!(engine_state(cancel.state), 2);
        assert_eq!(cancel.action, Action::CloseCandidate);
    }

    #[test]
    fn destroy_wakes_a_retained_receiver_waiting_for_capacity_or_pacing() {
        for paced in [false, true] {
            let handle = unsafe {
                Java_run_jianyun_coplay_airplay_NativeMedia_bufferedCreate(
                    std::ptr::null_mut(),
                    std::ptr::null_mut(),
                    48_000,
                )
            };
            let receiver = unsafe { owner(handle).clone() };
            let (ready_tx, ready_rx) = mpsc::channel();
            let (done_tx, done_rx) = mpsc::channel();
            let worker = std::thread::spawn(move || {
                let mut state = receiver.state.lock().unwrap();
                ready_tx.send(()).unwrap();
                if paced {
                    let (state, result) = receiver
                        .changed
                        .wait_timeout_while(state, Duration::from_secs(5), |state| {
                            !state.is_closed()
                        })
                        .unwrap();
                    assert!(!result.timed_out());
                    assert!(state.is_closed());
                } else {
                    while !state.is_closed() {
                        state = receiver.changed.wait(state).unwrap();
                    }
                }
                done_tx.send(()).unwrap();
            });
            ready_rx.recv_timeout(Duration::from_secs(1)).unwrap();
            assert_eq!(
                unsafe {
                    Java_run_jianyun_coplay_airplay_NativeMedia_bufferedDestroy(
                        std::ptr::null_mut(),
                        std::ptr::null_mut(),
                        handle,
                    )
                },
                0
            );
            done_rx.recv_timeout(Duration::from_secs(1)).unwrap();
            worker.join().unwrap();
        }
    }
}
