// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay.update

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File

@Suppress("DEPRECATION")
internal fun launchUpdateInstaller(
    activity: Activity,
    verifiedApk: File,
    verifiedPublicUri: Uri?,
    onFailure: (RuntimeException) -> Unit,
) {
    val source = if (verifiedPublicUri == null) "provider" else "public"
    var installers = 0
    val failure = try {
        val uri = verifiedPublicUri
            ?: FileProvider.getUriForFile(activity, "${activity.packageName}.update-apks", verifiedApk)
        val viewApk = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        installers = activity.packageManager.queryIntentActivities(viewApk, PackageManager.MATCH_DEFAULT_ONLY).size
        val launch = if (installers > 1) Intent.createChooser(viewApk, null) else viewApk
        activity.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        null
    } catch (error: RuntimeException) {
        error
    }
    val route = if (installers > 1) "chooser" else "direct"
    val summary = "$route uri=$source installers=$installers"
    UpdateAvailability.recordInstall(
        activity.applicationContext,
        System.currentTimeMillis(),
        if (failure == null) summary else "$summary failed=${failure.javaClass.simpleName}",
    )
    if (failure == null) {
        Log.i("CoPlayUpdates", "Update installer opened: $summary")
    } else {
        onFailure(failure)
    }
}
