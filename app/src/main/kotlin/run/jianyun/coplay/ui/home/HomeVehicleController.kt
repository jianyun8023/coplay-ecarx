// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.ui.home

import android.app.AlertDialog
import android.content.Context
import android.view.Window
import run.jianyun.coplay.CoPlayPalette
import run.jianyun.coplay.port.SettingsRepository

internal class HomeVehicleController(
    private val context: Context,
    private val settings: () -> SettingsRepository,
    private val palette: () -> CoPlayPalette,
    private val night: () -> Boolean,
    private val dialogContext: () -> Context,
    private val dialogBuilder: () -> AlertDialog.Builder,
    private val canRender: () -> Boolean,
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

    fun refresh() {
        val target = card ?: return
        if (!canRender() || snapshot == lastBound) return
        lastBound = snapshot
        val repository = settings()
        target.bind(repository, HomeVehicleMetric.loadSelected(repository, context), snapshot, night())
    }

    fun openPicker(applySystemBars: (Window) -> Unit) {
        picker?.dismiss()
        picker = HomeVehicleMetricPickerDialog.show(
            context = dialogContext(),
            dialogBuilder = dialogBuilder(),
            palette = palette(),
            currentSelection = HomeVehicleMetric.loadSelected(settings(), context),
            applySystemBars = applySystemBars,
        ) { chosen ->
            HomeVehicleMetric.saveSelected(settings(), context, chosen)
            lastBound = null
            refresh()
        }
    }

    fun dismissPicker() {
        picker?.dismiss()
        picker = null
    }

    internal fun bindSnapshotForTest(next: HomeVehicleTelemetry.Snapshot) {
        snapshot = next
        lastBound = null
        refresh()
    }

    internal fun pickerForTest(): AlertDialog? = picker
}
