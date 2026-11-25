// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial

use carplay_core::protocols::bplist::{self, decode, encode, Value, MAX_ENCODE_DEPTH};
use jni_sys::{jbyteArray, jclass, jint, jmethodID, jobject, jvalue, JNIEnv, JNINativeInterface_};
use std::cell::Cell;
use std::ffi::CStr;
use std::ptr::{null, null_mut};

// Each name or descriptor has one slot in a conversion's binding table. The
// declaration keeps slot indexes and JNI signatures together.
macro_rules! bindings {
    ($kind:ident, $table:ident: $ty:ty; $($slot:ident => $entry:expr),+ $(,)?) => {
        #[derive(Clone, Copy)]
        enum $kind { $($slot),+ }
        const $table: &[$ty] = &[$($entry),+];
    };
}

bindings!(Class, NAMES: &CStr;
    Boolean => c"java/lang/Boolean",
    Byte => c"java/lang/Byte",
    Short => c"java/lang/Short",
    Integer => c"java/lang/Integer",
    Long => c"java/lang/Long",
    Float => c"java/lang/Float",
    Double => c"java/lang/Double",
    Number => c"java/lang/Number",
    BigInteger => c"java/math/BigInteger",
    String => c"java/lang/String",
    Bytes => c"[B",
    Date => c"java/util/Date",
    List => c"java/util/List",
    ArrayList => c"java/util/ArrayList",
    Iterator => c"java/util/Iterator",
    Map => c"java/util/Map",
    Set => c"java/util/Set",
    Entry => c"java/util/Map$Entry",
    LinkedHashMap => c"java/util/LinkedHashMap",
    IllegalArgument => c"java/lang/IllegalArgumentException",
);

bindings!(Method, SIGNATURES: (Class, &CStr, &CStr);
    StringValueOf => (Class::String, c"valueOf", c"(Ljava/lang/Object;)Ljava/lang/String;"),
    StringBytes => (Class::String, c"getBytes", c"(Ljava/lang/String;)[B"),
    GetTime => (Class::Date, c"getTime", c"()J"),
    BooleanValue => (Class::Boolean, c"booleanValue", c"()Z"),
    Signum => (Class::BigInteger, c"signum", c"()I"),
    BitLength => (Class::BigInteger, c"bitLength", c"()I"),
    LongValue => (Class::Number, c"longValue", c"()J"),
    DoubleValue => (Class::Number, c"doubleValue", c"()D"),
    Iterator => (Class::List, c"iterator", c"()Ljava/util/Iterator;"),
    HasNext => (Class::Iterator, c"hasNext", c"()Z"),
    Next => (Class::Iterator, c"next", c"()Ljava/lang/Object;"),
    Add => (Class::List, c"add", c"(Ljava/lang/Object;)Z"),
    Entries => (Class::Map, c"entrySet", c"()Ljava/util/Set;"),
    ToArray => (Class::Set, c"toArray", c"()[Ljava/lang/Object;"),
    Key => (Class::Entry, c"getKey", c"()Ljava/lang/Object;"),
    Value => (Class::Entry, c"getValue", c"()Ljava/lang/Object;"),
    Put => (Class::Map, c"put", c"(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
    NewBoolean => (Class::Boolean, c"<init>", c"(Z)V"),
    NewLong => (Class::Long, c"<init>", c"(J)V"),
    NewInteger => (Class::Integer, c"<init>", c"(I)V"),
    NewFloat => (Class::Float, c"<init>", c"(F)V"),
    NewDouble => (Class::Double, c"<init>", c"(D)V"),
    NewDate => (Class::Date, c"<init>", c"(J)V"),
    NewString => (Class::String, c"<init>", c"([BLjava/lang/String;)V"),
    NewArrayList => (Class::ArrayList, c"<init>", c"()V"),
    NewMap => (Class::LinkedHashMap, c"<init>", c"()V"),
    NewError => (Class::IllegalArgument, c"<init>", c"(Ljava/lang/String;)V"),
);

// Class references live on the incoming JNI thread for this conversion. All
// collection elements and intermediate Java results have shorter Local lifetimes.
struct Java {
    env: *mut JNIEnv,
    classes: [Cell<jclass>; NAMES.len()],
    methods: [Cell<jmethodID>; SIGNATURES.len()],
}

impl Drop for Java {
    fn drop(&mut self) {
        for slot in &self.classes {
            let class = slot.get();
            if !class.is_null() {
                unsafe { (self.api().DeleteLocalRef.unwrap())(self.env, class) };
            }
        }
    }
}

struct Local<'a> {
    java: &'a Java,
    object: jobject,
}

