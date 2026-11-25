// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.widget.Button

internal class SessionViewState {
    var connectButton: Button? = null
    var disconnectButton: Button? = null
    var lastRunning: Boolean? = null

    var pendingWireless = false
    var notificationTransport = true
    var bluetoothSettingsVisited = false
}
