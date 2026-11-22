// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.widget.Button

/** Diagnostics export state (busy flag + export button), owned away from CoPlayActivity. */
internal class DiagnosticsViewState {
    var exportInProgress = false
    var exportButton: Button? = null
}
