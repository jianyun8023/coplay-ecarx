//! media platform bridges. Policy and state remain in `crate::media`.

mod aaudio;
mod buffered;
mod clock_trim;
mod health;
mod output_lease;
pub(crate) mod packet;
mod queue;
#[cfg(any(target_os = "android", target_os = "linux"))]
mod receiver;
mod route;
mod routing;
mod scheduler;
