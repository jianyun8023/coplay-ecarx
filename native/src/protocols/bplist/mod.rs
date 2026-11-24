// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

//! The bplist00 object table, including the limits used on received control messages.
pub(crate) mod jni;
#[cfg(test)]
mod tests;

pub const MAX_ENCODE_DEPTH: usize = 128;
pub const ENCODE_DEPTH_ERROR: &str = "bplist: nested too deep to encode";

#[derive(Clone, Debug, PartialEq)]
pub enum Value {
    Null,
    Bool(bool),
    Int(u64),
    Int32(i32),
    Float(f32),
    Double(f64),
    Date(i64),
    String(Vec<u16>),
    Data(Vec<u8>),
    Array(Vec<Value>),
    Dict(Vec<(Vec<u16>, Value)>),
}

fn integer_width(n: u64) -> usize {
    match n {
        0..=0xff => 1,
        0x100..=0xffff => 2,
        0x10000..=0xffff_ffff => 4,
        _ => 8,
    }
}

fn integer(out: &mut Vec<u8>, n: u64) {
    let width = integer_width(n);
    out.push(0x10 | width.trailing_zeros() as u8);
    out.extend_from_slice(&n.to_be_bytes()[8 - width..]);
}

fn count_marker(out: &mut Vec<u8>, kind: u8, count: usize) {
    out.push(kind | count.min(15) as u8);
    if count >= 15 {
        integer(out, count as u64);
    }
}

fn text(out: &mut Vec<u8>, units: &[u16]) {
    if units.iter().all(|&unit| unit < 128) {
        count_marker(out, 0x50, units.len());
        out.extend(units.iter().map(|&unit| unit as u8));
    } else {
        count_marker(out, 0x60, units.len());
        out.extend(units.iter().flat_map(|unit| unit.to_be_bytes()));
    }
}

fn object_count(value: &Value) -> usize {
    1 + match value {
        Value::Array(items) => items.iter().map(object_count).sum(),
        Value::Dict(entries) => {
            entries.len() + entries.iter().map(|(_, v)| object_count(v)).sum::<usize>()
        }
        _ => 0,
    }
}

struct Writer {
    bytes: Vec<u8>,
    offsets: Vec<usize>,
    reference_size: usize,
}

impl Writer {
    // Reserve the reference slots in the container body. Its children follow in
    // object order, so their indexes become known as each one is emitted.
    fn slots(&mut self, kind: u8, count: usize, groups: usize) -> usize {
        count_marker(&mut self.bytes, kind, count);
        let start = self.bytes.len();
        self.bytes
            .resize(start + count * groups * self.reference_size, 0);
        start
    }

    fn reference(&mut self, slot: &mut usize) {
        let end = *slot + self.reference_size;
        self.bytes[*slot..end]
            .copy_from_slice(&(self.offsets.len() as u64).to_be_bytes()[8 - self.reference_size..]);
        *slot = end;
    }

    fn object(&mut self, value: &Value) -> Result<(), String> {
        self.offsets.push(self.bytes.len());
        match value {
            Value::Null => return Err("bplist: unsupported value null".into()),
            Value::Date(_) => return Err("bplist: unsupported value Date".into()),
            Value::Bool(b) => self.bytes.push(0x08 + u8::from(*b)),
            Value::Int(n) => integer(&mut self.bytes, *n),
            Value::Int32(n) if *n >= 0 => integer(&mut self.bytes, *n as u64),
            Value::Int32(_) | Value::Float(_) | Value::Double(_) => {
                let number = match value {
                    Value::Int32(n) => f64::from(*n),
                    Value::Float(n) => f64::from(*n),
                    Value::Double(n) => *n,
                    _ => unreachable!(),
                };
                self.bytes.push(0x23);
                self.bytes.extend_from_slice(&number.to_be_bytes());
            }
            Value::String(units) => text(&mut self.bytes, units),
            Value::Data(data) => {
                count_marker(&mut self.bytes, 0x40, data.len());
                self.bytes.extend_from_slice(data);
            }
            Value::Array(items) => {
                let mut slot = self.slots(0xa0, items.len(), 1);
                for item in items {
                    self.reference(&mut slot);
                    self.object(item)?;
                }
            }
            Value::Dict(entries) => {
                let mut slot = self.slots(0xd0, entries.len(), 2);
                for (key, _) in entries {
                    self.reference(&mut slot);
                    self.offsets.push(self.bytes.len());
                    text(&mut self.bytes, key);
                }
                for (_, item) in entries {
                    self.reference(&mut slot);
                    self.object(item)?;
                }
            }
        }
        Ok(())
    }
}

