// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import run.jianyun.coplay.update.UpdateApkExport
import run.jianyun.coplay.update.UpdateApkIdentity
import run.jianyun.coplay.update.UpdateAvailability
import run.jianyun.coplay.update.UpdateCatalog
import run.jianyun.coplay.update.UpdateChecksums
import run.jianyun.coplay.update.UpdateClient
import run.jianyun.coplay.update.UpdateMirror
import run.jianyun.coplay.update.UpdateRelease
import run.jianyun.coplay.update.UpdateReleaseLookup
import run.jianyun.coplay.update.launchUpdateInstaller
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

@Suppress("DEPRECATION")
internal fun Context.appVersionName(): String =
    packageManager.getPackageInfo(packageName, 0).versionName ?: "0.1.0-beta.1"

@Suppress("DEPRECATION")
internal fun Context.appBuildNumber(): Long =
    PackageInfoCompat.getLongVersionCode(packageManager.getPackageInfo(packageName, 0))

internal fun Context.platformAbi(): String = UpdateCatalog.platformAbi(Build.SUPPORTED_ABIS.toList())

internal class CoPlayUpdates(
    private val activity: Activity,
    private val render: (aboutOnly: Boolean) -> Unit,
) : ContextWrapper(activity) {
    enum class Stage { IDLE, CHECKING, AVAILABLE, DOWNLOADING, VERIFYING, READY, FAILED }

    var availableUpdate: UpdateRelease? = null
    var updateSavedPath: String? = null
    var updateSavedUri: Uri? = null
    var updateInstallWorker: (Runnable) -> Unit = { Thread(it, "CoPlay install update").start() }
    @Volatile var updateStage = Stage.IDLE
    @Volatile var updateProgress: Int? = null
    @Volatile var installedNotesLoading = false
    var updateRelease: UpdateRelease? = null
    var updateFile: File? = null
    var updateRoute: String? = null
    var updateMessage: String? = null
    var installedNotesShown = false

    private var generation = 0L
    private val userAgent get() = "CoPlay/${appVersionName()}"
    private val hostAlive get() = !activity.isFinishing && !activity.isDestroyed

    fun showInstalledNotes() {
        installedNotesShown = true
        val installedBuild = appBuildNumber()
        if (installedNotesLoading || UpdateAvailability.installedNotes(this, installedBuild) != null) {
            render(false)
            return
        }

        installedNotesLoading = true
        render(false)
        thread(name = "CoPlay installed notes") {
            val result = runCatching {
                UpdateReleaseLookup.installed(installedBuild, userAgent, UpdateAvailability.routes(this), platformAbi())
            }
            activity.runOnUiThread {
                installedNotesLoading = false
                result.onSuccess { lookup ->
                    UpdateAvailability.recordWorkingRoute(applicationContext, lookup.route)
                    lookup.release?.let { UpdateAvailability.saveInstalledNotes(applicationContext, it) }
                }.onFailure { Log.w(TAG, "Installed notes lookup failed", it) }
                if (hostAlive) render(false)
            }
        }
    }

    fun checkForUpdates() {
        val request = ++generation
        updateStage = Stage.CHECKING
        updateMessage = null
        render(false)
        thread(name = "CoPlay update check") {
            val result = runCatching {
                UpdateReleaseLookup.latest(appBuildNumber(), userAgent, UpdateAvailability.routes(this), platformAbi())
            }
            activity.runOnUiThread {
                if (!isCurrent(request)) return@runOnUiThread
                result.onSuccess { lookup ->
                    val release = lookup.release
                    val context = applicationContext
                    UpdateAvailability.recordWorkingRoute(context, lookup.route)
                    UpdateAvailability.recordAttempt(context, System.currentTimeMillis())
                    availableUpdate = release
                    updateRelease = release
                    updateRoute = lookup.route
                    if (release == null) {
                        UpdateAvailability.clear(context)
                        updateMessage = getString(R.string.update_up_to_date)
                        updateStage = Stage.IDLE
                    } else {
                        UpdateAvailability.save(context, release)
                        updateStage = Stage.AVAILABLE
                    }
                }.onFailure {
                    Log.w(TAG, "Update check failed", it)
                    updateMessage = getString(R.string.settings_update_check_failed)
                    updateStage = Stage.FAILED
                }
                render(false)
            }
        }
    }

    fun downloadUpdate() {
        if (updateRelease == null) return
        val request = ++generation
        updateStage = Stage.DOWNLOADING
        updateFile = null
        updateSavedPath = null
        updateSavedUri = null
        updateProgress = null
        updateMessage = null
        render(false)

        thread(name = "CoPlay update download") {
            val directory = File(cacheDir, "update/${UUID.randomUUID()}")
            val result = runCatching {
                val installedBuild = appBuildNumber()
                val agent = userAgent
                val routes = UpdateAvailability.routes(this)
                val lookup = UpdateReleaseLookup.latest(installedBuild, agent, routes, platformAbi())
                val release = lookup.release ?: throw IOException(getString(R.string.update_up_to_date))
                val checksumRoutes = (listOf(lookup.route) + routes).distinct()
                val checksumFile = File(directory, UpdateCatalog.CHECKSUMS_FILE)
                val (_, checksumRoute) = UpdateMirror.firstWorking(checksumRoutes) { route ->
                    UpdateClient.download(UpdateMirror.url(route, release.checksumsUrl), checksumFile) { _, _ -> }
                }
                val apk = File(directory, release.apkName)
                val apkRoutes = (listOf(checksumRoute) + checksumRoutes).distinct()
                var queuedProgress: Int? = null
                val (_, apkRoute) = UpdateMirror.firstWorking(apkRoutes) { route ->
                    UpdateClient.download(UpdateMirror.url(route, release.apkUrl), apk) { bytes, total ->
                        if (total != null && total > 0) {
                            val percent = (bytes * 100L / total).coerceIn(0, 100).toInt()
                            if (queuedProgress != percent) {
                                queuedProgress = percent
                                activity.runOnUiThread {
                                    if (!isCurrent(request)) return@runOnUiThread
                                    updateProgress = percent
                                    render(true)
                                }
                            }
                        }
                    }
                }
                activity.runOnUiThread {
                    if (!isCurrent(request)) return@runOnUiThread
                    updateStage = Stage.VERIFYING
                    render(true)
                }
                val expected = UpdateChecksums.parse(checksumFile.readText())
                val actual = UpdateChecksums.sha256Hex(apk)
                if (!UpdateChecksums.matches(expected, release.apkName, actual)) {
                    throw IOException("SHA-256 mismatch for ${release.apkName}")
                }
                UpdateApkIdentity.verify(packageManager, apk, packageName, installedBuild)
                Download(release, apk, apkRoute, UpdateApkExport.copy(applicationContext, apk))
            }
            if (result.isFailure) directory.deleteRecursively()
            activity.runOnUiThread {
                if (!isCurrent(request)) {
                    if (result.isSuccess) directory.deleteRecursively()
                    return@runOnUiThread
                }
                result.onSuccess { download ->
                    updateRelease = download.release
                    updateFile = download.apk
                    updateRoute = download.route
                    updateSavedPath = download.publicCopy?.path
                    updateSavedUri = download.publicCopy?.uri
                    UpdateAvailability.recordWorkingRoute(applicationContext, download.route)
                    updateStage = Stage.READY
                }.onFailure {
                    Log.w(TAG, "Update download failed", it)
                    updateMessage = it.message ?: getString(R.string.update_failed)
                    updateStage = Stage.FAILED
                }
                render(false)
            }
        }
    }

    fun installUpdate() {
        val apk = updateFile ?: return
        val publicUri = updateSavedUri
        val request = generation
        updateInstallWorker(Runnable {
            val matchingUri = publicUri?.takeIf { uri ->
                runCatching {
                    val publicHash = contentResolver.openInputStream(uri)?.use(UpdateChecksums::sha256Hex)
                    publicHash != null && publicHash == UpdateChecksums.sha256Hex(apk)
                }.getOrDefault(false)
            }
            activity.runOnUiThread {
                if (!isCurrent(request)) return@runOnUiThread
                launchUpdateInstaller(activity, apk, matchingUri) {
                    Log.w(TAG, "Could not open the APK installer", it)
                    updateMessage = getString(R.string.update_failed)
                    render(false)
                }
            }
        })
    }

    private fun isCurrent(request: Long): Boolean = request == generation && hostAlive

    private data class Download(
        val release: UpdateRelease,
        val apk: File,
        val route: String,
        val publicCopy: UpdateApkExport.Saved?,
    )

    private companion object {
        const val TAG = "CoPlayUpdates"
    }
}
