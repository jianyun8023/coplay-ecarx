package run.jianyun.coplay.network

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TetheringInterface
import android.net.TetheringManager
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.Closeable
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.Collections

internal class ManualHotspotInterfaces(
    private val context: Context,
    private val onDiagnostic: (String) -> Unit = {},
    private val configuredInterface: String? = null,
) : Closeable {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val publicTethering = if (Build.VERSION.SDK_INT >= 36) PublicTethering(context) else null
    private var lastLegacyDiagnostic: String? = null
    private var lastOwnershipDiagnostic: String? = null

    fun sample(): HotspotNetworkSnapshot {
        val before = runCatching { connectivity?.activeNetwork }
        val upstreams = runCatching {
            checkNotNull(connectivity)
            connectivity.allNetworks.mapNotNull { network ->
                val caps = checkNotNull(connectivity.getNetworkCapabilities(network))
                val links = checkNotNull(connectivity.getLinkProperties(network))
                links.interfaceName?.takeIf { caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }
            }.toSet()
        }.getOrNull()
        val defaultName = runCatching {
            before.getOrNull()?.let { connectivity?.getLinkProperties(it)?.interfaceName }
        }.getOrNull()
        val interfaces = runCatching {
            Collections.list(NetworkInterface.getNetworkInterfaces()).mapNotNull { iface ->
                runCatching {
                    if (iface.isLoopback) null else HotspotInterfaceSnapshot(
                        iface.name, iface.index, iface.isUp, Collections.list(iface.inetAddresses),
                        wirelessInterfaceName(iface.name) || File("/sys/class/net/${iface.name}/wireless").isDirectory,
                    )
                }.getOrNull()
            }
        }.getOrDefault(emptyList())
        val apEnabled = CarHotspotStatus.isEnabled(context)
        val ap = apInterfaces(
            observed = publicTethering?.interfaces ?: legacyApInterfaces(),
            interfaces = interfaces,
            apEnabled = apEnabled,
            upstreams = upstreams,
            defaultInterface = defaultName,
        )
        val after = runCatching { connectivity?.activeNetwork }
        return HotspotNetworkSnapshot(
            interfaces, ap, upstreams, defaultName,
            consistent = before.isSuccess && after.isSuccess && before.getOrNull() == after.getOrNull(),
            apEnabled = apEnabled,
        )
    }

    private fun apInterfaces(
        observed: Set<String>?,
        interfaces: List<HotspotInterfaceSnapshot>,
        apEnabled: Boolean?,
        upstreams: Set<String>?,
        defaultInterface: String?,
    ): Set<String>? {
        val explicit = configuredInterface?.trim()?.takeIf { it.isNotEmpty() }
        val owned = when {
            explicit != null -> (observed ?: emptySet()) + explicit
            apEnabled == true && observed?.isEmpty() == true -> {
                val discovered = hotspotCarrierCandidates(interfaces, upstreams.orEmpty(), defaultInterface)
                if (discovered.isEmpty()) observed else discovered
            }
            else -> observed
        }
        val diagnostic = "manual hotspot interface override=${explicit ?: "none"} " +
            "observedAp=${observed ?: "unobservable"} selectedAp=$owned"
        if (diagnostic != lastOwnershipDiagnostic) {
            lastOwnershipDiagnostic = diagnostic
            onDiagnostic(diagnostic)
        }
        return owned
    }

    private fun hotspotCarrierCandidates(
        interfaces: List<HotspotInterfaceSnapshot>,
        upstreams: Set<String>,
        defaultInterface: String?,
    ): Set<String> = inferHotspotCarrierCandidates(
        interfaces, upstreams, defaultInterface, EXCLUDED_INTERFACES, DEFAULT_CAR_HOTSPOT_INTERFACE,
    )

    @SuppressLint("PrivateApi")
    private fun legacyApInterfaces(): Set<String>? = runCatching {
        val manager = checkNotNull(connectivity)
        val tethered = ConnectivityManager::class.java.getMethod("getTetheredIfaces")
            .invoke(manager) as Array<*>
        val regexes = ConnectivityManager::class.java.getMethod("getTetherableWifiRegexs")
            .invoke(manager) as Array<*>
        val names = tethered.filterIsInstance<String>()
        val patterns = regexes.filterIsInstance<String>()
        val ap = legacyHotspotInterfaces(names, patterns)
        val diagnostic = "legacy hotspot ownership=${if (ap == null) "unobservable" else "observed"} " +
            "tethered=$names wifiRegexes=$patterns matched=$ap"
        if (diagnostic != lastLegacyDiagnostic) {
            lastLegacyDiagnostic = diagnostic
            onDiagnostic(diagnostic)
        }
        ap
    }.getOrNull()

    override fun close() { publicTethering?.close() }

    companion object {
        const val DEFAULT_CAR_HOTSPOT_INTERFACE = "eth0.3"

        internal val EXCLUDED_INTERFACES = setOf("dummy0", "sit0", "bond0", "ip6tnl0", "tunl0", "rmnet0")
    }

    @RequiresApi(36)
    private class PublicTethering(context: Context) : Closeable {
        @Volatile var interfaces: Set<String>? = null
            private set
        private val manager = context.getSystemService(TetheringManager::class.java)
        private val callback = object : TetheringManager.TetheringEventCallback {
            override fun onTetheredInterfacesChanged(interfaces: Set<TetheringInterface>) {
                this@PublicTethering.interfaces = interfaces.filter { it.type == TetheringManager.TETHERING_WIFI }
                    .map { it.getInterface() }.toSet()
            }
        }
        private val registered = runCatching {
            checkNotNull(manager).registerTetheringEventCallback(context.mainExecutor, callback)
        }.isSuccess

        override fun close() {
            if (registered) runCatching { manager?.unregisterTetheringEventCallback(callback) }
        }
    }
}

