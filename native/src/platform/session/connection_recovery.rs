use crate::session::connection_recovery::{
    action, background_transition, control_recovered, control_transition, failure_query,
    failure_transition, menu_exit, menu_failure, retry_query, retry_transition,
    usb_fallback_action, usb_query, usb_stop_matches, usb_stop_transition, usb_takeover,
    usb_transition, STABLE_SESSION_MILLIS,
};
use jni_sys::{jboolean, jclass, jint, jlong, JNIEnv};

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_action(
    _env: *mut JNIEnv,
    _class: jclass,
    facts: jint,
    startup: jint,
) -> jint {
    // Menu deferral retains terminal failures even when the immediate action is a Wi-Fi reset.
    action(facts, startup) | if facts & (1 | 4 | 8) != 0 { 8 } else { 0 }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_retryTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
) -> jlong {
    retry_transition(token, event)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_retryQuery(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    field: jint,
) -> jlong {
    retry_query(token, field)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_stable(
    _env: *mut JNIEnv,
    _class: jclass,
    first: jlong,
    now: jlong,
) -> jboolean {
    (now.wrapping_sub(first) >= STABLE_SESSION_MILLIS) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_controlTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
) -> jlong {
    control_transition(token, event)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_controlRecovered(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    snapshot: jlong,
) -> jboolean {
    control_recovered(token, snapshot) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_menuFailure(
    _env: *mut JNIEnv,
    _class: jclass,
    existing_manual: jboolean,
    incoming_manual: jboolean,
) -> jint {
    menu_failure(existing_manual != 0, incoming_manual != 0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_menuExit(
    _env: *mut JNIEnv,
    _class: jclass,
    facts: jint,
) -> jint {
    menu_exit(facts)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_backgroundTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
) -> jlong {
    background_transition(token, event)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_backgroundConsumed(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
) -> jboolean {
    (token == 2) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_failureTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
    generation: jint,
) -> jlong {
    failure_transition(token, event, generation)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_failureQuery(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    field: jint,
) -> jboolean {
    failure_query(token, field) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_usbStopTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
    generation: jint,
) -> jlong {
    usb_stop_transition(token, event, generation)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_usbStopMatches(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    generation: jint,
) -> jboolean {
    usb_stop_matches(token, generation) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_usbTakeover(
    _env: *mut JNIEnv,
    _class: jclass,
    facts: jint,
) -> jboolean {
    usb_takeover(facts) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_usbTransition(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
) -> jlong {
    usb_transition(token, event)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_usbQuery(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    field: jint,
    takeover: jboolean,
) -> jlong {
    usb_query(token, field, takeover != 0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_orchestration_NativeConnectionRecovery_usbFallbackAction(
    _env: *mut JNIEnv,
    _class: jclass,
    menu: jboolean,
    saved_wireless: jboolean,
    has_controller: jboolean,
) -> jint {
    usb_fallback_action(menu != 0, saved_wireless != 0, has_controller != 0)
}
