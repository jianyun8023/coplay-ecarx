//! Forwards the wired link's packets: bulk IN → NTB16 → Ethernet → IPv6 →
//! tun, and tun → Ethernet → NTB16 → bulk OUT, on two threads with synchronous usbdevfs transfers on
//! a duplicate of the claimed `UsbDeviceConnection` fd. Kotlin keeps the interface claim, the status
//! endpoint, the VPN and the lifecycle.

use crate::platform::jvm::Env;
use crate::platform::media::stats::clock;
use crate::platform::stream::{self, Callbacks, Control};
use carplay_core::transport::ncm::bulk_io::{read_bulk, write_ntb, BulkOutcome, WriteOutcome};
use carplay_core::transport::ncm::{
    ethernet_frame, fix_neighbor_advertisement, ipv6_payload, multicast_mac, ntb16_build, Drained,
    Reassembler, Traffic,
};
use std::os::fd::{AsRawFd, FromRawFd, IntoRawFd, OwnedFd};
use std::os::raw::{c_uint, c_ulong, c_void};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex};

#[repr(C)]
struct BulkTransfer {
    ep: c_uint,
    len: c_uint,
    timeout: c_uint,
    data: *mut c_void,
}

/// `_IOWR('U', 2, struct usbdevfs_bulktransfer)`; the struct is 16 bytes on 32-bit and 24 on 64-bit.
const USBDEVFS_BULK: c_ulong =
    (3 << 30) | ((std::mem::size_of::<BulkTransfer>() as c_ulong) << 16) | (0x55 << 8) | 2;

/// The wrapper makes exactly one synchronous USBDEVFS_BULK ioctl: nonnegative returns are byte
/// counts; negative returns expose only errno, with no actual_length/commit information.
/// EINTR before submission vs after full/partial submission is 待平台确认 for the ECARX kernel;
/// neither this wrapper nor the current device evidence proves that retrying an OUT is safe.
/// The same missing progress information applies to timeout/WouldBlock errors. Do not infer a
/// zero-byte transfer from Err, or replay an NTB on the strength of ErrorKind alone.
fn bulk(fd: i32, endpoint: u32, data: *mut u8, len: usize, timeout_ms: u32) -> BulkOutcome {
    let mut transfer = BulkTransfer {
        ep: endpoint,
        len: len as c_uint,
        timeout: timeout_ms,
        data: data as *mut c_void,
    };
    let result = unsafe { libc::ioctl(fd, USBDEVFS_BULK as _, &mut transfer) };
    bulk_outcome(if result < 0 {
        Err(std::io::Error::last_os_error())
    } else {
        Ok(result as usize)
    })
}

/// Normalize OS completion once, before either direction's core policy observes it. Preserve the
/// raw timeout check: a synthetic TimedOut error without that OS code was previously terminal on IN.
fn bulk_outcome(result: std::io::Result<usize>) -> BulkOutcome {
    match result {
        Ok(bytes) => BulkOutcome::Completed { bytes },
        Err(error) if error.kind() == std::io::ErrorKind::Interrupted => BulkOutcome::Interrupted,
        Err(error) if error.raw_os_error() == Some(libc::ETIMEDOUT) => BulkOutcome::TimedOut {
            message: error.to_string(),
        },
        Err(error) => BulkOutcome::Failed {
            message: error.to_string(),
        },
    }
}

const READ_CHUNK_BYTES: usize = 32 * 1024;
const READ_TIMEOUT_MS: u32 = 1_000;
const TUN_READ_BYTES: usize = 4_096;
const NTB_PAD_BOUNDARY: usize = 512;

struct Shared {
    traffic: Mutex<Traffic>,
    peer_mac: Mutex<Option<[u8; 6]>>,
    /// CLOCK_MONOTONIC when bulk OUT first accepted a frame, 0 before.
    link_opened_ns: AtomicI64,
}

struct Engine {
    inbound: Arc<Control>,
    outbound: Arc<Control>,
    shared: Arc<Shared>,
}

unsafe fn engine<'a>(handle: i64) -> &'a Engine {
    &*(handle as *const Engine)
}

/// Duplicate borrowed JNI inputs. Partial failure drops the first duplicate, never either caller FD.
pub(crate) fn duplicate_inputs(usb_fd: i32, tun_fd: i32) -> std::io::Result<(OwnedFd, OwnedFd)> {
    fn duplicate(fd: i32) -> std::io::Result<OwnedFd> {
        let copy = unsafe { libc::fcntl(fd, libc::F_DUPFD_CLOEXEC, 0) };
        if copy < 0 {
            Err(std::io::Error::last_os_error())
        } else {
            Ok(unsafe { OwnedFd::from_raw_fd(copy) })
        }
    }
    let usb = duplicate(usb_fd)?;
    let tun = duplicate(tun_fd)?;
    Ok((usb, tun))
}

