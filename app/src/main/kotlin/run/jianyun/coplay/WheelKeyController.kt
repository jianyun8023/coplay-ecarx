// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.widget.SwitchCompat
import androidx.lifecycle.lifecycleScope
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import run.jianyun.coplay.WheelZoomSettings.Role
import run.jianyun.coplay.airplay.CarPlayClusterDisplay
import run.jianyun.coplay.airplay.EcarxSwKey
import run.jianyun.coplay.airplay.SafeAreaRect
import run.jianyun.coplay.hud.EcarxCapabilities
import run.jianyun.coplay.hud.EcarxHicarControl
import run.jianyun.coplay.hud.EcarxOutputSettings
import run.jianyun.coplay.hud.EcarxSwKeyIntercept
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.hud.NavigationServiceAvailability
import java.util.Locale

private fun CoPlayActivity.enableWheelService(workerName: String) {
    val app = applicationContext
    thread(name = workerName) {
        val granted = WheelKeyService.enable(app)
        handler.post {
            if (!granted) toast(getString(R.string.wheel_keys_enable_failed))
            render()
        }
    }
}

private fun CoPlayActivity.addWheelServiceSettingsButton(card: LinearLayout) {
    card.addView(button(getString(R.string.wheel_keys_open_settings), false) {
        if (!UsbAutoConfirmService.openSettings(this)) toast(getString(R.string.wheel_keys_no_settings))
    }, matchButton(10, 56))
}

internal fun CoPlayActivity.navigationWheelControls(card: LinearLayout) {
    val enabled = NavigationWheelSettings.enabled(this)
    toggle(card, getString(R.string.settings_navigation_wheel_volume),
        getString(R.string.settings_navigation_wheel_volume_description), enabled) {
        NavigationWheelSettings.setEnabled(this, it)
        render()
    }
    if (!enabled || WheelKeyService.connected()) return
    card.addView(label(getString(R.string.settings_navigation_wheel_service_required), 14, WARNING))
    addWheelServiceSettingsButton(card)
    card.addView(button(getString(R.string.wheel_keys_enable), false) {
        enableWheelService("coplay-navigation-wheel-enable")
    }, matchButton(10, 56))
}

internal fun CoPlayActivity.wheelKeysSettings(card: LinearLayout, dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    val app = applicationContext
    settingsQuery(card, { EcarxHicarControl.state(app) }) { slot, state ->
        if (state == null) return@settingsQuery
        val description = if (state.canChange) R.string.settings_disable_factory_hicar_description
            else R.string.settings_factory_hicar_permission_required
        lateinit var control: SwitchCompat
        control = toggle(slot, getString(R.string.settings_disable_factory_hicar), getString(description),
            state.disabled, enabled = state.canChange) { disabled ->
            val action = SettingsActionDiagnostics.Action.FACTORY_HICAR
            SettingsActionDiagnostics.record(app, action,
                "phase=begin targetDisabled=$disabled before=${state.disabled} canChange=${state.canChange}")
            control.isEnabled = false
            lifecycleScope.launch {
                val applied = withContext(dispatcher) {
                    val ok = EcarxHicarControl.setDisabled(app, disabled) { failure ->
                        SettingsActionDiagnostics.record(app, action, "phase=failure targetDisabled=$disabled error=$failure")
                    }
                    val after = runCatching { EcarxHicarControl.state(app)?.disabled }.getOrNull()
                    SettingsActionDiagnostics.record(app, action, "phase=finished targetDisabled=$disabled applied=$ok after=$after")
                    ok
                }
                val message = when {
                    !applied -> R.string.settings_factory_hicar_failed
                    disabled -> R.string.settings_factory_hicar_disabled
                    else -> R.string.settings_factory_hicar_restored
                }
                toast(getString(message))
                render()
            }
        }
    }

    val siri = MediaSessionSettings.wheelSiriEnabled(this)
    toggle(card, getString(R.string.wheel_siri_key), getString(R.string.wheel_siri_key_description), siri) {
        MediaSessionSettings.setWheelSiriEnabled(this, it)
        render()
    }
    if (!siri) return
    if (MediaSessionSettings.mode(this) == MediaSessionMode.ECARX) {
        val presses = VoiceKeyPress.entries
        val names = presses.map { press -> getString(when (press) {
            VoiceKeyPress.SHORT -> R.string.settings_voice_key_press_short
            VoiceKeyPress.LONG -> R.string.settings_voice_key_press_long
        }) }
        choice(card, getString(R.string.settings_voice_key_press), names,
            presses.indexOf(MediaSessionSettings.voiceKeyPress(this)), reconnects = false) {
            MediaSessionSettings.setVoiceKeyPress(this, presses[it])
        }
        return
    }

    val keys = HySiriKey.entries
    choice(card, getString(R.string.settings_hy_siri_key), keys.map { it.label },
        keys.indexOf(MediaSessionSettings.hySiriKey(this)), reconnects = false) {
        MediaSessionSettings.setHySiriKey(this, keys[it])
    }
    card.addView(label(getString(R.string.settings_hy_siri_key_description), 14, MUTED))
    if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P &&
        checkSelfPermission(Manifest.permission.READ_LOGS) != PackageManager.PERMISSION_GRANTED) {
        card.addView(label(getString(R.string.settings_hy_siri_grant_failed), 14, WARNING))
    }
    settingsDetails(card, R.string.settings_hy_siri_background, hySiriBackgroundExpanded,
        { hySiriBackgroundExpanded = it }, ::wheelKeyServiceControls)
}

