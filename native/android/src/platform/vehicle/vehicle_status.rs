use crate::platform::jvm::Env;
use carplay_core::vehicle::vehicle_status::VehicleStatus;
use jni_sys::{jboolean, jbyteArray, jclass, jdouble, jint, jlong, JNIEnv};

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_vehicleStatusPayload(
    env: *mut JNIEnv,
    _class: jclass,
    range_km: jint,
    range_warning: jboolean,
    battery_percent: jdouble,
    current_charge_wh: jlong,
    max_charge_wh: jlong,
    energy_mask: jint,
    max_range_km: jint,
    charging: jboolean,
) -> jbyteArray {
    if !(0..=3).contains(&energy_mask) {
        return std::ptr::null_mut();
    }
    let status = VehicleStatus {
        range_km,
        range_warning: range_warning != 0,
        battery_percent,
        current_charge_wh: (energy_mask & 1 != 0).then_some(current_charge_wh),
        max_charge_wh: (energy_mask & 2 != 0).then_some(max_charge_wh),
        max_range_km,
        charging: charging != 0,
    };
    status
        .payload()
        .map_or(std::ptr::null_mut(), |bytes| Env(env).byte_array(&bytes))
}
