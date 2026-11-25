//! The native capture owner's send path: one captured frame in,
//! one sealed RTP datagram out. Opus frames are encoded with the statically linked C libopus at the settings the
//! former JNI bridge used (VoIP, complexity 5, voice signal); PCM goes in CarPlay's big-endian wire order. The
//! packet layout is `MicrophonePacketizer`'s: a clear 12-byte RTP header whose timestamp and SSRC are
//! the associated data, the ChaCha20-Poly1305 ciphertext and tag, then the 8-byte little-endian nonce.
//!
//! Capture stays with Kotlin's AudioRecord: the head unit's microphone policy, the source choice and the
//! platform's noise and echo effects all hang off its session.

use crate::protocols::crypto::TAG_LEN;
use libopus_sys::{
    opus_encode, opus_encoder_create, opus_encoder_ctl, opus_encoder_destroy, OpusEncoder,
    OPUS_APPLICATION_VOIP, OPUS_OK, OPUS_SET_BITRATE_REQUEST, OPUS_SET_COMPLEXITY_REQUEST,
    OPUS_SET_SIGNAL_REQUEST, OPUS_SIGNAL_VOICE,
};

/// `OPUS_RESET_STATE` (opus_defines.h); libopus_sys 0.3 does not re-export it.
const OPUS_RESET_STATE_REQUEST: i32 = 4028;
use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, CHACHA20_POLY1305};

const RTP_HEADER_LEN: usize = 12;
const NONCE_LEN: usize = 8;
const OPUS_RATE: i32 = 48_000;
pub const OPUS_FRAME_SAMPLES: usize = 960;
// CarPlay sends one 20 ms frame; libopus's packet fits this budget.
pub const OPUS_PACKET_BYTES: usize = 1275;

/// The independently committed read-error and no-audio budgets at the host snapshot boundary.
pub struct RecoverySnapshot {
    pub error_restarts: i64,
    pub no_audio_attempts: i64,
    pub last_audio_ns: i64,
}

pub enum RecoveryEvent {
    AudioReceived,
    ReadError,
    RestartSucceeded,
    NoAudio,
    Ignored,
}

#[derive(Debug, PartialEq, Eq)]
pub enum RecoveryAction {
    None,
    Restart { attempt: i32 },
    Committed { attempt: i32 },
}

/// Read errors count only successful restarts; no-audio recovery consumes each attempted restart.
pub fn capture_recovery(
    state: &mut RecoverySnapshot,
    event: RecoveryEvent,
    now: i64,
    timeout_ms: i64,
) -> RecoveryAction {
    match event {
        RecoveryEvent::AudioReceived => {
            state.last_audio_ns = now;
            RecoveryAction::None
        }
        RecoveryEvent::ReadError if state.error_restarts < 3 => RecoveryAction::Restart {
            attempt: state.error_restarts as i32 + 1,
        },
        RecoveryEvent::RestartSucceeded => {
            state.error_restarts += 1;
            RecoveryAction::Committed {
                attempt: state.error_restarts as i32,
            }
        }
        RecoveryEvent::NoAudio
            if state.no_audio_attempts < 3
                && now.wrapping_sub(state.last_audio_ns) >= timeout_ms.wrapping_mul(1_000_000) =>
        {
            state.no_audio_attempts += 1;
            state.last_audio_ns = now;
            RecoveryAction::Restart {
                attempt: state.no_audio_attempts as i32,
            }
        }
        _ => RecoveryAction::None,
    }
}

/// The only owner of an Opus encoder pointer. Encoding and reset are shared by both send paths.
struct VoiceEncoder {
    pointer: *mut OpusEncoder,
}

impl VoiceEncoder {
    fn create(bitrate: i32) -> Option<Self> {
        if bitrate <= 0 {
            return None;
        }
        unsafe {
            let mut error = 0;
            let pointer =
                opus_encoder_create(OPUS_RATE, 1, OPUS_APPLICATION_VOIP as i32, &mut error);
            if pointer.is_null() {
                return None;
            }
            let encoder = Self { pointer };
            if error != OPUS_OK as i32 {
                return None;
            }
            let ok = opus_encoder_ctl(pointer, OPUS_SET_BITRATE_REQUEST as i32, bitrate)
                == OPUS_OK as i32
                && opus_encoder_ctl(pointer, OPUS_SET_COMPLEXITY_REQUEST as i32, 5)
                    == OPUS_OK as i32
                && opus_encoder_ctl(
                    pointer,
                    OPUS_SET_SIGNAL_REQUEST as i32,
                    OPUS_SIGNAL_VOICE as i32,
                ) == OPUS_OK as i32;
            if !ok {
                return None;
            }
            Some(encoder)
        }
    }

