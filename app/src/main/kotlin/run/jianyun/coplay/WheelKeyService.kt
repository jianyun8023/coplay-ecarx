package run.jianyun.coplay

import run.jianyun.coplay.storage.PreferenceFiles

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import run.jianyun.coplay.vehicle.WheelInputPolicy
import run.jianyun.coplay.vehicle.WheelSiriState
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean
import run.jianyun.coplay.telecom.PhoneAudioRoute
import run.jianyun.coplay.airplay.AirPlayKnobState
import run.jianyun.coplay.airplay.CarPlayMediaButton
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.media.NavigationPlayback
import run.jianyun.coplay.telecom.PhoneAudioRouteSettings

class WheelKeyService : AccessibilityService() {
    private val hySiriKeys = HySiriKeys()
    private val keys = WheelZoomKeys()
    private val navigationKeys = NavigationWheelKeyPolicy()
    private val joystick = WheelJoystick()
    private val siriKey = WheelSiriKey()
    internal var sendMedia: (Int) -> Boolean = { index ->
        (CarPlayBackgroundSession.snapshot()?.controller?.sendMediaButton(index) == true).also {
            MediaPowerDiagnostics.note("Media command source=wheel-service index=$index sent=$it")
        }
    }
    private val handler = Handler(Looper.getMainLooper())
    private var doubleSiriFirstPressWasInCall = false
    private var pendingDoubleSiri: PendingServiceSiriDoublePress? = null
    private var delayedDoubleSiri: PendingServiceSiriDoublePress? = null
    private val requestDelayedSiri = Runnable {
        val pending = delayedDoubleSiri
        delayedDoubleSiri = null
        if (running !== this || pending == null || !CarPlayMediaSession.shouldHandleSiriKey(this) || session() !== pending.session ||
            !WheelZoomSettings.siriDoublePress(this) ||
            !WheelZoomSettings.isSiriKey(this, pending.assignedKey) || inCall(this)) return@Runnable
        note("Siri double key sent=${requestSiri()} intervalMs=${pending.intervalMillis} " +
            "delayMs=${pending.triggerDelayMillis}")
    }
    private var learning: WheelZoomSettings.Role? = null
    private var learnt: ((WheelZoomSettings.Role, WheelKey) -> Unit)? = null
    private var learningCancelled: (() -> Unit)? = null
    private var learningRefused: ((WheelZoomSettings.Role) -> Unit)? = null
    private val endLearning = Runnable { clearLearning() }
    private val endTimedMode = Runnable {
        refreshEligibility()
        if (keys.timeOut() && eligibleRoute() != null) announce(zoomOn = false)
    }
    internal var navigationPlayback: () -> run.jianyun.coplay.media.NavigationPlaybackSnapshot = { NavigationPlayback.snapshot() }
    internal var mapRoute: () -> Any? = { CarPlayBackgroundSession.snapshot()?.controller?.dashboardMapRoute() }
    internal var session: () -> Any? = { CarPlayBackgroundSession.snapshot()?.controller?.activeAirPlaySessionToken() }
    internal var knob: (AirPlayKnobState) -> Boolean = { CarPlayBackgroundSession.snapshot()?.controller?.sendKnob(it) == true }
    internal var routeActive: () -> Boolean = { CarPlayGlance.snapshot().maneuverType != null }
    internal var requestSiri: () -> Boolean = { CarPlayBackgroundSession.snapshot()?.controller?.requestSiri() == true }

    private val joystickIdle = Runnable { if (joystick.end()) joystickEnded() }
    private var routeSeen = false
    private val watchRoute = object : Runnable {
        override fun run() {
            if (!joystick.on) return
            val route = routeActive()
            if (route && !routeSeen) {
                if (joystick.end()) joystickEnded()
                return
            }
            routeSeen = route
            handler.postDelayed(this, ROUTE_CHECK_MILLIS)
        }
    }
    private val pollEligibility = object : Runnable {
        override fun run() {
            if (running !== this@WheelKeyService) return
            refreshEligibility()
            handler.postDelayed(this, ELIGIBILITY_POLL_MILLIS)
        }
    }

    override fun onServiceConnected() {
        lastObservedDoubleSiriEvent = null
        running = this
        NavigationWheelSettings.recordAuthorization(this)
        PhoneAudioRoute.attach(this)
        refreshEligibility()
        handler.removeCallbacks(pollEligibility)
        handler.postDelayed(pollEligibility, ELIGIBILITY_POLL_MILLIS)
        WheelKeyLog.bound()
        note("wheel key service connected")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (running === this) {
            running = null
            lastObservedDoubleSiriEvent = null
            note("wheel key service unbound")
        }
        clearLearning()
        keys.updateEligibility(null)
        joystick.end()
        stopJoystickTimers()
        handler.removeCallbacks(pollEligibility)
        handler.removeCallbacks(endTimedMode)
        clearDoubleSiri()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (running === this) {
            running = null
            lastObservedDoubleSiriEvent = null
            note("wheel key service destroyed")
        }
        clearLearning()
        keys.timeOut()
        joystick.end()
        clearDoubleSiri()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() { settingsChanged() }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        lastObservedDoubleSiriEvent = null
        val kept = handleKey(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) recordPress(event, kept)
        return kept
    }