impl Local<'_> {
    fn into_raw(mut self) -> jobject {
        std::mem::replace(&mut self.object, null_mut())
    }
}

impl Drop for Local<'_> {
    fn drop(&mut self) {
        if !self.object.is_null() {
            unsafe { (self.java.api().DeleteLocalRef.unwrap())(self.java.env, self.object) };
        }
    }
}

impl Java {
    fn new(env: *mut JNIEnv) -> Self {
        Self {
            env,
            classes: [const { Cell::new(null_mut()) }; NAMES.len()],
            methods: [const { Cell::new(null_mut()) }; SIGNATURES.len()],
        }
    }

    unsafe fn api(&self) -> &JNINativeInterface_ {
        &**self.env
    }

    unsafe fn checked<T>(&self, result: T) -> Option<T> {
        ((self.api().ExceptionCheck.unwrap())(self.env) == 0).then_some(result)
    }

    fn own(&self, object: jobject) -> Local<'_> {
        Local { java: self, object }
    }

    unsafe fn class(&self, kind: Class) -> Option<jclass> {
        let index = kind as usize;
        let slot = &self.classes[index];
        let mut class = slot.get();
        if class.is_null() {
            class = (self.api().FindClass.unwrap())(self.env, NAMES[index].as_ptr());
            if class.is_null() {
                return None;
            }
            slot.set(class);
        }
        Some(class)
    }

    unsafe fn is(&self, object: jobject, kind: Class) -> Option<bool> {
        Some((self.api().IsInstanceOf.unwrap())(self.env, object, self.class(kind)?) != 0)
    }

    unsafe fn method(&self, method: Method) -> Option<jmethodID> {
        let index = method as usize;
        let slot = &self.methods[index];
        let mut id = slot.get();
        if id.is_null() {
            let (owner, name, signature) = SIGNATURES[index];
            let lookup = if matches!(method, Method::StringValueOf) {
                self.api().GetStaticMethodID.unwrap()
            } else {
                self.api().GetMethodID.unwrap()
            };
            id = lookup(
                self.env,
                self.class(owner)?,
                name.as_ptr(),
                signature.as_ptr(),
            );
            if id.is_null() {
                return None;
            }
            slot.set(id);
        }
        Some(id)
    }

    unsafe fn object_call(
        &self,
        object: jobject,
        method: Method,
        args: &[jvalue],
    ) -> Option<Local<'_>> {
        let id = self.method(method)?;
        let result = (self.api().CallObjectMethodA.unwrap())(self.env, object, id, args.as_ptr());
        self.checked(result).map(|result| self.own(result))
    }

    unsafe fn construct(&self, constructor: Method, args: &[jvalue]) -> Option<Local<'_>> {
        let owner = self.class(SIGNATURES[constructor as usize].0)?;
        let id = self.method(constructor)?;
        let object = (self.api().NewObjectA.unwrap())(self.env, owner, id, args.as_ptr());
        (!object.is_null()).then(|| self.own(object))
    }

    unsafe fn string(&self, units: &[u16]) -> Option<Local<'_>> {
        let size = jint::try_from(units.len()).ok()?;
        let object = (self.api().NewString.unwrap())(self.env, units.as_ptr(), size);
        (!object.is_null()).then(|| self.own(object))
    }

    unsafe fn units(&self, string: jobject) -> Option<Vec<u16>> {
        let size = (self.api().GetStringLength.unwrap())(self.env, string);
        let mut data = vec![0; size as usize];
        if size > 0 {
            (self.api().GetStringRegion.unwrap())(self.env, string, 0, size, data.as_mut_ptr());
        }
        self.checked(data)
    }

    unsafe fn bytes(&self, array: jbyteArray) -> Option<Vec<u8>> {
        let size = (self.api().GetArrayLength.unwrap())(self.env, array);
        let mut data = vec![0u8; size as usize];
        if size > 0 {
            (self.api().GetByteArrayRegion.unwrap())(
                self.env,
                array,
                0,
                size,
                data.as_mut_ptr().cast(),
            );
        }
        self.checked(data)
    }

    unsafe fn byte_array(&self, data: &[u8]) -> Option<Local<'_>> {
        let size = jint::try_from(data.len()).ok()?;
        let array = self.own((self.api().NewByteArray.unwrap())(self.env, size));
        if array.object.is_null() {
            return None;
        }
        if size > 0 {
            (self.api().SetByteArrayRegion.unwrap())(
                self.env,
                array.object,
                0,
                size,
                data.as_ptr().cast(),
            );
        }
        self.checked(array)
    }

    unsafe fn invalid<T>(&self, message: &[u16]) -> Option<T> {
        let text = self.string(message)?;
        let error = self.construct(Method::NewError, &[jvalue { l: text.object }])?;
        (self.api().Throw.unwrap())(self.env, error.object);
        None
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Conversion {
    Wire,
    Dto,
}

impl Java {
    unsafe fn stringify(&self, object: jobject) -> Option<Local<'_>> {
        let class = self.class(Class::String)?;
        let id = self.method(Method::StringValueOf)?;
        let value = (self.api().CallStaticObjectMethodA.unwrap())(
            self.env,
            class,
            id,
            [jvalue { l: object }].as_ptr(),
        );
        self.checked(value).map(|value| self.own(value))
    }

    unsafe fn unsupported<T>(&self, object: jobject) -> Option<T> {
        let description = self.stringify(object)?;
        let mut message: Vec<u16> = "bplist: unsupported value ".encode_utf16().collect();
        if description.object.is_null() {
            message.extend("null".encode_utf16());
        } else {
            message.extend(self.units(description.object)?);
        }
        self.invalid(&message)
    }

    unsafe fn read_text(&self, string: jobject, mode: Conversion) -> Option<Vec<u16>> {
        let units = self.units(string)?;
        if mode == Conversion::Wire && char::decode_utf16(units.iter().copied()).any(|c| c.is_err())
        {
            let charset = self.own((self.api().NewStringUTF.unwrap())(
                self.env,
                c"UTF-16BE".as_ptr(),
            ));
            if charset.object.is_null() {
                return None;
            }
            let encoded =
                self.object_call(string, Method::StringBytes, &[jvalue { l: charset.object }])?;
            if encoded.object.is_null() {
                return None;
            }
            let bytes = self.bytes(encoded.object)?;
            return Some(
                bytes
                    .chunks_exact(2)
                    .map(|b| u16::from_be_bytes([b[0], b[1]]))
                    .collect(),
            );
        }
        Some(units)
    }

    unsafe fn write_text(&self, units: &[u16], mode: Conversion) -> Option<Local<'_>> {
        if mode == Conversion::Wire && char::decode_utf16(units.iter().copied()).any(|c| c.is_err())
        {
            let raw: Vec<u8> = units.iter().flat_map(|u| u.to_be_bytes()).collect();
            let bytes = self.byte_array(&raw)?;
            let charset = self.own((self.api().NewStringUTF.unwrap())(
                self.env,
                c"UTF-16BE".as_ptr(),
            ));
            if charset.object.is_null() {
                return None;
            }
            self.construct(
                Method::NewString,
                &[jvalue { l: bytes.object }, jvalue { l: charset.object }],
            )
        } else {
            self.string(units)
        }
    }

    unsafe fn read_integer(&self, object: jobject) -> Option<Value> {
        let signum = self.method(Method::Signum)?;
        let sign = self.checked((self.api().CallIntMethodA.unwrap())(
            self.env,
            object,
            signum,
            null(),
        ))?;
        if sign < 0 {
            return self.invalid(
                &"bplist: negative integers are not supported"
                    .encode_utf16()
                    .collect::<Vec<_>>(),
            );
        }
        let bits = self.method(Method::BitLength)?;
        let length = self.checked((self.api().CallIntMethodA.unwrap())(
            self.env,
            object,
            bits,
            null(),
        ))?;
        if length > 64 {
            return self.invalid(
                &"bplist: integer exceeds 64 bits"
                    .encode_utf16()
                    .collect::<Vec<_>>(),
            );
        }
        let long = self.method(Method::LongValue)?;
        let value = self.checked((self.api().CallLongMethodA.unwrap())(
            self.env,
            object,
            long,
            null(),
        ))?;
        Some(Value::Int(value as u64))
    }

    unsafe fn read_list(&self, object: jobject, mode: Conversion, depth: usize) -> Option<Value> {
        let iter = self.object_call(object, Method::Iterator, &[])?;
        if iter.object.is_null() {
            return None;
        }
        let has_next = self.method(Method::HasNext)?;
        let next = self.method(Method::Next)?;
        let mut items = Vec::new();
        while self.checked((self.api().CallBooleanMethodA.unwrap())(
            self.env,
            iter.object,
            has_next,
            null(),
        ))? != 0
        {
            let item = (self.api().CallObjectMethodA.unwrap())(self.env, iter.object, next, null());
            let item = self.own(self.checked(item)?);
            items.push(self.read(item.object, mode, depth + 1)?);
        }
        Some(Value::Array(items))
    }

    unsafe fn read_map(&self, object: jobject, mode: Conversion, depth: usize) -> Option<Value> {
        let set = self.object_call(object, Method::Entries, &[])?;
        if set.object.is_null() {
            return None;
        }
        let snapshot = self.object_call(set.object, Method::ToArray, &[])?;
        if snapshot.object.is_null() {
            return None;
        }
        drop(set);
        let count = (self.api().GetArrayLength.unwrap())(self.env, snapshot.object);
        let entry = |index| {
            let result =
                (self.api().GetObjectArrayElement.unwrap())(self.env, snapshot.object, index);
            (!result.is_null()).then(|| self.own(result))
        };
        let mut fields = Vec::with_capacity(count as usize);
        for i in 0..count {
            let pair = entry(i)?;
            let key = self.object_call(pair.object, Method::Key, &[])?;
            let key = self.stringify(key.object)?;
            if key.object.is_null() {
                return None;
            }
            if depth == MAX_ENCODE_DEPTH {
                return self.invalid(
                    &bplist::ENCODE_DEPTH_ERROR
                        .encode_utf16()
                        .collect::<Vec<_>>(),
                );
            }
            fields.push((self.read_text(key.object, mode)?, Value::Null));
        }
        for (i, (_, value)) in fields.iter_mut().enumerate() {
            let pair = entry(i as jint)?;
            let obj = self.object_call(pair.object, Method::Value, &[])?;
            *value = self.read(obj.object, mode, depth + 1)?;
        }
        Some(Value::Dict(fields))
    }

    unsafe fn read(&self, object: jobject, mode: Conversion, depth: usize) -> Option<Value> {
        if depth > MAX_ENCODE_DEPTH {
            return self.invalid(
                &bplist::ENCODE_DEPTH_ERROR
                    .encode_utf16()
                    .collect::<Vec<_>>(),
            );
        }
        if object.is_null() {
            return match mode {
                Conversion::Dto => Some(Value::Null),
                Conversion::Wire => self.unsupported(object),
            };
        }
        if mode == Conversion::Dto && self.is(object, Class::Date)? {
            let id = self.method(Method::GetTime)?;
            let millis = self.checked((self.api().CallLongMethodA.unwrap())(
                self.env,
                object,
                id,
                null(),
            ))?;
            Some(Value::Date(millis))
        } else if self.is(object, Class::Boolean)? {
            let id = self.method(Method::BooleanValue)?;
            let value = self.checked((self.api().CallBooleanMethodA.unwrap())(
                self.env,
                object,
                id,
                null(),
            ))?;
            Some(Value::Bool(value != 0))
        } else if self.is(object, Class::BigInteger)? {
            self.read_integer(object)
        } else if self.is(object, Class::Number)? {
            let narrow = self.is(object, Class::Byte)?
                || self.is(object, Class::Short)?
                || self.is(object, Class::Integer)?;
            if narrow || self.is(object, Class::Long)? {
                let id = self.method(Method::LongValue)?;
                let n = self.checked((self.api().CallLongMethodA.unwrap())(
                    self.env,
                    object,
                    id,
                    null(),
                ))?;
                return Some(match mode {
                    Conversion::Dto if narrow => Value::Int32(n as i32),
                    Conversion::Wire if n < 0 => Value::Double(n as f64),
                    _ => Value::Int(n as u64),
                });
            }
            let float = self.is(object, Class::Float)?;
            if float || self.is(object, Class::Double)? {
                let id = self.method(Method::DoubleValue)?;
                let n = self.checked((self.api().CallDoubleMethodA.unwrap())(
                    self.env,
                    object,
                    id,
                    null(),
                ))?;
                return Some(if float && mode == Conversion::Dto {
                    Value::Float(n as f32)
                } else {
                    Value::Double(n)
                });
            }
            // A custom Number may itself implement List or Map.
            self.read_collection(object, mode, depth)
        } else if self.is(object, Class::String)? {
            Some(Value::String(self.read_text(object, mode)?))
        } else if self.is(object, Class::Bytes)? {
            Some(Value::Data(self.bytes(object)?))
        } else {
            self.read_collection(object, mode, depth)
        }
    }

    unsafe fn read_collection(
        &self,
        object: jobject,
        mode: Conversion,
        depth: usize,
    ) -> Option<Value> {
        if self.is(object, Class::List)? {
            self.read_list(object, mode, depth)
        } else if self.is(object, Class::Map)? {
            self.read_map(object, mode, depth)
        } else {
            self.unsupported(object)
        }
    }
}

