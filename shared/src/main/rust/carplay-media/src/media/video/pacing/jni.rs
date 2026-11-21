//! GC-managed opaque timing values. No platform decoder, JNI global reference, or native heap lease.
use super::BacklogRecovery;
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

impl BacklogRecovery {
    fn values(&self) -> [i64; 6] {
        [
            (self.startup_ends_ns.is_some() as i64)
                | ((self.episode_start_ns.is_some() as i64) << 1)
                | ((self.last_observed_ns.is_some() as i64) << 2),
            self.startup_ends_ns.unwrap_or(0),
            self.episode_start_ns.unwrap_or(0),
            self.initial_span_ns,
            self.initial_pending_frames as i64,
            self.last_observed_ns.unwrap_or(0),
        ]
    }
    fn from_values(v: &[i64]) -> Option<Self> {
        if v.len() != 6 {
            return None;
        }
        Some(Self {
            startup_ends_ns: (v[0] & 1 != 0).then_some(v[1]),
            episode_start_ns: (v[0] & 2 != 0).then_some(v[2]),
            initial_span_ns: v[3],
            initial_pending_frames: v[4] as i32,
            last_observed_ns: (v[0] & 4 != 0).then_some(v[5]),
        })
    }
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

#[cfg(test)]
mod contracts {
    use super::*;
    #[test]
    fn backlog_state_preserves_the_wrapping_clock() {
        let mut recovery = BacklogRecovery::default();
        recovery.decoder_started(i64::MAX);
        let mut restored = BacklogRecovery::from_values(&recovery.values()).unwrap();
        recovery.reset();
        restored.reset();
        assert_eq!(recovery.values(), restored.values());
        assert_eq!(recovery.startup_ends_ns, Some(i64::MIN + 2_999_999_999));
    }
}
