//! The SDK DatagramSocket path shares the native sender's wire seal, clock and frame calibration.
/// Capture and RTP clocks can differ for Opus; byte counts retain the negotiated channel count.
#[derive(Debug, PartialEq, Eq)]
pub struct PacketPlan {
    pub capture_samples: i32,
    pub rtp_clock_rate: i32,
    pub rtp_samples: i32,
    pub pcm_bytes: i32,
}

pub fn plan(opus: bool, rate: i32, channels: i32, millis: i32, clock: i32) -> PacketPlan {
    let samples = if opus {
        960
    } else {
        (rate.wrapping_mul(millis) / 1000).max(1)
    };
    PacketPlan {
        capture_samples: samples,
        rtp_clock_rate: if opus { clock } else { rate },
        rtp_samples: if opus {
            clock.wrapping_mul(20) / 1000
        } else {
            samples
        },
        pcm_bytes: samples.wrapping_mul(channels).wrapping_mul(2),
    }
}

pub fn opus_clock(bits: i64) -> i32 {
    if bits & 0x4000_0000 != 0 {
        48_000
    } else if bits & 0x2000_0000 != 0 {
        24_000
    } else if bits & 0x1000_0000 != 0 {
        16_000
    } else {
        48_000
    }
}

pub fn frame_millis(rate: i32, channels: i32) -> i32 {
    [20, 10, 5]
        .into_iter()
        .find(|millis| {
            36i32.wrapping_add(
                (rate.wrapping_mul(*millis) / 1000)
                    .wrapping_mul(channels)
                    .wrapping_mul(2),
            ) <= 1452
        })
        .unwrap_or(5)
}

/// The captured microphone's frame length for one negotiated format: Opus records 20 ms frames;
/// a named framesPerPacket rounds to the nearest millisecond inside the 5..60 clamp; without one
/// the longest PCM packet that still fits the link MTU wins.
pub(crate) fn microphone_frame_millis(
    opus: bool,
    frames_per_packet: i32,
    rate: i32,
    channels: i32,
) -> i32 {
    if opus {
        20
    } else if frames_per_packet > 0 {
        // Math.round carries the half-up boundary; the clamp maps any value into the window.
        (super::route::math_round(frames_per_packet as f64 * 1000.0 / rate as f64).clamp(5, 60))
            as i32
    } else {
        frame_millis(rate, channels)
    }
}

/// The Opus uplink bitrate the negotiated clock bit names: 48 kHz records 96 kbps,
/// 24 kHz 64 kbps, every other format 48 kbps.
pub(crate) fn opus_bitrate(bits: i64) -> i32 {
    if bits & 0x4000_0000 != 0 {
        96_000
    } else if bits & 0x2000_0000 != 0 {
        64_000
    } else {
        48_000
    }
}

/// A counter snapshot. Retain full host values until advance applies the existing wire widths.
#[derive(Debug, PartialEq, Eq)]
pub struct PacketCounters {
    pub sequence: i64,
    pub timestamp: i64,
    pub nonce: i64,
}

/// Commit only after sealing and publishing a packet successfully.
pub fn advance(state: &mut PacketCounters, samples: i32) {
    state.sequence = ((state.sequence as i32).wrapping_add(1) & 0xffff) as i64;
    state.timestamp = (state.timestamp as i32).wrapping_add(samples) as i64;
    state.nonce = state.nonce.wrapping_add(1);
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn capture_calibration_and_counter_wrap_keep_wire_contract() {
        assert_eq!(
            plan(true, 48_000, 1, 20, 24_000),
            PacketPlan {
                capture_samples: 960,
                rtp_clock_rate: 24_000,
                rtp_samples: 480,
                pcm_bytes: 1920,
            }
        );
        assert_eq!(
            plan(false, 24_000, 1, 20, 0),
            PacketPlan {
                capture_samples: 480,
                rtp_clock_rate: 24_000,
                rtp_samples: 480,
                pcm_bytes: 960,
            }
        );
        assert_eq!(
            [
                frame_millis(48_000, 1),
                frame_millis(24_000, 1),
                frame_millis(48_000, 2)
            ],
            [10, 20, 5]
        );
        assert_eq!(
            [
                opus_clock(0x7000_0000),
                opus_clock(0x3000_0000),
                opus_clock(0x1000_0000)
            ],
            [48_000, 24_000, 16_000]
        );
        let mut state = PacketCounters {
            sequence: 65535,
            timestamp: i32::MAX as i64,
            nonce: i64::MAX,
        };
        advance(&mut state, 1);
        assert_eq!(
            state,
            PacketCounters {
                sequence: 0,
                timestamp: i32::MIN as i64,
                nonce: i64::MIN
            }
        );
    }
}
