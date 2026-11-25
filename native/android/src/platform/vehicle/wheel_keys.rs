use carplay_core::vehicle::wheel_keys::{
    press_decision, siri_step, PressDecision, PressDisposition, SiriEvent, SiriOutcome,
    SiriSnapshot, MIN_DOUBLE_PRESS_GAP_MILLIS, REPEAT_GAP_MILLIS,
};
use jni_sys::{jboolean, jclass, jint, jlong, jlongArray, JNIEnv};
use std::ptr::null_mut;

unsafe fn invalid(env: *mut JNIEnv) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        (f.ThrowNew.unwrap())(env, class, c"Invalid wheel input value".as_ptr());
    }
}

unsafe fn read(env: *mut JNIEnv, token: jlongArray) -> Option<SiriSnapshot> {
    let f = &**env;
    if token.is_null() || (f.GetArrayLength.unwrap())(env, token) != 3 {
        invalid(env);
        return None;
    }
    let mut words = [0; 3];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, 3, words.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        let outcome = match words[2] {
            0 => SiriOutcome::Ignored,
            1 => SiriOutcome::Consumed,
            2 => SiriOutcome::DoublePress,
            _ => {
                invalid(env);
                return None;
            }
        };
        Some(SiriSnapshot {
            last_press_millis: (words[0] != 0).then_some(words[1]),
            outcome,
        })
    }
}

fn result_code(outcome: SiriOutcome) -> jint {
    match outcome {
        SiriOutcome::Ignored => 0,
        SiriOutcome::Consumed => 1,
        SiriOutcome::DoublePress => 2,
    }
}

unsafe fn array(env: *mut JNIEnv, snapshot: SiriSnapshot) -> jlongArray {
    let words = [
        snapshot.last_press_millis.is_some() as i64,
        snapshot.last_press_millis.unwrap_or(0),
        result_code(snapshot.outcome) as i64,
    ];
    let f = &**env;
    let result = (f.NewLongArray.unwrap())(env, 3);
    if result.is_null() {
        return null_mut();
    }
    (f.SetLongArrayRegion.unwrap())(env, result, 0, 3, words.as_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        null_mut()
    } else {
        result
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_vehicle_NativeWheelInput_pressConsumed(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    present: jboolean,
) -> jboolean {
    (present != 0 && token == 1) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_vehicle_NativeWheelInput_pressDecision(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    present: jboolean,
    down: jboolean,
    first: jboolean,
) -> jint {
    let recorded = (present != 0).then_some(if token == 1 {
        PressDisposition::Consume
    } else {
        PressDisposition::Pass
    });
    match press_decision(recorded, down != 0, first != 0) {
        PressDecision::Pass => 0,
        PressDecision::Consume => 1,
        PressDecision::Decide => 2,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_vehicle_NativeWheelInput_pressCommit(
    _env: *mut JNIEnv,
    _class: jclass,
    consumed: jboolean,
) -> jlong {
    (consumed != 0) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_vehicle_NativeWheelInput_siriCreate(
    env: *mut JNIEnv,
    _class: jclass,
) -> jlongArray {
    array(env, SiriSnapshot::default())
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_vehicle_NativeWheelInput_siriStep(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    event: jint,
    now: jlong,
    maximum_gap: jlong,
) -> jlongArray {
    let Some(token) = read(env, token) else {
        return null_mut();
    };
    let event = match event {
        0 => SiriEvent::SinglePress,
        1 => SiriEvent::DoublePress {
            maximum_gap_millis: maximum_gap,
        },
        2 => SiriEvent::Reset,
        _ => {
            invalid(env);
            return null_mut();
        }
    };
    match siri_step(token, event, now) {
        Ok(next) => array(env, next),
        Err(_) => {
            invalid(env);
            null_mut()
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_vehicle_NativeWheelInput_siriResult(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
) -> jint {
    read(env, token).map_or(0, |snapshot| result_code(snapshot.outcome))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_vehicle_NativeWheelInput_siriConstant(
    _env: *mut JNIEnv,
    _class: jclass,
    field: jint,
) -> jlong {
    match field {
        0 => REPEAT_GAP_MILLIS,
        1 => MIN_DOUBLE_PRESS_GAP_MILLIS,
        _ => 0,
    }
}
