// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.app.AlertDialog
import android.content.Context

internal class OverlayState {
    var usbPermissionOperation: UsbPermissionSetup.Operation? = null
    var usbPermissionDialog: AlertDialog? = null
    var usbPermissionOperationFactory: (Context) -> UsbPermissionSetup.Operation = { context ->
        UsbPermissionSetup.Operation(context.applicationContext)
    }
}
