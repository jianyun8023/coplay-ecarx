package run.jianyun.coplay

import android.view.View
import android.widget.TextView
import run.jianyun.coplay.network.WirelessStartupFailure
import run.jianyun.coplay.orchestration.UsbPairingFailure
import run.jianyun.coplay.orchestration.CarPlayStatus
import run.jianyun.coplay.transport.ConnectionFailureCause
import run.jianyun.coplay.network.WirelessHotspotMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConnectionFailureGuidanceTest {
    @Test fun phoneTrustOutcomesNeverSuggestAndroidPermissions() {
        val messages = mapOf(
            UsbPairingFailure.TRUST_REFUSED to R.string.usb_trust_refused,
            UsbPairingFailure.PHONE_LOCKED to R.string.usb_trust_phone_locked,
            UsbPairingFailure.TIMED_OUT to R.string.usb_trust_timed_out,
            UsbPairingFailure.CANCELLED to R.string.usb_trust_cancelled,
        )
        for ((reason, expected) in messages) {
            val failed = CarPlayStatus.Failed("USB permission denied", usbPairingFailure = reason)
            assertEquals(reason.name, expected, ConnectionFailureGuidance.message(failed, false))
        }
        assertEquals(R.string.connection_help_permissions, guide("USB permission denied", wireless = false))
    }

    @Test fun typedFailuresHavePriorityOverMessages() {
        assertEquals(R.string.connection_help_bluetooth_unusable,
            guide("usb permission denied", startup = WirelessStartupFailure.BLUETOOTH_UNUSABLE))
        assertEquals(R.string.connection_help_hotspot,
            guide("unknown", startup = WirelessStartupFailure.HOTSPOT_NOT_READY))
        assertEquals(R.string.connection_help_hotspot,
            guide("unknown", startup = WirelessStartupFailure.HOTSPOT_CONFIGURATION))
        assertEquals(R.string.connection_help_iphone_wifi,
            guide("unknown", startup = WirelessStartupFailure.FIRST_TCP_TIMEOUT))
    }

    @Test fun knownCausesOverrideStartupAndMessageHints() {
        val messages = mapOf(
            ConnectionFailureCause.CHOSEN_IPHONE_NOT_PAIRED to R.string.connection_help_chosen_iphone_not_paired,
            ConnectionFailureCause.NO_PAIRED_IPHONE to R.string.on_your_iphone_open_settings_bluetooth_and_pair_with_the_c,
            ConnectionFailureCause.IPHONE_NOT_CHOSEN to R.string.connection_help_choose_iphone,
            ConnectionFailureCause.WIRELESS_BLUETOOTH_LINK_FAILED to R.string.connection_help_wireless_bluetooth_link_failed,
            ConnectionFailureCause.WIRELESS_PHONE_NOT_RESPONDING to R.string.connection_help_wireless_phone_not_responding,
            ConnectionFailureCause.WIRELESS_AUTHENTICATION_FAILED to R.string.connection_help_wireless_authentication_failed,
            ConnectionFailureCause.WIRELESS_TUNNEL_NOT_STARTED to R.string.connection_help_wireless_tunnel_not_started,
            ConnectionFailureCause.CAR_HOTSPOT_OFF to R.string.connection_help_car_hotspot_off,
            ConnectionFailureCause.CAR_HOTSPOT_DETAILS_DIFFER to R.string.connection_help_car_hotspot_details_differ,
            ConnectionFailureCause.HOTSPOT_INTERFACE_NOT_FOUND to R.string.connection_help_hotspot_interface_not_found,
            ConnectionFailureCause.CAR_HOTSPOT_START_TIMED_OUT to R.string.connection_help_hotspot,
            ConnectionFailureCause.CAR_HOTSPOT_START_FAILED to R.string.connection_help_hotspot,
        )
        for ((cause, expected) in messages) {
            assertEquals(cause.name, expected,
                guide("permission denied", startup = WirelessStartupFailure.FIRST_TCP_TIMEOUT, known = cause))
        }
    }

    @Test fun messageHintsAreTransportAwareAndSafeForUnknownErrors() {
        assertEquals(R.string.connection_help_permissions, guide("USB permission was denied", wireless = false))
        assertEquals(R.string.connection_help_usb, guide("NCM data path failed", wireless = false))
        assertEquals(R.string.connection_help_bluetooth, guide("RFCOMM socket closed"))
        assertEquals(R.string.connection_help_hotspot, guide("createGroup failed"))
        assertEquals(R.string.connection_help_iphone_wifi, guide("AirPlay TCP timeout"))
        assertEquals(R.string.connection_help_general, guide("opaque error"))
        assertEquals(R.string.connection_help_general, guide("opaque error", wireless = false))
        assertEquals(R.string.connection_help_general, guide("Bluetooth error", wireless = false))
    }

    @Test fun onlyTheCarHotspotAsksTheDriverToJoinANetworkOnTheIphone() {
        val local = WirelessHotspotMode.LOCAL_ONLY_HOTSPOT
        assertEquals(R.string.connection_help_local_hotspot,
            guide("unknown", startup = WirelessStartupFailure.FIRST_TCP_TIMEOUT, mode = local))
        assertEquals(R.string.connection_help_local_hotspot, guide("createGroup failed", mode = local))
        assertEquals(R.string.connection_help_local_hotspot, guide("AirPlay TCP timeout", mode = local))
        assertEquals(R.string.connection_help_existing_wifi,
            guide("unknown", startup = WirelessStartupFailure.FIRST_TCP_TIMEOUT, mode = WirelessHotspotMode.EXISTING_WIFI))
        assertEquals(R.string.connection_help_existing_wifi,
            guide("unknown", startup = WirelessStartupFailure.HOTSPOT_CONFIGURATION, mode = WirelessHotspotMode.EXISTING_WIFI))
    }

    @Test fun aPermissionAndroidRefusesItselfIsNotOneTheDriverCanGrant() {
        assertEquals(R.string.connection_help_general, guide(
            "Could not connect RFCOMM to [address] <- SecurityException: UID 10211 / PID 12347 lacks permission android.permission.BLUETOOTH"))
        assertEquals(R.string.connection_help_permissions, guide("Hotspot control permission is missing"))
    }

    @Test fun recoveryMessageReplacesSetupTipAndClearsOnNextStage() {
        val activity = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        try {
            val normal = TextView(activity).apply { visibility = View.VISIBLE }
            val help = TextView(activity).apply { visibility = View.GONE }
            for ((field, value) in listOf("connectionInstructionsView" to normal, "connectionHelpView" to help)) {
                activity.javaClass.getDeclaredField(field).apply { isAccessible = true }.set(activity, value)
            }
            val method = activity.javaClass.getDeclaredMethod("showConnectionHelp", CarPlayStatus.Failed::class.java)
                .apply { isAccessible = true }
            method.invoke(activity, CarPlayStatus.Failed("USB permission was denied"))
            assertEquals(View.GONE, normal.visibility)
            assertEquals(View.VISIBLE, help.visibility)
            assertEquals(activity.getString(R.string.connection_help_permissions), help.text.toString())
            assertTrue(help.text.isNotEmpty())
            assertFalse(help.text.contains("Trust"))

            method.invoke(activity, null)
            assertEquals(View.VISIBLE, normal.visibility)
            assertEquals(View.GONE, help.visibility)
        } finally {
            for (field in listOf("teardownExecutor", "airPlayCommandExecutor")) {
                (activity.javaClass.getDeclaredField(field).apply { isAccessible = true }
                    .get(activity) as java.util.concurrent.ExecutorService).shutdownNow()
            }
        }
    }

    private fun guide(
        message: String,
        wireless: Boolean = true,
        startup: WirelessStartupFailure? = null,
        mode: WirelessHotspotMode = WirelessHotspotMode.MANUAL,
        known: ConnectionFailureCause? = null,
    ): Int = ConnectionFailureGuidance.message(CarPlayStatus.Failed(message, startup, known), wireless, mode)
}