    private fun recordPress(event: KeyEvent, kept: Boolean) {
        if (!AirPlayPersistence.loadDebugLogsEnabled(this)) return
        runCatching {
            val text = WheelKeyLog.writesText(event.keyCode) || runCatching { event.isPrintingKey }.getOrDefault(true)
            val detail = when {
                text -> null
                navigationKeys.owns(event.keyCode, event.deviceId, event.downTime) -> "navigation volume"
                !kept && NavigationWheelKeyPolicy.volumeStep(event.keyCode) != null -> navigationGate().let {
                    "navigation volume not used: ${it.closedBy ?: "stream ${it.stream} did not take the change"}"
                }
                else -> null
            }
            WheelKeyLog.press(event.keyCode, event.scanCode, event.deviceId, kept, detail, text)
        }
    }

    private fun handleKey(event: KeyEvent): Boolean {
        CarPlayMediaSession.handleHySiriKey(event, hySiriKeys)?.let { return it }
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return false
        if (learning == null &&
            (CarPlayMediaButton.opensSiri(event.keyCode) || WheelZoomSettings.isSiriKey(this, WheelKey.of(event))) &&
            !CarPlayMediaSession.shouldHandleSiriKey(this)) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        val physicalKey = PhysicalWheelKey(event.deviceId, event.keyCode, event.scanCode)
        if (keys.hasConsumedPress(physicalKey)) {
            refreshEligibility()
            val calling = inCall(this)
            if (calling) clearLearning()
            keys.onKey(null, down, event.repeatCount == 0, eligibleRoute() != null, calling,
                physicalKey = physicalKey)
            rearmTimedMode()
            return true
        }
        if (navigationKeys.owns(event.keyCode, event.deviceId, event.downTime)) return navigationKey(event)
        val key = WheelKey.of(event)
        val voiceBroadcast = CarPlayMediaButton.opensSiri(event.keyCode) && CarPlayMediaSession.ecarxVoiceKeyActive()
        if (learning == null && !WheelZoomSettings.isSiriKey(this, key) &&
            voiceBroadcast) return false
        refreshEligibility()
        val calling = inCall(this)
        if (calling) clearLearning()
        val enabled = WheelZoomSettings.enabled(this)
        val role = when {
            WheelZoomSettings.isSiriKey(this, key) -> WheelZoomSettings.Role.SIRI
            WheelZoomSettings.isMediaPlayPauseKey(this, key) -> WheelZoomSettings.Role.MEDIA_PLAY_PAUSE
            WheelZoomSettings.anyEnabled(this) -> WheelZoomSettings.roleOf(this, key)
            else -> null
        }
        if (learning == null && !CarPlayMediaSession.managesVehicleKeys() &&
            role == WheelZoomSettings.Role.MEDIA_PLAY_PAUSE) return false
        if (learning == null && role == WheelZoomSettings.Role.MEDIA_PLAY_PAUSE &&
            CarPlayMediaButton.forKeyCode(event.keyCode) != null && CarPlayMediaSession.isMediaCenterActive()) return true
        val activeSession = session()
        if (role == WheelZoomSettings.Role.SIRI && WheelZoomSettings.siriDoublePress(this) &&
            activeSession == null) {
            clearDoubleSiri()
        }
        if (role == WheelZoomSettings.Role.SIRI && WheelZoomSettings.siriDoublePress(this) &&
            learning == null && activeSession != null && !voiceBroadcast) {
            lastObservedDoubleSiriEvent = WheelKeyEventFingerprint.of(event)
            if (down && event.repeatCount == 0 && pendingDoubleSiri?.physicalKey == physicalKey) {
                pendingDoubleSiri = null
            }
            val intervalMillis = WheelZoomSettings.siriDoublePressIntervalMillis(this)
            val doubleAction = if (down && event.repeatCount == 0) {
                siriKey.onDoublePress(event.eventTime, intervalMillis.toLong())
            } else null
            if (doubleAction == WheelSiriKey.DoublePressAction.FIRST) {
                doubleSiriFirstPressWasInCall = calling
            }
            val confirmedPair = doubleAction == WheelSiriKey.DoublePressAction.CONFIRMED
            val confirmed = confirmedPair && !doubleSiriFirstPressWasInCall
            if (confirmedPair) doubleSiriFirstPressWasInCall = false
            if (confirmed) {
                pendingDoubleSiri = PendingServiceSiriDoublePress(
                    physicalKey,
                    key,
                    activeSession,
                    event.eventTime,
                    intervalMillis,
                    WheelZoomSettings.siriTriggerDelayMillis(this),
                )
            }
            val matchingRelease = pendingDoubleSiri?.takeIf { !down && it.physicalKey == physicalKey }
            val release = matchingRelease?.takeIf {
                event.eventTime - it.confirmedAtMillis in 0L..WheelSiriKey.MAX_SECOND_PRESS_MILLIS
            }
            if (matchingRelease != null) pendingDoubleSiri = null
            if (release != null) {
                delayedDoubleSiri = release
                handler.removeCallbacks(requestDelayedSiri)
                handler.postDelayed(requestDelayedSiri, release.triggerDelayMillis.toLong())
            }
            return !calling
        }
        val controller = CarPlayBackgroundSession.snapshot()?.controller
        val action = keys.onKey(
            role = role.takeIf { enabled },
            down = down,
            firstPress = event.repeatCount == 0,
            mapShown = eligibleRoute() != null,
            inCall = calling,
            physicalKey = physicalKey,
            onFirstPress = {
                learning?.let { role ->
                    if (role == WheelZoomSettings.Role.MEDIA_PLAY_PAUSE &&
                        CarPlayRemoteKeys.isProtectedNavigationKey(event.keyCode)) {
                        note("Wheel media key not assigned: navigation key ${event.keyCode} is reserved")
                        Toast.makeText(this, R.string.wheel_media_navigation_reserved, Toast.LENGTH_SHORT).show()
                        return@let WheelZoomKeys.Action.CONSUME
                    }
                    val done = learnt
                    val refused = learningRefused
                    clearLearning(notify = false)
                    val taken = WheelZoomSettings.conflict(this, role, key)
                    if (taken != null) {
                        note("$role key $key refused: it is the $taken key")
                        refused?.invoke(taken)
                    } else {
                        WheelZoomSettings.assign(this, role, key)
                        note("$role key is now $key")
                        done?.invoke(role, key)
                    }
                    WheelZoomKeys.Action.CONSUME
                } ?: mediaPress(role, calling) ?: siriPress(role, calling, event.eventTime, voiceBroadcast) ?: joystickPress(role, calling)
            },
        )
        when (action) {
            WheelZoomKeys.Action.PASS -> return navigationKey(event)
            WheelZoomKeys.Action.CONSUME -> Unit
            WheelZoomKeys.Action.MODE_ON -> announce(zoomOn = true)
            WheelZoomKeys.Action.MODE_OFF -> announce(zoomOn = false)
            WheelZoomKeys.Action.ZOOM_IN, WheelZoomKeys.Action.ZOOM_OUT ->
                controller?.zoomDashboardMap(zoomIn = action == WheelZoomKeys.Action.ZOOM_IN)
        }
        rearmTimedMode()
        return true
    }

