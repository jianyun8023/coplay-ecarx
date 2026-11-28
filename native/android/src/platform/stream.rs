use crate::platform::jvm::{Attached, Env};
use carplay_core::media::packet::{Packet, PacketWriter};
use jni_sys::{jlong, jmethodID, jobject, jvalue};
use std::os::raw::c_int;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

pub struct Control {
    closed: AtomicBool,
    socket: Mutex<Option<c_int>>,
    wake: c_int,
}

impl Control {
    pub fn new(socket: c_int) -> Arc<Control> {
        let wake = unsafe { libc::eventfd(0, libc::EFD_CLOEXEC | libc::EFD_NONBLOCK) };
        Arc::new(Control {
            closed: AtomicBool::new(false),
            socket: Mutex::new(Some(socket)),
            wake,
        })
    }

    pub fn closed(&self) -> bool {
        self.closed.load(Ordering::Acquire)
    }

    pub fn wake_fd(&self) -> c_int {
        self.wake
    }

    pub fn socket(&self) -> Option<c_int> {
        *self.socket.lock().unwrap()
    }

    pub fn stop(&self) {
        self.closed.store(true, Ordering::Release);
        if self.wake >= 0 {
            let one: u64 = 1;
            unsafe { libc::write(self.wake, &one as *const u64 as *const _, 8) };
        }
        if let Some(fd) = *self.socket.lock().unwrap() {
            unsafe { libc::shutdown(fd, libc::SHUT_RDWR) };
        }
    }

    pub fn close_socket(&self) {
        if let Some(fd) = self.socket.lock().unwrap().take() {
            unsafe { libc::close(fd) };
        }
    }
}

impl Drop for Control {
    fn drop(&mut self) {
        self.close_socket();
        if self.wake >= 0 {
            unsafe { libc::close(self.wake) };
        }
    }
}

pub struct Callbacks {
    object: jobject,
    on_packet: jmethodID,
    on_audio_started: jmethodID,
    on_audio_wire: jmethodID,
    on_audio_clock: jmethodID,
    on_audio_queue: jmethodID,
    on_config: jmethodID,
    on_receiving: jmethodID,
    on_log: jmethodID,
    on_report: jmethodID,
    on_ended: jmethodID,
}

unsafe impl Send for Callbacks {}

impl Callbacks {
    pub fn new(env: Env, object: jobject) -> Option<Callbacks> {
        let class = env.object_class(object);
        if class.is_null() {
            return None;
        }
        let callbacks = Callbacks {
            object: env.new_global(object),
            on_packet: env.method(
                class,
                jni_member!(
                    virtual_method,
                    "run/jianyun/coplay/airplay/NativeStreamCallbacks",
                    "onPacket",
                    "(JIIJJ)V"
                ),
            ),
            on_audio_started: env.method(
                class,
                jni_member!(
                    virtual_method,
                    "run/jianyun/coplay/airplay/NativeStreamCallbacks",
                    "onAudioStarted",
                    "(I)V"
                ),
            ),
            on_audio_wire: env.method(
                class,
                jni_member!(
                    virtual_method,
                    "run/jianyun/coplay/airplay/NativeStreamCallbacks",
                    "onAudioWire",
                    "([B[BJI)V"
                ),
            ),
            on_audio_clock: env.method(
                class,
                jni_member!(
                    virtual_method,
                    "run/jianyun/coplay/airplay/NativeStreamCallbacks",
                    "onAudioClock",
                    "(I)V"
                ),
            ),
            on_audio_queue: env.method(
                class,
                jni_member!(
                    virtual_method,
                    "run/jianyun/coplay/airplay/NativeStreamCallbacks",
                    "onAudioQueueEvent",
                    "(IJJ)V"
                ),
            ),
            on_config: env.method(
                class,
                jni_member!(
                    virtual_method,
                    "run/jianyun/coplay/airplay/NativeStreamCallbacks",
                    "onConfig",
                    "([B)V"
                ),
            ),
            on_receiving: env.method(
                class,
                jni_member!(
                    virtual_method,
                    "run/jianyun/coplay/airplay/NativeStreamCallbacks",
                    "onReceiving",
                    "()V"
                ),
            ),
            on_log: env.method(
                class,
                jni_member!(
                    virtual_method,
                    "run/jianyun/coplay/airplay/NativeStreamCallbacks",
                    "onLog",
                    "(ILjava/lang/String;)V"
                ),
            ),
            on_report: env.method(
                class,
                jni_member!(
                    virtual_method,
                    "run/jianyun/coplay/airplay/NativeStreamCallbacks",
                    "onReport",
                    "(Ljava/lang/String;)V"
                ),
            ),
            on_ended: env.method(
                class,
                jni_member!(
                    virtual_method,
                    "run/jianyun/coplay/airplay/NativeStreamCallbacks",
                    "onEnded",
                    "(Ljava/lang/String;)V"
                ),
            ),
        };
        env.delete_local(class);
        let complete = !callbacks.object.is_null()
            && !callbacks.on_packet.is_null()
            && !callbacks.on_config.is_null()
            && !callbacks.on_receiving.is_null()
            && !callbacks.on_log.is_null()
            && !callbacks.on_report.is_null()
            && !callbacks.on_ended.is_null();
        let complete = complete
            && !callbacks.on_audio_started.is_null()
            && !callbacks.on_audio_wire.is_null()
            && !callbacks.on_audio_clock.is_null()
            && !callbacks.on_audio_queue.is_null();
        if complete {
            Some(callbacks)
        } else {
            env.delete_global(callbacks.object);
            None
        }
    }

