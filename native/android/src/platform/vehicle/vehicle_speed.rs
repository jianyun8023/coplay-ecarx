use crate::platform::jvm::Env;
use carplay_core::vehicle::vehicle_speed::{
    pascd_encode, speed_gear, speed_sample, FormattedSpeedSample, Gear, SpeedSample, SpeedSnapshot,
};
use jni_sys::{
    jclass, jdouble, jdoubleArray, jint, jlong, jlongArray, jobjectArray, jstring, JNIEnv,
};

fn gear(value: i64) -> Option<Gear> {
    match value {
        0 => Some(Gear::Park),
        1 => Some(Gear::Reverse),
        2 => Some(Gear::Neutral),
        3 => Some(Gear::Drive),
        _ => None,
    }
}

fn gear_code(gear: Gear) -> i64 {
    match gear {
        Gear::Park => 0,
        Gear::Reverse => 1,
        Gear::Neutral => 2,
        Gear::Drive => 3,
    }
}

// Outer None is an invalid JNI read; inner None is a valid unknown-gear snapshot.
unsafe fn speed_read(env: *mut JNIEnv, state: jlongArray) -> Option<Option<SpeedSnapshot>> {
    let f = &**env;
    if state.is_null() {
        return None;
    }
    let count = (f.GetArrayLength.unwrap())(env, state);
    let mut words = vec![0; count as usize];
    (f.GetLongArrayRegion.unwrap())(env, state, 0, count, words.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    let Some(&value) = words.first() else {
        return Some(None);
    };
    if words.len() % 2 == 0 {
        return None;
    }
    Some(Some(SpeedSnapshot {
        gear: gear(value)?,
        samples: words[1..]
            .chunks_exact(2)
            .map(|pair| SpeedSample {
                elapsed_millis: pair[0],
                meters_per_second: f64::from_bits(pair[1] as u64),
            })
            .collect(),
    }))
}

unsafe fn speed_array(env: *mut JNIEnv, snapshot: Option<SpeedSnapshot>) -> jlongArray {
    let words: Vec<i64> = snapshot
        .map(|snapshot| {
            std::iter::once(gear_code(snapshot.gear))
                .chain(snapshot.samples.iter().flat_map(|sample| {
                    [
                        sample.elapsed_millis,
                        sample.meters_per_second.to_bits() as i64,
                    ]
                }))
                .collect()
        })
        .unwrap_or_default();
    let f = &**env;
    let result = (f.NewLongArray.unwrap())(env, words.len() as jint);
    if !result.is_null() {
        (f.SetLongArrayRegion.unwrap())(env, result, 0, words.len() as jint, words.as_ptr());
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeVehicleSpeed_speedGear(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    gear: jint,
) -> jlongArray {
    let Some(words) = speed_read(env, state) else {
        return std::ptr::null_mut();
    };
    speed_array(env, speed_gear(words, self::gear(gear as i64)))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeVehicleSpeed_speedSample(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    elapsed: jlong,
    speed: jdouble,
) -> jlongArray {
    let Some(words) = speed_read(env, state) else {
        return std::ptr::null_mut();
    };
    speed_array(
        env,
        speed_sample(
            words,
            SpeedSample {
                elapsed_millis: elapsed,
                meters_per_second: speed,
            },
        ),
    )
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeVehicleSpeed_speedSnapshot(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
) -> jdoubleArray {
    let Some(words) = speed_read(env, state) else {
        return std::ptr::null_mut();
    };
    let values: Vec<f64> =
        words
            .filter(|snapshot| !snapshot.samples.is_empty())
            .map(|snapshot| {
                std::iter::once(gear_code(snapshot.gear) as f64)
                    .chain(snapshot.samples.iter().flat_map(|sample| {
                        [sample.elapsed_millis as f64, sample.meters_per_second]
                    }))
                    .collect()
            })
            .unwrap_or_default();
    let f = &**env;
    let result = (f.NewDoubleArray.unwrap())(env, values.len() as jint);
    if !result.is_null() {
        (f.SetDoubleArrayRegion.unwrap())(env, result, 0, values.len() as jint, values.as_ptr());
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeVehicleSpeed_pascdEncode(
    env: *mut JNIEnv,
    _class: jclass,
    gear: jint,
    formatted_parts: jobjectArray,
) -> jstring {
    if formatted_parts.is_null() {
        return std::ptr::null_mut();
    }
    let f = &**env;
    let count = (f.GetArrayLength.unwrap())(env, formatted_parts);
    if count < 3 || count % 2 == 0 {
        return std::ptr::null_mut();
    }
    let Some(gear) = self::gear(gear as i64) else {
        return std::ptr::null_mut();
    };
    let mut parts = Vec::with_capacity(count as usize);
    for index in 0..count {
        let value = (f.GetObjectArrayElement.unwrap())(env, formatted_parts, index) as jstring;
        if value.is_null() {
            return std::ptr::null_mut();
        }
        let chars = (f.GetStringChars.unwrap())(env, value, std::ptr::null_mut());
        if chars.is_null() {
            (f.DeleteLocalRef.unwrap())(env, value);
            return std::ptr::null_mut();
        }
        let length = (f.GetStringLength.unwrap())(env, value) as usize;
        parts.push(String::from_utf16_lossy(std::slice::from_raw_parts(
            chars, length,
        )));
        (f.ReleaseStringChars.unwrap())(env, value, chars);
        (f.DeleteLocalRef.unwrap())(env, value);
    }
    let samples: Vec<_> = parts[1..]
        .chunks_exact(2)
        .map(|pair| FormattedSpeedSample {
            offset_seconds: &pair[0],
            meters_per_second: &pair[1],
        })
        .collect();
    match pascd_encode(gear, &parts[0], &samples) {
        Some(sentence) => Env(env).string(&sentence),
        None => std::ptr::null_mut(),
    }
}
