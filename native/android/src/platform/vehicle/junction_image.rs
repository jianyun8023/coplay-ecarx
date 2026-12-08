use carplay_core::vehicle::frame::Rgba;
use carplay_core::vehicle::junction_image::{Decision, JunctionImageState};
use jni_sys::{jboolean, jclass, jint, jlong, jlongArray, jobject, JNIEnv, JNI_FALSE, JNI_TRUE};

const IGNORE: jint = 0;
const HIDE: jint = 1;
const REUSE: jint = 2;
const RENDER: jint = 3;
const RESULT_WORDS: usize = 3;

fn encode(decision: Decision) -> (jint, [i64; RESULT_WORDS]) {
    match decision {
        Decision::Ignore => (IGNORE, [0; RESULT_WORDS]),
        Decision::Hide => (HIDE, [0; RESULT_WORDS]),
        Decision::Reuse {
            visible_until_ns, ..
        } => (REUSE, [visible_until_ns, 0, 0]),
        Decision::Render {
            size,
            visible_until_ns,
            ..
        } => match (i32::try_from(size.width), i32::try_from(size.height)) {
            (Ok(width), Ok(height)) => (
                RENDER,
                [visible_until_ns, i64::from(width), i64::from(height)],
            ),
            _ => (HIDE, [0; RESULT_WORDS]),
        },
    }
}

unsafe fn result_array(env: *mut JNIEnv, result: jlongArray) -> bool {
    !result.is_null()
        && unsafe { ((**env).GetArrayLength.unwrap())(env, result) } == RESULT_WORDS as jint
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
    result: jlongArray,
) -> jint {
    let Some(state) = (unsafe { state(handle) }) else {
        return HIDE;
    };
    if !unsafe { result_array(env, result) } {
        return HIDE;
    }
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
            Rgba::new(data, width, height, stride)
        }
        _ => None,
    };
    let (code, words) = encode(state.sample(frame.as_ref(), sample_ns, now_ns));
    if matches!(code, REUSE | RENDER) {
        unsafe {
            ((**env).SetLongArrayRegion.unwrap())(
                env,
                result,
                0,
                RESULT_WORDS as jint,
                words.as_ptr(),
            );
        }
    }
    code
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
    use carplay_core::vehicle::junction_image::{Bounds, Junction, JunctionKind, Size};

    #[test]
    fn encodes_deadline_and_render_size() {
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
            encode(Decision::Render {
                junction,
                size: Size { width, height },
                visible_until_ns: 900,
            })
        };
        assert_eq!(render(330, 209), (RENDER, [900, 330, 209]));
        assert_eq!(render(330, 1 << 31), (HIDE, [0; RESULT_WORDS]));
        assert_eq!(
            encode(Decision::Reuse {
                junction,
                visible_until_ns: 700
            }),
            (REUSE, [700, 0, 0])
        );
        assert_eq!(encode(Decision::Ignore).0, IGNORE);
        assert_eq!(encode(Decision::Hide).0, HIDE);
    }

    #[test]
    fn missing_handle_or_result_hides_without_reading() {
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
                    std::ptr::null_mut(),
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
                    640,
                    360,
                    2560,
                    1,
                    0,
                    std::ptr::null_mut(),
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
