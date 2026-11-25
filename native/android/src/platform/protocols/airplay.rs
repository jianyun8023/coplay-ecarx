//! AirPlay's Java collection/scalar conversions, object identity and JNI entry points.
//! Protocol declarations, command rules and probe state remain in `protocols::airplay`.

use super::bplist::{read_value, replace_map_value, write_value};
use carplay_core::protocols::airplay::{bonjour, control, info, setup, video};
use carplay_core::protocols::bplist::Value;
use jni_sys::{
    jboolean, jbyteArray, jclass, jint, jlong, jlongArray, jobject, jobjectArray, jstring, jvalue,
    JNIEnv,
};
use std::ffi::{CStr, CString};
use std::ptr::null_mut;

type Result<T> = std::result::Result<T, &'static str>;

// Collection layouts belong to the Java DTO adapter, never to the public core contract.
fn dict<const N: usize>(fields: [(&str, Value); N]) -> Value {
    Value::Dict(
        fields
            .into_iter()
            .map(|(key, value)| (key.encode_utf16().collect(), value))
            .collect(),
    )
}
fn argument_list(value: &Value) -> Result<&[Value]> {
    match value {
        Value::Array(values) => Ok(values),
        _ => Err("Invalid AirPlay list fact"),
    }
}
fn argument_string(value: &Value) -> Result<Vec<u16>> {
    match value {
        Value::String(value) => Ok(value.clone()),
        _ => Err("Invalid AirPlay string fact"),
    }
}
fn argument_int(value: &Value) -> Result<i32> {
    match value {
        Value::Int32(value) => Ok(*value),
        _ => Err("Invalid AirPlay integer fact"),
    }
}
fn argument_bool(value: &Value) -> Result<bool> {
    match value {
        Value::Bool(value) => Ok(*value),
        _ => Err("Invalid AirPlay boolean fact"),
    }
}
fn argument_optional<T>(
    value: &Value,
    read: impl FnOnce(&Value) -> Result<T>,
) -> Result<Option<T>> {
    if matches!(value, Value::Null) {
        Ok(None)
    } else {
        read(value).map(Some)
    }
}

fn control_value(operation: i32, args: &Value) -> Result<Value> {
    use control::{Command, IapEnvelope, SiriAction, UiRequest};
    let args = argument_list(args)?;
    let command = match (operation, args) {
        (0, [allowed]) => Command::VideoPlaybackAllowed {
            allowed: argument_bool(allowed)?,
        },
        (1, [uuid]) => Command::StopUi {
            uuid: argument_string(uuid)?,
        },
        (2, [uuid, url]) => Command::ShowUi {
            uuid: argument_string(uuid)?,
            url: argument_string(url)?,
        },
        (3, [uuid]) => Command::ForceKeyFrame {
            uuid: argument_optional(uuid, argument_string)?,
        },
        (4, [zoom_in]) => Command::MapZoom {
            zoom_in: argument_bool(zoom_in)?,
        },
        (5, [action]) => Command::Siri {
            action: argument_int(action)?,
        },
        (6, [claim]) => Command::NavigationExit {
            claim: argument_bool(claim)?,
        },
        (7 | 10, [data]) => {
            let Value::Data(data) = data else {
                return Err("Invalid AirPlay command data");
            };
            Command::IapMessage {
                data: data.clone(),
                envelope: if operation == 7 {
                    IapEnvelope::Command
                } else {
                    IapEnvelope::Remote
                },
            }
        }
        (8, [night]) => Command::NightMode {
            night: argument_bool(night)?,
        },
        (9, [uid, report]) => {
            let uid = argument_int(uid)?;
            let Value::Data(report) = report else {
                return Err("Invalid AirPlay HID report");
            };
            Command::HidReport {
                uid,
                report: report.clone(),
            }
        }
        (11, [timing, event, keep_alive, features]) => Command::PeerReply {
            timing: argument_int(timing)?,
            event: argument_int(event)?,
            keep_alive: argument_optional(keep_alive, argument_int)?,
            features: argument_list(features)?.to_vec(),
        },
        (12, [value]) => return Ok(Value::Bool(control::keep_alive_supported(value))),
        (13, [kind, port]) => Command::StreamReply {
            kind: argument_int(kind)?,
            port: argument_int(port)?,
        },
        (14, [streams]) => Command::StreamsReply {
            streams: argument_list(streams)?.to_vec(),
        },
        (15, [kind, params]) => {
            let result = control::interpret(&argument_string(kind)?, params);
            return Ok(Value::Array(vec![
                Value::Bool(result.noisy),
                result.duck.map(Value::Bool).unwrap_or(Value::Null),
                Value::Int32(match result.ui {
                    UiRequest::None => 0,
                    UiRequest::Main => 1,
                    UiRequest::Video => 2,
                }),
                result
                    .navigation_entity
                    .map(Value::Int32)
                    .unwrap_or(Value::Null),
            ]));
        }
        (16, [uid, name, descriptor, display]) => {
            let Value::Data(descriptor) = descriptor else {
                return Err("Invalid AirPlay HID descriptor");
            };
            Command::HidDevice {
                uid: argument_int(uid)?,
                name: argument_string(name)?,
                descriptor: descriptor.clone(),
                display: argument_string(display)?,
            }
        }
        (17, [sequence, size, stream]) => Command::Header {
            sequence: argument_int(sequence)?,
            size: argument_int(size)?,
            stream: argument_optional(stream, |value| match value {
                Value::Int(n) => Ok(*n as i64),
                _ => Err("Invalid AirPlay stream id"),
            })?,
        },
        (18, []) => {
            return Ok(Value::Array(
                control::siri_sequence()
                    .into_iter()
                    .map(|action| {
                        Value::Int32(match action {
                            SiriAction::Request => 2,
                            SiriAction::Release => 3,
                        })
                    })
                    .collect(),
            ))
        }
        _ => return Err("Invalid AirPlay command operation"),
    };
    Ok(control::command(command))
}

