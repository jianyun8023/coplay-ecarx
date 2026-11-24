// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.widget.ScrollView
import kotlin.concurrent.thread
import kotlin.math.abs
import run.jianyun.coplay.ui.overlay.OverlaySliderRow

internal fun CoPlayActivity.overlaySliderRow(
    title: String, values: List<Int>, current: Int, describe: (Int) -> String,
): OverlaySliderRow = OverlaySliderRow(this, title, values, current, describe)

internal fun CoPlayActivity.overlayOffsetLabel(percent: Int, negative: String, positive: String, centre: Int): String {
    val delta = percent - centre
    if (delta == 0) return getString(R.string.marker_centre_default)
    val direction = if (delta < 0) negative else positive
    return "$direction ${abs(delta)} %"
}

private fun CoPlayActivity.openUsbAccessibilitySettings() {
    if (!UsbAutoConfirmService.openSettings(this)) toast(getString(R.string.wheel_keys_no_settings))
}

internal fun CoPlayActivity.promptEnableUsbAutoConfirm() {
    if (UsbPermissionSetup.Permission.ACCESSIBILITY.granted(this)) {
        toast(getString(R.string.usb_auto_confirm_status_on))
        return
    }
    appDialogBuilder().setTitle(R.string.usb_auto_confirm_title)
        .setMessage(R.string.usb_auto_confirm_dialog_msg)
        .setPositiveButton(R.string.btn_auto_apply_permissions) { _, _ -> autoApplyPermissions() }
        .setNeutralButton(R.string.btn_open_accessibility_setting) { _, _ -> openUsbAccessibilitySettings() }
        .setNegativeButton(R.string.cancel) { _, _ -> render() }
        .setOnCancelListener { render() }
        .show()
}

internal fun CoPlayActivity.cancelUsbPermissionSetup() {
    val state = overlayState
    val operation = state.usbPermissionOperation
    state.usbPermissionOperation = null
    operation?.cancel()
    val dialog = state.usbPermissionDialog
    state.usbPermissionDialog = null
    dialog?.dismiss()
}

internal fun CoPlayActivity.autoApplyPermissions() {
    val state = overlayState
    if (isFinishing || isDestroyed || state.usbPermissionOperation != null) return
    val app = applicationContext
    val action = SettingsActionDiagnostics.Action.USB_PERMISSIONS
    SettingsActionDiagnostics.record(this, action, "phase=begin before=${UsbPermissionSetup.snapshot(this)}")
    val operation = state.usbPermissionOperationFactory(app)
    state.usbPermissionOperation = operation
    val progress = appDialogBuilder()
        .setTitle(R.string.auto_grant_title)
        .setMessage(R.string.auto_grant_msg)
        .setNegativeButton(R.string.cancel) { _, _ -> cancelUsbPermissionSetup() }
        .setOnCancelListener { cancelUsbPermissionSetup() }
        .create()
    state.usbPermissionDialog = progress
    progress.setOnDismissListener {
        if (state.usbPermissionDialog === progress) cancelUsbPermissionSetup()
    }
    progress.show()
    thread(name = "coplay-auto-permission") {
        val result = operation.run()
        SettingsActionDiagnostics.record(app, action, "phase=finished cancelled=${operation.isCancelled} " +
            "verified=${result.verified} failed=${result.failed}")
        handler.post {
            if (state.usbPermissionOperation !== operation || operation.isCancelled || isFinishing || isDestroyed) return@post
            state.usbPermissionOperation = null
            state.usbPermissionDialog = null
            progress.dismiss()
            render()
            if (result.complete) {
                appDialogBuilder().setTitle(R.string.auto_grant_success_title)
                    .setMessage(R.string.auto_grant_success_msg)
                    .setPositiveButton(R.string.close, null)
                    .show()
            } else {
                showManualPermissionDialog(getString(R.string.auto_grant_incomplete))
            }
        }
    }
}

internal fun CoPlayActivity.showManualPermissionDialog(reason: String) {
    val content = column()
    content.setPadding(dp(20), dp(10), dp(20), dp(10))
    content.addView(label(reason, 15, MUTED).apply { setPadding(0, 0, 0, dp(12)) })
    val access = if (UsbPermissionSetup.Permission.ACCESSIBILITY.granted(this)) R.string.usb_auto_confirm_status_on else R.string.btn_open_accessibility_setting
    content.addView(button(getString(access), false) { openUsbAccessibilitySettings() }, matchButton(height = 56))
    val overlay = if (CenterMapOverlay.permitted(this)) R.string.center_map_overlay_allowed else R.string.btn_open_overlay_setting
    content.addView(button(getString(overlay), false) { openOverlayPermission() }, matchButton(10, 56))
    UsbPermissionSetup.snapshot(this).forEach { (permission, enabled) ->
        val title = when (permission) {
            UsbPermissionSetup.Permission.ACCESSIBILITY -> R.string.usb_auto_confirm_title
            UsbPermissionSetup.Permission.USAGE -> R.string.center_map_auto_hide
            UsbPermissionSetup.Permission.OVERLAY -> R.string.btn_open_overlay_setting
        }
        val status = if (enabled) R.string.permission_enabled_ready else R.string.permission_not_enabled
        content.addView(label("${getString(title)}: ${getString(status)}", 14, if (enabled) MUTED else WARNING))
    }
    appDialogBuilder().setTitle(R.string.permissions_and_connection_help)
        .setView(ScrollView(appDialogContext()).apply { addView(content) })
        .setPositiveButton(R.string.close) { _, _ -> render() }
        .show()
}