/// Starts both directions with owned descriptors and prepared platform callbacks.
pub(crate) unsafe fn start(
    e: Env,
    usb: (OwnedFd, OwnedFd),
    tun: (OwnedFd, OwnedFd),
    endpoints: (u32, u32),
    packet_size: i32,
    mac: [u8; 6],
    callbacks: (Callbacks, Callbacks),
) -> i64 {
    let (usb, usb_out) = usb;
    let (tun, tun_out) = tun;
    let (in_endpoint, out_endpoint) = endpoints;
    let (cb_in, cb_out) = callbacks;
    let shared = Arc::new(Shared {
        traffic: Mutex::new(Traffic::default()),
        peer_mac: Mutex::new(None),
        link_opened_ns: AtomicI64::new(0),
    });
    let (inbound_control, outbound_control) = (
        Control::new(usb.into_raw_fd()),
        Control::new(usb_out.into_raw_fd()),
    );
    let packet = packet_size.max(1) as usize;
    let (inbound, outbound) = (shared.clone(), shared.clone());
    let in_fd = inbound_control.socket().unwrap();
    let in_handle = stream::spawn(
        e,
        "ncm-ipv6-in",
        inbound_control.clone(),
        cb_in,
        move |env, control, callbacks| {
            receive(
                env,
                control,
                callbacks,
                &inbound,
                in_endpoint,
                packet,
                tun.as_raw_fd(),
            );
        },
    );
    if in_handle == 0 {
        // spawn returns its USB FD to the caller. TUN is a captured RAII owner.
        libc::close(in_fd);
        cb_out.dispose(e);
        return 0;
    }
    stream::release_handle(in_handle);
    let out_fd = outbound_control.socket().unwrap();
    let out_handle = stream::spawn(
        e,
        "ncm-ipv6-out",
        outbound_control.clone(),
        cb_out,
        move |env, control, callbacks| {
            send(
                env,
                control,
                callbacks,
                &outbound,
                out_endpoint,
                packet,
                tun_out.as_raw_fd(),
                mac,
            );
        },
    );
    if out_handle == 0 {
        inbound_control.stop();
        libc::close(out_fd);
        return 0;
    }
    stream::release_handle(out_handle);
    Box::into_raw(Box::new(Engine {
        inbound: inbound_control,
        outbound: outbound_control,
        shared,
    })) as i64
}

fn receive(
    env: Env,
    control: &Control,
    callbacks: &Callbacks,
    shared: &Shared,
    endpoint: u32,
    packet: usize,
    tun: i32,
) {
    let Some(fd) = control.socket() else { return };
    let mut reassembler = Reassembler::new(packet);
    let mut buffer = vec![0u8; READ_CHUNK_BYTES];
    let mut first = true;
    let failure: Option<String> = loop {
        if control.closed() {
            break None;
        }
        let count = match read_bulk(
            &mut buffer,
            || control.closed(),
            |buffer| {
                bulk(
                    fd,
                    endpoint,
                    buffer.as_mut_ptr(),
                    buffer.len(),
                    READ_TIMEOUT_MS,
                )
            },
        ) {
            Ok(Some(count)) => count,
            Ok(None) => break None,
            Err(error) => break Some(format!("NCM bulk-in failed: {error}")),
        };
        let now = clock(libc::CLOCK_MONOTONIC);
        let mut reports = Vec::new();
        let frames = match reassembler.push(&buffer[..count], now, &mut reports) {
            Drained::Frames(frames) => frames,
            Drained::Failed(reason) => break Some(reason),
        };
        for line in reports {
            callbacks.report(env, &line);
        }
        for frame in frames {
            shared.traffic.lock().unwrap().received(&frame, now);
            let Some((source, ipv6)) = ipv6_payload(&frame) else {
                continue;
            };
            *shared.peer_mac.lock().unwrap() = Some(source);
            if first {
                first = false;
                callbacks.log(
                    env,
                    0,
                    &format!("ncm first inbound ipv6 bytes={} impl=rust", ipv6.len()),
                );
            }
            if control.closed() {
                break;
            }
            if unsafe { libc::write(tun, ipv6.as_ptr() as *const c_void, ipv6.len()) } < 0
                && !control.closed()
            {
                let error = std::io::Error::last_os_error();
                if error.kind() != std::io::ErrorKind::Interrupted {
                    break;
                }
            }
        }
    };
    if !control.closed() {
        callbacks.ended(env, failure.as_deref());
    }
}

