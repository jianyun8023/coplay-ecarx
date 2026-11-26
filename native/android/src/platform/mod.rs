macro_rules! jni_member {
    ($kind:ident, $owner:literal, $name:literal, $descriptor:literal $(,)?) => {
        ($name, $descriptor)
    };
    ($kind:ident, $owner:literal, $name:literal, $descriptor:literal, $lookup:expr, $env:expr, $class:expr $(,)?) => {
        ($lookup)($env, $class, $name.as_ptr(), $descriptor.as_ptr())
    };
}

macro_rules! jni_throw_class {
    ($owner:literal) => {
        $owner
    };
}

macro_rules! jni_platform_lookup {
    ($owner:literal, $lookup:expr $(,)?) => {
        $lookup
    };
}

#[deny(unsafe_op_in_unsafe_fn)]
pub mod jvm;
mod media;
mod protocols;
mod session;
mod transport;
mod vehicle;

#[cfg(target_os = "android")]
#[deny(unsafe_op_in_unsafe_fn)]
pub mod ndk;
#[cfg(any(target_os = "android", target_os = "linux"))]
#[deny(unsafe_op_in_unsafe_fn)]
pub mod stream;
