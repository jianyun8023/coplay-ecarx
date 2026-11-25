use carplay_core::session::report_subscription::{ReportKind, Subscription, SubscriptionSnapshot};
use jni_sys::{jboolean, jclass, jlong, jlongArray, JNIEnv};
use std::ptr::null_mut;

const WORDS: usize = 4;
fn encode(state: Subscription) -> [i64; WORDS] {
    let snapshot = state.snapshot();
    [
        (snapshot.kind == ReportKind::Vehicle) as i64,
        snapshot.active as i64,
        snapshot.last_report_at_nanos,
        snapshot.logged as i64,
    ]
}
unsafe fn invalid(env: *mut JNIEnv) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        (f.ThrowNew.unwrap())(env, class, c"Invalid iAP2 report subscription".as_ptr());
        (f.DeleteLocalRef.unwrap())(env, class);
    }
}
unsafe fn read(env: *mut JNIEnv, array: jlongArray) -> Option<Subscription> {
    let f = &**env;
    if array.is_null() || (f.GetArrayLength.unwrap())(env, array) != WORDS as i32 {
        invalid(env);
        return None;
    }
    let mut words = [0; WORDS];
    (f.GetLongArrayRegion.unwrap())(env, array, 0, WORDS as i32, words.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    let state =
        ((0..=1).contains(&words[0]) && (0..=1).contains(&words[1]) && (0..=1).contains(&words[3]))
            .then(|| {
                Subscription::from_snapshot(SubscriptionSnapshot {
                    kind: if words[0] != 0 {
                        ReportKind::Vehicle
                    } else {
                        ReportKind::Location
                    },
                    active: words[1] != 0,
                    last_report_at_nanos: words[2],
                    logged: words[3] != 0,
                })
            });
    if state.is_none() {
        invalid(env);
    }
    state
}
unsafe fn save(env: *mut JNIEnv, array: jlongArray, state: Subscription) {
    ((**env).SetLongArrayRegion.unwrap())(env, array, 0, WORDS as i32, encode(state).as_ptr());
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2ReportSubscription_create(
    env: *mut JNIEnv,
    _class: jclass,
    vehicle: jboolean,
) -> jlongArray {
    let array = ((**env).NewLongArray.unwrap())(env, WORDS as i32);
    if array.is_null() {
        return null_mut();
    }
    save(
        env,
        array,
        Subscription::new(if vehicle != 0 {
            ReportKind::Vehicle
        } else {
            ReportKind::Location
        }),
    );
    if ((**env).ExceptionCheck.unwrap())(env) != 0 {
        null_mut()
    } else {
        array
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2ReportSubscription_start(
    env: *mut JNIEnv,
    _class: jclass,
    array: jlongArray,
    active: jboolean,
) {
    if let Some(mut state) = read(env, array) {
        state.start(active != 0);
        save(env, array, state);
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2ReportSubscription_stop(
    env: *mut JNIEnv,
    _class: jclass,
    array: jlongArray,
) {
    if let Some(mut state) = read(env, array) {
        state.stop();
        save(env, array, state);
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2ReportSubscription_active(
    env: *mut JNIEnv,
    _class: jclass,
    array: jlongArray,
) -> jboolean {
    read(env, array).is_some_and(|s| s.active()) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2ReportSubscription_due(
    env: *mut JNIEnv,
    _class: jclass,
    array: jlongArray,
    now: jlong,
) -> jboolean {
    read(env, array).is_some_and(|s| s.due(now)) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2ReportSubscription_timeout(
    env: *mut JNIEnv,
    _class: jclass,
    array: jlongArray,
    remaining: jlong,
    now: jlong,
) -> jlong {
    read(env, array)
        .map(|s| s.timeout(remaining, now))
        .unwrap_or(0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2ReportSubscription_mark(
    env: *mut JNIEnv,
    _class: jclass,
    array: jlongArray,
    now: jlong,
) {
    if let Some(mut state) = read(env, array) {
        state.mark(now);
        save(env, array, state);
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeIap2ReportSubscription_firstSent(
    env: *mut JNIEnv,
    _class: jclass,
    array: jlongArray,
) -> jboolean {
    let Some(mut state) = read(env, array) else {
        return 0;
    };
    let first = state.first_sent();
    save(env, array, state);
    first as jboolean
}
