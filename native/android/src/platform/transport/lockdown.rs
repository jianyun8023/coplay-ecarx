use carplay_core::transport::lockdown::{
    self,
    flow::{
        self, Effect, Pair, PairError, PairEvent, PairSnapshot, PairStage, ServiceEffect,
        ServiceInput, ServiceRejection, ServiceStage,
    },
    remaining, text, timeout,
    xml::{self, Event, Fault, Lexer, Token},
    ChannelOperation, ChannelResult, ChannelSnapshot, ChannelState, Text, Value,
};
use jni_sys::{
    jarray, jboolean, jbyteArray, jclass, jint, jlong, jlongArray, jobject, jobjectArray, jstring,
    jvalue, JNIEnv,
};
use std::{ffi::CStr, ptr::null_mut};
type R<T> = Result<T, Fault>;
struct Env(*mut JNIEnv);
impl Env {
    unsafe fn ok(&self) -> R<()> {
        if ((**self.0).ExceptionCheck.unwrap())(self.0) == 0 {
            Ok(())
        } else {
            Err(Fault::Source)
        }
    }
    unsafe fn frame<T>(&self, f: impl FnOnce() -> R<T>) -> R<T> {
        ((**self.0).PushLocalFrame.unwrap())(self.0, 16);
        self.ok()?;
        let result = f();
        ((**self.0).PopLocalFrame.unwrap())(self.0, null_mut());
        self.ok()?;
        result
    }
    unsafe fn len(&self, a: jarray) -> R<usize> {
        let n = ((**self.0).GetArrayLength.unwrap())(self.0, a);
        self.ok()?;
        Ok(n as usize)
    }
    unsafe fn item(&self, a: jobjectArray, i: usize) -> R<jobject> {
        let o = ((**self.0).GetObjectArrayElement.unwrap())(self.0, a, i as i32);
        self.ok()?;
        Ok(o)
    }
    unsafe fn set(&self, a: jobjectArray, i: usize, v: jobject) -> R<()> {
        ((**self.0).SetObjectArrayElement.unwrap())(self.0, a, i as i32, v);
        self.ok()
    }
    unsafe fn array(&self, n: usize) -> R<jobjectArray> {
        let c = ((**self.0).FindClass.unwrap())(self.0, c"java/lang/Object".as_ptr());
        self.ok()?;
        let a = ((**self.0).NewObjectArray.unwrap())(self.0, n as i32, c, null_mut());
        self.ok()?;
        ((**self.0).DeleteLocalRef.unwrap())(self.0, c);
        Ok(a)
    }
    unsafe fn longs(&self, a: jlongArray) -> R<Vec<i64>> {
        self.require_type(a, c"[J")?;
        let mut v = vec![0; self.len(a)?];
        ((**self.0).GetLongArrayRegion.unwrap())(self.0, a, 0, v.len() as i32, v.as_mut_ptr());
        self.ok()?;
        Ok(v)
    }
    unsafe fn pair_words(&self, words: jlongArray) -> R<[i64; 5]> {
        let words = self.longs(words)?;
        if let [a, b, c, d, e] = words.as_slice() {
            return Ok([*a, *b, *c, *d, *e]);
        }
        self.throw(
            c"java/lang/IllegalArgumentException",
            c"Lockdown pairing state must carry exactly 5 words",
        )?;
        Err(Fault::Source)
    }
    unsafe fn put_longs(&self, a: jlongArray, v: &[i64]) -> R<()> {
        ((**self.0).SetLongArrayRegion.unwrap())(self.0, a, 0, v.len() as i32, v.as_ptr());
        self.ok()
    }
    unsafe fn long_array(&self, v: &[i64]) -> R<jlongArray> {
        let a = ((**self.0).NewLongArray.unwrap())(self.0, v.len() as i32);
        self.ok()?;
        self.put_longs(a, v)?;
        Ok(a)
    }
    unsafe fn ints(&self, a: jarray) -> R<Vec<i32>> {
        self.require_type(a, c"[I")?;
        let mut v = vec![0; self.len(a)?];
        ((**self.0).GetIntArrayRegion.unwrap())(self.0, a, 0, v.len() as i32, v.as_mut_ptr());
        self.ok()?;
        Ok(v)
    }
    unsafe fn int_array(&self, v: &[i32]) -> R<jobject> {
        let a = ((**self.0).NewIntArray.unwrap())(self.0, v.len() as i32);
        self.ok()?;
        ((**self.0).SetIntArrayRegion.unwrap())(self.0, a, 0, v.len() as i32, v.as_ptr());
        self.ok()?;
        Ok(a)
    }
    unsafe fn bytes(&self, a: jbyteArray) -> R<Vec<u8>> {
        let mut v = vec![0; self.len(a)?];
        ((**self.0).GetByteArrayRegion.unwrap())(
            self.0,
            a,
            0,
            v.len() as i32,
            v.as_mut_ptr() as *mut i8,
        );
        self.ok()?;
        Ok(v)
    }
    unsafe fn byte_array(&self, v: &[u8]) -> R<jbyteArray> {
        let a = ((**self.0).NewByteArray.unwrap())(self.0, v.len() as i32);
        self.ok()?;
        ((**self.0).SetByteArrayRegion.unwrap())(
            self.0,
            a,
            0,
            v.len() as i32,
            v.as_ptr() as *const i8,
        );
        self.ok()?;
        Ok(a)
    }
    unsafe fn text(&self, a: jstring) -> R<Text> {
        if a.is_null() {
            return Ok(Vec::new());
        };
        let n = ((**self.0).GetStringLength.unwrap())(self.0, a);
        self.ok()?;
        let mut v = vec![0; n as usize];
        ((**self.0).GetStringRegion.unwrap())(self.0, a, 0, n, v.as_mut_ptr());
        self.ok()?;
        Ok(v)
    }
    unsafe fn string(&self, v: &[u16]) -> R<jstring> {
        let o = ((**self.0).NewString.unwrap())(self.0, v.as_ptr(), v.len() as i32);
        self.ok()?;
        Ok(o)
    }
    unsafe fn method(&self, o: jobject, (name, sig): (&CStr, &CStr)) -> R<jni_sys::jmethodID> {
        let c = ((**self.0).GetObjectClass.unwrap())(self.0, o);
        self.ok()?;
        let m = ((**self.0).GetMethodID.unwrap())(self.0, c, name.as_ptr(), sig.as_ptr());
        self.ok()?;
        ((**self.0).DeleteLocalRef.unwrap())(self.0, c);
        Ok(m)
    }
    unsafe fn call(&self, o: jobject, (name, sig): (&CStr, &CStr), args: &[jvalue]) -> R<jobject> {
        let m = self.method(o, (name, sig))?;
        let v = ((**self.0).CallObjectMethodA.unwrap())(self.0, o, m, args.as_ptr());
        self.ok()?;
        Ok(v)
    }
    unsafe fn throw(&self, class: &CStr, msg: &CStr) -> R<()> {
        self.ok()?;
        let c = ((**self.0).FindClass.unwrap())(self.0, class.as_ptr());
        self.ok()?;
        ((**self.0).ThrowNew.unwrap())(self.0, c, msg.as_ptr());
        ((**self.0).DeleteLocalRef.unwrap())(self.0, c);
        Err(Fault::Source)
    }
    unsafe fn contract<T>(&self, msg: &CStr) -> R<T> {
        self.throw(c"java/lang/IllegalArgumentException", msg)?;
        Err(Fault::Source)
    }
    unsafe fn require_type(&self, value: jobject, class: &CStr) -> R<()> {
        self.ok()?;
        let c = ((**self.0).FindClass.unwrap())(self.0, class.as_ptr());
        self.ok()?;
        let valid = !value.is_null() && ((**self.0).IsInstanceOf.unwrap())(self.0, value, c) != 0;
        ((**self.0).DeleteLocalRef.unwrap())(self.0, c);
        self.ok()?;
        if !valid {
            return self.contract(c"Lockdown JNI contract: missing or incorrectly typed input");
        }
        Ok(())
    }
    unsafe fn object_array_len(&self, value: jobjectArray) -> R<usize> {
        self.require_type(value, c"[Ljava/lang/Object;")?;
        self.len(value)
    }
    unsafe fn integer_value(&self, value: jlongArray) -> R<Value> {
        match self.longs(value)?.as_slice() {
            [n] => Ok(Value::Int(*n)),
            _ => self.contract(c"Lockdown JNI contract: integer payload must carry exactly 1 word"),
        }
    }
    unsafe fn tree(&self, v: &Value) -> R<jobjectArray> {
        let a = self.array(2)?;
        let kind = match v {
            Value::Dict(_) => 0,
            Value::Text(_) => 1,
            Value::Int(_) => 2,
            Value::Bool(_) => 3,
            Value::Data(_) => 4,
        };
        self.set(
            a,
            0,
            self.int_array(&[kind, if matches!(v, Value::Bool(true)) { 1 } else { 0 }])?,
        )?;
        let child = match v {
            Value::Dict(items) => {
                let children = self.array(items.len() * 2)?;
                for (i, (k, v)) in items.iter().enumerate() {
                    self.frame(|| {
                        self.set(children, i * 2, self.string(k)?)?;
                        let child = self.tree(v)?;
                        self.set(children, i * 2 + 1, child)
                    })?;
                }
                children
            }
            Value::Text(t) => self.string(t)?,
            Value::Int(n) => self.long_array(&[*n])?,
            Value::Bool(_) => null_mut(),
            Value::Data(b) => self.byte_array(b)?,
        };
        self.set(a, 1, child)?;
        if !child.is_null() {
            ((**self.0).DeleteLocalRef.unwrap())(self.0, child);
        }
        Ok(a)
    }
    unsafe fn value(&self, a: jobjectArray) -> R<Value> {
        self.frame(|| {
            if self.object_array_len(a)? != 2 {
                return self
                    .contract(c"Lockdown JNI contract: value tree must carry exactly 2 fields");
            }
            let meta = self.ints(self.item(a, 0)?)?;
            let v = self.item(a, 1)?;
            match meta.as_slice() {
                [0, 0] => {
                    let len = self.object_array_len(v)?;
                    if len % 2 != 0 {
                        return self.contract(
                            c"Lockdown JNI contract: dictionary tree must carry key/value pairs",
                        );
                    }
                    let mut items = Vec::new();
                    for i in (0..len).step_by(2) {
                        items.push(self.frame(|| {
                            let key = self.item(v, i)?;
                            self.require_type(key, c"java/lang/String")?;
                            Ok((self.text(key)?, self.value(self.item(v, i + 1)?)?))
                        })?);
                    }
                    Ok(Value::Dict(items))
                }
                [1, 0] => {
                    self.require_type(v, c"java/lang/String")?;
                    Ok(Value::Text(self.text(v)?))
                }
                [2, 0] => self.integer_value(v),
                [3, b @ (0 | 1)] => Ok(Value::Bool(*b != 0)),
                [4, 0] => {
                    self.require_type(v, c"[B")?;
                    Ok(Value::Data(self.bytes(v)?))
                }
                _ => self.contract(
                    c"Lockdown JNI contract: invalid value metadata (tag, boolean/reserved word)",
                ),
            }
        })
    }
    unsafe fn codec(&self, result: R<jobject>) -> R<jobjectArray> {
        if matches!(result, Err(Fault::Source)) {
            return Err(Fault::Source);
        }
        let a = self.array(2)?;
        match result {
            Ok(v) => self.set(a, 0, v)?,
            Err(Fault::Protocol(t)) => self.set(a, 1, self.string(&t)?)?,
            Err(e) => return Err(e),
        };
        Ok(a)
    }
}
unsafe fn export(env: *mut JNIEnv, f: impl FnOnce(&Env) -> R<jobject>) -> jobject {
    let e = Env(env);
    ((**env).PushLocalFrame.unwrap())(env, 32);
    if e.ok().is_err() {
        return null_mut();
    }
    let result = f(&e);
    let value = match result {
        Ok(v) => v,
        Err(_) => null_mut(),
    };
    ((**env).PopLocalFrame.unwrap())(env, value)
}
struct Tokens<'a>(&'a Env, jobject);
impl Lexer for Tokens<'_> {
    fn next(&mut self, tag: bool) -> R<Token> {
        unsafe {
            self.0.frame(|| {
                let a = self.0.call(
                    self.1,
                    jni_member!(
                        method,
                        "run/jianyun/coplay/transport/LockdownXmlTokens",
                        c"next",
                        c"(I)[Ljava/lang/Object;"
                    ),
                    &[jvalue { i: tag as i32 }],
                )?;
                let meta = self.0.ints(self.0.item(a, 0)?)?;
                let t = self.0.item(a, 2)?;
                Ok(Token {
                    event: match meta[0] {
                        1 => Event::EndDocument,
                        2 => Event::StartElement,
                        3 => Event::EndElement,
                        4 => Event::Text,
                        5 => Event::CData,
                        6 => Event::Entity,
                        7 => Event::Whitespace,
                        _ => Event::Other,
                    },
                    blank: meta[1] != 0,
                    name: self.0.text(self.0.item(a, 1)?)?,
                    value: if t.is_null() {
                        None
                    } else {
                        Some(self.0.text(t)?)
                    },
                })
            })
        }
    }
    fn integer(&mut self, t: &[u16]) -> R<Option<i64>> {
        unsafe {
            self.0.frame(|| {
                let s = self.0.string(t)?;
                let a = self.0.call(
                    self.1,
                    jni_member!(
                        method,
                        "run/jianyun/coplay/transport/LockdownXmlTokens",
                        c"integer",
                        c"(Ljava/lang/String;)[J"
                    ),
                    &[jvalue { l: s }],
                )?;
                Ok(self.0.longs(a)?.first().copied())
            })
        }
    }
    fn data(&mut self, t: &[u16]) -> R<Text> {
        unsafe {
            self.0.frame(|| {
                let s = self.0.string(t)?;
                let a = self.0.call(
                    self.1,
                    jni_member!(
                        method,
                        "run/jianyun/coplay/transport/LockdownXmlTokens",
                        c"data",
                        c"(Ljava/lang/String;)Ljava/lang/String;"
                    ),
                    &[jvalue { l: s }],
                )?;
                self.0.text(a)
            })
        }
    }
}
enum InputToken {
    Dictionary(usize),
    Key(Text),
    End,
    Scalar(Value),
}
impl Env {
    unsafe fn input_token(&self, source: jobject) -> R<InputToken> {
        self.frame(|| {
            let token = self.call(
                source,
                jni_member!(
                    method,
                    "run/jianyun/coplay/transport/LockdownXmlInput",
                    c"next",
                    c"()[Ljava/lang/Object;"
                ),
                &[],
            )?;
            if self.object_array_len(token)? != 4 {
                return self
                    .contract(c"Lockdown JNI contract: visitor token must carry exactly 4 fields");
            }
            let meta = self.ints(self.item(token, 0)?)?;
            Ok(match meta.as_slice() {
                [0, count] if *count >= 0 => InputToken::Dictionary(*count as usize),
                [1] => {
                    let key = self.item(token, 1)?;
                    self.require_type(key, c"java/lang/String")?;
                    InputToken::Key(self.text(key)?)
                }
                [2] => InputToken::End,
                [3] => {
                    let value = self.item(token, 1)?;
                    self.require_type(value, c"java/lang/String")?;
                    InputToken::Scalar(Value::Text(self.text(value)?))
                }
                [4] => InputToken::Scalar(self.integer_value(self.item(token, 3)?)?),
                [5, b @ (0 | 1)] => InputToken::Scalar(Value::Bool(*b != 0)),
                [6] => {
                    let value = self.item(token, 2)?;
                    self.require_type(value, c"[B")?;
                    InputToken::Scalar(Value::Data(self.bytes(value)?))
                }
                _ => {
                    return self.contract(
                        c"Lockdown JNI contract: invalid visitor metadata (tag, count or boolean)",
                    )
                }
            })
        })
    }
}
unsafe fn input(e: &Env, source: jobject, depth: usize) -> R<Value> {
    if depth > 64 {
        return Err(Fault::Protocol(text("Lockdown plist nesting exceeds 64")));
    }
    match e.input_token(source)? {
        InputToken::Dictionary(count) => {
            if count > 1024 {
                return Err(Fault::Protocol(text(
                    "Lockdown plist dictionary exceeds 1024 entries",
                )));
            }
            let mut items = Vec::new();
            for _ in 0..count {
                match e.input_token(source)? {
                    InputToken::Key(key) => items.push((key, input(e, source, depth + 1)?)),
                    _ => {
                        return e
                            .contract(c"Lockdown JNI contract: dictionary visitor expected a key")
                    }
                }
            }
            if !matches!(e.input_token(source)?, InputToken::End) {
                return e
                    .contract(c"Lockdown JNI contract: dictionary visitor expected an end token");
            }
            Ok(Value::Dict(items))
        }
        InputToken::Scalar(value) => Ok(value),
        _ => e.contract(c"Lockdown JNI contract: visitor expected a value"),
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_encode(
    env: *mut JNIEnv,
    _: jclass,
    source: jobject,
) -> jobjectArray {
    export(env, |e| {
        let result = input(e, source, 0)
            .and_then(|v| xml::encode(&v))
            .and_then(|v| e.string(&v));
        e.codec(result)
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_encodeTree(
    env: *mut JNIEnv,
    _: jclass,
    tree: jobjectArray,
) -> jobjectArray {
    export(env, |e| {
        let result = e
            .value(tree)
            .and_then(|v| xml::encode(&v))
            .and_then(|v| e.string(&v));
        e.codec(result)
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_decode(
    env: *mut JNIEnv,
    _: jclass,
    source: jobject,
) -> jobjectArray {
    export(env, |e| {
        let result = xml::parse(&mut Tokens(e, source)).and_then(|v| e.tree(&v));
        e.codec(result)
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_channelCreate(
    env: *mut JNIEnv,
    _: jclass,
    max: jint,
    default_timeout: jlong,
) -> jlongArray {
    export(env, |e| {
        if !(1..=4 * 1024 * 1024).contains(&max) {
            e.throw(
                c"java/lang/IllegalArgumentException",
                c"maximumMessageBytes must be between 1 and 4194304",
            )?;
        }
        if timeout(default_timeout).is_err() {
            e.throw(
                c"java/lang/IllegalArgumentException",
                c"defaultTimeoutMillis must be between 1 and 300000",
            )?;
        }
        e.long_array(&[max as i64, 0])
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_channelState(
    env: *mut JNIEnv,
    _: jclass,
    state: jlongArray,
    operation: jint,
) -> jlong {
    let e = Env(env);
    let result: R<i64> = (|| {
        let words = e.longs(state)?;
        let [maximum, old] = words.as_slice() else {
            return e.contract(c"Lockdown JNI contract: channel state must carry exactly 2 words");
        };
        let operation = match operation {
            0 => ChannelOperation::Maximum,
            1 => ChannelOperation::Close,
            2 => ChannelOperation::Detach,
            _ => return e.contract(c"Lockdown JNI contract: channel operation must be 0, 1 or 2"),
        };
        let update = lockdown::channel_step(
            ChannelSnapshot {
                maximum: *maximum,
                state: match *old {
                    0 => ChannelState::Open,
                    2 => ChannelState::Detached,
                    _ => ChannelState::Closed,
                },
            },
            operation,
        );
        if let Some(next) = update.next {
            let terminal = match next.state {
                ChannelState::Open => 0,
                ChannelState::Closed => 1,
                ChannelState::Detached => 2,
            };
            e.put_longs(state, &[next.maximum, terminal])?;
        }
        Ok(match update.result {
            ChannelResult::Maximum(maximum) => maximum,
            ChannelResult::Close(close) => i64::from(close),
            ChannelResult::Detach(_) => *old,
        })
    })();
    result.unwrap_or(0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_validateTimeout(
    env: *mut JNIEnv,
    _: jclass,
    value: jlong,
) {
    let e = Env(env);
    if timeout(value).is_err() {
        let _ = e.throw(
            c"java/lang/IllegalArgumentException",
            c"timeoutMillis must be between 1 and 300000",
        );
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_frame(
    env: *mut JNIEnv,
    _: jclass,
    max: jint,
    bytes: jbyteArray,
) -> jobjectArray {
    export(env, |e| {
        let bytes = e.bytes(bytes)?;
        let result = lockdown::frame(bytes, max)
            .map_err(Fault::Protocol)
            .and_then(|frame| e.byte_array(&frame));
        e.codec(result)
    })
}

impl Env {
    unsafe fn action(
        &self,
        kind: i32,
        body: Option<&[u16]>,
        meta: &[i64],
        payload: Option<&[u8]>,
        extra: Option<&[u16]>,
    ) -> R<jobjectArray> {
        let out = self.array(5)?;
        self.set(out, 0, self.int_array(&[kind])?)?;
        self.set(out, 2, self.long_array(meta)?)?;
        if let Some(t) = body {
            self.set(out, 1, self.string(t)?)?;
        }
        if let Some(b) = payload {
            self.set(out, 3, self.byte_array(b)?)?;
        }
        if let Some(t) = extra {
            self.set(out, 4, self.string(t)?)?;
        }
        Ok(out)
    }
    unsafe fn optional_value(&self, state: jobjectArray, index: usize) -> R<Option<Value>> {
        self.frame(|| {
            let v = self.item(state, index)?;
            if v.is_null() {
                Ok(None)
            } else {
                self.value(v).map(Some)
            }
        })
    }
    unsafe fn save_value(&self, state: jobjectArray, index: usize, v: Option<&Value>) -> R<()> {
        self.frame(|| {
            let v = match v {
                Some(v) => self.tree(v)?,
                None => null_mut(),
            };
            self.set(state, index, v)
        })
    }
    unsafe fn request_action(&self, value: &Value, budget: i64, human: bool) -> R<jobjectArray> {
        let out = self.action(3, None, &[budget, human as i64], None, None)?;
        self.set(out, 1, self.tree(value)?)?;
        Ok(out)
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_pairCreate(
    env: *mut JNIEnv,
    _: jclass,
    label: jstring,
    host: jstring,
    buid: jstring,
    budget: jlong,
    now: jlong,
) -> jobjectArray {
    export(env, |e| {
        if !(1..=300_000).contains(&budget) {
            e.throw(
                c"java/lang/IllegalArgumentException",
                c"totalTimeoutMillis must be between 1 and 300000",
            )?;
        }
        let out = e.array(8)?;
        e.set(
            out,
            0,
            e.long_array(&[0, now.wrapping_add(budget * 1_000_000), 0, 0, 0])?,
        )?;
        for (i, v) in [label, host, buid].into_iter().enumerate() {
            e.set(out, i + 1, v)?;
        }
        Ok(out)
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_pairWait(
    env: *mut JNIEnv,
    _: jclass,
    state: jobjectArray,
    cancelled: jboolean,
    now: jlong,
) -> jint {
    if cancelled != 0 {
        return 1;
    }
    let e = Env(env);
    let result = e.frame(|| {
        let words = e.pair_words(e.item(state, 0)?)?;
        Ok(if remaining(words[1], now).is_some() {
            0
        } else {
            2
        })
    });
    result.unwrap_or(0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_pairStep(
    env: *mut JNIEnv,
    _: jclass,
    state: jobjectArray,
    event: jint,
    value: jobjectArray,
    cancelled: jboolean,
    now: jlong,
) -> jobjectArray {
    export(env, |e| {
        let words = e.item(state, 0)?;
        let state_words = e.pair_words(words)?;
        let label = e.text(e.item(state, 1)?)?;
        let _host_id = e.text(e.item(state, 2)?)?;
        let system_buid = e.text(e.item(state, 3)?)?;
        let mut snapshot = PairSnapshot {
            stage: match state_words[0] {
                0 => PairStage::BeforeConnect,
                1 => PairStage::Connecting,
                2 => PairStage::BeforeSetValue,
                3 => PairStage::SettingValue,
                4 => PairStage::SetValueResponse,
                5 => PairStage::BeforePublicKey,
                6 => PairStage::ReadingPublicKey,
                7 => PairStage::PublicKeyResponse,
                8 => PairStage::BeforeWifiAddress,
                9 => PairStage::ReadingWifiAddress,
                10 => PairStage::WifiAddressResponse,
                11 => PairStage::GeneratingRecord,
                12 => PairStage::LoggingPrepared,
                13 => PairStage::BeforeAttempt,
                14 => PairStage::LoggingAttempt,
                15 => PairStage::Pairing,
                16 => PairStage::PairResponse,
                17 => PairStage::ReportingTrust,
                18 => PairStage::BeforeSleep,
                19 => PairStage::Sleeping,
                20 => PairStage::LoggingSet,
                _ => return e.contract(c"Lockdown JNI contract: pairing stage must be 0..20"),
            },
            deadline: state_words[1],
            attempt: state_words[2],
            retry_millis: state_words[3],
            last_sleep_millis: state_words[4],
            label,
            system_buid,
            key: None,
            wifi: None,
            record: e.optional_value(state, 6)?,
            response: e.optional_value(state, 7)?,
        };
        let key = e.item(state, 4)?;
        if !key.is_null() {
            snapshot.key = Some(e.bytes(key)?)
        }
        let wifi = e.item(state, 5)?;
        if !wifi.is_null() {
            snapshot.wifi = Some(e.text(wifi)?)
        }
        if event == 3 {
            snapshot.response = Some(e.value(value)?)
        }
        if event == 4 {
            snapshot.record = Some(e.frame(|| {
                Ok(flow::pair_record(
                    e.bytes(e.item(value, 0)?)?,
                    e.bytes(e.item(value, 1)?)?,
                    e.text(e.item(value, 2)?)?,
                    e.bytes(e.item(value, 3)?)?,
                    e.text(e.item(value, 4)?)?,
                ))
            })?)
        }
        let event = match event {
            0 => PairEvent::Continue,
            1 => PairEvent::CancellationChecked {
                cancelled: cancelled != 0,
            },
            3 => PairEvent::Response,
            4 => PairEvent::GeneratedRecord,
            5 => PairEvent::SleepInterrupted,
            6 => PairEvent::ResponseTimedOut,
            _ => PairEvent::EffectCompleted,
        };
        let mut pair = Pair::from_snapshot(snapshot);
        let effect = pair.step(event, now);
        let snapshot = pair.into_snapshot();
        let stage = match snapshot.stage {
            PairStage::BeforeConnect => 0,
            PairStage::Connecting => 1,
            PairStage::BeforeSetValue => 2,
            PairStage::SettingValue => 3,
            PairStage::SetValueResponse => 4,
            PairStage::BeforePublicKey => 5,
            PairStage::ReadingPublicKey => 6,
            PairStage::PublicKeyResponse => 7,
            PairStage::BeforeWifiAddress => 8,
            PairStage::ReadingWifiAddress => 9,
            PairStage::WifiAddressResponse => 10,
            PairStage::GeneratingRecord => 11,
            PairStage::LoggingPrepared => 12,
            PairStage::BeforeAttempt => 13,
            PairStage::LoggingAttempt => 14,
            PairStage::Pairing => 15,
            PairStage::PairResponse => 16,
            PairStage::ReportingTrust => 17,
            PairStage::BeforeSleep => 18,
            PairStage::Sleeping => 19,
            PairStage::LoggingSet => 20,
        };
        e.put_longs(
            words,
            &[
                stage,
                snapshot.deadline,
                snapshot.attempt,
                snapshot.retry_millis,
                snapshot.last_sleep_millis,
            ],
        )?;
        e.frame(|| {
            let key = match &snapshot.key {
                Some(k) => e.byte_array(k)?,
                None => null_mut(),
            };
            e.set(state, 4, key)
        })?;
        e.frame(|| {
            let wifi = match &snapshot.wifi {
                Some(t) => e.string(t)?,
                None => null_mut(),
            };
            e.set(state, 5, wifi)
        })?;
        e.save_value(state, 6, snapshot.record.as_ref())?;
        e.save_value(state, 7, snapshot.response.as_ref())?;
        match effect {
            Effect::Check => e.action(1, None, &[], None, None),
            Effect::Connect(t) => e.action(2, None, &[t], None, None),
            Effect::Request(v, t, h) => e.request_action(&v, t, h),
            Effect::Generate(k, w) => e.action(4, None, &[], Some(&k), Some(&w)),
            Effect::LogSet => e.action(5, None, &[], None, None),
            Effect::LogPrepared => e.action(6, None, &[], None, None),
            Effect::LogAttempt(n) => e.action(7, None, &[n], None, None),
            Effect::Trust => e.action(8, None, &[], None, None),
            Effect::Sleep(n) => e.action(9, None, &[n], None, None),
            Effect::Done(b) => e.action(10, None, &[], b.as_deref(), None),
            Effect::Error(reason, t) => {
                let code = match reason {
                    PairError::Cancelled => 0,
                    PairError::TimedOut => 1,
                    PairError::UserDenied => 2,
                    PairError::PasswordProtected => 3,
                    PairError::Remote => 4,
                    PairError::InvalidResponse => 5,
                };
                e.action(11, Some(&t), &[code], None, None)
            }
        }
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_serviceCreate(
    env: *mut JNIEnv,
    _: jclass,
    label: jstring,
    host: jstring,
    buid: jstring,
    service: jstring,
) -> jobjectArray {
    export(env, |e| {
        let a = e.array(5)?;
        e.set(a, 0, e.long_array(&[0])?)?;
        for (i, v) in [label, host, buid, service].into_iter().enumerate() {
            e.set(a, i + 1, v)?;
        }
        Ok(a)
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_serviceStep(
    env: *mut JNIEnv,
    _: jclass,
    state: jobjectArray,
    response: jobjectArray,
) -> jobjectArray {
    export(env, |e| {
        if e.object_array_len(state)? != 5 {
            return e.contract(c"Lockdown JNI contract: service state must carry exactly 5 fields");
        }
        let a = e.item(state, 0)?;
        let words = e.longs(a)?;
        let stage = match words.as_slice() {
            [0] => ServiceStage::ConnectLockdown,
            [1] => ServiceStage::StartSession,
            [2] => ServiceStage::SessionResponse,
            [3] => ServiceStage::StartService,
            [4] => ServiceStage::ServiceResponse,
            [5] => ServiceStage::Done,
            [_] => {
                return e.contract(
                    c"Lockdown JNI contract: service stage must be 0..5; cannot step after Done",
                )
            }
            _ => {
                return e
                    .contract(c"Lockdown JNI contract: service state must carry exactly 1 word")
            }
        };
        let input = match stage {
            ServiceStage::ConnectLockdown => ServiceInput::ConnectLockdown,
            ServiceStage::StartSession => ServiceInput::StartSession {
                label: e.text(e.item(state, 1)?)?,
                host_id: e.text(e.item(state, 2)?)?,
                system_buid: e.text(e.item(state, 3)?)?,
            },
            ServiceStage::SessionResponse => ServiceInput::SessionResponse(e.value(response)?),
            ServiceStage::StartService => ServiceInput::StartService(e.text(e.item(state, 4)?)?),
            ServiceStage::ServiceResponse => ServiceInput::ServiceResponse(e.value(response)?),
            ServiceStage::Done => ServiceInput::Done,
            ServiceStage::Finished => unreachable!(),
        };
        let (next, action) = flow::service_step(input);
        let effect = match action {
            ServiceEffect::Connect { port, timeout } => {
                e.action(2, None, &[port, timeout], None, None)
            }
            ServiceEffect::Request(value, timeout) => e.request_action(&value, timeout, false),
            ServiceEffect::EnableTls(timeout) => e.action(4, None, &[timeout], None, None),
            ServiceEffect::OpenService { port, timeout, tls } => {
                e.action(5, None, &[port, timeout, tls as i64], None, None)
            }
            ServiceEffect::Done => e.action(10, None, &[], None, None),
            ServiceEffect::Error(reason, text) => {
                let code = match reason {
                    ServiceRejection::Other => 0,
                    ServiceRejection::InvalidPairRecord => 1,
                    ServiceRejection::InvalidHostId => 2,
                };
                e.action(11, Some(&text), &[code], None, None)
            }
        }?;
        let next = match next {
            ServiceStage::ConnectLockdown => 0,
            ServiceStage::StartSession => 1,
            ServiceStage::SessionResponse => 2,
            ServiceStage::StartService => 3,
            ServiceStage::ServiceResponse => 4,
            ServiceStage::Done => 5,
            ServiceStage::Finished => 6,
        };
        e.put_longs(a, &[next])?;
        Ok(effect)
    })
}
unsafe fn now(e: &Env, io: jobject) -> R<i64> {
    let m = e.method(
        io,
        jni_member!(
            method,
            "run/jianyun/coplay/transport/LockdownIo",
            c"now",
            c"()J"
        ),
    )?;
    let n = ((**e.0).CallLongMethodA.unwrap())(e.0, io, m, std::ptr::null());
    e.ok()?;
    Ok(n)
}
unsafe fn fully(
    e: &Env,
    io: jobject,
    n: usize,
    deadline: i64,
    human: bool,
) -> Result<Vec<u8>, (i32, Text)> {
    let pending = |_: Fault| (0, Vec::new());
    let mut out = vec![0; n];
    let mut offset = 0;
    while offset < n {
        let step = e
            .frame(|| {
                let m = e.method(
                    io,
                    jni_member!(
                        method,
                        "run/jianyun/coplay/transport/LockdownIo",
                        c"verify",
                        c"()V"
                    ),
                )?;
                ((**e.0).CallVoidMethodA.unwrap())(e.0, io, m, std::ptr::null());
                e.ok()?;
                let left = remaining(deadline, now(e, io)?);
                if left.is_none() {
                    return Ok(None);
                }
                let wait = if human {
                    left.unwrap().min(100)
                } else {
                    left.unwrap()
                };
                let a = e.call(
                    io,
                    jni_member!(
                        method,
                        "run/jianyun/coplay/transport/LockdownIo",
                        c"recv",
                        c"(IJ)[B"
                    ),
                    &[
                        jvalue {
                            i: (n - offset) as i32,
                        },
                        jvalue { j: wait },
                    ],
                )?;
                if a.is_null() {
                    Ok(Some(None))
                } else {
                    Ok(Some(Some(e.bytes(a)?)))
                }
            })
            .map_err(pending)?;
        let bytes = match step {
            None => {
                return Err((
                    if human { 2 } else { 1 },
                    text("Timed out while reading Lockdown plist frame"),
                ))
            }
            Some(None) => {
                if human {
                    continue;
                } else {
                    return Err((1, text("Timed out while reading Lockdown plist frame")));
                }
            }
            Some(Some(b)) => b,
        };
        if bytes.is_empty() {
            return Err((
                3,
                text("USBMUX TCP stream ended inside a Lockdown plist frame"),
            ));
        }
        if bytes.len() > n - offset {
            let _ = e.throw(
                c"java/lang/ArrayIndexOutOfBoundsException",
                c"Lockdown stream returned more bytes than requested",
            );
            return Err((0, Vec::new()));
        }
        out[offset..offset + bytes.len()].copy_from_slice(&bytes);
        offset += bytes.len();
    }
    Ok(out)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_transport_NativeLockdown_read(
    env: *mut JNIEnv,
    _: jclass,
    max: jint,
    io: jobject,
    budget: jlong,
    human: jboolean,
) -> jobjectArray {
    export(env, |e| {
        let deadline = now(e, io)?.wrapping_add(budget * 1_000_000);
        let read = (|| {
            let header = fully(e, io, 4, deadline, human != 0)?;
            let n = lockdown::frame_length(*header.first_chunk::<4>().unwrap_or(&[0; 4]), max)
                .map_err(|message| (3, message))?;
            fully(e, io, n, deadline, human != 0)
        })();
        e.ok()?;
        let a = e.array(3)?;
        match read {
            Ok(b) => {
                e.set(a, 0, e.int_array(&[0])?)?;
                e.set(a, 1, e.byte_array(&b)?)?;
            }
            Err((0, _)) => return Err(Fault::Source),
            Err((kind, t)) => {
                e.set(a, 0, e.int_array(&[kind])?)?;
                e.set(a, 2, e.string(&t)?)?;
            }
        }
        Ok(a)
    })
}
