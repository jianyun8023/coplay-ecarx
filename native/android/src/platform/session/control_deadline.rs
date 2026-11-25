use carplay_core::session::control_deadline::Deadline;
use jni_sys::{jboolean, jclass, jlong, jlongArray, JNIEnv};
use std::ptr::null_mut;

unsafe fn read(env: *mut JNIEnv, token: jlongArray) -> Option<Deadline> {
    let f = &**env;
    match (f.GetArrayLength.unwrap())(env, token) {
        0 => Some(Deadline::AuthenticatedUnlimited),
        2 => {
            let mut values = [0; 2];
            (f.GetLongArrayRegion.unwrap())(env, token, 0, 2, values.as_mut_ptr());
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return None;
            }
            Some(Deadline::Budgeted {
                started: values[0],
                timeout: values[1],
            })
        }
        _ => {
            let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
            if !class.is_null() {
                (f.ThrowNew.unwrap())(env, class, c"Invalid control deadline token".as_ptr());
            }
            None
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeControlDeadline_create(
    env: *mut JNIEnv,
    _class: jclass,
    timeout: jlong,
    started: jlong,
) -> jlongArray {
    let f = &**env;
    let token = (f.NewLongArray.unwrap())(env, 2);
    if token.is_null() {
        return null_mut();
    }
    (f.SetLongArrayRegion.unwrap())(env, token, 0, 2, [started, timeout].as_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        null_mut()
    } else {
        token
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeControlDeadline_authenticated(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
) -> jlongArray {
    let Some(state) = read(env, token) else {
        return null_mut();
    };
    if state.authenticated() == state {
        token
    } else {
        ((**env).NewLongArray.unwrap())(env, 0)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeControlDeadline_needsClock(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
) -> jboolean {
    read(env, token).is_some_and(Deadline::needs_clock) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeControlDeadline_remainingMillis(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    now: jlong,
) -> jlong {
    read(env, token)
        .map(|state| state.remaining(now))
        .unwrap_or(0)
}
