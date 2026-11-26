package run.jianyun.coplay.transport

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.Build

internal object UsbPermissionBroadcast {
    fun senderPermission(context: Context): String = "${context.packageName}.USB_PERMISSION_RESULT"

    // Before API 33 the signature-level sender permission protects this package-targeted result.
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun register(context: Context, receiver: BroadcastReceiver, filter: IntentFilter) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter, senderPermission(context), null)
        }
    }
}
