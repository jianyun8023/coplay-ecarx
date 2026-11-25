//! media platform bridges. Policy and state remain in `carplay_core::media`.

mod aac;
mod aaudio;
mod buffered;
mod capture;
mod clock_trim;
mod codec;
mod echo;
mod flow;
mod health;
mod output_lease;
mod pacing;
pub(crate) mod packet;
mod packetizer;
mod queue;
#[cfg(any(target_os = "android", target_os = "linux"))]
mod receiver;
mod renderer;
mod route;
mod routing;
mod scheduler;
mod selection;
mod selection_configuration;
pub(crate) mod stats;
mod uplink;
#[cfg(target_os = "android")]
mod vpipe;
