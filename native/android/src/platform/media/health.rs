use carplay_core::media::health::{
    self, AudioPrevious, AudioSample, HealthEvent, HealthSnapshot, Phase, VideoSample,
};
const SIZE: usize = 24;
#[cfg(test)]
const ACTIVE: usize = 19;

fn step(
    token: &mut [i64; SIZE],
    previous: &mut [i64; 3],
    event: i32,
    now: i64,
    values: &[i64],
) -> Option<String> {
    let mut state = HealthSnapshot {
        audio_rx: token[0],
        audio_queue_drops: token[1],
        underruns: token[2],
        write_errors: token[3],
        zero_writes: token[4],
        partial_writes: token[5],
        decoder_drops: token[6],
        rebuffers: token[7],
        video_rx: token[8],
        video_rendered: token[9],
        video_recoveries: token[10],
        video_codec_errors: token[11],
        video_queue_drops: token[12],
        audio_ended: token[13],
        video_ended: token[14],
        written_frames: token[15],
        last_report: token[16],
        last_anomaly: token[17],
        phase: match token[18] {
            0 => Phase::Running,
            2 => Phase::Final,
            _ => Phase::Closing,
        },
        active: token[19],
        dirty: token[20] != 0,
        anomaly_seen: token[21] != 0,
        initialized: token[22] != 0,
    };
    let mut before = AudioPrevious {
        underruns: previous[0],
        decoder_drops: previous[1],
        rebuffers: previous[2],
    };
    let event = match event {
        0 => HealthEvent::WorkerStarted,
        1 => HealthEvent::Audio(AudioSample {
            audio_rx: values[0],
            audio_queue_drops: values[1],
            underruns: values[2],
            write_errors: values[3],
            zero_writes: values[4],
            partial_writes: values[5],
            decoder_drops: values[6],
            rebuffers: values[7],
            written_frames: values[8],
            ended: values[9] != 0,
        }),
        2 => HealthEvent::Video(VideoSample {
            rx: values[0],
            rendered: values[1],
            recoveries: values[2],
            codec_errors: values[3],
            queue_drops: values[4],
            ended: values[5] != 0,
        }),
        3 => HealthEvent::Close,
        4 => HealthEvent::Summary,
        5 => HealthEvent::TrackChanged,
        _ => return None,
    };
    let line = health::step(&mut state, &mut before, event, now);
    token[0] = state.audio_rx;
    token[1] = state.audio_queue_drops;
    token[2] = state.underruns;
    token[3] = state.write_errors;
    token[4] = state.zero_writes;
    token[5] = state.partial_writes;
    token[6] = state.decoder_drops;
    token[7] = state.rebuffers;
    token[8] = state.video_rx;
    token[9] = state.video_rendered;
    token[10] = state.video_recoveries;
    token[11] = state.video_codec_errors;
    token[12] = state.video_queue_drops;
    token[13] = state.audio_ended;
    token[14] = state.video_ended;
    token[15] = state.written_frames;
    token[16] = state.last_report;
    token[17] = state.last_anomaly;
    token[18] = match state.phase {
        Phase::Running => 0,
        Phase::Closing => 1,
        Phase::Final => 2,
    };
    token[19] = state.active;
    token[20] = state.dirty as i64;
    token[21] = state.anomaly_seen as i64;
    token[22] = state.initialized as i64;
    *previous = [before.underruns, before.decoder_drops, before.rebuffers];
    line
}

