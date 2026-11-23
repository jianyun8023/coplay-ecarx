// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.app.AlertDialog
import android.content.Context

/** USB-permission overlay state, owned away from CoPlayActivity (C2 refactor). */
internal class OverlayState {
    var usbPermissionOperation: UsbPermissionSetup.Operation? = null
    var usbPermissionDialog: AlertDialog? = null
    var usbPermissionOperationFactory: (Context) -> UsbPermissionSetup.Operation = {
        UsbPermissionSetup.Operation(it.applicationContext)
    }
}