    fn encode(&mut self, pcm: &[i16], output: &mut [u8]) -> i32 {
        if pcm.len() < OPUS_FRAME_SAMPLES {
            return -1;
        }
        let size = unsafe {
            opus_encode(
                self.pointer,
                pcm.as_ptr(),
                OPUS_FRAME_SAMPLES as i32,
                output.as_mut_ptr(),
                output.len() as i32,
            )
        };
        if size < 0 {
            self.reset();
            -1
        } else {
            size
        }
    }

    fn reset(&mut self) {
        unsafe {
            opus_encoder_ctl(self.pointer, OPUS_RESET_STATE_REQUEST);
        }
    }
}

impl Drop for VoiceEncoder {
    fn drop(&mut self) {
        unsafe {
            opus_encoder_destroy(self.pointer);
        }
    }
}

/// A standalone 48 kHz mono encoder with the same VoIP/complexity-5/voice settings as Uplink.
/// Hosts retain this core object, never the underlying codec pointer, and serialize use and drop.
pub struct StandaloneEncoder {
    encoder: VoiceEncoder,
}

impl StandaloneEncoder {
    pub fn create(bitrate: i32) -> Option<Self> {
        Some(Self {
            encoder: VoiceEncoder::create(bitrate)?,
        })
    }

    /// Encodes the first 960 samples into the existing 1275-byte packet budget.
    /// Returns the packet length, or -1 on failure. Short input does not advance the codec;
    /// a codec error resets it before the next frame. No allocation or copy is added here.
    pub fn encode(&mut self, pcm: &[i16], output: &mut [u8; OPUS_PACKET_BYTES]) -> i32 {
        self.encoder.encode(pcm, output)
    }
}

/// Synchronous platform datagram I/O. The platform owns the resource and reports the send result.
pub trait DatagramSink {
    fn send(&mut self, packet: &[u8]) -> i32;
}

pub struct Uplink {
    key: LessSafeKey,
    payload_type: u8,
    samples_per_packet: u32,
    encoder: Option<VoiceEncoder>,
    sequence: u16,
    timestamp: u32,
    nonce: u64,
    pcm: Vec<i16>,
    packet: Vec<u8>,
}

/// Seals `packet` (12 header bytes to fill, then the body) in place into the wire layout.
pub fn seal(
    key: &LessSafeKey,
    payload_type: u8,
    sequence: u16,
    timestamp: u32,
    counter: u64,
    packet: &mut Vec<u8>,
) -> bool {
    packet[0] = 0x80;
    packet[1] = payload_type;
    packet[2..4].copy_from_slice(&sequence.to_be_bytes());
    packet[4..8].copy_from_slice(&timestamp.to_be_bytes());
    packet[8..12].fill(0);
    let mut aad = [0u8; 8];
    aad.copy_from_slice(&packet[4..RTP_HEADER_LEN]);
    let mut nonce = [0u8; 12];
    nonce[4..].copy_from_slice(&counter.to_le_bytes());
    let Ok(tag) = key.seal_in_place_separate_tag(
        Nonce::assume_unique_for_key(nonce),
        Aad::from(aad),
        &mut packet[RTP_HEADER_LEN..],
    ) else {
        return false;
    };
    packet.extend_from_slice(tag.as_ref());
    packet.extend_from_slice(&counter.to_le_bytes());
    debug_assert!(packet.len() >= RTP_HEADER_LEN + TAG_LEN + NONCE_LEN);
    true
}

