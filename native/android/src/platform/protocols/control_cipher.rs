// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

//! ControlCipher handles, Java arrays, DTO construction and exception mapping.

use carplay_core::protocols::control_cipher::{ControlCipher, Error};
use jni_sys::{jbyteArray, jclass, jint, jlong, jobject, jvalue, JNIEnv, JNINativeInterface_};
use std::{ffi::CStr, ptr::null_mut};

struct Jni(*mut JNIEnv);

impl Jni {
    // Only entered with the environment supplied by the JVM on this calling thread.
    fn functions(&self) -> &JNINativeInterface_ {
        unsafe { &**self.0 }
    }

    fn exception_pending(&self) -> bool {
        unsafe { (self.functions().ExceptionCheck.unwrap())(self.0) != 0 }
    }

    fn throw(&self, class_name: &CStr, message: &CStr) {
        if self.exception_pending() {
            return;
        }

        let jni = self.functions();
        unsafe {
            let class = (jni.FindClass.unwrap())(self.0, class_name.as_ptr());
            if !class.is_null() {
                (jni.ThrowNew.unwrap())(self.0, class, message.as_ptr());
            }
        }
    }

    fn cipher_result<T>(&self, result: Result<T, Error>) -> Option<T> {
        result
            .map_err(|error| {
                let (class, message) = match error {
                    Error::InvalidKey => (
                        c"java/lang/IllegalArgumentException",
                        c"ChaCha20Poly1305 key must be 256 bits",
                    ),
                    Error::AuthFailed => (
                        c"javax/crypto/AEADBadTagException",
                        c"ChaCha20-Poly1305 tag mismatch",
                    ),
                    Error::SealFailed => (
                        c"java/lang/IllegalStateException",
                        c"ChaCha20-Poly1305 encryption failed",
                    ),
                };
                self.throw(class, message);
            })
            .ok()
    }

    unsafe fn read_bytes(&self, array: jbyteArray) -> Option<Vec<u8>> {
        if array.is_null() {
            self.throw(
                c"java/lang/IllegalArgumentException",
                c"ControlCipher byte array is null",
            );
            return None;
        }

        let jni = self.functions();
        let size = unsafe { (jni.GetArrayLength.unwrap())(self.0, array) };
        let mut bytes = vec![0; size as usize];
        unsafe {
            (jni.GetByteArrayRegion.unwrap())(self.0, array, 0, size, bytes.as_mut_ptr().cast());
        }
        (!self.exception_pending()).then_some(bytes)
    }

