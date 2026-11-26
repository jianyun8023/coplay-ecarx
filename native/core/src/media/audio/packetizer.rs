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

pub struct MicrophoneCapture {
    pub frame_millis: i32,
    pub bitrate: Option<i32>,
    pub opus_clock_rate: i32,
}

pub fn microphone_capture(bits: i64, frames_per_packet: i32) -> MicrophoneCapture {
    let format = super::route::negotiated_format(bits as u64);
    let opus = format.encoding == super::route::AudioEncoding::Opus;
    MicrophoneCapture {
        frame_millis: microphone_frame_millis(
            opus,
            frames_per_packet,
            format.sample_rate,
            format.channels,
        ),
        bitrate: opus.then(|| opus_bitrate(bits)),
        opus_clock_rate: opus_clock(bits),
    }
}

fn microphone_frame_millis(opus: bool, frames_per_packet: i32, rate: i32, channels: i32) -> i32 {
    if opus {
        20
    } else if frames_per_packet > 0 {
        (super::route::math_round(frames_per_packet as f64 * 1000.0 / rate as f64).clamp(5, 60))
            as i32
    } else {
        frame_millis(rate, channels)
    }
}

pub(crate) fn opus_bitrate(bits: i64) -> i32 {
    if bits & 0x4000_0000 != 0 {
        96_000
    } else if bits & 0x2000_0000 != 0 {
        64_000
    } else {
        48_000
    }
}

#[derive(Debug, PartialEq, Eq)]
pub struct PacketCounters {
    pub sequence: i64,
    pub timestamp: i64,
    pub nonce: i64,
}

pub fn advance(state: &mut PacketCounters, samples: i32) {
    state.sequence = ((state.sequence as i32).wrapping_add(1) & 0xffff) as i64;
    state.timestamp = (state.timestamp as i32).wrapping_add(samples) as i64;
    state.nonce = state.nonce.wrapping_add(1);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn microphone_parameters_follow_the_codec_and_packet_shape() {
        for (bits, frames, millis, bitrate, clock) in [
            (0x4000_0000, 0, 20, Some(96_000), 48_000),
            (0x2000_0000, 0, 20, Some(64_000), 24_000),
            (0x1000_0000, 0, 20, Some(48_000), 16_000),
            (0x10, 160, 10, None, 48_000),
            (0x10, 1, 5, None, 48_000),
            (0x10, 2_000_000, 60, None, 48_000),
            (0x10, 0, 20, None, 48_000),
            (0x4000, 0, 10, None, 48_000),
        ] {
            let capture = microphone_capture(bits, frames);
            assert_eq!(capture.frame_millis, millis);
            assert_eq!(capture.bitrate, bitrate);
            assert_eq!(capture.opus_clock_rate, clock);
        }
    }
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