use crate::platform::jvm::Env;
use jni_sys::{jclass, jint, jlong, jlongArray, jstring, JNIEnv};

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_healthCreate(
    env: *mut JNIEnv,
    _: jclass,
) -> jlongArray {
    ((**env).NewLongArray.unwrap())(env, SIZE as i32)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_airplay_NativeMedia_healthStep(
    env: *mut JNIEnv,
    _: jclass,
    token: jlongArray,
    previous: jlongArray,
    event: jint,
    now: jlong,
    values: jlongArray,
) -> jstring {
    let f = &**env;
    let count = match event {
        1 => 10,
        2 => 6,
        0 | 3 | 4 | 5 => 0,
        _ => -1,
    };
    let has_previous = event == 1 || event == 5;
    if token.is_null()
        || (f.GetArrayLength.unwrap())(env, token) != SIZE as i32
        || count < 0
        || (count > 0 && (values.is_null() || (f.GetArrayLength.unwrap())(env, values) != count))
        || (has_previous && (previous.is_null() || (f.GetArrayLength.unwrap())(env, previous) != 3))
    {
        let class = (f.FindClass.unwrap())(env, c"java/lang/IllegalArgumentException".as_ptr());
        (f.ThrowNew.unwrap())(env, class, c"Invalid media health sample".as_ptr());
        (f.DeleteLocalRef.unwrap())(env, class);
        return std::ptr::null_mut();
    }
    let mut state = [0i64; SIZE];
    let mut before = [0i64; 3];
    let mut sample = vec![0i64; count as usize];
    (f.GetLongArrayRegion.unwrap())(env, token, 0, SIZE as i32, state.as_mut_ptr());
    if has_previous {
        (f.GetLongArrayRegion.unwrap())(env, previous, 0, 3, before.as_mut_ptr());
    }
    if count > 0 {
        (f.GetLongArrayRegion.unwrap())(env, values, 0, count, sample.as_mut_ptr());
    }
    let line = step(&mut state, &mut before, event, now, &sample);
    (f.SetLongArrayRegion.unwrap())(env, token, 0, SIZE as i32, state.as_ptr());
    if has_previous {
        (f.SetLongArrayRegion.unwrap())(env, previous, 0, 3, before.as_ptr());
    }
    line.map_or(std::ptr::null_mut(), |line| Env(env).string(&line))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn track_change_only_resets_underruns_without_ending_or_extra_reports() {
        let mut s = [0; SIZE];
        let mut previous = [0; 3];
        step(&mut s, &mut previous, 0, 100, &[]);
        assert!(step(
            &mut s,
            &mut previous,
            1,
            200,
            &[10, 0, 2, 0, 0, 0, 4, 1, 100, 0]
        )
        .is_some());
        // Flush the old track's last three underruns before its replacement.
        assert!(step(
            &mut s,
            &mut previous,
            1,
            300,
            &[2, 0, 5, 0, 0, 0, 4, 1, 20, 0]
        )
        .is_none());
        assert!(step(&mut s, &mut previous, 5, 0, &[]).is_none());
        assert_eq!(previous, [0, 4, 1]);
        // The new count already exceeds the old count, so a decrease cannot detect this reset.
        assert!(step(
            &mut s,
            &mut previous,
            1,
            400,
            &[1, 0, 8, 0, 0, 0, 4, 1, 10, 0]
        )
        .is_none());
        assert_eq!(s[2], 13);
        assert_eq!(s[6], 4);
        assert_eq!(s[7], 1);
        assert_eq!(s[13], 0);
        assert_eq!(s[ACTIVE], 1);
    }
    #[test]
    fn one_hour_of_short_prompts_is_at_most_one_normal_line_per_minute() {
        let mut s = [0; SIZE];
        let mut lines = 0;
        for second in 0..3600 {
            let mut previous = [0; 3];
            step(&mut s, &mut previous, 0, second * 1000, &[]);
            if step(
                &mut s,
                &mut previous,
                1,
                second * 1000,
                &[100, 0, 0, 0, 0, 0, 0, 0, 4800, 1],
            )
            .is_some()
            {
                lines += 1;
            }
        }
        assert_eq!(lines, 59);
        let end = step(&mut s, &mut [0; 3], 3, 3_600_000, &[]).unwrap();
        assert!(end.contains("audioEnded=3600"));
        assert!(end.contains("final=true"));
    }

    #[test]
    fn repeated_errors_and_late_worker_exit_are_counted_without_flooding() {
        let mut s = [0; SIZE];
        let mut previous = [0; 3];
        step(&mut s, &mut previous, 0, 0, &[]);
        let mut lines = 0;
        for i in 0..600 {
            if step(
                &mut s,
                &mut previous,
                1,
                i * 100,
                &[1, 1, i + 1, 1, 0, 0, i + 1, 0, 1, 0],
            )
            .is_some()
            {
                lines += 1;
            }
        }
        assert_eq!(lines, 1);
        assert_eq!(s[1], 600);
        assert_eq!(s[2], 600);
        assert_eq!(s[6], 600);
        assert!(step(&mut s, &mut previous, 3, 60_000, &[])
            .unwrap()
            .contains("final=false"));
        assert!(step(
            &mut s,
            &mut previous,
            1,
            60_001,
            &[0, 0, 600, 0, 0, 0, 600, 0, 0, 1]
        )
        .unwrap()
        .contains("final=true"));
        assert!(step(&mut s, &mut previous, 3, 60_002, &[]).is_none());
    }
}
