//! Pooled, reference-counted packet buffers. A receiver fills one and hands Kotlin its handle
//! (`NativePacket`); every owner releases its reference once, and the last release returns the
//! buffer to its pool. Kotlin never sees the bytes on the heap unless it asks for a copy.

use std::sync::atomic::{AtomicU32, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

/// Buffers kept for reuse per pool, and the largest one kept; bigger ones are freed on release.
const MAX_FREE: usize = 32;
const MAX_KEPT_CAPACITY: usize = 1 << 20;

pub struct Pool {
    // Boxed: a handle is the address of its packet, which must not move.
    #[allow(clippy::vec_box)]
    free: Mutex<Vec<Box<Packet>>>,
    /// Packets handed out and not yet released, reported with the stream's stats.
    outstanding: AtomicUsize,
}

pub struct Packet {
    data: Vec<u8>,
    len: usize,
    refs: AtomicU32,
    pool: Arc<Pool>,
}

/// A packet address, with the existing explicit retain/release ownership contract.
/// Copying this value does not retain the packet.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct PacketHandle(pub(crate) *mut Packet);

// SAFETY: Published packet bytes are immutable, references are atomic, and pool reuse is locked.
// Each reader must keep a live reference until it finishes, as required by the unsafe accessors.
unsafe impl Send for PacketHandle {}
unsafe impl Sync for PacketHandle {}

impl Pool {
    pub fn new() -> Arc<Pool> {
        Arc::new(Pool {
            free: Mutex::new(Vec::new()),
            outstanding: AtomicUsize::new(0),
        })
    }

    /// A packet with room for `capacity` bytes and length 0.
    pub fn take(self: &Arc<Self>, capacity: usize) -> Box<Packet> {
        let reused = self.free.lock().unwrap().pop();
        self.outstanding.fetch_add(1, Ordering::Relaxed);
        let mut packet = reused.unwrap_or_else(|| {
            Box::new(Packet {
                data: Vec::new(),
                len: 0,
                refs: AtomicU32::new(1),
                pool: self.clone(),
            })
        });
        packet.len = 0;
        packet.refs.store(1, Ordering::Relaxed);
        if packet.data.capacity() < capacity {
            packet.data = Vec::with_capacity(capacity);
        }
        packet
    }

    pub fn outstanding(&self) -> usize {
        self.outstanding.load(Ordering::Relaxed)
    }

    fn put(&self, packet: Box<Packet>) {
        self.outstanding.fetch_sub(1, Ordering::Relaxed);
        if packet.data.capacity() > MAX_KEPT_CAPACITY {
            return;
        }
        let mut free = self.free.lock().unwrap();
        if free.len() < MAX_FREE {
            free.push(packet);
        }
    }
}

impl Packet {
    /// Room for `capacity` bytes; the received bytes are written through [spare] and then [set_len].
    pub fn reserve(&mut self, capacity: usize) {
        if self.data.capacity() < capacity {
            self.data = Vec::with_capacity(capacity);
        }
    }

    pub fn spare(&mut self) -> *mut u8 {
        self.data.as_mut_ptr()
    }

    pub fn capacity(&self) -> usize {
        self.data.capacity()
    }

    /// # Safety
    /// The first `len` bytes must have been written.
    pub unsafe fn set_len(&mut self, len: usize) {
        debug_assert!(len <= self.data.capacity());
        self.data.set_len(len);
        self.len = len;
    }

    pub fn bytes(&self) -> &[u8] {
        &self.data[..self.len]
    }

    pub fn bytes_mut(&mut self) -> &mut [u8] {
        let len = self.len;
        &mut self.data[..len]
    }

    pub fn truncate(&mut self, len: usize) {
        if len < self.len {
            self.len = len;
            self.data.truncate(len);
        }
    }

    pub fn len(&self) -> usize {
        self.len
    }

    /// Gives up ownership; Kotlin releases the handle.
    pub(crate) fn into_handle(self: Box<Self>) -> PacketHandle {
        PacketHandle(Box::into_raw(self))
    }

    /// Returns the packet to its pool without handing it out.
    pub fn recycle(self: Box<Self>) {
        let pool = self.pool.clone();
        pool.put(self);
    }
}

unsafe fn packet<'a>(handle: PacketHandle) -> &'a Packet {
    &*handle.0
}

/// Drops one reference; the last one returns the buffer to its pool.
pub(crate) unsafe fn release(handle: PacketHandle) {
    if handle.0.is_null() {
        return;
    }
    let shared = packet(handle);
    if shared.refs.fetch_sub(1, Ordering::AcqRel) == 1 {
        Box::from_raw(handle.0).recycle();
    }
}

static BUFFERED_POOL: OnceLock<Arc<Pool>> = OnceLock::new();

/// The pool for packets that Kotlin threads open themselves (the buffered audio stream).
pub fn shared_pool() -> &'static Arc<Pool> {
    BUFFERED_POOL.get_or_init(Pool::new)
}

