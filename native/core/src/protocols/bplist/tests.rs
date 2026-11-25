// SPDX-License-Identifier: GPL-3.0-only
// Tests extracted from native/src/protocols/bplist/mod.rs at CoPlay revision
// b21705f04ec5eac64d48eed5ab7d2a858d084c15.
// Based on LIVI by Lasse Heitgres (https://github.com/f-io/LIVI).
// Golden-vector data from 6ac88bab7351a39b0cffac20c5dcf92ca848319b, GPL-3.0-or-later.

use super::*;

#[test]
fn jvm_int32_values_keep_the_existing_integer_and_negative_real_wire_encoding() {
    for value in [0, 255, 65536, i32::MAX] {
        assert_eq!(
            encode(&Value::Int32(value)),
            encode(&Value::Int(value as u64))
        );
    }
    for value in [-1, i32::MIN] {
        assert_eq!(
            encode(&Value::Int32(value)),
            encode(&Value::Double(f64::from(value)))
        );
    }
}

fn text(value: &str) -> Value {
    Value::String(value.encode_utf16().collect())
}

fn plist(objects: &[Vec<u8>]) -> Vec<u8> {
    let mut out = b"bplist00".to_vec();
    let mut offsets = Vec::new();
    for object in objects {
        offsets.push(out.len() as u32);
        out.extend(object);
    }
    let table = out.len();
    for offset in offsets {
        out.extend(offset.to_be_bytes());
    }
    let mut trailer = [0; 32];
    trailer[6] = 4;
    trailer[7] = 1;
    trailer[8..16].copy_from_slice(&(objects.len() as u64).to_be_bytes());
    trailer[24..32].copy_from_slice(&(table as u64).to_be_bytes());
    out.extend(trailer);
    out
}

fn counted(marker: u8, count: u32, payload: &[u8]) -> Vec<u8> {
    [
        vec![marker, 0x12],
        count.to_be_bytes().to_vec(),
        payload.to_vec(),
    ]
    .concat()
}

#[test]
fn reference_wire_vector_matches() {
    // LIVI ts_vectors.json at 6ac88bab7351a39b0cffac20c5dcf92ca848319b:
    // shared wire fixture only; implementation follows this project's Kotlin contract.
    let entries = vec![
        ("type", text("hidSendReport")),
        ("uuid", text("2a2a2a2a")),
        ("hidReport", Value::Data(vec![0, 1, 2, 3])),
        ("n0", Value::Int(0)),
        ("n255", Value::Int(255)),
        ("n256", Value::Int(256)),
        ("n65536", Value::Int(65536)),
        ("big", Value::Int(1 << 40)),
        ("neg", Value::Double(-1.0)),
        ("frac", Value::Double(0.5)),
        ("t", Value::Bool(true)),
        ("f", Value::Bool(false)),
        ("uni", text("Bülli")),
        (
            "list",
            Value::Array(vec![
                Value::Int(1),
                text("two"),
                Value::Array(vec![Value::Int(3)]),
            ]),
        ),
        ("empty", Value::Dict(vec![])),
        ("long", text(&"x".repeat(20))),
        ("many", Value::Array((0..20).map(Value::Int).collect())),
    ];
    let root = Value::Dict(
        entries
            .into_iter()
            .map(|(key, value)| (key.encode_utf16().collect(), value))
            .collect(),
    );
    let bytes = encode(&root).unwrap();
    assert_eq!(bytes.len(), 458);
    let sha = ring::digest::digest(&ring::digest::SHA256, &bytes)
        .as_ref()
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect::<String>();
    assert_eq!(
        sha,
        "b4e3e93557bb97d6207978c92e3a52f533a60cd3f0e9034a4253c080b83e872a"
    );
    assert_eq!(decode(&bytes), Ok(root));
}

