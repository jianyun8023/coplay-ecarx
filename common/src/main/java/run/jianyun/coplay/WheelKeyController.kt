package run.jianyun.coplay

import run.jianyun.coplay.storage.PreferenceFiles

import run.jianyun.coplay.ConnectionDiagnostics.Event as ConnectionTraceEvent
import run.jianyun.coplay.ConnectionDiagnostics.Source as ConnectionTraceSource

import android.Manifest
import android.app.AlertDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.view.Window
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.util.Linkify
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.graphics.ColorUtils
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.doOnLayout
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import run.jianyun.coplay.airplay.AirPlayDisplaySettings
import run.jianyun.coplay.airplay.CarPlayClusterDisplay
import run.jianyun.coplay.airplay.CarPlayDisplayScale
import run.jianyun.coplay.airplay.SafeAreaRect
import run.jianyun.coplay.backup.SettingsBackupCodec
import run.jianyun.coplay.backup.SettingsBackupEndpoint
import run.jianyun.coplay.backup.SettingsBackupServer
import run.jianyun.coplay.backup.SettingsQrCode
import run.jianyun.coplay.compat.closeCompat
import run.jianyun.coplay.bluetooth.CarBluetoothProfileGuard
import run.jianyun.coplay.hud.EcarxHicarControl
import run.jianyun.coplay.hud.EcarxOutputSettings
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.telecom.PhoneAudioRoute
import run.jianyun.coplay.telecom.PhoneAudioRouteSettings
import run.jianyun.coplay.host.R
import run.jianyun.coplay.network.CarHotspotConfigRead
import run.jianyun.coplay.network.CarHotspotConfigWrite
import run.jianyun.coplay.network.CarHotspotSavedCredentials
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.network.CarHotspotStatus
import run.jianyun.coplay.network.CarHotspotTethering
import run.jianyun.coplay.network.CarWifiClientGuard
import run.jianyun.coplay.network.HotspotCredentials
import run.jianyun.coplay.network.WifiP2pChannels
import run.jianyun.coplay.orchestration.ManualHotspotSecurity
import run.jianyun.coplay.orchestration.CarPlayStartupTimeline
import run.jianyun.coplay.orchestration.ManualHotspotValidation
import run.jianyun.coplay.orchestration.MfiTarget
import run.jianyun.coplay.orchestration.WirelessHotspotMode
import run.jianyun.coplay.settings.SettingsTheme
import run.jianyun.coplay.settings.SettingsWidgets
import run.jianyun.coplay.setup.SetupGuide
import run.jianyun.coplay.update.BackgroundUpdateScheduler
import run.jianyun.coplay.update.UpdateAvailability
import run.jianyun.coplay.update.UpdateMirror
import run.jianyun.coplay.update.UpdateRelease
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.feature.DiagnosticsReportFormatter
import run.jianyun.coplay.feature.CoPlayFormatters
import run.jianyun.coplay.app.AppServices
import run.jianyun.coplay.ui.home.HomeVehicleController
import run.jianyun.coplay.ui.overlay.OverlaySliderRow
import run.jianyun.coplay.host.databinding.HomeCarplayHeroCardBinding
import run.jianyun.coplay.host.databinding.HomeCockpitScreenBinding
import run.jianyun.coplay.host.databinding.HomeCockpitScreenCompactBinding
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import run.jianyun.coplay.ui.components.CockpitAmbientGlowView
import run.jianyun.coplay.ui.components.CockpitHeroMedallionView
import run.jianyun.coplay.ui.components.CoPlaySurfaceViews
import run.jianyun.coplay.ui.components.CoPlayUiTokens
import run.jianyun.coplay.ui.home.HomeMusicCard
import run.jianyun.coplay.ui.home.HomeNavigationCard
import run.jianyun.coplay.ui.home.HomeVehicleBasicsCard
import run.jianyun.coplay.ui.home.HomeVehicleMetric
import run.jianyun.coplay.ui.home.HomeVehicleMetricPickerDialog
import run.jianyun.coplay.ui.home.HomeVehicleTelemetry
import run.jianyun.coplay.ui.home.wrapHomeMaterialContext
import run.jianyun.coplay.ui.settings.MaxWidthSettingsContainer
import run.jianyun.coplay.ui.settings.SettingsShell
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

    internal fun CoPlayActivity.navigationWheelControls(card: LinearLayout) {
        toggle(card, getString(R.string.settings_navigation_wheel_volume), getString(R.string.settings_navigation_wheel_volume_description),
            NavigationWheelSettings.enabled(this)) {
            NavigationWheelSettings.setEnabled(this, it)
            render()
        }
        if (!NavigationWheelSettings.enabled(this) || WheelKeyService.connected()) return
        card.addView(label(getString(R.string.settings_navigation_wheel_service_required), 14, WARNING))
        card.addView(button(getString(R.string.wheel_keys_open_settings), false) {
            if (!UsbAutoConfirmService.openSettings(this)) toast(getString(R.string.wheel_keys_no_settings))
        }, matchButton(10, 56))
        card.addView(button(getString(R.string.wheel_keys_enable), false) {
            Thread({
                val access = WheelKeyService.enable(this)
                runOnUiThread {
                    if (!access) {
                        toast(getString(R.string.wheel_keys_enable_failed))
                    }
                    render()
                }
            }, "coplay-navigation-wheel-enable").start()
        }, matchButton(10, 56))
    }

    internal fun CoPlayActivity.wheelKeysSettings(card: LinearLayout) {
        val app = applicationContext
        settingsQuery(card, { EcarxHicarControl.state(app) }) { target, hicar ->
            if (hicar == null) return@settingsQuery
            lateinit var control: Switch
            control = toggle(target, getString(R.string.settings_disable_factory_hicar),
                getString(if (hicar.canChange) R.string.settings_disable_factory_hicar_description
                    else R.string.settings_factory_hicar_permission_required),
                hicar.disabled, enabled = hicar.canChange) { disabled ->
                SettingsActionDiagnostics.record(applicationContext, SettingsActionDiagnostics.Action.FACTORY_HICAR,
                    "phase=begin targetDisabled=$disabled before=${hicar.disabled} canChange=${hicar.canChange}")
                control.isEnabled = false
                lifecycleScope.launch {
                    val applied = withContext(Dispatchers.IO) {
                        val applied = EcarxHicarControl.setDisabled(app, disabled) { failure ->
                            SettingsActionDiagnostics.record(app, SettingsActionDiagnostics.Action.FACTORY_HICAR,
                                "phase=failure targetDisabled=$disabled error=$failure")
                        }
                        SettingsActionDiagnostics.record(app, SettingsActionDiagnostics.Action.FACTORY_HICAR,
                            "phase=finished targetDisabled=$disabled applied=$applied " +
                                "after=${runCatching { EcarxHicarControl.state(app)?.disabled }.getOrNull()}")
                        applied
                    }
                    toast(getString(when {
                        !applied -> R.string.settings_factory_hicar_failed
                        disabled -> R.string.settings_factory_hicar_disabled
                        else -> R.string.settings_factory_hicar_restored
                    }))
                    render()
                }
            }
        }
        toggle(card, getString(R.string.wheel_siri_key), getString(R.string.wheel_siri_key_description),
            MediaSessionSettings.wheelSiriEnabled(this)) {
            MediaSessionSettings.setWheelSiriEnabled(this, it)
            render()
        }
        if (!MediaSessionSettings.wheelSiriEnabled(this)) return
        if (MediaSessionSettings.mode(this) == MediaSessionMode.ECARX) {
            val presses = VoiceKeyPress.entries
            choice(card, getString(R.string.settings_voice_key_press),
                listOf(getString(R.string.settings_voice_key_press_short), getString(R.string.settings_voice_key_press_long)),
                presses.indexOf(MediaSessionSettings.voiceKeyPress(this)), reconnects = false) {
                MediaSessionSettings.setVoiceKeyPress(this, presses[it])
            }
        } else {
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
                { hySiriBackgroundExpanded = it }) { wheelKeyServiceControls(it) }
        }
    }

    // Map zoom only works where the dashboard map card used to show these controls.
    /** The ECARX (亿咖通) steering-wheel key learning, mirroring the reference app's SWKeyActivity. */
    internal fun CoPlayActivity.ecarxSwKeyControls(card: LinearLayout) {
        val ecarx = run.jianyun.coplay.hud.EcarxCapabilities.detect(this).identified
        if (!ecarx) return
        val swKey = run.jianyun.coplay.airplay.EcarxSwKey
        val prefs = swKey.prefs(this)
        card.addView(label(getString(R.string.ecarx_sw_key_title), 16, MUTED))
        card.addView(label(getString(R.string.ecarx_sw_key_description), 12, MUTED))
        toggle(card, getString(R.string.ecarx_sw_key_media_button), "",
            swKey.mediaButtonEnabled(prefs)) {
            swKey.setMediaButtonEnabled(prefs, it)
        }
        toggle(card, getString(R.string.ecarx_sw_key_call_convert), "",
            swKey.callKeyConvert(prefs)) {
            swKey.setCallKeyConvert(prefs, it)
        }
        for (action in run.jianyun.coplay.airplay.EcarxSwKey.Action.entries) {
            ecarxSwKeyAssignButton(card, action)
        }
    }

    internal fun CoPlayActivity.ecarxSwKeyAssignButton(card: LinearLayout, action: run.jianyun.coplay.airplay.EcarxSwKey.Action) {
        val swKey = run.jianyun.coplay.airplay.EcarxSwKey
        val prefs = swKey.prefs(this)
        val name = getString(ecarxSwKeyActionName(action))
        fun current(keyCode: Int = swKey.learntKeyCode(prefs, action)) =
            getString(R.string.ecarx_sw_key_assign, name,
                if (keyCode >= 0) getString(R.string.ecarx_sw_key_learnt, keyCode)
                else getString(R.string.wheel_key_none))
        lateinit var assign: android.widget.Button
        assign = button(current(), false) {
            val cancelled = { runOnUiThread {
                assign.text = current()
                applyPendingAppearanceRender()
            } }
            val started = startEcarxSwLearning(action, cancelled) { keyCode -> runOnUiThread {
                assign.text = current(keyCode)
                applyPendingAppearanceRender()
            } }
            if (started) assign.text = getString(R.string.ecarx_sw_key_press, name)
        }
        card.addView(assign, matchButton(10, 56))
    }

    internal fun CoPlayActivity.ecarxSwKeyActionName(action: run.jianyun.coplay.airplay.EcarxSwKey.Action): Int = when (action) {
        run.jianyun.coplay.airplay.EcarxSwKey.Action.VOICE -> R.string.ecarx_sw_key_action_voice
        run.jianyun.coplay.airplay.EcarxSwKey.Action.PREV -> R.string.ecarx_sw_key_action_prev
        run.jianyun.coplay.airplay.EcarxSwKey.Action.NEXT -> R.string.ecarx_sw_key_action_next
        run.jianyun.coplay.airplay.EcarxSwKey.Action.PLAY_PAUSE -> R.string.ecarx_sw_key_action_playpause
        run.jianyun.coplay.airplay.EcarxSwKey.Action.PAUSE -> R.string.ecarx_sw_key_action_pause
        run.jianyun.coplay.airplay.EcarxSwKey.Action.PLAY -> R.string.ecarx_sw_key_action_play
        run.jianyun.coplay.airplay.EcarxSwKey.Action.ANSWER -> R.string.ecarx_sw_key_action_answer
        run.jianyun.coplay.airplay.EcarxSwKey.Action.HANGUP -> R.string.ecarx_sw_key_action_hangup
    }

    /** Starts the ECARX key-learning state; the next wheel key is assigned to [action]. */
    internal fun CoPlayActivity.startEcarxSwLearning(action: run.jianyun.coplay.airplay.EcarxSwKey.Action,
        cancelled: () -> Unit, done: (Int) -> Unit): Boolean {
        cancelEcarxSwLearning()
        ecarxSwLearning = action
        ecarxSwLearningDone = done
        ecarxSwLearningCancelled = cancelled
        armEcarxSwKeyIntercept()
        handler.postDelayed(endEcarxSwLearning, WheelKeyService.LEARNING_TIMEOUT_MILLIS)
        return true
    }

    internal fun CoPlayActivity.wheelMapZoomAvailable(): Boolean = AirPlayPersistence.loadLauncherMapSharing(this) || AirPlayPersistence.isEcarxHeadUnit(this)

    internal fun CoPlayActivity.wheelKeyControls(card: LinearLayout) {
        val zoomAvailable = wheelMapZoomAvailable()
        if (zoomAvailable) {
            toggle(card, getString(R.string.wheel_map_zoom), getString(R.string.wheel_map_zoom_description),
                WheelZoomSettings.enabled(this)) {
                WheelZoomSettings.setEnabled(this, it)
                render()
            }
        }
        toggle(card, getString(R.string.wheel_joystick), getString(R.string.wheel_joystick_description),
            WheelZoomSettings.joystick(this)) {
            WheelZoomSettings.setJoystick(this, it)
            render()
        }
        val zoom = zoomAvailable && WheelZoomSettings.enabled(this)
        val joystick = WheelZoomSettings.joystick(this)
        if (!zoom && !joystick) return
        if (zoom) {
            val behaviours = WheelZoomSettings.Behaviour.entries
            choice(card, getString(R.string.wheel_zoom_behaviour),
                listOf(getString(R.string.wheel_zoom_behaviour_toggle), getString(R.string.wheel_zoom_behaviour_timed)),
                behaviours.indexOf(WheelZoomSettings.behaviour(this)), reconnects = false) {
                WheelZoomSettings.setBehaviour(this, behaviours[it])
            }
        }
        if (joystick) {
            toggle(card, getString(R.string.wheel_joystick_auto_off), getString(R.string.wheel_joystick_auto_off_description),
                WheelZoomSettings.joystickAutoOff(this)) { WheelZoomSettings.setJoystickAutoOff(this, it) }
        }
        for (role in WheelZoomSettings.Role.entries) {
            // A key can serve both: the mode key goes back in the joystick, the zoom keys move it.
            val zoomName = when (role) {
                WheelZoomSettings.Role.MODE -> R.string.wheel_key_role_mode
                WheelZoomSettings.Role.ZOOM_IN -> R.string.wheel_key_role_zoom_in
                WheelZoomSettings.Role.ZOOM_OUT -> R.string.wheel_key_role_zoom_out
                else -> null
            }.takeIf { zoom }
            val joystickName = when (role) {
                WheelZoomSettings.Role.MODE -> R.string.wheel_key_role_back
                WheelZoomSettings.Role.ZOOM_IN, WheelZoomSettings.Role.PREVIOUS -> R.string.wheel_key_role_previous
                WheelZoomSettings.Role.ZOOM_OUT, WheelZoomSettings.Role.NEXT -> R.string.wheel_key_role_next
                WheelZoomSettings.Role.JOYSTICK -> R.string.wheel_key_role_joystick
                WheelZoomSettings.Role.SELECT -> R.string.wheel_key_role_select
                WheelZoomSettings.Role.SIRI -> null
                WheelZoomSettings.Role.MEDIA_PLAY_PAUSE -> null
            }.takeIf { joystick }
            val names = listOfNotNull(zoomName, joystickName)
            if (names.isEmpty()) continue
            wheelKeyAssignButton(card, role, names.joinToString(" · ") { getString(it) })
        }
    }

    internal fun CoPlayActivity.wheelKeyServiceControls(card: LinearLayout) {
        val connected = WheelKeyService.connected()
        card.addView(label(getString(when {
            connected -> R.string.wheel_keys_service_on
            WheelKeyService.enabledInSettings(this) -> R.string.wheel_keys_service_starting
            else -> R.string.wheel_keys_service_off
        }), 14, if (connected) MUTED else WARNING))
        if (!connected) {
            card.addView(actionButton(getString(R.string.wheel_keys_enable), false) {
                Thread({
                    val access = WheelKeyService.enable(this)
                    runOnUiThread {
                        if (!access) {
                            toast(getString(R.string.wheel_keys_enable_failed))
                        }
                        render()
                    }
                }, "coplay-wheel-keys-enable").start()
            }, matchButton(10, 56))
            card.addView(button(getString(R.string.wheel_keys_open_settings), false) {
                if (!UsbAutoConfirmService.openSettings(this)) toast(getString(R.string.wheel_keys_no_settings))
            }, matchButton(10, 56))
        }
    }

    internal fun CoPlayActivity.wheelKeyAssignButton(card: LinearLayout, role: WheelZoomSettings.Role, name: String) {
        fun current(key: WheelKey? = WheelZoomSettings.key(this, role)) =
            getString(R.string.wheel_key_assign, name, key?.toString() ?: getString(R.string.wheel_key_none))
        lateinit var assign: android.widget.Button
        assign = button(current(), false) {
            // The first answer ends both listeners, so a later key cannot assign again or toast twice.
            var listening = true
            fun answer(show: () -> Unit) = runOnUiThread {
                if (!listening) return@runOnUiThread
                listening = false
                cancelKeyLearning()
                show()
                applyPendingAppearanceRender()
            }
            val cancelled = { answer { assign.text = current() } }
            val refused = { taken: WheelZoomSettings.Role ->
                answer {
                    assign.text = current()
                    toast(getString(R.string.wheel_key_in_use, getString(wheelKeyRoleName(taken))))
                }
            }
            val done = { key: WheelKey -> answer { assign.text = current(key) } }
            // Some cars send a key to this window but never to the service, so both listen. The window
            // goes first because arming it ends any earlier learning, the service's included.
            val inWindow = (role == WheelZoomSettings.Role.SIRI ||
                role == WheelZoomSettings.Role.MEDIA_PLAY_PAUSE) && learnInWindow(role, cancelled, refused, done)
            val started = WheelKeyService.learn(role, cancelled, refused) { _, key -> done(key) } || inWindow
            if (started) assign.text = getString(R.string.wheel_key_press, name)
            else toast(getString(R.string.wheel_keys_service_off))
        }
        card.addView(assign, matchButton(10, 56))
    }

    internal fun CoPlayActivity.wheelKeyRoleName(role: WheelZoomSettings.Role): Int = when (role) {
        WheelZoomSettings.Role.MODE -> R.string.wheel_key_role_mode
        WheelZoomSettings.Role.ZOOM_IN -> R.string.wheel_key_role_zoom_in
        WheelZoomSettings.Role.ZOOM_OUT -> R.string.wheel_key_role_zoom_out
        WheelZoomSettings.Role.JOYSTICK -> R.string.wheel_key_role_joystick
        WheelZoomSettings.Role.PREVIOUS -> R.string.wheel_key_role_previous
        WheelZoomSettings.Role.NEXT -> R.string.wheel_key_role_next
        WheelZoomSettings.Role.SELECT -> R.string.wheel_key_role_select
        WheelZoomSettings.Role.SIRI -> R.string.wheel_key_role_siri
        WheelZoomSettings.Role.MEDIA_PLAY_PAUSE -> R.string.wheel_key_role_media_play_pause
    }

    internal fun CoPlayActivity.learnInWindow(role: WheelZoomSettings.Role, cancelled: () -> Unit,
        refused: (WheelZoomSettings.Role) -> Unit, done: (WheelKey) -> Unit): Boolean {
        cancelKeyLearning()
        windowLearning = WindowKeyLearning(role, cancelled, refused, done)
        handler.postDelayed(endWindowLearning, WheelKeyService.LEARNING_TIMEOUT_MILLIS)
        // On an ECARX head unit a wheel press never reaches this window as a KeyEvent (the accessibility
        // service sees none either), so the same ROM interception the CarPlay screen runs on is armed for
        // the learning. The media role does not use it: that action has its own entry in the ECARX learning.
        if (role == WheelZoomSettings.Role.SIRI) armEcarxSwKeyIntercept()
        return true
    }

    /**
     * Assigns [key] to the pending window learning; false leaves the press to the head unit.
     *
     * Both the settings window's own key events and the ECARX interception land here: on an ECARX head
     * unit the interception carries a bare key code, with no scan code or input device to compare.
     */
    internal fun CoPlayActivity.completeWindowLearning(learning: WindowKeyLearning, key: WheelKey, source: String): Boolean {
        if (windowLearning !== learning) return false
        if (key.code == KeyEvent.KEYCODE_BACK) {
            cancelKeyLearning()
            return false
        }
        val enabled = when (learning.role) {
            WheelZoomSettings.Role.SIRI -> WheelZoomSettings.siriKey(this)
            WheelZoomSettings.Role.MEDIA_PLAY_PAUSE -> WheelZoomSettings.mediaPlayPause(this)
            else -> false
        }
        if (inCall(this) || !enabled) {
            cancelKeyLearning()
            return false
        }
        if (learning.role == WheelZoomSettings.Role.MEDIA_PLAY_PAUSE &&
            CarPlayRemoteKeys.isProtectedNavigationKey(key.code)) {
            toast(getString(R.string.wheel_media_navigation_reserved))
            return true
        }
        handler.removeCallbacks(endWindowLearning)
        windowLearning = null
        disarmEcarxSwKeyIntercept()
        val taken = WheelZoomSettings.conflict(this, learning.role, key)
        if (taken != null) {
            Log.i(WheelKeyService.TAG, "${learning.role} key $key refused: it is the $taken key (learnt in $source)")
            learning.refused(taken)
        } else {
            WheelZoomSettings.assign(this, learning.role, key)
            Log.i(WheelKeyService.TAG, "${learning.role} key is now $key (learnt in $source)")
            learning.done(key)
        }
        return true
    }

    internal fun CoPlayActivity.cancelKeyLearning() {
        WheelKeyService.cancelLearning()
        handler.removeCallbacks(endWindowLearning)
        val pending = windowLearning
        windowLearning = null
        // Armed only for the length of this learning; the ECARX action learning arms the same handle,
        // so it is left alone while that one is waiting.
        if (pending != null && ecarxSwLearning == null) disarmEcarxSwKeyIntercept()
        pending?.cancelled?.invoke()
        applyPendingAppearanceRender()
    }

    internal fun CoPlayActivity.cancelEcarxSwLearning() {
        handler.removeCallbacks(endEcarxSwLearning)
        val cancelled = ecarxSwLearningCancelled
        ecarxSwLearning = null
        ecarxSwLearningDone = null
        ecarxSwLearningCancelled = null
        disarmEcarxSwKeyIntercept()
        cancelled?.invoke()
        applyPendingAppearanceRender()
    }

    /** Assigns [keyCode] to the pending learning action, if one is waiting. */
    internal fun CoPlayActivity.learnEcarxSwKey(keyCode: Int) {
        val action = ecarxSwLearning ?: return
        val done = ecarxSwLearningDone
        handler.removeCallbacks(endEcarxSwLearning)
        ecarxSwLearning = null
        ecarxSwLearningDone = null
        ecarxSwLearningCancelled = null
        disarmEcarxSwKeyIntercept()
        run.jianyun.coplay.airplay.EcarxSwKey.assign(
            run.jianyun.coplay.airplay.EcarxSwKey.prefs(this), action, keyCode)
        Log.i(WheelKeyService.TAG, "ECARX swKey ${action.prefKey} = $keyCode")
        done?.invoke(keyCode)
    }

    /**
     * Registers the ECARX wheel-key interception so the learning UI can capture the 200000-offset
     * wheel codes, which a normal `dispatchKeyEvent` never receives. Without this the "方控学习后
     * 按键无反应" symptom occurs: the wheel reports private codes the standard key path ignores.
     *
     * Held only while a key is being learnt — either one of the eight ECARX actions or a custom Siri key.
     * The ROM's interception API is per-process and every live registration answers the same press, so a
     * permanent one here would sit next to the CarPlay screen's own registration; a press this screen does
     * not consume can then fall through to the factory voice assistant — the double answer reported from
     * the car.
     */
    internal fun CoPlayActivity.armEcarxSwKeyIntercept() {
        if (ecarxSwKeyHandle != null) return
        if (!run.jianyun.coplay.hud.EcarxCapabilities.detect(this).identified) return
        ecarxSwKeyHandle = run.jianyun.coplay.hud.EcarxSwKeyIntercept.register(applicationContext, object :
            run.jianyun.coplay.hud.EcarxSwKeyIntercept.Listener {
            override fun onKeyPressed(keyCode: Int): Boolean {
                if (ecarxSwLearning != null) {
                    runOnUiThread { learnEcarxSwKey(keyCode) }
                    return true
                }
                val learning = windowLearning ?: return false
                // A custom Siri key: this callback is the only place its press is ever seen on an ECARX
                // head unit, and the wheel reports no scan code or input device with it.
                val key = WheelKey(keyCode, 0, "ECARX interception")
                runOnUiThread { completeWindowLearning(learning, key, "the ECARX interception") }
                return true
            }
            override fun onKeyReleased(keyCode: Int): Boolean = false
        }, "settings")
    }

    /** Hands the wheel keys back once nothing is being learnt; see [armEcarxSwKeyIntercept]. */
    internal fun CoPlayActivity.disarmEcarxSwKeyIntercept() {
        ecarxSwKeyHandle?.release()
        ecarxSwKeyHandle = null
    }

    /** Guidance output and initial instrument-map visibility are independent choices. */
    internal fun CoPlayActivity.ecarxNavigationOutputs(card: LinearLayout) {
        toggle(card, getString(R.string.ecarx_navigation_on_instrument_cluster),
            getString(R.string.ecarx_navigation_on_instrument_cluster_description),
            EcarxOutputSettings.enabled(this)) {
            EcarxOutputSettings.setEnabled(this, it)
            NavigationOutputs.ecarxChanged()
        }
        val modes = EcarxOutputSettings.MapMode.entries
        segments(card, getString(R.string.settings_cluster_map_mode), listOf(
            getString(R.string.settings_cluster_map_off), getString(R.string.settings_cluster_map_guidance),
            getString(R.string.settings_cluster_map_always),
        ), EcarxOutputSettings.mapMode(this).ordinal) { index ->
            EcarxOutputSettings.setMapMode(this, modes[index])
            NavigationOutputs.mapModeChanged()
        }
        toggle(card, getString(R.string.settings_ecarx_arrival_strip),
            getString(R.string.settings_ecarx_arrival_strip_description),
            EcarxOutputSettings.arrivalStrip(this)) {
            EcarxOutputSettings.setArrivalStrip(this, it)
        }
        toggle(card, getString(R.string.center_map_follows_dashboard),
            getString(R.string.center_map_follows_dashboard_description),
            AirPlayPersistence.loadCenterMapOverlay(this) && AirPlayPersistence.loadCenterMapFollowsDashboard(this)) { on ->
            AirPlayPersistence.saveCenterMapOverlay(this, on)
            AirPlayPersistence.saveCenterMapFollowsDashboard(this, on)
            if (on) {
                if (!CenterMapOverlay.permitted(this)) openOverlayPermission()
                CenterMapOverlay.scheduleShow()
            } else CenterMapOverlay.hide()
        }

    }

    internal fun CoPlayActivity.openClusterSafeAreaEditor(setting: Button) {
        clusterSafeAreaDialog?.dismiss()
        val saved = AirPlayPersistence.loadClusterSafeAreaRect(this)
        val insets = CarPlayClusterDisplay.ECARX_SAFE_AREA
        val defaultRect = SafeAreaRect(insets.left, insets.top, 1920 - insets.right, 720 - insets.bottom)
        var useDefault = saved == null
        val editor = SafeAreaEditorView(this, palette).apply {
            setBackgroundColor(SURFACE)
            setRect(saved ?: defaultRect, 1920, 720)
            onRectChanged = { useDefault = false }
        }
        val dialog = appDialog().apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val panel = column().apply {
            setPadding(dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP),
                dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP), dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP))
            setBackgroundColor(SURFACE)
        }
        panel.addView(label(getString(R.string.settings_ecarx_cluster_safe_area), 20, TEXT, true))
        panel.addView(label(getString(R.string.settings_ecarx_cluster_safe_area_description), 14, MUTED),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(CoPlayActivity.NOTE_ATTACH_GAP_DP) })
        // Letterbox the editor inside the available space so resizing never stretches the 8:3 panel.
        val preview = object : FrameLayout(this) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                val width = minOf(measuredWidth, measuredHeight * 1920 / 720)
                editor.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(width * 720 / 1920, View.MeasureSpec.EXACTLY))
            }
        }.apply {
            addView(editor, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        }
        panel.addView(preview, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            topMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
            bottomMargin = dp(CoPlayActivity.SETTINGS_BLOCK_GAP_DP)
        })
        panel.addView(button(getString(R.string.reset), false) {
            useDefault = true
            editor.setRect(defaultRect, 1920, 720)
        }, LinearLayout.LayoutParams(-1, -2))
        val actions = row()
        actions.addView(button(getString(R.string.cancel), false) { dialog.dismiss() },
            LinearLayout.LayoutParams(0, -1, 1f))
        actions.addView(button(getString(R.string.save), true) {
            val rect = editor.currentRectForSource() ?: return@button
            if (useDefault) AirPlayPersistence.clearClusterSafeAreaRect(this)
            else AirPlayPersistence.saveClusterSafeAreaRect(this, rect)
            setting.text = getString(R.string.settings_ecarx_cluster_safe_area) + VALUE_SEPARATOR +
                getString(if (useDefault) R.string.settings_ecarx_cluster_safe_area_default
                    else R.string.settings_ecarx_cluster_safe_area_custom)
            dialog.dismiss()
            markReconnectNeeded()
        }, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(CoPlayActivity.CONTROL_GAP_DP) })
        panel.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(CoPlayActivity.CONTROL_GAP_DP) })
        dialog.setContentView(panel, ViewGroup.LayoutParams(-1, -1))
        clusterSafeAreaDialog = dialog
        dialog.setOnDismissListener {
            editor.onRectChanged = null
            if (clusterSafeAreaDialog === dialog) clusterSafeAreaDialog = null
        }
        dialog.show()
        // Compact windows need the full area for large translated text, the editor and its actions.
        val metrics = resources.displayMetrics
        dialog.window?.setLayout(
            if (isCompactLayout) metrics.widthPixels else (metrics.widthPixels * 0.9f).toInt(),
            if (isCompactLayout) metrics.heightPixels else (metrics.heightPixels * 0.85f).toInt())
    }
