//! Screen configuration layout and codec parameter-set parsing.

pub(crate) fn config(payload: &[u8]) -> [i32; 2] {
    if payload.len() >= 8 {
        for index in 4..=payload.len() - 4 {
            let codec = match &payload[index..index + 4] {
                b"avcC" => 0,
                b"hvcC" => 1,
                _ => continue,
            };
            return [codec, (index + 4) as i32];
        }
    }
    let avc = payload.len() >= 9
        && payload[5] & 0x1f != 0
        && 8 + u16::from_be_bytes([payload[6], payload[7]]) as usize <= payload.len()
        && payload[8] & 0x1f == 7;
    [if avc { 0 } else { 1 }, 0]
}

fn parameter_sets(source: &[u8], mut cursor: usize, count: usize) -> Vec<Vec<u8>> {
    let mut sets = Vec::new();
    for _ in 0..count {
        if cursor + 2 > source.len() {
            break;
        }
        let len = u16::from_be_bytes([source[cursor], source[cursor + 1]]) as usize;
        cursor += 2;
        if cursor + len > source.len() {
            break;
        }
        sets.push(source[cursor..cursor + len].to_vec());
        cursor += len;
    }
    sets
}
pub(crate) fn avc_parameter_sets(source: &[u8]) -> [Vec<u8>; 2] {
    if source.len() < 7 {
        return [Vec::new(), Vec::new()];
    }
    let sps = parameter_sets(source, 6, (source[5] & 31) as usize);
    // Preserve the SDK adapter's partial-record behavior: only complete SPS entries advance this cursor.
    let cursor = 6 + sps.iter().map(|s| s.len() + 2).sum::<usize>();
    if cursor >= source.len() {
        return [Vec::new(), Vec::new()];
    }
    let pps = parameter_sets(source, cursor + 1, source[cursor] as usize);
    [
        sps.into_iter().next().unwrap_or_default(),
        pps.into_iter().next().unwrap_or_default(),
    ]
}
pub(crate) fn hevc_csd(source: &[u8]) -> Vec<u8> {
    if source.len() < 23 || source[0] != 1 {
        return Vec::new();
    }
    let mut cursor = 23;
    let mut out = Vec::new();
    for _ in 0..source[22] {
        if cursor + 3 > source.len() {
            return Vec::new();
        }
        let count = u16::from_be_bytes([source[cursor + 1], source[cursor + 2]]);
        cursor += 3;
        for _ in 0..count {
            if cursor + 2 > source.len() {
                return Vec::new();
            }
            let len = u16::from_be_bytes([source[cursor], source[cursor + 1]]) as usize;
            cursor += 2;
            if cursor + len > source.len() {
                return Vec::new();
            }
            out.extend_from_slice(&[0, 0, 0, 1]);
            out.extend_from_slice(&source[cursor..cursor + len]);
            cursor += len;
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn config_offsets_keep_raw_identity_and_first_fourcc_order() {
        assert_eq!(config(&[]), [1, 0]);
        assert_eq!(config(&[1, 100, 0, 31, 255, 225, 0, 1, 103]), [0, 0]);
        assert_eq!(config(b"1234avcC"), [0, 8]);
        assert_eq!(config(b"1234hvcCdataavcC"), [1, 8]);
        assert_eq!(config(b"avcC"), [1, 0]);
        assert_eq!(config(&[1, 100, 0, 31, 255, 225, 1, 0, 103]), [1, 0]);
    }
    #[test]
    fn avcc_preserves_complete_prefix_and_hevcc_rejects_partial_arrays() {
        assert_eq!(
            avc_parameter_sets(&[1, 0, 0, 0, 0, 1, 0, 2, 0x67, 1, 1, 0, 1, 0x68]),
            [vec![0x67, 1], vec![0x68]]
        );
        assert_eq!(
            avc_parameter_sets(&[1, 0, 0, 0, 0, 1, 0, 2, 0x67, 1]),
            [vec![], vec![]]
        );
        let mut h = vec![0; 23];
        h[0] = 1;
        h[22] = 1;
        h.extend([32, 0, 2, 0, 2, 0x40, 1, 0, 0]);
        assert_eq!(hevc_csd(&h), [0, 0, 0, 1, 0x40, 1, 0, 0, 0, 1]);
        h.pop();
        assert!(hevc_csd(&h).is_empty());
    }
}
