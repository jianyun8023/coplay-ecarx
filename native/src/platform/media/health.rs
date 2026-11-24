use crate::media::health::{step, SIZE};
use crate::platform::jvm::Env;
use jni_sys::{jclass, jint, jlong, jlongArray, jstring, JNIEnv};

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_healthCreate(
    env: *mut JNIEnv,
    _: jclass,
) -> jlongArray {
    ((**env).NewLongArray.unwrap())(env, SIZE as i32)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_healthStep(
    env: *mut JNIEnv,
    _: jclass,
    token: jlongArray,
    previous: jlongArray,
    event: jint,
    now: jlong,
    values: jlongArray,
) -> jstring {
    let f = &**env;
    let count = match event {
        1 => 10,
        2 => 6,
        0 | 3 | 4 | 5 => 0,
        _ => -1,
    };
    let has_previous = event == 1 || event == 5;
    if token.is_null()
        || (f.GetArrayLength.unwrap())(env, token) != SIZE as i32
        || count < 0
        || (count > 0 && (values.is_null() || (f.GetArrayLength.unwrap())(env, values) != count))
        || (has_previous && (previous.is_null() || (f.GetArrayLength.unwrap())(env, previous) != 3))
    {
        let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
        (f.ThrowNew.unwrap())(env, class, c"Invalid media health sample".as_ptr());
        (f.DeleteLocalRef.unwrap())(env, class);
        return std::ptr::null_mut();
    }
    let mut state = [0i64; SIZE];
    let mut before = [0i64; 3];
    let mut sample = vec![0i64; count as usize];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, SIZE as i32, state.as_mut_ptr());
    if has_previous {
        (f.GetLongArrayRegion.unwrap())(env, previous, 0, 3, before.as_mut_ptr());
    }
    if count > 0 {
        (f.GetLongArrayRegion.unwrap())(env, values, 0, count, sample.as_mut_ptr());
    }
    let line = step(&mut state, &mut before, event, now, &sample);
    (f.SetLongArrayRegion.unwrap())(env, token, 0, SIZE as i32, state.as_ptr());
    if has_previous {
        (f.SetLongArrayRegion.unwrap())(env, previous, 0, 3, before.as_ptr());
    }
    line.map_or(std::ptr::null_mut(), |line| Env(env).string(&line))
}
