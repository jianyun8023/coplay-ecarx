//! GC-managed opaque timing values. No platform decoder, JNI global reference, or native heap lease.
use crate::media::video::pacing::BacklogRecovery;
use jni_sys::{jboolean, jclass, jint, jlong, jlongArray, JNIEnv};

unsafe fn invalid(env: *mut JNIEnv) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        (f.ThrowNew.unwrap())(
            env,
            class,
            c"Invalid video timing state or configuration".as_ptr(),
        );
    }
}
unsafe fn read(env: *mut JNIEnv, input: jlongArray) -> Option<Vec<i64>> {
    if input.is_null() {
        invalid(env);
        return None;
    }
    let f = &**env;
    let count = (f.GetArrayLength.unwrap())(env, input);
    let mut values = vec![0; count as usize];
    if count > 0 {
        (f.GetLongArrayRegion.unwrap())(env, input, 0, count, values.as_mut_ptr());
    }
    ((f.ExceptionCheck.unwrap())(env) == 0).then_some(values)
}
unsafe fn write(env: *mut JNIEnv, target: jlongArray, values: &[i64]) {
    ((**env).SetLongArrayRegion.unwrap())(env, target, 0, values.len() as i32, values.as_ptr());
}
unsafe fn array(env: *mut JNIEnv, values: &[i64]) -> jlongArray {
    let out = ((**env).NewLongArray.unwrap())(env, values.len() as i32);
    if !out.is_null() {
        write(env, out, values);
    }
    out
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoTiming_backlogCreate(
    env: *mut JNIEnv,
    _: jclass,
) -> jlongArray {
    array(env, &BacklogRecovery::default().values())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeVideoTiming_backlogEvent(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    event: jint,
    now: jlong,
    received: jlong,
    pending: jint,
    newest: jlong,
    has_newest: jboolean,
) -> jboolean {
    let Some(v) = read(env, state) else {
        return 0;
    };
    let Some(mut owner) = BacklogRecovery::from_values(&v) else {
        invalid(env);
        return 0;
    };
    let result = match event {
        0 => owner.observe(
            now,
            received,
            pending.max(0) as usize,
            (has_newest != 0).then_some(newest),
        ),
        1 => {
            owner.reset();
            false
        }
        2 => {
            owner.decoder_started(now);
            false
        }
        _ => {
            invalid(env);
            return 0;
        }
    };
    write(env, state, &owner.values());
    result as jboolean
}
