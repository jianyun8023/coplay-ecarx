use super::lane_frame;
use carplay_core::vehicle::frame::{Gray, Rgba};
use carplay_core::vehicle::hud::{Guidance, Hud, Lane, LanePlan, MapIntent, Refresh};
use carplay_core::vehicle::lane_vision::{
    Analysis, JunctionCue, LaneAnalyzer, LaneFrame, VisionPhase, VisionReason,
};
use jni_sys::{
    jboolean, jbyteArray, jclass, jint, jintArray, jlong, jlongArray, jobject, jobjectArray,
    jstring, JNIEnv,
};
use std::ptr::null_mut;
use std::sync::OnceLock;
use std::time::Instant;

fn lane_clock_ns() -> i64 {
    static ORIGIN: OnceLock<Instant> = OnceLock::new();
    ORIGIN.get_or_init(Instant::now).elapsed().as_nanos() as i64
}

unsafe fn text(env: *mut JNIEnv, value: jstring) -> Option<Vec<u16>> {
    if value.is_null() {
        return None;
    }
    let f = &**env;
    let p = (f.GetStringChars.unwrap())(env, value, null_mut());
    if p.is_null() {
        return None;
    }
    let out =
        std::slice::from_raw_parts(p, (f.GetStringLength.unwrap())(env, value) as usize).to_vec();
    (f.ReleaseStringChars.unwrap())(env, value, p);
    Some(out)
}
unsafe fn string(env: *mut JNIEnv, value: Option<&[u16]>) -> jstring {
    value
        .map(|v| ((**env).NewString.unwrap())(env, v.as_ptr(), v.len() as i32))
        .unwrap_or(null_mut())
}
unsafe fn lanes(env: *mut JNIEnv, value: jintArray) -> Option<Vec<Lane>> {
    if value.is_null() {
        return None;
    }
    let f = &**env;
    let mut out = vec![0; (f.GetArrayLength.unwrap())(env, value) as usize];
    (f.GetIntArrayRegion.unwrap())(env, value, 0, out.len() as i32, out.as_mut_ptr());
    Some(
        out.chunks_exact(2)
            .map(|pair| Lane {
                number: pair[0],
                icon_id: pair[1],
            })
            .collect(),
    )
}
unsafe fn array(env: *mut JNIEnv, value: Option<&[i32]>) -> jintArray {
    let Some(value) = value else {
        return null_mut();
    };
    let f = &**env;
    let out = (f.NewIntArray.unwrap())(env, value.len() as i32);
    if !out.is_null() {
        (f.SetIntArrayRegion.unwrap())(env, out, 0, value.len() as i32, value.as_ptr());
    }
    out
}
unsafe fn guidance(env: *mut JNIEnv, values: jlongArray, road: jstring) -> Option<Guidance> {
    if values.is_null() {
        return None;
    }
    let mut fields = [0; 8];
    ((**env).GetLongArrayRegion.unwrap())(env, values, 0, 8, fields.as_mut_ptr());
    Some(Guidance {
        turn_id: fields[0] as i32,
        distance_to_next_meters: fields[1],
        distance_to_destination_meters: fields[2],
        eta_remaining_seconds: fields[3] as i32,
        driving_direction: fields[4] as i32,
        status: fields[5] as i32,
        mute_state: fields[6] as i32,
        day_night_mode: fields[7] as i32,
        road: text(env, road)?,
    })
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_create(
    _: *mut JNIEnv,
    _: jclass,
) -> jlong {
    Box::into_raw(Box::new(Hud::default())) as jlong
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_destroy(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(Box::from_raw(handle as *mut Hud));
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_get(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    field: jint,
) -> jlong {
    if handle == 0 {
        return 0;
    }
    let snapshot = (&*(handle as *const Hud)).presentation_snapshot();
    match field {
        0 => snapshot.wanted as i64,
        1 => snapshot.release_stale as i64,
        2 => snapshot.startup_attempts as i64,
        3 => snapshot.startup_countdown as i64,
        4 => snapshot.countdown as i64,
        5 => snapshot.attempts as i64,
        6 => snapshot.ticks_since_refresh as i64,
        7 => snapshot.option as i64,
        8 => snapshot.visible as i64,
        9 => snapshot.auto_show as i64,
        10 => snapshot.guidance_active as i64,
        11 => snapshot.hud_active as i64,
        12 => snapshot.output_touched as i64,
        _ => 0,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_set(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    field: jint,
    value: jlong,
) {
    if handle == 0 {
        return;
    }
    let h = &mut *(handle as *mut Hud);
    let mut snapshot = h.presentation_snapshot();
    match field {
        0 => snapshot.wanted = value != 0,
        1 => snapshot.release_stale = value != 0,
        2 => snapshot.startup_attempts = value as i32,
        3 => snapshot.startup_countdown = value as i32,
        4 => snapshot.countdown = value as i32,
        5 => snapshot.attempts = value as i32,
        6 => snapshot.ticks_since_refresh = value as i32,
        7 => snapshot.option = value as i32,
        8 => snapshot.visible = value != 0,
        9 => snapshot.auto_show = value != 0,
        10 => snapshot.guidance_active = value != 0,
        11 => snapshot.hud_active = value != 0,
        12 => snapshot.output_touched = value != 0,
        _ => return,
    }
    h.restore_presentation(snapshot);
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_step(
    _: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    event: jint,
    a: jlong,
    b: jlong,
    c: jlong,
) -> jlong {
    if handle == 0 {
        return 0;
    }
    let h = &mut *(handle as *mut Hud);
    match event {
        0 => {
            *h = Hud::default();
            0
        }
        1 => match h.intent(a != 0, b != 0) {
            MapIntent::NoRoute => 0,
            MapIntent::Shown => 1,
            MapIntent::Hidden => 2,
        },
        2 => h.cruise(a != 0, b != 0) as i64,
        3 => h.option(a as i32, b != 0).map(i64::from).unwrap_or(-1),
        4 => {
            h.visibility(a != 0);
            0
        }
        5 => {
            h.accept_presentation(a != 0);
            0
        }
        6 => {
            h.start_guidance(a != 0, b != 0);
            0
        }
        7 => {
            h.idle_visibility(a != 0);
            0
        }
        8 => h.due(a != 0, b != 0) as i64,
        9 => h.finished(a != 0, b as i32, c != 0) as i64,
        10 => match h.refresh(a != 0) {
            Refresh::None => 0,
            Refresh::Current => 1,
            Refresh::Forced => 2,
        },
        11 => {
            h.clear_cache(a != 0, b != 0);
            0
        }
        12 => {
            h.discard_lanes_before(a as i32);
            0
        }
        13 => h.clear_lanes(a != 0, b != 0) as i64,
        14 => {
            let plan = h.stop_plan(a != 0, b != 0, c != 0);
            plan.needed as i64
                | (plan.sdk as i64) << 1
                | (plan.card as i64) << 2
                | (plan.arrows as i64) << 3
        }
        15 => {
            h.stopped();
            0
        }
        16 => {
            h.set_lane_vision_enabled(a != 0);
            h.set_lane_vision_capture_active(a != 0);
            0
        }
        17 => {
            h.set_lane_vision_outputs(a != 0, b != 0);
            0
        }
        18 => h.lane_vision_frame_deadline_ns(a),
        19 => {
            let now = lane_clock_ns();
            h.lane_vision_next_deadline_ns(now)
                .map_or(-1, |deadline| deadline.wrapping_sub(now))
        }
        _ => 0,
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_laneImage(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    frame_age_ns: jlong,
    source: jstring,
    width: jint,
    height: jint,
    pixels: jbyteArray,
) {
    let Some(target) = (handle as *mut Hud).as_mut() else {
        return;
    };
    let jvm = crate::platform::jvm::Env(env);
    let image = if !pixels.is_null()
        && width > 0
        && height > 0
        && (width as usize).checked_mul(height as usize) == Some(jvm.array_len(pixels))
    {
        let mut data = vec![0; jvm.array_len(pixels)];
        jvm.read_array(pixels, 0, &mut data).then(|| {
            LaneFrame::from(Gray {
                width: width as usize,
                height: height as usize,
                data,
            })
        })
    } else {
        None
    };
    apply_lane_image(env, target, frame_age_ns, source, image.as_ref());
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_captureLaneFrame(
    env: *mut JNIEnv,
    _: jclass,
    buffer: jobject,
    width: jint,
    height: jint,
    stride: jint,
    collect_materials: jboolean,
) -> jlong {
    let (Ok(width), Ok(height), Ok(stride)) =
        (width.try_into(), height.try_into(), stride.try_into())
    else {
        return 0;
    };
    let Some((address, capacity)) = crate::platform::jvm::Env(env).direct_buffer(buffer) else {
        return 0;
    };
    let rgba = unsafe { std::slice::from_raw_parts(address, capacity) };
    let Some(source) = Rgba::new(rgba, width, height, stride) else {
        return 0;
    };
    lane_frame::from_rgba(rgba, width, height, stride).map_or(0, |image| {
        Box::into_raw(Box::new(LaneFrame::new(
            image,
            &source,
            collect_materials != 0,
        ))) as jlong
    })
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_createLaneAnalyzer(
    _: *mut JNIEnv,
    _: jclass,
) -> jlong {
    Box::into_raw(Box::new(LaneAnalyzer::new())) as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_resetLaneAnalyzer(
    _: *mut JNIEnv,
    _: jclass,
    analyzer: jlong,
) {
    if let Some(analyzer) = unsafe { (analyzer as *mut LaneAnalyzer).as_mut() } {
        analyzer.clear();
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_releaseLaneAnalyzer(
    _: *mut JNIEnv,
    _: jclass,
    analyzer: jlong,
) {
    if analyzer != 0 {
        drop(unsafe { Box::from_raw(analyzer as *mut LaneAnalyzer) });
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_analyzeLaneFrame(
    _: *mut JNIEnv,
    _: jclass,
    analyzer: jlong,
    frame: jlong,
    frame_age_ns: jlong,
) -> jint {
    let Some(frame) = (unsafe { (frame as *mut LaneFrame).as_mut() }) else {
        return 0;
    };
    let analyzer = unsafe { (analyzer as *mut LaneAnalyzer).as_mut() };
    frame
        .analyze(analyzer, lane_clock_ns() - frame_age_ns.max(0))
        .map_or(0, Analysis::code)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_recognizeLaneFrame(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    frame_age_ns: jlong,
    source: jstring,
    frame: jlong,
) {
    let Some(target) = (unsafe { (handle as *mut Hud).as_mut() }) else {
        return;
    };
    let image = unsafe { (frame as *const LaneFrame).as_ref() };
    unsafe { apply_lane_image(env, target, frame_age_ns, source, image) };
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_releaseLaneFrame(
    _: *mut JNIEnv,
    _: jclass,
    frame: jlong,
) {
    if frame != 0 {
        drop(unsafe { Box::from_raw(frame as *mut LaneFrame) });
    }
}

unsafe fn apply_lane_image(
    env: *mut JNIEnv,
    target: &mut Hud,
    frame_age_ns: jlong,
    source: jstring,
    image: Option<&LaneFrame>,
) {
    let source = unsafe { text(env, source) }
        .map(|chars| String::from_utf16_lossy(&chars))
        .unwrap_or_default();
    target.lane_vision_image(lane_clock_ns() - frame_age_ns.max(0), &source, image);
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_cache(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    index: jint,
    lanes: jintArray,
    turn: jint,
    cursor: jint,
) {
    let Some(target) = (handle as *mut Hud).as_mut() else {
        return;
    };
    target.cache(index, self::lanes(env, lanes), turn, cursor);
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_lanePlan(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    force: jboolean,
    cursor: jint,
    showing: jint,
    has_turn: jboolean,
    turn: jint,
    enabled: jint,
) -> jintArray {
    let Some(target) = (handle as *mut Hud).as_mut() else {
        crate::platform::jvm::Env(env).throw_illegal_state("Native handle is closed");
        return std::ptr::null_mut();
    };
    let plan = target.lanes_with_vision(
        lane_clock_ns(),
        force != 0,
        (cursor >= 0).then_some(cursor),
        (showing >= 0).then_some(showing != 0),
        (has_turn != 0).then_some(turn),
        (enabled >= 0).then_some(enabled != 0),
    );
    let values = match plan {
        LanePlan::Unchanged => vec![0],
        LanePlan::Clear => vec![1],
        LanePlan::Publish(lanes) => std::iter::once(2)
            .chain(lanes.iter().flat_map(|lane| [lane.number, lane.icon_id]))
            .collect(),
    };
    array(env, Some(&values))
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_laneSnapshot(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    field: jint,
) -> jintArray {
    let Some(h) = (handle as *const Hud).as_ref() else {
        return std::ptr::null_mut();
    };
    if field == 1 {
        return array(env, Some(&h.cached_lane_indices()));
    }
    if field == 3 {
        let Some(preview) = h.lane_vision_preview(lane_clock_ns()) else {
            return null_mut();
        };
        let mut values = Vec::with_capacity(3 + preview.lanes.len() * 4 + preview.pixels.len());
        values.extend([
            preview.width as i32,
            preview.height as i32,
            preview.lanes.len() as i32,
        ]);
        values.extend(preview.lanes.iter().flat_map(|lane| {
            [
                lane.icon_id,
                lane.directions,
                lane.highlighted,
                i32::from(lane.recommended),
            ]
        }));
        values.extend(
            preview
                .pixels
                .iter()
                .map(|shade| (0xff000000u32 | (u32::from(*shade) * 0x010101)) as i32),
        );
        return array(env, Some(&values));
    }
    if field == 4 {
        let mut values = Vec::new();
        for lane in h.lane_vision_guidance(lane_clock_ns()) {
            values.extend([
                lane.index,
                lane.status,
                lane.highlight.unwrap_or(i32::MIN),
                lane.angles.len() as i32,
            ]);
            values.extend_from_slice(&lane.angles);
        }
        return array(env, Some(&values));
    }
    if field == 5 {
        let status = h.lane_vision_status(lane_clock_ns());
        return array(
            env,
            Some(&[
                match status.phase {
                    VisionPhase::Waiting => 0,
                    VisionPhase::Searching => 1,
                    VisionPhase::Confirming => 2,
                    VisionPhase::Confirmed => 3,
                    VisionPhase::Stalled => 4,
                },
                match status.reason {
                    VisionReason::None => 0,
                    VisionReason::FrameUnavailable => 1,
                    VisionReason::NoStrip => 2,
                    VisionReason::Rejected => 3,
                    VisionReason::UnsupportedLane => 4,
                    VisionReason::CandidateChanged => 5,
                    VisionReason::Occluded => 6,
                },
                status
                    .frame_age_ns
                    .map_or(-1, |age| (age / 1_000_000).min(i32::MAX as i64) as i32),
                status.matching_frames as i32,
                status.required_frames as i32,
                status.candidate_lanes as i32,
                status.confirmed_lanes as i32,
                match status.junction_cue {
                    JunctionCue::None => 0,
                    JunctionCue::Diagram => 1,
                    JunctionCue::StreetPhoto => 2,
                    JunctionCue::Dashboard => 3,
                    JunctionCue::GreenRoute => 4,
                    JunctionCue::BlueRoute => 5,
                    JunctionCue::CompactCard => 6,
                    JunctionCue::ExpandedCard => 7,
                },
            ]),
        );
    }
    let lanes = if field == 0 {
        h.applied_lanes()
    } else {
        h.selected_lanes()
    };
    let values = lanes.map(|lanes| {
        lanes
            .iter()
            .flat_map(|lane| [lane.number, lane.icon_id])
            .collect::<Vec<_>>()
    });
    array(env, values.as_deref())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_laneCommit(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    lanes: jintArray,
) {
    let Some(target) = (handle as *mut Hud).as_mut() else {
        return;
    };
    target.commit_lanes(self::lanes(env, lanes));
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_guidanceChanged(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    fields: jlongArray,
    road: jstring,
    force: jboolean,
) -> jboolean {
    let Some(target) = (handle as *const Hud).as_ref() else {
        return 0;
    };
    (force != 0 || target.applied_guidance() != guidance(env, fields, road).as_ref()) as jboolean
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_guidanceCommit(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    fields: jlongArray,
    road: jstring,
) {
    let Some(target) = (handle as *mut Hud).as_mut() else {
        return;
    };
    target.commit_guidance(guidance(env, fields, road));
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_guidanceSnapshot(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) -> jobjectArray {
    let Some(target) = (handle as *const Hud).as_ref() else {
        return std::ptr::null_mut();
    };
    let Some(guidance) = target.applied_guidance() else {
        return null_mut();
    };
    let f = &**env;
    let class = (f.FindClass.unwrap())(env, c"java/lang/Object".as_ptr());
    if class.is_null() {
        return null_mut();
    }
    let out = (f.NewObjectArray.unwrap())(env, 2, class, null_mut());
    let fields = (f.NewLongArray.unwrap())(env, 8);
    let road = string(env, Some(&guidance.road));
    if out.is_null() || fields.is_null() || road.is_null() {
        return null_mut();
    }
    let values = [
        guidance.turn_id as i64,
        guidance.distance_to_next_meters,
        guidance.distance_to_destination_meters,
        guidance.eta_remaining_seconds as i64,
        guidance.driving_direction as i64,
        guidance.status as i64,
        guidance.mute_state as i64,
        guidance.day_night_mode as i64,
    ];
    (f.SetLongArrayRegion.unwrap())(env, fields, 0, 8, values.as_ptr());
    (f.SetObjectArrayElement.unwrap())(env, out, 0, fields);
    (f.SetObjectArrayElement.unwrap())(env, out, 1, road);
    out
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_destinationSnapshot(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
) -> jstring {
    let Some(target) = (handle as *const Hud).as_ref() else {
        return std::ptr::null_mut();
    };
    string(env, target.destination())
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_destinationCommit(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    value: jstring,
) {
    let Some(target) = (handle as *mut Hud).as_mut() else {
        return;
    };
    target.commit_destination(text(env, value));
}
#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_hud_NativeHudPublication_destinationChanged(
    env: *mut JNIEnv,
    _: jclass,
    handle: jlong,
    value: jstring,
) -> jboolean {
    let Some(target) = (handle as *const Hud).as_ref() else {
        return 0;
    };
    (target.destination() != text(env, value).as_deref()) as jboolean
}