pub(crate) unsafe fn retain(handle: PacketHandle) {
    if !handle.0.is_null() {
        packet(handle).refs.fetch_add(1, Ordering::Relaxed);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_last_release_returns_the_buffer_for_reuse() {
        let pool = Pool::new();
        let mut first = pool.take(64);
        let address = first.spare();
        unsafe {
            std::ptr::copy_nonoverlapping([1, 2, 3].as_ptr(), first.spare(), 3);
            first.set_len(3);
        }
        let handle = first.into_handle();
        unsafe {
            retain(handle);
            release(handle);
            assert_eq!(pool.outstanding(), 1);
            release(handle);
        }
        assert_eq!(pool.outstanding(), 0);
        let mut again = pool.take(16);
        assert_eq!(again.spare(), address);
        assert_eq!(again.len(), 0);
        unsafe { release(again.into_handle()) };
        assert_eq!(pool.outstanding(), 0);
    }

    #[test]
    fn large_buffers_are_not_kept() {
        let pool = Pool::new();
        pool.take(MAX_KEPT_CAPACITY + 1).recycle();
        assert!(pool.free.lock().unwrap().is_empty());
    }

    #[test]
    fn null_handle_retains_and_releases_are_noops_and_size_is_zero() {
        let handle = PacketHandle(std::ptr::null_mut());
        unsafe {
            retain(handle);
            release(handle);
            assert_eq!(size(handle), 0);
        }
    }

    #[test]
    fn handles_preserve_truncated_bytes_and_length_without_growing() {
        let pool = Pool::new();
        let mut packet = pool.take(8);
        unsafe {
            std::ptr::copy_nonoverlapping([1, 2, 3, 4].as_ptr(), packet.spare(), 4);
            packet.set_len(4);
        }
        packet.truncate(2);
        packet.truncate(8);
        assert_eq!(packet.len(), 2);
        let handle = packet.into_handle();
        unsafe {
            assert_eq!(size(handle), 2);
            assert_eq!(bytes(handle), [1, 2]);
            release(handle);
        }
        assert_eq!(pool.outstanding(), 0);
    }

    #[test]
    fn releasing_a_full_pool_keeps_only_its_reuse_budget() {
        let pool = Pool::new();
        let handles: Vec<_> = (0..MAX_FREE + 1)
            .map(|_| pool.take(8).into_handle())
            .collect();
        assert_eq!(pool.outstanding(), MAX_FREE + 1);
        for handle in handles {
            unsafe { release(handle) };
        }
        assert_eq!(pool.outstanding(), 0);
        assert_eq!(pool.free.lock().unwrap().len(), MAX_FREE);
    }

    #[test]
    fn retained_handles_can_be_read_and_released_on_other_threads() {
        let pool = Pool::new();
        let mut packet = pool.take(4);
        unsafe {
            std::ptr::copy_nonoverlapping([1, 2, 3, 4].as_ptr(), packet.spare(), 4);
            packet.set_len(4);
        }
        let handle = packet.into_handle();
        let workers: Vec<_> = (0..8)
            .map(|_| {
                unsafe { retain(handle) };
                std::thread::spawn(move || unsafe {
                    assert_eq!(bytes(handle), [1, 2, 3, 4]);
                    release(handle);
                })
            })
            .collect();
        for worker in workers {
            worker.join().unwrap();
        }
        assert_eq!(pool.outstanding(), 1);
        unsafe { release(handle) };
        assert_eq!(pool.outstanding(), 0);
    }
}

pub(crate) unsafe fn size(handle: PacketHandle) -> usize {
    if handle.0.is_null() {
        0
    } else {
        packet(handle).len()
    }
}

/// The bytes behind a live handle; the caller keeps its reference for as long as it reads them.
pub(crate) unsafe fn bytes<'a>(handle: PacketHandle) -> &'a [u8] {
    packet(handle).bytes()
}