    pub fn packet(&self, env: Env, handle: jlong, size: usize, flags: i32, a: i64, b: i64) {
        let args = [
            jvalue { j: handle },
            jvalue { i: size as i32 },
            jvalue { i: flags },
            jvalue { j: a },
            jvalue { j: b },
        ];
        env.call_void(self.object, self.on_packet, &args);
    }

    pub fn audio_started(&self, env: Env, sample: i32) {
        env.call_void(self.object, self.on_audio_started, &[jvalue { i: sample }]);
    }

    pub fn audio_clock(&self, env: Env, hz: i32) {
        env.call_void(self.object, self.on_audio_clock, &[jvalue { i: hz }]);
    }

    pub fn audio_queue_event(&self, env: Env, event: [i64; 3]) {
        env.call_void(
            self.object,
            self.on_audio_queue,
            &[
                jvalue { i: event[0] as i32 },
                jvalue { j: event[1] },
                jvalue { j: event[2] },
            ],
        );
    }

    pub fn audio_wire(
        &self,
        env: Env,
        wire: &[u8],
        opened: Option<&[u8]>,
        sample: u32,
        error: i32,
    ) {
        let wire = env.byte_array(wire);
        let opened = opened
            .map(|bytes| env.byte_array(bytes))
            .unwrap_or(std::ptr::null_mut());
        env.call_void(
            self.object,
            self.on_audio_wire,
            &[
                jvalue { l: wire },
                jvalue { l: opened },
                jvalue { j: sample as i64 },
                jvalue { i: error },
            ],
        );
        env.delete_local(opened);
        env.delete_local(wire);
    }

    pub fn config(&self, env: Env, bytes: &[u8]) {
        let array = env.byte_array(bytes);
        env.call_void(self.object, self.on_config, &[jvalue { l: array }]);
        env.delete_local(array);
    }

    pub fn receiving(&self, env: Env) {
        env.call_void(self.object, self.on_receiving, &[]);
    }

    pub fn log(&self, env: Env, level: i32, line: &str) {
        let text = env.string(line);
        env.call_void(
            self.object,
            self.on_log,
            &[jvalue { i: level }, jvalue { l: text }],
        );
        env.delete_local(text);
    }

    pub fn report(&self, env: Env, line: &str) {
        let text = env.string(line);
        env.call_void(self.object, self.on_report, &[jvalue { l: text }]);
        env.delete_local(text);
    }

    pub fn ended(&self, env: Env, error: Option<&str>) {
        let text = error.map(|e| env.string(e)).unwrap_or(std::ptr::null_mut());
        env.call_void(self.object, self.on_ended, &[jvalue { l: text }]);
        env.delete_local(text);
    }

