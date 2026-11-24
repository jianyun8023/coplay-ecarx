//! One stream's decoder degradation policy; Android supplies capability/results and executes attempts.

fn attempts(rate: i32, software: bool) -> Vec<[i32; 3]> {
    let mut out = Vec::new();
    if rate > 0 {
        out.push([0, 1, rate]);
    }
    out.extend([[0, 1, 0], [0, 0, 0]]);
    if software {
        out.push([1, 0, 0]);
    }
    out
}
pub(crate) fn round_next(v: &mut [i64; 26]) -> Option<[i32; 3]> {
    if v[24] != 0 {
        return None;
    }
    let flags = v[17] as i32;
    let list = attempts(v[16] as i32, flags & 1 != 0);
    while (v[15] as usize) < list.len() {
        let index = v[15] as usize;
        v[15] += 1;
        let candidate = list[index];
        let name = candidate[0];
        let software = name != 0 && flags & 2 != 0;
        if (name == 0 && v[11] != 0) || (v[19] < 29 && v[11] == 0 && software) {
            continue;
        }
        v[22] = candidate[2] as i64;
        return Some(candidate);
    }
    None
}
pub(crate) fn round_result(v: &mut [i64; 26], success: bool) -> i32 {
    if !success {
        return 0;
    }
    v[24] = 1;
    (v[16] > 0 && v[22] == 0) as i32
}
pub(crate) fn name_flags(name: &[u16]) -> i32 {
    let starts = |prefix: &[u8]| {
        name.iter()
            .take(prefix.len())
            .copied()
            .eq(prefix.iter().copied().map(u16::from))
    };
    (starts(b"c2.qti.") || starts(b"omx.qcom.")) as i32
}
pub(crate) fn configure_event(v: &mut [i64], event: i32, a: i32, flags: i32) -> i32 {
    match event {
        0 => {
            v[11] = 0;
            0
        } // new configure pass
        1 => {
            v[1] = a as i64;
            0
        }
        2 => {
            // runtime private-parameter rejection
            if v[5] != 0 && v[7] == 0 {
                v[7] = 1;
                1
            } else {
                0
            }
        }
        3 => {
            let previous = v[0] as i32;
            v[0] = 0;
            previous
        }
        7 => {
            v[11] = a as i64;
            0
        }
        8 => {
            // facts about the codec which configure/start actually accepted
            v[5] = (flags & 1 != 0) as i64;
            0
        }
        9 => {
            v[12] = super::probe(0, v[12], true).interval_ms;
            0
        }
        12 => (v[1] > 0 && flags & 1 != 0 && v[25] == 0) as i32, // codec failure before first rendered frame
        13 => {
            v[1] = 0;
            v[5] = 0;
            0
        }
        17 => {
            v[25] = 1;
            0
        }
        18 => {
            v[25] = 0;
            0
        }
        19 => {
            if flags & 1 != 0 {
                v[7] = 1;
                1
            } else {
                0
            }
        }
        _ => unreachable!(),
    }
}
pub(crate) fn operating_rate(stream_type: i32, labelled: bool, frame_rate: i32) -> i32 {
    if stream_type == 110 && !labelled && frame_rate > 0 {
        frame_rate
    } else {
        0
    }
}

pub(crate) fn worker_wait(drains: bool, last: i64, now: i64) -> i64 {
    if drains && last != 0 && now.wrapping_sub(last) < 500_000_000 {
        5
    } else {
        50
    }
}

pub(crate) fn prefers_software(sdk: i32, hevc: bool, requested: bool) -> bool {
    sdk >= 29 && hevc && requested
}

pub(crate) fn default_decoder(
    decoders: &[super::DecoderCapabilities],
    software: bool,
    hardware_failed: bool,
) -> i32 {
    if software {
        if let Some(index) = decoders.iter().position(|decoder| decoder.software) {
            return index as i32;
        }
    }
    if hardware_failed {
        -1
    } else {
        super::select_decoder(decoders, false)
    }
}

pub(crate) enum SoftwareOutcome {
    Keep,
    ResetProbeInterval,
    ProbeHardware,
}

