// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.widget.LinearLayout
import run.jianyun.coplay.backup.LaneMaterialTransfer
import run.jianyun.coplay.ui.components.AutomotiveText
import run.jianyun.coplay.ui.tokens.CoPlayUiTokens
import java.util.Locale

internal fun CoPlayActivity.laneMaterialControls(card: LinearLayout) {
    val recorder = LaneMaterials.active
    toggle(card, getString(R.string.lane_samples), getString(R.string.lane_samples_hint), recorder != null) { enabled ->
        if (enabled) LaneMaterials.start(this) else LaneMaterials.stop()
        render()
    }
    val summary = settingsLabel("", AutomotiveText.BODY, MUTED)
    card.addView(summary)
    val actions = row()
    val buttonHeight = dp(CoPlayUiTokens.SETTINGS_ROW_MIN_HEIGHT_DP)
    if (recorder != null) {
        actions.addView(button(getString(R.string.lane_samples_mark), false) { LaneMaterials.mark(this) },
            LinearLayout.LayoutParams(0, buttonHeight, 1f).apply { marginEnd = dp(CoPlayUiTokens.CONTROL_GAP_DP) })
    }
    val title = if (recorder != null) R.string.lane_samples_stop_export else R.string.lane_samples_export
    val download = button(getString(title), false) {
        LaneMaterials.stop()
        render()
        LaneMaterials.read(this) { events ->
            if (isFinishing || isDestroyed || page != "settings" || settingsCategory != SettingsCategory.ABOUT ||
                LaneMaterials.active != null) return@read
            when {
                events == null -> toast(getString(R.string.lane_samples_error))
                events.isEmpty() -> toast(getString(R.string.lane_samples_empty))
                else -> chooseLaneMaterials(events)
            }
        }
    }
    actions.addView(download, LinearLayout.LayoutParams(0, buttonHeight, 1f))
    card.addView(actions)
    if (searchIndexSink != null) return
    fun refresh() {
        LaneMaterials.read(this) { events ->
            if (!summary.isAttachedToWindow) return@read
            if (recorder !== LaneMaterials.active) {
                render()
                return@read
            }
            summary.text = when {
                events == null -> getString(R.string.lane_samples_error)
                else -> listOfNotNull(
                    LaneMaterials.error?.let { getString(it) },
                    if (recorder != null && !recorder.receiving) getString(R.string.lane_samples_waiting) else null,
                    resources.getQuantityString(R.plurals.lane_samples_usage, events.size, events.size, events.sumOf { it.bytes } / 1048576.0),
                    recorder?.let { getString(R.string.lane_samples_evicted, it.evicted, it.dropped) },
                ).joinToString("  ·  ")
            }
            if (recorder != null) summary.postDelayed({ if (summary.isAttachedToWindow) refresh() }, 3000L)
        }
    }
    refresh()
}

private fun CoPlayActivity.chooseLaneMaterials(events: List<LaneMaterialStore.Event>) {
    fun shareBatch(selection: List<LaneMaterialStore.Event>) {
        val batch = LaneMaterialTransfer(LaneMaterials.store(this), selection) { bytes ->
            handler.post {
                if (diagnosticsState.laneTransfer?.events === selection && !isFinishing && !isDestroyed) {
                    backupSummary = getString(R.string.lane_samples_released, bytes / 1048576.0)
                    render()
                }
            }
        }
        diagnosticsState.laneTransfer = batch
        openBackup()
    }

    val trips = events.groupBy { it.trip }.values.toList().asReversed()
    if (trips.size == 1) return shareBatch(events)
    val labels = listOf(getString(R.string.lane_samples_all)) + trips.map { trip ->
        val label = trip.first().trip.substringBeforeLast('_').replace('_', ' ').readableTime()
        resources.getQuantityString(R.plurals.lane_samples_trip, trip.size, label, trip.size, trip.sumOf { it.bytes } / 1048576.0)
    }
    appDialogBuilder().setTitle(R.string.lane_samples_export).setItems(labels.toTypedArray()) { _, index ->
        shareBatch(if (index == 0) events else trips[index - 1])
    }.setNegativeButton(android.R.string.cancel, null).show()
}

private fun String.readableTime() = replace(Regex("T([0-9]{2})([0-9]{2})([0-9]{2})"), "T$1:$2:$3")

internal fun CoPlayActivity.laneMaterialPage(batch: LaneMaterialTransfer): ByteArray {
    val events = batch.events
    return assets.open("lane-samples.html").bufferedReader().use { it.readText() }
        .replace("{{builds}}", events.map { it.trip.substringBefore('_') }.distinct().joinToString(", "))
        .replace("{{first}}", events.first().name.substringBefore('_').readableTime())
        .replace("{{last}}", events.last().name.substringBefore('_').readableTime())
        .replace("{{count}}", events.size.toString())
        .replace("{{size}}", String.format(Locale.ROOT, "%.1f", events.sumOf { it.bytes } / 1048576.0))
        .toByteArray()
}