internal fun CoPlayActivity.ecarxSwKeyControls(card: LinearLayout) {
    if (!EcarxCapabilities.detect(this).identified) return
    card.addView(label(getString(R.string.ecarx_sw_key_title), 16, MUTED))
    card.addView(label(getString(R.string.ecarx_sw_key_description), 12, MUTED))
    val prefs = EcarxSwKey.prefs(this)
    toggle(card, getString(R.string.ecarx_sw_key_media_button), "", EcarxSwKey.mediaButtonEnabled(prefs)) {
        EcarxSwKey.setMediaButtonEnabled(prefs, it)
    }
    toggle(card, getString(R.string.ecarx_sw_key_call_convert), "", EcarxSwKey.callKeyConvert(prefs)) {
        EcarxSwKey.setCallKeyConvert(prefs, it)
    }
    EcarxSwKey.Action.entries.forEach { ecarxSwKeyAssignButton(card, it) }
}

internal fun CoPlayActivity.ecarxSwKeyAssignButton(card: LinearLayout, action: EcarxSwKey.Action) {
    val name = getString(ecarxSwKeyActionName(action))
    fun caption(code: Int): String {
        val assigned = if (code < 0) getString(R.string.wheel_key_none) else getString(R.string.ecarx_sw_key_learnt, code)
        return getString(R.string.ecarx_sw_key_assign, name, assigned)
    }
    fun savedCode() = EcarxSwKey.learntKeyCode(EcarxSwKey.prefs(this), action)
    val assign = button(caption(savedCode()), false) {}
    assign.setOnClickListener {
        fun update(code: Int? = null) {
            runOnUiThread {
                assign.text = caption(code ?: savedCode())
                applyPendingAppearanceRender()
            }
        }
        if (startEcarxSwLearning(action, { update() }, ::update)) {
            assign.text = getString(R.string.ecarx_sw_key_press, name)
        }
    }
    card.addView(assign, matchButton(10, 56))
}

internal fun CoPlayActivity.ecarxSwKeyActionName(action: EcarxSwKey.Action): Int = when (action) {
    EcarxSwKey.Action.VOICE -> R.string.ecarx_sw_key_action_voice
    EcarxSwKey.Action.PREV -> R.string.ecarx_sw_key_action_prev
    EcarxSwKey.Action.NEXT -> R.string.ecarx_sw_key_action_next
    EcarxSwKey.Action.PLAY_PAUSE -> R.string.ecarx_sw_key_action_playpause
    EcarxSwKey.Action.PAUSE -> R.string.ecarx_sw_key_action_pause
    EcarxSwKey.Action.PLAY -> R.string.ecarx_sw_key_action_play
    EcarxSwKey.Action.ANSWER -> R.string.ecarx_sw_key_action_answer
    EcarxSwKey.Action.HANGUP -> R.string.ecarx_sw_key_action_hangup
}

internal fun CoPlayActivity.wheelMapZoomAvailable(): Boolean =
    AirPlayPersistence.loadLauncherMapSharing(this) || AirPlayPersistence.isEcarxHeadUnit(this)

