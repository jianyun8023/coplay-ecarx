// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.provider.Settings
import android.widget.ScrollView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import run.jianyun.coplay.connection.reportLabel
import run.jianyun.coplay.feature.CoPlayFormatters
import run.jianyun.coplay.feature.DiagnosticsReportFormatter
import run.jianyun.coplay.ui.tokens.CoPlayTokens

internal fun CoPlayActivity.confirmAudioReselection() {
    appDialogBuilder().setTitle(R.string.settings_audio_reselect).setMessage(R.string.settings_audio_reselect_hint)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.settings_audio_reselect) { _, _ ->
            CarPlayMediaSession.reselectMediaSource { accepted ->
                if (!isFinishing && !isDestroyed) toast(getString(when (accepted) {
                    true -> R.string.settings_audio_reselect_requested
                    false -> R.string.settings_audio_reselect_rejected
                    null -> R.string.settings_audio_reselect_unavailable
                }))
            }
        }.show()
}

internal fun CoPlayActivity.saveReportToDownloads() {
    if (diagnosticsState.exportInProgress) return
    if (DiagnosticExportStore.needsStoragePermission(this)) {
        runCatching { reportStoragePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE) }
            .onFailure { exportDiagnostics() }
    } else {
        exportDiagnostics()
    }
}

internal fun CoPlayActivity.chooseReportDestination() {
    if (diagnosticsState.exportInProgress) return
    runCatching { export.launch(CoPlayFormatters.reportFileName()) }
        .onFailure { exportDiagnostics() }
}

internal fun CoPlayActivity.exportDiagnostics(uri: Uri? = null) {
    if (diagnosticsState.exportInProgress) return
    diagnosticsState.exportInProgress = true
    diagnosticsState.exportButton?.apply {
        isEnabled = false
        setText(R.string.saving_report)
    }

    val app = applicationContext
    val fileName = CoPlayFormatters.reportFileName()
    val setupReady = setupError == null
    val phase = connectionMachine.phase.reportLabel()
    Thread({
        val result = runCatching {
            val report = diagnosticReportText(app, setupReady, phase)
            val saved = if (uri == null) {
                DiagnosticExportStore.saveWithoutPicker(app, fileName, report)
            } else {
                DiagnosticExportStore.write(app.contentResolver, uri, report)
                DiagnosticExportStore.SavedReport(uri)
            }
            saved to report
        }
        handler.post {
            diagnosticsState.exportInProgress = false
            if (isFinishing || isDestroyed) return@post
            diagnosticsState.exportButton?.apply {
                isEnabled = true
                setText(R.string.save_diagnostic_report)
            }
            result.onSuccess { (saved, report) ->
                val message = when {
                    saved.savedInApp -> getString(R.string.diagnostic_report_saved_in_app)
                    saved.savedPath != null -> getString(R.string.diagnostic_report_saved_to_path, saved.savedPath)
                    uri == null -> "Downloads/CoPlay/$fileName"
                    else -> getString(R.string.your_report_was_saved_to_the_selected_location)
                }
                appDialogBuilder().setTitle(R.string.diagnostic_report_saved)
                    .setMessage(message)
                    .setPositiveButton(R.string.view_diagnostic_report) { _, _ -> showDiagnosticReport(report) }
                    .setNeutralButton(R.string.share) { _, _ ->
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, saved.uri)
                            clipData = ClipData.newRawUri(getString(R.string.report_clip_label), saved.uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching { startActivity(Intent.createChooser(send, getString(R.string.share_diagnostic_report))) }
                            .onFailure { showDiagnosticReport(report) }
                    }
                    .setNegativeButton(R.string.done, null)
                    .show()
            }.onFailure {
                appDialogBuilder().setTitle(R.string.could_not_save_the_report)
                    .setMessage(R.string.check_that_storage_is_available_or_choose_another_save_loc)
                    .setPositiveButton(R.string.choose_location) { _, _ -> chooseReportDestination() }
                    .setNegativeButton(R.string.close, null)
                    .show()
            }
        }
    }, "coplay-export").start()
}

internal fun CoPlayActivity.showDiagnosticReport(report: String, dispatcher: CoroutineDispatcher = Dispatchers.Default) {
    lifecycleScope.launch {
        val body = withContext(dispatcher) { DiagnosticsReportFormatter.tail(report) }
        if (isFinishing || isDestroyed) return@launch

        val content = column().apply {
            val horizontal = dp(CoPlayTokens.Space.cardPaddingV)
            val vertical = dp(CoPlayTokens.Touch.gap)
            setPadding(horizontal, vertical, horizontal, vertical)
            addView(label(getString(R.string.diagnostic_report_copy_hint), 14, MUTED))
            addView(label(body, 13, TEXT).apply {
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
            })
        }
        appDialogBuilder().setTitle(R.string.view_diagnostic_report)
            .setView(ScrollView(appDialogContext()).apply { addView(content) })
            .setPositiveButton(R.string.close, null)
            .show()
    }
}

internal fun CoPlayActivity.permissionHelp(title: String, body: String) {
    appDialogBuilder().setTitle(title).setMessage(body)
        .setPositiveButton(R.string.app_settings) { _, _ ->
            openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        .setNegativeButton(R.string.later, null)
        .show()
}

internal fun CoPlayActivity.openSystem(intent: Intent) {
    runCatching { startActivity(intent) }
        .onFailure { toast(getString(R.string.open_this_setting_from_your_car_s_settings_app)) }
}

internal fun CoPlayActivity.toast(message: String) {
    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
