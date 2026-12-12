use carplay_core::session::airplay::cluster_content::{
    ContentSnapshot, ContentStateSnapshot, Event, State, Url,
};
use jni_sys::{jboolean, jclass, jint, jlongArray, jobject, jobjectArray, jstring, jvalue, JNIEnv};
use std::ptr::null_mut;

trait ContentToken: Sized {
    fn token(&self) -> Vec<i64>;
    fn from_token(words: &[i64]) -> Option<Self>;
}
impl ContentToken for State {
    fn token(&self) -> Vec<i64> {
        let state = self.snapshot();
        let mut words = vec![
            1,
            state.content.is_some() as i64,
            state.content.as_ref().map_or(0, |c| c.stream as i64),
            state.content.as_ref().is_some_and(|c| c.shown) as i64,
        ];
        for url in [
            state.retained.as_ref(),
            state.content.as_ref().and_then(|c| c.requested.as_ref()),
            state.content.as_ref().and_then(|c| c.displayed.as_ref()),
        ] {
            words.push(url.as_ref().map_or(-1, |s| s.len() as i64));
            if let Some(url) = url {
                words.extend(url.iter().map(|&unit| unit as i64));
            }
        }
        words
    }

    fn from_token(words: &[i64]) -> Option<Self> {
        let [1, present @ 0..=1, stream, shown @ 0..=1, rest @ ..] = words else {
            return None;
        };
        let stream = i32::try_from(*stream).ok()?;
        let mut rest = rest;
        let mut urls = Vec::with_capacity(3);
        for _ in 0..3 {
            let (&length, tail) = rest.split_first()?;
            rest = tail;
            if length == -1 {
                urls.push(None);
                continue;
            }
            let length = usize::try_from(length).ok()?;
            if length > rest.len() {
                return None;
            }
            urls.push(Some(
                rest[..length]
                    .iter()
                    .map(|&v| u16::try_from(v))
                    .collect::<Result<Url, _>>()
                    .ok()?,
            ));
            rest = &rest[length..];
        }
        if !rest.is_empty() {
            return None;
        }
        let mut urls = urls.into_iter();
        let retained = urls.next()?;
        let requested = urls.next()?;
        let displayed = urls.next()?;
        let content = if *present == 1 {
            Some(ContentSnapshot {
                stream,
                requested,
                displayed,
                shown: *shown == 1,
            })
        } else {
            if stream != 0 || *shown != 0 || requested.is_some() || displayed.is_some() {
                return None;
            }
            None
        };
        Some(Self::from_snapshot(ContentStateSnapshot {
            retained,
            content,
        }))
    }
}

unsafe fn invalid(env: *mut JNIEnv) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        (f.ThrowNew.unwrap())(env, class, c"Invalid cluster content value".as_ptr());
        (f.DeleteLocalRef.unwrap())(env, class);
    }
}

unsafe fn read(env: *mut JNIEnv, token: jlongArray) -> Option<State> {
    let f = &**env;
    if token.is_null() {
        invalid(env);
        return None;
    }
    let size = (f.GetArrayLength.unwrap())(env, token);
    let mut words = vec![0; size as usize];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, size, words.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    let state = State::from_token(&words);
    if state.is_none() {
        invalid(env);
    }
    state
}

unsafe fn string(env: *mut JNIEnv, value: jstring) -> Option<Vec<u16>> {
    if value.is_null() {
        return None;
    }
    let f = &**env;
    let size = (f.GetStringLength.unwrap())(env, value);
    let mut units = vec![0; size as usize];
    (f.GetStringRegion.unwrap())(env, value, 0, size, units.as_mut_ptr());
    Some(units)
}

unsafe fn token(env: *mut JNIEnv, state: &State) -> jlongArray {
    let words = state.token();
    let f = &**env;
    let array = (f.NewLongArray.unwrap())(env, words.len() as jint);
    if !array.is_null() {
        (f.SetLongArrayRegion.unwrap())(env, array, 0, words.len() as jint, words.as_ptr());
    }
    array
}

unsafe fn boxed(env: *mut JNIEnv, value: i32, boolean: bool) -> jobject {
    let f = &**env;
    let (name, signature, argument) = if boolean {
        (
            c"java/lang/Boolean",
            c"(Z)Ljava/lang/Boolean;",
            jvalue { z: value as u8 },
        )
    } else {
        (
            c"java/lang/Integer",
            c"(I)Ljava/lang/Integer;",
            jvalue { i: value },
        )
    };
    let class = (f.FindClass.unwrap())(env, name.as_ptr());
    if class.is_null() {
        return null_mut();
    }
    let method = (jni_platform_lookup!("java/lang/", f.GetStaticMethodID.unwrap()))(
        env,
        class,
        c"valueOf".as_ptr(),
        signature.as_ptr(),
    );
    let object = if method.is_null() {
        null_mut()
    } else {
        (f.CallStaticObjectMethodA.unwrap())(env, class, method, &argument)
    };
    (f.DeleteLocalRef.unwrap())(env, class);
    object
}

