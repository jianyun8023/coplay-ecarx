//! Decoder choice and retry/probe policy. The host enumerates codecs and performs create/sleep.
pub(crate) mod configuration;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct DecoderCapabilities {
    pub(crate) software: bool,
    pub(crate) alias: bool,
}

#[derive(Debug, PartialEq, Eq)]
pub(crate) struct ProbePlan {
    pub(crate) deadline_ns: i64,
    pub(crate) interval_ms: i64,
}

pub(crate) fn select_decoder(decoders: &[DecoderCapabilities], software: bool) -> i32 {
    decoders
        .iter()
        .position(|decoder| !decoder.alias && decoder.software == software)
        .map_or(-1, |index| index as i32)
}

pub(crate) fn probe(now: i64, interval: i64, failed: bool) -> ProbePlan {
    let next = if failed {
        interval.wrapping_mul(2).min(30_000)
    } else {
        interval
    };
    ProbePlan {
        deadline_ns: now.wrapping_add(next.wrapping_mul(1_000_000)),
        interval_ms: next,
    }
}

pub(crate) fn software_name(units: &[u16]) -> bool {
    // The String adapter supplies Java's one-Char upper/lower fold, including API 28 Unicode.
    units.starts_with(&(*b"omx.google.").map(u16::from))
        || units.starts_with(&(*b"c2.android.").map(u16::from))
}

pub(crate) fn probe_due(due: i64, now: i64) -> bool {
    now >= due
}

pub(crate) fn retry_attempt(value: i64, count: i32) -> i32 {
    let attempt = value as i32;
    if attempt >= count {
        0
    } else {
        attempt.wrapping_add(1)
    }
}

pub(crate) fn retry_commit(value: &mut i64) -> i32 {
    let attempt = *value as i32;
    *value = attempt.wrapping_add(1) as i64;
    attempt
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn codec_order_excludes_aliases_and_probe_preserves_bounds_and_wrapping_clock() {
        let decoders = [
            DecoderCapabilities {
                software: false,
                alias: true,
            },
            DecoderCapabilities {
                software: true,
                alias: false,
            },
            DecoderCapabilities {
                software: false,
                alias: false,
            },
            DecoderCapabilities {
                software: true,
                alias: false,
            },
        ];
        assert_eq!(select_decoder(&decoders, false), 2);
        assert_eq!(select_decoder(&decoders, true), 1);
        let aliases = [
            DecoderCapabilities {
                software: false,
                alias: true,
            },
            DecoderCapabilities {
                software: true,
                alias: true,
            },
        ];
        assert_eq!(select_decoder(&aliases, false), -1);
        assert_eq!(select_decoder(&aliases, true), -1);
        assert_eq!(select_decoder(&[], false), -1);
        // The preferred default keeps its existing software-alias exception.
        assert_eq!(configuration::default_decoder(&aliases, true, true), 1);
        assert_eq!(configuration::default_decoder(&decoders, false, true), -1);
        assert_eq!(configuration::default_decoder(&decoders, false, false), 2);
        assert_eq!(
            probe(5, 2000, true),
            ProbePlan {
                deadline_ns: 4_000_000_005,
                interval_ms: 4000,
            }
        );
        assert_eq!(
            probe(5, 30000, true),
            ProbePlan {
                deadline_ns: 30_000_000_005,
                interval_ms: 30000,
            }
        );
        assert_eq!(probe(i64::MAX, 1, false).deadline_ns, i64::MIN + 999_999);
    }
}
