package run.jianyun.coplay

import android.os.Handler
import android.os.Looper
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.media.CarPlayNowPlaying
import run.jianyun.coplay.orchestration.CarPlayController
import run.jianyun.coplay.orchestration.MfiTarget
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
class CarPlayHostStartupTest {
    private lateinit var host: CarPlayHostActivity
    private lateinit var controllers: MockedConstruction<CarPlayController>
    private val size = CarPlayHostActivity.DisplaySize(1920, 990)
    private val loop get() = shadowOf(Looper.getMainLooper())

    @Before fun setup() {
        CarPlayBackgroundSession.clear()
        host = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        AirPlayPersistence.saveMfiTarget(host, MfiTarget.USB_CH341)
        set("activeDisplaySize", size)
        set("vpnReady", true)
        set("microphonePermissionResolved", true)
        controllers = mockConstruction(CarPlayController::class.java) { controller, _ ->
            `when`(controller.nowPlayingSnapshot()).thenReturn(CarPlayNowPlaying())
        }
    }

    @After fun cleanup() {
        get<AtomicBoolean>("shuttingDown").set(true)
        get<Handler>("mainHandler").removeCallbacksAndMessages(null)
        get<CarPlayController?>("controller")?.let(CarPlayMediaSession::detach)
        get<AndroidMediaSink?>("sink")?.close()
        for (name in listOf("preparationExecutor", "teardownExecutor", "airPlayCommandExecutor"))
            get<ExecutorService>(name).shutdownNow()
        CarPlayBackgroundSession.clear()
        controllers.close()
    }

    @Test fun everyPreparationFailureReleasesItsSinkAndPublishesNothing() {
        val executor = HostStartupTestAccess.pausePreparation(host)
        for (failureStage in listOf(CarPlayHostSessionFactory.Stage.SINK_CREATED,
            CarPlayHostSessionFactory.Stage.ENGINE_CREATED, CarPlayHostSessionFactory.Stage.PREPARED)) {
            val created = AtomicReference<AndroidMediaSink>()
            host.sessionFactory = CarPlayHostSessionFactory { stage, sink ->
                if (sink != null) created.set(sink)
                if (stage == failureStage) error("injected $stage")
            }
            start()
            executor.runAll()
            loop.idle()
            assertNoInstance()
            assertTrue(controllers.constructed().isEmpty())
            assertReleased(requireNotNull(created.get()))
        }
    }

    @Test fun failureAfterControllerConstructionClosesBothOwnersWithoutPublishing() {
        HostStartupTestAccess.pausePreparation(host)
        val created = AtomicReference<AndroidMediaSink>()
        host.sessionFactory = CarPlayHostSessionFactory { stage, sink ->
            if (sink != null) created.set(sink)
            if (stage == CarPlayHostSessionFactory.Stage.CONTROLLER_CREATED) error("injected controller failure")
        }
        start()
        HostStartupTestAccess.finishPreparation(host)
        assertNoInstance()
        assertReleased(requireNotNull(created.get()))
        verify(controllers.constructed().single()).close()
        verify(controllers.constructed().single(), never()).start()
    }

    @Test fun latePreparedResourcesAreClosedAfterTheRestartGenerationChanges() {
        val executor = HostStartupTestAccess.pausePreparation(host)
        val created = observePreparedSink()
        set("displayScalePercent", 160)
        AirPlayPersistence.saveDisplayScalePercent(host, 160)
        start()
        executor.runAll()
        assertNull(get<Any?>("sink"))
        set("restartGeneration", 1)
        loop.idle()
        assertNoInstance()
        assertTrue(controllers.constructed().isEmpty())
        assertReleased(requireNotNull(created.get()))
        assertNull(DisplayDiagnosticSnapshot.currentAttempt(host))
        assertEquals("A stale decoder fallback must not overwrite current settings", 160,
            AirPlayPersistence.loadDisplayScalePercent(host))
    }

    @Test fun preparedResultQueuedBeforeDestructionStillReleasesItsResources() {
        val executor = HostStartupTestAccess.pausePreparation(host)
        val created = observePreparedSink()
        start()
        executor.runAll()
        ReflectionHelpers.callInstanceMethod<Void>(host, "onDestroy")
        loop.idle()
        assertReleased(requireNotNull(created.get()))
        assertNoInstance()
    }

    @Test fun bootstrapFailureKeepsTheExistingReturnToHomeWithoutAnyInstance() {
        HostStartupTestAccess.pausePreparation(host)
        host.sessionFactory = CarPlayHostSessionFactory { stage, _ ->
            if (stage == CarPlayHostSessionFactory.Stage.PREPARING) throw HostBootstrapFailure(MfiIdentityStore.Missing())
        }
        start()
        HostStartupTestAccess.finishPreparation(host)
        assertNoInstance()
        assertTrue(host.isFinishing)
        assertEquals(CoPlayActivity::class.java.name, shadowOf(host).nextStartedActivity.component!!.className)
        assertTrue(controllers.constructed().isEmpty())
    }