unsafe fn array(env: *mut JNIEnv, values: &[jobject]) -> jobjectArray {
    let f = &**env;
    let class = (f.FindClass.unwrap())(env, c"java/lang/Object".as_ptr());
    if class.is_null() {
        return null_mut();
    }
    let result = (f.NewObjectArray.unwrap())(env, values.len() as jint, class, null_mut());
    (f.DeleteLocalRef.unwrap())(env, class);
    for (index, &value) in values.iter().enumerate() {
        if !result.is_null() {
            (f.SetObjectArrayElement.unwrap())(env, result, index as jint, value);
        }
        if !value.is_null() {
            (f.DeleteLocalRef.unwrap())(env, value);
        }
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeClusterContent_create(
    env: *mut JNIEnv,
    _class: jclass,
    initial: jstring,
) -> jlongArray {
    let state = State::new(string(env, initial));
    if ((**env).ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    token(env, &state)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeClusterContent_change(
    env: *mut JNIEnv,
    _class: jclass,
    value: jlongArray,
    event: jint,
    stream: jint,
    url: jstring,
    flags: jint,
    expected: jint,
) -> jobjectArray {
    if !(1..=12).contains(&event)
        || !(0..32).contains(&flags)
        || ([3, 4, 10].contains(&event) && url.is_null())
    {
        invalid(env);
        return null_mut();
    }
    let Some(state) = read(env, value) else {
        return null_mut();
    };
    let url = string(env, url);
    if ((**env).ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    let closed = flags & 1 != 0;
    let configured = flags & 2 != 0;
    let send = flags & 4 != 0;
    let ui_sent = flags & 8 != 0;
    let frame_sent = flags & 16 != 0;
    let event = match event {
        1 => Event::Accepted {
            stream,
            initial: url,
        },
        2 => Event::Clear,
        3 => Event::Select {
            stream,
            url,
            closed,
            configured,
            send,
        },
        4 => Event::Restore {
            url,
            closed,
            configured,
            send,
        },
        5 | 6 => Event::Visibility {
            stream,
            shown: event == 5,
            closed,
        },
        7 => Event::Reapply,
        8 => Event::ShowAllowed { stream, closed },
        9 => Event::KeyFrame {
            stream,
            closed,
            ui_sent,
        },
        10 => Event::CommitShow {
            stream,
            expected,
            url,
            closed,
            ui_sent,
            frame_sent,
        },
        11 => Event::CommitStop {
            expected,
            closed,
            sent: ui_sent,
        },
        12 => Event::RecoveryAllowed { stream, closed },
        _ => return null_mut(),
    };
    let change = state.apply(event);
    let send_url = change.send_url.as_ref().map_or(null_mut(), |url| {
        ((**env).NewString.unwrap())(env, url.as_ptr(), url.len() as jint)
    });
    array(
        env,
        &[
            token(env, &change.state),
            boxed(env, change.state.stream().unwrap_or(0), false),
            boxed(env, change.accepted as i32, true),
            send_url,
            boxed(env, change.need_key_frame as i32, true),
            boxed(env, change.rotate_route_token as i32, true),
        ],
    )
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeClusterContent_route(
    env: *mut JNIEnv,
    _class: jclass,
    value: jlongArray,
    closed: jboolean,
    stream: jint,
) -> jobjectArray {
    let Some(state) = read(env, value) else {
        return null_mut();
    };
    let Some(content) = state.route(closed != 0, stream) else {
        return null_mut();
    };
    let displayed = content.displayed.as_ref().map_or(null_mut(), |url| {
        ((**env).NewString.unwrap())(env, url.as_ptr(), url.len() as jint)
    });
    array(env, &[boxed(env, content.stream, false), displayed])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn opaque_snapshots_keep_all_java_utf16_units_and_reject_malformed_values() {
        let state = State::new(Some(vec![0, 0xd800, 0xdc00, 0xffff]))
            .apply(Event::Accepted {
                stream: 1,
                initial: Some(vec![]),
            })
            .state;
        assert_eq!(State::from_token(&state.token()), Some(state));
        assert!(State::from_token(&[1, 0, 0, 0, i64::MAX, -1, -1]).is_none());
        assert!(State::from_token(&[1, 0, 0, 0, 1, 65536, -1, -1]).is_none());
    }
}
