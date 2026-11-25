// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

//! Java byte arrays, exceptions and exported entry points for the primitive API.

use carplay_core::protocols::crypto::{
    controller_public_key, derive, ecdsa_der_to_raw, ecdsa_raw_to_der, ed25519_sign,
    ed25519_verify, random32, x25519_shared, KeyPair, Sha512, SignatureError, StreamKey, TAG_LEN,
};
use jni_sys::{
    jarray, jboolean, jbyteArray, jclass, jint, jobjectArray, JNIEnv, JNINativeInterface_,
};
use std::{ffi::CStr, ptr};

struct Java(*mut JNIEnv);

impl Java {
    fn calls(&self) -> &JNINativeInterface_ {
        // JNI supplies this thread's environment for the duration of the native call.
        unsafe { &**self.0 }
    }

    fn pending(&self) -> bool {
        unsafe { (self.calls().ExceptionCheck.unwrap())(self.0) != 0 }
    }

    fn fail<T>(&self, kind: &CStr, message: &CStr) -> Option<T> {
        if !self.pending() {
            let class = unsafe { (self.calls().FindClass.unwrap())(self.0, kind.as_ptr()) };
            if !class.is_null() {
                unsafe { (self.calls().ThrowNew.unwrap())(self.0, class, message.as_ptr()) };
            }
        }
        None
    }

    fn input_size(&self, input: jarray) -> Option<jint> {
        if input.is_null() {
            return self.fail(c"java/lang/NullPointerException", c"null crypto array");
        }
        Some(unsafe { (self.calls().GetArrayLength.unwrap())(self.0, input) })
    }

    fn get_region(
        &self,
        input: jbyteArray,
        start: jint,
        count: jint,
        destination: &mut [u8],
    ) -> Option<()> {
        // The JVM checks the source region before copying. For an invalid request the
        // destination can stay bounded by the actual source array's length.
        unsafe {
            (self.calls().GetByteArrayRegion.unwrap())(
                self.0,
                input,
                start,
                count,
                destination.as_mut_ptr().cast(),
            );
        }
        (!self.pending()).then_some(())
    }

    fn region(&self, input: jbyteArray, start: jint, count: jint) -> Option<Vec<u8>> {
        let size = self.input_size(input)?;
        let mut bytes = vec![0; count.clamp(0, size) as usize];
        self.get_region(input, start, count, &mut bytes)?;
        Some(bytes)
    }

    fn bytes(&self, input: jbyteArray) -> Option<Vec<u8>> {
        let size = self.input_size(input)?;
        let mut bytes = vec![0; size as usize];
        self.get_region(input, 0, size, &mut bytes)?;
        Some(bytes)
    }

    fn key_prefix(&self, input: jbyteArray) -> Option<[u8; 32]> {
        if self.input_size(input)? < 32 {
            return self.fail(
                c"java/lang/ArrayIndexOutOfBoundsException",
                c"Expected at least 32 key bytes",
            );
        }
        let mut prefix = [0; 32];
        self.get_region(input, 0, 32, &mut prefix)?;
        Some(prefix)
    }

    fn output(&self, bytes: &[u8]) -> Option<jbyteArray> {
        let Ok(size) = jint::try_from(bytes.len()) else {
            return self.fail(
                c"java/lang/OutOfMemoryError",
                c"crypto result exceeds Java byte array size",
            );
        };
        let array = unsafe { (self.calls().NewByteArray.unwrap())(self.0, size) };
        if array.is_null() {
            return None;
        }
        unsafe {
            (self.calls().SetByteArrayRegion.unwrap())(
                self.0,
                array,
                0,
                size,
                bytes.as_ptr().cast(),
            );
        }
        (!self.pending()).then_some(array)
    }

    fn returning<B: AsRef<[u8]>>(&self, compute: impl FnOnce() -> Option<B>) -> jbyteArray {
        compute()
            .and_then(|bytes| self.output(bytes.as_ref()))
            .unwrap_or(ptr::null_mut())
    }

