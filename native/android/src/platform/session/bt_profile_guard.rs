use carplay_core::session::bt_profile_guard::{
    arm_delay_ms, paused_by_us, reject_adapter_ready, restore_phase, should_attempt_recovery,
    should_passively_observe_boot_radio, yield_mode, AdapterState, YieldMode,
};
use jni_sys::{jboolean, jclass, jint, jlong, JNIEnv};

fn adapter_state(value: i32) -> AdapterState {
    match value {
        10 => AdapterState::Off,
        11 => AdapterState::TurningOn,
        12 => AdapterState::On,
        _ => AdapterState::Other,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_bluetooth_NativeBtProfileGuard_yieldMode(
    _env: *mut JNIEnv,
    _class: jclass,
    media_only: jboolean,
    adapter_enabled: jboolean,
    media_audio_allowed: jboolean,
) -> jint {
    yield_mode(
        media_only != 0,
        adapter_enabled != 0,
        media_audio_allowed != 0,
    ) as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_bluetooth_NativeBtProfileGuard_armDelayMs(
    _env: *mut JNIEnv,
    _class: jclass,
    mode: jint,
    adapter_delay_seconds: jint,
) -> jlong {
    let mode = match mode {
        0 => YieldMode::SkipMediaUsesCarAudio,
        1 => YieldMode::SkipAdapterOff,
        2 => YieldMode::ArmMediaOnly,
        _ => YieldMode::ArmAdapter,
    };
    arm_delay_ms(mode, adapter_delay_seconds)
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_bluetooth_NativeBtProfileGuard_pausedByUs(
    _env: *mut JNIEnv,
    _class: jclass,
    applied: jboolean,
    applied_mode_is_adapter: jboolean,
    adapter_off: jboolean,
) -> jboolean {
    paused_by_us(applied != 0, applied_mode_is_adapter != 0, adapter_off != 0) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_bluetooth_NativeBtProfileGuard_restorePhase(
    _env: *mut JNIEnv,
    _class: jclass,
    ownership_matches: jboolean,
    returned: jboolean,
) -> jint {
    restore_phase(ownership_matches != 0, returned != 0) as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_bluetooth_NativeBtProfileGuard_shouldPassivelyObserveBootRadio(
    _env: *mut JNIEnv,
    _class: jclass,
    early_boot: jboolean,
    initial_state: jint,
    owned_pause: jboolean,
) -> jboolean {
    should_passively_observe_boot_radio(
        early_boot != 0,
        adapter_state(initial_state),
        owned_pause != 0,
    ) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_bluetooth_NativeBtProfileGuard_shouldAttemptRecovery(
    _env: *mut JNIEnv,
    _class: jclass,
    applied: jboolean,
    has_session: jboolean,
    recovery_pending: jboolean,
) -> jboolean {
    should_attempt_recovery(applied != 0, has_session != 0, recovery_pending != 0) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_run_jianyun_coplay_bluetooth_NativeBtProfileGuard_rejectAdapterReady(
    _env: *mut JNIEnv,
    _class: jclass,
    owned_pause: jboolean,
    initial_state: jint,
    observe_boot_radio: jboolean,
) -> jboolean {
    reject_adapter_ready(
        owned_pause != 0,
        adapter_state(initial_state),
        observe_boot_radio != 0,
    ) as jboolean
}
