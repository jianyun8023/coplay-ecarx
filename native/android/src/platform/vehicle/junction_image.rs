use carplay_core::vehicle::junction_image::{Decision, JunctionImageState, RgbaFrame};
use jni_sys::{jboolean, jclass, jint, jlong, jobject, JNIEnv, JNI_FALSE, JNI_TRUE};

const IGNORE: jlong = 0;
const HIDE: jlong = 1;
const REUSE: jlong = 2;
const RENDER: jlong = 3;

fn pack(decision: Decision) -> jlong {
    match decision {
        Decision::Ignore => IGNORE,
        Decision::Hide => HIDE,
        Decision::Reuse { .. } => REUSE,
        Decision::Render { size, .. } => {
            match (u16::try_from(size.width), u16::try_from(size.height)) {
                (Ok(width), Ok(height)) => {
                    RENDER | jlong::from(width) << 8 | jlong::from(height) << 24
                }
                _ => HIDE,
            }
        }
    }
}

unsafe fn state<'a>(handle: jlong) -> Option<&'a mut JunctionImageState> {
    unsafe { (handle as *mut JunctionImageState).as_mut() }
}

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_hud_NativeJunctionImage_create(
    _: *mut JNIEnv,
    _: jclass,
) -> jlong {
    Box::into_raw(Box::new(JunctionImageState::new())) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeJunctionImage_sample(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    buffer: jobject,
    width: jint,
    height: jint,
    stride: jint,
    sample_ns: jlong,
    now_ns: jlong,
) -> jlong {
    let Some(state) = (unsafe { state(handle) }) else {
        return HIDE;
    };
    let layout = (
        usize::try_from(width),
        usize::try_from(height),
        usize::try_from(stride),
    );
    let pixels = match layout {
        (Ok(_), Ok(_), Ok(_)) => crate::platform::jvm::Env(env).direct_buffer(buffer),
        _ => None,
    };
    let frame = match (layout, pixels) {
        ((Ok(width), Ok(height), Ok(stride)), Some((address, capacity))) => {
            let data = unsafe { std::slice::from_raw_parts(address as *const u8, capacity) };
            RgbaFrame::new(data, width, height, stride)
        }
        _ => None,
    };
    pack(state.sample(frame.as_ref(), sample_ns, now_ns))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeJunctionImage_render(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    bitmap: jobject,
) -> jboolean {
    let Some(state) = (unsafe { state(handle) }) else {
        return JNI_FALSE;
    };
    let written = if bitmap.is_null() {
        state.render(None)
    } else {
        unsafe { render_bitmap(env, state, bitmap) }
    };
    if written {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[cfg(target_os = "android")]
unsafe fn render_bitmap(env: *mut JNIEnv, state: &mut JunctionImageState, bitmap: jobject) -> bool {
    use crate::platform::ndk::{
        AndroidBitmapInfo, AndroidBitmap_getInfo, AndroidBitmap_lockPixels,
        AndroidBitmap_unlockPixels, ANDROID_BITMAP_FORMAT_RGBA_8888, ANDROID_BITMAP_RESULT_SUCCESS,
    };
    use carplay_core::vehicle::junction_image::RenderTarget;

    let mut info = AndroidBitmapInfo::default();
    if unsafe { AndroidBitmap_getInfo(env, bitmap, &mut info) } != ANDROID_BITMAP_RESULT_SUCCESS
        || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
    {
        return state.render(None);
    }
    let (width, height, stride) = (
        info.width as usize,
        info.height as usize,
        info.stride as usize,
    );
    let Some(len) = stride.checked_mul(height) else {
        return state.render(None);
    };
    let mut address = std::ptr::null_mut();
    if unsafe { AndroidBitmap_lockPixels(env, bitmap, &mut address) }
        != ANDROID_BITMAP_RESULT_SUCCESS
    {
        return state.render(None);
    }
    let written = if address.is_null() {
        state.render(None)
    } else {
        let pixels = unsafe { std::slice::from_raw_parts_mut(address as *mut u8, len) };
        state.render(Some(RenderTarget {
            pixels,
            width,
            height,
            stride,
        }))
    };
    if unsafe { AndroidBitmap_unlockPixels(env, bitmap) } != ANDROID_BITMAP_RESULT_SUCCESS {
        state.render(None);
        return false;
    }
    written
}

#[cfg(not(target_os = "android"))]
unsafe fn render_bitmap(_: *mut JNIEnv, state: &mut JunctionImageState, _: jobject) -> bool {
    state.render(None)
}

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_hud_NativeJunctionImage_destroy(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(unsafe { Box::from_raw(handle as *mut JunctionImageState) });
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use carplay_core::vehicle::junction_image::{Bounds, Junction, JunctionKind, OutputSize};

    #[test]
    fn packs_render_size_and_rejects_oversized_output() {
        let junction = Junction {
            kind: JunctionKind::StreetPhoto,
            bounds: Bounds {
                x: 0,
                y: 0,
                width: 1,
                height: 1,
            },
        };
        let render = |width, height| {
            pack(Decision::Render {
                junction,
                size: OutputSize { width, height },
                visible_until_ns: 0,
            })
        };
        let packed = render(330, 209);
        assert_eq!(packed & 0xff, RENDER);
        assert_eq!((packed >> 8) & 0xffff, 330);
        assert_eq!((packed >> 24) & 0xffff, 209);
        assert_eq!(render(330, 65_536), HIDE);
        assert_eq!(pack(Decision::Ignore), IGNORE);
        assert_eq!(pack(Decision::Hide), HIDE);
        assert_eq!(
            pack(Decision::Reuse {
                junction,
                visible_until_ns: 0
            }),
            REUSE
        );
    }

    #[test]
    fn missing_handle_or_buffer_hides_without_reading() {
        unsafe {
            assert_eq!(
                Java_run_jianyun_coplay_hud_NativeJunctionImage_sample(
                    std::ptr::null_mut(),
                    std::ptr::null_mut(),
                    0,
                    std::ptr::null_mut(),
                    640,
                    360,
                    2560,
                    1,
                    0,
                ),
                HIDE
            );
        }
        let handle = Java_run_jianyun_coplay_hud_NativeJunctionImage_create(
            std::ptr::null_mut(),
            std::ptr::null_mut(),
        );
        unsafe {
            assert_eq!(
                Java_run_jianyun_coplay_hud_NativeJunctionImage_sample(
                    std::ptr::null_mut(),
                    std::ptr::null_mut(),
                    handle,
                    std::ptr::null_mut(),
                    -1,
                    360,
                    2560,
                    1,
                    0,
                ),
                HIDE
            );
            assert_eq!(
                Java_run_jianyun_coplay_hud_NativeJunctionImage_render(
                    std::ptr::null_mut(),
                    std::ptr::null_mut(),
                    handle,
                    std::ptr::null_mut(),
                ),
                JNI_FALSE
            );
        }
        Java_run_jianyun_coplay_hud_NativeJunctionImage_destroy(
            std::ptr::null_mut(),
            std::ptr::null_mut(),
            handle,
        );
    }
}
