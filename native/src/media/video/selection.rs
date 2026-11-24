//! Decoder choice and retry/probe policy. The host enumerates codecs and performs create/sleep.
pub(crate) mod configuration;

pub fn select_decoder(flags: &[i32], software: bool) -> i32 {
    flags
        .iter()
        .position(|flags| flags & 2 == 0 && (flags & 1 != 0) == software)
        .map_or(-1, |index| index as i32)
}

pub fn probe(now: i64, interval: i64, failed: bool) -> [i64; 2] {
    let next = if failed {
        interval.wrapping_mul(2).min(30_000)
    } else {
        interval
    };
    [now.wrapping_add(next.wrapping_mul(1_000_000)), next]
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
        assert_eq!(select_decoder(&[2, 1, 0, 1], false), 2);
        assert_eq!(select_decoder(&[2, 1, 0, 1], true), 1);
        assert_eq!(select_decoder(&[2, 3], false), -1);
        assert_eq!(probe(5, 2000, true), [4_000_000_005, 4000]);
        assert_eq!(probe(5, 30000, true), [30_000_000_005, 30000]);
        assert_eq!(probe(i64::MAX, 1, false)[0], i64::MIN + 999_999);
    }
}