#[test]
fn unsigned_integer_widths_are_zero_padded_and_keep_all_64_bits() {
    for (value, body) in [
        (65536, vec![0x12, 0, 1, 0, 0]),
        (1 << 40, vec![0x13, 0, 0, 1, 0, 0, 0, 0, 0]),
        (1 << 63, vec![0x13, 0x80, 0, 0, 0, 0, 0, 0, 0]),
        (
            u64::MAX,
            vec![0x13, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff],
        ),
    ] {
        let bytes = encode(&Value::Int(value)).unwrap();
        assert_eq!(&bytes[8..8 + body.len()], body);
        assert_eq!(decode(&bytes), Ok(Value::Int(value)));
    }
}

#[test]
fn null_uid_set_and_real_widths_keep_the_existing_decoded_types() {
    assert_eq!(decode(&plist(&[vec![0]])), Ok(Value::Null));
    assert_eq!(
        decode(&plist(&[vec![0x82, 0x80, 0, 1]])),
        Ok(Value::Int(0x80_0001))
    );
    assert_eq!(
        decode(&plist(&[vec![0xc2, 1, 1], vec![9]])),
        Ok(Value::Array(vec![Value::Bool(true), Value::Bool(true)]))
    );
    assert_eq!(
        decode(&plist(&[
            [vec![0x22], 1.25f32.to_be_bytes().to_vec()].concat()
        ])),
        Ok(Value::Float(1.25))
    );
    assert_eq!(
        decode(&plist(&[
            [vec![0x23], (-1.25f64).to_be_bytes().to_vec()].concat()
        ])),
        Ok(Value::Double(-1.25))
    );
    assert_eq!(
        decode(&encode(&Value::Float(1.25)).unwrap()),
        Ok(Value::Double(1.25))
    );
}

#[test]
fn dates_use_java_rounding_including_half_ties_nan_and_overflow() {
    for (value, expected) in [
        (0.49999999999999994, 0),
        (0.5, 1),
        (-0.5, 0),
        (-1.5, -1),
        (f64::NAN, 0),
        (f64::INFINITY, i64::MAX),
        (f64::NEG_INFINITY, i64::MIN),
        (4503599627370495.0, 4503599627370495),
    ] {
        assert_eq!(java_round(value), expected);
    }
    for nibble in 0..16 {
        let bytes = plist(&[[vec![0x30 | nibble], 0f64.to_be_bytes().to_vec()].concat()]);
        assert_eq!(decode(&bytes), Ok(Value::Date(978_307_200_000)));
    }
}

#[test]
fn text_keeps_nul_surrogate_pairs_bom_and_raw_malformed_utf16_for_the_jvm_boundary() {
    for value in ["a\0b", "Bülli😀", "\u{feff}a"] {
        let value = text(value);
        assert_eq!(decode(&encode(&value).unwrap()), Ok(value));
    }
    assert_eq!(
        decode(&plist(&[vec![0x53, 0, 0x80, 0xff]])),
        Ok(Value::String(vec![0, 0xfffd, 0xfffd]))
    );
    assert_eq!(
        decode(&plist(&[vec![0x62, 0xd8, 0, 0, 65]])),
        Ok(Value::String(vec![0xd800, 65]))
    );
}

#[test]
fn container_reference_and_offset_widths_match_the_old_layout() {
    for (count, ref_size) in [(254, 1), (255, 2), (65535, 4)] {
        let bytes = encode(&Value::Array((0..count).map(|_| Value::Int(0)).collect())).unwrap();
        assert_eq!(bytes[bytes.len() - 25], ref_size);
        assert_eq!(
            decode(&bytes).unwrap(),
            Value::Array((0..count).map(|_| Value::Int(0)).collect())
        );
    }
    let bytes = encode(&Value::Data(vec![7; 500_000])).unwrap();
    assert_eq!(bytes[bytes.len() - 26], 4);
    assert_eq!(decode(&bytes), Ok(Value::Data(vec![7; 500_000])));
}

