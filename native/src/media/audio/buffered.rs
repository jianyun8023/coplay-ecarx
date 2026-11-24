//! Buffered music framing/decryption and control replies; playback state lives in buffered_state.

use crate::media::packet;
use crate::protocols::bplist::Value;
use crate::protocols::crypto::{StreamKey, TAG_LEN};

pub(crate) struct ControlPlan {
    pub(crate) action: i64,
    pub(crate) timestamp: Option<i64>,
    pub(crate) rate: i64,
}

// Actions: 0 no-op, 1 set rate, 2 anchor, 3 flush. Timestamp presence is separate from its full i64 value.
pub(crate) fn control_plan(
    method: &str,
    rtp: Option<i64>,
    rate: Option<f64>,
    flush: Option<i64>,
) -> ControlPlan {
    let (action, timestamp, rate) = match method {
        "SETRATE" | "SETRATEANCHORTIME" if rate == Some(0.0) => (1, rtp, 0),
        "SETRATE" | "SETRATEANCHORTIME" if rate == Some(1.0) => (1, rtp, 1),
        "GETANCHOR" => (2, None, 0),
        "FLUSHBUFFERED" if flush.is_some() => (3, flush, 0),
        _ => (0, None, 0),
    };
    ControlPlan {
        action,
        timestamp,
        rate,
    }
}

#[cfg(test)]
mod control_plan_tests {
    use super::*;

    fn words(plan: ControlPlan) -> [i64; 4] {
        [
            plan.action,
            plan.timestamp.is_some() as i64,
            plan.timestamp.unwrap_or(0),
            plan.rate,
        ]
    }

    #[test]
    fn preserves_full_timestamp_and_rate_decisions() {
        for value in [i64::MIN, -1, 0, i64::MAX] {
            assert_eq!(
                words(control_plan("SETRATE", Some(value), Some(1.0), None)),
                [1, 1, value, 1]
            );
            assert_eq!(
                words(control_plan("FLUSHBUFFERED", None, None, Some(value))),
                [3, 1, value, 0]
            );
        }
        assert_eq!(
            words(control_plan("SETRATE", None, Some(-0.0), None)),
            [1, 0, 0, 0]
        );
        assert_eq!(
            words(control_plan("SETRATE", None, Some(f64::NAN), None)),
            [0, 0, 0, 0]
        );
        assert_eq!(
            words(control_plan("GETANCHOR", None, None, None)),
            [2, 0, 0, 0]
        );
        assert_eq!(
            words(control_plan("FLUSHBUFFERED", None, None, None)),
            [0, 0, 0, 0]
        );
    }
}

pub(crate) struct FrameLength {
    pub(crate) wire: usize,
    pub(crate) payload: usize,
}

pub(crate) fn frame_length(prefix: [u8; 2]) -> Result<FrameLength, String> {
    let length = u16::from_be_bytes(prefix) as usize;
    if length < 2 + RTP_HEADER_LEN + TAG_LEN + NONCE_LEN {
        return Err(format!("invalid frame length {length}"));
    }
    Ok(FrameLength {
        wire: length,
        payload: length - 2,
    })
}

pub(crate) enum OpenedFrame {
    Empty,
    Audio { timestamp: u32 },
}

pub(crate) fn open_packet(key: &StreamKey, packet: &mut packet::Packet) -> Option<OpenedFrame> {
    let length = packet.len();
    if length < RTP_HEADER_LEN + TAG_LEN + NONCE_LEN {
        return None;
    }
    let wire = packet.bytes_mut();
    if wire[0] != 0x80 {
        return None;
    }
    let mut nonce = [0u8; 12];
    nonce[4..].copy_from_slice(&wire[length - NONCE_LEN..]);
    let mut aad = [0u8; 8];
    aad.copy_from_slice(&wire[4..RTP_HEADER_LEN]);
    let plain = key.open(nonce, &aad, &mut wire[RTP_HEADER_LEN..length - NONCE_LEN])?;
    packet.truncate(RTP_HEADER_LEN + plain);
    if plain == 0 {
        return Some(OpenedFrame::Empty);
    }
    // The frame-length check guarantees the RTP header bytes; keep the panic-free read.
    let timestamp = packet
        .bytes()
        .get(4..8)
        .and_then(<[u8]>::first_chunk::<4>)
        .map_or(0, |b| u32::from_be_bytes(*b));
    Some(OpenedFrame::Audio { timestamp })
}

