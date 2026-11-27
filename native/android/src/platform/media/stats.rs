#[cfg(any(target_os = "android", target_os = "linux"))]
use carplay_core::media::stats::Clock;

#[cfg(any(target_os = "android", target_os = "linux"))]
pub(crate) struct SystemClock;

#[cfg(any(target_os = "android", target_os = "linux"))]
impl Clock for SystemClock {
    fn now_ns(&self) -> i64 {
        clock(libc::CLOCK_MONOTONIC)
    }
    fn thread_cpu_ns(&self) -> i64 {
        clock(libc::CLOCK_THREAD_CPUTIME_ID)
    }
}

pub(crate) fn clock(id: libc::clockid_t) -> i64 {
    let mut ts = libc::timespec {
        tv_sec: 0,
        tv_nsec: 0,
    };
    if unsafe { libc::clock_gettime(id, &mut ts) } != 0 {
        return -1;
    }
    #[cfg(target_pointer_width = "64")]
    let nanos = ts.tv_sec * 1_000_000_000 + ts.tv_nsec;
    #[cfg(target_pointer_width = "32")]
    let nanos = i64::from(ts.tv_sec) * 1_000_000_000 + i64::from(ts.tv_nsec);
    nanos
}