fn argument_number(value: &Value) -> Option<f64> {
    match value {
        Value::Int32(n) => Some(f64::from(*n)),
        Value::Int(n) => Some(*n as i64 as f64),
        Value::Float(n) => Some(f64::from(*n)),
        Value::Double(n) => Some(*n),
        _ => None,
    }
}
fn player_snapshot(value: &Value) -> Result<video::PlayerSnapshot> {
    let [prepared, playing, position, duration, buffered] = argument_list(value)? else {
        return Err("Invalid AirPlay player facts");
    };
    Ok(video::PlayerSnapshot {
        prepared: argument_bool(prepared)?,
        playing: argument_bool(playing)?,
        position: argument_number(position).ok_or("Invalid AirPlay player position")?,
        duration: argument_number(duration).ok_or("Invalid AirPlay player duration")?,
        buffered: argument_number(buffered).ok_or("Invalid AirPlay player buffer")?,
    })
}
unsafe fn video_value(env: *mut JNIEnv, operation: i32, args: &Value) -> Result<Value> {
    Ok(match (operation, argument_list(args)?) {
        (0, [legacy, allowed]) => {
            let Value::Int(legacy) = legacy else {
                return Err("Invalid AirPlay feature bits");
            };
            let features = platform_features(env, *legacy as i64)?;
            video::info(features, argument_bool(allowed)?)
        }
        (1, [message, app_schemes]) => video::play(message, argument_bool(app_schemes)?)
            .map(|play| {
                Value::Array(vec![
                    play.uuid,
                    Value::String(play.url),
                    Value::Int32(play.start_millis),
                ])
            })
            .unwrap_or(Value::Null),
        (2, [message]) => video::seek(message)
            .map(Value::Int32)
            .unwrap_or(Value::Null),
        (3, [id, uuid, state]) => video::playback_info(
            id.clone(),
            uuid.clone(),
            argument_optional(state, player_snapshot)?,
        ),
        (4, [id]) => video::seek_response(id.clone()),
        (5, [id, key, state]) => video::property(
            id.clone(),
            key.clone(),
            argument_optional(state, player_snapshot)?,
        ),
        (6, [uuid, code]) => video::error(uuid.clone(), argument_int(code)?),
        (7, [playing, uuid]) => video::playback_state(argument_bool(playing)?, uuid.clone()),
        (8, [seconds]) => video::cm_time(argument_number(seconds).ok_or("Invalid AirPlay CMTime")?),
        (9, [Value::Int(legacy)]) => platform_features(env, *legacy as i64)?,
        (9, [_]) => return Err("Invalid AirPlay feature bits"),
        (10, [url, app_schemes]) => Value::Bool(video::playable_url(
            &argument_string(url)?,
            argument_bool(app_schemes)?,
        )),
        _ => return Err("Invalid AirPlay video operation"),
    })
}

fn config_field<'a>(value: &'a Value, name: &str) -> Result<&'a Value> {
    let Value::Dict(fields) = value else {
        return Err("Invalid AirPlay protocol facts");
    };
    fields
        .iter()
        .find(|(key, _)| key.iter().copied().eq(name.encode_utf16()))
        .map(|(_, value)| value)
        .ok_or("Invalid AirPlay protocol facts")
}
fn config_insets(value: &Value) -> Result<info::Insets> {
    let values = argument_list(value)?;
    let [top, bottom, left, right] = values else {
        return Err("Invalid AirPlay insets");
    };
    Ok(info::Insets {
        top: argument_int(top)?,
        bottom: argument_int(bottom)?,
        left: argument_int(left)?,
        right: argument_int(right)?,
    })
}

fn config_area(value: &Value) -> Result<info::Area> {
    let [width, height, x, y, dock] = argument_list(value)? else {
        return Err("Invalid AirPlay view area");
    };
    Ok(info::Area {
        width: argument_int(width)?,
        height: argument_int(height)?,
        x: argument_int(x)?,
        y: argument_int(y)?,
        dock: argument_optional(dock, argument_int)?,
    })
}

fn config_display(value: &Value) -> Result<info::Display> {
    Ok(info::Display {
        width: argument_int(config_field(value, "widthPixels")?)?,
        height: argument_int(config_field(value, "heightPixels")?)?,
        width_mm: argument_optional(config_field(value, "widthPhysicalMm")?, argument_int)?,
        height_mm: argument_optional(config_field(value, "heightPhysicalMm")?, argument_int)?,
        fps: argument_int(config_field(value, "fps")?)?,
        input: argument_int(config_field(value, "primaryInputDevice")?)?,
        view: argument_optional(config_field(value, "viewArea")?, config_insets)?,
        safe: argument_optional(config_field(value, "safeArea")?, config_insets)?,
        draw_outside: argument_optional(
            config_field(value, "safeAreaDrawOutside")?,
            argument_bool,
        )?,
        url: argument_optional(config_field(value, "initialUrl")?, argument_string)?,
        features: argument_optional(config_field(value, "features")?, argument_int)?,
        areas: argument_optional(config_field(value, "viewAreas")?, |v| {
            argument_list(v)?.iter().map(config_area).collect()
        })?,
        initial: argument_int(config_field(value, "initialViewArea")?)?,
        corner_masks: argument_optional(
            config_field(value, "mainDisplayCornerMasks")?,
            argument_bool,
        )?,
        disable_safe: argument_bool(config_field(value, "mainDisplayDisableSafeArea")?)?,
    })
}

fn info_configuration(config: &Value) -> Result<info::Configuration> {
    let main = config_display(config_field(config, "main")?)?;
    let cluster = argument_optional(config_field(config, "cluster")?, config_display)?;
    let disable_audio = argument_bool(config_field(config, "disableAudioOutput")?)?;
    let rate = argument_int(config_field(config, "entertainmentSampleRate")?)?;
    let microphone = argument_bool(config_field(config, "microphone")?)?;
    let buffered = argument_bool(config_field(config, "mainBufferedAudio")?)?;
    let opus_input = argument_bool(config_field(config, "microphoneOpus")?)?;
    let speech_restricted = argument_bool(config_field(config, "speechWithout8And16Khz")?)?;
    let call_rate = argument_bool(config_field(config, "callAtCallRate")?)?;
    let hevc = argument_bool(config_field(config, "hevc")?)?;
    let video = argument_bool(config_field(config, "videoInCar")?)?;
    let allowed = argument_bool(config_field(config, "videoAllowed")?)?;
    let icons = argument_list(config_field(config, "icons")?)?;
    let hid = argument_list(config_field(config, "hidDevices")?)?.to_vec();
    let source_version = argument_string(config_field(config, "sourceVersion")?)?;
    let model = argument_string(config_field(config, "model")?)?;
    let manufacturer = argument_string(config_field(config, "manufacturer")?)?;
    let device_id = argument_string(config_field(config, "deviceId")?)?;
    let bt_mac = argument_string(config_field(config, "btMac")?)?;
    let device_name = argument_string(config_field(config, "deviceName")?)?;
    let right_hand_drive = argument_bool(config_field(config, "rightHandDrive")?)?;
    let oem_label = if icons.is_empty() {
        Vec::new()
    } else {
        argument_string(config_field(config, "oemLabel")?)?
    };
    let icons = icons
        .iter()
        .map(|icon| {
            let Value::Data(data) = config_field(icon, "data")? else {
                return Err("Invalid AirPlay icon data");
            };
            Ok(info::Icon {
                data: data.clone(),
                width: argument_int(config_field(icon, "widthPixels")?)?,
                height: argument_int(config_field(icon, "heightPixels")?)?,
            })
        })
        .collect::<Result<Vec<_>>>()?;
    Ok(info::Configuration {
        main,
        cluster,
        disable_audio,
        rate,
        microphone,
        buffered,
        opus_input,
        speech_restricted,
        call_rate,
        hevc,
        video,
        allowed,
        icons,
        hid,
        source_version,
        model,
        manufacturer,
        device_id,
        bt_mac,
        device_name,
        right_hand_drive,
        oem_label,
    })
}