    fn write_bytes(&self, bytes: &[u8]) -> Option<jbyteArray> {
        let Ok(size) = jint::try_from(bytes.len()) else {
            self.throw(
                c"java/lang/OutOfMemoryError",
                c"ControlCipher output is too large for a byte array",
            );
            return None;
        };
        let jni = self.functions();
        let array = unsafe { (jni.NewByteArray.unwrap())(self.0, size) };
        if array.is_null() {
            return None;
        }
        unsafe {
            (jni.SetByteArrayRegion.unwrap())(self.0, array, 0, size, bytes.as_ptr().cast());
        }
        (!self.exception_pending()).then_some(array)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeControlCipher_create(
    env: *mut JNIEnv,
    _: jclass,
    read_key: jbyteArray,
    write_key: jbyteArray,
) -> jlong {
    let jni = Jni(env);
    let Some(read) = (unsafe { jni.read_bytes(read_key) }) else {
        return 0;
    };
    let Some(write) = (unsafe { jni.read_bytes(write_key) }) else {
        return 0;
    };
    Box::into_raw(Box::new(ControlCipher::new(&read, &write))) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeControlCipher_encrypt(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    plaintext: jbyteArray,
) -> jbyteArray {
    let jni = Jni(env);
    let result = || {
        let plain = unsafe { jni.read_bytes(plaintext) }?;
        // The Kotlin cipher monitor guards every access to this live owner.
        let cipher = unsafe { &mut *(handle as *mut ControlCipher) };
        let wire = jni.cipher_result(cipher.encrypt(&plain))?;
        jni.write_bytes(&wire.wire)
    };
    result().unwrap_or(null_mut())
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeControlCipher_decrypt(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    buffer: jbyteArray,
) -> jobject {
    let jni = Jni(env);
    let result = || {
        let wire = unsafe { jni.read_bytes(buffer) }?;
        let cipher = unsafe { &mut *(handle as *mut ControlCipher) };
        let decrypted = jni.cipher_result(cipher.decrypt(&wire))?;

        // The JVM releases the DTO class and array locals on return from this native call.
        let calls = jni.functions();
        let class = unsafe {
            (calls.FindClass.unwrap())(
                env,
                c"run/jianyun/coplay/airplay/ControlCipher$Decrypted".as_ptr(),
            )
        };
        if class.is_null() {
            return None;
        }
        let init = unsafe {
            (calls.GetMethodID.unwrap())(env, class, c"<init>".as_ptr(), c"([B[B)V".as_ptr())
        };
        if init.is_null() {
            return None;
        }
        let data = jni.write_bytes(&decrypted.data)?;
        let rest = if decrypted.consumed == 0 {
            buffer
        } else {
            jni.write_bytes(&wire[decrypted.consumed..])?
        };
        let fields = [jvalue { l: data }, jvalue { l: rest }];
        let object = unsafe { (calls.NewObjectA.unwrap())(env, class, init, fields.as_ptr()) };
        (!jni.exception_pending()).then_some(object)
    };
    result().unwrap_or(null_mut())
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeControlCipher_destroy(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    if handle != 0 {
        // The Kotlin close method can give up this Box only once, excluding all borrows.
        unsafe { drop(Box::from_raw(handle as *mut ControlCipher)) };
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::Cell;

    unsafe extern "system" fn pending(env: *mut JNIEnv) -> jni_sys::jboolean {
        let pending = &*(*(*env)).reserved0.cast::<Cell<jobject>>();
        u8::from(!pending.get().is_null())
    }

    unsafe extern "system" fn length(_: *mut JNIEnv, array: jni_sys::jarray) -> jint {
        (&*array.cast::<Vec<u8>>()).len() as jint
    }

    unsafe extern "system" fn read(
        _: *mut JNIEnv,
        array: jbyteArray,
        start: jint,
        length: jint,
        out: *mut i8,
    ) {
        let bytes = &*array.cast::<Vec<u8>>();
        std::ptr::copy_nonoverlapping(
            bytes.as_ptr().add(start as usize),
            out.cast(),
            length as usize,
        );
    }

    unsafe extern "system" fn allocation_failure(env: *mut JNIEnv, _: jint) -> jbyteArray {
        let pending = &*(*(*env)).reserved0.cast::<Cell<jobject>>();
        // A stable stand-in for the original VM Throwable; no throw/clear/lookup hooks exist.
        pending.set(std::ptr::dangling_mut::<jni_sys::_jobject>());
        null_mut()
    }

    unsafe extern "system" fn class_failure(
        env: *mut JNIEnv,
        _: *const std::ffi::c_char,
    ) -> jclass {
        allocation_failure(env, 0)
    }

    #[test]
    fn jni_materialization_failure_keeps_committed_counters_and_pending_exception() {
        let exception: Cell<jobject> = Cell::new(null_mut());
        let mut functions: JNINativeInterface_ = unsafe { std::mem::zeroed() };
        functions.reserved0 = std::ptr::from_ref(&exception).cast_mut().cast();
        functions.ExceptionCheck = Some(pending);
        functions.GetArrayLength = Some(length);
        functions.GetByteArrayRegion = Some(read);
        functions.NewByteArray = Some(allocation_failure);
        functions.FindClass = Some(class_failure);
        let mut env = &functions as JNIEnv;
        let mut sender = ControlCipher::new(&[7; 32], &[7; 32]);
        let mut receiver = ControlCipher::new(&[7; 32], &[7; 32]);
        let mut first = b"first".to_vec();
        let mut wire = sender.encrypt(&first).unwrap().wire;
        unsafe {
            assert!(Java_run_jianyun_coplay_airplay_NativeControlCipher_decrypt(
                &mut env,
                null_mut(),
                std::ptr::from_mut(&mut receiver) as jlong,
                std::ptr::from_mut(&mut wire).cast(),
            )
            .is_null());
        }
        let original = exception.get();
        assert!(!original.is_null());
        assert!(Jni(&mut env)
            .cipher_result::<()>(Err(Error::AuthFailed))
            .is_none());
        assert_eq!(exception.get(), original);
        let second = sender.encrypt(b"second").unwrap().wire;
        assert_eq!(receiver.decrypt(&second).unwrap().data, b"second");

        exception.set(null_mut());
        let mut writer = ControlCipher::new(&[7; 32], &[7; 32]);
        unsafe {
            assert!(Java_run_jianyun_coplay_airplay_NativeControlCipher_encrypt(
                &mut env,
                null_mut(),
                std::ptr::from_mut(&mut writer) as jlong,
                std::ptr::from_mut(&mut first).cast(),
            )
            .is_null());
        }
        assert_eq!(exception.get(), original);
        assert_eq!(writer.encrypt(b"second").unwrap().wire, second);
    }
}