impl Uplink {
    pub fn new<D: DatagramSink>(
        key: &[u8],
        payload_type: i32,
        opus_bitrate: i32,
        rtp_samples_per_packet: i32,
        seed_nonce: u64,
        open_datagram: impl FnOnce() -> Option<D>,
    ) -> Option<(Box<Self>, D)> {
        let unbound = UnboundKey::new(&CHACHA20_POLY1305, key).ok()?;
        // Preserve acquisition order: validate the key, open the endpoint, then create the encoder.
        // If encoder initialization fails, the platform endpoint is dropped before returning.
        let datagram = open_datagram()?;
        let encoder = if opus_bitrate > 0 {
            Some(VoiceEncoder::create(opus_bitrate)?)
        } else {
            None
        };
        Some((
            Box::new(Uplink {
                key: LessSafeKey::new(unbound),
                payload_type: (payload_type & 0x7f) as u8,
                samples_per_packet: rtp_samples_per_packet as u32,
                encoder,
                sequence: 0,
                timestamp: 0,
                nonce: seed_nonce,
                pcm: Vec::new(),
                packet: Vec::new(),
            }),
            datagram,
        ))
    }

    /// The current ChaCha counter, snapshotted so an identical-key replacement sender resumes it
    /// instead of reusing nonce space. RTP sequence/timestamp stay fresh on replacement.
    pub fn nonce(&self) -> u64 {
        self.nonce
    }

