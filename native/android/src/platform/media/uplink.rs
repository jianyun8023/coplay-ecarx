//! Microphone UDP resources and uplink JNI. Counters and encoding remain in the core.
use crate::platform::jvm::Env;
use carplay_core::media::audio::uplink::{
    capture_recovery, DatagramSink, RecoveryAction, RecoveryEvent, RecoverySnapshot,
    StandaloneEncoder, Uplink, OPUS_FRAME_SAMPLES, OPUS_PACKET_BYTES,
};
use jni_sys::{jbyteArray, jclass, jint, jlong, jlongArray, JNIEnv};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr, SocketAddrV6, UdpSocket};

struct UdpDatagram {
    socket: UdpSocket,
    address: SocketAddr,
}

impl DatagramSink for UdpDatagram {
    fn send(&mut self, packet: &[u8]) -> i32 {
        match self.socket.send_to(packet, self.address) {
            Ok(_) => 1,
            Err(error) => -error.raw_os_error().unwrap_or(1),
        }
    }
}

/// The synchronized capture handle owns this resource pair. Drop the encoder before the socket.
pub(super) struct Sender {
    state: Box<Uplink>,
    datagram: UdpDatagram,
}

impl Sender {
    pub(super) fn new(
        key: &[u8],
        payload_type: i32,
        address: &[u8],
        scope_id: i32,
        port: i32,
        opus_bitrate: i32,
        rtp_samples_per_packet: i32,
        seed_nonce: u64,
    ) -> Option<Self> {
        if !(1..=65535).contains(&port) {
            return None;
        }
        let (state, datagram) = Uplink::new(
            key,
            payload_type,
            opus_bitrate,
            rtp_samples_per_packet,
            seed_nonce,
            || {
                let address = match address.len() {
                    4 => SocketAddr::new(
                        IpAddr::V4(Ipv4Addr::from(<[u8; 4]>::try_from(address).ok()?)),
                        port as u16,
                    ),
                    16 => SocketAddr::V6(SocketAddrV6::new(
                        Ipv6Addr::from(<[u8; 16]>::try_from(address).ok()?),
                        port as u16,
                        0,
                        scope_id as u32,
                    )),
                    _ => return None,
                };
                let socket = UdpSocket::bind(if address.is_ipv4() {
                    "0.0.0.0:0"
                } else {
                    "[::]:0"
                })
                .ok()?;
                Some(UdpDatagram { socket, address })
            },
        )?;
        Some(Self { state, datagram })
    }

    pub(super) fn nonce(&self) -> u64 {
        self.state.nonce()
    }