    private fun navigationKey(event: KeyEvent): Boolean = navigationKeys.onKey(
        event.action, event.keyCode, event.deviceId, event.downTime, event.repeatCount,
        eligible = navigationStream() != null,
    ) { delta -> adjustNavigation(delta) }

    private fun navigationStream(): Int? = navigationGate().stream

    private class NavigationGate(val closedBy: String?, val stream: Int? = null)

    private fun navigationGate(): NavigationGate {
        if (!NavigationWheelSettings.enabled(this)) return NavigationGate("its setting is off")
        if (running !== this) return NavigationGate("the service is not bound")
        if (inCall(this)) return NavigationGate("a call is active")
        if (session() == null) return NavigationGate("no CarPlay session")
        val playback = navigationPlayback()
        if (!playback.active) return NavigationGate("no guidance is speaking")
        if (playback.priorityVoiceActive) return NavigationGate("Siri or a call is speaking")
        val stream = playback.legacyStreamType?.takeIf { it in 1..20 && it != AudioManager.STREAM_MUSIC }
            ?: return NavigationGate("navigation audio stream ${playback.legacyStreamType ?: "automatic"} has no volume of its own")
        return NavigationGate(null, stream)
    }

    private fun adjustNavigation(delta: Int): Boolean {
        val stream = navigationStream() ?: return false
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            val minimum = navigationWheelMinimum(stream, android.os.Build.VERSION.SDK_INT) {
                if (android.os.Build.VERSION.SDK_INT >= 28) audio.getStreamMinVolume(it) else 0
            }
            val current = audio.getStreamVolume(stream)
            val maximum = audio.getStreamMaxVolume(stream)
            val target = navigationWheelTarget(current, minimum, maximum, delta) ?: return false
            if (navigationStream() != stream) return false
            audio.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
            audio.getStreamVolume(stream) == target
        } catch (error: Exception) {
            Log.w(TAG, "navigation volume unavailable for stream $stream", error)
            WheelKeyLog.note("navigation volume unavailable for stream $stream: ${error.javaClass.simpleName}")
            false
        }
    }

    private fun eligibleRoute(): Any? = if (WheelZoomSettings.enabled(this)) mapRoute() else null

    private fun refreshEligibility() {
        val joystickAllowed = WheelZoomSettings.joystick(this)
        if (!WheelZoomSettings.anyEnabled(this)) clearLearning()
        if (keys.updateEligibility(eligibleRoute())) handler.removeCallbacks(endTimedMode)
        if (joystick.updateSession(session()) or (!joystickAllowed && joystick.end())) stopJoystickTimers()
    }

    private fun siriPress(role: WheelZoomSettings.Role?, calling: Boolean, eventTime: Long, voiceBroadcast: Boolean): WheelZoomKeys.Action? {
        if (role != WheelZoomSettings.Role.SIRI || calling || session() == null) return null
        if (!voiceBroadcast && siriKey.opens(eventTime)) note("Siri key sent=${requestSiri()}")
        return WheelZoomKeys.Action.CONSUME
    }

    private fun mediaPress(role: WheelZoomSettings.Role?, calling: Boolean): WheelZoomKeys.Action? {
        if (role != WheelZoomSettings.Role.MEDIA_PLAY_PAUSE || calling || session() == null) return null
        note("Remapped wheel media play/pause sent=${sendMedia(CarPlayMediaButton.PLAY_PAUSE)}")
        return WheelZoomKeys.Action.CONSUME
    }

    private fun joystickPress(role: WheelZoomSettings.Role?, calling: Boolean): WheelZoomKeys.Action? {
        if (!WheelZoomSettings.joystick(this)) return null
        when (val move = joystick.onKey(role, session = session() != null, inCall = calling)) {
            WheelJoystick.Action.PASS -> return null
            WheelJoystick.Action.ON -> {
                if (keys.timeOut()) handler.removeCallbacks(endTimedMode)
                announceJoystick(on = true)
                armJoystickTimers()
            }
            WheelJoystick.Action.OFF -> joystickEnded()
            else -> {
                knob(knobState(move))
                if (WheelZoomSettings.joystickAutoOff(this)) armJoystickIdle()
            }
        }
        return WheelZoomKeys.Action.CONSUME
    }

    private fun knobState(move: WheelJoystick.Action): AirPlayKnobState = when (move) {
        WheelJoystick.Action.PREVIOUS -> AirPlayKnobState(wheel = -1)
        WheelJoystick.Action.NEXT -> AirPlayKnobState(wheel = 1)
        WheelJoystick.Action.SELECT -> AirPlayKnobState(select = true)
        else -> AirPlayKnobState(back = true)
    }

    private fun joystickEnded() {
        stopJoystickTimers()
        announceJoystick(on = false)
    }

    private fun armJoystickTimers() {
        stopJoystickTimers()
        if (!joystick.on || !WheelZoomSettings.joystickAutoOff(this)) return
        armJoystickIdle()
        routeSeen = routeActive()
        handler.postDelayed(watchRoute, ROUTE_CHECK_MILLIS)
    }

    private fun armJoystickIdle() {
        handler.removeCallbacks(joystickIdle)
        handler.postDelayed(joystickIdle, WheelZoomSettings.JOYSTICK_IDLE_MILLIS)
    }

    private fun stopJoystickTimers() {
        handler.removeCallbacks(joystickIdle)
        handler.removeCallbacks(watchRoute)
    }

    private fun announceJoystick(on: Boolean) {
        note("joystick ${if (on) "on" else "off"}")
        val text = getString(if (on) R.string.wheel_joystick_on else R.string.wheel_joystick_off)
        handler.post {
            if (on) Toast.makeText(this, "$text\n${getString(R.string.wheel_joystick_hint)}", Toast.LENGTH_LONG).show()
            else Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearLearning(notify: Boolean = true) {
        val cancelled = learningCancelled.takeIf { learning != null && notify }
        learning = null
        learnt = null
        learningCancelled = null
        learningRefused = null
        handler.removeCallbacks(endLearning)
        cancelled?.invoke()
    }

    private fun settingsChanged() {
        clearLearning()
        keys.timeOut()
        handler.removeCallbacks(endTimedMode)
        clearDoubleSiri()
        refreshEligibility()
        armJoystickTimers()
    }

    private fun clearDoubleSiri() {
        handler.removeCallbacks(requestDelayedSiri)
        pendingDoubleSiri = null
        delayedDoubleSiri = null
        doubleSiriFirstPressWasInCall = false
        siriKey.reset()
    }

    private fun rearmTimedMode() {
        handler.removeCallbacks(endTimedMode)
        if (keys.zoomMode && WheelZoomSettings.behaviour(this) == WheelZoomSettings.Behaviour.TIMED) {
            handler.postDelayed(endTimedMode, WheelZoomSettings.TIMED_MODE_MILLIS)
        }
    }

    private fun announce(zoomOn: Boolean) {
        note("zoom mode ${if (zoomOn) "on" else "off"}")
        handler.post {
            Toast.makeText(this, if (zoomOn) R.string.wheel_zoom_mode_on else R.string.wheel_zoom_mode_off, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        internal const val TAG = "CoPlay-WheelKeys"
        private const val ZOOM_NOTE_SOURCE = 6
        private const val ELIGIBILITY_POLL_MILLIS = 250L
        private const val ROUTE_CHECK_MILLIS = 1_000L
        internal const val LEARNING_TIMEOUT_MILLIS = 10_000L
        private const val RESTORE_GRACE_MILLIS = 4_000L
        private const val RESTORE_RETRY_MILLIS = 10_000L
        private const val RESTORE_ATTEMPTS = 6
        private const val RESTORE_PREFS = PreferenceFiles.RUNTIME
        @Volatile private var running: WheelKeyService? = null
        @Volatile private var lastObservedDoubleSiriEvent: WheelKeyEventFingerprint? = null
        private val restoring = AtomicBoolean(false)

        fun connected(): Boolean = running != null

        internal fun observedDoubleSiri(event: KeyEvent): Boolean =
            running != null && lastObservedDoubleSiriEvent == WheelKeyEventFingerprint.of(event)

        /** The next key pressed is assigned to [role]; [done] runs on the service's thread. */
        fun learn(role: WheelZoomSettings.Role, cancelled: () -> Unit = {}, refused: (WheelZoomSettings.Role) -> Unit = {},
            done: (WheelZoomSettings.Role, WheelKey) -> Unit): Boolean {
            val service = running ?: return false
            if (!WheelZoomSettings.anyEnabled(service)) return false
            service.clearLearning()
            service.learnt = done
            service.learningCancelled = cancelled
            service.learningRefused = refused
            service.learning = role
            service.handler.postDelayed(service.endLearning, LEARNING_TIMEOUT_MILLIS)
            return true
        }

        fun cancelLearning() { running?.onMain { clearLearning() } }

        fun isLearning(): Boolean = running?.learning != null

        fun settingsChanged() { running?.onMain { settingsChanged() } }

        fun enabledInSettings(context: Context): Boolean {
            val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            return component(context).flattenToString() in list.orEmpty().split(':')
        }

        fun enable(context: Context, recordAuthorization: Boolean = true): Boolean {
            val allowed = UsbPermissionSetup.enableAccessibility(context, component(context),
                rebind = { !connected() }, shouldContinue = { recordAuthorization || wanted(context) })
            if (allowed && recordAuthorization) NavigationWheelSettings.recordAuthorization(context)
            note("wheel key platform permission applied=$allowed")
            return allowed
        }

        internal fun needsRestore(context: Context): Boolean = !connected() && wanted(context)

        internal fun wanted(context: Context): Boolean = WheelZoomSettings.anyEnabled(context) ||
            NavigationWheelSettings.restoreAllowed(context) ||
            PhoneAudioRouteSettings.voipApps(context)

        fun restoreIfNeeded(context: Context) {
            val app = context.applicationContext
            if (!needsRestore(app)) return
            if (app.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) {
                note("wheel key restore requires WRITE_SECURE_SETTINGS from the vehicle platform")
                return
            }
            if (!restoring.compareAndSet(false, true)) return
            Thread({
                try {
                    restoreWithRetries(
                        needsRestore = { needsRestore(app) },
                        restore = { enable(app, recordAuthorization = false) },
                        sleep = Thread::sleep,
                    ) { attempt, access ->
                        Log.i(TAG, "wheel key service restore attempt=$attempt applied=$access bound=${connected()}")
                        WheelKeyLog.note("wheel key service restore attempt applied=$access bound=${connected()}")
                        recordRestore(app, attempt, access)
                    }
                } catch (error: Exception) {
                    Log.w(TAG, "wheel key service restore failed", error)
                    WheelKeyLog.note("wheel key service restore failed: ${error.javaClass.simpleName}")
                } finally {
                    restoring.set(false)
                }
            }, "coplay-wheel-keys-restore").start()
        }

        internal fun restoreWithRetries(
            needsRestore: () -> Boolean,
            restore: () -> Boolean,
            sleep: (Long) -> Unit,
            attempts: Int = RESTORE_ATTEMPTS,
            onAttempt: (Int, Boolean) -> Unit,
        ) {
            for (attempt in 1..attempts) {
                sleep(if (attempt == 1) RESTORE_GRACE_MILLIS else RESTORE_RETRY_MILLIS)
                if (!needsRestore()) return
                val access = restore()
                onAttempt(attempt, access)
            }
        }

        private fun recordRestore(context: Context, attempt: Int, access: Boolean) {
            context.getSharedPreferences(RESTORE_PREFS, Context.MODE_PRIVATE).edit()
                .putLong("at", System.currentTimeMillis())
                .putInt("attempt", attempt)
                .putString("result", access.toString())
                .apply()
        }

        fun report(context: Context): String {
            val prefs = context.getSharedPreferences(RESTORE_PREFS, Context.MODE_PRIVATE)
            val at = prefs.getLong("at", 0L)
            val last = if (at == 0L) "none" else
                "attempt=${prefs.getInt("attempt", 0)} applied=${prefs.getString("result", null)} " +
                    "ageMs=${System.currentTimeMillis() - at}"
            return "Wheel key service: wanted=${wanted(context)} allowedInSettings=${enabledInSettings(context)} " +
                "bound=${connected()} lastRestore=$last " +
                "siriDoublePress=${WheelZoomSettings.siriDoublePress(context)} " +
                "siriDoubleIntervalMs=${WheelZoomSettings.siriDoublePressIntervalMillis(context)} " +
                "siriTriggerDelayMs=${WheelZoomSettings.siriTriggerDelayMillis(context)}"
        }

        internal fun allowedServices(current: String?, ours: String): Pair<String?, String>? {
            val value = current?.trim() ?: return null
            val component = Regex("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+")
            if (!component.matches(ours)) return null
            val listed = value.takeUnless { it.isEmpty() || it == "null" }?.split(':').orEmpty()
            if (listed.any { !component.matches(it) }) return null
            val others = listed.filter { it != ours }
            val without = if (ours in listed) others.joinToString(":") else null
            return without to (others + ours).joinToString(":")
        }

        private fun component(context: Context) = ComponentName(context, WheelKeyService::class.java)
    }

    private fun onMain(action: WheelKeyService.() -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else handler.post { action() }
    }
}

private fun note(message: String) {
    Log.i(WheelKeyService.TAG, message)
    WheelKeyLog.note(message)
}

internal fun inCall(context: Context): Boolean =
    (context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.mode.let { it != null && it != AudioManager.MODE_NORMAL }

private data class PhysicalWheelKey(val device: Int, val code: Int, val scan: Int)

private data class PendingServiceSiriDoublePress(
    val physicalKey: PhysicalWheelKey,
    val assignedKey: WheelKey,
    val session: Any,
    val confirmedAtMillis: Long,
    val intervalMillis: Int,
    val triggerDelayMillis: Int,
)

private data class WheelKeyEventFingerprint(
    val device: Int,
    val code: Int,
    val scan: Int,
    val action: Int,
    val repeat: Int,
    val downTime: Long,
    val eventTime: Long,
) {
    companion object {
        fun of(event: KeyEvent) = WheelKeyEventFingerprint(
            event.deviceId,
            event.keyCode,
            event.scanCode,
            event.action,
            event.repeatCount,
            event.downTime,
            event.eventTime,
        )
    }
}

internal class WheelKeyPresses {
    private val consumed = mutableMapOf<Any, Long>()

    fun hasConsumedPress(key: Any): Boolean = WheelInputPolicy.consumed(consumed[key])

    fun filter(key: Any?, down: Boolean, firstPress: Boolean, decide: () -> WheelZoomKeys.Action): WheelZoomKeys.Action {
        key ?: return WheelZoomKeys.Action.PASS
        val token = if (down) consumed[key] else consumed.remove(key)
        return when (WheelInputPolicy.press(token, down, firstPress)) {
            WheelInputPolicy.PressDecision.PASS -> WheelZoomKeys.Action.PASS
            WheelInputPolicy.PressDecision.CONSUME -> WheelZoomKeys.Action.CONSUME
            WheelInputPolicy.PressDecision.DECIDE ->
                decide().also { consumed[key] = WheelInputPolicy.commit(it != WheelZoomKeys.Action.PASS) }
        }
    }
}

data class WheelKey(val code: Int, val scan: Int, val device: String) {
    override fun toString(): String = "$code/$scan"

    fun encode(): String = "$code|$scan|$device"

    companion object {
        fun of(event: KeyEvent): WheelKey = WheelKey(event.keyCode, event.scanCode,
            runCatching { InputDevice.getDevice(event.deviceId)?.name }.getOrNull() ?: "?")

        fun decode(text: String?): WheelKey? = text?.split('|', limit = 3)?.takeIf { it.size == 3 }?.let {
            WheelKey(it[0].toIntOrNull() ?: return null, it[1].toIntOrNull() ?: return null, it[2])
        }
    }
}

class WheelZoomKeys {
    enum class Action { PASS, CONSUME, MODE_ON, MODE_OFF, ZOOM_IN, ZOOM_OUT }

    var zoomMode = false
        private set
    private var route: Any? = null
    private val presses = WheelKeyPresses()

    internal fun hasConsumedPress(key: Any): Boolean = presses.hasConsumedPress(key)

    fun updateEligibility(route: Any?): Boolean {
        if (this.route == route) return false
        this.route = route
        return timeOut()
    }

    fun onKey(role: WheelZoomSettings.Role?, down: Boolean, firstPress: Boolean, mapShown: Boolean, inCall: Boolean,
        physicalKey: Any? = role, onFirstPress: (() -> Action?)? = null): Action {
        if (!mapShown) timeOut()
        return presses.filter(physicalKey, down, firstPress) {
            onFirstPress?.invoke() ?: decide(role, mapShown, inCall)
        }
    }

    private fun decide(role: WheelZoomSettings.Role?, mapShown: Boolean, inCall: Boolean): Action {
        if (role == null || !mapShown || inCall) return Action.PASS
        if (role == WheelZoomSettings.Role.MODE) {
            zoomMode = !zoomMode
            return if (zoomMode) Action.MODE_ON else Action.MODE_OFF
        }
        if (!zoomMode || (role != WheelZoomSettings.Role.ZOOM_IN && role != WheelZoomSettings.Role.ZOOM_OUT)) return Action.PASS
        return if (role == WheelZoomSettings.Role.ZOOM_IN) Action.ZOOM_IN else Action.ZOOM_OUT
    }

    fun timeOut(): Boolean {
        if (!zoomMode) return false
        zoomMode = false
        return true
    }
}

class WheelJoystick {
    enum class Action { PASS, ON, OFF, PREVIOUS, NEXT, SELECT, BACK }

    var on = false
        private set
    private var session: Any? = null

    fun updateSession(session: Any?): Boolean {
        if (this.session === session) return false
        this.session = session
        return end()
    }

    fun onKey(role: WheelZoomSettings.Role?, session: Boolean, inCall: Boolean): Action {
        if (role == null || inCall) return Action.PASS
        if (!session) {
            on = false
            return Action.PASS
        }
        if (role == WheelZoomSettings.Role.JOYSTICK) {
            on = !on
            return if (on) Action.ON else Action.OFF
        }
        if (!on) return Action.PASS
        return when (role) {
            WheelZoomSettings.Role.PREVIOUS, WheelZoomSettings.Role.ZOOM_IN -> Action.PREVIOUS
            WheelZoomSettings.Role.NEXT, WheelZoomSettings.Role.ZOOM_OUT -> Action.NEXT
            WheelZoomSettings.Role.SELECT -> Action.SELECT
            WheelZoomSettings.Role.MODE -> Action.BACK
            WheelZoomSettings.Role.JOYSTICK, WheelZoomSettings.Role.SIRI,
            WheelZoomSettings.Role.MEDIA_PLAY_PAUSE -> Action.PASS
        }
    }

    fun end(): Boolean {
        if (!on) return false
        on = false
        return true
    }
}

class WheelSiriKey {
    private val state = WheelSiriState()

    enum class DoublePressAction { FIRST, REPEAT, CONFIRMED }

    fun opens(eventTimeMillis: Long): Boolean = state.opens(eventTimeMillis)

    fun onDoublePress(eventTimeMillis: Long, maximumGapMillis: Long): DoublePressAction =
        DoublePressAction.entries[state.doublePress(eventTimeMillis, maximumGapMillis)]

    fun reset() { state.reset() }

    companion object {
        val REPEAT_GAP_MILLIS: Long get() = WheelInputPolicy.repeatGapMillis
        val MIN_DOUBLE_PRESS_GAP_MILLIS: Long get() = WheelInputPolicy.minDoublePressGapMillis
        const val MAX_SECOND_PRESS_MILLIS = 1_500L
    }
}

class VoiceKeyPair {
    private var carPlayKeyMillis: Long? = null
    private var genericKeyMillis: Long? = null

    fun allowCarPlayKey(nowMillis: Long): Boolean = take(nowMillis, genericKeyMillis) { carPlayKeyMillis = it }
    fun allowGenericKey(nowMillis: Long): Boolean = take(nowMillis, carPlayKeyMillis) { genericKeyMillis = it }

    private fun take(now: Long, other: Long?, record: (Long) -> Unit): Boolean {
        if (other != null && now - other in 0 until WINDOW_MILLIS) return false
        record(now)
        return true
    }

    companion object {
        const val WINDOW_MILLIS = 1_500L

        val shared = VoiceKeyPair()
    }
}

object WheelZoomSettings {
    private const val PREFS = PreferenceFiles.SETTINGS
    private const val KEY_ENABLED = "enabled"
    private const val KEY_BEHAVIOUR = "behaviour"
    private const val KEY_JOYSTICK = "joystick"
    private const val KEY_JOYSTICK_AUTO_OFF = "joystick_auto_off"
    private const val KEY_SIRI = "siri_key"
    private const val KEY_MEDIA_PLAY_PAUSE = "media_play_pause"
    private const val KEY_SIRI_DOUBLE_PRESS = "siri_double_press"
    private const val KEY_SIRI_DOUBLE_PRESS_INTERVAL = "siri_double_press_interval"
    private const val KEY_SIRI_TRIGGER_DELAY = "siri_trigger_delay"
    private const val LEARNED_KEYS = "learned-keys"
    const val TIMED_MODE_MILLIS = 5_000L
    const val JOYSTICK_IDLE_MILLIS = 15_000L
    val SIRI_DOUBLE_PRESS_INTERVALS = listOf(300, 400, 500, 600, 800, 1_000)
    val SIRI_TRIGGER_DELAYS = listOf(0, 100, 200, 300, 500, 800, 1_000, 1_500)
    const val DEFAULT_SIRI_DOUBLE_PRESS_INTERVAL_MILLIS = 600
    const val DEFAULT_SIRI_TRIGGER_DELAY_MILLIS = 300

    /**
     * No role carries a default key: the codes a wheel sends differ per head unit, so each role starts
     * unassigned and the driver learns it in the wheel-key settings. [WheelKey.of] reports the code and
     * scan code of the press, which is what the learner stores.
     */
    enum class Role(val defaultKey: WheelKey?) {
        MODE(null),
        ZOOM_IN(null),
        ZOOM_OUT(null),
        JOYSTICK(null),
        PREVIOUS(null),
        NEXT(null),
        SELECT(null),
        SIRI(null),
        MEDIA_PLAY_PAUSE(null),
    }

    /** The mode key switches zoom mode until pressed again, or turns it on for a few seconds. */
    enum class Behaviour { TOGGLE, TIMED }

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        WheelKeyService.settingsChanged()
    }

    fun behaviour(context: Context): Behaviour =
        Behaviour.entries.firstOrNull { it.name == prefs(context).getString(KEY_BEHAVIOUR, null) } ?: Behaviour.TOGGLE

    fun setBehaviour(context: Context, behaviour: Behaviour) {
        prefs(context).edit().putString(KEY_BEHAVIOUR, behaviour.name).apply()
        WheelKeyService.settingsChanged()
    }

    fun joystick(context: Context): Boolean = prefs(context).getBoolean(KEY_JOYSTICK, false)

    fun setJoystick(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_JOYSTICK, enabled).apply()
        WheelKeyService.settingsChanged()
    }

    fun joystickAutoOff(context: Context): Boolean = prefs(context).getBoolean(KEY_JOYSTICK_AUTO_OFF, true)

    fun setJoystickAutoOff(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_JOYSTICK_AUTO_OFF, enabled).apply()
        WheelKeyService.settingsChanged()
    }

    fun siriKey(context: Context): Boolean = prefs(context).getBoolean(KEY_SIRI, false)

    fun mediaPlayPause(context: Context): Boolean = prefs(context).getBoolean(KEY_MEDIA_PLAY_PAUSE, false)

    fun setMediaPlayPause(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MEDIA_PLAY_PAUSE, enabled).apply()
        WheelKeyService.settingsChanged()
    }

    fun setSiriKey(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SIRI, enabled).apply()
        WheelKeyService.settingsChanged()
    }

    fun siriDoublePress(context: Context): Boolean = prefs(context).getBoolean(KEY_SIRI_DOUBLE_PRESS, false)

    fun setSiriDoublePress(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SIRI_DOUBLE_PRESS, enabled).apply()
        WheelKeyService.settingsChanged()
    }

    fun siriDoublePressIntervalMillis(context: Context): Int =
        prefs(context).getInt(KEY_SIRI_DOUBLE_PRESS_INTERVAL, DEFAULT_SIRI_DOUBLE_PRESS_INTERVAL_MILLIS)
            .takeIf { it in SIRI_DOUBLE_PRESS_INTERVALS } ?: DEFAULT_SIRI_DOUBLE_PRESS_INTERVAL_MILLIS

    fun setSiriDoublePressIntervalMillis(context: Context, value: Int) {
        require(value in SIRI_DOUBLE_PRESS_INTERVALS)
        prefs(context).edit().putInt(KEY_SIRI_DOUBLE_PRESS_INTERVAL, value).apply()
        WheelKeyService.settingsChanged()
    }

    fun siriTriggerDelayMillis(context: Context): Int =
        prefs(context).getInt(KEY_SIRI_TRIGGER_DELAY, DEFAULT_SIRI_TRIGGER_DELAY_MILLIS)
            .takeIf { it in SIRI_TRIGGER_DELAYS } ?: DEFAULT_SIRI_TRIGGER_DELAY_MILLIS

    fun setSiriTriggerDelayMillis(context: Context, value: Int) {
        require(value in SIRI_TRIGGER_DELAYS)
        prefs(context).edit().putInt(KEY_SIRI_TRIGGER_DELAY, value).apply()
        WheelKeyService.settingsChanged()
    }

    fun anyEnabled(context: Context): Boolean =
        enabled(context) || joystick(context) || siriKey(context) || mediaPlayPause(context)

    fun isSiriKey(context: Context, key: WheelKey): Boolean = siriKey(context) && key(context, Role.SIRI) == key

    fun isSiriKeyCode(context: Context, keyCode: Int): Boolean =
        siriKey(context) && key(context, Role.SIRI)?.code == keyCode

    fun isMediaPlayPauseKey(context: Context, key: WheelKey): Boolean =
        mediaPlayPause(context) && !CarPlayRemoteKeys.isProtectedNavigationKey(key.code) &&
            key(context, Role.MEDIA_PLAY_PAUSE) == key

    fun conflict(context: Context, role: Role, key: WheelKey): Role? {
        val zoom = enabled(context)
        val joystick = joystick(context)
        val active = Role.entries.filter {
            when (it) {
                Role.SIRI -> siriKey(context)
                Role.MEDIA_PLAY_PAUSE -> mediaPlayPause(context)
                Role.MODE, Role.ZOOM_IN, Role.ZOOM_OUT -> zoom || joystick
                else -> joystick
            }
        }
        return active.firstOrNull { it != role &&
            (it == Role.SIRI || role == Role.SIRI ||
                it == Role.MEDIA_PLAY_PAUSE || role == Role.MEDIA_PLAY_PAUSE) && key(context, it) == key }
    }

    fun key(context: Context, role: Role): WheelKey? =
        WheelKey.decode(prefs(context).getString("key_${role.name}", null)) ?: role.defaultKey

    fun assign(context: Context, role: Role, key: WheelKey) {
        prefs(context).edit().putString("key_${role.name}", key.encode()).apply()
        WheelKeyService.settingsChanged()
    }

    fun roleOf(context: Context, key: WheelKey): Role? =
        Role.entries.firstOrNull { it != Role.SIRI && it != Role.MEDIA_PLAY_PAUSE && key(context, it) == key }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