    /// Sends one captured frame (16-bit little-endian PCM). Returns the packets sent
    /// (0 when the encoder produced nothing), -1 when encoding failed, or -errno when the send failed.
    pub fn send(&mut self, bytes: &[u8], datagram: &mut impl DatagramSink) -> i32 {
        let up = self;
        up.packet.clear();
        up.packet.resize(RTP_HEADER_LEN, 0);
        match &mut up.encoder {
            Some(encoder) => {
                up.pcm.clear();
                up.pcm.extend(
                    bytes
                        .chunks_exact(2)
                        .map(|s| i16::from_le_bytes([s[0], s[1]])),
                );
                let mut out = [0u8; OPUS_PACKET_BYTES];
                let size = encoder.encode(&up.pcm, &mut out);
                if size == 0 {
                    return 0;
                }
                if size < 0 {
                    return -1;
                }
                up.packet.extend_from_slice(&out[..size as usize]);
            }
            None => up
                .packet
                .extend(bytes.chunks_exact(2).flat_map(|s| [s[1], s[0]])),
        }
        if !seal(
            &up.key,
            up.payload_type,
            up.sequence,
            up.timestamp,
            up.nonce,
            &mut up.packet,
        ) {
            return -1;
        }
        up.sequence = up.sequence.wrapping_add(1);
        up.timestamp = up.timestamp.wrapping_add(up.samples_per_packet);
        up.nonce = up.nonce.wrapping_add(1);
        datagram.send(&up.packet)
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use libopus_sys::{opus_decode, opus_decoder_create, opus_decoder_destroy};

    #[test]
    fn capture_recovery_preserves_independent_budgets_and_commit_order() {
        let mut state = RecoverySnapshot {
            error_restarts: 0,
            no_audio_attempts: 0,
            last_audio_ns: 100,
        };
        for _ in 0..2 {
            assert_eq!(
                capture_recovery(&mut state, RecoveryEvent::ReadError, 0, 0),
                RecoveryAction::Restart { attempt: 1 }
            );
        }
        for attempt in 1..=3 {
            assert_eq!(
                capture_recovery(&mut state, RecoveryEvent::ReadError, 0, 0),
                RecoveryAction::Restart { attempt }
            );
            assert_eq!(
                capture_recovery(&mut state, RecoveryEvent::RestartSucceeded, 0, 0),
                RecoveryAction::Committed { attempt }
            );
        }
        assert_eq!(
            capture_recovery(&mut state, RecoveryEvent::ReadError, 0, 0),
            RecoveryAction::None
        );
        assert_eq!(
            capture_recovery(&mut state, RecoveryEvent::NoAudio, 1_000_099, 1),
            RecoveryAction::None
        );
        for attempt in 1..=3 {
            assert_eq!(
                capture_recovery(
                    &mut state,
                    RecoveryEvent::NoAudio,
                    100 + attempt as i64 * 1_000_000,
                    1
                ),
                RecoveryAction::Restart { attempt }
            );
        }
        assert_eq!(
            capture_recovery(&mut state, RecoveryEvent::NoAudio, 4_000_100, 1),
            RecoveryAction::None
        );
        let mut state = RecoverySnapshot {
            error_restarts: 0,
            no_audio_attempts: 0,
            last_audio_ns: 0,
        };
        capture_recovery(&mut state, RecoveryEvent::AudioReceived, 900_000, 1);
        assert_eq!(
            capture_recovery(&mut state, RecoveryEvent::NoAudio, 1_000_000, 1),
            RecoveryAction::None
        );
        assert_eq!(
            capture_recovery(&mut state, RecoveryEvent::NoAudio, 1_900_000, 1),
            RecoveryAction::Restart { attempt: 1 }
        );
    }

    /// The same packet as Kotlin's `MicrophonePacketizerGoldenTest`, so both sealers send one layout.
    #[test]
    fn a_sealed_pcm_packet_matches_the_golden_bytes() {
        let key_bytes: Vec<u8> = (0..32).collect();
        let key = LessSafeKey::new(UnboundKey::new(&CHACHA20_POLY1305, &key_bytes).unwrap());
        // Little-endian PCM 0x0201, 0x0403 goes out big-endian.
        let mut packet = vec![0u8; RTP_HEADER_LEN];
        packet.extend([1u8, 2, 3, 4].chunks_exact(2).flat_map(|s| [s[1], s[0]]));
        assert!(seal(&key, 100, 7, 960, 3, &mut packet));
        let hex: String = packet.iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(hex, GOLDEN);
    }

    const GOLDEN: &str =
        "80640007000003c00000000055727079e7668ab0538bf19d08f4688b9121d2050300000000000000";

    #[test]
    fn standalone_and_uplink_share_the_twenty_ms_codec_and_decode_contract() {
        struct Sink(Vec<u8>);
        impl DatagramSink for Sink {
            fn send(&mut self, packet: &[u8]) -> i32 {
                self.0 = packet.to_vec();
                1
            }
        }
        let samples: Vec<i16> = (0..OPUS_FRAME_SAMPLES)
            .map(|n| {
                ((n as f64 * 2.0 * std::f64::consts::PI * 300.0 / 48_000.0).sin() * 8000.0) as i16
            })
            .collect();
        let pcm: Vec<u8> = samples
            .iter()
            .flat_map(|sample| sample.to_le_bytes())
            .collect();
        for bitrate in [24_000, 48_000, 64_000, 96_000] {
            let mut standalone = StandaloneEncoder::create(bitrate).unwrap();
            let (mut up, mut sink) =
                Uplink::new(&[7; 32], 96, bitrate, 960, 0, || Some(Sink(Vec::new()))).unwrap();
            for _ in 0..2 {
                let mut output = [0; OPUS_PACKET_BYTES];
                let size = standalone.encode(&samples, &mut output);
                assert!((1..=OPUS_PACKET_BYTES as i32).contains(&size));
                assert_eq!(up.send(&pcm, &mut sink), 1);
                let length = sink.0.len();
                let mut nonce = [0; 12];
                nonce[4..].copy_from_slice(&sink.0[length - 8..]);
                let mut aad = [0; 8];
                aad.copy_from_slice(&sink.0[4..12]);
                let key = crate::protocols::crypto::StreamKey::new(&[7; 32]).unwrap();
                assert_eq!(
                    key.open(nonce, &aad, &mut sink.0[12..length - 8]),
                    Some(size as usize)
                );
                assert_eq!(&sink.0[12..12 + size as usize], &output[..size as usize]);
                let mut decoded = [0i16; OPUS_FRAME_SAMPLES];
                unsafe {
                    let mut error = 0;
                    let decoder = opus_decoder_create(OPUS_RATE, 1, &mut error);
                    assert!(!decoder.is_null());
                    assert_eq!(error, OPUS_OK as i32);
                    let frames = opus_decode(
                        decoder,
                        output.as_ptr(),
                        size,
                        decoded.as_mut_ptr(),
                        OPUS_FRAME_SAMPLES as i32,
                        0,
                    );
                    opus_decoder_destroy(decoder);
                    assert_eq!(frames, OPUS_FRAME_SAMPLES as i32);
                }
                assert!(decoded.iter().any(|&sample| sample != 0));
            }
        }
        for bitrate in [0, -1] {
            assert!(StandaloneEncoder::create(bitrate).is_none());
        }
    }

    #[test]
    fn codec_error_resets_but_short_input_keeps_the_encoder_state() {
        let samples = [1000; OPUS_FRAME_SAMPLES];
        let mut encoder = VoiceEncoder::create(64_000).unwrap();
        let mut reference = VoiceEncoder::create(64_000).unwrap();
        let mut output = [0; OPUS_PACKET_BYTES];
        let mut expected = [0; OPUS_PACKET_BYTES];
        assert!(encoder.encode(&samples, &mut output) > 0);
        reference.encode(&samples, &mut expected);
        assert_eq!(encoder.encode(&samples[..959], &mut output), -1);
        let size = encoder.encode(&samples, &mut output);
        assert_eq!(size, reference.encode(&samples, &mut expected));
        assert_eq!(&output[..size as usize], &expected[..size as usize]);
        // A valid input with no output capacity reaches libopus and exercises its error/reset path.
        assert_eq!(encoder.encode(&samples, &mut []), -1);
        let mut fresh = VoiceEncoder::create(64_000).unwrap();
        let size = encoder.encode(&samples, &mut output);
        assert_eq!(size, fresh.encode(&samples, &mut expected));
        assert_eq!(&output[..size as usize], &expected[..size as usize]);
    }

    #[test]
    fn a_voice_frame_round_trips_through_libopus() {
        let mut encoder = VoiceEncoder::create(64_000).unwrap();
        let mut out = [0u8; OPUS_PACKET_BYTES];
        let mut pcm = vec![0i16; OPUS_FRAME_SAMPLES];
        let mut energy_in = 0f64;
        let mut energy_out = 0f64;
        let mut error = 0;
        let decoder = unsafe { opus_decoder_create(OPUS_RATE, 1, &mut error) };
        assert!(!decoder.is_null());
        for frame in 0..50 {
            let input: Vec<i16> = (0..OPUS_FRAME_SAMPLES)
                .map(|n| {
                    (((frame * OPUS_FRAME_SAMPLES + n) as f64 * 2.0 * std::f64::consts::PI * 300.0
                        / 48_000.0)
                        .sin()
                        * 8000.0) as i16
                })
                .collect();
            let size = encoder.encode(&input, &mut out);
            assert!(size > 0 && size as usize <= OPUS_PACKET_BYTES);
            let decoded = unsafe {
                opus_decode(
                    decoder,
                    out.as_ptr(),
                    size,
                    pcm.as_mut_ptr(),
                    OPUS_FRAME_SAMPLES as i32,
                    0,
                )
            };
            assert_eq!(decoded, OPUS_FRAME_SAMPLES as i32);
            if frame >= 10 {
                energy_in += input.iter().map(|&s| (s as f64).powi(2)).sum::<f64>();
                energy_out += pcm.iter().map(|&s| (s as f64).powi(2)).sum::<f64>();
            }
        }
        unsafe { opus_decoder_destroy(decoder) };
        let ratio = energy_out / energy_in;
        assert!((0.7..1.3).contains(&ratio), "{ratio}");
    }
}

#[cfg(test)]
mod nonce_seed_tests {
    use super::{DatagramSink, Uplink};

