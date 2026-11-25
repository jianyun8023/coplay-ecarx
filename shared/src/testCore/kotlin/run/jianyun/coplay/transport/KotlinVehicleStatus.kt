@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package run.jianyun.coplay.transport

import run.jianyun.coplay.iap2.body.Iap2BodyBuilder
import run.jianyun.coplay.iap2.message.Iap2Messages
import run.jianyun.coplay.iap2.wire.Iap2Frame
import kotlin.math.roundToLong

internal object KotlinVehicleStatus {
    private const val ENGINE_TYPE_ELECTRIC = 2

    fun Iap2BodyBuilder.electricVehicleComponents(name: String, connectors: EvChargingConnectors) {
        group(20) {
            u16(0, 3)
            string(1, name)
            u8(2, ENGINE_TYPE_ELECTRIC)
            string(6, name)
            string(8, name)
            for (connector in connectors.wireValues) u8(11, connector)
        }
        group(21) {
            u16(0, 4)
            string(1, name)
            void(3)
            void(6)
            void(11)
            void(15)
            void(21)
            void(30)
        }
    }
    fun update(status: VehicleStatusSnapshot): Iap2Frame = Iap2Messages.buildRaw(Iap2VehicleStatus.VEHICLE_STATUS_UPDATE) {
        u16(3, status.rangeKm.coerceIn(0, 0xffff))
        bool(6, status.rangeWarning)
        u16(11, status.rangeKm.coerceIn(0, 0xffff))
        bool(15, status.rangeWarning)
        if (status.currentChargeWh != null || status.maxChargeWh != null) u32(21, 0L)
        status.currentChargeWh?.let { u32(22, it.coerceAtLeast(0)) }
        status.maxChargeWh?.let { u32(23, it.coerceAtLeast(0)) }
        u32(24, (status.batteryPercent.coerceIn(0.0, 100.0) * 1000).roundToLong())
        bool(25, status.charging)
        u16(30, status.maxRangeKm.coerceIn(0, 0xffff))
    }
}

internal fun Iap2VehicleStatus.kotlinUpdate(status: VehicleStatusSnapshot) = KotlinVehicleStatus.update(status)
