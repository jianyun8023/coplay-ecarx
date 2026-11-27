pub const FLAG_ANNEX_B: i32 = 1;
pub const FLAG_RANDOM_ACCESS_H264: i32 = 2;
pub const FLAG_RANDOM_ACCESS_H265: i32 = 4;

pub fn starts_with_start_code(bytes: &[u8]) -> bool {
    bytes.len() >= 4 && bytes[..4] == [0, 0, 0, 1]
}

pub fn to_annex_b_in_place(bytes: &mut [u8]) -> bool {
    starts_with_start_code(bytes) || prepare_annex_b(bytes).is_some()
}

pub fn prepare_annex_b(bytes: &mut [u8]) -> Option<i32> {
    if starts_with_start_code(bytes) {
        return Some(random_access_flags(bytes));
    }
    let mut offset = 0usize;
    let mut units = 0;
    let mut flags = 0;
    while offset + 4 <= bytes.len() {
        let length = u32::from_be_bytes([
            bytes[offset],
            bytes[offset + 1],
            bytes[offset + 2],
            bytes[offset + 3],
        ]) as usize;
        offset += 4;
        if length == 0 || length > i32::MAX as usize || length > bytes.len() - offset {
            return None;
        }
        flags |= nal_flags(&bytes[offset..offset + length]);
        offset += length;
        units += 1;
    }
    if units == 0 || offset != bytes.len() {
        return None;
    }
    offset = 0;
    while offset + 4 <= bytes.len() {
        let length = u32::from_be_bytes([
            bytes[offset],
            bytes[offset + 1],
            bytes[offset + 2],
            bytes[offset + 3],
        ]) as usize;
        bytes[offset..offset + 4].copy_from_slice(&[0, 0, 0, 1]);
        offset += 4 + length;
    }
    Some(flags)
}

fn nal_flags(bytes: &[u8]) -> i32 {
    let header = bytes[0];
    let mut flags = 0;
    if header & 31 == 5 {
        flags |= FLAG_RANDOM_ACCESS_H264;
    }
    if bytes.len() >= 2 && (16..=21).contains(&((header >> 1) & 63)) {
        flags |= FLAG_RANDOM_ACCESS_H265;
    }
    flags
}

pub fn random_access_flags(annex_b: &[u8]) -> i32 {
    let mut flags = 0;
    let mut cursor = 0usize;
    while cursor + 3 < annex_b.len() {
        let prefix = if annex_b[cursor] != 0 || annex_b[cursor + 1] != 0 {
            0
        } else if annex_b[cursor + 2] == 1 {
            3
        } else if annex_b[cursor + 2] == 0 && annex_b[cursor + 3] == 1 {
            4
        } else {
            0
        };
        if prefix > 0 && cursor + prefix < annex_b.len() {
            flags |= nal_flags(&annex_b[cursor + prefix..]);
            if flags == FLAG_RANDOM_ACCESS_H264 | FLAG_RANDOM_ACCESS_H265 {
                break;
            }
            cursor += prefix;
        } else {
            cursor += 1;
        }
    }
    flags
}

pub fn sender_nanos(header: &[u8]) -> i64 {
    if header.len() < 16 {
        return 0;
    }
    let raw = u64::from_le_bytes(header[8..16].try_into().unwrap());
    ((raw >> 32) as i64).wrapping_mul(1_000_000_000)
        + (((raw & 0xffff_ffff) * 1_000_000_000) >> 32) as i64
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn conversion_collects_flags_from_each_nal_header() {
        for header in [0x41, 0x65, 0x26, 0x28, 0x2a] {
            let mut frame = vec![0, 0, 0, 2, 0x09, 0x10, 0, 0, 0, 3, header, 1, 0xaf];
            let flags = prepare_annex_b(&mut frame).unwrap();
            assert_eq!(flags, random_access_flags(&frame));
            assert_eq!(prepare_annex_b(&mut frame), Some(flags));
        }
        let mut malformed = vec![0, 0, 0, 2, 0x65, 1, 0, 0, 0, 9, 0x26];
        let original = malformed.clone();
        assert_eq!(prepare_annex_b(&mut malformed), None);
        assert_eq!(malformed, original);
    }

    #[test]
    fn length_prefixed_units_become_annex_b() {
        let mut unit = vec![0, 0, 0, 2, 0x65, 0xaa, 0, 0, 0, 1, 0x41];
        assert!(to_annex_b_in_place(&mut unit));
        assert_eq!(unit, vec![0, 0, 0, 1, 0x65, 0xaa, 0, 0, 0, 1, 0x41]);
        assert_eq!(
            random_access_flags(&unit) & FLAG_RANDOM_ACCESS_H264,
            FLAG_RANDOM_ACCESS_H264
        );
    }

    #[test]
    fn a_broken_chain_is_left_alone() {
        let original = vec![0, 0, 0, 9, 0x65, 0xaa];
        let mut unit = original.clone();
        assert!(!to_annex_b_in_place(&mut unit));
        assert_eq!(unit, original);
        assert!(!to_annex_b_in_place(&mut [1, 2]));
        assert!(!to_annex_b_in_place(&mut [0, 0, 0, 0]));
    }

    #[test]
    fn hevc_irap_and_avc_non_idr() {
        assert_eq!(
            random_access_flags(&[0, 0, 0, 1, 0x26, 0x01, 0xaf]) & FLAG_RANDOM_ACCESS_H265,
            FLAG_RANDOM_ACCESS_H265
        );
        assert_eq!(
            random_access_flags(&[0, 0, 0, 1, 0x41, 0x9a]) & FLAG_RANDOM_ACCESS_H264,
            0
        );
    }

    #[test]
    fn sender_time_matches_the_kotlin_conversion() {
        let mut header = [0u8; 16];
        header[8..16].copy_from_slice(&((3u64 << 32) | 0x8000_0000).to_le_bytes());
        assert_eq!(sender_nanos(&header), 3_500_000_000);
    }
}
