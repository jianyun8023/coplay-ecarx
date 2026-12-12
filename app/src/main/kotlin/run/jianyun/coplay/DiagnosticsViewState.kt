// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.widget.Button
import run.jianyun.coplay.backup.LaneMaterialTransfer

internal class DiagnosticsViewState {
    var laneTransfer: LaneMaterialTransfer? = null
    var exportInProgress = false
    var exportButton: Button? = null
}