    fn pair(&self, generate: impl FnOnce([u8; 32]) -> Option<KeyPair>) -> Option<jobjectArray> {
        let seed = random32(&super::secure_random::fill).or_else(|| {
            self.fail(
                c"java/lang/IllegalStateException",
                c"OS random source failed",
            )
        })?;
        let pair = generate(seed)?;
        let class = unsafe { (self.calls().FindClass.unwrap())(self.0, c"[B".as_ptr()) };
        if class.is_null() {
            return None;
        }
        let array =
            unsafe { (self.calls().NewObjectArray.unwrap())(self.0, 2, class, ptr::null_mut()) };
        if array.is_null() {
            return None;
        }
        for (index, bytes) in [pair.private.as_slice(), pair.public.as_slice()]
            .into_iter()
            .enumerate()
        {
            let element = self.output(bytes)?;
            unsafe {
                (self.calls().SetObjectArrayElement.unwrap())(
                    self.0,
                    array,
                    index as jint,
                    element,
                );
            }
            if self.pending() {
                return None;
            }
        }
        Some(array)
    }

    fn signature<T>(&self, conversion: Result<T, SignatureError>) -> Option<T> {
        match conversion {
            Ok(value) => Some(value),
            Err(reason) => {
                let message = match reason {
                    SignatureError::Syntax => c"Invalid ECDSA signature",
                    SignatureError::Integer => c"Invalid ECDSA integer",
                    SignatureError::RawSize => c"Expected 64-byte ECDSA signature",
                };
                self.fail(c"java/lang/IllegalArgumentException", message)
            }
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeCrypto_x25519Generate(
    env: *mut JNIEnv,
    _: jclass,
) -> jobjectArray {
    Java(env)
        .pair(|seed| Some(KeyPair::x25519(seed)))
        .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeCrypto_ed25519Generate(
    env: *mut JNIEnv,
    _: jclass,
) -> jobjectArray {
    let java = Java(env);
    java.pair(|seed| {
        KeyPair::ed25519(seed).or_else(|| {
            java.fail(
                c"java/lang/IllegalStateException",
                c"Ed25519 key generation failed",
            )
        })
    })
    .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeCrypto_x25519Shared(
    env: *mut JNIEnv,
    _: jclass,
    private: jbyteArray,
    peer: jbyteArray,
) -> jbyteArray {
    let java = Java(env);
    java.returning(|| {
        x25519_shared(java.key_prefix(private)?, java.key_prefix(peer)?).or_else(|| {
            java.fail(
                c"java/lang/IllegalStateException",
                c"X25519 agreement failed",
            )
        })
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeCrypto_ed25519Sign(
    env: *mut JNIEnv,
    _: jclass,
    seed: jbyteArray,
    data: jbyteArray,
) -> jbyteArray {
    let java = Java(env);
    java.returning(|| Some(ed25519_sign(&java.key_prefix(seed)?, &java.bytes(data)?)))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeCrypto_ed25519Verify(
    env: *mut JNIEnv,
    _: jclass,
    public: jbyteArray,
    data: jbyteArray,
    signature: jbyteArray,
) -> jboolean {
    let java = Java(env);
    let verify = || {
        if java.input_size(public)? < 32 {
            return None;
        }
        let mut prefix = [0; 32];
        java.get_region(public, 0, 32, &mut prefix)?;
        let key = controller_public_key(&prefix)?;
        Some(ed25519_verify(
            key,
            &java.bytes(data)?,
            &java.bytes(signature)?,
        ))
    };
    jboolean::from(verify().unwrap_or(false))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeCrypto_sha512(
    env: *mut JNIEnv,
    _: jclass,
    parts: jobjectArray,
) -> jbyteArray {
    let java = Java(env);
    java.returning(|| {
        let mut hash = Sha512::new();
        for index in 0..java.input_size(parts)? {
            let part = unsafe { (java.calls().GetObjectArrayElement.unwrap())(env, parts, index) };
            if java.pending() {
                return None;
            }
            let bytes = java.bytes(part);
            unsafe {
                (java.calls().DeleteLocalRef.unwrap())(env, part);
            }
            hash.update(&bytes?);
        }
        Some(hash.finish())
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeCrypto_hkdfSha512(
    env: *mut JNIEnv,
    _: jclass,
    input: jbyteArray,
    salt: jbyteArray,
    info: jbyteArray,
    length: jint,
) -> jbyteArray {
    let java = Java(env);
    java.returning(|| {
        if length < 0 {
            return java.fail(
                c"java/lang/NegativeArraySizeException",
                c"Negative HKDF length",
            );
        }
        if length > 255 * 64 {
            return java.fail(
                c"java/lang/IllegalArgumentException",
                c"HKDF may only be used for 255 * HashLen bytes of output",
            );
        }
        let mut derived = vec![0; length as usize];
        derive(
            &java.bytes(input)?,
            &java.bytes(salt)?,
            &java.bytes(info)?,
            &mut derived,
        );
        Some(derived)
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeCrypto_chachaSeal(
    env: *mut JNIEnv,
    _: jclass,
    key: jbyteArray,
    nonce: jbyteArray,
    plaintext: jbyteArray,
    aad: jbyteArray,
) -> jbyteArray {
    let java = Java(env);
    java.returning(|| {
        let raw = java.bytes(key)?;
        let nonce = java.bytes(nonce)?;
        let key = StreamKey::new(&raw).or_else(|| {
            java.fail(
                c"java/lang/IllegalArgumentException",
                c"ChaCha20 requires a 256 bit key",
            )
        })?;
        let nonce = nonce.try_into().ok().or_else(|| {
            java.fail(
                c"java/lang/IllegalArgumentException",
                c"ChaCha20Poly1305 nonce must be 96 bits",
            )
        })?;
        let size = java.input_size(plaintext)?;
        let mut wire = Vec::with_capacity(size as usize + TAG_LEN);
        wire.resize(size as usize, 0);
        java.get_region(plaintext, 0, size, &mut wire)?;
        let aad = java.bytes(aad)?;
        key.seal_owned(nonce, &aad, wire).or_else(|| {
            java.fail(
                c"java/lang/IllegalStateException",
                c"ChaCha20-Poly1305 encryption failed",
            )
        })
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_chachaOpen(
    env: *mut JNIEnv,
    _: jclass,
    key: jbyteArray,
    nonce: jbyteArray,
    aad: jbyteArray,
    aad_offset: jint,
    aad_len: jint,
    input: jbyteArray,
    input_offset: jint,
    input_len: jint,
    output: jbyteArray,
    output_offset: jint,
) -> jint {
    if input_len < TAG_LEN as jint || aad_len < 0 {
        return -2;
    }
    let java = Java(env);
    let open = || {
        let mut raw_key = [0; 32];
        let mut raw_nonce = [0; 12];
        java.input_size(key)?;
        java.get_region(key, 0, 32, &mut raw_key)?;
        java.input_size(nonce)?;
        java.get_region(nonce, 0, 12, &mut raw_nonce)?;
        let aad = java.region(aad, aad_offset, aad_len)?;
        let mut sealed = java.region(input, input_offset, input_len)?;
        let key = StreamKey::new(&raw_key)?;
        let Some(size) = key.open(raw_nonce, &aad, &mut sealed) else {
            return Some(-1);
        };
        if output.is_null() {
            return java.fail(c"java/lang/NullPointerException", c"null crypto output");
        }
        let size = size as jint;
        unsafe {
            (java.calls().SetByteArrayRegion.unwrap())(
                env,
                output,
                output_offset,
                size,
                sealed.as_ptr().cast(),
            );
        }
        (!java.pending()).then_some(size)
    };
    open().unwrap_or(-2)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeCrypto_ecdsaDerToRaw(
    env: *mut JNIEnv,
    _: jclass,
    der: jbyteArray,
) -> jbyteArray {
    let java = Java(env);
    java.returning(|| java.signature(ecdsa_der_to_raw(&java.bytes(der)?)))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeCrypto_ecdsaRawToDer(
    env: *mut JNIEnv,
    _: jclass,
    raw: jbyteArray,
) -> jbyteArray {
    let java = Java(env);
    java.returning(|| java.signature(ecdsa_raw_to_der(&java.bytes(raw)?)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pending_exception_bypasses_lookup_and_replacement() {
        unsafe extern "system" fn pending(_: *mut JNIEnv) -> jboolean {
            1
        }
        // No lookup, clear or throw functions: invoking any of them fails this test.
        let mut functions: JNINativeInterface_ = unsafe { std::mem::zeroed() };
        functions.ExceptionCheck = Some(pending);
        let mut env = &functions as JNIEnv;
        let java = Java(&mut env);
        assert!(java
            .fail::<()>(c"java/lang/IllegalStateException", c"unused")
            .is_none());
        assert!(java.signature::<()>(Err(SignatureError::Syntax)).is_none());
    }
}
