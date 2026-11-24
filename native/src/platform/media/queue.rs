//! JNI queue handles and Java array publication; queue state stays in the audio owner.
use crate::media::audio::queue::{AudioPacket, QueueOwner};
use crate::media::packet::{Packet, PacketHandle};
use crate::platform::jvm::Env;
use jni_sys::{jboolean, jclass, jint, jlong, jlongArray, JNIEnv};

/// The caller must own a queue reference for the duration of the borrow.
unsafe fn owner<'a>(handle: jlong) -> Option<&'a QueueOwner> {
    (handle != 0).then(|| &*(handle as *const QueueOwner))
}

/// A retained reference transferred by Kotlin's lifetime monitor (also consumed by a route).
pub(super) unsafe fn consume_reference(handle: jlong) -> Option<std::sync::Arc<QueueOwner>> {
    (handle != 0).then(|| std::sync::Arc::from_raw(handle as *const QueueOwner))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueCreate(
    _env: *mut JNIEnv,
    _class: jclass,
    clock_rate: jint,
    media: jboolean,
) -> jlong {
    if clock_rate <= 0 {
        return 0;
    }
    std::sync::Arc::into_raw(QueueOwner::new(clock_rate as i64, media != 0)) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueRetain(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jlong {
    if handle != 0 {
        std::sync::Arc::increment_strong_count(handle as *const QueueOwner);
    }
    handle
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueRelease(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    drop(consume_reference(handle));
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueuePush(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    packet: jlong,
    sample: jint,
    arrived_ns: jlong,
) -> jint {
    if packet == 0 {
        return 0;
    }
    let packet = AudioPacket {
        handle: PacketHandle(packet as *mut Packet),
        sample: sample as u32,
        arrived_ns,
    };
    let Some(owner) = owner(handle) else { return 0 };
    let (accepted, removed) = owner.push(packet);
    ((removed as i32) << 1) | accepted as i32
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueuePoll(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    out: jlongArray,
    timeout_ms: jlong,
) -> jlong {
    let len = Env(env).array_len(out);
    if len < 2 {
        return 0;
    }
    let Some(owner) = owner(handle) else { return 0 };
    let Some(packet) = owner.poll(timeout_ms) else {
        return 0;
    };
    let values = [
        packet.sample as i64,
        packet.arrived_ns,
        packet.size() as i64,
    ];
    ((**env).SetLongArrayRegion.unwrap())(env, out, 0, len.min(3) as i32, values.as_ptr());
    if ((**env).ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    packet.into_handle().0 as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueEvent(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    out: jlongArray,
) -> jboolean {
    if Env(env).array_len(out) < 3 {
        return 0;
    }
    let Some(event) = owner(handle).and_then(QueueOwner::event) else {
        return 0;
    };
    ((**env).SetLongArrayRegion.unwrap())(env, out, 0, 3, event.as_ptr());
    (((**env).ExceptionCheck.unwrap())(env) == 0) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueStats(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    out: jlongArray,
    reset: jboolean,
) {
    if Env(env).array_len(out) < 5 {
        return;
    }
    let Some(owner) = owner(handle) else { return };
    owner.report_stats(|state| {
        let values = [
            state.received as i64,
            state.dropped as i64,
            state.dropped_total as i64,
            state.last_arrival,
            state.max_gap_ms,
        ];
        ((**env).SetLongArrayRegion.unwrap())(env, out, 0, 5, values.as_ptr());
        ((**env).ExceptionCheck.unwrap())(env) == 0 && reset != 0
    });
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueSize(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jint {
    owner(handle).map_or(0, |o| o.size() as jint)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueuePending(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    dropped: jlongArray,
) -> jlong {
    let Some(owner) = owner(handle) else { return 0 };
    owner.pending_frames(|dropped_total| {
        if !dropped.is_null() && Env(env).array_len(dropped) >= 1 {
            let value = dropped_total as i64;
            ((**env).SetLongArrayRegion.unwrap())(env, dropped, 0, 1, &value);
            if ((**env).ExceptionCheck.unwrap())(env) != 0 {
                return false;
            }
        }
        true
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueArrivals(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    since_ns: jlong,
    now_ns: jlong,
    sample_rate: jint,
) -> f64 {
    if sample_rate <= 0 {
        return 0.0;
    }
    owner(handle).map_or(0.0, |o| {
        o.arrived_frame_ns(since_ns, now_ns, sample_rate as i64)
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioQueueDestroy(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    stats: jlongArray,
) {
    if let Some(owner) = consume_reference(handle) {
        let row = owner.close();
        if !stats.is_null() && Env(env).array_len(stats) >= 5 {
            ((**env).SetLongArrayRegion.unwrap())(env, stats, 0, 5, row.as_ptr());
        }
    }
}
