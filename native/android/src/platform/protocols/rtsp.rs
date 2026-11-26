// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

use crate::platform::jvm::Env;
use carplay_core::protocols::control_cipher::{ControlCipher, Error as CipherError};
use carplay_core::protocols::rtsp::{parse, response, Input, Request};
use jni_sys::{
    jbyteArray, jclass, jint, jlong, jmethodID, jobject, jobjectArray, jstring, jvalue, JNIEnv,
};
use std::ffi::{CStr, CString};
use std::ptr::null_mut;

unsafe fn pending(env: Env) -> bool {
    ((**env.0).ExceptionCheck.unwrap())(env.0) != 0
}

unsafe fn class(env: Env, name: &CStr) -> Option<jclass> {
    let value = ((**env.0).FindClass.unwrap())(env.0, name.as_ptr());
    (!value.is_null()).then_some(value)
}

unsafe fn method(env: Env, owner: jclass, name: &CStr, signature: &CStr) -> Option<jmethodID> {
    let id = ((**env.0).GetMethodID.unwrap())(env.0, owner, name.as_ptr(), signature.as_ptr());
    (!id.is_null()).then_some(id)
}

unsafe fn fail(env: Env, name: &CStr, message: &str) {
    if !pending(env) {
        if let (Some(exception), Ok(message)) = (class(env, name), CString::new(message)) {
            ((**env.0).ThrowNew.unwrap())(env.0, exception, message.as_ptr());
        }
    }
}

unsafe fn byte_prefix(env: Env, array: jbyteArray, len: usize) -> Option<Vec<u8>> {
    let mut bytes = vec![0; len];
    ((**env.0).GetByteArrayRegion.unwrap())(
        env.0,
        array,
        0,
        len as jint,
        bytes.as_mut_ptr().cast(),
    );
    (!pending(env)).then_some(bytes)
}

unsafe fn java_bytes(env: Env, bytes: &[u8]) -> Option<jbyteArray> {
    let size = jint::try_from(bytes.len()).ok()?;
    let f = &**env.0;
    let array = (f.NewByteArray.unwrap())(env.0, size);
    if array.is_null() {
        return None;
    }
    (f.SetByteArrayRegion.unwrap())(env.0, array, 0, size, bytes.as_ptr().cast());
    (!pending(env)).then_some(array)
}

unsafe fn java_string(env: Env, text: &str) -> Option<jstring> {
    let units: Vec<u16> = text.encode_utf16().collect();
    let string = ((**env.0).NewString.unwrap())(env.0, units.as_ptr(), units.len() as jint);
    (!string.is_null()).then_some(string)
}

unsafe fn rust_string(env: Env, string: jstring) -> Option<String> {
    let f = &**env.0;
    let len = (f.GetStringLength.unwrap())(env.0, string);
    let mut units = vec![0; len as usize];
    (f.GetStringRegion.unwrap())(env.0, string, 0, len, units.as_mut_ptr());
    (!pending(env)).then(|| String::from_utf16_lossy(&units))
}

unsafe fn construct(env: Env, owner: jclass, init: jmethodID, args: &[jvalue]) -> Option<jobject> {
    let object = ((**env.0).NewObjectA.unwrap())(env.0, owner, init, args.as_ptr());
    (!pending(env) && !object.is_null()).then_some(object)
}

