mod logcat;
mod watchdog;

pub(super) use logcat::run as logcat;
pub(super) use watchdog::run as watchdog;

use crate::Result;
use std::{
    io,
    process::{Child, ExitStatus},
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
    thread,
    time::{Duration, Instant},
};

fn stop_signals() -> Result<Arc<AtomicBool>> {
    let stopped = Arc::new(AtomicBool::new(false));
    signal_hook::flag::register(signal_hook::consts::SIGINT, stopped.clone())?;
    signal_hook::flag::register(signal_hook::consts::SIGTERM, stopped.clone())?;
    Ok(stopped)
}

fn wait(
    child: &mut Child,
    deadline: Duration,
    stopped: &AtomicBool,
) -> io::Result<Option<ExitStatus>> {
    let started = Instant::now();
    loop {
        if let Some(status) = child.try_wait()? {
            return Ok(Some(status));
        }
        if stopped.load(Ordering::Relaxed) || started.elapsed() >= deadline {
            return Ok(None);
        }
        thread::sleep(Duration::from_millis(25));
    }
}