// The existing NativeAirPlayProtocol SETUP reply operation codes.
const REPLY_AUDIO: jint = 0;
const REPLY_REMOTE_CONTROL: jint = 1;
const REPLY_DATA: jint = 2;
const REPLY_BUFFERED: jint = 3;

// Search Java collections lazily so unknown leaves and unvisited subtrees stay opaque.
unsafe fn corner_mask(env: *mut JNIEnv, value: jobject, depth: i32) -> jobject {
    if value.is_null() || depth > 6 {
        return null_mut();
    }
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 16) < 0 {
        return null_mut();
    }
    let result = (|| -> Option<jobject> {
        let class = |name: &std::ffi::CStr| {
            let class = (f.FindClass.unwrap())(env, name.as_ptr());
            (!class.is_null()).then_some(class)
        };
        let method = |class, name: &std::ffi::CStr, signature: &std::ffi::CStr| {
            let method = (f.GetMethodID.unwrap())(env, class, name.as_ptr(), signature.as_ptr());
            (!method.is_null()).then_some(method)
        };
        let map = class(c"java/util/Map")?;
        let list = class(c"java/util/List")?;
        let iterator = if (f.IsInstanceOf.unwrap())(env, value, map) != 0 {
            let get = method(map, c"get", c"(Ljava/lang/Object;)Ljava/lang/Object;")?;
            let key = (f.NewStringUTF.unwrap())(env, c"topLeftCornerMask".as_ptr());
            if key.is_null() {
                return None;
            }
            let candidate =
                (f.CallObjectMethodA.unwrap())(env, value, get, [jvalue { l: key }].as_ptr());
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return None;
            }
            let bytes = class(c"[B")?;
            if !candidate.is_null() && (f.IsInstanceOf.unwrap())(env, candidate, bytes) != 0 {
                return Some(candidate);
            }
            (f.DeleteLocalRef.unwrap())(env, candidate);
            let values = method(map, c"values", c"()Ljava/util/Collection;")?;
            let values = (f.CallObjectMethodA.unwrap())(env, value, values, std::ptr::null());
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return None;
            }
            let collection = class(c"java/util/Collection")?;
            let iterator = method(collection, c"iterator", c"()Ljava/util/Iterator;")?;
            (f.CallObjectMethodA.unwrap())(env, values, iterator, std::ptr::null())
        } else if (f.IsInstanceOf.unwrap())(env, value, list) != 0 {
            let iterator = method(list, c"iterator", c"()Ljava/util/Iterator;")?;
            (f.CallObjectMethodA.unwrap())(env, value, iterator, std::ptr::null())
        } else {
            return Some(null_mut());
        };
        if (f.ExceptionCheck.unwrap())(env) != 0 || iterator.is_null() {
            return None;
        }
        let iterator_class = class(c"java/util/Iterator")?;
        let has_next = method(iterator_class, c"hasNext", c"()Z")?;
        let next = method(iterator_class, c"next", c"()Ljava/lang/Object;")?;
        loop {
            let more = (f.CallBooleanMethodA.unwrap())(env, iterator, has_next, std::ptr::null());
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return None;
            }
            if more == 0 {
                return Some(null_mut());
            }
            let child = (f.CallObjectMethodA.unwrap())(env, iterator, next, std::ptr::null());
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return None;
            }
            let found = corner_mask(env, child, depth.wrapping_add(1));
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return None;
            }
            (f.DeleteLocalRef.unwrap())(env, child);
            if !found.is_null() {
                return Some(found);
            }
        }
    })();
    (f.PopLocalFrame.unwrap())(env, result.unwrap_or(null_mut()))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_cornerMask(
    env: *mut JNIEnv,
    _class: jclass,
    value: jobject,
    depth: jint,
) -> jobject {
    corner_mask(env, value, depth)
}

unsafe fn invalid(env: *mut JNIEnv, message: &str) {
    let f = &**env;
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return;
    }
    let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
    if !class.is_null() {
        let message = std::ffi::CString::new(message).unwrap();
        (f.ThrowNew.unwrap())(env, class, message.as_ptr());
    }
}

// Android 9 BigInteger negative-bit behavior differs from desktop JDKs.
unsafe fn platform_features(env: *mut JNIEnv, legacy: i64) -> Result<Value> {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 16) < 0 {
        return Err("AirPlay platform integer conversion failed");
    }
    let result = (|| -> Option<Value> {
        let class = (f.FindClass.unwrap())(env, c"java/math/BigInteger".as_ptr());
        if class.is_null() {
            return None;
        }
        let value_of = (f.GetStaticMethodID.unwrap())(
            env,
            class,
            c"valueOf".as_ptr(),
            c"(J)Ljava/math/BigInteger;".as_ptr(),
        );
        if value_of.is_null() {
            return None;
        }
        let set_bit = (f.GetMethodID.unwrap())(
            env,
            class,
            c"setBit".as_ptr(),
            c"(I)Ljava/math/BigInteger;".as_ptr(),
        );
        if set_bit.is_null() {
            return None;
        }
        let to_bytes =
            (f.GetMethodID.unwrap())(env, class, c"toByteArray".as_ptr(), c"()[B".as_ptr());
        if to_bytes.is_null() {
            return None;
        }
        let mut bits = (f.CallStaticObjectMethodA.unwrap())(
            env,
            class,
            value_of,
            [jvalue { j: legacy }].as_ptr(),
        );
        if (f.ExceptionCheck.unwrap())(env) != 0 || bits.is_null() {
            return None;
        }
        for bit in video::FEATURE_BITS {
            let next =
                (f.CallObjectMethodA.unwrap())(env, bits, set_bit, [jvalue { i: bit }].as_ptr());
            if (f.ExceptionCheck.unwrap())(env) != 0 || next.is_null() {
                return None;
            }
            (f.DeleteLocalRef.unwrap())(env, bits);
            bits = next;
        }
        let encoded = (f.CallObjectMethodA.unwrap())(env, bits, to_bytes, std::ptr::null());
        if (f.ExceptionCheck.unwrap())(env) != 0 || encoded.is_null() {
            return None;
        }
        let length = (f.GetArrayLength.unwrap())(env, encoded);
        let mut bytes = vec![0u8; length as usize];
        (f.GetByteArrayRegion.unwrap())(env, encoded, 0, length, bytes.as_mut_ptr() as *mut i8);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        Some(video::features_ex(&bytes))
    })();
    (f.PopLocalFrame.unwrap())(env, null_mut());
    result.ok_or("AirPlay platform integer conversion failed")
}

