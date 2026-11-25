use carplay_core::media::audio::clock_trim::{learned_trim, ClockTrim, MAX_TRIM};
use jni_sys::{jboolean, jclass, jdouble, jint, jlong, JNIEnv};

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_clockCreate(
    _env: *mut JNIEnv,
    _class: jclass,
    sample_rate: jint,
    target: jlong,
    integral: jdouble,
    measures_target: jboolean,
) -> jlong {
    if sample_rate <= 0 || !integral.is_finite() {
        return 0;
    }
    Box::into_raw(Box::new(ClockTrim::new(
        sample_rate,
        target,
        integral.clamp(-MAX_TRIM, MAX_TRIM),
        measures_target != 0,
    ))) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_clockSample(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    queued: jlong,
    now_ns: jlong,
    compressed: jlong,
    head_moving: jboolean,
    arrived_frame_ns: jdouble,
) {
    if handle != 0 {
        (&mut *(handle as *mut ClockTrim)).sample(
            queued,
            now_ns,
            compressed,
            head_moving != 0,
            arrived_frame_ns,
        );
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_clockRateDue(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    now_ns: jlong,
) -> jint {
    if handle == 0 {
        return 0;
    }
    (&mut *(handle as *mut ClockTrim))
        .rate_due(now_ns)
        .unwrap_or(0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_clockQuery(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    what: jint,
) -> jlong {
    if handle == 0 {
        return 0;
    }
    let trim = &mut *(handle as *mut ClockTrim);
    match what {
        0 => trim.rate() as i64,
        1 => trim.last_sample_ns(),
        2 => {
            trim.measure_again();
            0
        }
        _ => 0,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_clockLearned(
    _env: *mut JNIEnv,
    _class: jclass,
    set: jboolean,
    value: jdouble,
) -> jdouble {
    learned_trim(set != 0, value)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_clockDestroy(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut ClockTrim));
    }
}