impl Java {
    unsafe fn put(&self, map: jobject, key: jobject, value: jobject) -> Option<()> {
        self.object_call(map, Method::Put, &[jvalue { l: key }, jvalue { l: value }])?;
        Some(())
    }

    unsafe fn write(&self, value: &Value, mode: Conversion) -> Option<Local<'_>> {
        match value {
            Value::Null => Some(self.own(null_mut())),
            Value::Bool(v) => self.construct(Method::NewBoolean, &[jvalue { z: u8::from(*v) }]),
            Value::Int(v) => self.construct(Method::NewLong, &[jvalue { j: *v as i64 }]),
            Value::Int32(v) => self.construct(Method::NewInteger, &[jvalue { i: *v }]),
            Value::Float(v) => self.construct(Method::NewFloat, &[jvalue { f: *v }]),
            Value::Double(v) => self.construct(Method::NewDouble, &[jvalue { d: *v }]),
            Value::Date(millis) => self.construct(Method::NewDate, &[jvalue { j: *millis }]),
            Value::String(units) => self.write_text(units, mode),
            Value::Data(bytes) => self.byte_array(bytes),
            Value::Array(items) => {
                let list = self.construct(Method::NewArrayList, &[])?;
                let add = self.method(Method::Add)?;
                for item in items {
                    let item = self.write(item, mode)?;
                    self.checked((self.api().CallBooleanMethodA.unwrap())(
                        self.env,
                        list.object,
                        add,
                        [jvalue { l: item.object }].as_ptr(),
                    ))?;
                }
                Some(list)
            }
            Value::Dict(entries) => {
                let map = self.construct(Method::NewMap, &[])?;
                for (key, item) in entries {
                    let key = self.write_text(key, mode)?;
                    let item = self.write(item, mode)?;
                    self.put(map.object, key.object, item.object)?;
                }
                Some(map)
            }
        }
    }
}

