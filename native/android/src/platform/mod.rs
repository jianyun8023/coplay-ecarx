pub mod jvm;
mod media;
mod protocols;
mod session;
mod transport;
mod vehicle;

#[cfg(target_os = "android")]
pub mod ndk;
#[cfg(any(target_os = "android", target_os = "linux"))]
pub mod stream;
