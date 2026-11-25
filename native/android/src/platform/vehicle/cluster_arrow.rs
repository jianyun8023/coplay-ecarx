// ---- JNI boundary: `run.jianyun.coplay.hud.NativeClusterArrow` ----

use carplay_core::vehicle::cluster_arrow::{amap_to_ecarx, apple_to_amap, arrow_id, ecarx_to_amap};
use jni_sys::{jclass, jint, JNIEnv};

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeClusterArrow_amapToEcarx(
    _env: *mut JNIEnv,
    _class: jclass,
    icon_id: jint,
    around_num: jint,
) -> jint {
    amap_to_ecarx(icon_id, around_num)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeClusterArrow_ecarxToAmap(
    _env: *mut JNIEnv,
    _class: jclass,
    arrow_id: jint,
) -> jint {
    ecarx_to_amap(arrow_id)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeClusterArrow_appleToAmap(
    _env: *mut JNIEnv,
    _class: jclass,
    maneuver_type: jint,
    driving_side: jint,
) -> jint {
    apple_to_amap(maneuver_type, driving_side)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeClusterArrow_arrowId(
    _env: *mut JNIEnv,
    _class: jclass,
    maneuver_type: jint,
    driving_side: jint,
) -> jint {
    arrow_id(maneuver_type, driving_side)
}
