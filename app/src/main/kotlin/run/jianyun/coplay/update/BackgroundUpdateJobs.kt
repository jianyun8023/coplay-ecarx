package run.jianyun.coplay.update

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import run.jianyun.coplay.CarPlayBackgroundSession
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal object BackgroundUpdatePolicy {
    fun connectionBusy(hasSession: Boolean, active: Boolean): Boolean = hasSession && !active
}

internal object BackgroundUpdateCheck {
    private const val TAG = "CoPlay-Update"
    private const val MAX_ATTEMPTS = 5

    fun run(context: Context, attempt: Int): Boolean {
        if (!UpdateAvailability.backgroundChecksEnabled(context)) return false
        if (BackgroundUpdatePolicy.connectionBusy(
                CarPlayBackgroundSession.hasSession(),
                CarPlayBackgroundSession.active,
            )) {
            return retryOrGiveUp(context, attempt, "session busy")
        }
        val now = System.currentTimeMillis()
        if (!UpdateAvailability.shouldCheck(context, now)) return false
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = runCatching { InternetNetworkSelector.select(connectivity) }
            .onFailure { Log.i(TAG, "network lookup failed", it) }
            .getOrNull() ?: return retryOrGiveUp(context, attempt, "no validated network")
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        return try {
            val lookup = UpdateReleaseLookup.latest(
                installedBuild = PackageInfoCompat.getLongVersionCode(packageInfo),
                userAgent = "CoPlay/${packageInfo.versionName}",
                routes = UpdateAvailability.routes(context),
                abi = UpdateCatalog.platformAbi(android.os.Build.SUPPORTED_ABIS.toList()),
                openConnection = network::openConnection,
            )
            UpdateAvailability.recordWorkingRoute(context, lookup.route)
            val release = lookup.release
            if (release == null) UpdateAvailability.clear(context)
            else UpdateAvailability.save(context, release)
            UpdateAvailability.recordAttempt(context, now)
            UpdateAvailability.recordResult(context, now, if (release == null) "up to date" else "found ${release.tagName}")
            false
        } catch (failure: Exception) {
            Log.i(TAG, "background update check failed", failure)
            retryOrGiveUp(context, attempt, "fetch failed: ${failure.javaClass.simpleName}")
        }
    }

    private fun retryOrGiveUp(context: Context, attempt: Int, reason: String): Boolean {
        UpdateAvailability.recordResult(context, System.currentTimeMillis(), "$reason (attempt ${attempt + 1})")
        return attempt < MAX_ATTEMPTS
    }
}

internal class BackgroundUpdateJobService : JobService() {
    private val checks = ConcurrentHashMap<Int, Thread>()

    override fun onStartJob(params: JobParameters): Boolean {
        val id = params.jobId
        val check = Thread({
            val retry = runCatching {
                BackgroundUpdateCheck.run(applicationContext, BackgroundUpdateScheduler.attempts(applicationContext, id))
            }.getOrDefault(false)
            BackgroundUpdateScheduler.recordOutcome(applicationContext, id, retry)
            if (checks.remove(id) != null) jobFinished(params, retry)
        }, "coplay-update-check")
        checks[id] = check
        check.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        checks.remove(params.jobId)?.interrupt()
        return true
    }
}

internal object BackgroundUpdateScheduler {
    private const val TAG = "CoPlay-Update"
    internal const val PERIODIC_JOB = 0x434F5001
    internal const val OPEN_JOB = 0x434F5002
    private const val PREFERENCES = "coplay_update_jobs"
    private const val LEGACY_JOB_SERVICE = "androidx.work.impl.background.systemjob.SystemJobService"
    private const val LEGACY_WORK_DATABASE = "androidx.work.workdb"

    fun scheduleAsync(context: Context) {
        val app = context.applicationContext
        Thread({
            runCatching { schedule(app) }.onFailure { Log.w(TAG, "Could not schedule background update checks", it) }
        }, "coplay-update-schedule").start()
    }

    fun schedule(context: Context) {
        val app = context.applicationContext
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        scheduler.allPendingJobs.filter { it.service.className == LEGACY_JOB_SERVICE }.forEach { scheduler.cancel(it.id) }
        app.deleteDatabase(LEGACY_WORK_DATABASE)
        if (!UpdateAvailability.enabled(app)) {
            scheduler.cancel(PERIODIC_JOB)
            scheduler.cancel(OPEN_JOB)
            return
        }
        val service = ComponentName(app, BackgroundUpdateJobService::class.java)
        if (scheduler.getPendingJob(PERIODIC_JOB) == null) {
            scheduler.schedule(JobInfo.Builder(PERIODIC_JOB, service)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(TimeUnit.HOURS.toMillis(24), TimeUnit.HOURS.toMillis(6))
                .setBackoffCriteria(TimeUnit.MINUTES.toMillis(30), JobInfo.BACKOFF_POLICY_LINEAR)
                .setPersisted(true)
                .build())
        }
        if (scheduler.getPendingJob(OPEN_JOB) == null) {
            recordOutcome(app, OPEN_JOB, retry = false)
            scheduler.schedule(JobInfo.Builder(OPEN_JOB, service)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(TimeUnit.MINUTES.toMillis(2))
                .setBackoffCriteria(TimeUnit.MINUTES.toMillis(30), JobInfo.BACKOFF_POLICY_LINEAR)
                .build())
        }
    }

    internal fun attempts(context: Context, jobId: Int): Int =
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getInt(attemptKey(jobId), 0)

    internal fun recordOutcome(context: Context, jobId: Int, retry: Boolean) {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val next = if (retry) preferences.getInt(attemptKey(jobId), 0) + 1 else 0
        preferences.edit().putInt(attemptKey(jobId), next).apply()
    }

    private fun attemptKey(jobId: Int) = "attempts_$jobId"
}
