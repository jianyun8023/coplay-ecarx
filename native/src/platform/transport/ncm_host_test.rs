//! Host JVM bindings for the protocol regression tests.
use crate::transport::ncm::{
    ethernet_frame, fix_neighbor_advertisement, ipv6_payload, ipv6_payload_with_empty,
    multicast_mac, ntb16_build, ntb16_parse_origin, Traffic,
};
use jni_sys::{
    jboolean, jbyteArray, jclass, jint, jintArray, jlong, jlongArray, jobjectArray, jstring, JNIEnv,
};
use std::ptr::null_mut;

unsafe fn invalid(env: *mut JNIEnv, message: &std::ffi::CStr) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        (f.ThrowNew.unwrap())(env, class, message.as_ptr());
    }
}
unsafe fn bad(env: *mut JNIEnv) {
    invalid(env, c"Invalid NCM core value");
}
unsafe fn bytes(env: *mut JNIEnv, value: jbyteArray) -> Option<Vec<u8>> {
    let f = &**env;
    if value.is_null() {
        bad(env);
        return None;
    }
    let length = (f.GetArrayLength.unwrap())(env, value);
    let mut data = vec![0u8; length as usize];
    (f.GetByteArrayRegion.unwrap())(env, value, 0, length, data.as_mut_ptr().cast());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(data)
    }
}
unsafe fn words(env: *mut JNIEnv, value: jlongArray) -> Option<Vec<i64>> {
    let f = &**env;
    if value.is_null() {
        bad(env);
        return None;
    }
    let length = (f.GetArrayLength.unwrap())(env, value);
    let mut data = vec![0; length as usize];
    (f.GetLongArrayRegion.unwrap())(env, value, 0, length, data.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(data)
    }
}
unsafe fn byte_array(env: *mut JNIEnv, data: &[u8]) -> jbyteArray {
    let f = &**env;
    let value = (f.NewByteArray.unwrap())(env, data.len() as jint);
    if !value.is_null() {
        (f.SetByteArrayRegion.unwrap())(env, value, 0, data.len() as jint, data.as_ptr().cast());
    }
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        null_mut()
    } else {
        value
    }
}
unsafe fn long_array(env: *mut JNIEnv, data: &[i64]) -> jlongArray {
    let f = &**env;
    let value = (f.NewLongArray.unwrap())(env, data.len() as jint);
    if !value.is_null() {
        (f.SetLongArrayRegion.unwrap())(env, value, 0, data.len() as jint, data.as_ptr());
    }
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        null_mut()
    } else {
        value
    }
}
unsafe fn int_array(env: *mut JNIEnv, data: &[i32]) -> jintArray {
    let f = &**env;
    let value = (f.NewIntArray.unwrap())(env, data.len() as jint);
    if !value.is_null() {
        (f.SetIntArrayRegion.unwrap())(env, value, 0, data.len() as jint, data.as_ptr());
    }
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        null_mut()
    } else {
        value
    }
}
unsafe fn save(env: *mut JNIEnv, token: jlongArray, data: &[i64]) {
    ((**env).SetLongArrayRegion.unwrap())(env, token, 0, data.len() as jint, data.as_ptr());
}
unsafe fn string(env: *mut JNIEnv, text: &str) -> jstring {
    let utf16: Vec<u16> = text.encode_utf16().collect();
    ((**env).NewString.unwrap())(env, utf16.as_ptr(), utf16.len() as jint)
}
unsafe fn arrays(env: *mut JNIEnv, rows: &[&[u8]]) -> jobjectArray {
    let f = &**env;
    let class = (f.FindClass.unwrap())(env, c"[B".as_ptr());
    if class.is_null() {
        return null_mut();
    }
    let array = (f.NewObjectArray.unwrap())(env, rows.len() as jint, class, null_mut());
    if array.is_null() {
        return null_mut();
    }
    for (index, row) in rows.iter().enumerate() {
        let value = byte_array(env, row);
        if value.is_null() {
            return null_mut();
        }
        (f.SetObjectArrayElement.unwrap())(env, array, index as jint, value);
        (f.DeleteLocalRef.unwrap())(env, value);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
    }
    array
}
unsafe fn traffic(env: *mut JNIEnv, token: jlongArray) -> Option<Traffic> {
    let state = Traffic::decode(&words(env, token)?);
    if state.is_none() {
        bad(env);
    }
    state
}
fn view(frame: &[u8]) -> Option<Vec<i32>> {
    let (mac, payload) = ipv6_payload(frame)?;
    let mut result: Vec<i32> = mac.into_iter().map(i32::from).collect();
    result.extend([14, payload.len() as i32]);
    Some(result)
}
unsafe fn build_result(env: *mut JNIEnv, result: Result<Vec<u8>, &'static str>) -> jbyteArray {
    match result {
        Ok(data) => byte_array(env, &data),
        Err(message) => {
            let text = std::ffi::CString::new(message).unwrap();
            invalid(env, &text);
            null_mut()
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_trafficCreate(
    env: *mut JNIEnv,
    _class: jclass,
) -> jlongArray {
    long_array(env, &Traffic::default().encode())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_ntbBuild(
    env: *mut JNIEnv,
    _class: jclass,
    frame: jbyteArray,
    sequence: jint,
) -> jbyteArray {
    let Some(frame) = bytes(env, frame) else {
        return null_mut();
    };
    build_result(env, build(&frame, sequence))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_ntbParse(
    env: *mut JNIEnv,
    _class: jclass,
    block: jbyteArray,
    offset: jint,
    length: jint,
) -> jobjectArray {
    let Some(block) = bytes(env, block) else {
        return null_mut();
    };
    if offset < 0
        || length < 0
        || offset as usize > block.len().saturating_sub(length as usize)
        || length as usize > block.len()
    {
        invalid(env, c"NTB16 range is outside the source buffer");
        return null_mut();
    }
    let frames = ntb16_parse_origin(
        &block[offset as usize..offset as usize + length as usize],
        offset != 0,
    );
    arrays(env, &frames)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_ethernetParse(
    env: *mut JNIEnv,
    _class: jclass,
    frame: jbyteArray,
) -> jobjectArray {
    let Some(frame) = bytes(env, frame) else {
        return null_mut();
    };
    let Some((source, payload)) = ipv6_payload_with_empty(&frame, true) else {
        return null_mut();
    };
    arrays(env, &[&source, &frame[..6], payload])
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_ethernetView(
    env: *mut JNIEnv,
    _class: jclass,
    frame: jbyteArray,
) -> jintArray {
    let Some(frame) = bytes(env, frame) else {
        return null_mut();
    };
    view(&frame)
        .map(|row| int_array(env, &row))
        .unwrap_or(null_mut())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_ethernetBuild(
    env: *mut JNIEnv,
    _class: jclass,
    source: jbyteArray,
    destination: jbyteArray,
    payload: jbyteArray,
) -> jbyteArray {
    let Some(source) = bytes(env, source) else {
        return null_mut();
    };
    let Ok(source) = <[u8; 6]>::try_from(source.as_slice()) else {
        invalid(env, c"sourceMac must be 6 bytes");
        return null_mut();
    };
    let Some(destination) = bytes(env, destination) else {
        return null_mut();
    };
    let Ok(destination) = <[u8; 6]>::try_from(destination.as_slice()) else {
        invalid(env, c"destinationMac must be 6 bytes");
        return null_mut();
    };
    let Some(payload) = bytes(env, payload) else {
        return null_mut();
    };
    if payload.is_empty() {
        invalid(env, c"ipv6 payload must not be empty");
        return null_mut();
    }
    byte_array(env, &ethernet_frame(&source, &destination, &payload))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_ethernetMulticast(
    env: *mut JNIEnv,
    _class: jclass,
    ipv6: jbyteArray,
) -> jbyteArray {
    let Some(ipv6) = bytes(env, ipv6) else {
        return null_mut();
    };
    multicast_mac(&ipv6)
        .map(|mac| byte_array(env, &mac))
        .unwrap_or(null_mut())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_ethernetFixNa(
    env: *mut JNIEnv,
    _class: jclass,
    ipv6: jbyteArray,
    host: jbyteArray,
) -> jbyteArray {
    let Some(host) = bytes(env, host) else {
        return null_mut();
    };
    let Ok(host) = <[u8; 6]>::try_from(host.as_slice()) else {
        invalid(env, c"hostMac must be 6 bytes");
        return null_mut();
    };
    let Some(ipv6) = bytes(env, ipv6) else {
        return null_mut();
    };
    fix_neighbor_advertisement(&ipv6, &host)
        .map(|data| byte_array(env, &data))
        .unwrap_or(null_mut())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_trafficHeader(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    frame: jbyteArray,
) -> jint {
    let Some(mut state) = traffic(env, token) else {
        return -1;
    };
    let Some(frame) = bytes(env, frame) else {
        return -1;
    };
    let port = state.receive_header(&frame).map(i32::from).unwrap_or(-1);
    save(env, token, &state.encode());
    port
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_trafficTime(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    port: jint,
    now: jlong,
) {
    let Some(mut state) = traffic(env, token) else {
        return;
    };
    let Ok(port) = u16::try_from(port) else {
        bad(env);
        return;
    };
    state.record_time(port, now);
    save(env, token, &state.encode());
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_trafficSent(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
) {
    let Some(mut state) = traffic(env, token) else {
        return;
    };
    state.sent();
    save(env, token, &state.encode());
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_trafficSummary(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    port: jint,
) -> jstring {
    let Some(state) = traffic(env, token) else {
        return null_mut();
    };
    string(env, &state.summary(u16::try_from(port).ok()))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeNcm_trafficAttempt(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    port: jint,
    since: jlong,
) -> jboolean {
    let Some(state) = traffic(env, token) else {
        return 0;
    };
    u16::try_from(port).is_ok_and(|port| state.attempt_since(port, since)) as jboolean
}

impl Traffic {
    fn encode(&self) -> Vec<i64> {
        let mut words = vec![0; 36];
        words[..4].copy_from_slice(&[
            self.from_iphone as i64,
            self.ipv6 as i64,
            self.ipv4 as i64,
            self.to_iphone as i64,
        ]);
        for row in words[4..].chunks_exact_mut(4) {
            row[0] = -1;
        }
        for (row, &(port, count)) in words[4..].chunks_exact_mut(4).zip(&self.syns_by_port) {
            row[0] = port as i64;
            row[1] = count as i32 as i64;
            if let Some(&at) = self.last_syn_ns.get(&port) {
                row[2] = 1;
                row[3] = at;
            }
        }
        words
    }
    fn decode(words: &[i64]) -> Option<Self> {
        if words.len() != 36 {
            return None;
        }
        let mut traffic = Self {
            from_iphone: words[0] as u64,
            ipv6: words[1] as u64,
            ipv4: words[2] as u64,
            to_iphone: words[3] as u64,
            ..Self::default()
        };
        let mut ended = false;
        for row in words[4..].chunks_exact(4) {
            if row[0] == -1 {
                ended = true;
                continue;
            }
            if ended || !(0..=1).contains(&row[2]) {
                return None;
            }
            let port = u16::try_from(row[0]).ok()?;
            if traffic.syns_by_port.iter().any(|entry| entry.0 == port) {
                return None;
            }
            traffic
                .syns_by_port
                .push((port, i32::try_from(row[1]).ok()? as u32));
            if row[2] != 0 {
                traffic.last_syn_ns.insert(port, row[3]);
            }
        }
        Some(traffic)
    }
}

fn build(frame: &[u8], sequence: i32) -> Result<Vec<u8>, &'static str> {
    if frame.is_empty() {
        return Err("frame must not be empty");
    }
    if frame.len() > 0xffff - 28 {
        return Err("frame exceeds the NTB16 length field");
    }
    let sequence = u16::try_from(sequence).map_err(|_| "sequence must fit in u16")?;
    Ok(ntb16_build(frame, sequence, 512).unwrap())
}