const RTP_HEADER_LEN: usize = 12;
const NONCE_LEN: usize = 8;

pub(crate) fn anchor_reply(rtp: u32, ntp_seconds: i64, rate: i32) -> Value {
    Value::Dict(vec![
        ("rtpTime".encode_utf16().collect(), Value::Int(rtp as u64)),
        (
            "networkTimeSecs".encode_utf16().collect(),
            Value::Int(ntp_seconds.wrapping_sub(2_208_988_800) as u64),
        ),
        ("networkTimeFrac".encode_utf16().collect(), Value::Null),
        ("rate".encode_utf16().collect(), Value::Int32(rate)),
    ])
}

pub(crate) fn feedback_reply(stream_type: i32, rate: i32, position: i64, now: i64) -> Value {
    let mut fields = vec![
        ("type".encode_utf16().collect(), Value::Int32(stream_type)),
        ("sampleRate".encode_utf16().collect(), Value::Int32(rate)),
    ];
    if position >= 0 {
        fields.extend([
            ("streamConnectionID".encode_utf16().collect(), Value::Null),
            ("timestamp".encode_utf16().collect(), Value::Null),
            (
                "timestampRawNs".encode_utf16().collect(),
                Value::Int(now as u64),
            ),
            (
                "sampleTime".encode_utf16().collect(),
                Value::Int(position as u64),
            ),
        ]);
    }
    Value::Dict(fields)
}

#[cfg(test)]
mod framing_tests {
    use super::*;

    #[test]
    fn length_prefix_counts_itself_and_rejects_short_frames() {
        for length in 0u16..38 {
            assert_eq!(
                frame_length(length.to_be_bytes()).err(),
                Some(format!("invalid frame length {length}"))
            );
        }
        for length in [38u16, 39, u16::MAX] {
            let frame = frame_length(length.to_be_bytes()).unwrap();
            assert_eq!(frame.wire, length as usize);
            assert_eq!(frame.payload, length as usize - 2);
        }
    }

    #[test]
    fn opens_rtp_payload_and_rejects_bad_authentication_without_leaking_packets() {
        let key = StreamKey::new(&[7; 32]).unwrap();
        let pool = packet::Pool::new();
        let nonce = [0, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8];
        let header = [0x80, 0x60, 0, 1, 0xff, 0xff, 0xfc, 0, 9, 8, 7, 6];
        for plaintext in [b"".as_slice(), b"aac payload".as_slice()] {
            let sealed = key.seal(nonce, &header[4..], plaintext).unwrap();
            for corrupt in [false, true] {
                let mut wire = header.to_vec();
                wire.extend_from_slice(&sealed);
                wire.extend_from_slice(&nonce[4..]);
                if corrupt {
                    wire[RTP_HEADER_LEN] ^= 1;
                }
                let mut packet = pool.take(wire.len());
                unsafe {
                    std::ptr::copy_nonoverlapping(wire.as_ptr(), packet.spare(), wire.len());
                    packet.set_len(wire.len());
                }
                let result = open_packet(&key, &mut packet);
                if corrupt {
                    assert!(result.is_none());
                } else {
                    if plaintext.is_empty() {
                        assert!(matches!(result, Some(OpenedFrame::Empty)));
                    } else {
                        assert!(matches!(
                            result,
                            Some(OpenedFrame::Audio {
                                timestamp: 0xffff_fc00
                            })
                        ));
                    }
                    assert_eq!(&packet.bytes()[..RTP_HEADER_LEN], &header);
                    assert_eq!(&packet.bytes()[RTP_HEADER_LEN..], plaintext);
                }
                packet.recycle();
                assert_eq!(pool.outstanding(), 0);
            }
        }
    }
}
