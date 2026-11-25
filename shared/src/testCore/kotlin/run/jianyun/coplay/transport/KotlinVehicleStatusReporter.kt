package run.jianyun.coplay.transport

import run.jianyun.coplay.iap2.wire.Iap2Frame
import kotlin.math.min

internal class KotlinIap2VehicleStatusReporter(
    private val provider: VehicleStatusProvider?,
    private val onProgress: (String) -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private var active = false
    private var lastSentNanos = 0L

    fun handle(frame: Iap2Frame, send: (Iap2Frame) -> Unit): Boolean = when (frame.messageId) {
        Iap2VehicleStatus.START_VEHICLE_STATUS_UPDATES -> {
            active = provider != null
            onProgress("iap2 rx=0xa100 start-vehicle-status provider=${provider != null}")
            if (active) sendNow(send)
            true
        }
        Iap2VehicleStatus.STOP_VEHICLE_STATUS_UPDATES -> {
            active = false
            onProgress("iap2 rx=0xa102 stop-vehicle-status")
            true
        }
        else -> false
    }

    fun tick(send: (Iap2Frame) -> Unit) {
        if (active && nanoTime() - lastSentNanos >= Iap2VehicleStatus.UPDATE_INTERVAL_MILLIS * 1_000_000) sendNow(send)
    }

    fun pollTimeout(remainingMillis: Long): Long =
        if (active) min(remainingMillis, Iap2VehicleStatus.UPDATE_INTERVAL_MILLIS) else remainingMillis

    private fun sendNow(send: (Iap2Frame) -> Unit) {
        val status = provider?.snapshot() ?: return
        send(Iap2VehicleStatus.update(status))
        lastSentNanos = nanoTime()
        onProgress("iap2 tx=0xa101 vehicle-status range=${status.rangeKm}km battery=${status.batteryPercent}% " +
            "warning=${status.rangeWarning}")
    }
}
