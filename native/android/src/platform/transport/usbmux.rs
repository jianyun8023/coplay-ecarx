use carplay_core::transport::usbmux::{
    control,
    framer::{Framer, Read},
    parse_tcp, segment,
    tcp::{CloseAction, RetiredTcp, Tcp, TcpEvent, TcpFailure, TcpStatus},
    HandshakeAction, Host, TcpControl,
};
use jni_sys::{
    jarray, jboolean, jbyteArray, jclass, jint, jintArray, jlong, jobject, jobjectArray, JNIEnv,
};
use std::{
    ffi::{CStr, CString},
    ptr::null_mut,
};

const FROZEN_HEADER: usize = 24;

fn u16_at(bytes: &[u8], at: usize) -> u16 {
    u16::from_be_bytes(bytes[at..at + 2].try_into().unwrap())
}
fn u32_at(bytes: &[u8], at: usize) -> u32 {
    u32::from_be_bytes(bytes[at..at + 4].try_into().unwrap())
}
fn decode_control(command: jint) -> TcpControl {
    match command {
        1 => TcpControl::Connect,
        2 => TcpControl::Finish,
        3 => TcpControl::Reset,
        _ => TcpControl::Acknowledge,
    }
}
fn encode_event(event: TcpEvent) -> jint {
    match event {
        TcpEvent::None => 0,
        TcpEvent::AcknowledgeConnect => 1,
        TcpEvent::AcknowledgeData => 2 | 16,
        TcpEvent::AcknowledgeFin => 3,
        TcpEvent::Reset => 4 | 16 | 32,
        TcpEvent::Connected => 16,
        TcpEvent::Closed => 16 | 32,
    }
}
fn encode_failure(failure: TcpFailure) -> u8 {
    match failure {
        TcpFailure::None => 0,
        TcpFailure::Reset => 1,
        TcpFailure::HostClosed => 2,
    }
}
fn encode_status(status: TcpStatus) -> jint {
    i32::from(status.connected)
        | (i32::from(status.closed) << 1)
        | (i32::from(status.has_received) << 2)
        | ((encode_failure(status.failure) as i32) << 8)
}
fn encode_retired(tcp: RetiredTcp) -> Vec<u8> {
    let mut bytes =
        Vec::with_capacity(FROZEN_HEADER + tcp.packets().map(|p| p.len() + 4).sum::<usize>());
    bytes.extend_from_slice(&tcp.source.to_be_bytes());
    bytes.extend_from_slice(&tcp.destination.to_be_bytes());
    bytes.extend_from_slice(&tcp.sequence.to_be_bytes());
    bytes.extend_from_slice(&tcp.acknowledgement.to_be_bytes());
    bytes.extend_from_slice(&[u8::from(tcp.connected), encode_failure(tcp.failure), 0, 0]);
    bytes.extend_from_slice(&(FROZEN_HEADER as u32).to_be_bytes());
    bytes.extend_from_slice(&0u32.to_be_bytes());
    for packet in tcp.packets() {
        bytes.extend_from_slice(&(packet.len() as u32).to_be_bytes());
        bytes.extend_from_slice(packet);
    }
    bytes
}