internal fun CoPlayActivity.wheelKeyControls(card: LinearLayout) {
    val available = wheelMapZoomAvailable()
    val zoom = available && WheelZoomSettings.enabled(this)
    val joystick = WheelZoomSettings.joystick(this)
    if (available) {
        toggle(card, getString(R.string.wheel_map_zoom), getString(R.string.wheel_map_zoom_description), zoom) {
            WheelZoomSettings.setEnabled(this, it)
            render()
        }
    }
    toggle(card, getString(R.string.wheel_joystick), getString(R.string.wheel_joystick_description), joystick) {
        WheelZoomSettings.setJoystick(this, it)
        render()
    }
    if (!zoom && !joystick) return

    if (zoom) {
        val modes = WheelZoomSettings.Behaviour.entries
        val names = modes.map { getString(when (it) {
            WheelZoomSettings.Behaviour.TOGGLE -> R.string.wheel_zoom_behaviour_toggle
            WheelZoomSettings.Behaviour.TIMED -> R.string.wheel_zoom_behaviour_timed
        }) }
        choice(card, getString(R.string.wheel_zoom_behaviour), names,
            modes.indexOf(WheelZoomSettings.behaviour(this)), reconnects = false) {
            WheelZoomSettings.setBehaviour(this, modes[it])
        }
    }
    if (joystick) {
        toggle(card, getString(R.string.wheel_joystick_auto_off), getString(R.string.wheel_joystick_auto_off_description),
            WheelZoomSettings.joystickAutoOff(this)) { WheelZoomSettings.setJoystickAutoOff(this, it) }
    }
    for (role in Role.entries) {
        val names = mutableListOf<String>()
        if (zoom && role in listOf(Role.MODE, Role.ZOOM_IN, Role.ZOOM_OUT)) names += getString(wheelKeyRoleName(role))
        if (joystick) {
            val action = when (role) {
                Role.MODE -> R.string.wheel_key_role_back
                Role.ZOOM_IN, Role.PREVIOUS -> R.string.wheel_key_role_previous
                Role.ZOOM_OUT, Role.NEXT -> R.string.wheel_key_role_next
                Role.SIRI, Role.MEDIA_PLAY_PAUSE -> null
                Role.JOYSTICK, Role.SELECT -> wheelKeyRoleName(role)
            }
            if (action != null) names += getString(action)
        }
        if (names.isNotEmpty()) wheelKeyAssignButton(card, role, names.joinToString(VALUE_SEPARATOR))
    }
}

internal fun CoPlayActivity.wheelKeyServiceControls(card: LinearLayout) {
    val connected = WheelKeyService.connected()
    val status = when {
        connected -> R.string.wheel_keys_service_on
        WheelKeyService.enabledInSettings(this) -> R.string.wheel_keys_service_starting
        else -> R.string.wheel_keys_service_off
    }
    card.addView(label(getString(status), 14, if (connected) MUTED else WARNING))
    if (connected) return
    card.addView(actionButton(getString(R.string.wheel_keys_enable), false) {
        enableWheelService("coplay-wheel-keys-enable")
    }, matchButton(10, 56))
    addWheelServiceSettingsButton(card)
}

internal fun CoPlayActivity.wheelKeyRoleName(role: Role): Int = when (role) {
    Role.MODE -> R.string.wheel_key_role_mode
    Role.ZOOM_IN -> R.string.wheel_key_role_zoom_in
    Role.ZOOM_OUT -> R.string.wheel_key_role_zoom_out
    Role.JOYSTICK -> R.string.wheel_key_role_joystick
    Role.PREVIOUS -> R.string.wheel_key_role_previous
    Role.NEXT -> R.string.wheel_key_role_next
    Role.SELECT -> R.string.wheel_key_role_select
    Role.SIRI -> R.string.wheel_key_role_siri
    Role.MEDIA_PLAY_PAUSE -> R.string.wheel_key_role_media_play_pause
}

