package run.jianyun.coplay

import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.orchestration.CarPlayController
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CarPlayBackgroundSessionTest {
    private val display = CarPlaySessionDisplay(800, 480, 0, true, true, 800, 480)
    private val stops = mutableListOf<DeferredStop>()

    @Before fun setup() { CarPlayBackgroundSession.clear() }

    @Test fun destroyedOwnerDetachesWithoutLosingTheAdoptableSession() {
        val owner = Any()
        val controller = mock(CarPlayController::class.java)
        store(controller, owner)
        val before = CarPlayBackgroundSession.snapshot()!!
        CarPlayBackgroundSession.detachHost(owner, org.robolectric.RuntimeEnvironment.getApplication())
        assertFalse(CarPlayBackgroundSession.isOwner(owner))
        assertSame(controller, CarPlayBackgroundSession.snapshot()!!.controller)
        org.mockito.Mockito.verify(before.sink).setScreenStreamActiveChangedListener(null)
        val replacement = Any()
        store(controller, replacement)
        CarPlayBackgroundSession.detachHost(owner, org.robolectric.RuntimeEnvironment.getApplication())
        assertTrue(CarPlayBackgroundSession.isOwner(replacement))
    }

    @Test fun destroyedOwnerReleasesAnEmptyRestartSlot() {
        val owner = Any()
        val controller = mock(CarPlayController::class.java)
        store(controller, owner)
        CarPlayBackgroundSession.clear(controller, keepOwner = true)
        assertTrue(CarPlayBackgroundSession.hasSession())
        CarPlayBackgroundSession.detachHost(owner, org.robolectric.RuntimeEnvironment.getApplication())
        assertFalse(CarPlayBackgroundSession.hasSession())
        assertFalse(CarPlayBackgroundSession.isOwner(owner))
    }
    @After fun cleanup() {
        stops.forEach { it.done?.invoke() }
        CarPlayBackgroundSession.clear()
    }

    @Test fun replacementStopHasItsOwnActionAndWaiters() {
        val a = mock(CarPlayController::class.java)
        val b = mock(CarPlayController::class.java)
        val stopA = store(a)
        val completed = mutableListOf<String>()
        CarPlayBackgroundSession.stop { completed += "a1" }
        CarPlayBackgroundSession.stop { completed += "a2" }
        val stopB = store(b)
        CarPlayBackgroundSession.stop { completed += "b" }
        assertEquals(1, stopA.calls)
        assertEquals(1, stopB.calls)

        CarPlayBackgroundSession.clear(a)
        stopA.done!!()
        stopA.done!!()
        assertEquals(listOf("a1", "a2"), completed)
        assertSame(b, CarPlayBackgroundSession.snapshot()!!.controller)
        stopB.done!!()
        stopB.done!!()
        assertEquals(listOf("a1", "a2", "b"), completed)
    }

    @Test fun adoptingTheSameControllerJoinsItsInFlightStop() {
        val controller = mock(CarPlayController::class.java)
        val original = store(controller)
        var completed = 0
        CarPlayBackgroundSession.stop { completed++ }
        val newOwner = Any()
        val adopted = store(controller, newOwner)
        CarPlayBackgroundSession.stop { completed++ }
        assertTrue(CarPlayBackgroundSession.isOwner(newOwner))
        assertEquals(1, original.calls)
        assertEquals(0, adopted.calls)
        assertEquals(0, completed)
        original.done!!()
        assertEquals(2, completed)
        CarPlayBackgroundSession.stop { completed++ }
        assertEquals(1, adopted.calls)
        original.done!!()
        assertEquals(2, completed)
        adopted.done!!()
        adopted.done!!()
        assertEquals(3, completed)
    }

    @Test fun completedStopStartsANewBatchWithoutReusingItsWaiters() {
        val stop = store(mock(CarPlayController::class.java))
        val completed = mutableListOf<String>()
        val completions = mutableListOf<() -> Unit>()
        for (batch in 1..3) {
            CarPlayBackgroundSession.stop { completed += "$batch-first" }
            CarPlayBackgroundSession.stop { completed += "$batch-second" }
            assertEquals(batch, stop.calls)
            completions.forEach { it() }
            assertEquals((1 until batch).flatMap { listOf("$it-first", "$it-second") }, completed)
            completions += stop.done!!
            stop.done!!()
            stop.done!!()
            assertEquals((1..batch).flatMap { listOf("$it-first", "$it-second") }, completed)
        }
    }

    @Test fun clearDoesNotLoseWaitersOrSameControllerStopIdentity() {
        val controller = mock(CarPlayController::class.java)
        val original = store(controller)
        var completed = 0
        CarPlayBackgroundSession.stop { completed++ }
        CarPlayBackgroundSession.clear(controller)
        assertTrue(CarPlayBackgroundSession.hasSession())
        CarPlayBackgroundSession.stop { completed++ }
        val adopted = store(controller)
        CarPlayBackgroundSession.stop { completed++ }
        assertEquals(0, adopted.calls)
        CarPlayBackgroundSession.clear(controller)
        original.done!!()
        original.done!!()
        assertEquals(3, completed)
        assertFalse(CarPlayBackgroundSession.hasSession())
    }

    @Test fun replacementCanCompleteFirstWithoutSettlingOlderWaiters() {
        val stopA = store(mock(CarPlayController::class.java))
        val completed = mutableListOf<String>()
        CarPlayBackgroundSession.stop { completed += "a" }
        CarPlayBackgroundSession.clear()
        val stopB = store(mock(CarPlayController::class.java))
        CarPlayBackgroundSession.stop { completed += "b" }
        stopB.done!!()
        assertEquals(listOf("b"), completed)
        CarPlayBackgroundSession.clear()
        stopA.done!!()
        assertEquals(listOf("b", "a"), completed)
        assertFalse(CarPlayBackgroundSession.hasSession())
    }

    @Test fun completionCanReenterAndRegisterAnotherStop() {
        val original = store(mock(CarPlayController::class.java))
        lateinit var replacement: DeferredStop
        var completed = 0
        CarPlayBackgroundSession.stop {
            assertFalse(Thread.holdsLock(CarPlayBackgroundSession))
            replacement = store(mock(CarPlayController::class.java))
            CarPlayBackgroundSession.stop { completed++ }
        }
        original.done!!()
        original.done!!()
        assertEquals(1, replacement.calls)
        assertEquals(0, completed)
        replacement.done!!()
        assertEquals(1, completed)
    }

    private fun store(controller: CarPlayController, owner: Any = Any()): DeferredStop {
        val stop = DeferredStop().also(stops::add)
        CarPlayBackgroundSession.store(controller, mock(AndroidMediaSink::class.java), 800, 480, owner, display, stop::invoke)
        return stop
    }

    private class DeferredStop {
        var calls = 0
        var done: (() -> Unit)? = null
        fun invoke(completion: () -> Unit) {
            assertFalse(Thread.holdsLock(CarPlayBackgroundSession))
            calls++
            done = completion
        }
    }
}
