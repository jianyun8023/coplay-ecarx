// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

use std::collections::HashMap;

pub(super) fn decode(mut wire: &[u8]) -> HashMap<u8, Vec<u8>> {
    let mut fields = HashMap::<u8, Vec<u8>>::new();
    let mut continuation = None;
    while let Some((&[kind, count], payload)) = wire.split_first_chunk::<2>() {
        let Some((fragment, rest)) = payload.split_at_checked(usize::from(count)) else {
            break;
        };
        let value = fields.entry(kind).or_default();
        if continuation != Some(kind) {
            value.clear();
        }
        value.extend_from_slice(fragment);
        continuation = (count == u8::MAX).then_some(kind);
        wire = rest;
    }
    fields
}

pub(super) fn encode(items: &[(u8, &[u8])]) -> Vec<u8> {
    let mut wire = Vec::new();
    let mut previous = None;
    for &(kind, value) in items {
        if previous == Some(kind) {
            wire.extend_from_slice(&[u8::MAX, 0]);
        }
        if value.is_empty() {
            wire.extend_from_slice(&[kind, 0]);
        } else {
            for fragment in value.chunks(usize::from(u8::MAX)) {
                wire.extend_from_slice(&[kind, fragment.len() as u8]);
                wire.extend_from_slice(fragment);
            }
        }
        previous = Some(kind);
    }
    wire
}
