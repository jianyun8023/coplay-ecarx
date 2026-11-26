use std::mem::MaybeUninit;
use std::ptr::NonNull;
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

    pub fn spare_capacity_mut(&mut self) -> &mut [MaybeUninit<u8>] {
        let capacity = self.capacity;
        &mut self.packet().data.spare_capacity_mut()[..capacity]
    }

    /// # Safety
    ///
    /// If `len` is within the writer capacity, the caller must have initialized the
    /// first `len` bytes of `spare_capacity_mut()`.
    pub unsafe fn finish(mut self, len: usize) -> Option<Box<Packet>> {
        if len > self.capacity {
            return None;
        }
        let mut packet = self.packet.take().expect("packet writer already consumed");
        unsafe { packet.data.set_len(len) };
        packet.len = len;
        Some(packet)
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
pub struct PacketHandle(pub(crate) Option<NonNull<Packet>>);

impl PacketHandle {
    /// # Safety
    ///
    /// `pointer` must be absent or come from a live packet handle whose
    /// referenced packet stays alive; each use of the returned handle must follow the
    /// reference counting rules of `retain` and `release`.
    pub unsafe fn from_non_null(pointer: Option<NonNull<Packet>>) -> Self {
        Self(pointer)
    }

    pub fn non_null(self) -> Option<NonNull<Packet>> {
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
        packet.data.clear();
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
        PacketHandle(Some(NonNull::from(Box::leak(self))))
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

/// # Safety
///
/// `handle` must be null or a live packet handle owned by the caller for this release;
/// the handle must not be used again after the final `release` of that packet.
pub unsafe fn release(handle: PacketHandle) {
    let Some(packet) = handle.0 else {
        return;
    };
    let shared = unsafe { packet.as_ref() };
    if shared.refs.fetch_sub(1, Ordering::AcqRel) == 1 {
        unsafe { Box::from_raw(packet.as_ptr()) }.recycle();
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
    if let Some(packet) = handle.0 {
        unsafe { packet.as_ref() }
            .refs
            .fetch_add(1, Ordering::Relaxed);
    }
}

/// # Safety
///
/// `handle` must be null or a live packet handle that stays valid for the call.
pub unsafe fn size(handle: PacketHandle) -> usize {
    handle
        .0
        .map_or(0, |packet| unsafe { packet.as_ref() }.len())
}

/// # Safety
///
/// A nonempty handle must stay alive for the lifetime of the returned slice.
pub unsafe fn bytes(handle: &PacketHandle) -> &[u8] {
    handle
        .0
        .map_or(&[], |packet| unsafe { packet.as_ref() }.bytes())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_last_release_returns_the_buffer_for_reuse() {
        let pool = Pool::new();
        let mut first = pool.writer(64);
        let address = first.spare_capacity_mut().as_mut_ptr().cast::<u8>();
        let first = unsafe {
            std::ptr::copy_nonoverlapping(
                [1, 2, 3].as_ptr(),
                first.spare_capacity_mut().as_mut_ptr().cast::<u8>(),
                3,
            );
            first.finish(3).unwrap()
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
        assert_eq!(
            again.spare_capacity_mut().as_mut_ptr().cast::<u8>(),
            address
        );
        assert_eq!(again.spare_capacity_mut().len(), 16);
        let again = unsafe { again.finish(0).unwrap() };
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
        unsafe {
            std::ptr::write_bytes(writer.spare_capacity_mut().as_mut_ptr().cast::<u8>(), 7, 8)
        };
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
    fn writer_cannot_publish_beyond_its_bound_even_when_reused_storage_is_initialized() {
        let pool = Pool::new();
        let mut packet = pool.take(32);
        packet.initialize(32);
        packet.recycle();
        let writer = pool.writer(4);
        assert!(unsafe { writer.finish(5) }.is_none());
        assert_eq!(pool.outstanding(), 0);
    }

    #[test]
    fn null_handle_retains_and_releases_are_noops_and_size_is_zero() {
        let handle = PacketHandle(None);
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
            assert_eq!(bytes(&handle), [1, 2]);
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
        let packet = unsafe { pool.writer(4).finish(0).unwrap() };
        drop(packet);
        assert_eq!(pool.outstanding(), 0);
    }

    #[test]
    fn an_abandoned_writer_returns_its_packet_and_clears_outstanding() {
        let pool = Pool::new();
        {
            let mut writer = pool.writer(8);
            unsafe {
                std::ptr::write_bytes(writer.spare_capacity_mut().as_mut_ptr().cast::<u8>(), 7, 8)
            };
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
                    assert_eq!(bytes(&handle), [1, 2, 3, 4]);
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
