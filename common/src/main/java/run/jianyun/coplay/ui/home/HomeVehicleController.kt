// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay.ui.home

import android.app.AlertDialog
import android.content.Context
import run.jianyun.coplay.AirPlayPersistence
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.host.R
import run.jianyun.coplay.orchestration.WirelessHotspotMode

/**
 * Owns the Home "vehicle basics" card: the background ECARX telemetry reader, the last snapshot, the
 * card binding, the metric picker, and the connection-link summary line. Extracted from CoPlayActivity
 * (C2 refactor) so the Home page's vehicle concern has a single owner and change-detected refresh.
 * Host supplies only what it needs: palette, night flag, and dialog construction.
 */
internal class HomeVehicleController(
    private val context: Context,
    private val palette: () -> CoPlayPalette,
    private val night: () -> Boolean,
    private val dialogContext: () -> Context,
    private val dialogBuilder: () -> AlertDialog.Builder,
) {
    private var telemetry: HomeVehicleTelemetry? = null
    private var snapshot = HomeVehicleTelemetry.Snapshot()
    private var lastBound: HomeVehicleTelemetry.Snapshot? = null
    private var card: VehicleCard? = null
    private var picker: AlertDialog? = null

    fun start() {
        if (telemetry != null) return
        telemetry = HomeVehicleTelemetry(context) { next ->
            snapshot = next
            refresh()
        }.also { it.start() }
    }

    fun stop() {
        telemetry?.stop()
        telemetry = null
        snapshot = HomeVehicleTelemetry.Snapshot()
        refresh()
    }

    /** Drop the card reference when the page is torn down/rebuilt; the next bindCard reattaches. */
    fun detach() {
        card = null
        lastBound = null
    }

    fun bindCard(next: VehicleCard) {
        card = next
        lastBound = null
        refresh()
    }

    /** Rebind only when the telemetry snapshot actually changed. */
    fun refresh() {
        val target = card ?: return
        if (snapshot == lastBound) return
        lastBound = snapshot
        target.bind(HomeVehicleMetric.loadSelected(context), snapshot, night())
    }

    fun openPicker() {
        picker?.dismiss()
        picker = HomeVehicleMetricPickerDialog.show(
            context = dialogContext(),
            dialogBuilder = dialogBuilder(),
            palette = palette(),
            currentSelection = HomeVehicleMetric.loadSelected(context),
        ) { chosen ->
            HomeVehicleMetric.saveSelected(context, chosen)
            lastBound = null
            refresh()
        }
    }

    fun dismissPicker() {
        picker?.dismiss()
        picker = null
    }

    /** Test seam: inject a deterministic telemetry snapshot and rebind. */
    internal fun bindSnapshotForTest(next: HomeVehicleTelemetry.Snapshot) {
        snapshot = next
        lastBound = null
        refresh()
    }

    /** Test seam: the currently shown picker dialog, if any. */
    internal fun pickerForTest(): AlertDialog? = picker

    fun linkSummary(wired: Boolean): String = if (wired) {
        context.getString(R.string.home_link_usb)
    } else when (AirPlayPersistence.loadWirelessHotspotMode(context)) {
        WirelessHotspotMode.MANUAL -> {
            val ssid = AirPlayPersistence.loadManualHotspotSsid(context).trim()
            if (ssid.isNotEmpty()) "${context.getString(R.string.home_link_hotspot)} · $ssid"
            else context.getString(R.string.home_link_hotspot)
        }
        WirelessHotspotMode.LOCAL_ONLY_HOTSPOT -> context.getString(R.string.home_link_local_hotspot)
        WirelessHotspotMode.EXISTING_WIFI -> context.getString(R.string.home_link_existing_wifi)
        WirelessHotspotMode.WIFI_P2P -> context.getString(R.string.home_link_p2p)
    }
}