pub(crate) unsafe fn read_value(env: *mut JNIEnv, object: jobject) -> Option<Value> {
    Java::new(env).read(object, Conversion::Dto, 0)
}

pub(crate) unsafe fn write_value(env: *mut JNIEnv, value: &Value) -> Option<jobject> {
    Java::new(env)
        .write(value, Conversion::Dto)
        .map(Local::into_raw)
}

pub(crate) unsafe fn replace_map_value(env: *mut JNIEnv, map: jobject, name: &str, value: jobject) {
    let java = Java::new(env);
    if let Some(key) = java.string(&name.encode_utf16().collect::<Vec<_>>()) {
        java.put(map, key.object, value);
    };
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeBplist_encode(
    env: *mut JNIEnv,
    _class: jclass,
    root: jobject,
) -> jbyteArray {
    let java = Java::new(env);
    let result = java
        .read(root, Conversion::Wire, 0)
        .and_then(|value| match encode(&value) {
            Ok(bytes) => java.byte_array(&bytes),
            Err(message) => java.invalid(&message.encode_utf16().collect::<Vec<_>>()),
        });
    result.map_or(null_mut(), Local::into_raw)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeBplist_decode(
    env: *mut JNIEnv,
    _class: jclass,
    input: jbyteArray,
) -> jobject {
    let java = Java::new(env);
    let result = if input.is_null() {
        java.invalid(&"bplist: input is null".encode_utf16().collect::<Vec<_>>())
    } else {
        java.bytes(input).and_then(|bytes| match decode(&bytes) {
            Ok(value) => java.write(&value, Conversion::Wire),
            Err(message) => java.invalid(&message.encode_utf16().collect::<Vec<_>>()),
        })
    };
    result.map_or(null_mut(), Local::into_raw)
}
