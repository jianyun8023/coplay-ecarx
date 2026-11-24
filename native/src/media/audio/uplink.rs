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
pub(crate) const OPUS_RESET_STATE_REQUEST: i32 = 4028;
use ring::aead::{Aad, LessSafeKey, Nonce, UnboundKey, CHACHA20_POLY1305};

const RTP_HEADER_LEN: usize = 12;
const NONCE_LEN: usize = 8;
pub(crate) const OPUS_RATE: i32 = 48_000;
pub(crate) const OPUS_FRAME_SAMPLES: usize = 960;
// CarPlay sends one 20 ms frame; libopus's packet fits this budget.
pub(crate) const OPUS_PACKET_BYTES: usize = 1275;

// Capture recovery counts successful error restarts, but counts every no-audio attempt.
pub(crate) fn capture_recovery(state: &mut [i64; 3], event: i32, now: i64, timeout_ms: i64) -> i32 {
    match event {
        0 => {
            state[2] = now;
            0
        }
        1 => {
            if state[0] < 3 {
                state[0] as i32 + 1
            } else {
                0
            }
        }
        2 => {
            state[0] += 1;
            state[0] as i32
        }
        3 if state[1] < 3 && now.wrapping_sub(state[2]) >= timeout_ms.wrapping_mul(1_000_000) => {
            state[1] += 1;
            state[2] = now;
            state[1] as i32
        }
        _ => 0,
    }
}

/// A 48 kHz mono VoIP encoder backed by the statically linked C libopus (same settings the
/// former JNI bridge used: VoIP, complexity 5, voice signal). `None` when libopus refuses.
pub(crate) fn voice_encoder(bitrate: i32) -> Option<*mut OpusEncoder> {
    if bitrate <= 0 {
        return None;
    }
    unsafe {
        let mut error = 0;
        let encoder = opus_encoder_create(OPUS_RATE, 1, OPUS_APPLICATION_VOIP as i32, &mut error);
        if encoder.is_null() || error != OPUS_OK as i32 {
            return None;
        }
        let ok = opus_encoder_ctl(encoder, OPUS_SET_BITRATE_REQUEST as i32, bitrate)
            == OPUS_OK as i32
            && opus_encoder_ctl(encoder, OPUS_SET_COMPLEXITY_REQUEST as i32, 5) == OPUS_OK as i32
            && opus_encoder_ctl(
                encoder,
                OPUS_SET_SIGNAL_REQUEST as i32,
                OPUS_SIGNAL_VOICE as i32,
            ) == OPUS_OK as i32;
        if !ok {
            opus_encoder_destroy(encoder);
            return None;
        }
        Some(encoder)
    }
}

/// Synchronous platform datagram I/O. The platform owns the resource and reports the send result.
pub(crate) trait DatagramSink {
    fn send(&mut self, packet: &[u8]) -> i32;
}

pub(crate) struct Uplink {
    key: LessSafeKey,
    payload_type: u8,
    samples_per_packet: u32,
    encoder: Option<*mut OpusEncoder>,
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
    pub(crate) fn new<D: DatagramSink>(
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
            Some(voice_encoder(opus_bitrate)?)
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
    pub(crate) fn nonce(&self) -> u64 {
        self.nonce
    }

    /// Sends one captured frame (16-bit little-endian PCM). Returns the packets sent
    /// (0 when the encoder produced nothing), -1 when encoding failed, or -errno when the send failed.
    pub(crate) fn send(&mut self, bytes: &[u8], datagram: &mut impl DatagramSink) -> i32 {
        let up = self;
        up.packet.clear();
        up.packet.resize(RTP_HEADER_LEN, 0);
        match up.encoder {
            Some(encoder) => {
                up.pcm.clear();
                up.pcm.extend(
                    bytes
                        .chunks_exact(2)
                        .map(|s| i16::from_le_bytes([s[0], s[1]])),
                );
                if up.pcm.len() < OPUS_FRAME_SAMPLES {
                    return -1;
                }
                let mut out = [0u8; OPUS_PACKET_BYTES];
                let size = unsafe {
                    opus_encode(
                        encoder,
                        up.pcm.as_ptr(),
                        OPUS_FRAME_SAMPLES as i32,
                        out.as_mut_ptr(),
                        OPUS_PACKET_BYTES as i32,
                    )
                };
                if size == 0 {
                    return 0;
                }
                if size < 0 {
                    // As the libopus bridge did: start the next frame from a clean state.
                    unsafe { opus_encoder_ctl(encoder, OPUS_RESET_STATE_REQUEST) };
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
impl Drop for Uplink {
    fn drop(&mut self) {
        if let Some(encoder) = self.encoder {
            unsafe { opus_encoder_destroy(encoder) };
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use libopus_sys::{opus_decode, opus_decoder_create, opus_decoder_destroy};

    #[test]
    fn capture_recovery_preserves_independent_budgets_and_commit_order() {
        let mut state = [0, 0, 100];
        assert_eq!(capture_recovery(&mut state, 1, 0, 0), 1);
        assert_eq!(capture_recovery(&mut state, 1, 0, 0), 1); // failed restart is not committed
        for attempt in 1..=3 {
            assert_eq!(capture_recovery(&mut state, 1, 0, 0), attempt);
            assert_eq!(capture_recovery(&mut state, 2, 0, 0), attempt);
        }
        assert_eq!(capture_recovery(&mut state, 1, 0, 0), 0);
        assert_eq!(capture_recovery(&mut state, 3, 1_000_099, 1), 0);
        for attempt in 1..=3 {
            assert_eq!(
                capture_recovery(&mut state, 3, 100 + attempt as i64 * 1_000_000, 1),
                attempt
            );
        }
        assert_eq!(capture_recovery(&mut state, 3, 4_000_100, 1), 0);
        let mut state = [0, 0, 0];
        capture_recovery(&mut state, 0, 900_000, 1);
        assert_eq!(capture_recovery(&mut state, 3, 1_000_000, 1), 0);
        assert_eq!(capture_recovery(&mut state, 3, 1_900_000, 1), 1);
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
    fn a_voice_frame_round_trips_through_libopus() {
        let encoder = voice_encoder(64_000).unwrap();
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
            let size = unsafe {
                opus_encode(
                    encoder,
                    input.as_ptr(),
                    OPUS_FRAME_SAMPLES as i32,
                    out.as_mut_ptr(),
                    OPUS_PACKET_BYTES as i32,
                )
            };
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
        unsafe {
            opus_encoder_destroy(encoder);
            opus_decoder_destroy(decoder)
        };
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
