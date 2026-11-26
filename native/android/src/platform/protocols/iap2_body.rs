use carplay_core::protocols::iap2_body::{
    encode_parameter_list, parse_parameter_list, validate_builder, Field, FieldSpec, SchemaError,
};
use jni_sys::{jbyteArray, jclass, jint, jintArray, jobjectArray, jvalue, JNIEnv};
use std::ptr::null_mut;

pub(crate) unsafe fn throw(env: *mut JNIEnv, class: &str, message: &str) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let protocol_exception = class == "run/jianyun/coplay/iap2/wire/Iap2ProtocolException";
    let class = std::ffi::CString::new(class).unwrap();
    let target = (f.FindClass.unwrap())(env, class.as_ptr());
    if target.is_null() {
        return;
    }
    if !protocol_exception {
        let message = std::ffi::CString::new(message).unwrap();
        (f.ThrowNew.unwrap())(env, target, message.as_ptr());
        return;
    }
    let init = jni_member!(
        method,
        "run/jianyun/coplay/iap2/wire/Iap2ProtocolException",
        c"<init>",
        c"(Ljava/lang/String;Ljava/lang/Throwable;)V",
        f.GetMethodID.unwrap(),
        env,
        target
    );
    if init.is_null() {
        return;
    }
    let message = std::ffi::CString::new(message).unwrap();
    let text = (f.NewStringUTF.unwrap())(env, message.as_ptr());
    if text.is_null() {
        return;
    }
    let args = [jvalue { l: text }, jvalue { l: null_mut() }];
    let error = (f.NewObjectA.unwrap())(env, target, init, args.as_ptr());
    if (f.ExceptionCheck.unwrap())(env) == 0 && !error.is_null() {
        (f.Throw.unwrap())(env, error);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_iap2_wire_NativeIap2Body_validateBuilder(
    env: *mut JNIEnv,
    _: jclass,
    ids: jintArray,
    kinds: jintArray,
    specs: jintArray,
) -> jintArray {
    let f = &**env;
    let mut arrays = Vec::with_capacity(3);
    for input in [ids, kinds, specs] {
        let count = (f.GetArrayLength.unwrap())(env, input);
        let mut values = vec![0; count as usize];
        if count > 0 {
            (f.GetIntArrayRegion.unwrap())(env, input, 0, count, values.as_mut_ptr());
        }
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
        arrays.push(values);
    }
    if arrays[0].len() != arrays[1].len() || arrays[2].len() % 3 != 0 {
        throw(
            env,
            "java/lang/IllegalArgumentException",
            "Invalid CSM builder schema arrays",
        );
        return null_mut();
    }
    let specs: Vec<FieldSpec> = arrays[2]
        .chunks_exact(3)
        .map(|v| FieldSpec {
            id: v[0],
            kind: (v[1] != 13).then_some(v[1]),
            required: v[2] & 1 != 0,
            repeated: v[2] & 2 != 0,
        })
        .collect();
    let fields: Vec<_> = arrays[0]
        .iter()
        .zip(&arrays[1])
        .map(|(&id, &kind)| Field { id, kind })
        .collect();
    let Some(error) = validate_builder(&fields, &specs) else {
        return null_mut();
    };
    let error = match error {
        SchemaError::UnknownField { entry_index } => [0, entry_index as jint],
        SchemaError::TypeMismatch { entry_index } => [1, entry_index as jint],
        SchemaError::RepeatedField { entry_index } => [2, entry_index as jint],
        SchemaError::MissingRequired { spec_index } => [3, spec_index as jint],
    };
    let result = (f.NewIntArray.unwrap())(env, 2);
    if !result.is_null() {
        (f.SetIntArrayRegion.unwrap())(env, result, 0, 2, error.as_ptr());
    }
    result
}

pub(crate) unsafe fn read_bytes(env: *mut JNIEnv, array: jbyteArray) -> Option<Vec<u8>> {
    if array.is_null() {
        return Some(Vec::new());
    }
    let f = &**env;
    let length = (f.GetArrayLength.unwrap())(env, array) as usize;
    let mut bytes = vec![0u8; length];
    (f.GetByteArrayRegion.unwrap())(env, array, 0, length as jint, bytes.as_mut_ptr() as *mut i8);
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        None
    } else {
        Some(bytes)
    }
}

