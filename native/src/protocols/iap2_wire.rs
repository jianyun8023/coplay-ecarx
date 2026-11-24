//! Big-endian scalars and NUL/list layout. Platform UTF-8 conversion remains at the string boundary.

pub(crate) fn width(kind: i32) -> Option<usize> {
    match kind {
        0 | 1 | 7 | 8 => Some(1),
        2 | 3 => Some(2),
        4 | 5 => Some(4),
        6 => Some(8),
        _ => None,
    }
}

pub fn encode_scalar(kind: i32, value: i64) -> Result<Vec<u8>, &'static str> {
    let valid = match kind {
        0 => (0..=255).contains(&value),
        1 => (-128..=127).contains(&value),
        2 => (0..=65535).contains(&value),
        3 => (-32768..=32767).contains(&value),
        4 => (0..=0xffff_ffff).contains(&value),
        5 => (i32::MIN as i64..=i32::MAX as i64).contains(&value),
        6 => value >= 0,
        _ => return Err("Unknown iAP2 scalar kind"),
    };
    if !valid {
        return Err(match kind {
            0 => "u8 value must be in 0..255",
            1 => "i8 value must be in -128..127",
            2 => "u16 value must be in 0..65535",
            3 => "i16 value must be in -32768..32767",
            4 => "u32 value must be in 0..4294967295",
            5 => "i32 value must fit in 32 bits",
            _ => "u64 value must be non-negative in this API",
        });
    }
    let bytes = value.to_be_bytes();
    Ok(bytes[8 - width(kind).unwrap()..].to_vec())
}

pub(crate) fn read_scalar(kind: i32, bytes: &[u8]) -> i64 {
    let value = bytes.iter().fold(0u64, |a, b| (a << 8) | *b as u64);
    match kind {
        1 => value as i8 as i64,
        3 => value as i16 as i64,
        5 => value as i32 as i64,
        7 => (value != 0) as i64,
        8 => (value == 1) as i64,
        _ => value as i64,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn scalar_signed_boundaries_unsigned_reads_and_boolean_modes_match_wire_contract() {
        assert_eq!(encode_scalar(1, -128).unwrap(), [128]);
        assert_eq!(encode_scalar(3, -32768).unwrap(), [128, 0]);
        assert_eq!(encode_scalar(4, 0xffff_ffff).unwrap(), [255; 4]);
        assert_eq!(encode_scalar(0, 256), Err("u8 value must be in 0..255"));
        assert_eq!(
            encode_scalar(6, -1),
            Err("u64 value must be non-negative in this API")
        );
        assert_eq!(read_scalar(3, &[128, 0]), -32768);
        assert_eq!(read_scalar(6, &[255; 8]), -1);
        assert_eq!(read_scalar(7, &[2]), 1);
        assert_eq!(read_scalar(8, &[2]), 0);
    }
}
