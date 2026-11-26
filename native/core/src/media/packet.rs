use std::sync::atomic::{AtomicU32, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

const MAX_FREE: usize = 32;
const MAX_KEPT_CAPACITY: usize = 1 << 20;

pub struct Pool {
    #[allow(clippy::vec_box)]
    free: Mutex<Vec<Box<Packet>>>,
    outstanding: AtomicUsize,
}

pub struct Packet {
    data: Vec<u8>,
    len: usize,
    refs: AtomicU32,
    pool: Option<Arc<Pool>>,
}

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

    pub fn as_mut_ptr(&mut self) -> *mut u8 {
        self.packet().data.as_mut_ptr()
    }

    pub fn capacity(&self) -> usize {
        self.capacity
    }

    /// # Safety
    ///
    /// The caller must have initialized the first `len` bytes of the region exposed by
    /// `as_mut_ptr()`, and `len` must not exceed `capacity()` (the call asserts that bound).
    pub unsafe fn finish(mut self, len: usize) -> Box<Packet> {
        assert!(len <= self.capacity, "packet write exceeds its capacity");
        let mut packet = self.packet.take().expect("packet writer already consumed");
        unsafe { packet.data.set_len(len) };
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
    fn drop(&mut self) {
        if let Some(packet) = self.packet.take() {
            packet.recycle();
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct PacketHandle(pub(crate) *mut Packet);

impl PacketHandle {
    /// # Safety
    ///
    /// `pointer` must be null or a pointer produced by `Packet::into_handle` whose
    /// referenced packet stays alive; each use of the returned handle must follow the
    /// reference counting rules of `retain` and `release`.
    pub unsafe fn from_ptr(pointer: *mut Packet) -> Self {
        Self(pointer)
    }

    pub fn as_ptr(self) -> *mut Packet {
        self.0
    }
}

unsafe impl Send for PacketHandle {}
unsafe impl Sync for PacketHandle {}

impl Pool {
    pub fn new() -> Arc<Pool> {
        Arc::new(Pool {
            free: Mutex::new(Vec::new()),
            outstanding: AtomicUsize::new(0),
        })
    }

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
        packet.pool = Some(self.clone());
        if packet.data.capacity() < capacity {
            packet.data = Vec::with_capacity(capacity);
        }
        packet
    }

    pub fn outstanding(&self) -> usize {
        self.outstanding.load(Ordering::Relaxed)
    }

    pub fn writer(self: &Arc<Self>, capacity: usize) -> PacketWriter {
        PacketWriter {
            packet: Some(self.take(capacity.max(1))),
            capacity,
        }
    }

    fn put(&self, mut packet: Box<Packet>) {
        packet.pool = None;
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

    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    pub fn into_handle(self: Box<Self>) -> PacketHandle {
        PacketHandle(Box::into_raw(self))
    }

    pub fn recycle(mut self: Box<Self>) {
        let pool = self.pool.take();
        if let Some(pool) = pool {
            pool.put(self);
        }
    }
}

impl Drop for Packet {
    fn drop(&mut self) {
        if let Some(pool) = self.pool.take() {
            pool.outstanding.fetch_sub(1, Ordering::Relaxed);
        }
    }
}

unsafe fn packet<'a>(handle: PacketHandle) -> &'a Packet {
    unsafe { &*handle.0 }
}

/// # Safety
///
/// `handle` must be null or a live packet handle owned by the caller for this release;
/// the handle must not be used again after the final `release` of that packet.
pub unsafe fn release(handle: PacketHandle) {
    if handle.0.is_null() {
        return;
    }
    let shared = unsafe { packet(handle) };
    if shared.refs.fetch_sub(1, Ordering::AcqRel) == 1 {
        unsafe { Box::from_raw(handle.0) }.recycle();
    }
}

static BUFFERED_POOL: OnceLock<Arc<Pool>> = OnceLock::new();

pub fn shared_pool() -> &'static Arc<Pool> {
    BUFFERED_POOL.get_or_init(Pool::new)
}

/// # Safety
///
/// `handle` must be null or a live packet handle, and the added reference must be
/// released exactly once with `release`.
pub unsafe fn retain(handle: PacketHandle) {
    if !handle.0.is_null() {
        unsafe { packet(handle) }
            .refs
            .fetch_add(1, Ordering::Relaxed);
    }
}

/// # Safety
///
/// `handle` must be null or a live packet handle that stays valid for the call.
pub unsafe fn size(handle: PacketHandle) -> usize {
    if handle.0.is_null() {
        0
    } else {
        unsafe { packet(handle) }.len()
    }
}

/// # Safety
///
/// `handle` must be a live, non-null packet handle; the returned slice must not outlive
/// the reference that keeps the packet alive.
pub unsafe fn bytes<'a>(handle: PacketHandle) -> &'a [u8] {
    unsafe { packet(handle) }.bytes()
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
