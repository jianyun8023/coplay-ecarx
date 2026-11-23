// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.widget.Button

/**
 * Connection/session UI state owned away from CoPlayActivity (C2 refactor): the connect/disconnect
 * buttons, the last running/connected flag, and the transient connect-flow flags.
 */
internal class SessionViewState {
    var connectButton: Button? = null
    var disconnectButton: Button? = null
    var lastRunning: Boolean? = null
    var pendingWireless = false
    var bluetoothSettingsVisited = false
    var notificationTransport = true
}