#[allow(clippy::too_many_arguments)]
fn send(
    env: Env,
    control: &Control,
    callbacks: &Callbacks,
    shared: &Shared,
    endpoint: u32,
    _packet: usize,
    tun: i32,
    host_mac: [u8; 6],
) {
    let Some(fd) = control.socket() else { return };
    let mut buffer = vec![0u8; TUN_READ_BYTES];
    let mut sequence: u16 = 0;
    let (mut not_ready, mut waiting_logged, mut first) = (0u32, false, true);
    let failure: Option<String> = loop {
        // Also reached after poll/read EINTR: close must not depend on a successful poll.
        if control.closed() {
            break None;
        }
        let mut fds = [
            libc::pollfd {
                fd: tun,
                events: libc::POLLIN,
                revents: 0,
            },
            libc::pollfd {
                fd: control.wake_fd(),
                events: libc::POLLIN,
                revents: 0,
            },
        ];
        if unsafe { libc::poll(fds.as_mut_ptr(), 2, READ_TIMEOUT_MS as i32) } < 0 {
            continue;
        }
        if control.closed() || fds[1].revents != 0 {
            break None;
        }
        if fds[0].revents == 0 {
            continue;
        }
        let length = unsafe { libc::read(tun, buffer.as_mut_ptr() as *mut c_void, buffer.len()) };
        if length < 0 {
            let error = std::io::Error::last_os_error();
            match error.kind() {
                // No NTB has been built/submitted; retry the TUN read via poll, not bulk OUT.
                std::io::ErrorKind::Interrupted => continue,
                // Readiness may have changed since poll; wait again without consuming a sequence.
                std::io::ErrorKind::WouldBlock => continue,
                _ => break Some(format!("NCM IPv6 tunnel read failed: {error}")),
            }
        }
        if length == 0 {
            std::thread::sleep(std::time::Duration::from_millis(1));
            continue;
        }
        let tun_packet = &buffer[..length as usize];
        let fixed = fix_neighbor_advertisement(tun_packet, &host_mac);
        let ipv6 = fixed.as_deref().unwrap_or(tun_packet);
        let Some(destination) = multicast_mac(ipv6).or(*shared.peer_mac.lock().unwrap()) else {
            if !waiting_logged {
                waiting_logged = true;
                callbacks.log(
                    env,
                    0,
                    &format!(
                        "ncm deferred outbound unicast bytes={length} until peer MAC is learned"
                    ),
                );
            }
            continue;
        };
        // As Ntb16Codec.build: the pad byte follows a 512-byte boundary whatever the endpoint's packet size.
        let Some(mut block) = ntb16_build(
            &ethernet_frame(&host_mac, &destination, ipv6),
            sequence,
            NTB_PAD_BOUNDARY,
        ) else {
            continue;
        };
        let opened = shared.link_opened_ns.load(Ordering::Relaxed) != 0;
        match write_ntb(
            &mut block,
            &mut sequence,
            opened,
            || control.closed(),
            |block, timeout| bulk(fd, endpoint, block.as_mut_ptr(), block.len(), timeout),
        ) {
            Ok(WriteOutcome::Sent) => {}
            Ok(WriteOutcome::Dropped) => {
                if !opened {
                    not_ready += 1;
                }
                continue;
            }
            Ok(WriteOutcome::Closed) => break None,
            Err(error) => break Some(error),
        }
        if !opened {
            shared
                .link_opened_ns
                .store(clock(libc::CLOCK_MONOTONIC), Ordering::Relaxed);
            callbacks.report(
                env,
                &format!("NCM bulk-out ready after {not_ready} dropped frames"),
            );
        }
        if first {
            first = false;
            callbacks.log(
                env,
                0,
                &format!("ncm first outbound ipv6 bytes={length} impl=rust"),
            );
        }
        shared.traffic.lock().unwrap().sent();
    };
    if !control.closed() {
        callbacks.ended(env, failure.as_deref());
    }
}

pub(crate) unsafe fn traffic(handle: i64, airplay_port: Option<u16>) -> String {
    engine(handle)
        .shared
        .traffic
        .lock()
        .unwrap()
        .summary(airplay_port)
}