    pub fn dispose(self, env: Env) {
        env.delete_global(self.object);
    }
}

pub fn spawn<F>(env: Env, name: &str, control: Arc<Control>, callbacks: Callbacks, body: F) -> jlong
where
    F: FnOnce(Env, &Control, &Callbacks) + Send + 'static,
{
    spawn_with(
        env,
        name,
        control,
        callbacks,
        body,
        Attached::current,
        |name, work| {
            std::thread::Builder::new()
                .name(name.to_string())
                .spawn(work)
        },
    )
}

fn spawn_with<F, A, S>(
    env: Env,
    name: &str,
    control: Arc<Control>,
    callbacks: Callbacks,
    body: F,
    attach: A,
    start: S,
) -> jlong
where
    F: FnOnce(Env, &Control, &Callbacks) + Send + 'static,
    A: FnOnce(&str) -> Option<Attached> + Send + 'static,
    S: FnOnce(&str, Box<dyn FnOnce() + Send>) -> std::io::Result<std::thread::JoinHandle<()>>,
{
    let thread_control = control.clone();
    let thread_name = name.to_string();
    let (ready_tx, ready_rx) = std::sync::mpsc::sync_channel(1);
    let (work_tx, work_rx) = std::sync::mpsc::sync_channel::<(Callbacks, F)>(1);
    let started = start(
        name,
        Box::new(move || {
            let Some(attached) = attach(&thread_name) else {
                return;
            };
            if ready_tx.send(()).is_err() {
                return;
            }
            let Ok((callbacks, body)) = work_rx.recv() else {
                return;
            };
            let callbacks = RunningCallbacks {
                callbacks,
                env: attached.env,
            };
            let socket = RunningSocket(&thread_control);
            body(attached.env, socket.0, &callbacks.callbacks);
        }),
    );
    if started.is_err() || ready_rx.recv().is_err() {
        control.socket.lock().unwrap().take();
        callbacks.dispose(env);
        return 0;
    }
    if let Err(error) = work_tx.send((callbacks, body)) {
        control.socket.lock().unwrap().take();
        error.0 .0.dispose(env);
        return 0;
    }
    Box::into_raw(Box::new(control)) as jlong
}

struct RunningSocket<'a>(&'a Control);
impl Drop for RunningSocket<'_> {
    fn drop(&mut self) {
        self.0.close_socket();
    }
}

struct RunningCallbacks {
    callbacks: Callbacks,
    env: Env,
}
impl Drop for RunningCallbacks {
    fn drop(&mut self) {
        self.env.delete_global(self.callbacks.object);
    }
}

pub unsafe fn release_handle(handle: jlong) {
    if handle != 0 {
        drop(unsafe { Box::from_raw(handle as *mut Arc<Control>) });
    }
}

pub unsafe fn stop(handle: jlong) {
    if handle == 0 {
        return;
    }
    let control = unsafe { Box::from_raw(handle as *mut Arc<Control>) };
    control.stop();
}

pub(crate) fn recv_exact(fd: c_int, out: &mut [u8]) -> Result<bool, std::io::Error> {
    unsafe { recv_exact_raw(fd, out.as_mut_ptr(), out.len()) }
}

pub(crate) fn recv_packet(
    fd: c_int,
    mut writer: PacketWriter,
) -> Result<Option<Box<Packet>>, std::io::Error> {
    let spare = writer.spare_capacity_mut();
    let len = spare.len();
    if !unsafe { recv_exact_raw(fd, spare.as_mut_ptr().cast(), len) }? {
        return Ok(None);
    }
    Ok(unsafe { writer.finish(len) })
}

unsafe fn recv_exact_raw(fd: c_int, out: *mut u8, len: usize) -> Result<bool, std::io::Error> {
    let mut done = 0usize;
    while done < len {
        let n = unsafe { libc::recv(fd, out.add(done) as *mut _, len - done, libc::MSG_WAITALL) };
        if n > 0 {
            done += n as usize;
        } else if n == 0 {
            return Ok(false);
        } else {
            let error = std::io::Error::last_os_error();
            if error.kind() == std::io::ErrorKind::Interrupted {
                continue;
            }
            return Err(error);
        }
    }
    Ok(true)
}

