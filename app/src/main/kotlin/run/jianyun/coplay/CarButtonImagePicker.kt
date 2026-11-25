package run.jianyun.coplay

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.activity.result.contract.ActivityResultContracts

internal fun launchCarButtonImagePicker(
    openDocument: () -> Unit,
    getContent: () -> Unit,
    documentPickerIsSystem: Boolean = true,
): Result<Unit> {
    val (first, second) = if (documentPickerIsSystem) openDocument to getContent else getContent to openDocument
    return runCatching {
        try {
            first()
        } catch (_: ActivityNotFoundException) {
            second()
        }
    }
}

internal fun Context.documentPickerIsSystem(): Boolean {
    val handlers = packageManager.queryIntentActivities(
        ActivityResultContracts.OpenDocument().createIntent(this, arrayOf("image/*")),
        PackageManager.MATCH_DEFAULT_ONLY,
    )
    return handlers.isEmpty() ||
        handlers.any { it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0 }
}
