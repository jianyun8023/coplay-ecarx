//! Hotspot address JNI arrays and entry points over the core's address policy.

use carplay_core::session::network_address::{
    self, AddressDeadline, AddressFacts, FlipGate, Readiness, Selection,
};
use jni_sys::{jboolean, jclass, jint, jintArray, jlong, jlongArray, JNIEnv};
use std::ptr::null_mut;
unsafe fn facts(env: *mut JNIEnv, array: jintArray) -> Option<Vec<AddressFacts>> {
    let f = &**env;
    let length = (f.GetArrayLength.unwrap())(env, array);
    let mut values = vec![0; length as usize];
    (f.GetIntArrayRegion.unwrap())(env, array, 0, length, values.as_mut_ptr());
    ((f.ExceptionCheck.unwrap())(env) == 0).then(|| {
        values
            .into_iter()
            .map(|bits| AddressFacts {
                ipv4_usable: bits & 1 != 0,
                ipv6_link_local: bits & 2 != 0,
                ipv6_scoped: bits & 4 != 0,
                ipv6: bits & 8 != 0,
                ipv4: bits & 16 != 0,
            })
            .collect()
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_network_NativeHotspotAddress_select(
    env: *mut JNIEnv,
    _: jclass,
    input: jintArray,
    operation: jint,
    strict: jboolean,
) -> jint {
    facts(env, input).map_or(-1, |facts| {
        network_address::select_address(
            &facts,
            match operation {
                1 => Selection::PreferIpv6,
                2 => Selection::OnlyIpv6,
                3 => Selection::OnlyIpv4,
                4 => Selection::Bonjour,
                _ => Selection::Default,
            },
            strict != 0,
        )
        .map(|index| index as i32)
        .unwrap_or(-1)
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_network_NativeHotspotAddress_readiness(
    env: *mut JNIEnv,
    _: jclass,
    prefer_ipv6: jboolean,
    input: jintArray,
) -> jint {
    facts(env, input).map_or(0, |facts| {
        match network_address::address_readiness(prefer_ipv6 != 0, &facts) {
            Readiness::NotRequested => 0,
            Readiness::Ready => 1,
            Readiness::WaitForScopedIpv6 => 2,
        }
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_network_NativeHotspotAddress_filter(
    env: *mut JNIEnv,
    _: jclass,
    input: jintArray,
) -> jintArray {
    let Some(facts) = facts(env, input) else {
        return null_mut();
    };
    let indices: Vec<i32> = facts
        .iter()
        .enumerate()
        .filter(|(_, value)| network_address::address_permitted(**value, false))
        .map(|(index, _)| index as i32)
        .collect();
    let f = &**env;
    let result = (f.NewIntArray.unwrap())(env, indices.len() as jint);
    if !result.is_null() {
        (f.SetIntArrayRegion.unwrap())(env, result, 0, indices.len() as jint, indices.as_ptr());
    }
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_network_NativeHotspotAddress_flipGate(
    _: *mut JNIEnv,
    _: jclass,
    phone: jboolean,
    reachable: jboolean,
) -> jint {
    match network_address::family_flip(phone != 0, reachable != 0) {
        FlipGate::Allowed => 0,
        FlipGate::PhoneNotOnHotspot => 1,
        FlipGate::FamilyNotReachable => 2,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_network_NativeHotspotAddress_deadline(
    env: *mut JNIEnv,
    _: jclass,
    start: jlong,
    timeout: jlong,
) -> jlongArray {
    let f = &**env;
    let result = (f.NewLongArray.unwrap())(env, 2);
    if !result.is_null() {
        (f.SetLongArrayRegion.unwrap())(
            env,
            result,
            0,
            2,
            [start, start.wrapping_add(timeout)].as_ptr(),
        );
    }
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_network_NativeHotspotAddress_time(
    env: *mut JNIEnv,
    _: jclass,
    token: jlongArray,
    elapsed: jboolean,
    now: jlong,
) -> jlong {
    let f = &**env;
    if token.is_null() || (f.GetArrayLength.unwrap())(env, token) != 2 {
        let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
        if !class.is_null() {
            (f.ThrowNew.unwrap())(env, class, c"Invalid hotspot address deadline".as_ptr());
        }
        return 0;
    }
    let mut words = [0; 2];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, 2, words.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    let deadline = AddressDeadline {
        started: words[0],
        deadline: words[1],
    };
    if elapsed != 0 {
        deadline.elapsed(now)
    } else {
        deadline.poll(now)
    }
}