pub fn encode(root: &Value) -> Result<Vec<u8>, String> {
    let count = object_count(root);
    let mut writer = Writer {
        bytes: b"bplist00".to_vec(),
        offsets: Vec::with_capacity(count),
        reference_size: integer_width(count as u64).min(4),
    };
    writer.object(root)?;
    let table = writer.bytes.len() as u64;
    let offset_size = integer_width(table).min(4);
    for offset in writer.offsets {
        writer
            .bytes
            .extend_from_slice(&(offset as u64).to_be_bytes()[8 - offset_size..]);
    }
    writer.bytes.extend_from_slice(&[
        0,
        0,
        0,
        0,
        0,
        0,
        offset_size as u8,
        writer.reference_size as u8,
    ]);
    for field in [count as u64, 0, table] {
        writer.bytes.extend_from_slice(&field.to_be_bytes());
    }
    Ok(writer.bytes)
}

fn word(bytes: &[u8]) -> u64 {
    bytes.iter().fold(0, |n, &b| (n << 8) | u64::from(b))
}

fn take<'a>(cursor: &mut &'a [u8], n: usize) -> Result<&'a [u8], String> {
    let (head, tail) = cursor
        .split_at_checked(n)
        .ok_or("bplist: value runs past the data")?;
    *cursor = tail;
    Ok(head)
}

fn length(cursor: &mut &[u8], nibble: u8) -> Result<usize, String> {
    if nibble < 15 {
        return Ok(usize::from(nibble));
    }
    let exponent = take(cursor, 1)?[0] & 0xf;
    if exponent > 3 {
        return Err("bplist: count wider than 8 bytes".into());
    }
    let n = word(take(cursor, 1 << exponent)?);
    if n > cursor.len() as u64 {
        return Err("bplist: count larger than the data".into());
    }
    Ok(n as usize)
}

fn java_round(value: f64) -> i64 {
    let floor = value.floor();
    if value - floor >= 0.5 {
        (floor + 1.0) as i64
    } else {
        floor as i64
    }
}

struct Reader<'a> {
    file: &'a [u8],
    table: &'a [u8],
    offset_size: usize,
    reference_size: usize,
    visits_left: usize,
    bytes_left: usize,
}

