//! Domain platform bridges, JVM callbacks, native codecs and shared socket-worker lifetimes.

pub mod jvm;
// Declared up front so owner splits for different domains can run in parallel without editing
// this assembly file; each domain registers its own owners in its mod.rs.
mod media;
mod protocols;
mod session;
mod transport;
mod vehicle;

#[cfg(target_os = "android")]
pub mod ndk;
#[cfg(any(target_os = "android", target_os = "linux"))]
pub mod stream;