internal fun publishesHotspotAddress(address: java.net.InetAddress): Boolean = when (address) {
    is Inet4Address -> publishesHotspotIpv4(address)
    is Inet6Address -> address.isLinkLocalAddress
    else -> false
}

internal fun publishesHotspotIpv4(address: java.net.InetAddress): Boolean =
    address is Inet4Address && !address.isLoopbackAddress && !address.isAnyLocalAddress &&
        !address.isLinkLocalAddress && !address.isMulticastAddress

internal fun inferHotspotCarrierCandidates(
    interfaces: List<HotspotInterfaceSnapshot>,
    upstreams: Set<String>,
    defaultInterface: String?,
    excludedInterfaces: Set<String>,
    preferredInterface: String,
): Set<String> {
    val eligible = interfaces.filter { iface ->
        iface.up && iface.index > 0 && !iface.wireless &&
            iface.name !in upstreams && iface.name != defaultInterface &&
            iface.name !in excludedInterfaces && !mobileDataInterfaceName(iface.name) &&
            iface.addresses.any(::publishesHotspotIpv4)
    }.map { it.name }
    if (eligible.isEmpty()) return emptySet()
    if (preferredInterface in eligible) return setOf(preferredInterface)
    return eligible.toSet()
}

internal fun legacyHotspotInterfaces(tethered: List<String>, wifiRegexes: List<String>): Set<String>? {
    if (wifiRegexes.isEmpty()) return null
    val patterns = wifiRegexes.map(::Regex)
    val matched = tethered.filter { name -> patterns.any { it.matches(name) } }.toSet()
    return matched.takeUnless { tethered.isNotEmpty() && it.isEmpty() }
}

internal fun mobileDataInterfaceName(name: String): Boolean =
    name.startsWith("rmnet") || name.startsWith("r_rmnet") || name.startsWith("ccmni")

internal fun wirelessInterfaceName(name: String): Boolean =
    name.startsWith("wlan") || name.startsWith("swlan") || name.startsWith("ap") ||
        name.contains("softap", ignoreCase = true) || name.startsWith("wifi") || name.startsWith("p2p")