impl Reader<'_> {
    fn child(&self, bytes: &[u8]) -> Result<usize, String> {
        let n = word(bytes);
        if n > i32::MAX as u64 {
            return Err("bplist: reference out of range".into());
        }
        Ok(n as usize)
    }

    fn object(&mut self, index: usize, depth: usize) -> Result<Value, String> {
        if depth > 32 {
            return Err("bplist: nested too deep".into());
        }
        self.visits_left = self
            .visits_left
            .checked_sub(1)
            .ok_or("bplist: expands to more objects than its size allows")?;
        if index >= self.table.len() / self.offset_size {
            return Err("bplist: reference out of range".into());
        }
        let slot = index * self.offset_size;
        let offset = word(&self.table[slot..slot + self.offset_size]) as usize;
        let marker = self.file[offset];
        let mut cursor = &self.file[offset + 1..];
        let nibble = marker & 0xf;
        match marker >> 4 {
            0 => match nibble {
                0 => Ok(Value::Null),
                8 | 9 => Ok(Value::Bool(nibble == 9)),
                _ => Err(format!("bplist: unsupported primitive 0x0{nibble}")),
            },
            1 | 8 => {
                let size = if marker >> 4 == 8 {
                    if nibble >= 8 {
                        return Err("bplist: uid wider than 8 bytes".into());
                    }
                    usize::from(nibble) + 1
                } else {
                    if nibble > 3 {
                        return Err("bplist: integer wider than 8 bytes".into());
                    }
                    1 << nibble
                };
                Ok(Value::Int(word(take(&mut cursor, size)?)))
            }
            2 => match nibble {
                2 => Ok(Value::Float(f32::from_bits(
                    word(take(&mut cursor, 4)?) as u32
                ))),
                3 => Ok(Value::Double(f64::from_bits(word(take(&mut cursor, 8)?)))),
                _ => Err(format!(
                    "bplist: unsupported real size {}",
                    1usize << nibble
                )),
            },
            3 => {
                let seconds = f64::from_bits(word(take(&mut cursor, 8)?));
                Ok(Value::Date(java_round((seconds + 978_307_200.0) * 1000.0)))
            }
            kind @ 4..=6 => {
                let n = length(&mut cursor, nibble)?;
                let size = if kind == 6 {
                    if n > cursor.len() / 2 {
                        return Err("bplist: string longer than the data".into());
                    }
                    n * 2
                } else {
                    n
                };
                let payload = take(&mut cursor, size)?;
                if size > 64 {
                    self.bytes_left = self
                        .bytes_left
                        .checked_sub(size)
                        .ok_or("bplist: shared data is read more often than its size allows")?;
                }
                Ok(match kind {
                    4 => Value::Data(payload.to_vec()),
                    5 => Value::String(
                        payload
                            .iter()
                            .map(|&b| if b.is_ascii() { u16::from(b) } else { 0xfffd })
                            .collect(),
                    ),
                    _ => Value::String(
                        payload
                            .chunks_exact(2)
                            .map(|pair| u16::from_be_bytes([pair[0], pair[1]]))
                            .collect(),
                    ),
                })
            }
            kind @ (0xa | 0xc | 0xd) => {
                let n = length(&mut cursor, nibble)?;
                let width = self.reference_size;
                if kind == 0xd {
                    if n > cursor.len() / (2 * width) {
                        return Err("bplist: dictionary larger than the data".into());
                    }
                    let (keys, values) = cursor.split_at(n * width);
                    let mut entries = Vec::new();
                    for (key, val) in keys.chunks_exact(width).zip(values.chunks_exact(width)) {
                        let key = self.child(key)?;
                        let val = self.child(val)?;
                        let Value::String(key) = self.object(key, depth + 1)? else {
                            return Err("bplist: dictionary key is not a string".into());
                        };
                        entries.push((key, self.object(val, depth + 1)?));
                    }
                    Ok(Value::Dict(entries))
                } else {
                    if n > cursor.len() / width {
                        return Err("bplist: array larger than the data".into());
                    }
                    let mut items = Vec::new();
                    for bytes in cursor[..n * width].chunks_exact(width) {
                        items.push(self.object(self.child(bytes)?, depth + 1)?);
                    }
                    Ok(Value::Array(items))
                }
            }
            kind => Err(format!("bplist: unsupported object type 0x{kind:x}")),
        }
    }
}

pub fn decode(file: &[u8]) -> Result<Value, String> {
    if file.len() < 40 {
        return Err("bplist: too short".into());
    }
    if !file.starts_with(b"bplist00") {
        return Err("bplist: bad magic".into());
    }
    let end = file.len() - 32;
    let trailer = &file[end..];
    let offset_size = usize::from(trailer[6]);
    let reference_size = usize::from(trailer[7]);
    if !(1..=8).contains(&offset_size) || !(1..=8).contains(&reference_size) {
        return Err("bplist: bad offset or reference size".into());
    }
    let count = word(&trailer[8..16]);
    let root = word(&trailer[16..24]);
    if count == 0 || count > end as u64 || root >= count {
        return Err("bplist: bad object count".into());
    }
    let start = word(&trailer[24..]);
    if start < 8 || start > end as u64 || count > ((end - start as usize) / offset_size) as u64 {
        return Err("bplist: bad offset table".into());
    }
    let size = count as usize * offset_size;
    let table = &file[start as usize..start as usize + size];
    if table
        .chunks_exact(offset_size)
        .any(|entry| !(8..start).contains(&word(entry)))
    {
        return Err("bplist: object offset out of range".into());
    }
    let allowance = file.len().saturating_mul(4).saturating_add(1024);
    Reader {
        file,
        table,
        offset_size,
        reference_size,
        visits_left: allowance.min(100_000),
        bytes_left: allowance.min(4 * 1024 * 1024),
    }
    .object(root as usize, 0)
}
