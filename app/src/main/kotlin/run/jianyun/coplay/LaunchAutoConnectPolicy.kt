package run.jianyun.coplay

import run.jianyun.coplay.orchestration.WirelessHotspotMode

internal object LaunchAutoConnectPolicy {
    const val LEGACY_DELAY_MILLIS = 5_000L
    private const val CAR_HOTSPOT_POLL_MILLIS = 200L

    enum class Plan { IMMEDIATE, WAIT_FOR_CAR_HOTSPOT, LEGACY_DELAY }

    fun plan(wireless: Boolean, mode: WirelessHotspotMode, appEnablesHotspot: Boolean): Plan = when {
        !wireless -> Plan.LEGACY_DELAY
        appEnablesHotspot -> Plan.IMMEDIATE
        mode == WirelessHotspotMode.EXISTING_WIFI -> Plan.IMMEDIATE
        mode == WirelessHotspotMode.MANUAL -> Plan.WAIT_FOR_CAR_HOTSPOT
        else -> Plan.LEGACY_DELAY
    }

    fun carHotspotDelayMillis(hotspotOn: Boolean?, elapsedMs: Long): Long {
        val remaining = (LEGACY_DELAY_MILLIS - elapsedMs.coerceAtLeast(0)).coerceAtLeast(0)
        return if (hotspotOn == true) 0L else minOf(CAR_HOTSPOT_POLL_MILLIS, remaining)
    }
}
