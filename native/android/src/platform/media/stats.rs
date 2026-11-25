//! OS clocks for receive statistics and platform media/transport timestamps.

use carplay_core::media::stats::Clock;

pub(crate) struct SystemClock;

impl Clock for SystemClock {
    fn now_ns(&self) -> i64 {
        clock(libc::CLOCK_MONOTONIC)
    }
    fn thread_cpu_ns(&self) -> i64 {
        clock(libc::CLOCK_THREAD_CPUTIME_ID)
    }
}

/// `System.nanoTime()` on Android reads CLOCK_MONOTONIC, so arrival times compare with Kotlin's.
pub(crate) fn clock(id: libc::clockid_t) -> i64 {
    let mut ts = libc::timespec {
        tv_sec: 0,
        tv_nsec: 0,
    };
    if unsafe { libc::clock_gettime(id, &mut ts) } != 0 {
        return -1;
    }
    ts.tv_sec as i64 * 1_000_000_000 + ts.tv_nsec as i64
}
