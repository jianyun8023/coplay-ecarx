//! JNI route handles and feedback object conversion.
use super::queue;
use crate::platform::protocols::bplist;
use carplay_core::media::audio::route::{negotiated_format, AudioEncoding, AudioRoute};
use jni_sys::{jboolean, jclass, jint, jlong, jlongArray, jobject, JNIEnv};
use std::sync::Arc;

pub(super) unsafe fn retain(handle: jlong) -> Option<Arc<AudioRoute>> {
    if handle == 0 {
        return None;
    }
    Arc::increment_strong_count(handle as *const AudioRoute);
    Some(Arc::from_raw(handle as *const AudioRoute))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioRouteCreate(
    _env: *mut JNIEnv,
    _class: jclass,
    rate: jint,
    direct: jboolean,
) -> jlong {
    if rate <= 0 {
        return 0;
    }
    Arc::into_raw(AudioRoute::new(rate as i64, direct != 0)) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioRouteSetQueue(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    queue: jlong,
) {
    let target = queue::consume_reference(queue);
    if handle != 0 {
        (&*(handle as *const AudioRoute)).set_queue(target);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioRouteRetire(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        (&*(handle as *const AudioRoute)).retire();
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioRouteFeedback(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    reported: jlong,
    now: jlong,
) -> jlongArray {
    if handle == 0 {
        return std::ptr::null_mut();
    }
    let Some(feedback) = (&*(handle as *const AudioRoute)).feedback(reported as u32, now) else {
        return std::ptr::null_mut();
    };
    let row = [
        feedback.received as i64,
        feedback.ahead_ms,
        i64::from(feedback.overrun),
        feedback.max_ahead_ms,
        feedback.overrun_samples,
        feedback.overrun_span_ms,
        feedback.receive_age_ms,
    ];
    let out = ((**env).NewLongArray.unwrap())(env, row.len() as jint);
    if out.is_null() || ((**env).ExceptionCheck.unwrap())(env) != 0 {
        return std::ptr::null_mut();
    }
    ((**env).SetLongArrayRegion.unwrap())(env, out, 0, row.len() as jint, row.as_ptr());
    if ((**env).ExceptionCheck.unwrap())(env) != 0 {
        return std::ptr::null_mut();
    }
    out
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioRouteAnchor(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    first_sample: jint,
    origin_ns: jlong,
) {
    if handle != 0 {
        (&*(handle as *const AudioRoute)).anchor(first_sample, origin_ns);
    }
}

/// The complete single-stream feedback entry: the route owner computes sampleTime and assembles
/// the reply dict, with the platform-encoded connection and NTP objects put back unchanged.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioRouteFeedbackEntry(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    stream_type: jint,
    now: jlong,
    latency_ms: jint,
    connection: jobject,
    timestamp: jobject,
) -> jobject {
    let null = std::ptr::null_mut();
    if handle == 0 {
        return null;
    }
    let route = &*(handle as *const AudioRoute);
    let entry = route.feedback_entry(stream_type, now, latency_ms);
    let Some(map) = bplist::write_value(env, &entry.value) else {
        return null;
    };
    if entry.anchored {
        bplist::replace_map_value(env, map, "streamConnectionID", connection);
        if ((**env).ExceptionCheck.unwrap())(env) != 0 {
            return null;
        }
        bplist::replace_map_value(env, map, "timestamp", timestamp);
        if ((**env).ExceptionCheck.unwrap())(env) != 0 {
            return null;
        }
    }
    map
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioRouteDestroy(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        Arc::from_raw(handle as *const AudioRoute).close();
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_audioFormatBits(
    env: *mut JNIEnv,
    _class: jclass,
    bits: jlong,
) -> jni_sys::jintArray {
    let format = negotiated_format(bits as u64);
    let encoding = match format.encoding {
        AudioEncoding::Aac => 0,
        AudioEncoding::Opus => 1,
        AudioEncoding::Pcm => 2,
    };
    let row = [
        encoding,
        format.sample_rate,
        format.channels,
        format.clock_rate,
    ];
    let out = ((**env).NewIntArray.unwrap())(env, 4);
    if out.is_null() || ((**env).ExceptionCheck.unwrap())(env) != 0 {
        return std::ptr::null_mut();
    }
    ((**env).SetIntArrayRegion.unwrap())(env, out, 0, 4, row.as_ptr());
    if ((**env).ExceptionCheck.unwrap())(env) != 0 {
        return std::ptr::null_mut();
    }
    out
}