#[test]
fn rejects_bad_headers_wide_numbers_and_non_string_keys() {
    assert_eq!(decode(b"short"), Err("bplist: too short".into()));
    for (object, message) in [
        (vec![0x1f], "integer wider than 8 bytes"),
        (vec![0x8f], "uid wider than 8 bytes"),
        (vec![0xaf, 0x1f], "count wider than 8 bytes"),
        (vec![0x21], "unsupported real size 2"),
        (vec![0x0a], "unsupported primitive 0x010"),
    ] {
        assert_eq!(decode(&plist(&[object])), Err(format!("bplist: {message}")));
    }
    assert_eq!(
        decode(&plist(&[vec![0xd1, 1, 2], vec![9], vec![8]])),
        Err("bplist: dictionary key is not a string".into())
    );
    let mut bytes = plist(&[vec![9]]);
    let end = bytes.len();
    bytes[end - 24..end - 16].copy_from_slice(&u64::MAX.to_be_bytes());
    assert_eq!(decode(&bytes), Err("bplist: bad object count".into()));
}

#[test]
fn decoder_accepts_depth_32_and_rejects_depth_33_and_cycles() {
    for depth in [32, 33] {
        let mut root = Value::Bool(true);
        for _ in 0..depth {
            root = Value::Array(vec![root]);
        }
        let result = decode(&encode(&root).unwrap());
        if depth == 32 {
            assert_eq!(result, Ok(root));
        } else {
            assert_eq!(result, Err("bplist: nested too deep".into()));
        }
    }
    assert_eq!(
        decode(&plist(&[vec![0xa1, 0]])),
        Err("bplist: nested too deep".into())
    );
}

#[test]
fn decoder_rejects_exponential_expansion_and_caps_total_object_reads() {
    let mut objects: Vec<_> = (0..30).map(|i| vec![0xa2, i + 1, i + 1]).collect();
    objects.push(vec![9]);
    assert_eq!(
        decode(&plist(&objects)),
        Err("bplist: expands to more objects than its size allows".into())
    );
    let root = counted(0xaf, 100_000, &vec![1; 100_000]);
    assert_eq!(
        decode(&plist(&[root, vec![0xa0]])),
        Err("bplist: expands to more objects than its size allows".into())
    );
    let root = counted(0xaf, 1_000_000, &vec![0; 1_000_000]);
    assert_eq!(
        decode(&plist(&[root])),
        Err("bplist: nested too deep".into())
    );
}

#[test]
fn decoder_payload_budget_rejects_shared_blobs_but_exempts_small_strings() {
    let root = counted(0xaf, 20_000, &vec![1; 20_000]);
    let blob = counted(0x4f, 200_000, &vec![7; 200_000]);
    assert_eq!(
        decode(&plist(&[root, blob])),
        Err("bplist: shared data is read more often than its size allows".into())
    );
    let root = counted(0xaf, 1000, &vec![1; 1000]);
    let string = [vec![0x5f, 0x10, 20], vec![b'x'; 20]].concat();
    assert_eq!(
        decode(&plist(&[root, string])),
        Ok(Value::Array(
            (0..1000).map(|_| text(&"x".repeat(20))).collect()
        ))
    );
    let bytes = encode(&Value::Data(vec![0; 4 * 1024 * 1024 + 1])).unwrap();
    assert_eq!(
        decode(&bytes),
        Err("bplist: shared data is read more often than its size allows".into())
    );
}

#[test]
fn malformed_wire_mutations_return_results_without_panicking() {
    let valid = encode(&Value::Array(vec![
        text("x"),
        Value::Int(65536),
        Value::Data(vec![1; 100]),
    ]))
    .unwrap();
    for index in 0..valid.len() {
        for byte in [0, 1, 8, 15, 31, 127, 128, 255] {
            let mut bytes = valid.clone();
            bytes[index] = byte;
            let _ = decode(&bytes);
        }
    }
    for marker in 0..=255 {
        let _ = decode(&plist(&[vec![marker]]));
    }
}
