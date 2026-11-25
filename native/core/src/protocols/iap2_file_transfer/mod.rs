//! iAP2 v2 artwork transfer owner; Android retains only opaque GC buffers and the UI callback.
//! Compared with LIVI 6ac88bab7351a39b0cffac20c5dcf92ca848319b iap2-link/lib.rs:
//! its link emits raw session-12 FileTransfer events. No receiver or golden transcript is copied.

use std::sync::atomic::{AtomicU64, Ordering};

const MAX_PENDING: usize = 4;

/// Identifies one allocation even after `clear`/`restore` reuse a slot, so a stale commit can
/// never match a later reservation.
static NEXT_ALLOCATION: AtomicU64 = AtomicU64::new(1);

fn next_token() -> u64 {
    NEXT_ALLOCATION.fetch_add(1, Ordering::Relaxed)
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PendingTransfer {
    pub id: u8,
    pub expected: usize,
    pub written: usize,
    pub slot: usize,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TransferSnapshot {
    pub maximum: usize,
    pub pending: Vec<PendingTransfer>,
}

/// A slot handed out by `accept` but not yet committed by `allocated`.
struct Reservation {
    slot: usize,
    id: u8,
    token: u64,
}

pub struct Receiver {
    maximum: usize,
    entries: Vec<PendingTransfer>,
    /// Slots handed out but not yet committed. They hold no buffer yet, so they stay out of the
    /// snapshot, but they must not be handed out twice.
    pending: Vec<Reservation>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Completion {
    pub id: u8,
    pub slot: Option<usize>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Append {
    pub slot: usize,
    pub offset: usize,
    pub count: usize,
}

/// A pending allocation is committed only after the platform buffer exists.
pub struct Allocation {
    entry: PendingTransfer,
    token: u64,
}
impl Allocation {
    pub fn slot(&self) -> usize {
        self.entry.slot
    }
    pub fn capacity(&self) -> usize {
        self.entry.expected
    }
}

#[derive(Default)]
pub struct Outcome {
    pub replies: Vec<[u8; 2]>,
    pub completed: Option<Completion>,
    pub retired: Vec<usize>,
    pub allocate: Option<Allocation>,
    pub append: Option<Append>,
}

impl Receiver {
    pub fn new(maximum: usize) -> Self {
        Self {
            maximum,
            entries: Vec::new(),
            pending: Vec::new(),
        }
    }
    pub fn restore(state: TransferSnapshot) -> Self {
        Self {
            maximum: state.maximum,
            entries: state.pending,
            pending: Vec::new(),
        }
    }
    pub fn snapshot(&self) -> TransferSnapshot {
        TransferSnapshot {
            maximum: self.maximum,
            pending: self.entries.clone(),
        }
    }
    pub fn clear(&mut self) {
        self.entries.clear();
        self.pending.clear();
    }
    /// Commits a reserved slot; an allocation cancelled by `clear`, `restore` or `cancelled` is
    /// dropped instead of resurrecting a stale transfer.
    pub fn allocated(&mut self, allocation: Allocation) {
        let Allocation { entry, token } = allocation;
        if let Some(index) = self.pending.iter().position(|r| r.token == token) {
            self.pending.remove(index);
            self.entries.push(entry);
        }
    }

    /// Releases a reservation whose platform buffer was never created, without disturbing the
    /// committed transfers.
    pub fn cancelled(&mut self, allocation: Allocation) {
        let token = allocation.token;
        if let Some(index) = self.pending.iter().position(|r| r.token == token) {
            self.pending.remove(index);
        }
    }
    fn remove(&mut self, index: usize, out: &mut Outcome) -> PendingTransfer {
        let entry = self.entries.remove(index);
        out.retired.push(entry.slot);
        entry
    }
    pub fn accept(&mut self, header: &[u8], length: usize) -> Outcome {
        let mut out = Outcome::default();
        // `header` may be a short prefix (the adapter passes up to 12 bytes), so `length` alone
        // does not bound the indices below.
        if length < 2 || header.len() < 2 {
            return out;
        }
        let id = header[0];
        let flags = header[1];
        let index = self.entries.iter().position(|e| e.id == id);
        match flags & 15 {
            4 => {
                if let Some(i) = index {
                    self.remove(i, &mut out);
                }
                // A previous uncommitted Setup for the same ID is replaced, mirroring the removal
                // of a committed entry above.
                if let Some(pos) = self.pending.iter().position(|r| r.id == id) {
                    out.retired.push(self.pending.remove(pos).slot);
                }
                if length < 12 || header.len() < 12 {
                    out.replies.push([id, 2]);
                    return out;
                }
                let size = u64::from_be_bytes(header[2..10].try_into().unwrap());
                let kind = u16::from_be_bytes(header[10..12].try_into().unwrap());
                if kind != 2 {
                    out.replies.push([id, 2]);
                    return out;
                }
                if size > self.maximum as u64 {
                    out.replies.push([id, 2]);
                    out.completed = Some(Completion { id, slot: None });
                    return out;
                }
                if size == 0 {
                    out.replies.push([id, 1]);
                    out.replies.push([id, 5]);
                    out.completed = Some(Completion { id, slot: None });
                    return out;
                }
                if self.entries.len() == MAX_PENDING {
                    self.remove(0, &mut out);
                }
                let slot = match (0..MAX_PENDING).find(|s| {
                    self.entries.iter().all(|e| e.slot != *s)
                        && self.pending.iter().all(|r| r.slot != *s)
                }) {
                    Some(slot) => slot,
                    // Every slot is held by a live or uncommitted transfer: reject instead of
                    // handing two transfers the same buffer.
                    None => {
                        out.replies.push([id, 2]);
                        return out;
                    }
                };
                out.replies.push([id, 1]);
                let token = next_token();
                self.pending.push(Reservation { slot, id, token });
                out.allocate = Some(Allocation {
                    entry: PendingTransfer {
                        id,
                        expected: size as usize,
                        written: 0,
                        slot,
                    },
                    token,
                });
            }
            0 => {
                let index = match index {
                    Some(i) => i,
                    None => return out,
                };
                let e = &mut self.entries[index];
                let count = length - 2;
                if count > e.expected.saturating_sub(e.written) {
                    self.remove(index, &mut out);
                    out.replies.push([id, 2]);
                    out.completed = Some(Completion { id, slot: None });
                    return out;
                }
                out.append = Some(Append {
                    slot: e.slot,
                    offset: e.written,
                    count,
                });
                e.written += count;
                if flags & 0x40 == 0 && e.written < e.expected {
                    return out;
                }
                let e = self.remove(index, &mut out);
                if e.written == e.expected {
                    out.replies.push([id, 5]);
                    out.completed = Some(Completion {
                        id,
                        slot: Some(e.slot),
                    });
                } else {
                    out.replies.push([id, 2]);
                    out.completed = Some(Completion { id, slot: None });
                }
            }
            2 => {
                if let Some(i) = index {
                    self.remove(i, &mut out);
                    out.completed = Some(Completion { id, slot: None });
                }
                // Cancel must also drop an uncommitted reservation so a later commit of its
                // Allocation cannot resurrect the cancelled transfer.
                if let Some(pos) = self.pending.iter().position(|r| r.id == id) {
                    out.retired.push(self.pending.remove(pos).slot);
                }
            }
            _ => {}
        }
        out
    }
}
