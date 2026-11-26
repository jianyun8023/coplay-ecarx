use carplay_core::vehicle::location::{frame, prepare, FormattedLocation, LocationFix};
use jni_sys::{jclass, jdouble, jdoubleArray, jint, jobjectArray, jstring, JNIEnv};
use std::ptr::null_mut;

unsafe fn invalid(env: *mut JNIEnv) {
    let f = unsafe { &**env };
    if unsafe { (f.ExceptionCheck.unwrap())(env) } != 0 {
        return;
    }
    let class =
        unsafe { (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr()) };
    if !class.is_null() {
        unsafe {
            (f.ThrowNew.unwrap())(env, class, c"Invalid formatted NMEA fields".as_ptr());
            (f.DeleteLocalRef.unwrap())(env, class);
        }
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNmeaLocation_prepare(
    env: *mut JNIEnv,
    _class: jclass,
    lat: jdouble,
    lon: jdouble,
    altitude: jdouble,
    bearing: jdouble,
    speed: jdouble,
    accuracy: jdouble,
    presence: jint,
) -> jdoubleArray {
    let plan = prepare(LocationFix {
        latitude: lat,
        longitude: lon,
        altitude: (presence & 1 != 0).then_some(altitude),
        bearing: (presence & 2 != 0).then_some(bearing),
        speed: (presence & 4 != 0).then_some(speed),
        accuracy: (presence & 8 != 0).then_some(accuracy),
    });
    let flags = plan.north as u8 | (plan.east as u8) << 1 | (plan.course.is_some() as u8) << 2;
    let values = [
        plan.latitude.degrees,
        plan.latitude.minutes,
        plan.longitude.degrees,
        plan.longitude.minutes,
        plan.hdop,
        plan.altitude,
        plan.knots,
        plan.course.unwrap_or(0.0),
        f64::from(flags),
    ];
    let f = unsafe { &**env };
    let array = unsafe { (f.NewDoubleArray.unwrap())(env, values.len() as jint) };
    if array.is_null() {
        return null_mut();
    }
    let failed = unsafe {
        (f.SetDoubleArrayRegion.unwrap())(env, array, 0, values.len() as jint, values.as_ptr());
        (f.ExceptionCheck.unwrap())(env) != 0
    };
    if failed {
        null_mut()
    } else {
        array
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNmeaLocation_frame(
    env: *mut JNIEnv,
    _class: jclass,
    array: jobjectArray,
    flags: jint,
) -> jstring {
    let f = unsafe { &**env };
    if array.is_null()
        || unsafe { (f.GetArrayLength.unwrap())(env, array) } != 10
        || !(0..8).contains(&flags)
    {
        unsafe { invalid(env) };
        return null_mut();
    }
    let mut parts = Vec::with_capacity(10);
    for index in 0..10 {
        let value = unsafe { (f.GetObjectArrayElement.unwrap())(env, array, index) } as jstring;
        if unsafe { (f.ExceptionCheck.unwrap())(env) } != 0 {
            return null_mut();
        }
        if value.is_null() {
            unsafe { invalid(env) };
            return null_mut();
        }
        let length = unsafe { (f.GetStringLength.unwrap())(env, value) };
        let mut chars = vec![0u16; length as usize];
        let failed = unsafe {
            (f.GetStringRegion.unwrap())(env, value, 0, length, chars.as_mut_ptr());
            (f.DeleteLocalRef.unwrap())(env, value);
            (f.ExceptionCheck.unwrap())(env) != 0
        };
        if failed {
            return null_mut();
        }
        parts.push(String::from_utf16_lossy(&chars));
    }
    let sentence = frame(FormattedLocation {
        time: &parts[0],
        date: &parts[1],
        latitude_degrees: &parts[2],
        latitude_minutes: &parts[3],
        longitude_degrees: &parts[4],
        longitude_minutes: &parts[5],
        hdop: &parts[6],
        altitude: &parts[7],
        knots: &parts[8],
        course: &parts[9],
        north: flags & 1 != 0,
        east: flags & 2 != 0,
    });
    let chars: Vec<u16> = sentence.encode_utf16().collect();
    unsafe { (f.NewString.unwrap())(env, chars.as_ptr(), chars.len() as jint) }
}