internal fun CoPlayActivity.wheelKeyAssignButton(card: LinearLayout, role: Role, name: String) {
    fun caption(key: WheelKey?) = getString(R.string.wheel_key_assign, name, key?.toString() ?: getString(R.string.wheel_key_none))
    val assign = button(caption(WheelZoomSettings.key(this, role)), false) {}
    assign.setOnClickListener {
        var answered = false
        fun finish(update: () -> Unit) {
            runOnUiThread {
                if (answered) return@runOnUiThread
                answered = true
                cancelKeyLearning()
                update()
                applyPendingAppearanceRender()
            }
        }
        val cancelled = { finish { assign.text = caption(WheelZoomSettings.key(this, role)) } }
        val refused = { occupied: Role ->
            finish {
                assign.text = caption(WheelZoomSettings.key(this, role))
                toast(getString(R.string.wheel_key_in_use, getString(wheelKeyRoleName(occupied))))
            }
        }
        val done = { key: WheelKey -> finish { assign.text = caption(key) } }
        val windowStarted = (role == Role.SIRI || role == Role.MEDIA_PLAY_PAUSE) &&
            learnInWindow(role, cancelled, refused, done)
        val serviceStarted = WheelKeyService.learn(role, cancelled, refused) { _, key -> done(key) }
        if (windowStarted || serviceStarted) assign.text = getString(R.string.wheel_key_press, name)
        else toast(getString(R.string.wheel_keys_service_off))
    }
    card.addView(assign, matchButton(10, 56))
}

internal fun CoPlayActivity.learnInWindow(
    role: Role, cancelled: () -> Unit, refused: (Role) -> Unit, done: (WheelKey) -> Unit,
): Boolean {
    cancelKeyLearning()
    windowLearning = WindowKeyLearning(role, cancelled, refused, done)
    handler.postDelayed(endWindowLearning, WheelKeyService.LEARNING_TIMEOUT_MILLIS)
    if (role == Role.SIRI) armEcarxSwKeyIntercept()
    return true
}

internal fun CoPlayActivity.completeWindowLearning(learning: WindowKeyLearning, key: WheelKey, source: String): Boolean {
    if (windowLearning !== learning) return false
    val role = learning.role
    if (key.code == KeyEvent.KEYCODE_BACK) {
        cancelKeyLearning()
        return false
    }
    val enabled = when (role) {
        Role.SIRI -> WheelZoomSettings.siriKey(this)
        Role.MEDIA_PLAY_PAUSE -> WheelZoomSettings.mediaPlayPause(this)
        else -> false
    }
    if (!enabled || inCall(this)) {
        cancelKeyLearning()
        return false
    }
    if (role == Role.MEDIA_PLAY_PAUSE && CarPlayRemoteKeys.isProtectedNavigationKey(key.code)) {
        toast(getString(R.string.wheel_media_navigation_reserved))
        return true
    }

    handler.removeCallbacks(endWindowLearning)
    windowLearning = null
    disarmEcarxSwKeyIntercept()
    val occupied = WheelZoomSettings.conflict(this, role, key)
    if (occupied != null) {
        Log.i(WheelKeyService.TAG, "Cannot assign $key to $role from $source: already assigned to $occupied")
        learning.refused(occupied)
    } else {
        WheelZoomSettings.assign(this, role, key)
        Log.i(WheelKeyService.TAG, "Assigned $key to $role from $source")
        learning.done(key)
    }
    return true
}

internal fun CoPlayActivity.cancelKeyLearning() {
    WheelKeyService.cancelLearning()
    handler.removeCallbacks(endWindowLearning)
    val previous = windowLearning
    windowLearning = null
    if (previous != null) {
        if (ecarxSwLearning == null) disarmEcarxSwKeyIntercept()
        previous.cancelled()
    }
    applyPendingAppearanceRender()
}

internal fun CoPlayActivity.startEcarxSwLearning(action: EcarxSwKey.Action, cancelled: () -> Unit, done: (Int) -> Unit): Boolean {
    cancelEcarxSwLearning()
    ecarxSwLearning = action
    ecarxSwLearningDone = done
    ecarxSwLearningCancelled = cancelled
    armEcarxSwKeyIntercept()
    handler.postDelayed(endEcarxSwLearning, WheelKeyService.LEARNING_TIMEOUT_MILLIS)
    return true
}

private fun CoPlayActivity.clearEcarxSwLearning() {
    handler.removeCallbacks(endEcarxSwLearning)
    ecarxSwLearning = null
    ecarxSwLearningDone = null
    ecarxSwLearningCancelled = null
    disarmEcarxSwKeyIntercept()
}

