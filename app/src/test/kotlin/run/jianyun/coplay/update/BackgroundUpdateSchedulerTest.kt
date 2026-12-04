package run.jianyun.coplay.update

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class BackgroundUpdateSchedulerTest {
    private val app: Context = RuntimeEnvironment.getApplication()
    private val scheduler = app.getSystemService(JobScheduler::class.java)!!
    private val release = object : ContextWrapper(app) {
        override fun getPackageName() = "run.jianyun.coplay"
        override fun getApplicationContext(): Context = this
    }

    private fun legacyWorkJob(id: Int) = JobInfo.Builder(id,
        ComponentName(app, "androidx.work.impl.background.systemjob.SystemJobService"))
        .setMinimumLatency(60_000L)
        .build()

    @Test fun theReleasePackageSchedulesBothChecksOnceAndDropsLeftoverWorkManagerJobs() {
        scheduler.schedule(legacyWorkJob(7))
        BackgroundUpdateScheduler.schedule(release)
        val periodic = scheduler.getPendingJob(BackgroundUpdateScheduler.PERIODIC_JOB)!!
        val open = scheduler.getPendingJob(BackgroundUpdateScheduler.OPEN_JOB)!!
        assertNull(scheduler.getPendingJob(7))
        assertTrue(periodic.isPeriodic)
        assertTrue(periodic.isPersisted)
        assertEquals(2 * 60_000L, open.minLatencyMillis)

        BackgroundUpdateScheduler.schedule(release)
        assertEquals(2, scheduler.allPendingJobs.size)
    }

    @Test fun otherPackagesCancelTheChecks() {
        BackgroundUpdateScheduler.schedule(release)
        BackgroundUpdateScheduler.schedule(app)
        assertTrue(scheduler.allPendingJobs.isEmpty())
    }

    @Test fun retriesCountUpUntilACheckSettles() {
        val job = BackgroundUpdateScheduler.OPEN_JOB
        BackgroundUpdateScheduler.recordOutcome(app, job, retry = true)
        BackgroundUpdateScheduler.recordOutcome(app, job, retry = true)
        assertEquals(2, BackgroundUpdateScheduler.attempts(app, job))
        BackgroundUpdateScheduler.recordOutcome(app, job, retry = false)
        assertEquals(0, BackgroundUpdateScheduler.attempts(app, job))
    }
}