    #[derive(Default)]
    struct Sink {
        packets: Vec<Vec<u8>>,
        result: i32,
    }
    impl DatagramSink for Sink {
        fn send(&mut self, packet: &[u8]) -> i32 {
            self.packets.push(packet.to_vec());
            self.result
        }
    }

    #[test]
    fn a_replacement_sender_can_resume_the_previous_nonce() {
        let key = [0u8; 32];
        let (up, _) = Uplink::new(&key, 96, 0, 480, 7, || Some(Sink::default())).unwrap();
        // Seeded so an identical-key replacement sender resumes the counter instead of reusing nonce space.
        assert_eq!(up.nonce(), 7);
    }

    #[test]
    fn failed_send_consumes_nonce_and_replacement_resumes_with_fresh_rtp_counters() {
        let key = [0u8; 32];
        let (mut up, mut sink) =
            Uplink::new(&key, 96, 0, 480, 7, || Some(Sink::default())).unwrap();
        sink.result = -55;
        assert_eq!(up.send(&[1, 2, 3, 4], &mut sink), -55);
        assert_eq!(up.nonce(), 8);
        sink.result = 1;
        assert_eq!(up.send(&[1, 2, 3, 4], &mut sink), 1);
        assert_eq!(&sink.packets[0][2..8], &[0, 0, 0, 0, 0, 0]);
        assert_eq!(&sink.packets[1][2..8], &[0, 1, 0, 0, 1, 224]);
        for (packet, nonce) in sink.packets.iter().zip([7u64, 8]) {
            assert_eq!(&packet[packet.len() - 8..], &nonce.to_le_bytes());
        }
        let seed = up.nonce();
        drop(up);
        let (mut replacement, _) =
            Uplink::new(&key, 96, 0, 480, seed, || Some(Sink::default())).unwrap();
        assert_eq!(replacement.send(&[1, 2, 3, 4], &mut sink), 1);
        assert_eq!(&sink.packets[2][2..8], &[0; 6]);
        assert_eq!(&sink.packets[2][32..], &9u64.to_le_bytes());
        assert_eq!(replacement.nonce(), 10);
        replacement.nonce = u64::MAX;
        replacement.sequence = u16::MAX;
        replacement.timestamp = u32::MAX;
        assert_eq!(replacement.send(&[1, 2], &mut sink), 1);
        assert_eq!(
            (
                replacement.nonce,
                replacement.sequence,
                replacement.timestamp
            ),
            (0, 0, 479)
        );
    }

