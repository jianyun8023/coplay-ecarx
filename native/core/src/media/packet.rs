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
    /// Cleared while the packet sits in the pool's free list so a parked packet cannot keep the
    /// pool alive through an `Arc` cycle; restored on `take`.
    pool: Option<Arc<Pool>>,
}

/// Exclusive, bounded initialization of a pooled packet. No packet bytes or handle are
/// available until the writer commits an initialized prefix.
pub struct PacketWriter {
    packet: Option<Box<Packet>>,
    capacity: usize,
}

impl PacketWriter {
    fn packet(&mut self) -> &mut Box<Packet> {
        self.packet
            .as_mut()
            .expect("packet writer already consumed")
    }

    /// Writable storage for at most `capacity()` bytes, valid until finish/recycle/drop.
    /// Raw writes must stay in that range and must finish before consuming the writer.
    pub fn as_mut_ptr(&mut self) -> *mut u8 {
        self.packet().data.as_mut_ptr()
    }

    pub fn capacity(&self) -> usize {
        self.capacity
    }

    /// Publishes only the initialized prefix and consumes the exclusive write port.
    ///
    /// # Safety
    /// The first `len` bytes must be initialized. All writes through pointers obtained
    /// from this writer must have completed; those pointers must never be used again.
    pub unsafe fn finish(mut self, len: usize) -> Box<Packet> {
        assert!(len <= self.capacity, "packet write exceeds its capacity");
        let mut packet = self.packet.take().expect("packet writer already consumed");
        packet.data.set_len(len);
        packet.len = len;
        packet
    }

    pub fn recycle(mut self) {
        if let Some(packet) = self.packet.take() {
            packet.recycle();
        }
    }
}

impl Drop for PacketWriter {
    /// An abandoned writer still owns an outstanding packet; returning it keeps the pool's
    /// `outstanding` count equal to the buffers it actually holds.
    fn drop(&mut self) {
        if let Some(packet) = self.packet.take() {
            packet.recycle();
        }
    }
}

/// A packet address, with the existing explicit retain/release ownership contract.
/// Copying this value does not retain the packet.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct PacketHandle(pub(crate) *mut Packet);

impl PacketHandle {
    /// Restores a handle stored by the host without retaining or transferring a reference.
    ///
    /// # Safety
    /// `pointer` must be null or an unchanged pointer from `as_ptr()` whose packet is
    /// still retained. Every owned reference must be released exactly once; copying a
    /// handle or round-tripping its pointer does not create another owned reference.
    pub unsafe fn from_ptr(pointer: *mut Packet) -> Self {
        Self(pointer)
    }

    /// The opaque address for host storage; it must never be dereferenced or freed by the host.
    pub fn as_ptr(self) -> *mut Packet {
        self.0
    }
}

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
                pool: None,
            })
        });
        packet.len = 0;
        packet.refs.store(1, Ordering::Relaxed);
        // Reused packets were detached in `put`; every handed-out packet owns its pool again.
        packet.pool = Some(self.clone());
        if packet.data.capacity() < capacity {
            packet.data = Vec::with_capacity(capacity);
        }
        packet
    }

    pub fn outstanding(&self) -> usize {
        self.outstanding.load(Ordering::Relaxed)
    }

    /// Starts a zero-copy write with an exact bound, even when the pool reuses a larger buffer.
    pub fn writer(self: &Arc<Self>, capacity: usize) -> PacketWriter {
        PacketWriter {
            packet: Some(self.take(capacity.max(1))),
            capacity,
        }
    }

    fn put(&self, mut packet: Box<Packet>) {
        // Detach first: `Packet::drop` must not also decrement when this Box is freed.
        packet.pool = None;
        self.outstanding.fetch_sub(1, Ordering::Relaxed);
        if packet.data.capacity() > MAX_KEPT_CAPACITY {
            return;
        }
        let mut free = self.free.lock().unwrap();
        if free.len() < MAX_FREE {
            // `Pool -> free Packet -> Arc<Pool>` would be a strong cycle, but the parked packet
            // dropped its owner above, so the last external reference frees the pool.
            free.push(packet);
        }
    }
}

