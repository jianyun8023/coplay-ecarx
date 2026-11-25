package run.jianyun.coplay.transport

import run.jianyun.coplay.network.WirelessStartupException
import run.jianyun.coplay.network.WirelessStartupFailure
import java.io.IOException

object BluetoothRadioCheck {
    fun blocker(adapterPresent: Boolean, enabled: Boolean, pausedByCoPlay: Boolean): String? = when {
        !adapterPresent -> NO_ADAPTER
        !enabled && !pausedByCoPlay -> RADIO_OFF
        else -> null
    }

    fun blockerForState(adapterPresent: Boolean, state: Int?, pausedByCoPlay: Boolean): String? = when {
        !adapterPresent || state == null -> NO_ADAPTER
        (state == android.bluetooth.BluetoothAdapter.STATE_OFF ||
            state == android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF) && !pausedByCoPlay -> RADIO_OFF
        else -> null
    }

    fun failure(blocker: String): IOException =
        if (blocker == NO_ADAPTER) WirelessStartupException(WirelessStartupFailure.BLUETOOTH_UNUSABLE, blocker)
        else TransportFailure(TransportFailureKind.BLUETOOTH_OFF, blocker)

    const val NO_ADAPTER = "Bluetooth adapter is unavailable: Android on this head unit ${BluetoothLinkCheck.NO_SOCKETS_MARK}"

    const val RADIO_OFF_MARK = "Turn on Bluetooth"
    const val RADIO_OFF = "$RADIO_OFF_MARK in the head unit's settings, then reconnect"
}