    #[test]
    fn invalid_key_and_failed_open_do_not_create_a_sender_and_encode_failure_does_not_send() {
        let mut opened = false;
        assert!(Uplink::new(&[0; 31], 96, 0, 480, 7, || {
            opened = true;
            Some(Sink::default())
        })
        .is_none());
        assert!(!opened);
        assert!(Uplink::new::<Sink>(&[0; 32], 96, 48_000, 960, 7, || None).is_none());
        let (mut up, mut sink) =
            Uplink::new(&[0; 32], 96, 48_000, 960, 7, || Some(Sink::default())).unwrap();
        assert_eq!(up.send(&[0; 1918], &mut sink), -1);
        assert!(sink.packets.is_empty());
        assert_eq!(up.nonce(), 7);
    }
}

/// One microphone id's committed effective sender configuration, so a newer configuration for the
/// same id is replaced instead of silently reusing the earlier sender. The platform supplies the
/// identity facts; this owner decides reuse vs replace and records when a new sender actually ran.
pub(crate) struct UplinkConfigHandoff {
    effective: Option<String>,
    key_fingerprint: Option<String>,
}

/// 0 reuse (effective config identical), 2 replace while keeping the ChaCha nonce (same key, other
/// settings changed), 1 replace with a fresh nonce (a different key).
fn config_decision(
    effective: &Option<String>,
    committed_key: &Option<String>,
    new: &str,
    key: &str,
) -> i32 {
    if effective.as_deref() == Some(new) {
        0
    } else if committed_key.as_deref() == Some(key) {
        2
    } else {
        1
    }
}

impl UplinkConfigHandoff {
    pub(crate) fn new() -> Self {
        Self {
            effective: None,
            key_fingerprint: None,
        }
    }

    pub(crate) fn decide(&self, fingerprint: &str, key_fingerprint: &str) -> i32 {
        config_decision(
            &self.effective,
            &self.key_fingerprint,
            fingerprint,
            key_fingerprint,
        )
    }

    pub(crate) fn commit(&mut self, fingerprint: String, key_fingerprint: String) {
        self.effective = Some(fingerprint);
        self.key_fingerprint = Some(key_fingerprint);
    }
}

#[cfg(test)]
mod uplink_cfg_tests {
    use super::{config_decision, UplinkConfigHandoff};

    #[test]
    fn deciding_does_not_commit_a_failed_replacement() {
        let mut handoff = UplinkConfigHandoff::new();
        assert_eq!(handoff.decide("a", "K"), 1);
        assert_eq!(handoff.decide("a", "K"), 1);
        handoff.commit("a".into(), "K".into());
        assert_eq!(handoff.decide("b", "K"), 2);
        assert_eq!(handoff.decide("a", "K"), 0);
        handoff.commit("b".into(), "K".into());
        assert_eq!(handoff.decide("b", "K"), 0);
        assert_eq!(handoff.decide("c", "K2"), 1);
    }

    #[test]
    fn reuse_only_for_the_committed_effective_configuration() {
        // Nothing committed, or a different key: replace with a fresh nonce.
        assert_eq!(config_decision(&None, &None, "a", "K"), 1);
        assert_eq!(
            config_decision(&Some("a".into()), &Some("K".into()), "b", "K2"),
            1
        );
        // Same effective configuration: reuse the sender.
        assert_eq!(
            config_decision(&Some("a".into()), &Some("K".into()), "a", "K"),
            0
        );
        // Different configuration but the same key: replace while preserving the ChaCha nonce.
        assert_eq!(
            config_decision(&Some("a".into()), &Some("K".into()), "b", "K"),
            2
        );
    }
}
