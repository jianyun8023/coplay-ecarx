package run.jianyun.coplay.network

internal object AddressFamilyFlipGate {

    fun mayFlip(phoneOnHotspot: Boolean, familyReachable: Boolean): Boolean =
        NativeHotspotAddress.flipGate(phoneOnHotspot, familyReachable) == 0

    fun withholdReason(phoneOnHotspot: Boolean, familyReachable: Boolean): String? = when (
        NativeHotspotAddress.flipGate(phoneOnHotspot, familyReachable)) {
        1 -> "no associated iPhone on the hotspot"
        2 -> "current address family not yet proven reachable"
        else -> null
    }
}