pub(crate) fn software_outcome(
    v: &mut [i64; 26],
    hardware: bool,
    software: bool,
    preferred: bool,
    same_hardware: bool,
) -> SoftwareOutcome {
    if !hardware || !software || preferred {
        if hardware && same_hardware {
            v[12] = 2_000;
            SoftwareOutcome::ResetProbeInterval
        } else {
            SoftwareOutcome::Keep
        }
    } else {
        SoftwareOutcome::ProbeHardware
    }
}

pub(crate) fn configuration_create(rate: i32, vendor_refused: bool) -> [i64; 26] {
    let mut v = [0; 26];
    v[0] = rate as i64;
    v[7] = vendor_refused as i64;
    v[12] = 2_000;
    v
}

pub(crate) fn configuration_begin(v: &mut [i64; 26], rate: i32, flags: i32, sdk: i32) {
    configure_event(v, 0, 0, 0);
    v[15..25].copy_from_slice(&[0, rate as i64, flags as i64, 0, sdk as i64, 0, 0, 0, 0, 0]);
}

pub(crate) fn configuration_query(v: &[i64; 26], field: i32) -> Option<i64> {
    match field {
        0 | 1 | 5 | 7 | 11 | 12 | 22 => Some(v[field as usize]),
        _ => None,
    }
}

pub(crate) fn format_flags(
    v: &[i64; 26],
    tuned: bool,
    vendor_requested: bool,
    sdk: i32,
    advertised_low_latency: bool,
    name_flags: i32,
) -> i32 {
    let low = tuned && sdk >= 30 && advertised_low_latency;
    let vendor = tuned && vendor_requested && v[7] == 0 && name_flags & 1 != 0;
    (low as i32) | ((vendor as i32) << 1)
}

#[cfg(test)]
mod contracts {
    use super::*;

    #[test]
    fn attempts_keep_rate_first_and_software_last() {
        assert_eq!(
            attempts(30, true),
            [[0, 1, 30], [0, 1, 0], [0, 0, 0], [1, 0, 0]]
        );
        assert_eq!(attempts(-1, false), [[0, 1, 0], [0, 0, 0]]);
    }

    #[test]
    fn round_advances_after_failures_and_commits_only_success() {
        let mut v = [0; 26];
        v[16] = 60;
        v[17] = 3;
        v[19] = 28;
        assert_eq!(round_next(&mut v), Some([0, 1, 60]));
        assert_eq!(round_result(&mut v, false), 0);
        v[11] = 1; // hardware creation exhausted its retries
        assert_eq!(round_next(&mut v), Some([1, 0, 0]));
        assert_eq!(round_result(&mut v, true), 1);
        assert_eq!(round_next(&mut v), None);
    }

    #[test]
    fn active_degradation_notifies_vendor_rejection_once() {
        let mut v = [0; 26];
        v[0] = 60;
        v[12] = 2_000;
        configure_event(&mut v, 8, 0, 1);
        assert_eq!(configure_event(&mut v, 2, 0, 0), 1);
        assert_eq!(configure_event(&mut v, 2, 0, 0), 0);
        assert_eq!(configure_event(&mut v, 3, 0, 0), 60);
        assert_eq!(v[0], 0);
        configure_event(&mut v, 1, 30, 0);
        assert_eq!(configure_event(&mut v, 12, 0, 1), 1);
        configure_event(&mut v, 17, 0, 0);
        assert_eq!(configure_event(&mut v, 12, 0, 1), 0);
        configure_event(&mut v, 18, 0, 0);
        assert_eq!(configure_event(&mut v, 12, 0, 1), 1);
        assert_eq!(configure_event(&mut v, 19, 0, 0), 0);
        assert_eq!(configure_event(&mut v, 19, 0, 1), 1);
        for expected in [4_000, 8_000, 16_000, 30_000, 30_000] {
            configure_event(&mut v, 9, 0, 0);
            assert_eq!(v[12], expected);
        }
        assert_eq!(
            name_flags(
                &"omx.qcom.video.decoder.avc"
                    .encode_utf16()
                    .collect::<Vec<_>>()
            ),
            1
        );
    }
}