    @Test fun aReplacementHostKeepsItsSessionWhenTheOldPreparationArrives() {
        val executor = HostStartupTestAccess.pausePreparation(host)
        val created = observePreparedSink()
        start()
        executor.runAll()
        val replacement = mock(CarPlayController::class.java)
        val replacementSink = mock(AndroidMediaSink::class.java)
        val owner = Any()
        CarPlayBackgroundSession.store(replacement, replacementSink, size.width, size.height, owner,
            CarPlaySessionDisplay(size.width, size.height, 0, false, false, size.width, size.height)) { it() }
        loop.idle()
        assertNull(get<Any?>("controller"))
        assertNull(get<Any?>("sink"))
        assertSame(replacement, CarPlayBackgroundSession.snapshot()!!.controller)
        assertTrue(CarPlayBackgroundSession.isOwner(owner))
        assertReleased(requireNotNull(created.get()))
        verify(replacement, never()).close()
        verify(replacementSink, never()).close()
    }

    @Test fun aFinishingHostRejectsAndReleasesPreparedResources() {
        val executor = HostStartupTestAccess.pausePreparation(host)
        val created = observePreparedSink()
        start()
        executor.runAll()
        host.finish()
        loop.idle()
        assertNoInstance()
        assertReleased(requireNotNull(created.get()))
        assertTrue(controllers.constructed().isEmpty())
    }

    @Test fun adoptionCancelsPreparationBeforeBindingTheAdoptedCallbacks() {
        val executor = HostStartupTestAccess.pausePreparation(host)
        val created = observePreparedSink()
        start()
        executor.runAll()
        val adopted = mock(CarPlayController::class.java)
        `when`(adopted.nowPlayingSnapshot()).thenReturn(CarPlayNowPlaying())
        val adoptedSink = mock(AndroidMediaSink::class.java)
        CarPlayBackgroundSession.store(adopted, adoptedSink, size.width, size.height, Any(),
            CarPlaySessionDisplay(size.width, size.height, 0, false, false, size.width, size.height)) { it() }

        assertTrue(ReflectionHelpers.callInstanceMethod(host, "adoptBackgroundSession"))
        assertNull("onStop must not invalidate the adopted callbacks as pending preparation", get<Any?>("preparingRequest"))
        val generation = get<Int>("restartGeneration")
        loop.idle()

        assertEquals(generation, get<Int>("restartGeneration"))
        assertSame(adopted, get<CarPlayController>("controller"))
        assertSame(adoptedSink, get<AndroidMediaSink>("sink"))
        assertSame(adopted, CarPlayBackgroundSession.snapshot()!!.controller)
        assertTrue(CarPlayBackgroundSession.isOwner(host))
        assertReleased(requireNotNull(created.get()))
        verify(adopted, never()).close()
        verify(adoptedSink, never()).close()
    }

    private fun observePreparedSink(): AtomicReference<AndroidMediaSink> {
        val created = AtomicReference<AndroidMediaSink>()
        host.sessionFactory = CarPlayHostSessionFactory { stage, sink ->
            if (stage == CarPlayHostSessionFactory.Stage.PREPARED) created.set(sink)
        }
        return created
    }

    private fun assertReleased(sink: AndroidMediaSink) {
        assertTrue("Unused sink's worker executor must be shut down",
            ReflectionHelpers.getField<ExecutorService>(sink, "recoveryExecutor").isShutdown)
        assertTrue(ReflectionHelpers.getField<Boolean>(sink, "audioClosed"))
        assertTrue(ReflectionHelpers.getField<Boolean>(sink, "videoClosed"))
        assertTrue(sink.awaitVideoReleased(0))
    }

    @Test fun blockedPreparationLeavesTheMainLooperFreeAndAcceptsOnlyTheCompleteResult() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val progressed = CountDownLatch(1)
        val preparationThread = AtomicReference<Thread>()
        host.sessionFactory = CarPlayHostSessionFactory { stage, _ ->
            if (stage == CarPlayHostSessionFactory.Stage.PREPARING) {
                preparationThread.set(Thread.currentThread())
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS)) { "test did not release preparation" }
            }
        }
        try {
            start()
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            get<Handler>("mainHandler").post { progressed.countDown() }
            loop.idle()
            assertEquals("Main callback ran while preparation was still blocked", 0L, progressed.count)
            assertEquals(1L, release.count)
            assertNotSame(Looper.getMainLooper().thread, preparationThread.get())
            assertNoInstance()
            assertTrue(controllers.constructed().isEmpty())
        } finally {
            release.countDown()
        }
        get<ExecutorService>("preparationExecutor").submit {}.get(10, TimeUnit.SECONDS)
        loop.idle()
        val snapshot = requireNotNull(CarPlayBackgroundSession.snapshot())
        assertSame(get<AndroidMediaSink>("sink"), snapshot.sink)
        assertSame(controllers.constructed().single(), snapshot.controller)
        assertTrue(CarPlayBackgroundSession.isOwner(host))
        verify(snapshot.controller).start()
    }

    private fun assertNoInstance() {
        assertNull(get<Any?>("controller"))
        assertNull(get<Any?>("sink"))
        assertNull(get<Any?>("sessionDisplay"))
        assertNull(CarPlayBackgroundSession.snapshot())
        assertFalse(CarPlayBackgroundSession.hasSession())
    }

    private fun start() = ReflectionHelpers.callInstanceMethod<Void>(host, "startCarPlay",
        from(CarPlayHostActivity.DisplaySize::class.java, size))
    private fun set(name: String, value: Any?) = ReflectionHelpers.setField(host, name, value)
    private fun <T> get(name: String): T = ReflectionHelpers.getField(host, name)
}