impl Packet {
    /// Constructs test payloads with initialized bytes and safe, bounded slice writes.
    #[cfg(test)]
    pub(crate) fn initialize(&mut self, len: usize) -> &mut [u8] {
        self.data.clear();
        self.data.resize(len, 0);
        self.len = len;
        &mut self.data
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
    pub fn into_handle(self: Box<Self>) -> PacketHandle {
        PacketHandle(Box::into_raw(self))
    }

    /// Returns the packet to its pool without handing it out.
    pub fn recycle(mut self: Box<Self>) {
        let pool = self.pool.take();
        if let Some(pool) = pool {
            pool.put(self);
        }
    }
}

impl Drop for Packet {
    /// A packet destroyed without `recycle`/`release` (e.g. a committed `Box<Packet>` dropped on
    /// an error path) still owns one outstanding count; keep the pool's accounting honest. The
    /// buffer itself is freed normally; this only corrects the counter.
    fn drop(&mut self) {
        if let Some(pool) = self.pool.take() {
            pool.outstanding.fetch_sub(1, Ordering::Relaxed);
        }
    }
}

unsafe fn packet<'a>(handle: PacketHandle) -> &'a Packet {
    &*handle.0
}

/// Drops one reference; the last one returns the buffer to its pool.
///
/// # Safety
/// A non-null handle must carry a live owned reference. That reference must not be
/// released again, and all borrows relying on it must have ended before this call.
pub unsafe fn release(handle: PacketHandle) {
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

/// Acquires another owned reference; null is a no-op.
///
/// # Safety
/// A non-null handle must remain retained by the caller throughout this call.
pub unsafe fn retain(handle: PacketHandle) {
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
        let mut first = pool.writer(64);
        let address = first.as_mut_ptr();
        let first = unsafe {
            std::ptr::copy_nonoverlapping([1, 2, 3].as_ptr(), first.as_mut_ptr(), 3);
            first.finish(3)
        };
        assert_eq!(first.bytes(), [1, 2, 3]);
        let handle = first.into_handle();
        unsafe {
            retain(handle);
            release(handle);
            assert_eq!(pool.outstanding(), 1);
            release(handle);
        }
        assert_eq!(pool.outstanding(), 0);
        let mut again = pool.writer(16);
        assert_eq!(again.as_mut_ptr(), address);
        assert_eq!(again.capacity(), 16);
        let again = unsafe { again.finish(0) };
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
    fn abandoned_writes_recycle_and_safe_initialization_clears_reused_bytes() {
        let pool = Pool::new();
        let mut writer = pool.writer(8);
        unsafe { std::ptr::write_bytes(writer.as_mut_ptr(), 7, 8) };
        writer.recycle();
        assert_eq!(pool.outstanding(), 0);
        let mut packet = pool.take(8);
        assert!(packet.bytes().is_empty());
        assert_eq!(packet.initialize(4), [0; 4]);
        packet.bytes_mut().fill(9);
        packet.recycle();
        let mut packet = pool.take(8);
        assert_eq!(packet.initialize(16), [0; 16]);
        packet.recycle();
        assert_eq!(pool.outstanding(), 0);
    }

    #[test]
    #[should_panic(expected = "packet write exceeds its capacity")]
    fn writer_cannot_publish_beyond_its_bound_even_when_reused_storage_is_initialized() {
        let pool = Pool::new();
        let mut packet = pool.take(32);
        packet.initialize(32);
        packet.recycle();
        let writer = pool.writer(4);
        // All 32 bytes remain initialized, but this writer only permits publishing four.
        unsafe { writer.finish(5) };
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
        packet.initialize(4).copy_from_slice(&[1, 2, 3, 4]);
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
    fn the_pool_is_freed_once_the_last_external_reference_is_gone() {
        let pool = Pool::new();
        let weak = Arc::downgrade(&pool);
        let packet = pool.take(8);
        packet.recycle();
        assert_eq!(pool.outstanding(), 0);
        drop(pool);
        assert!(
            weak.upgrade().is_none(),
            "a parked packet must not keep its pool alive"
        );
    }

    #[test]
    fn dropping_a_committed_packet_keeps_outstanding_consistent() {
        let pool = Pool::new();
        let packet = unsafe { pool.writer(4).finish(0) };
        drop(packet);
        assert_eq!(pool.outstanding(), 0);
    }

    #[test]
    fn an_abandoned_writer_returns_its_packet_and_clears_outstanding() {
        let pool = Pool::new();
        {
            let mut writer = pool.writer(8);
            unsafe { std::ptr::write_bytes(writer.as_mut_ptr(), 7, 8) };
        }
        assert_eq!(pool.outstanding(), 0);
    }

    #[test]
    fn retained_handles_can_be_read_and_released_on_other_threads() {
        let pool = Pool::new();
        let mut packet = pool.take(4);
        packet.initialize(4).copy_from_slice(&[1, 2, 3, 4]);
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

/// Returns the initialized length, or zero for a null handle.
///
/// # Safety
/// A non-null handle must remain retained for the duration of this call.
pub unsafe fn size(handle: PacketHandle) -> usize {
    if handle.0.is_null() {
        0
    } else {
        packet(handle).len()
    }
}

/// The immutable bytes behind a live handle, without copying.
///
/// # Safety
/// The handle must be non-null and retained for the entire returned borrow. No writer
/// may mutate the published packet; the last reference must not be released during it.
pub unsafe fn bytes<'a>(handle: PacketHandle) -> &'a [u8] {
    packet(handle).bytes()
}
