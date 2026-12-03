use carplay_core::session::playback::{
    auto_play_policy, AutoPlay, AutoPlayAction, AutoPlayEvent, AutoPlaySnapshot, GlanceSong,
    GlanceSongSnapshot, Navigation, NavigationSnapshot, NowPlaying, NowPlayingSnapshot,
    RendererPlayback, RendererSnapshot,
};
use jni_sys::{
    jboolean, jbyteArray, jclass, jint, jlong, jlongArray, jobject, jobjectArray, jvalue, JNIEnv,
};
use std::ptr::null_mut;

trait PlaybackToken: Sized {
    fn encode(&self) -> Vec<i64>;
    fn decode(words: &[i64]) -> Option<Self>;
}

impl PlaybackToken for NowPlaying {
    fn encode(&self) -> Vec<i64> {
        let snapshot = self.snapshot();
        let numbers = [
            snapshot.artwork_transfer_id,
            snapshot.duration_millis,
            snapshot.elapsed_millis,
        ];
        let text = [
            &snapshot.title,
            &snapshot.album,
            &snapshot.artist,
            &snapshot.source_app,
        ];
        let mut out: Vec<i64> = numbers.iter().map(|v| v.unwrap_or(-1)).collect();
        out.push(snapshot.playing as i64);
        for value in text {
            out.push(value.as_ref().map_or(-1, |v| v.len() as i64));
            if let Some(value) = value {
                out.extend(value.iter().map(|&v| v as i64));
            }
        }
        out
    }
    fn decode(words: &[i64]) -> Option<Self> {
        if words.len() < 8
            || !(-1..=255).contains(&words[0])
            || words[1..3]
                .iter()
                .any(|&v| !(-1..=u32::MAX as i64).contains(&v))
            || !(0..=1).contains(&words[3])
        {
            return None;
        }
        let mut numbers = [None; 3];
        let mut text = [None, None, None, None];
        for (to, &value) in numbers.iter_mut().zip(words) {
            *to = (value >= 0).then_some(value);
        }
        let mut cursor = 4;
        for text in &mut text {
            let length = *words.get(cursor)?;
            cursor += 1;
            if length == -1 {
                continue;
            }
            if length < 0 || length as u64 > words.len().saturating_sub(cursor) as u64 {
                return None;
            }
            let end = cursor + length as usize;
            *text = Some(
                words[cursor..end]
                    .iter()
                    .map(|&v| u16::try_from(v).ok())
                    .collect::<Option<_>>()?,
            );
            cursor = end;
        }
        (cursor == words.len()).then(|| {
            let [title, album, artist, source_app] = text;
            Self::from_snapshot(NowPlayingSnapshot {
                title,
                album,
                artist,
                source_app,
                artwork_transfer_id: numbers[0],
                duration_millis: numbers[1],
                elapsed_millis: numbers[2],
                playing: words[3] != 0,
            })
        })
    }
}

impl PlaybackToken for GlanceSong {
    fn encode(&self) -> Vec<i64> {
        let state = self.snapshot();
        let mut out = Vec::new();
        for value in [&state.title, &state.artist] {
            match value {
                Some(units) => {
                    out.push(units.len() as i64);
                    out.extend(units.iter().map(|&v| v as i64));
                }
                None => out.push(-1),
            }
        }
        out.push(state.playing as i64);
        out
    }
    fn decode(words: &[i64]) -> Option<Self> {
        let mut cursor = 0;
        let mut parts = [None, None];
        for part in &mut parts {
            let length = *words.get(cursor)?;
            cursor += 1;
            if length == -1 {
                continue;
            }
            if length < 0 || length as u64 > words.len().saturating_sub(cursor) as u64 {
                return None;
            }
            let end = cursor + length as usize;
            *part = Some(
                words[cursor..end]
                    .iter()
                    .map(|&v| u16::try_from(v).ok())
                    .collect::<Option<_>>()?,
            );
            cursor = end;
        }
        let playing = *words.get(cursor)?;
        cursor += 1;
        if cursor != words.len() || !(0..=1).contains(&playing) {
            return None;
        }
        Some(Self::from_snapshot(GlanceSongSnapshot {
            title: parts[0].take(),
            artist: parts[1].take(),
            playing: playing != 0,
        }))
    }
}