internal fun CoPlayActivity.cancelEcarxSwLearning() {
    val cancelled = ecarxSwLearningCancelled
    clearEcarxSwLearning()
    cancelled?.invoke()
    applyPendingAppearanceRender()
}

internal fun CoPlayActivity.learnEcarxSwKey(keyCode: Int) {
    val action = ecarxSwLearning ?: return
    val done = ecarxSwLearningDone
    clearEcarxSwLearning()
    EcarxSwKey.assign(EcarxSwKey.prefs(this), action, keyCode)
    Log.i(WheelKeyService.TAG, "Assigned ECARX action ${action.prefKey} to key $keyCode")
    done?.invoke(keyCode)
}

internal fun CoPlayActivity.armEcarxSwKeyIntercept() {
    if (ecarxSwKeyHandle != null || !EcarxCapabilities.detect(this).identified) return
    val listener = object : EcarxSwKeyIntercept.Listener {
        override fun onKeyPressed(keyCode: Int): Boolean {
            if (ecarxSwLearning != null) {
                runOnUiThread { learnEcarxSwKey(keyCode) }
                return true
            }
            val learning = windowLearning ?: return false
            runOnUiThread {
                completeWindowLearning(learning, WheelKey(keyCode, 0, "ECARX interception"), "the ECARX interception")
            }
            return true
        }

        override fun onKeyReleased(keyCode: Int): Boolean = false
    }
    ecarxSwKeyHandle = EcarxSwKeyIntercept.register(applicationContext, listener, "settings")
}

internal fun CoPlayActivity.disarmEcarxSwKeyIntercept() {
    ecarxSwKeyHandle?.release()
    ecarxSwKeyHandle = null
}

internal fun CoPlayActivity.ecarxNavigationOutputs(card: LinearLayout) {
    toggle(card, getString(R.string.ecarx_navigation_on_instrument_cluster),
        getString(R.string.ecarx_navigation_on_instrument_cluster_description), EcarxOutputSettings.enabled(this)) {
        EcarxOutputSettings.setEnabled(this, it)
        NavigationOutputs.ecarxChanged()
    }
    segments(card, getString(R.string.settings_cluster_output), listOf(
        getString(R.string.settings_cluster_output_direct), getString(R.string.settings_cluster_output_service),
    ), if (EcarxOutputSettings.useNavigationService(this)) 1 else 0) { index ->
        EcarxOutputSettings.setUseNavigationService(this, index == 1)
        markReconnectNeeded()
    }
    val advice = label("", 14, MUTED)
    advice.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        private var observation: AutoCloseable? = null
        override fun onViewAttachedToWindow(view: View) {
            observation = NavigationServiceAvailability.observe(view.context) { availability ->
                advice.setText(when (availability) {
                    NavigationServiceAvailability.AVAILABLE -> R.string.cluster_service_available
                    NavigationServiceAvailability.NO_INTERFACE -> R.string.cluster_service_no_interface
                    NavigationServiceAvailability.PERMISSION_REQUIRED -> R.string.cluster_service_permission
                    NavigationServiceAvailability.PAUSED_BY_COPLAY -> R.string.cluster_service_paused
                    NavigationServiceAvailability.DISABLED -> R.string.cluster_service_disabled
                    NavigationServiceAvailability.LEASE_UNAVAILABLE -> R.string.cluster_service_no_lease
                    NavigationServiceAvailability.SERVICE_UNAVAILABLE -> R.string.cluster_service_unavailable
                })
            }
        }

        override fun onViewDetachedFromWindow(view: View) {
            observation?.close()
            observation = null
        }
    })
    card.addView(advice)
    val modes = EcarxOutputSettings.MapMode.entries
    val names = modes.map { mode ->
        getString(when (mode) {
            EcarxOutputSettings.MapMode.OFF -> R.string.settings_cluster_map_off
            EcarxOutputSettings.MapMode.GUIDANCE -> R.string.settings_cluster_map_guidance
            EcarxOutputSettings.MapMode.ALWAYS -> R.string.settings_cluster_map_always
        })
    }
    segments(card, getString(R.string.settings_cluster_map_mode), names, modes.indexOf(EcarxOutputSettings.mapMode(this))) {
        EcarxOutputSettings.setMapMode(this, modes[it])
        NavigationOutputs.mapModeChanged()
    }
    toggle(card, getString(R.string.settings_ecarx_arrival_strip), getString(R.string.settings_ecarx_arrival_strip_description),
        EcarxOutputSettings.arrivalStrip(this)) { EcarxOutputSettings.setArrivalStrip(this, it) }
    toggle(card, getString(R.string.center_map_follows_dashboard), getString(R.string.center_map_follows_dashboard_description),
        AirPlayPersistence.loadCenterMapOverlay(this)) { enabled ->
        AirPlayPersistence.saveCenterMapOverlay(this, enabled)
        if (enabled) {
            if (!CenterMapOverlay.permitted(this)) openOverlayPermission()
            CenterMapOverlay.scheduleShow()
        } else CenterMapOverlay.hide()
    }
}