    pub(super) fn send(&mut self, bytes: &[u8]) -> i32 {
        self.state.send(bytes, &mut self.datagram)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativeAudioScheduler_captureRecovery(
    env: *mut JNIEnv,
    _: jclass,
    owner: jlongArray,
    event: jint,
    now: jlong,
    timeout_ms: jlong,
) -> jint {
    let f = &**env;
    let mut state = [0; 3];
    (f.GetLongArrayRegion.unwrap())(env, owner, 0, 3, state.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    let mut snapshot = RecoverySnapshot {
        error_restarts: state[0],
        no_audio_attempts: state[1],
        last_audio_ns: state[2],
    };
    let event = match event {
        0 => RecoveryEvent::AudioReceived,
        1 => RecoveryEvent::ReadError,
        2 => RecoveryEvent::RestartSucceeded,
        3 => RecoveryEvent::NoAudio,
        _ => RecoveryEvent::Ignored,
    };
    let result = capture_recovery(&mut snapshot, event, now, timeout_ms);
    let state = [
        snapshot.error_restarts,
        snapshot.no_audio_attempts,
        snapshot.last_audio_ns,
    ];
    (f.SetLongArrayRegion.unwrap())(env, owner, 0, 3, state.as_ptr());
    match result {
        RecoveryAction::None => 0,
        RecoveryAction::Restart { attempt } | RecoveryAction::Committed { attempt } => attempt,
    }
}

/// A standalone 48 kHz mono VoIP encoder (Kotlin's `NativeOpusEncoder`); 0 when the bitrate is refused.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_opusEncoderCreate(
    _env: *mut JNIEnv,
    _class: jclass,
    bitrate: jint,
) -> jlong {
    StandaloneEncoder::create(bitrate)
        .map(|encoder| Box::into_raw(Box::new(encoder)) as jlong)
        .unwrap_or(0)
}

/// Encodes 960 samples of 16-bit little-endian PCM from `pcm` into `output`; the packet length, or
/// a negative value on failure (the encoder is then reset).
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_opusEncode(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    pcm: jbyteArray,
    output: jbyteArray,
) -> jint {
    let e = Env(env);
    if handle == 0 {
        return -1;
    }
    let encoder = &mut *(handle as *mut StandaloneEncoder);
    if e.array_len(pcm) != OPUS_FRAME_SAMPLES * 2 || e.array_len(output) < OPUS_PACKET_BYTES {
        return -1;
    }
    let mut bytes = vec![0u8; OPUS_FRAME_SAMPLES * 2];
    if !e.read_array(pcm, 0, &mut bytes) {
        return -1;
    }
    let samples: Vec<i16> = bytes
        .chunks_exact(2)
        .map(|s| i16::from_le_bytes([s[0], s[1]]))
        .collect();
    let mut out = [0u8; OPUS_PACKET_BYTES];
    let size = encoder.encode(&samples, &mut out);
    if size < 0 {
        return -1;
    }
    if e.write_array(output, 0, &out[..size as usize]) {
        size as jint
    } else {
        -1
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_opusEncoderDestroy(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut StandaloneEncoder));
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn the_jni_encoder_uses_the_kotlin_twenty_ms_frame_and_packet_contract() {
        // Exercise the real JNI entry point with the same arrays NativeOpusEncoder allocates.
        thread_local! {
            static FAIL_READ: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
            static FAIL_WRITE: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
            static PENDING: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
            static CLEARED: std::cell::Cell<usize> = const { std::cell::Cell::new(0) };
        }
        unsafe extern "system" fn array_len(_env: *mut JNIEnv, array: jni_sys::jarray) -> jint {
            (*(array as *const Vec<u8>)).len() as jint
        }
        unsafe extern "system" fn read_array(
            _env: *mut JNIEnv,
            array: jbyteArray,
            offset: jint,
            length: jint,
            out: *mut i8,
        ) {
            if FAIL_READ.with(|fail| fail.get()) {
                PENDING.with(|pending| pending.set(true));
                return;
            }
            let bytes = &*(array as *const Vec<u8>);
            std::ptr::copy_nonoverlapping(
                bytes.as_ptr().add(offset as usize),
                out as *mut u8,
                length as usize,
            );
        }
        unsafe extern "system" fn write_array(
            _env: *mut JNIEnv,
            array: jbyteArray,
            offset: jint,
            length: jint,
            input: *const i8,
        ) {
            if FAIL_WRITE.with(|fail| fail.get()) {
                PENDING.with(|pending| pending.set(true));
                return;
            }
            let bytes = &mut *(array as *mut Vec<u8>);
            std::ptr::copy_nonoverlapping(
                input as *const u8,
                bytes.as_mut_ptr().add(offset as usize),
                length as usize,
            );
        }
        unsafe extern "system" fn exception_check(_env: *mut JNIEnv) -> jni_sys::jboolean {
            PENDING.with(|pending| pending.get()) as u8
        }
        unsafe extern "system" fn exception_describe(_env: *mut JNIEnv) {}
        unsafe extern "system" fn exception_clear(_env: *mut JNIEnv) {
            PENDING.with(|pending| pending.set(false));
            CLEARED.with(|cleared| cleared.set(cleared.get() + 1));
        }

        unsafe {
            let mut functions: jni_sys::JNINativeInterface_ = std::mem::zeroed();
            functions.GetArrayLength = Some(array_len);
            functions.GetByteArrayRegion = Some(read_array);
            functions.SetByteArrayRegion = Some(write_array);
            functions.ExceptionCheck = Some(exception_check);
            functions.ExceptionDescribe = Some(exception_describe);
            functions.ExceptionClear = Some(exception_clear);
            let mut env = &functions as JNIEnv;
            let class = std::ptr::null_mut();
            for bitrate in [24_000, 48_000, 64_000, 96_000] {
                let handle = Java_run_jianyun_coplay_airplay_NativeMedia_opusEncoderCreate(
                    &mut env, class, bitrate,
                );
                assert_ne!(handle, 0);
                let mut pcm: Vec<u8> = (0..960)
                    .flat_map(|n| {
                        let sample = ((n as f64 * 2.0 * std::f64::consts::PI * 300.0 / 48_000.0)
                            .sin()
                            * 8000.0) as i16;
                        sample.to_le_bytes()
                    })
                    .collect();
                let mut output = vec![0u8; 1275];
                let input = &mut pcm as *mut Vec<u8> as jbyteArray;
                let out = &mut output as *mut Vec<u8> as jbyteArray;
                let first = Java_run_jianyun_coplay_airplay_NativeMedia_opusEncode(
                    &mut env, class, handle, input, out,
                );
                let mut core = StandaloneEncoder::create(bitrate).unwrap();
                let samples: Vec<i16> = pcm
                    .chunks_exact(2)
                    .map(|s| i16::from_le_bytes([s[0], s[1]]))
                    .collect();
                let mut expected = [0u8; OPUS_PACKET_BYTES];
                assert_eq!(first, core.encode(&samples, &mut expected));
                assert_eq!(&output[..first as usize], &expected[..first as usize]);
                let invalid: Vec<_> = [0, 1918, 1922, 3840]
                    .into_iter()
                    .map(|length| {
                        let mut bad = vec![0u8; length];
                        Java_run_jianyun_coplay_airplay_NativeMedia_opusEncode(
                            &mut env,
                            class,
                            handle,
                            &mut bad as *mut Vec<u8> as jbyteArray,
                            out,
                        )
                    })
                    .collect();
                let mut short_output = vec![0u8; 1274];
                assert_eq!(
                    Java_run_jianyun_coplay_airplay_NativeMedia_opusEncode(
                        &mut env,
                        class,
                        handle,
                        input,
                        &mut short_output as *mut Vec<u8> as jbyteArray,
                    ),
                    -1
                );
                assert_eq!(
                    Java_run_jianyun_coplay_airplay_NativeMedia_opusEncode(
                        &mut env, class, 0, input, out,
                    ),
                    -1
                );
                FAIL_READ.with(|fail| fail.set(true));
                assert_eq!(
                    Java_run_jianyun_coplay_airplay_NativeMedia_opusEncode(
                        &mut env, class, handle, input, out,
                    ),
                    -1
                );
                FAIL_READ.with(|fail| fail.set(false));
                assert!(!PENDING.with(|pending| pending.get()));
                FAIL_WRITE.with(|fail| fail.set(true));
                assert_eq!(
                    Java_run_jianyun_coplay_airplay_NativeMedia_opusEncode(
                        &mut env, class, handle, input, out,
                    ),
                    -1
                );
                FAIL_WRITE.with(|fail| fail.set(false));
                assert!(!PENDING.with(|pending| pending.get()));
                // The failed publication consumed one codec frame; read/length failures did not.
                assert!(core.encode(&samples, &mut expected) > 0);
                let second = Java_run_jianyun_coplay_airplay_NativeMedia_opusEncode(
                    &mut env, class, handle, input, out,
                );
                Java_run_jianyun_coplay_airplay_NativeMedia_opusEncoderDestroy(
                    &mut env, class, handle,
                );
                assert!(
                    (1..=1275).contains(&first),
                    "20 ms / {bitrate} bps with Kotlin's 1275-byte output returned {first}"
                );
                assert_eq!(invalid, vec![-1; 4]);
                assert!((1..=1275).contains(&second));
                assert_eq!(second, core.encode(&samples, &mut expected));
                assert_eq!(&output[..second as usize], &expected[..second as usize]);
            }
            assert_eq!(CLEARED.with(|cleared| cleared.get()), 8);
            Java_run_jianyun_coplay_airplay_NativeMedia_opusEncoderDestroy(&mut env, class, 0);
            for bitrate in [0, -1] {
                let handle = Java_run_jianyun_coplay_airplay_NativeMedia_opusEncoderCreate(
                    &mut env, class, bitrate,
                );
                Java_run_jianyun_coplay_airplay_NativeMedia_opusEncoderDestroy(
                    &mut env, class, handle,
                );
                assert_eq!(handle, 0);
            }
        }
    }
}