pub(crate) unsafe fn byte_array(env: *mut JNIEnv, bytes: &[u8]) -> jbyteArray {
    let f = &**env;
    let array = (f.NewByteArray.unwrap())(env, bytes.len() as jint);
    if array.is_null() {
        return null_mut();
    }
    (f.SetByteArrayRegion.unwrap())(
        env,
        array,
        0,
        bytes.len() as jint,
        bytes.as_ptr() as *const i8,
    );
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        null_mut()
    } else {
        array
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_iap2_wire_NativeIap2Body_encode(
    env: *mut JNIEnv,
    _class: jclass,
    ids: jintArray,
    payloads: jobjectArray,
) -> jbyteArray {
    if ids.is_null() || payloads.is_null() {
        return null_mut();
    }
    let f = &**env;
    let count = (f.GetArrayLength.unwrap())(env, ids) as usize;
    if (f.GetArrayLength.unwrap())(env, payloads) as usize != count {
        return null_mut();
    }
    let mut id_data = vec![0i32; count];
    (f.GetIntArrayRegion.unwrap())(env, ids, 0, count as jint, id_data.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    let mut parameters = Vec::with_capacity(count);
    for (index, id) in id_data.iter().enumerate() {
        if !(0..=0xffff).contains(id) {
            throw(
                env,
                "java/lang/IllegalArgumentException",
                "CSM parameter id must fit in u16",
            );
            return null_mut();
        }
        let array = (f.GetObjectArrayElement.unwrap())(env, payloads, index as jint);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return null_mut();
        }
        let Some(payload) = read_bytes(env, array) else {
            (f.DeleteLocalRef.unwrap())(env, array);
            return null_mut();
        };
        (f.DeleteLocalRef.unwrap())(env, array);
        parameters.push((*id as u16, payload));
    }
    match encode_parameter_list(&parameters) {
        Ok(encoded) => byte_array(env, &encoded),
        Err(message) => {
            throw(env, "java/lang/IllegalArgumentException", &message);
            null_mut()
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_iap2_wire_NativeIap2Body_parse(
    env: *mut JNIEnv,
    _class: jclass,
    encoded: jbyteArray,
) -> jobjectArray {
    let Some(body) = read_bytes(env, encoded) else {
        return null_mut();
    };
    let parameters = match parse_parameter_list(&body) {
        Ok(parameters) => parameters,
        Err(message) => {
            throw(
                env,
                "run/jianyun/coplay/iap2/wire/Iap2ProtocolException",
                &message,
            );
            return null_mut();
        }
    };
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 16) < 0 {
        return null_mut();
    }
    let result = (|| -> Option<jobjectArray> {
        let class =
            (f.FindClass.unwrap())(env, c"run/jianyun/coplay/iap2/wire/Iap2Parameter".as_ptr());
        if class.is_null() {
            return None;
        }
        let init = jni_member!(
            method,
            "run/jianyun/coplay/iap2/wire/Iap2Parameter",
            c"<init>",
            c"(I[B)V",
            f.GetMethodID.unwrap(),
            env,
            class
        );
        if init.is_null() {
            return None;
        }
        let array = (f.NewObjectArray.unwrap())(env, parameters.len() as jint, class, null_mut());
        if array.is_null() {
            return None;
        }
        for (index, (id, payload)) in parameters.iter().enumerate() {
            let bytes = byte_array(env, payload);
            if bytes.is_null() {
                return None;
            }
            let args = [jvalue { i: *id as jint }, jvalue { l: bytes }];
            let parameter = (f.NewObjectA.unwrap())(env, class, init, args.as_ptr());
            (f.DeleteLocalRef.unwrap())(env, bytes);
            if (f.ExceptionCheck.unwrap())(env) != 0 || parameter.is_null() {
                return None;
            }
            (f.SetObjectArrayElement.unwrap())(env, array, index as jint, parameter);
            (f.DeleteLocalRef.unwrap())(env, parameter);
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return None;
            }
        }
        Some(array)
    })();
    (f.PopLocalFrame.unwrap())(env, result.unwrap_or(null_mut()))
}