internal fun CoPlayActivity.openClusterSafeAreaEditor(setting: Button) {
    clusterSafeAreaDialog?.dismiss()
    val sourceWidth = 1920
    val sourceHeight = 720
    val default = CarPlayClusterDisplay.ECARX_SAFE_AREA.run { SafeAreaRect(left, top, sourceWidth - right, sourceHeight - bottom) }
    val saved = AirPlayPersistence.loadClusterSafeAreaRect(this)
    var useDefault = saved == null
    val editor = SafeAreaEditorView(this, palette).apply {
        setBackgroundColor(SURFACE)
        setRect(saved ?: default, sourceWidth, sourceHeight)
        onRectChanged = { useDefault = false }
    }
    val dialog = appDialog()
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val blockGap = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
    val controlGap = dp(CoPlayActivity.CONTROL_GAP_DP)
    val content = column().apply { setPadding(blockGap, blockGap, blockGap, blockGap) }
    val title = getString(R.string.settings_ecarx_cluster_safe_area)
    content.addView(label(title, 20, TEXT, bold = true))
    content.addView(label(getString(R.string.settings_ecarx_cluster_safe_area_description), 14, MUTED),
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(CoPlayActivity.NOTE_ATTACH_GAP_DP) })

    val preview = object : FrameLayout(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val fittedWidth = minOf(measuredWidth, measuredHeight * sourceWidth / sourceHeight)
            val fittedHeight = fittedWidth * sourceHeight / sourceWidth
            editor.measure(MeasureSpec.makeMeasureSpec(fittedWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(fittedHeight, MeasureSpec.EXACTLY))
        }
    }
    preview.addView(editor, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
    content.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
        topMargin = blockGap
        bottomMargin = blockGap
    })
    content.addView(dialogAction(getString(R.string.reset)) {
        editor.setRect(default, sourceWidth, sourceHeight)
        useDefault = true
    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

    val actions = row()
    actions.addView(dialogAction(getString(R.string.cancel)) { dialog.dismiss() }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
    actions.addView(dialogAction(getString(R.string.save), primary = true) {
        val rect = editor.currentRectForSource() ?: return@dialogAction
        if (useDefault) AirPlayPersistence.clearClusterSafeAreaRect(this) else AirPlayPersistence.saveClusterSafeAreaRect(this, rect)
        val summary = if (useDefault) R.string.settings_ecarx_cluster_safe_area_default else R.string.settings_ecarx_cluster_safe_area_custom
        setting.text = String.format(Locale.getDefault(), "%s%s", title, VALUE_SEPARATOR + getString(summary))
        dialog.dismiss()
        markReconnectNeeded()
    }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = controlGap })
    content.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = controlGap })

    dialog.setContentView(content, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    dialog.setOnDismissListener {
        editor.onRectChanged = null
        if (clusterSafeAreaDialog === dialog) clusterSafeAreaDialog = null
    }
    clusterSafeAreaDialog = dialog
    dialog.show()
    val metrics = resources.displayMetrics
    val dialogWidth = if (isCompactLayout) metrics.widthPixels else (metrics.widthPixels * 0.90).toInt()
    val dialogHeight = if (isCompactLayout) metrics.heightPixels else (metrics.heightPixels * 0.85).toInt()
    dialog.window?.setLayout(dialogWidth, dialogHeight)
}