unsafe fn java_parsed(env: Env, requests: &[Request<'_>], rest: &[u8]) -> Option<jobject> {
    let list_type = class(env, c"java/util/ArrayList")?;
    let list_init = method(env, list_type, c"<init>", c"(I)V")?;
    let add = method(env, list_type, c"add", c"(Ljava/lang/Object;)Z")?;
    let map_type = class(env, c"java/util/HashMap")?;
    let map_init = method(env, map_type, c"<init>", c"()V")?;
    let put = method(
        env,
        map_type,
        c"put",
        c"(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
    )?;
    let request_type = class(env, c"run/jianyun/coplay/airplay/RtspMessage$Request")?;
    let (name, descriptor) = jni_member!(
        method,
        "run/jianyun/coplay/airplay/RtspMessage$Request",
        c"<init>",
        c"(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/util/Map;[B)V"
    );
    let request_init = method(env, request_type, name, descriptor)?;
    let list = construct(
        env,
        list_type,
        list_init,
        &[jvalue {
            i: requests.len() as jint,
        }],
    )?;
    let f = &**env.0;

    for request in requests {
        if (f.PushLocalFrame.unwrap())(env.0, 12) < 0 {
            return None;
        }
        let headers = construct(env, map_type, map_init, &[])?;
        for (key, value) in &request.headers {
            let key = java_string(env, key)?;
            let value = java_string(env, value)?;
            let args = [jvalue { l: key }, jvalue { l: value }];
            let previous = (f.CallObjectMethodA.unwrap())(env.0, headers, put, args.as_ptr());
            if pending(env) {
                return None;
            }
            env.delete_local(previous);
            env.delete_local(value);
            env.delete_local(key);
        }
        let fields = [
            jvalue {
                l: java_string(env, &request.method)?,
            },
            jvalue {
                l: java_string(env, &request.path)?,
            },
            jvalue {
                l: java_string(env, &request.protocol)?,
            },
            jvalue { l: headers },
            jvalue {
                l: java_bytes(env, request.body)?,
            },
        ];
        let entry = construct(env, request_type, request_init, &fields)?;
        (f.CallBooleanMethodA.unwrap())(env.0, list, add, &jvalue { l: entry });
        if pending(env) {
            return None;
        }
        (f.PopLocalFrame.unwrap())(env.0, null_mut());
    }

    let parsed_type = class(env, c"run/jianyun/coplay/airplay/RtspMessage$Parsed")?;
    let (name, descriptor) = jni_member!(
        method,
        "run/jianyun/coplay/airplay/RtspMessage$Parsed",
        c"<init>",
        c"(Ljava/util/List;[B)V"
    );
    let parsed_init = method(env, parsed_type, name, descriptor)?;
    construct(
        env,
        parsed_type,
        parsed_init,
        &[
            jvalue { l: list },
            jvalue {
                l: java_bytes(env, rest)?,
            },
        ],
    )
}

unsafe fn protocol_result<T>(env: Env, result: Result<T, String>) -> Option<T> {
    result
        .map_err(|message| fail(env, c"java/net/ProtocolException", &message))
        .ok()
}

unsafe fn response_fields(env: Env, fields: jobjectArray) -> Option<Vec<(String, String)>> {
    let size = env.array_len(fields);
    if !size.is_multiple_of(2) {
        fail(
            env,
            c"java/lang/IllegalArgumentException",
            "RTSP headers must be pairs",
        );
        return None;
    }
    let field = |index: usize| {
        let string = ((**env.0).GetObjectArrayElement.unwrap())(env.0, fields, index as jint);
        if string.is_null() {
            fail(
                env,
                c"java/lang/IllegalArgumentException",
                "RTSP header is null",
            );
            return None;
        }
        let text = rust_string(env, string);
        env.delete_local(string);
        text
    };
    let mut pairs = Vec::with_capacity(size / 2);
    for index in (0..size).step_by(2) {
        pairs.push((field(index)?, field(index + 1)?));
    }
    Some(pairs)
}

unsafe fn feed(
    env: Env,
    input: &mut Input,
    array: jbyteArray,
    count: jint,
    cipher: Option<&mut ControlCipher>,
) -> Option<jobject> {
    if array.is_null() {
        return None;
    }
    if count < 0 || count as usize > env.array_len(array) {
        fail(
            env,
            c"java/lang/IllegalArgumentException",
            "RTSP input count outside buffer",
        );
        return None;
    }
    let chunk = byte_prefix(env, array, count as usize)?;
    if let Err(error) = input.receive(&chunk, cipher) {
        let (exception, detail) = match error {
            CipherError::AuthFailed => (
                c"javax/crypto/AEADBadTagException",
                "ChaCha20-Poly1305 tag mismatch",
            ),
            CipherError::InvalidKey => (
                c"java/lang/IllegalArgumentException",
                "ChaCha20Poly1305 key must be 256 bits",
            ),
            CipherError::SealFailed => (
                c"java/lang/IllegalStateException",
                "ChaCha20-Poly1305 encryption failed",
            ),
        };
        fail(env, exception, detail);
        return None;
    }

    let result = input.deliver(|messages| java_parsed(env, messages, &[]));
    protocol_result(env, result).flatten()
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeRtsp_parse(
    raw: *mut JNIEnv,
    _: jclass,
    buffer: jbyteArray,
) -> jobject {
    let env = Env(raw);
    if buffer.is_null() {
        fail(
            env,
            c"java/lang/IllegalArgumentException",
            "RTSP buffer is null",
        );
        return null_mut();
    }
    let result = (|| {
        let bytes = byte_prefix(env, buffer, env.array_len(buffer))?;
        let parsed = protocol_result(env, parse(&bytes))?;
        java_parsed(env, &parsed.messages, parsed.rest)
    })();
    result.unwrap_or(null_mut())
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeRtsp_response(
    raw: *mut JNIEnv,
    _: jclass,
    protocol: jstring,
    status: jint,
    reason: jstring,
    cseq: jstring,
    headers: jobjectArray,
    body: jbyteArray,
) -> jbyteArray {
    let env = Env(raw);
    if protocol.is_null() || headers.is_null() || body.is_null() {
        fail(
            env,
            c"java/lang/IllegalArgumentException",
            "RTSP response argument is null",
        );
        return null_mut();
    }
    let result = (|| {
        let fields = response_fields(env, headers)?;
        let protocol = rust_string(env, protocol)?;
        let reason = if reason.is_null() {
            None
        } else {
            Some(rust_string(env, reason)?)
        };
        let cseq = if cseq.is_null() {
            None
        } else {
            Some(rust_string(env, cseq)?)
        };
        let body = byte_prefix(env, body, env.array_len(body))?;
        java_bytes(
            env,
            &response(
                &protocol,
                status,
                reason.as_deref(),
                cseq.as_deref(),
                fields,
                &body,
            ),
        )
    })();
    result.unwrap_or(null_mut())
}

#[no_mangle]
pub extern "system" fn Java_run_jianyun_coplay_airplay_NativeRtsp_inputCreate(
    _: *mut JNIEnv,
    _: jclass,
) -> jlong {
    Box::into_raw(Box::<Input>::default()) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeRtsp_inputDestroy(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut Input));
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeRtsp_inputEncryptedBytes(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) -> jint {
    let Some(input) = (handle as *const Input).as_ref() else {
        return 0;
    };
    input.pending_encrypted_len() as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeRtsp_inputFeed(
    raw: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    buffer: jbyteArray,
    count: jint,
    cipher: jlong,
) -> jobject {
    let Some(target) = (handle as *mut Input).as_mut() else {
        crate::platform::jvm::Env(raw).throw_illegal_state("Native handle is closed");
        return std::ptr::null_mut();
    };
    feed(
        Env(raw),
        target,
        buffer,
        count,
        (cipher as *mut ControlCipher).as_mut(),
    )
    .unwrap_or(null_mut())
}