pub(crate) unsafe fn attempt_since(handle: i64, port: u16, since_nanos: i64) -> bool {
    engine(handle)
        .shared
        .traffic
        .lock()
        .unwrap()
        .attempt_since(port, since_nanos)
}

pub(crate) unsafe fn link_opened(handle: i64) -> i64 {
    engine(handle).shared.link_opened_ns.load(Ordering::Relaxed)
}

pub(crate) unsafe fn stop(handle: i64) {
    if handle == 0 {
        return;
    }
    let engine = Box::from_raw(handle as *mut Engine);
    // Each thread closes its own fds as it ends. Poll wakes immediately; an in-flight synchronous
    // USB ioctl may outlive this call: Control::stop requests socket shutdown, not USB cancellation.
    engine.inbound.stop();
    engine.outbound.stop();
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bulk_completions_preserve_byte_counts_and_error_classification() {
        for bytes in [0, 1, 48, READ_CHUNK_BYTES] {
            assert_eq!(bulk_outcome(Ok(bytes)), BulkOutcome::Completed { bytes });
        }
        for errno in [
            libc::EINTR,
            libc::ETIMEDOUT,
            libc::EAGAIN,
            libc::ENODEV,
            libc::ESHUTDOWN,
            libc::EPIPE,
            libc::EIO,
        ] {
            let error = std::io::Error::from_raw_os_error(errno);
            let message = error.to_string();
            let expected = match errno {
                libc::EINTR => BulkOutcome::Interrupted,
                libc::ETIMEDOUT => BulkOutcome::TimedOut { message },
                _ => BulkOutcome::Failed { message },
            };
            assert_eq!(bulk_outcome(Err(error)), expected);
        }
        for kind in [
            std::io::ErrorKind::Interrupted,
            std::io::ErrorKind::TimedOut,
            std::io::ErrorKind::WouldBlock,
            std::io::ErrorKind::Other,
        ] {
            let error = std::io::Error::new(kind, "injected completion");
            let expected = if kind == std::io::ErrorKind::Interrupted {
                BulkOutcome::Interrupted
            } else {
                BulkOutcome::Failed {
                    message: error.to_string(),
                }
            };
            assert_eq!(bulk_outcome(Err(error)), expected);
        }
    }

    #[test]
    fn normalized_os_errors_keep_in_retry_and_out_drop_policies() {
        for (errno, retry_in, drop_open_out) in [
            (libc::EINTR, true, true),
            (libc::ETIMEDOUT, true, false),
            (libc::EAGAIN, false, false),
            (libc::ENODEV, false, false),
            (libc::ESHUTDOWN, false, false),
            (libc::EPIPE, false, false),
            (libc::EIO, false, false),
        ] {
            let message = std::io::Error::from_raw_os_error(errno).to_string();
            let mut calls = 0;
            let received = read_bulk(
                &mut [0; 64],
                || false,
                |_| {
                    calls += 1;
                    bulk_outcome(if calls == 1 {
                        Err(std::io::Error::from_raw_os_error(errno))
                    } else {
                        Ok(2)
                    })
                },
            );
            if retry_in {
                assert_eq!(received, Ok(Some(2)));
                assert_eq!(calls, 2);
            } else {
                assert_eq!(received, Err(message.clone()));
                assert_eq!(calls, 1);
            }
            for opened in [false, true] {
                let mut sequence = u16::MAX;
                let mut block = ntb16_build(&[1; 20], sequence, NTB_PAD_BOUNDARY).unwrap();
                let mut calls = 0;
                let sent = write_ntb(
                    &mut block,
                    &mut sequence,
                    opened,
                    || false,
                    |_, timeout| {
                        calls += 1;
                        assert_eq!(timeout, if opened { 2_000 } else { 20 });
                        bulk_outcome(Err(std::io::Error::from_raw_os_error(errno)))
                    },
                );
                if !opened || drop_open_out {
                    assert_eq!(sent, Ok(WriteOutcome::Dropped));
                } else {
                    assert_eq!(sent, Err(format!("NCM bulk-out failed: {message}")));
                }
                assert_eq!(calls, 1);
                assert_eq!(sequence, 0);
            }
        }
    }

    #[test]
    fn bulk_ioctl_failure_is_normalized_before_reaching_the_core() {
        let mut buffer = [0u8; 1];
        assert_eq!(
            bulk(-1, 0x81, buffer.as_mut_ptr(), buffer.len(), 1),
            BulkOutcome::Failed {
                message: std::io::Error::from_raw_os_error(libc::EBADF).to_string(),
            }
        );
    }
}
