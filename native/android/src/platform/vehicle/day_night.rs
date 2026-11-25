// ---- JNI boundary: `run.jianyun.coplay.hud.NativeDayNight` (-1 unknown, 0 day, 1 night) ----

use carplay_core::vehicle::day_night::{
    from_adaptapi_day_night, from_amap_state, from_twilight_property,
};
use jni_sys::{jclass, jint, JNIEnv};

fn code(value: Option<bool>) -> jint {
    match value {
        None => -1,
        Some(false) => 0,
        Some(true) => 1,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeDayNight_fromAdaptapi(
    _env: *mut JNIEnv,
    _class: jclass,
    value: jint,
) -> jint {
    code(from_adaptapi_day_night(value))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeDayNight_fromAmap(
    _env: *mut JNIEnv,
    _class: jclass,
    state: jint,
) -> jint {
    code(from_amap_state(state))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeDayNight_fromTwilight(
    _env: *mut JNIEnv,
    _class: jclass,
    value: jint,
) -> jint {
    code(from_twilight_property(value))
}
