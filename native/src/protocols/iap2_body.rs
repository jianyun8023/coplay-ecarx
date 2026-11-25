//! iAP2 CSM body parameter framing (Kotlin's old `Iap2ParameterList.encode/parse`).
//! Parameters are `u16 total-length | u16 id | payload`; order and repeated ids are preserved.
//! Schema rules execute here; Kotlin retains the builder/reader API and descriptive metadata.

const HEADER_BYTES: usize = 4;
const MAX_PARAM_BYTES: usize = 0xffff;
const MAX_FRAME_BYTES: usize = 0xffff;
const MAX_BODY_BYTES: usize = MAX_FRAME_BYTES - 6;

pub fn encode_parameter_list(parameters: &[(u16, Vec<u8>)]) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    for (id, payload) in parameters {
        if payload.len() > MAX_PARAM_BYTES - HEADER_BYTES {
            return Err(format!(
                "CSM parameter payload exceeds {} bytes",
                MAX_PARAM_BYTES - HEADER_BYTES
            ));
        }
        let total = payload.len() + HEADER_BYTES;
        if out.len() + total > MAX_BODY_BYTES {
            return Err(format!(
                "Encoded CSM parameters exceed the {MAX_BODY_BYTES}-byte message body limit"
            ));
        }
        out.extend_from_slice(&(total as u16).to_be_bytes());
        out.extend_from_slice(&id.to_be_bytes());
        out.extend_from_slice(payload);
    }
    Ok(out)
}

pub fn parse_parameter_list(encoded: &[u8]) -> Result<Vec<(u16, Vec<u8>)>, String> {
    let mut parameters = Vec::new();
    let mut offset = 0;
    while offset < encoded.len() {
        if encoded.len() - offset < HEADER_BYTES {
            return Err("Truncated CSM parameter header".into());
        }
        let length = u16::from_be_bytes([encoded[offset], encoded[offset + 1]]) as usize;
        if length < HEADER_BYTES || length > encoded.len() - offset {
            return Err(format!("Invalid CSM parameter length {length}"));
        }
        let id = u16::from_be_bytes([encoded[offset + 2], encoded[offset + 3]]);
        parameters.push((id, encoded[offset + HEADER_BYTES..offset + length].to_vec()));
        offset += length;
    }
    Ok(parameters)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn order_and_repeated_ids_survive_a_round_trip() {
        let input = vec![(10u16, vec![1, 2, 3]), (7u16, vec![]), (10u16, vec![9])];
        let encoded = encode_parameter_list(&input).unwrap();
        assert_eq!(encoded[..6], [0, 7, 0, 10, 1, 2]);
        assert_eq!(parse_parameter_list(&encoded).unwrap(), input);
    }

    #[test]
    fn truncated_headers_and_bad_lengths_match_the_kotlin_messages() {
        assert_eq!(
            parse_parameter_list(&[0, 4, 0]),
            Err("Truncated CSM parameter header".into())
        );
        assert_eq!(
            parse_parameter_list(&[0, 3, 0, 1]),
            Err("Invalid CSM parameter length 3".into())
        );
        assert_eq!(
            parse_parameter_list(&[0, 9, 0, 1, 0]),
            Err("Invalid CSM parameter length 9".into())
        );
        assert_eq!(parse_parameter_list(&[]).unwrap(), Vec::new());
    }

    #[test]
    fn payload_and_body_limits_are_enforced() {
        let too_large = vec![(1u16, vec![0; MAX_PARAM_BYTES - HEADER_BYTES + 1])];
        assert!(encode_parameter_list(&too_large)
            .unwrap_err()
            .contains("CSM parameter payload exceeds"));
        // A single max-sized payload plus another cannot fit the body limit.
        let two = vec![(1u16, vec![0; 40_000]), (2u16, vec![0; 40_000])];
        assert!(encode_parameter_list(&two)
            .unwrap_err()
            .contains("message body limit"));
    }
}

/// One builder entry; `kind` is the existing iAP2 wire type number.
pub struct Field {
    pub id: i32,
    pub kind: i32,
}

pub struct FieldSpec {
    pub id: i32,
    /// None accepts any wire kind (the opaque descriptor).
    pub kind: Option<i32>,
    pub required: bool,
    pub repeated: bool,
}

#[derive(Debug, PartialEq, Eq)]
pub enum SchemaError {
    UnknownField { entry_index: usize },
    TypeMismatch { entry_index: usize },
    RepeatedField { entry_index: usize },
    MissingRequired { spec_index: usize },
}

/// The host formats its original UTF-16 field names using the named error index.
pub fn validate_builder(fields: &[Field], specs: &[FieldSpec]) -> Option<SchemaError> {
    use std::collections::HashMap;
    let mut by_id = HashMap::new();
    let mut counts = HashMap::<i32, usize>::new();
    for (index, spec) in specs.iter().enumerate() {
        by_id.insert(spec.id, index);
    }
    for field in fields {
        *counts.entry(field.id).or_default() += 1;
    }
    for (index, field) in fields.iter().enumerate() {
        let Some(&spec_index) = by_id.get(&field.id) else {
            return Some(SchemaError::UnknownField { entry_index: index });
        };
        let spec = &specs[spec_index];
        if spec.kind.is_some_and(|kind| kind != field.kind) {
            return Some(SchemaError::TypeMismatch { entry_index: index });
        }
        if !spec.repeated && counts[&field.id] > 1 {
            return Some(SchemaError::RepeatedField { entry_index: index });
        }
    }
    for (index, spec) in specs.iter().enumerate() {
        if spec.required && !counts.contains_key(&spec.id) {
            return Some(SchemaError::MissingRequired { spec_index: index });
        }
    }
    None
}

#[cfg(test)]
mod builder_contracts {
    use super::*;

    #[test]
    fn schema_uses_last_descriptor_and_preserves_entry_before_required_error_order() {
        let specs = [
            FieldSpec {
                id: 1,
                kind: Some(1),
                required: true,
                repeated: false,
            },
            FieldSpec {
                id: 2,
                kind: None,
                required: false,
                repeated: true,
            },
        ];
        assert_eq!(
            validate_builder(
                &[
                    Field { id: 2, kind: 11 },
                    Field { id: 2, kind: 4 },
                    Field { id: 1, kind: 1 }
                ],
                &specs
            ),
            None
        );
        assert_eq!(
            validate_builder(&[Field { id: 9, kind: 1 }], &specs),
            Some(SchemaError::UnknownField { entry_index: 0 })
        );
        assert_eq!(
            validate_builder(&[Field { id: 1, kind: 2 }], &specs),
            Some(SchemaError::TypeMismatch { entry_index: 0 })
        );
        assert_eq!(
            validate_builder(
                &[Field { id: 1, kind: 1 }, Field { id: 1, kind: 2 }],
                &specs
            ),
            Some(SchemaError::RepeatedField { entry_index: 0 })
        );
        assert_eq!(
            validate_builder(&[], &specs),
            Some(SchemaError::MissingRequired { spec_index: 0 })
        );
        assert_eq!(
            validate_builder(
                &[Field { id: 1, kind: 3 }],
                &[
                    FieldSpec {
                        id: 1,
                        kind: Some(1),
                        required: true,
                        repeated: false
                    },
                    FieldSpec {
                        id: 1,
                        kind: Some(3),
                        required: false,
                        repeated: true
                    }
                ]
            ),
            None
        );
    }
}
