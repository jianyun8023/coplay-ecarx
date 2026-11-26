use crate::platform::jvm::Env;
use carplay_core::media::audio::echo::{
    capture_end, capture_read, CaptureClock, EchoReference, SharedReference,
};
use jni_sys::{
    jboolean, jbyteArray, jclass, jint, jlong, jlongArray, jobject, jshortArray, JNIEnv, JNI_ABORT,
};
use std::sync::{Arc, Mutex};

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeEchoReference_create(
    _: *mut JNIEnv,
    _: jclass,
    rate: jint,
    millis: jint,
) -> jlong {
    let capacity = rate as i64 * millis as i64 / 1000;
    if rate <= 0 || millis <= 0 || capacity <= 0 || capacity > i32::MAX as i64 {
        return 0;
    }
    Box::into_raw(Box::new(Arc::new(Mutex::new(EchoReference::new(
        rate,
        capacity as usize,
    ))))) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeEchoReference_retain(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) -> jlong {
    let Some(target) = (handle as *const SharedReference).as_ref() else {
        return 0;
    };
    Box::into_raw(Box::new(target.clone())) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeEchoReference_destroy(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut SharedReference));
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeEchoReference_append(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    pcm: jbyteArray,
    offset: jint,
    length: jint,
    channels: jint,
    playing: jboolean,
    pending: jlong,
    now: jlong,
) {
    let f = &**env;
    let size = (f.GetArrayLength.unwrap())(env, pcm);
    if handle == 0
        || offset < 0
        || length < 0
        || offset > size
        || length > size - offset
        || channels <= 0
    {
        return;
    }
    let bytes = (f.GetByteArrayElements.unwrap())(env, pcm, std::ptr::null_mut());
    if bytes.is_null() {
        return;
    }
    (&*(handle as *const SharedReference))
        .lock()
        .unwrap()
        .append(
            std::slice::from_raw_parts(bytes.add(offset as usize).cast(), length as usize),
            channels as usize,
            if playing != 0 { Some(pending) } else { None },
            now,
        );
    (f.ReleaseByteArrayElements.unwrap())(env, pcm, bytes, JNI_ABORT);
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeEchoReference_appendBuffer(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    pcm: jobject,
    offset: jint,
    length: jint,
    channels: jint,
    playing: jboolean,
    pending: jlong,
    now: jlong,
) {
    let Some((bytes, size)) = Env(env).direct_buffer(pcm) else {
        return;
    };
    if handle == 0
        || offset < 0
        || length < 0
        || offset as usize > size
        || length as usize > size - offset as usize
        || channels <= 0
    {
        return;
    }
    (&*(handle as *const SharedReference))
        .lock()
        .unwrap()
        .append(
            std::slice::from_raw_parts(bytes.add(offset as usize), length as usize),
            channels as usize,
            if playing != 0 { Some(pending) } else { None },
            now,
        );
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeEchoReference_reset(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    let Some(target) = (handle as *const SharedReference).as_ref() else {
        return;
    };
    target.lock().unwrap().reset();
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeEchoReference_read(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    out: jshortArray,
    end: jlong,
) -> jboolean {
    let Some(target) = (handle as *const SharedReference).as_ref() else {
        return 0;
    };
    let f = &**env;
    let size = (f.GetArrayLength.unwrap())(env, out) as usize;
    let values = (f.GetShortArrayElements.unwrap())(env, out, std::ptr::null_mut());
    if values.is_null() {
        return 0;
    }
    let heard = target
        .lock()
        .unwrap()
        .read(std::slice::from_raw_parts_mut(values, size), end);
    (f.ReleaseShortArrayElements.unwrap())(env, out, values, 0);
    heard as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeEchoReference_captureRead(
    env: *mut JNIEnv,
    _: jclass,
    owner: jlongArray,
    rate: jint,
    samples: jint,
    now: jlong,
    stamped: jboolean,
    timestamp: jlong,
    position: jlong,
) {
    let f = &**env;
    let mut state = [0; 3];
    (f.GetLongArrayRegion.unwrap())(env, owner, 0, 3, state.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let mut clock = CaptureClock {
        total_samples: state[0],
        read_samples: state[1],
        read_end_ns: state[2],
    };
    capture_read(
        &mut clock,
        rate,
        samples,
        now,
        stamped != 0,
        timestamp,
        position,
    );
    state = [clock.total_samples, clock.read_samples, clock.read_end_ns];
    (f.SetLongArrayRegion.unwrap())(env, owner, 0, 3, state.as_ptr());
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeEchoReference_captureEnd(
    env: *mut JNIEnv,
    _: jclass,
    owner: jlongArray,
    rate: jint,
    samples: jint,
) -> jlong {
    let f = &**env;
    let mut state = [0; 3];
    (f.GetLongArrayRegion.unwrap())(env, owner, 0, 3, state.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    capture_end(
        &CaptureClock {
            total_samples: state[0],
            read_samples: state[1],
            read_end_ns: state[2],
        },
        rate,
        samples,
    )
}
