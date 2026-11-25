//! NCM engine JNI entry points. Engine policy and state remain in `carplay_core::transport::ncm`.

use super::ncm_engine::{self as engine, duplicate_inputs};
use crate::platform::jvm::Env;
use crate::platform::stream::Callbacks;
use jni_sys::{jbyteArray, jclass, jint, jlong, jobject, jstring, JNIEnv};
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};

/// Starts both directions; borrows the input FDs only until return, including failure.
/// Kotlin retains its managed descriptors; only the duplicates below belong to this engine.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_ncmStart(
    env: *mut JNIEnv,
    _class: jclass,
    usb_fd: jint,
    in_endpoint: jint,
    out_endpoint: jint,
    packet_size: jint,
    tun_fd: jint,
    host_mac: jbyteArray,
    callbacks_in: jobject,
    callbacks_out: jobject,
) -> jlong {
    let Ok((usb, tun)) = duplicate_inputs(usb_fd, tun_fd) else {
        return 0;
    };
    let e = Env(env);
    let mut mac = [0u8; 6];
    if host_mac.is_null() || e.array_len(host_mac) != 6 || !e.read_array(host_mac, 0, &mut mac) {
        return 0;
    }
    let usb_out = libc::dup(usb.as_raw_fd());
    if usb_out < 0 {
        return 0;
    }
    let usb_out = OwnedFd::from_raw_fd(usb_out);
    let tun_out = libc::dup(tun.as_raw_fd());
    if tun_out < 0 {
        return 0;
    }
    let tun_out = OwnedFd::from_raw_fd(tun_out);
    let Some(cb_in) = Callbacks::new(e, callbacks_in) else {
        return 0;
    };
    let Some(cb_out) = Callbacks::new(e, callbacks_out) else {
        cb_in.dispose(e);
        return 0;
    };
    engine::start(
        e,
        (usb, usb_out),
        (tun, tun_out),
        (in_endpoint as u32, out_endpoint as u32),
        packet_size,
        mac,
        (cb_in, cb_out),
    )
}

/// The traffic summary for the report (`NcmUsbBridge.trafficSummary`); `airplay_port` < 0 for none.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_ncmTraffic(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    airplay_port: jint,
) -> jstring {
    let port = (airplay_port >= 0).then_some(airplay_port as u16);
    Env(env).string(&engine::traffic(handle, port))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_ncmAttemptSince(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    port: jint,
    since_nanos: jlong,
) -> jni_sys::jboolean {
    engine::attempt_since(handle, port as u16, since_nanos) as jni_sys::jboolean
}

/// CLOCK_MONOTONIC (System.nanoTime) of the first accepted bulk-OUT frame, or 0.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_ncmLinkOpened(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) -> jlong {
    engine::link_opened(handle)
}

/// Requests both threads to stop and frees the handle; an in-flight bulk call keeps its timeout.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_ncmStop(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    engine::stop(handle);
}

#[cfg(test)]
mod startup_tests {
    use super::*;

    fn pipe() -> (OwnedFd, OwnedFd) {
        let mut fds = [-1; 2];
        assert_eq!(
            unsafe { libc::pipe2(fds.as_mut_ptr(), libc::O_CLOEXEC | libc::O_NONBLOCK) },
            0
        );
        unsafe { (OwnedFd::from_raw_fd(fds[0]), OwnedFd::from_raw_fd(fds[1])) }
    }

    fn assert_eof(read: &OwnedFd) {
        let mut byte = 0u8;
        assert_eq!(
            unsafe { libc::read(read.as_raw_fd(), (&mut byte as *mut u8).cast(), 1) },
            0,
            "a leaked duplicate would keep the pipe open (EAGAIN instead of EOF)"
        );
    }

    #[test]
    fn native_owns_duplicates_without_consuming_borrowed_inputs() {
        let (usb_read, usb) = pipe();
        let (tun_read, tun) = pipe();
        let (native_usb, native_tun) = duplicate_inputs(usb.as_raw_fd(), tun.as_raw_fd()).unwrap();
        assert_ne!(native_usb.as_raw_fd(), usb.as_raw_fd());
        assert_ne!(native_tun.as_raw_fd(), tun.as_raw_fd());
        drop(usb);
        drop(tun);
        assert!(unsafe { libc::fcntl(native_usb.as_raw_fd(), libc::F_GETFD) } >= 0);
        assert!(unsafe { libc::fcntl(native_tun.as_raw_fd(), libc::F_GETFD) } >= 0);
        drop(native_usb);
        drop(native_tun);
        assert_eof(&usb_read);
        assert_eof(&tun_read);
    }

    #[test]
    fn second_duplicate_failure_releases_only_the_first_native_duplicate() {
        let (read, caller) = pipe();
        assert!(duplicate_inputs(caller.as_raw_fd(), -1).is_err());
        assert!(unsafe { libc::fcntl(caller.as_raw_fd(), libc::F_GETFD) } >= 0);
        drop(caller);
        assert_eof(&read);
    }

    #[test]
    fn jni_start_failure_preserves_caller_fds_and_releases_both_native_copies() {
        let (usb_read, usb) = pipe();
        let (tun_read, tun) = pipe();
        let null = std::ptr::null_mut();
        let result = unsafe {
            Java_run_jianyun_coplay_airplay_NativeMedia_ncmStart(
                std::ptr::null_mut(),
                null,
                usb.as_raw_fd(),
                0x88,
                6,
                512,
                tun.as_raw_fd(),
                null,
                null,
                null,
            )
        };
        assert_eq!(result, 0);
        assert!(unsafe { libc::fcntl(usb.as_raw_fd(), libc::F_GETFD) } >= 0);
        assert!(unsafe { libc::fcntl(tun.as_raw_fd(), libc::F_GETFD) } >= 0);
        drop(usb);
        drop(tun);
        assert_eof(&usb_read);
        assert_eof(&tun_read);
    }
}