#[cfg(any(target_os = "android", target_os = "linux"))]
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_stop(
    _env: *mut jni_sys::JNIEnv,
    _class: jni_sys::jclass,
    handle: jni_sys::jlong,
) {
    unsafe { stop(handle) }
}

#[cfg(test)]
mod startup_tests {
    use super::*;
    use std::os::fd::{AsRawFd, FromRawFd, IntoRawFd, OwnedFd};
    use std::sync::atomic::AtomicUsize;

    static DELETED_GLOBALS: Mutex<Vec<usize>> = Mutex::new(Vec::new());
    static TEST_LOCK: Mutex<()> = Mutex::new(());

    extern "system" fn delete_global(_env: *mut jni_sys::JNIEnv, object: jobject) {
        DELETED_GLOBALS.lock().unwrap().push(object.addr());
    }

    fn failed_start(attach_fails: bool) {
        let _guard = TEST_LOCK.lock().unwrap();
        let mut functions: jni_sys::JNINativeInterface_ = unsafe { std::mem::zeroed() };
        functions.DeleteGlobalRef = Some(delete_global);
        let mut interface = &functions as *const _;
        let env = Env(&mut interface);
        let mut callback_identity = 0u8;
        let object = std::ptr::from_mut(&mut callback_identity).cast();
        let mut callbacks: Callbacks = unsafe { std::mem::zeroed() };
        callbacks.object = object;
        let fd = unsafe { libc::eventfd(0, libc::EFD_CLOEXEC) };
        assert!(fd >= 0);
        let caller_fd = unsafe { OwnedFd::from_raw_fd(fd) };
        let captured_fd = unsafe { libc::eventfd(0, libc::EFD_CLOEXEC) };
        assert!(captured_fd >= 0);
        struct Captured {
            fd: OwnedFd,
            dropped: Arc<AtomicUsize>,
        }
        impl Drop for Captured {
            fn drop(&mut self) {
                self.dropped.fetch_add(1, Ordering::SeqCst);
            }
        }
        let dropped = Arc::new(AtomicUsize::new(0));
        let captured = Captured {
            fd: unsafe { OwnedFd::from_raw_fd(captured_fd) },
            dropped: dropped.clone(),
        };
        let control = Control::new(fd);
        let handle = spawn_with(
            env,
            "fault-injected",
            control.clone(),
            callbacks,
            move |_, _, _| {
                let _ = captured.fd.as_raw_fd();
                drop(captured);
                panic!("body must not run");
            },
            |_| None,
            move |name, work| {
                if attach_fails {
                    std::thread::Builder::new().name(name.into()).spawn(work)
                } else {
                    Err(std::io::Error::from_raw_os_error(libc::EAGAIN))
                }
            },
        );
        assert_eq!(handle, 0);
        let deleted = std::mem::take(&mut *DELETED_GLOBALS.lock().unwrap());
        assert_eq!(deleted, [object.addr()]);
        assert!(
            unsafe { libc::fcntl(caller_fd.as_raw_fd(), libc::F_GETFD) } >= 0,
            "zero return must retain caller FD ownership"
        );
        assert_eq!(
            dropped.load(Ordering::SeqCst),
            1,
            "captured TUN resources must be dropped even without running body"
        );
        let fd = caller_fd.into_raw_fd();
        let replacement = unsafe { libc::eventfd(0, libc::EFD_CLOEXEC) };
        assert!(replacement >= 0);
        if replacement != fd {
            assert_eq!(unsafe { libc::dup2(replacement, fd) }, fd);
            unsafe {
                libc::close(replacement);
            }
        }
        let replacement = unsafe { OwnedFd::from_raw_fd(fd) };
        drop(control);
        assert!(unsafe { libc::fcntl(replacement.as_raw_fd(), libc::F_GETFD) } >= 0);
    }

    #[test]
    fn thread_spawn_failure_returns_socket_and_deletes_callbacks() {
        failed_start(false);
    }

    #[test]
    fn jvm_attach_failure_returns_socket_and_deletes_callbacks() {
        failed_start(true);
    }
}
