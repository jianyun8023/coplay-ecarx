// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.home

import android.app.AlertDialog
import android.content.Context
import android.view.Window
import run.jianyun.coplay.CoPlayPalette

/**
 * Owns the Home "vehicle basics" card: the background ECARX telemetry reader, the last snapshot, the
 * card binding, and the metric picker. Extracted from CoPlayActivity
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
    private var hostStarted = false

    fun setHostStarted(started: Boolean) {
        hostStarted = started
        updateSubscription()
    }

    fun bindCard(next: VehicleCard?) {
        card = next
        lastBound = null
        updateSubscription()
        refresh()
    }

    private fun updateSubscription() {
        if (hostStarted && card != null) {
            if (telemetry == null) {
                telemetry = HomeVehicleTelemetry(context) { next ->
                    snapshot = next
                    refresh()
                }.also { it.start() }
            }
        } else if (telemetry != null) {
            telemetry?.stop()
            telemetry = null
            snapshot = HomeVehicleTelemetry.Snapshot()
            refresh()
        }
    }

    /** Rebind only when the telemetry snapshot actually changed. */
    fun refresh() {
        val target = card ?: return
        if (snapshot == lastBound) return
        lastBound = snapshot
        target.bind(HomeVehicleMetric.loadSelected(context), snapshot, night())
    }

    fun openPicker(applySystemBars: (Window) -> Unit) {
        picker?.dismiss()
        picker = HomeVehicleMetricPickerDialog.show(
            context = dialogContext(),
            dialogBuilder = dialogBuilder(),
            palette = palette(),
            currentSelection = HomeVehicleMetric.loadSelected(context),
            applySystemBars = applySystemBars,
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
}