impl PlaybackToken for Navigation {
    fn encode(&self) -> Vec<i64> {
        let state = self.state_snapshot();
        let mut words = vec![state.next];
        for entry in &state.renderers {
            words.extend([
                entry.id,
                entry.stream.map_or(i64::MIN, i64::from),
                entry.until,
                entry.priority as i64,
                entry.played as i64,
            ]);
        }
        words
    }
    fn decode(words: &[i64]) -> Option<Self> {
        if words.is_empty() || !(words.len() - 1).is_multiple_of(5) {
            return None;
        }
        let mut entries = Vec::new();
        for row in words[1..].chunks_exact(5) {
            if row[1] != i64::MIN && row[1] != row[1] as i32 as i64
                || !(0..=1).contains(&row[3])
                || !(0..=1).contains(&row[4])
            {
                return None;
            }
            entries.push(RendererSnapshot {
                id: row[0],
                stream: (row[1] != i64::MIN).then_some(row[1] as i32),
                until: row[2],
                priority: row[3] != 0,
                played: row[4] != 0,
            });
        }
        Some(Self::from_snapshot(NavigationSnapshot {
            next: words[0],
            renderers: entries,
        }))
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_autoPlayDuplicate(
    _env: *mut JNIEnv,
    _class: jclass,
    same_session: jboolean,
) -> jboolean {
    (same_session != 0) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_autoPlayTransition(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    event: jint,
    ownership: jlongArray,
    presence: jlongArray,
) -> jlong {
    let event = match event {
        0 => AutoPlayEvent::Reset,
        1 => AutoPlayEvent::BluetoothOn,
        2 => AutoPlayEvent::BluetoothOff,
        _ => AutoPlayEvent::Cancel,
    };
    let allowed = match event {
        AutoPlayEvent::BluetoothOn | AutoPlayEvent::BluetoothOff => {
            match super::ownership::read_view(env, ownership, presence) {
                Some(view) => view.auto_play_allowed(),
                None => return token,
            }
        }
        _ => true,
    };
    let mut state = AutoPlay::from_snapshot(AutoPlaySnapshot {
        checks: token as u32 as i32,
        action: match (token as u64 >> 32) & 3 {
            0 => AutoPlayAction::Wait,
            1 => AutoPlayAction::Send,
            _ => AutoPlayAction::GiveUp,
        },
    });
    state.apply(event, allowed);
    let snapshot = state.snapshot();
    (u64::from(snapshot.checks as u32) | ((snapshot.action as u64) << 32)) as i64
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_autoPlayQuery(
    _env: *mut JNIEnv,
    _class: jclass,
    token: jlong,
    field: jint,
) -> jlong {
    let policy = auto_play_policy();
    match field {
        0 => token as u32 as i32 as i64,
        1 => ((token as u64 >> 32) & 3) as i64,
        2 => policy.maximum_checks as i64,
        3 => policy.initial_millis,
        4 => policy.retry_millis,
        _ => 0,
    }
}

unsafe fn invalid(env: *mut JNIEnv) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        (f.ThrowNew.unwrap())(env, class, c"Invalid playback state value".as_ptr());
    }
}
unsafe fn array(env: *mut JNIEnv, words: &[i64]) -> jlongArray {
    let f = &**env;
    let result = (f.NewLongArray.unwrap())(env, words.len() as jint);
    if !result.is_null() {
        (f.SetLongArrayRegion.unwrap())(env, result, 0, words.len() as jint, words.as_ptr());
    }
    result
}
unsafe fn read(env: *mut JNIEnv, owner: jobjectArray) -> Option<Vec<i64>> {
    let f = &**env;
    if owner.is_null() || (f.GetArrayLength.unwrap())(env, owner) != 1 {
        invalid(env);
        return None;
    }
    let token = (f.GetObjectArrayElement.unwrap())(env, owner, 0);
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    if token.is_null() {
        invalid(env);
        return None;
    }
    let length = (f.GetArrayLength.unwrap())(env, token);
    let mut words = vec![0; length as usize];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, length, words.as_mut_ptr());
    (f.DeleteLocalRef.unwrap())(env, token);
    ((f.ExceptionCheck.unwrap())(env) == 0).then_some(words)
}
unsafe fn save(env: *mut JNIEnv, owner: jobjectArray, words: &[i64]) {
    let token = array(env, words);
    if !token.is_null() {
        ((**env).SetObjectArrayElement.unwrap())(env, owner, 0, token);
        ((**env).DeleteLocalRef.unwrap())(env, token);
    }
}
unsafe fn now(env: *mut JNIEnv, owner: jobjectArray) -> Option<NowPlaying> {
    let state = NowPlaying::decode(&read(env, owner)?);
    if state.is_none() {
        invalid(env);
    }
    state
}
unsafe fn navigation(env: *mut JNIEnv, owner: jobjectArray) -> Option<Navigation> {
    let state = Navigation::decode(&read(env, owner)?);
    if state.is_none() {
        invalid(env);
    }
    state
}
unsafe fn snapshot(env: *mut JNIEnv, state: &NowPlaying) -> jobject {
    let state = state.snapshot();
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 20) < 0 {
        return null_mut();
    }
    let result = (|| -> Option<jobject> {
        let class = (f.FindClass.unwrap())(env, c"run/jianyun/coplay/media/CarPlayNowPlaying".as_ptr());
        if class.is_null() { return None; }
        let init = jni_member!(method, "run/jianyun/coplay/media/CarPlayNowPlaying", c"<init>", c"(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Integer;Ljava/lang/String;Ljava/lang/Long;Ljava/lang/Long;Z)V", f.GetMethodID.unwrap(), env, class);
        if init.is_null() { return None; }
        let mut strings = [null_mut(); 4];
        for (index, value) in [&state.title, &state.album, &state.artist, &state.source_app].iter().enumerate() {
            if let Some(value) = value {
                strings[index] = (f.NewString.unwrap())(env, value.as_ptr(), value.len() as jint);
                if strings[index].is_null() { return None; }
            }
        }
        let mut numbers = [null_mut(); 3];
        for (index, value) in [state.artwork_transfer_id, state.duration_millis, state.elapsed_millis].iter().enumerate() {
            if let Some(value) = value {
                let class_name = if index == 0 { c"java/lang/Integer" } else { c"java/lang/Long" };
                let signature = if index == 0 { c"(I)Ljava/lang/Integer;" } else { c"(J)Ljava/lang/Long;" };
                let class = (f.FindClass.unwrap())(env, class_name.as_ptr());
                if class.is_null() { return None; }
                let method = (jni_platform_lookup!("java/lang/", f.GetStaticMethodID.unwrap()))(env, class, c"valueOf".as_ptr(), signature.as_ptr());
                if method.is_null() { return None; }
                let arg = if index == 0 { jvalue { i: *value as jint } } else { jvalue { j: *value } };
                numbers[index] = (f.CallStaticObjectMethodA.unwrap())(env, class, method, [arg].as_ptr());
                if (f.ExceptionCheck.unwrap())(env) != 0 { return None; }
                if numbers[index].is_null() { return None; }
            }
        }
        let args = [jvalue { l: strings[0] }, jvalue { l: strings[1] }, jvalue { l: strings[2] }, jvalue { l: numbers[0] },
            jvalue { l: strings[3] }, jvalue { l: numbers[1] }, jvalue { l: numbers[2] }, jvalue { z: state.playing as jboolean }];
        let result = (f.NewObjectA.unwrap())(env, class, init, args.as_ptr());
        if (f.ExceptionCheck.unwrap())(env) != 0 { return None; }
        Some(result)
    })().unwrap_or(null_mut());
    (f.PopLocalFrame.unwrap())(env, result)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_nowCreate(
    env: *mut JNIEnv,
    _: jclass,
) -> jlongArray {
    array(env, &NowPlaying::default().encode())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_nowSnapshot(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
) -> jobject {
    now(env, owner).map_or(null_mut(), |state| snapshot(env, &state))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_nowAccept(
    env: *mut JNIEnv,
    class: jclass,
    owner: jobjectArray,
    id: jint,
    payload: jbyteArray,
) -> jobject {
    let Some(mut state) = now(env, owner) else {
        return null_mut();
    };
    let Some(bytes) = copy_bytes(env, payload) else {
        return null_mut();
    };
    let Some(mut decode) = text_decoder(
        env,
        class,
        jni_member!(
            static_method,
            "run/jianyun/coplay/media/NativePlaybackCore",
            c"decodeText",
            c"([B)Ljava/lang/String;"
        ),
    ) else {
        return null_mut();
    };
    let changed = state.accept(id, &bytes, |bytes| decode(bytes));
    if ((**env).ExceptionCheck.unwrap())(env) != 0 || !changed {
        return null_mut();
    }
    let result = snapshot(env, &state);
    if !result.is_null() {
        save(env, owner, &state.encode());
    }
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_nowClear(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    all: jboolean,
) -> jobject {
    let Some(mut state) = now(env, owner) else {
        return null_mut();
    };
    if !state.clear(all != 0) {
        return null_mut();
    }
    let result = snapshot(env, &state);
    if !result.is_null() {
        save(env, owner, &state.encode());
    }
    result
}
unsafe fn text_decoder(
    env: *mut JNIEnv,
    class: jclass,
    (name, signature): (&'static std::ffi::CStr, &'static std::ffi::CStr),
) -> Option<impl FnMut(&[u8]) -> Option<Vec<u16>>> {
    let f = &**env;
    let decode = (f.GetStaticMethodID.unwrap())(env, class, name.as_ptr(), signature.as_ptr());
    if decode.is_null() {
        return None;
    }
    Some(move |bytes: &[u8]| -> Option<Vec<u16>> {
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        let array = (f.NewByteArray.unwrap())(env, bytes.len() as jint);
        if array.is_null() {
            return None;
        }
        (f.SetByteArrayRegion.unwrap())(
            env,
            array,
            0,
            bytes.len() as jint,
            bytes.as_ptr() as *const i8,
        );
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            (f.DeleteLocalRef.unwrap())(env, array);
            return None;
        }
        let value = (f.CallStaticObjectMethodA.unwrap())(
            env,
            class,
            decode,
            [jvalue { l: array }].as_ptr(),
        );
        (f.DeleteLocalRef.unwrap())(env, array);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        if value.is_null() {
            return None;
        }
        let length = (f.GetStringLength.unwrap())(env, value);
        let mut units = vec![0; length as usize];
        (f.GetStringRegion.unwrap())(env, value, 0, length, units.as_mut_ptr());
        (f.DeleteLocalRef.unwrap())(env, value);
        Some(units)
    })
}

unsafe fn copy_bytes(env: *mut JNIEnv, payload: jbyteArray) -> Option<Vec<u8>> {
    let f = &**env;
    let length = (f.GetArrayLength.unwrap())(env, payload);
    let mut bytes = vec![0u8; length as usize];
    (f.GetByteArrayRegion.unwrap())(env, payload, 0, length, bytes.as_mut_ptr() as *mut i8);
    ((f.ExceptionCheck.unwrap())(env) == 0).then_some(bytes)
}

unsafe fn glance(env: *mut JNIEnv, owner: jobjectArray) -> Option<GlanceSong> {
    let state = GlanceSong::decode(&read(env, owner)?);
    if state.is_none() {
        invalid(env);
    }
    state
}

unsafe fn glance_snapshot(env: *mut JNIEnv, state: &GlanceSong) -> jobject {
    let state = state.snapshot();
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 12) < 0 {
        return null_mut();
    }
    let result = (|| -> Option<jobject> {
        let class =
            (f.FindClass.unwrap())(env, c"run/jianyun/coplay/media/CarPlayGlanceSong".as_ptr());
        if class.is_null() {
            return None;
        }
        let init = jni_member!(
            method,
            "run/jianyun/coplay/media/CarPlayGlanceSong",
            c"<init>",
            c"(Ljava/lang/String;Ljava/lang/String;Z)V",
            f.GetMethodID.unwrap(),
            env,
            class
        );
        if init.is_null() {
            return None;
        }
        let mut strings = [null_mut(); 2];
        for (index, value) in [&state.title, &state.artist].iter().enumerate() {
            if let Some(value) = value {
                strings[index] = (f.NewString.unwrap())(env, value.as_ptr(), value.len() as jint);
                if strings[index].is_null() {
                    return None;
                }
            }
        }
        let args = [
            jvalue { l: strings[0] },
            jvalue { l: strings[1] },
            jvalue {
                z: state.playing as jboolean,
            },
        ];
        let result = (f.NewObjectA.unwrap())(env, class, init, args.as_ptr());
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        Some(result)
    })()
    .unwrap_or(null_mut());
    (f.PopLocalFrame.unwrap())(env, result)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_glanceCreate(
    env: *mut JNIEnv,
    _: jclass,
) -> jlongArray {
    array(env, &GlanceSong::default().encode())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_glanceSnapshot(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
) -> jobject {
    glance(env, owner).map_or(null_mut(), |state| glance_snapshot(env, &state))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_glanceAccept(
    env: *mut JNIEnv,
    class: jclass,
    owner: jobjectArray,
    id: jint,
    payload: jbyteArray,
) -> jobject {
    let Some(mut state) = glance(env, owner) else {
        return null_mut();
    };
    let Some(bytes) = copy_bytes(env, payload) else {
        return null_mut();
    };
    let Some(mut decode) = text_decoder(
        env,
        class,
        jni_member!(
            static_method,
            "run/jianyun/coplay/media/NativePlaybackCore",
            c"decodeRawText",
            c"([B)Ljava/lang/String;"
        ),
    ) else {
        return null_mut();
    };
    let changed = state.accept(id, &bytes, |bytes| decode(bytes));
    if ((**env).ExceptionCheck.unwrap())(env) != 0 || !changed {
        return null_mut();
    }
    let result = glance_snapshot(env, &state);
    if !result.is_null() {
        save(env, owner, &state.encode());
    }
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_glanceClear(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
) -> jobject {
    let Some(mut state) = glance(env, owner) else {
        return null_mut();
    };
    if !state.clear() {
        return null_mut();
    }
    let result = glance_snapshot(env, &state);
    if !result.is_null() {
        save(env, owner, &state.encode());
    }
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_navigationCreate(
    env: *mut JNIEnv,
    _: jclass,
) -> jlongArray {
    array(env, &Navigation::new().encode())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_navigationEvent(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    event: jint,
    id: jlong,
    stream: jint,
    has_stream: jboolean,
    now: jlong,
    buffered: jlong,
    tail: jlong,
    priority: jboolean,
) -> jlong {
    let Some(mut state) = navigation(env, owner) else {
        return 0;
    };
    let result = match event {
        0 => state.open(),
        1 => {
            state.report_playback(RendererPlayback {
                id,
                stream: (has_stream != 0).then_some(stream),
                now,
                buffered,
                tail,
                priority: priority != 0,
            });
            0
        }
        2 => {
            state.close(id);
            0
        }
        3 => return state.contains(id) as jlong,
        _ => {
            invalid(env);
            return 0;
        }
    };
    save(env, owner, &state.encode());
    result
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_NativePlaybackCore_navigationSnapshot(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    now: jlong,
) -> jlongArray {
    let Some(mut state) = navigation(env, owner) else {
        return null_mut();
    };
    let activity = state.activity(now);
    let result = array(
        env,
        &[
            activity.active as i64,
            activity.route.is_some() as i64,
            activity.route.unwrap_or(0) as i64,
            activity.priority as i64,
        ],
    );
    if !result.is_null() {
        save(env, owner, &state.encode());
    }
    result
}

use carplay_core::session::playback::artwork_recovery::{
    Metadata, MetadataSnapshot, Recovery, RecoveryEvent, RecoveryPhase, RecoverySnapshot,
};
impl PlaybackToken for Metadata {
    fn decode(words: &[i64]) -> Option<Self> {
        if words.len() < 11 {
            return None;
        }
        let mut numbers = [None; 3];
        let mut text = [None, None, None, None];
        for i in 0..3 {
            if !(0..=1).contains(&words[i * 2]) {
                return None;
            }
            numbers[i] = (words[i * 2] != 0).then_some(words[i * 2 + 1]);
        }
        if !(0..=1).contains(&words[6]) {
            return None;
        }

        let mut at = 7;
        for text in &mut text {
            let len = *words.get(at)?;
            at += 1;
            if len == -1 {
                continue;
            }
            let len = usize::try_from(len).ok()?;
            let end = at.checked_add(len)?;
            let part = words.get(at..end)?;
            *text = Some(
                part.iter()
                    .map(|&v| u16::try_from(v).ok())
                    .collect::<Option<_>>()?,
            );
            at = end;
        }
        (at == words.len()).then(|| {
            let [title, album, artist, source_app] = text;
            Self::from_snapshot(MetadataSnapshot {
                artwork_transfer_id: numbers[0],
                duration_millis: numbers[1],
                elapsed_millis: numbers[2],
                playing: words[6] != 0,
                title,
                album,
                artist,
                source_app,
            })
        })
    }
    fn encode(&self) -> Vec<i64> {
        let snapshot = self.snapshot();
        let mut out = Vec::new();
        for value in [
            snapshot.artwork_transfer_id,
            snapshot.duration_millis,
            snapshot.elapsed_millis,
        ] {
            out.extend([value.is_some() as i64, value.unwrap_or(0)]);
        }
        out.push(snapshot.playing as i64);
        for text in [
            &snapshot.title,
            &snapshot.album,
            &snapshot.artist,
            &snapshot.source_app,
        ] {
            out.push(text.as_ref().map_or(-1, |s| s.len() as i64));
            if let Some(s) = text {
                out.extend(s.iter().map(|&v| v as i64));
            }
        }
        out
    }
}

impl PlaybackToken for Recovery {
    fn encode(&self) -> Vec<i64> {
        let state = self.snapshot();
        let metadata = state
            .observed
            .clone()
            .map(Metadata::from_snapshot)
            .as_ref()
            .map(Metadata::encode)
            .unwrap_or_default();
        let mut out = vec![
            state.generation,
            state.bound as i64,
            state.color as i64,
            state.attempted as i64,
            state.scheduled as i64,
            state.in_flight as i64,
            metadata.len() as i64,
        ];
        out.extend(metadata);
        out.extend(state.events.into_iter().map(|event| event as i64 + 1));
        out
    }
    fn decode(words: &[i64]) -> Option<Self> {
        if words.len() < 7 || words[1..6].iter().any(|v| !(0..=1).contains(v)) {
            return None;
        }
        let len = usize::try_from(words[6]).ok()?;
        let end = 7usize.checked_add(len)?;
        let metadata = words.get(7..end)?;
        let events = words.get(end..)?.to_vec();
        if events.iter().any(|v| !(1..=4).contains(v)) {
            return None;
        }
        Some(Self::from_snapshot(RecoverySnapshot {
            generation: words[0],
            bound: words[1] != 0,
            color: words[2] != 0,
            attempted: words[3] != 0,
            scheduled: words[4] != 0,
            in_flight: words[5] != 0,
            observed: if len == 0 {
                None
            } else {
                Some(Metadata::decode(metadata)?.snapshot())
            },
            events: events
                .into_iter()
                .map(|event| match event {
                    1 => RecoveryEvent::TrackChanged,
                    2 => RecoveryEvent::Paused,
                    3 => RecoveryEvent::ColorAvailable,
                    _ => RecoveryEvent::Disallowed,
                })
                .collect(),
        }))
    }
}

unsafe fn metadata(env: *mut JNIEnv, value: jlongArray) -> Option<Metadata> {
    let f = &**env;
    if value.is_null() {
        invalid(env);
        return None;
    }
    let len = (f.GetArrayLength.unwrap())(env, value);
    let mut words = vec![0; len as usize];
    (f.GetLongArrayRegion.unwrap())(env, value, 0, len, words.as_mut_ptr());
    let result = Metadata::decode(&words);
    if result.is_none() {
        invalid(env);
    }
    result
}
unsafe fn recovery(env: *mut JNIEnv, owner: jobjectArray) -> Option<Recovery> {
    let state = Recovery::decode(&read(env, owner)?);
    if state.is_none() {
        invalid(env);
    }
    state
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativeTrackChanged(
    env: *mut JNIEnv,
    _: jclass,
    old: jlongArray,
    new: jlongArray,
) -> jboolean {
    match (metadata(env, old), metadata(env, new)) {
        (Some(old), Some(new)) => old.track_changed(&new) as jboolean,
        _ => 0,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativeRecoveryCreate(
    env: *mut JNIEnv,
    _: jclass,
) -> jlongArray {
    array(env, &Recovery::default().encode())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativeRecoveryQuery(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    field: jint,
) -> jlong {
    let Some(state) = recovery(env, owner) else {
        return 0;
    };
    match field {
        0 => state.generation(),
        1 => state.scheduled() as i64,
        _ => {
            invalid(env);
            0
        }
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativeRecoveryPrepare(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    action: jint,
    token: jlong,
    info: jlongArray,
    color: jboolean,
) -> jboolean {
    let Some(mut state) = recovery(env, owner) else {
        return 0;
    };
    let Some(info) = metadata(env, info) else {
        return 0;
    };
    let phase = match action {
        0 => Some(RecoveryPhase::Schedule),
        1 => Some(RecoveryPhase::Begin),
        2 => Some(RecoveryPhase::Validate),
        3 => Some(RecoveryPhase::Send),
        _ => None,
    };
    let result = phase.is_some_and(|phase| state.prepare_phase(phase, token, info, color != 0));
    save(env, owner, &state.encode());
    result as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativeRecoveryComplete(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    action: jint,
    token: jlong,
    allowed: jboolean,
) -> jboolean {
    let Some(mut state) = recovery(env, owner) else {
        return 0;
    };
    let phase = match action {
        0 => Some(RecoveryPhase::Schedule),
        1 => Some(RecoveryPhase::Begin),
        2 => Some(RecoveryPhase::Validate),
        3 => Some(RecoveryPhase::Send),
        _ => None,
    };
    let result = state.complete_phase(phase, token, allowed != 0);
    save(env, owner, &state.encode());
    result as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativeRecoveryFinished(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    token: jlong,
) {
    let Some(mut state) = recovery(env, owner) else {
        return;
    };
    state.finished(token);
    save(env, owner, &state.encode());
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativeRecoveryEvents(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
) -> jlongArray {
    let Some(mut state) = recovery(env, owner) else {
        return null_mut();
    };
    let events: Vec<_> = state.events().map(|event| event as i64 + 1).collect();
    let result = array(env, &events);
    if !result.is_null() {
        state.acknowledge_events();
        save(env, owner, &state.encode());
    }
    result
}

use carplay_core::session::playback::publication::{
    Publication, PublicationPlan, PublicationSnapshot,
};
fn artwork_url(words: &[i64]) -> Option<Option<Vec<u16>>> {
    match words.first() {
        Some(-1) if words.len() == 1 => Some(None),
        Some(&length) if length >= 0 && length as usize == words.len() - 1 => words[1..]
            .iter()
            .map(|&unit| u16::try_from(unit).ok())
            .collect::<Option<Vec<_>>>()
            .map(Some),
        _ => None,
    }
}
impl PlaybackToken for Publication {
    fn decode(words: &[i64]) -> Option<Self> {
        let len = usize::try_from(*words.first()?).ok()?;
        let end = 1usize.checked_add(len)?;
        let metadata = words.get(1..end)?;
        let artwork = artwork_url(words.get(end..)?)?;
        Some(Self::from_snapshot(PublicationSnapshot {
            previous: if len == 0 {
                None
            } else {
                Some(Metadata::decode(metadata)?.snapshot())
            },
            artwork,
        }))
    }
    fn encode(&self) -> Vec<i64> {
        let snapshot = self.snapshot();
        let metadata = snapshot
            .previous
            .map(Metadata::from_snapshot)
            .as_ref()
            .map(Metadata::encode)
            .unwrap_or_default();
        let mut words = vec![metadata.len() as i64];
        words.extend(metadata);
        if let Some(artwork) = snapshot.artwork {
            words.push(artwork.len() as i64);
            words.extend(artwork.into_iter().map(i64::from));
        } else {
            words.push(-1);
        }
        words
    }
}

unsafe fn raw_array(env: *mut JNIEnv, value: jlongArray) -> Option<Vec<i64>> {
    let f = &**env;
    if value.is_null() {
        invalid(env);
        return None;
    }
    let len = (f.GetArrayLength.unwrap())(env, value);
    let mut words = vec![0; len as usize];
    (f.GetLongArrayRegion.unwrap())(env, value, 0, len, words.as_mut_ptr());
    ((f.ExceptionCheck.unwrap())(env) == 0).then_some(words)
}
unsafe fn publication(env: *mut JNIEnv, owner: jobjectArray) -> Option<Publication> {
    let state = Publication::decode(&read(env, owner)?);
    if state.is_none() {
        invalid(env);
    }
    state
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativePublicationCreate(
    env: *mut JNIEnv,
    _: jclass,
) -> jlongArray {
    array(env, &Publication::default().encode())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativePublicationPlan(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    info: jlongArray,
    artwork: jlongArray,
    selected: jboolean,
    ownership: jlongArray,
    presence: jlongArray,
) -> jint {
    let Some(view) = super::ownership::read_view(env, ownership, presence) else {
        return 0;
    };
    let Some(state) = publication(env, owner) else {
        return 0;
    };
    let Some(info) = metadata(env, info) else {
        return 0;
    };
    let Some(artwork) = raw_array(env, artwork) else {
        return 0;
    };
    let Some(artwork) = artwork_url(&artwork) else {
        invalid(env);
        return 0;
    };
    plan_bits(&state.plan(
        &info,
        artwork.as_deref(),
        selected != 0,
        view.publication_hold(),
    ))
}
fn plan_bits(plan: &PublicationPlan) -> i32 {
    plan.acquire as i32 | ((plan.publish as i32) << 1) | ((plan.playing() as i32) << 2)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativePublicationCommit(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    info: jlongArray,
    artwork: jlongArray,
) {
    let Some(mut state) = publication(env, owner) else {
        return;
    };
    let Some(info) = metadata(env, info) else {
        return;
    };
    let Some(artwork) = raw_array(env, artwork) else {
        return;
    };
    let Some(artwork) = artwork_url(&artwork) else {
        invalid(env);
        return;
    };
    state.commit(info, artwork);
    save(env, owner, &state.encode());
}

use carplay_core::session::playback::artwork_queue::{
    content_hash, ArtworkEffect, ArtworkEvent, ArtworkQueue, ArtworkQueueSnapshot, CachedArtwork,
    Completion, ContentHash, DecodeRequest, ReadyArtwork, TransferVersion,
};
fn hash_words(hash: ContentHash) -> [i64; 4] {
    std::array::from_fn(|index| {
        i64::from_be_bytes(hash.bytes()[index * 8..index * 8 + 8].try_into().unwrap())
    })
}
fn hash_value(words: &[i64]) -> Option<ContentHash> {
    let words: &[i64; 4] = words.try_into().ok()?;
    let mut bytes = [0; 32];
    for (chunk, value) in bytes.chunks_exact_mut(8).zip(words) {
        chunk.copy_from_slice(&value.to_be_bytes());
    }
    Some(ContentHash::from_bytes(bytes))
}
impl PlaybackToken for ArtworkQueue {
    fn decode(words: &[i64]) -> Option<Self> {
        struct Reader<'a> {
            words: &'a [i64],
            at: usize,
        }
        impl Reader<'_> {
            fn take(&mut self) -> Option<i64> {
                let value = *self.words.get(self.at)?;
                self.at += 1;
                Some(value)
            }
            fn request(&mut self) -> Option<DecodeRequest> {
                Some(DecodeRequest {
                    session: self.take()?,
                    transfer_id: u8::try_from(self.take()?).ok()?,
                    version: self.take()?,
                    hash: hash_value(&[self.take()?, self.take()?, self.take()?, self.take()?])?,
                })
            }
            fn count(&mut self, max: i64) -> Option<usize> {
                let count = self.take()?;
                (0..=max).contains(&count).then_some(count as usize)
            }
        }
        let mut r = Reader { words, at: 0 };
        let session = r.take()?;
        let active = r.count(1)? != 0;
        let version = r.take()?;
        let mut latest = Vec::with_capacity(256);
        for transfer_id in 0..=255 {
            latest.push(TransferVersion {
                transfer_id,
                version: r.take()?,
            });
        }
        let mut pending = Vec::new();
        for _ in 0..r.count(4)? {
            pending.push(r.request()?);
        }
        let in_flight = if r.count(1)? == 1 {
            Some(r.request()?)
        } else {
            None
        };
        let mut ready = Vec::new();
        for _ in 0..r.count(4)? {
            let session = r.take()?;
            let transfer_id = u8::try_from(r.take()?).ok()?;
            let version = r.take()?;
            let image = r.take()?;
            ready.push(ReadyArtwork {
                session,
                transfer_id,
                version,
                image: (image != -1).then_some(image),
            });
        }
        let mut cached = Vec::new();
        for _ in 0..r.count(4)? {
            cached.push(CachedArtwork {
                hash: hash_value(&[r.take()?, r.take()?, r.take()?, r.take()?])?,
                image: r.take()?,
            });
        }
        if r.at != words.len() {
            return None;
        }
        Some(Self::from_snapshot(ArtworkQueueSnapshot {
            session,
            active,
            version,
            latest,
            pending,
            in_flight,
            ready,
            cached,
        }))
    }
    fn encode(&self) -> Vec<i64> {
        let state = self.state_snapshot();
        let mut words = vec![state.session, state.active as i64, state.version];
        words.extend(state.latest.into_iter().map(|value| value.version));
        words.push(state.pending.len() as i64);
        for request in &state.pending {
            words.extend([
                request.session,
                i64::from(request.transfer_id),
                request.version,
            ]);
            words.extend(hash_words(request.hash));
        }
        words.push(state.in_flight.is_some() as i64);
        if let Some(request) = state.in_flight {
            words.extend([
                request.session,
                i64::from(request.transfer_id),
                request.version,
            ]);
            words.extend(hash_words(request.hash));
        }
        words.push(state.ready.len() as i64);
        for ready in state.ready {
            words.extend([
                ready.session,
                i64::from(ready.transfer_id),
                ready.version,
                ready.image.unwrap_or(-1),
            ]);
        }
        words.push(state.cached.len() as i64);
        for cached in state.cached {
            words.extend(hash_words(cached.hash));
            words.push(cached.image);
        }
        words
    }
}
fn artwork_result(state: &ArtworkQueue, effect: ArtworkEffect) -> Vec<i64> {
    let head = match effect {
        ArtworkEffect::None => [0, 0, 0],
        ArtworkEffect::Activated { session } => [session, 0, 0],
        ArtworkEffect::Queued { version } => [version, 0, 0],
        ArtworkEffect::CacheHit => [-1, 0, 0],
        ArtworkEffect::Decode {
            session,
            transfer_id,
            version,
        } => [version, i64::from(transfer_id), session],
        ArtworkEffect::Completed { disposition, image } => [
            match disposition {
                Completion::Failed => 1,
                Completion::Stored => 2,
                Completion::Reused => 3,
            },
            image.unwrap_or(-1),
            0,
        ],
        ArtworkEffect::Ready {
            transfer_id,
            version,
            image,
        } => [version, i64::from(transfer_id), image.unwrap_or(-1)],
        ArtworkEffect::Current(current) => [current as i64, 0, 0],
    };
    let retained = state.retention();
    let mut words = head.to_vec();
    words.push(retained.pending_versions.len() as i64);
    words.extend(retained.pending_versions);
    words.push(retained.ready.len() as i64);
    for ready in retained.ready {
        words.extend([
            ready.version,
            i64::from(ready.transfer_id),
            ready.image.unwrap_or(-1),
        ]);
    }
    words.push(retained.cached_images.len() as i64);
    words.extend(retained.cached_images);
    words
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativeArtworkCreate(
    env: *mut JNIEnv,
    _: jclass,
) -> jlongArray {
    array(env, &ArtworkQueue::default().encode())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativeArtworkHash(
    env: *mut JNIEnv,
    _: jclass,
    bytes: jbyteArray,
) -> jlongArray {
    let f = &**env;
    if bytes.is_null() {
        invalid(env);
        return null_mut();
    }
    let len = (f.GetArrayLength.unwrap())(env, bytes);
    let mut data = vec![0; len as usize];
    (f.GetByteArrayRegion.unwrap())(env, bytes, 0, len, data.as_mut_ptr() as *mut i8);
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return null_mut();
    }
    array(env, &hash_words(content_hash(&data)))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_media_PlaybackMetadataCore_nativeArtworkEvent(
    env: *mut JNIEnv,
    _: jclass,
    owner: jobjectArray,
    event: jint,
    session: jlong,
    id: jlong,
    version: jlong,
    hash: jlongArray,
) -> jlongArray {
    let Some(words) = read(env, owner) else {
        return null_mut();
    };
    let Some(mut state) = ArtworkQueue::decode(&words) else {
        invalid(env);
        return null_mut();
    };
    let Some(hash) = raw_array(env, hash) else {
        return null_mut();
    };
    let event = match event {
        0 => Some(ArtworkEvent::Activate),
        1 => Some(ArtworkEvent::Deactivate),
        2 => u8::try_from(id)
            .ok()
            .zip(hash_value(&hash))
            .map(|(transfer_id, hash)| ArtworkEvent::Enqueue {
                session,
                transfer_id,
                hash,
            }),
        3 => Some(ArtworkEvent::TakeRequest),
        4 => Some(ArtworkEvent::Complete {
            version,
            decoded: id != 0,
        }),
        5 => Some(ArtworkEvent::TakeReady),
        6 => u8::try_from(id)
            .ok()
            .map(|transfer_id| ArtworkEvent::Current {
                session,
                transfer_id,
                version,
            }),
        _ => None,
    };
    let action = event.map_or(ArtworkEffect::None, |event| state.apply(event));
    let result = array(env, &artwork_result(&state, action));
    if !result.is_null() {
        save(env, owner, &state.encode());
    }
    result
}

#[cfg(test)]
mod encoding_tests {
    use super::*;
    #[test]
    fn metadata_recovery_and_publication_keep_java_tokens_and_utf16_units() {
        let metadata = [
            1,
            i64::MIN,
            1,
            i64::MAX,
            0,
            0,
            1,
            3,
            0xd800,
            0,
            65,
            -1,
            0,
            -1,
        ];
        let info = <Metadata as PlaybackToken>::decode(&metadata).unwrap();
        assert_eq!(PlaybackToken::encode(&info), metadata);
        let mut recovery = vec![i64::MIN, 1, 0, 1, 0, 1, metadata.len() as i64];
        recovery.extend(metadata);
        recovery.extend([1, 2, 3, 4]);
        assert_eq!(
            PlaybackToken::encode(&<Recovery as PlaybackToken>::decode(&recovery).unwrap()),
            recovery
        );
        assert_eq!(PlaybackToken::encode(&Publication::default()), [0, -1]);
        let mut publication = vec![metadata.len() as i64];
        publication.extend(metadata);
        publication.extend([3, 0xd800, 0, 65]);
        assert_eq!(
            PlaybackToken::encode(&<Publication as PlaybackToken>::decode(&publication).unwrap()),
            publication
        );
        assert!(<Publication as PlaybackToken>::decode(&[0, 1, 65536]).is_none());
        use carplay_core::session::playback::publication::PublicationHold::{Hold, Normal};
        let fresh = Publication::default();
        let mut playing = info.snapshot();
        playing.playing = true;
        let playing = Metadata::from_snapshot(playing);
        assert_eq!(plan_bits(&fresh.plan(&playing, None, false, Normal)), 0b111);
        assert_eq!(plan_bits(&fresh.plan(&playing, None, false, Hold)), 0b010);
        assert_eq!(plan_bits(&fresh.plan(&playing, None, true, Hold)), 0b011);
        assert!(<Recovery as PlaybackToken>::decode(&[0, 0, 0, 0, 0, 0, 0, 5]).is_none());
    }
    #[test]
    fn queue_tokens_and_retention_results_match_the_existing_jni_layout() {
        let mut state = ArtworkQueue::default();
        let mut empty = vec![0; 263];
        assert_eq!(PlaybackToken::encode(&state), empty);
        let action = state.apply(ArtworkEvent::Activate);
        assert_eq!(artwork_result(&state, action), [1, 0, 0, 0, 0, 0]);
        let hash = content_hash(b"abc");
        assert_eq!(hash_value(&hash_words(hash)), Some(hash));
        let action = state.apply(ArtworkEvent::Enqueue {
            session: 1,
            transfer_id: 7,
            hash,
        });
        assert_eq!(artwork_result(&state, action), [1, 0, 0, 1, 1, 0, 0]);
        let action = state.apply(ArtworkEvent::TakeRequest);
        assert_eq!(artwork_result(&state, action), [1, 7, 1, 0, 0, 0]);
        empty[0] = 1;
        empty[1] = 1;
        empty[2] = 1;
        empty[10] = 1;
        empty.truncate(260);
        empty.extend([1, 1, 7, 1]);
        empty.extend(hash_words(hash));
        empty.extend([0, 0]);
        assert_eq!(PlaybackToken::encode(&state), empty);
        state = <ArtworkQueue as PlaybackToken>::decode(&empty).unwrap();
        let action = state.apply(ArtworkEvent::Complete {
            version: 1,
            decoded: true,
        });
        assert_eq!(
            artwork_result(&state, action),
            [2, 1, 0, 0, 1, 1, 7, 1, 1, 1]
        );
        let encoded = PlaybackToken::encode(&state);
        assert_eq!(
            PlaybackToken::encode(&<ArtworkQueue as PlaybackToken>::decode(&encoded).unwrap()),
            encoded
        );
        let mut invalid = encoded;
        invalid[259] = 5;
        assert!(<ArtworkQueue as PlaybackToken>::decode(&invalid).is_none());
    }
}