// Android's ICU regex classes and desktop Pattern classes intentionally differ.
unsafe fn platform_status(env: *mut JNIEnv, line: &[u16]) -> Result<Value> {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 16) < 0 {
        return Err("AirPlay platform status matching failed");
    }
    let result = (|| -> Option<Value> {
        let pattern = (f.FindClass.unwrap())(env, c"java/util/regex/Pattern".as_ptr());
        if pattern.is_null() {
            return None;
        }
        let compile = (f.GetStaticMethodID.unwrap())(
            env,
            pattern,
            c"compile".as_ptr(),
            c"(Ljava/lang/String;)Ljava/util/regex/Pattern;".as_ptr(),
        );
        if compile.is_null() {
            return None;
        }
        let matcher = (f.GetMethodID.unwrap())(
            env,
            pattern,
            c"matcher".as_ptr(),
            c"(Ljava/lang/CharSequence;)Ljava/util/regex/Matcher;".as_ptr(),
        );
        if matcher.is_null() {
            return None;
        }
        let expression = (f.NewStringUTF.unwrap())(env, bonjour::STATUS_PATTERN.as_ptr());
        if expression.is_null() {
            return None;
        }
        let compiled = (f.CallStaticObjectMethodA.unwrap())(
            env,
            pattern,
            compile,
            [jvalue { l: expression }].as_ptr(),
        );
        if (f.ExceptionCheck.unwrap())(env) != 0 || compiled.is_null() {
            return None;
        }
        let text = (f.NewString.unwrap())(env, line.as_ptr(), line.len() as jint);
        if text.is_null() {
            return None;
        }
        let matcher =
            (f.CallObjectMethodA.unwrap())(env, compiled, matcher, [jvalue { l: text }].as_ptr());
        if (f.ExceptionCheck.unwrap())(env) != 0 || matcher.is_null() {
            return None;
        }
        let class = (f.FindClass.unwrap())(env, c"java/util/regex/Matcher".as_ptr());
        if class.is_null() {
            return None;
        }
        let find = (f.GetMethodID.unwrap())(env, class, c"find".as_ptr(), c"()Z".as_ptr());
        if find.is_null() {
            return None;
        }
        let group = (f.GetMethodID.unwrap())(
            env,
            class,
            c"group".as_ptr(),
            c"(I)Ljava/lang/String;".as_ptr(),
        );
        if group.is_null() {
            return None;
        }
        let found = (f.CallBooleanMethodA.unwrap())(env, matcher, find, std::ptr::null());
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        if found == 0 {
            return Some(Value::Null);
        }
        let matched =
            (f.CallObjectMethodA.unwrap())(env, matcher, group, [jvalue { i: 1 }].as_ptr());
        if (f.ExceptionCheck.unwrap())(env) != 0 || matched.is_null() {
            return None;
        }
        let length = (f.GetStringLength.unwrap())(env, matched);
        let mut units = vec![0u16; length as usize];
        (f.GetStringRegion.unwrap())(env, matched, 0, length, units.as_mut_ptr());
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        Some(Value::String(units))
    })();
    (f.PopLocalFrame.unwrap())(env, null_mut());
    result.ok_or("AirPlay platform status matching failed")
}
unsafe fn object(
    env: *mut JNIEnv,
    input: jobject,
    operation: impl FnOnce(Value) -> Result<Value>,
) -> jobject {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 64) < 0 {
        return null_mut();
    }
    let result = (|| {
        let value = read_value(env, input)?;
        match operation(value) {
            Ok(value) => write_value(env, &value),
            Err(message) => {
                invalid(env, message);
                None
            }
        }
    })();
    (f.PopLocalFrame.unwrap())(env, result.unwrap_or(null_mut()))
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_info(
    env: *mut JNIEnv,
    _class: jclass,
    facts: jobject,
) -> jobject {
    object(env, facts, |facts| {
        info::build(&info_configuration(&facts)?, |legacy| {
            platform_features(env, legacy)
        })
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_features(
    _env: *mut JNIEnv,
    _class: jclass,
    disable_audio: jboolean,
) -> jlong {
    info::features(disable_audio != 0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_bufferedEnabled(
    _env: *mut JNIEnv,
    _class: jclass,
    buffered: jboolean,
    disable_audio: jboolean,
) -> jboolean {
    info::buffered_enabled(buffered != 0, disable_audio != 0) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_viewArea(
    env: *mut JNIEnv,
    _class: jclass,
    index: jint,
    count: jint,
) -> jobject {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 32) < 0 {
        return null_mut();
    }
    let result = write_value(env, &info::view_area(index, count)).unwrap_or(null_mut());
    (f.PopLocalFrame.unwrap())(env, result)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_video(
    env: *mut JNIEnv,
    _class: jclass,
    operation: jint,
    arguments: jobject,
) -> jobject {
    object(env, arguments, |args| video_value(env, operation, &args))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_control(
    env: *mut JNIEnv,
    _class: jclass,
    operation: jint,
    arguments: jobject,
) -> jobject {
    object(env, arguments, |args| control_value(operation, &args))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_bonjour(
    env: *mut JNIEnv,
    _class: jclass,
    operation: jint,
    arguments: jobject,
) -> jobject {
    object(env, arguments, |args| {
        match (operation, argument_list(&args)?) {
            (0, [Value::Int(features)]) => Ok(bonjour::features_txt(*features as i64)),
            (1, [device, disable_audio, model, version, pairing, key]) => {
                Ok(bonjour::txt(bonjour::TxtRecord {
                    device: argument_string(device)?,
                    disable_audio: argument_bool(disable_audio)?,
                    model: argument_string(model)?,
                    version: argument_string(version)?,
                    pairing: argument_string(pairing)?,
                    key: argument_string(key)?,
                }))
            }
            (2, [host, port, version, device]) => bonjour::connect_probe(bonjour::ConnectProbe {
                host: argument_string(host)?,
                port: argument_int(port)?,
                version: argument_string(version)?,
                device: argument_string(device)?,
            })
            .map(Value::String),
            (3, [Value::String(line)]) => platform_status(env, line),
            (3, [_]) => Ok(Value::Null),
            _ => Err("Invalid AirPlay Bonjour operation"),
        }
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_probeCreate(
    _env: *mut JNIEnv,
    _class: jclass,
) -> jlong {
    Box::into_raw(Box::new(bonjour::ProbeLine::new())) as jlong
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_probeRetryCreate(
    env: *mut JNIEnv,
    _class: jclass,
) -> jlongArray {
    let f = &**env;
    let token = (f.NewLongArray.unwrap())(env, 1);
    if !token.is_null() {
        (f.SetLongArrayRegion.unwrap())(env, token, 0, 1, [0].as_ptr());
    }
    token
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_probeRetry(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    event: jint,
    closed: jboolean,
) -> jlong {
    let f = &**env;
    if token.is_null() || (f.GetArrayLength.unwrap())(env, token) != 1 {
        invalid(env, "Invalid AirPlay probe retry token");
        return 0;
    }
    let mut value = [0];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, 1, value.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return 0;
    }
    let Some(mut retry) =
        bonjour::ProbeRetry::restore(bonjour::ProbeRetrySnapshot { attempts: value[0] })
    else {
        invalid(env, "Invalid AirPlay probe retry token");
        return 0;
    };
    let event = match event {
        0 => bonjour::ProbeEvent::Advance,
        1 => bonjour::ProbeEvent::Failed,
        _ => {
            invalid(env, "Invalid AirPlay probe retry event");
            return 0;
        }
    };
    let action = retry.advance(event, closed != 0);
    value[0] = retry.snapshot().attempts;
    (f.SetLongArrayRegion.unwrap())(env, token, 0, 1, value.as_ptr());
    match action {
        bonjour::ProbeAction::Attempt(number) => number,
        bonjour::ProbeAction::Stop => 0,
        bonjour::ProbeAction::Cancel => -1,
        bonjour::ProbeAction::Wait { millis } => millis,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_probeDestroy(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut bonjour::ProbeLine));
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_probeFeed(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    byte: jint,
) -> jobject {
    if handle == 0 {
        invalid(env, "AirPlay probe is closed");
        return null_mut();
    }
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 32) < 0 {
        return null_mut();
    }
    let input = if byte < 0 {
        bonjour::ProbeInput::EndOfStream
    } else if byte == 10 {
        bonjour::ProbeInput::EndOfLine
    } else {
        bonjour::ProbeInput::Byte(byte as u8)
    };
    let result = match (&mut *(handle as *mut bonjour::ProbeLine)).feed(input) {
        Ok(bonjour::ProbeRead::Complete(line)) => write_value(
            env,
            &Value::Array(vec![line.map(Value::Data).unwrap_or(Value::Null)]),
        )
        .unwrap_or(null_mut()),
        Ok(bonjour::ProbeRead::Pending) => null_mut(),
        Err(message) => {
            let class = (f.FindClass.unwrap())(env, c"java/io/IOException".as_ptr());
            if !class.is_null() {
                (f.ThrowNew.unwrap())(
                    env,
                    class,
                    std::ffi::CString::new(message).unwrap().as_ptr(),
                );
            }
            null_mut()
        }
    };
    (f.PopLocalFrame.unwrap())(env, result)
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_availabilityCreate(
    env: *mut JNIEnv,
    _class: jclass,
) -> jlongArray {
    let f = &**env;
    let token = (f.NewLongArray.unwrap())(env, 4);
    if !token.is_null() {
        (f.SetLongArrayRegion.unwrap())(env, token, 0, 4, [-1, 0, 0, -1].as_ptr());
    }
    token
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_availability(
    env: *mut JNIEnv,
    _class: jclass,
    token: jlongArray,
    event: jint,
    value: jboolean,
) -> jint {
    let f = &**env;
    if token.is_null() || (f.GetArrayLength.unwrap())(env, token) != 4 {
        invalid(env, "Invalid AirPlay availability token");
        return -1;
    }
    let mut values = [0; 4];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, 4, values.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return -1;
    }
    let [desired, enabled, ready, last] = values;
    if !(-1..=1).contains(&desired)
        || !(0..=1).contains(&enabled)
        || !(0..=1).contains(&ready)
        || !(-1..=1).contains(&last)
    {
        invalid(env, "Invalid AirPlay availability token");
        return -1;
    }
    let mut availability = video::Availability::restore(video::AvailabilitySnapshot {
        desired: (desired >= 0).then_some(desired != 0),
        enabled: enabled != 0,
        ready: ready != 0,
        published: (last >= 0).then_some(last != 0),
    });
    let value = value != 0;
    let event = match event {
        0 => video::AvailabilityEvent::Desired(value),
        1 => video::AvailabilityEvent::Enabled(value),
        2 => video::AvailabilityEvent::Ready(value),
        3 => video::AvailabilityEvent::Published(value),
        _ => {
            invalid(env, "Invalid AirPlay availability event");
            return -1;
        }
    };
    let action = availability.apply(event);
    let state = availability.snapshot();
    values = [
        state.desired.map(i64::from).unwrap_or(-1),
        i64::from(state.enabled),
        i64::from(state.ready),
        state.published.map(i64::from).unwrap_or(-1),
    ];
    (f.SetLongArrayRegion.unwrap())(env, token, 0, 4, values.as_ptr());
    match action {
        video::AvailabilityAction::Pending => -1,
        video::AvailabilityAction::Unchanged => -2,
        video::AvailabilityAction::Publish(value) => i32::from(value),
    }
}

// The SETUP boundary reads the platform stream map lazily, so every scalar class keeps the
// unsigned semantics the old Kotlin helpers gave it; the plist bridge is not used here.

unsafe fn string(env: *mut JNIEnv, value: jstring) -> Option<String> {
    if value.is_null() {
        return None;
    }
    let f = &**env;
    let size = (f.GetStringLength.unwrap())(env, value);
    let mut units = vec![0u16; size as usize];
    (f.GetStringRegion.unwrap())(env, value, 0, size, units.as_mut_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    Some(String::from_utf16_lossy(&units))
}

/// One stream field by name; None means the read itself failed, a null object means absent.
unsafe fn map_get(env: *mut JNIEnv, map: jobject, key: &str) -> Option<jobject> {
    let f = &**env;
    let class = (f.GetObjectClass.unwrap())(env, map);
    let get = (f.GetMethodID.unwrap())(
        env,
        class,
        c"get".as_ptr(),
        c"(Ljava/lang/Object;)Ljava/lang/Object;".as_ptr(),
    );
    if get.is_null() {
        return None;
    }
    let name = CString::new(key).ok()?;
    let key = (f.NewStringUTF.unwrap())(env, name.as_ptr());
    if key.is_null() {
        return None;
    }
    let value = (f.CallObjectMethodA.unwrap())(env, map, get, [jvalue { l: key }].as_ptr());
    (f.DeleteLocalRef.unwrap())(env, key);
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    Some(value)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_setupStreams(
    env: *mut JNIEnv,
    _: jclass,
    body: jobject,
) -> jobject {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 16) < 0 {
        return null_mut();
    }
    let result = (|| {
        let streams = map_get(env, body, "streams")?;
        let list = (f.FindClass.unwrap())(env, c"java/util/List".as_ptr());
        if list.is_null() {
            return None;
        }
        let is_list = !streams.is_null() && (f.IsInstanceOf.unwrap())(env, streams, list) != 0;
        match setup::envelope(is_list) {
            setup::Envelope::Streams => Some(streams),
            setup::Envelope::Peer => None,
        }
    })();
    (f.PopLocalFrame.unwrap())(env, result.unwrap_or(null_mut()))
}

// Long.parseLong retains the platform's Unicode digits; only malformed numbers become missing.
unsafe fn stream_header(env: *mut JNIEnv, header: jstring) -> Option<i64> {
    if header.is_null() {
        return None;
    }
    let f = &**env;
    let class = (f.FindClass.unwrap())(env, c"java/lang/Long".as_ptr());
    let malformed = (f.FindClass.unwrap())(env, c"java/lang/NumberFormatException".as_ptr());
    if class.is_null() || malformed.is_null() {
        return None;
    }
    let parse = (f.GetStaticMethodID.unwrap())(
        env,
        class,
        c"parseLong".as_ptr(),
        c"(Ljava/lang/String;)J".as_ptr(),
    );
    if parse.is_null() {
        return None;
    }
    let value =
        (f.CallStaticLongMethodA.unwrap())(env, class, parse, [jvalue { l: header }].as_ptr());
    if (f.ExceptionCheck.unwrap())(env) == 0 {
        return Some(value);
    }
    let error = (f.ExceptionOccurred.unwrap())(env);
    (f.ExceptionClear.unwrap())(env);
    if (f.IsInstanceOf.unwrap())(env, error, malformed) == 0 {
        (f.Throw.unwrap())(env, error);
    }
    None
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_commandEnvelope(
    env: *mut JNIEnv,
    _: jclass,
    header: jstring,
    params: jobject,
) -> jobjectArray {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 16) < 0 {
        return null_mut();
    }
    let result = (|| {
        let stream_id = stream_header(env, header);
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        let data = map_get(env, params, "data")?;
        let bytes = (f.FindClass.unwrap())(env, c"[B".as_ptr());
        if bytes.is_null() {
            return None;
        }
        let is_bytes = !data.is_null() && (f.IsInstanceOf.unwrap())(env, data, bytes) != 0;
        let stream_id = control::remote_stream(stream_id, is_bytes)?;
        let class = (f.FindClass.unwrap())(env, c"java/lang/Object".as_ptr());
        if class.is_null() {
            return None;
        }
        let values = (f.NewObjectArray.unwrap())(env, 2, class, null_mut());
        if values.is_null() {
            return None;
        }
        let id = write_value(env, &Value::Int(stream_id as u64))?;
        (f.SetObjectArrayElement.unwrap())(env, values, 0, id);
        (f.SetObjectArrayElement.unwrap())(env, values, 1, data);
        Some(values)
    })();
    (f.PopLocalFrame.unwrap())(env, result.unwrap_or(null_mut()))
}

/// Kotlin's `(value as? Number)?.toLong()`: absent or non-Number values stay missing.
unsafe fn number_long(env: *mut JNIEnv, value: jobject) -> Option<i64> {
    let f = &**env;
    let number = (f.FindClass.unwrap())(env, c"java/lang/Number".as_ptr());
    if value.is_null() || number.is_null() || (f.IsInstanceOf.unwrap())(env, value, number) == 0 {
        return None;
    }
    let method = (f.GetMethodID.unwrap())(env, number, c"longValue".as_ptr(), c"()J".as_ptr());
    if method.is_null() {
        return None;
    }
    let result = (f.CallLongMethodA.unwrap())(env, value, method, std::ptr::null());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    Some(result)
}

/// Kotlin's `.toInt()` on a Number: Number#intValue (Long truncation, Double saturation).
unsafe fn number_int(env: *mut JNIEnv, value: jobject) -> Option<i32> {
    let f = &**env;
    let number = (f.FindClass.unwrap())(env, c"java/lang/Number".as_ptr());
    if value.is_null() || number.is_null() || (f.IsInstanceOf.unwrap())(env, value, number) == 0 {
        return None;
    }
    let method = (f.GetMethodID.unwrap())(env, number, c"intValue".as_ptr(), c"()I".as_ptr());
    if method.is_null() {
        return None;
    }
    let result = (f.CallIntMethodA.unwrap())(env, value, method, std::ptr::null());
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    Some(result)
}

/// Kotlin's `is Boolean -> input; is Number -> input.toInt() != 0; else -> port fallback`.
unsafe fn input_flag(env: *mut JNIEnv, value: jobject) -> Option<bool> {
    let f = &**env;
    if value.is_null() {
        return None;
    }
    let boolean = (f.FindClass.unwrap())(env, c"java/lang/Boolean".as_ptr());
    if !boolean.is_null() && (f.IsInstanceOf.unwrap())(env, value, boolean) != 0 {
        let method =
            (f.GetMethodID.unwrap())(env, boolean, c"booleanValue".as_ptr(), c"()Z".as_ptr());
        if method.is_null() {
            return None;
        }
        let result = (f.CallBooleanMethodA.unwrap())(env, value, method, std::ptr::null());
        return if (f.ExceptionCheck.unwrap())(env) != 0 {
            None
        } else {
            Some(result != 0)
        };
    }
    number_int(env, value).map(|value| value != 0)
}

/// The old unsignedPlistDecimal semantics: each scalar class keeps its unsigned decimal form,
/// a negative BigInteger and any non-number are missing.
unsafe fn unsigned_decimal(env: *mut JNIEnv, value: jobject) -> Option<String> {
    let f = &**env;
    if value.is_null() {
        return None;
    }
    let class = |name: &CStr| {
        let class = (f.FindClass.unwrap())(env, name.as_ptr());
        (!class.is_null()).then_some(class)
    };
    let is = |value: jobject, class: jclass| (f.IsInstanceOf.unwrap())(env, value, class) != 0;
    if class(c"java/math/BigInteger").is_some_and(|class| is(value, class)) {
        let big = (f.FindClass.unwrap())(env, c"java/math/BigInteger".as_ptr());
        let signum = (f.GetMethodID.unwrap())(env, big, c"signum".as_ptr(), c"()I".as_ptr());
        let to_string = (f.GetMethodID.unwrap())(
            env,
            big,
            c"toString".as_ptr(),
            c"()Ljava/lang/String;".as_ptr(),
        );
        if signum.is_null() || to_string.is_null() {
            return None;
        }
        let sign = (f.CallIntMethodA.unwrap())(env, value, signum, std::ptr::null());
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        if sign < 0 {
            return None;
        }
        let text = (f.CallObjectMethodA.unwrap())(env, value, to_string, std::ptr::null());
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        return string(env, text as jstring);
    }
    if class(c"java/lang/Long").is_some_and(|class| is(value, class)) {
        return number_long(env, value).map(|value| (value as u64).to_string());
    }
    if class(c"java/lang/Integer").is_some_and(|class| is(value, class)) {
        return number_long(env, value).map(|value| (value as i32 as u32).to_string());
    }
    if class(c"java/lang/Short").is_some_and(|class| is(value, class)) {
        return number_int(env, value).map(|value| (value as u16).to_string());
    }
    if class(c"java/lang/Byte").is_some_and(|class| is(value, class)) {
        return number_int(env, value).map(|value| (value as u8).to_string());
    }
    // Any other Number falls through to its long value, like the old helper's else branch.
    number_long(env, value).map(|value| (value as u64).to_string())
}

/// The reply slot for one connection scalar under the old unsignedPlistInteger semantics.
unsafe fn connection_slot(env: *mut JNIEnv, value: jobject) -> Option<setup::ConnectionSlot> {
    let f = &**env;
    let long = (f.FindClass.unwrap())(env, c"java/lang/Long".as_ptr());
    if !long.is_null() && (f.IsInstanceOf.unwrap())(env, value, long) != 0 {
        return number_long(env, value).map(setup::long_connection);
    }
    let integer = (f.FindClass.unwrap())(env, c"java/lang/Integer".as_ptr());
    if !integer.is_null() && (f.IsInstanceOf.unwrap())(env, value, integer) != 0 {
        return number_long(env, value).map(|value| setup::int_connection(value as i32));
    }
    // A BigInteger or any other object crossed back unchanged.
    Some(setup::ConnectionSlot::Original)
}

enum ExternalConnection {
    /// The unsigned decimal the old platform built as BigInteger(toUnsignedString(value)).
    BigInteger(u64),
    /// The original scalar object crosses back unchanged.
    Object(jobject),
}

/// The connection slot and its external replacement, if the dict needs one.
unsafe fn connection_field(
    env: *mut JNIEnv,
    raw: jobject,
    zero_when_absent: bool,
) -> Option<(Option<Value>, Option<ExternalConnection>)> {
    if raw.is_null() {
        return Some((zero_when_absent.then(|| Value::Int(0)), None));
    }
    Some(match connection_slot(env, raw)? {
        setup::ConnectionSlot::Inline(value) => (Some(value), None),
        setup::ConnectionSlot::UnsignedDecimal(decimal) => (
            Some(Value::Null),
            Some(ExternalConnection::BigInteger(decimal)),
        ),
        setup::ConnectionSlot::Original => {
            (Some(Value::Null), Some(ExternalConnection::Object(raw)))
        }
    })
}

unsafe fn big_integer(env: *mut JNIEnv, decimal: &str) -> Option<jobject> {
    let f = &**env;
    let class = (f.FindClass.unwrap())(env, c"java/math/BigInteger".as_ptr());
    if class.is_null() {
        return None;
    }
    let ctor = (f.GetMethodID.unwrap())(
        env,
        class,
        c"<init>".as_ptr(),
        c"(Ljava/lang/String;)V".as_ptr(),
    );
    if ctor.is_null() {
        return None;
    }
    let text = (f.NewStringUTF.unwrap())(env, CString::new(decimal).ok()?.as_ptr());
    if text.is_null() {
        return None;
    }
    let object = (f.NewObjectA.unwrap())(env, class, ctor, [jvalue { l: text }].as_ptr());
    if (f.ExceptionCheck.unwrap())(env) != 0 || object.is_null() {
        return None;
    }
    Some(object)
}

unsafe fn secret(env: *mut JNIEnv, shared: jbyteArray) -> Option<Vec<u8>> {
    if shared.is_null() {
        return None;
    }
    let f = &**env;
    let size = (f.GetArrayLength.unwrap())(env, shared) as usize;
    let mut bytes = vec![0u8; size];
    if size != 0 {
        (f.GetByteArrayRegion.unwrap())(
            env,
            shared,
            0,
            size as jint,
            bytes.as_mut_ptr() as *mut i8,
        );
    }
    if (f.ExceptionCheck.unwrap())(env) != 0 {
        return None;
    }
    Some(bytes)
}

/// Interprets one audio SETUP request: the DataStream keys, the reply's raw fields and the
/// microphone plan. Null aborts the SETUP before anything else runs.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_audioSetup(
    env: *mut JNIEnv,
    _class: jclass,
    stream_type: jint,
    audio_type: jstring,
    stream: jobject,
    shared_secret: jbyteArray,
    microphone_enabled: jboolean,
) -> jobject {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 64) < 0 {
        return null_mut();
    }
    let result = (|| -> Option<jobject> {
        let audio_type = string(env, audio_type)?;
        let format_bits_value = map_get(env, stream, "audioFormat")
            .and_then(|value| number_long(env, value))
            .unwrap_or(0);
        let data_port = map_get(env, stream, "dataPort").and_then(|value| number_int(env, value));
        let input = map_get(env, stream, "input").and_then(|value| input_flag(env, value));
        let frames_per_packet = map_get(env, stream, "framesPerPacket")
            .and_then(|value| number_int(env, value))
            .unwrap_or(0);
        let latency_ms = map_get(env, stream, "audioLatencyMs")
            .and_then(|value| number_int(env, value))
            .unwrap_or(0);
        let connection_decimal = map_get(env, stream, "streamConnectionID")
            .and_then(|value| unsigned_decimal(env, value));
        let secret = secret(env, shared_secret);

        let derive = |label: &str| {
            secret
                .as_ref()
                .zip(connection_decimal.as_ref())
                .map(|(secret, decimal)| setup::data_stream_key(secret, decimal, label).to_vec())
        };
        let plan = setup::microphone_plan(
            &audio_type,
            stream_type,
            microphone_enabled != 0,
            format_bits_value,
            frames_per_packet,
            data_port,
            input,
        );
        let mic = plan
            .map(|plan| {
                dict([
                    ("port", Value::Int32(plan.port)),
                    ("frameMillis", Value::Int32(plan.frame_millis)),
                    (
                        "bitrate",
                        plan.bitrate.map(Value::Int32).unwrap_or(Value::Null),
                    ),
                    ("opusClockRate", Value::Int32(plan.opus_clock_rate)),
                    ("waitDownlink", Value::Bool(plan.wait_downlink)),
                    (
                        "inputKey",
                        derive(setup::INPUT_KEY_LABEL)
                            .map(Value::Data)
                            .unwrap_or(Value::Null),
                    ),
                ])
            })
            .unwrap_or(Value::Null);
        let plan = dict([
            (
                "outputKey",
                derive(setup::OUTPUT_KEY_LABEL)
                    .map(Value::Data)
                    .unwrap_or(Value::Null),
            ),
            ("formatBits", Value::Int(format_bits_value as u64)),
            ("micPort", Value::Int32(data_port.unwrap_or(0))),
            ("latencyMs", Value::Int32(latency_ms)),
            ("mic", mic),
        ]);
        write_value(env, &plan)
    })();
    (f.PopLocalFrame.unwrap())(env, result.unwrap_or(null_mut()))
}

/// Buffered SETUP reads only the fields reached by the original host validation order.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_bufferedSetup(
    env: *mut JNIEnv,
    _class: jclass,
    stream: jobject,
) -> jobject {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 32) < 0 {
        return null_mut();
    }
    let result = (|| -> Option<jobject> {
        let key = map_get(env, stream, "shk")?;
        let bytes = (f.FindClass.unwrap())(env, c"[B".as_ptr());
        if bytes.is_null() {
            return None;
        }
        let mut reason = 0;
        let mut bits = 0i64;
        if key.is_null()
            || (f.IsInstanceOf.unwrap())(env, key, bytes) == 0
            || (f.GetArrayLength.unwrap())(env, key as jbyteArray) != 32
        {
            reason = 1;
        } else {
            let value = map_get(env, stream, "audioFormat")?;
            bits = number_long(env, value).unwrap_or(0);
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return None;
            }
            if !setup::buffered_format_supported(bits) {
                reason = 2;
            } else {
                for (name, expected) in [("ct", 4), ("spf", 1024)] {
                    let value = map_get(env, stream, name)?;
                    let number = number_int(env, value);
                    if (f.ExceptionCheck.unwrap())(env) != 0 {
                        return None;
                    }
                    if !setup::buffered_optional_int_valid(!value.is_null(), number, expected) {
                        reason = 3;
                        break;
                    }
                }
            }
        }
        let plan = dict([
            ("reason", Value::Int32(reason)),
            ("formatBits", Value::Int(bits as u64)),
            ("key", Value::Null),
        ]);
        let map = write_value(env, &plan)?;
        if reason == 0 {
            replace_map_value(env, map, "key", key);
        }
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        Some(map)
    })();
    (f.PopLocalFrame.unwrap())(env, result.unwrap_or(null_mut()))
}

/// Interprets one data-stream SETUP request: the control type, the seed decimal and the
/// connection decimal the setup log and reply need.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_dataStreamSetup(
    env: *mut JNIEnv,
    _class: jclass,
    stream: jobject,
) -> jobject {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 32) < 0 {
        return null_mut();
    }
    let result = (|| -> Option<jobject> {
        let control_type = map_get(env, stream, "controlType")
            .and_then(|value| number_int(env, value))
            .unwrap_or(0);
        let seed = map_get(env, stream, "seed").and_then(|value| unsigned_decimal(env, value));
        let connection = map_get(env, stream, "streamConnectionID")
            .and_then(|value| unsigned_decimal(env, value));
        let text = |value: Option<String>| {
            value
                .map(|value| Value::String(value.encode_utf16().collect()))
                .unwrap_or(Value::Null)
        };
        let parsed = dict([
            ("controlType", Value::Int32(control_type)),
            ("seed", text(seed)),
            ("connectionIdDecimal", text(connection)),
        ]);
        write_value(env, &parsed)
    })();
    (f.PopLocalFrame.unwrap())(env, result.unwrap_or(null_mut()))
}

/// Derives the 32-byte DataStream key the platform builds its sockets with: the seed decimal
/// and label name cross the boundary, the salt assembly stays with the Rust owner.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_dataStreamKey(
    env: *mut JNIEnv,
    _class: jclass,
    shared_secret: jbyteArray,
    seed: jstring,
    label: jstring,
) -> jbyteArray {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 16) < 0 {
        return null_mut();
    }
    let result = (|| -> Option<jbyteArray> {
        let secret = secret(env, shared_secret)?;
        let seed = string(env, seed)?;
        let label = string(env, label)?;
        let key = setup::data_stream_key(&secret, &seed, &label);
        let array = (f.NewByteArray.unwrap())(env, key.len() as jint);
        if !array.is_null() {
            (f.SetByteArrayRegion.unwrap())(
                env,
                array,
                0,
                key.len() as jint,
                key.as_ptr() as *mut i8,
            );
        }
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        Some(array)
    })();
    (f.PopLocalFrame.unwrap())(env, result.unwrap_or(null_mut()))
}

/// Builds one SETUP reply dict in the protocol's field order. The connection value keeps the
/// old unsigned representation: signed scalars stay Long/Integer, a negative scalar becomes
/// its unsigned decimal BigInteger, and any other object crosses back unchanged.
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeAirPlayProtocol_setupReply(
    env: *mut JNIEnv,
    _class: jclass,
    operation: jint,
    stream_type: jint,
    stream_id: jlong,
    data_port: jint,
    control_port: jint,
    connection: jobject,
) -> jobject {
    let f = &**env;
    if (f.PushLocalFrame.unwrap())(env, 32) < 0 {
        return null_mut();
    }
    let result = (|| -> Option<jobject> {
        if operation == REPLY_BUFFERED {
            return write_value(env, &setup::buffered_reply(data_port));
        }
        let (slot, external) = connection_field(env, connection, operation == REPLY_AUDIO)?;
        let value = match operation {
            REPLY_AUDIO => setup::audio_reply(
                stream_type,
                data_port,
                control_port,
                slot.unwrap_or(Value::Int(0)),
            ),
            REPLY_REMOTE_CONTROL => setup::data_reply(stream_type, stream_id, None, slot),
            REPLY_DATA => setup::data_reply(stream_type, stream_id, Some(data_port), slot),
            _ => return None,
        };
        let map = write_value(env, &value)?;
        match external {
            Some(ExternalConnection::BigInteger(decimal)) => {
                let object = big_integer(env, &setup::unsigned_decimal_string(decimal))?;
                replace_map_value(env, map, "streamConnectionID", object);
            }
            Some(ExternalConnection::Object(object)) => {
                replace_map_value(env, map, "streamConnectionID", object);
            }
            None => {}
        }
        if (f.ExceptionCheck.unwrap())(env) != 0 {
            return None;
        }
        Some(map)
    })();
    (f.PopLocalFrame.unwrap())(env, result.unwrap_or(null_mut()))
}