unsafe fn throw(env: *mut JNIEnv, class: &CStr, message: &str) {
    let f = &**env;
    let class = (f.FindClass.unwrap())(env, class.as_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 || class.is_null() {
        return;
    }
    let message = CString::new(message).unwrap();
    (f.ThrowNew.unwrap())(env, class, message.as_ptr());
}
unsafe fn length(env: *mut JNIEnv, array: jarray) -> Option<usize> {
    let f = &**env;
    if array.is_null() {
        throw(env, c"java/lang/NullPointerException", "null USBMUX array");
        return None;
    }
    let count = (f.GetArrayLength.unwrap())(env, array);
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(count as usize)
    }
}
unsafe fn region(env: *mut JNIEnv, array: jbyteArray, offset: usize, out: &mut [u8]) -> bool {
    let f = &**env;
    if array.is_null() {
        throw(env, c"java/lang/NullPointerException", "null USBMUX array");
        return false;
    }
    (f.GetByteArrayRegion.unwrap())(
        env,
        array,
        offset as jint,
        out.len() as jint,
        out.as_mut_ptr() as *mut i8,
    );
    (f.ExceptionCheck.unwrap())(env) == 0
}
unsafe fn read(env: *mut JNIEnv, array: jbyteArray) -> Option<Vec<u8>> {
    let mut value = vec![0; length(env, array)?];
    region(env, array, 0, &mut value).then_some(value)
}
unsafe fn bytes(env: *mut JNIEnv, value: &[u8]) -> jbyteArray {
    let f = &**env;
    let array = (f.NewByteArray.unwrap())(env, value.len() as jint);
    if (f.ExceptionCheck.unwrap())(env) != 0 || array.is_null() {
        return null_mut();
    }
    (f.SetByteArrayRegion.unwrap())(
        env,
        array,
        0,
        value.len() as jint,
        value.as_ptr() as *const i8,
    );
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        null_mut()
    } else {
        array
    }
}
unsafe fn result(
    env: *mut JNIEnv,
    meta: &[i32],
    payload: Option<&[u8]>,
    text: Option<&str>,
) -> jobjectArray {
    let f = &**env;
    let class = (f.FindClass.unwrap())(env, c"java/lang/Object".as_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 || class.is_null() {
        return null_mut();
    }
    let out = (f.NewObjectArray.unwrap())(env, 3, class, null_mut());
    if (f.ExceptionCheck.unwrap())(env) != 0 || out.is_null() {
        return null_mut();
    }
    let ints = (f.NewIntArray.unwrap())(env, meta.len() as jint);
    if (f.ExceptionCheck.unwrap())(env) != 0 || ints.is_null() {
        return null_mut();
    }
    (f.SetIntArrayRegion.unwrap())(env, ints, 0, meta.len() as jint, meta.as_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    let payload = match payload {
        Some(value) => {
            let value = bytes(env, value);
            if value.is_null() {
                return null_mut();
            }
            value
        }
        None => null_mut(),
    };
    let text = match text {
        Some(text) => {
            let text = CString::new(text).unwrap();
            let value = (f.NewStringUTF.unwrap())(env, text.as_ptr());
            if (f.ExceptionCheck.unwrap())(env) != 0 || value.is_null() {
                return null_mut();
            }
            value
        }
        None => null_mut(),
    };
    for (index, value) in [ints as jobject, payload as jobject, text as jobject]
        .iter()
        .enumerate()
    {
        (f.SetObjectArrayElement.unwrap())(env, out, index as jint, *value);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
    }
    out
}
unsafe fn frozen(env: *mut JNIEnv, array: jbyteArray) -> Option<[u8; FROZEN_HEADER]> {
    let mut header = [0; FROZEN_HEADER];
    region(env, array, 0, &mut header).then_some(header)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_framerCreate(
    _env: *mut JNIEnv,
    _class: jclass,
) -> jlong {
    Box::into_raw(Box::new(Framer::new())) as jlong
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_framerAppend(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    array: jbyteArray,
) {
    let Some(target) = (handle as *mut Framer).as_mut() else {
        return;
    };
    if let Some(value) = read(env, array) {
        target.append(&value);
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_framerBuffered(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jint {
    let Some(target) = (handle as *const Framer).as_ref() else {
        return 0;
    };
    target.buffered() as jint
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_framerRead(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jobjectArray {
    let Some(target) = (handle as *mut Framer).as_mut() else {
        return std::ptr::null_mut();
    };
    let next = target.take();
    match next {
        Read::More => null_mut(),
        Read::Report(text) => result(env, &[1, 0, 0, 0, 0], None, Some(&text)),
        Read::Rejected(len, text) => result(env, &[3, len, 0, 0, 0], None, Some(&text)),
        Read::Frame(frame) => result(
            env,
            &[
                2,
                frame.protocol,
                frame.length,
                frame.word,
                frame.sequence as i32,
            ],
            Some(&frame.payload),
            None,
        ),
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_framerDestroy(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut Framer));
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_hostCreate(
    _env: *mut JNIEnv,
    _class: jclass,
) -> jlong {
    Box::into_raw(Box::new(Host::new())) as jlong
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_version(
    env: *mut JNIEnv,
    _class: jclass,
) -> jbyteArray {
    bytes(env, &Host::version())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_handshake(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    protocol: jint,
    len: jint,
    word: jint,
) -> jint {
    let Some(target) = (handle as *mut Host).as_mut() else {
        return 2;
    };
    match target.handshake(protocol, len, word) {
        HandshakeAction::Accept => 0,
        HandshakeAction::DiscardStaleTcp => 1,
        HandshakeAction::Reject => 2,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_muxFrame(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    payload: jbyteArray,
) -> jbyteArray {
    let Some(target) = (handle as *const Host).as_ref() else {
        crate::platform::jvm::Env(env).throw_illegal_state("Native handle is closed");
        return std::ptr::null_mut();
    };
    let frame = if payload.is_null() {
        target.frame(2, &[7])
    } else {
        let Some(payload) = read(env, payload) else {
            return null_mut();
        };
        target.frame(6, &payload)
    };
    bytes(env, &frame)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_muxSent(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    let Some(target) = (handle as *mut Host).as_mut() else {
        return;
    };
    target.sent();
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_muxReceived(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    sequence: jint,
) {
    let Some(target) = (handle as *mut Host).as_mut() else {
        return;
    };
    target.received(sequence as u16);
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_sourcePort(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    active: jintArray,
) -> jint {
    let Some(target) = (handle as *mut Host).as_mut() else {
        return 0;
    };
    let Some(count) = length(env, active) else {
        return 0;
    };
    let mut values = vec![0; count];
    let f = &**env;
    (f.GetIntArrayRegion.unwrap())(env, active, 0, count as jint, values.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    target.port(&values).unwrap_or(0) as jint
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_hostDestroy(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut Host));
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_encodeTcp(
    env: *mut JNIEnv,
    _class: jclass,
    source: jint,
    dest: jint,
    seq: jint,
    ack: jint,
    flags: jint,
    payload: jbyteArray,
) -> jbyteArray {
    let Some(payload) = read(env, payload) else {
        return null_mut();
    };
    bytes(
        env,
        &segment(
            source as u16,
            dest as u16,
            seq as u32,
            ack as u32,
            flags as u8,
            &payload,
        ),
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_parseTcp(
    env: *mut JNIEnv,
    _class: jclass,
    protocol: jint,
    frame: jbyteArray,
) -> jobjectArray {
    if protocol != 6 {
        return null_mut();
    }
    let Some(frame) = read(env, frame) else {
        return null_mut();
    };
    match parse_tcp(&frame) {
        Ok(packet) => result(
            env,
            &[
                packet.destination as i32,
                packet.flags as i32,
                packet.sequence as i32,
                packet.acknowledgement as i32,
                packet.window as i32,
            ],
            Some(packet.payload),
            None,
        ),
        Err(message) => {
            throw(
                env,
                jni_throw_class!(c"run/jianyun/coplay/transport/IphoneUsbException$Protocol"),
                message,
            );
            null_mut()
        }
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_tcpCreate(
    _env: *mut JNIEnv,
    _class: jclass,
    source: jint,
    dest: jint,
) -> jlong {
    Box::into_raw(Box::new(Tcp::new(source as u16, dest as u16))) as jlong
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_tcpStatus(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    retired: jbyteArray,
) -> jint {
    if handle != 0 {
        return encode_status((&*(handle as *const Tcp)).status());
    }
    let Some(header) = frozen(env, retired) else {
        return 0;
    };
    let Some(len) = length(env, retired) else {
        return 0;
    };
    (header[12] as i32)
        | 2
        | (i32::from((u32_at(&header, 16) as usize) < len) << 2)
        | ((header[13] as i32) << 8)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_tcpPrepare(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    array: jbyteArray,
    offset: jint,
) -> jobjectArray {
    let Some(target) = (handle as *const Tcp).as_ref() else {
        crate::platform::jvm::Env(env).throw_illegal_state("Native handle is closed");
        return std::ptr::null_mut();
    };
    let Some(len) = length(env, array) else {
        return null_mut();
    };
    let Some(remaining) = len.checked_sub(offset as usize) else {
        throw(
            env,
            c"java/lang/IllegalArgumentException",
            "Invalid USBMUX send offset",
        );
        return null_mut();
    };
    let count = remaining.min(16384);
    let mut payload = vec![0; count];
    if !region(env, array, offset as usize, &mut payload) {
        return null_mut();
    }
    let packet = target.prepare(&payload);
    let meta = [
        count as i32,
        packet.source as i32,
        packet.destination as i32,
        packet.sequence as i32,
        packet.acknowledgement as i32,
    ];
    result(env, &meta, Some(&packet.segment), None)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_tcpSent(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    count: jint,
) {
    let Some(target) = (handle as *mut Tcp).as_mut() else {
        return;
    };
    target.sent(count as u32);
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_tcpControl(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    retired: jbyteArray,
    command: jint,
) -> jbyteArray {
    let command = decode_control(command);
    let frame = if handle != 0 {
        (&*(handle as *const Tcp)).control(command)
    } else {
        let Some(header) = frozen(env, retired) else {
            return null_mut();
        };
        control(
            u16_at(&header, 0),
            u16_at(&header, 2),
            u32_at(&header, 4),
            u32_at(&header, 8),
            command,
        )
    };
    bytes(env, &frame)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_tcpPacket(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    retired: jbyteArray,
    flags: jint,
    sequence: jint,
    payload: jbyteArray,
) -> jint {
    if handle == 0 {
        if flags & 4 == 0 {
            return 0;
        }
        let value: i8 = 1;
        let f = &**env;
        (f.SetByteArrayRegion.unwrap())(env, retired, 13, 1, &value);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return 0;
        }
        return encode_event(TcpEvent::Reset);
    }
    let Some(payload) = read(env, payload) else {
        return 0;
    };
    encode_event((&mut *(handle as *mut Tcp)).receive(flags as u8, sequence as u32, payload))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_tcpAckSent(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jint {
    if handle == 0 {
        0
    } else {
        encode_event((&mut *(handle as *mut Tcp)).ack_sent())
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_tcpRecv(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    retired: jbyteArray,
    max: jint,
) -> jbyteArray {
    if handle != 0 {
        let value = (&mut *(handle as *mut Tcp)).recv(max as usize);
        return value.map_or(null_mut(), |value| bytes(env, &value));
    }
    let Some(header) = frozen(env, retired) else {
        return null_mut();
    };
    let Some(total) = length(env, retired) else {
        return null_mut();
    };
    let cursor = u32_at(&header, 16) as usize;
    let consumed = u32_at(&header, 20) as usize;
    if cursor >= total {
        return bytes(env, &[]);
    }
    let mut word = [0; 4];
    if !region(env, retired, cursor, &mut word) {
        return null_mut();
    }
    let packet = u32::from_be_bytes(word) as usize;
    if cursor + 4 > total || packet > total - cursor - 4 || consumed > packet {
        throw(
            env,
            c"java/lang/IllegalArgumentException",
            "Invalid terminal USBMUX queue",
        );
        return null_mut();
    }
    let count = (packet - consumed).min(max as usize);
    let mut payload = vec![0; count];
    if !region(env, retired, cursor + 4 + consumed, &mut payload) {
        return null_mut();
    }
    let (cursor, consumed) = if consumed + count == packet {
        (cursor + 4 + packet, 0)
    } else {
        (cursor, consumed + count)
    };
    let mut next = [0; 8];
    next[..4].copy_from_slice(&(cursor as u32).to_be_bytes());
    next[4..].copy_from_slice(&(consumed as u32).to_be_bytes());
    let f = &**env;
    (f.SetByteArrayRegion.unwrap())(env, retired, 16, 8, next.as_ptr() as *const i8);
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    bytes(env, &payload)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_tcpClosePlan(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    abort: jboolean,
) -> jint {
    let Some(target) = (handle as *mut Tcp).as_mut() else {
        return 0;
    };
    match target.close_plan(abort != 0) {
        CloseAction::Finalize => 0,
        CloseAction::Finish => 2,
        CloseAction::Reset => 3,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_tcpHostClose(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    failed: jboolean,
) -> jboolean {
    let Some(target) = (handle as *mut Tcp).as_mut() else {
        return 0;
    };
    target.host_close(failed != 0) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeUsbMux_tcpFreeze(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jbyteArray {
    if handle == 0 {
        crate::platform::jvm::Env(env).throw_illegal_state("Native handle is closed");
        return std::ptr::null_mut();
    }
    let tcp = Box::from_raw(handle as *mut Tcp);
    let value = encode_retired(tcp.retire());
    bytes(env, &value)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn control_codes_keep_the_unknown_command_ack_default() {
        for (code, expected) in [
            (1, TcpControl::Connect),
            (2, TcpControl::Finish),
            (3, TcpControl::Reset),
            (0, TcpControl::Acknowledge),
            (4, TcpControl::Acknowledge),
            (-1, TcpControl::Acknowledge),
            (i32::MIN, TcpControl::Acknowledge),
            (i32::MAX, TcpControl::Acknowledge),
        ] {
            assert_eq!(decode_control(code), expected);
        }
    }

    #[test]
    fn event_and_status_bits_match_the_kotlin_contract() {
        for (event, expected) in [
            (TcpEvent::None, 0),
            (TcpEvent::AcknowledgeConnect, 1),
            (TcpEvent::AcknowledgeData, 18),
            (TcpEvent::AcknowledgeFin, 3),
            (TcpEvent::Reset, 52),
            (TcpEvent::Connected, 16),
            (TcpEvent::Closed, 48),
        ] {
            assert_eq!(encode_event(event), expected);
        }
        for connected in [false, true] {
            for closed in [false, true] {
                for has_received in [false, true] {
                    for (failure, failure_bits) in [
                        (TcpFailure::None, 0),
                        (TcpFailure::Reset, 256),
                        (TcpFailure::HostClosed, 512),
                    ] {
                        assert_eq!(
                            encode_status(TcpStatus {
                                connected,
                                closed,
                                has_received,
                                failure,
                            }),
                            i32::from(connected)
                                + i32::from(closed) * 2
                                + i32::from(has_received) * 4
                                + failure_bits
                        );
                    }
                }
            }
        }
    }

    #[test]
    fn terminal_queue_retains_header_cursor_and_packet_bytes() {
        let mut tcp = Tcp::new(1, 62078);
        tcp.receive(0x12, 0xfedcba97, vec![]);
        tcp.ack_sent();
        tcp.sent(0x89abcdee);
        tcp.receive(0x10, 0, vec![0x80, 0xff]);
        tcp.ack_sent();
        tcp.receive(0x10, 0, vec![42]);
        tcp.ack_sent();
        tcp.host_close(true);
        assert_eq!(
            encode_retired(tcp.retire()),
            [
                0, 1, 0xf2, 0x7e, 0x89, 0xab, 0xcd, 0xef, 0xfe, 0xdc, 0xba, 0x9b, 1, 2, 0, 0, 0, 0,
                0, 24, 0, 0, 0, 0, 0, 0, 0, 2, 0x80, 0xff, 0, 0, 0, 1, 42,
            ]
        );
    }

    #[test]
    fn handshake_and_close_plan_jni_entrypoints_keep_integer_results() {
        unsafe {
            let host =
                Java_run_jianyun_coplay_transport_NativeUsbMux_hostCreate(null_mut(), null_mut());
            for (protocol, length, word, expected) in [(0, 20, 2, 0), (6, 0, 0, 1), (9, 20, 2, 2)] {
                assert_eq!(
                    Java_run_jianyun_coplay_transport_NativeUsbMux_handshake(
                        null_mut(),
                        null_mut(),
                        host,
                        protocol,
                        length,
                        word,
                    ),
                    expected
                );
            }
            Java_run_jianyun_coplay_transport_NativeUsbMux_hostDestroy(
                null_mut(),
                null_mut(),
                host,
            );
            for (connected, abort, expected) in
                [(false, 0, 0), (true, 0, 2), (false, 2, 3), (true, 255, 3)]
            {
                let mut tcp = Tcp::new(1, 2);
                if connected {
                    tcp.receive(0x12, 0, vec![]);
                    tcp.ack_sent();
                }
                let handle = Box::into_raw(Box::new(tcp)) as jlong;
                assert_eq!(
                    Java_run_jianyun_coplay_transport_NativeUsbMux_tcpClosePlan(
                        null_mut(),
                        null_mut(),
                        handle,
                        abort,
                    ),
                    expected
                );
                assert_eq!(
                    Java_run_jianyun_coplay_transport_NativeUsbMux_tcpStatus(
                        null_mut(),
                        null_mut(),
                        handle,
                        null_mut(),
                    ),
                    if connected { 3 } else { 2 }
                );
                assert_eq!(
                    Java_run_jianyun_coplay_transport_NativeUsbMux_tcpClosePlan(
                        null_mut(),
                        null_mut(),
                        handle,
                        abort,
                    ),
                    0
                );
                drop(Box::from_raw(handle as *mut Tcp));
            }
        }
    }
}
