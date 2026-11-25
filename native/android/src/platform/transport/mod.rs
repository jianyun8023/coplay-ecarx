//! transport platform bridges. Policy and state remain in `carplay_core::transport`.

mod lockdown;
#[cfg(any(target_os = "android", target_os = "linux"))]
mod ncm;
#[cfg(any(target_os = "android", target_os = "linux"))]
mod ncm_engine;
#[cfg(not(target_os = "android"))]
mod ncm_host_test;
mod usbmux;
