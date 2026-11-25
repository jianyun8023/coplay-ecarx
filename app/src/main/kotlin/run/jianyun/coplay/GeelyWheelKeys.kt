package run.jianyun.coplay

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.geely.lib.oneosapi.input.IInputListener
import com.geely.lib.oneosapi.input.IInputManager
import run.jianyun.coplay.airplay.CarPlayMediaButton
import run.jianyun.coplay.network.GeelyHeadUnit

internal object GeelyWheelKeys {
    private const val TAG = "CoPlay-GeelyWheel"
    private const val INPUT_PACKAGE = "com.geely.inputservice"
    private const val INPUT_CLASS = "com.geely.inputservice.InputService"

    private const val RETRY_MILLIS = 3_000L

    private val handler = Handler(Looper.getMainLooper())
    private var appContext: Context? = null
    private var bound = false
    private var manager: IInputManager? = null
    private var listener: IInputListener? = null

    @Synchronized
    fun start(context: Context) {
        if (!CarPlayMediaSession.managesVehicleKeys() && !CarPlayMediaSession.shouldHandleSiriKey(context)) {
            stop()
            return
        }
        if (!GeelyHeadUnit.detected) return
        appContext = context.applicationContext
        if (bound) return
        bindLocked()
    }

    @Synchronized
    fun stop() {
        listener?.let { registered ->
            val packageName = appContext?.packageName ?: return@let
            runCatching { manager?.unregisterListener(registered, packageName) }
        }
        listener = null
        manager = null
        handler.removeCallbacksAndMessages(null)
        val context = appContext
        if (bound && context != null) runCatching { context.unbindService(connection) }
        bound = false
        appContext = null
    }

    private fun bindLocked() {
        val context = appContext ?: return
        val intent = Intent().setComponent(ComponentName(INPUT_PACKAGE, INPUT_CLASS))
        bound = runCatching { context.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
            .getOrDefault(false)
        Log.i(TAG, "bind geely input service requested=$bound")
        WheelKeyLog.note("Geely input bind requested=$bound")
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val context = appContext ?: return
            if (!CarPlayMediaSession.managesVehicleKeys() && !CarPlayMediaSession.shouldHandleSiriKey(context)) {
                stop()
                return
            }
            val bluetoothAudio = AirPlayPersistence.loadCarBluetoothAudio(context)
            val codes = GeelyWheelKeyCodes.registeredCodes(bluetoothAudio, CarPlayMediaSession.managesVehicleKeys())
            val input = IInputManager.Stub.asInterface(service)
            val registered = object : IInputListener.Stub() {
                override fun onKeyCodeEvent(keyCode: Int, event: Int, softKeyFunction: Int) {}
                override fun onShortClick(keyCode: Int, softKeyFunction: Int) {
                    forward(keyCode)
                }
                override fun onHoldingPressStarted(keyCode: Int, softKeyFunction: Int) {}
                override fun onHoldingPressStopped(keyCode: Int, softKeyFunction: Int) {}
                override fun onLongPressTriggered(keyCode: Int, softKeyFunction: Int) {
                    Log.i(TAG, "long press key=$keyCode func=$softKeyFunction")
                    if (keyCode == GeelyWheelKeyCodes.KEY_VOICE_ASSIST) {
                        Log.i(TAG, "Siri queued=${CarPlayMediaSession.onExternalSiriKey()}")
                    }
                }
                override fun onDoubleClick(keyCode: Int, softKeyFunction: Int) {}
            }
            synchronized(this@GeelyWheelKeys) {
                manager = input
                listener = registered
            }
            runCatching {
                if (bluetoothAudio) {
                    Log.i(TAG, "car Bluetooth audio on: media keys pass to the head unit, only the Siri key is wired")
                }
                input.registerListener(registered, context.packageName, codes)
                codes
            }
                .onSuccess { Log.i(TAG, "registered for wheel key codes=${it.joinToString()}") }
                .onFailure { Log.w(TAG, "registerListener failed", it) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            val retry: Boolean
            synchronized(this@GeelyWheelKeys) {
                manager = null
                listener = null
                retry = appContext != null
            }
            if (retry) {
                handler.postDelayed({
                    synchronized(this@GeelyWheelKeys) {
                        if (appContext != null && manager == null) {
                            bound = false
                            bindLocked()
                        }
                    }
                }, RETRY_MILLIS)
            }
        }
    }

    private fun forward(keyCode: Int) {
        if (keyCode == GeelyWheelKeyCodes.KEY_VOICE_ASSIST) {
            Log.i(TAG, "short press Siri queued=${CarPlayMediaSession.onExternalSiriKey()}")
            return
        }
        val index = when (keyCode) {
            GeelyWheelKeyCodes.KEY_PLAY_PAUSE -> CarPlayMediaButton.PLAY_PAUSE
            GeelyWheelKeyCodes.KEY_NEXT -> CarPlayMediaButton.NEXT
            GeelyWheelKeyCodes.KEY_PREVIOUS -> CarPlayMediaButton.PREVIOUS
            else -> return
        }
        CarPlayMediaSession.onExternalMediaKey(index)
    }
}
