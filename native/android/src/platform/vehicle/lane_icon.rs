// ---- JNI boundary: `run.jianyun.coplay.hud.NativeLaneIcon` ----

use carplay_core::vehicle::lane_icon::for_lane;
use jni_sys::{jboolean, jclass, jint, jintArray, JNIEnv};

/// `highlight_angle` is ignored when `has_highlight` is false. Returns -1 for no icon.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeLaneIcon_forLane(
    env: *mut JNIEnv,
    _class: jclass,
    status: jint,
    angles: jintArray,
    highlight_angle: jint,
    has_highlight: jboolean,
) -> jint {
    let mut values = Vec::new();
    if !angles.is_null() {
        let f = &**env;
        let count = (f.GetArrayLength.unwrap())(env, angles) as usize;
        values = vec![0i32; count];
        (f.GetIntArrayRegion.unwrap())(env, angles, 0, count as jint, values.as_mut_ptr());
        if crate::platform::jvm::Env(env).clear_exception() {
            return -1;
        }
    }
    let highlight = (has_highlight != 0).then_some(highlight_angle);
    for_lane(status, &values, highlight).unwrap_or(-1)
}
