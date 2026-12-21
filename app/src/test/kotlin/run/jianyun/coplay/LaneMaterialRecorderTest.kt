// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.graphics.BitmapFactory
import android.graphics.Color
import java.nio.ByteBuffer
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import run.jianyun.coplay.hud.LaneVisionStatus
import run.jianyun.coplay.hud.LaneVisionStatus.JunctionCue
import run.jianyun.coplay.hud.LaneVisionStatus.Maneuver
import run.jianyun.coplay.hud.LaneVisionStatus.State
import run.jianyun.coplay.iap2.message.LaneGuidanceLane

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LaneMaterialRecorderTest {
    @get:Rule val folder = TemporaryFolder()
    private val store by lazy { LaneMaterialStore(folder.root, reserve = 0) }
    private var now = 1_000_000_000L
    private val jobs = ArrayDeque<Runnable>()
    private val recorder by lazy { LaneMaterialRecorder(store, Executor { jobs.addLast(it) }, { throw it }, { now }) }
    private val straight = listOf(LaneGuidanceLane(1, 2, emptyList(), 0))

    private fun sample(red: Int, state: State, ticket: Long = 1L, lanes: List<LaneGuidanceLane> = straight,
        intervalNs: Long = 500_000_000, delayNs: Long = 0, cue: JunctionCue = JunctionCue.NONE,
        turn: Maneuver? = null) {
        now += intervalNs
        val captured = now
        val rgba = ByteBuffer.allocateDirect(20)
        repeat(2) { row ->
            rgba.position(row * 12)
            repeat(2) { rgba.put(red.toByte()).put(32).put(8).put(-1) }
        }
        rgba.rewind()
        recorder.capture(ticket, now, 2, 2, 12, rgba)
        assertEquals(0, rgba.position())
        rgba.put(0, 0)
        now += delayNs
        recorder.onResult(ticket, captured, LaneVisionStatus(state, junctionCue = cue, maneuver = turn),
            if (state == State.CONFIRMED) lanes else emptyList())
    }

    private fun write() {
        while (jobs.isNotEmpty()) jobs.removeFirst().run()
    }

    private fun reds(event: LaneMaterialStore.Event) = event.files.filter { it.extension == "png" }.map {
        Color.red(BitmapFactory.decodeFile(it.path).getPixel(0, 0))
    }

    @Test fun oneJunctionSurvivesAStopAndChangingLayoutsWithoutRepeatingOnTheSameTurn() {
        val turn = Maneuver(1, 7, 150)
        recorder.poll(1)
        sample(10, State.SEARCHING, turn = turn)
        sample(20, State.SEARCHING, cue = JunctionCue.GREEN_ROUTE, turn = turn)
        sample(30, State.SEARCHING, cue = JunctionCue.DIAGRAM, turn = turn)
        sample(40, State.SEARCHING, cue = JunctionCue.DASHBOARD, turn = turn)
        sample(50, State.SEARCHING, turn = turn)
        repeat(130) { sample(60, State.SEARCHING, cue = JunctionCue.STREET_PHOTO, turn = turn) }
        sample(70, State.SEARCHING, turn = turn)
        sample(80, State.SEARCHING, turn = turn)
        write()
        val first = store.snapshot().single()
        assertTrue(first.name.endsWith("-junction"))
        assertEquals(listOf(10, 20, 40, 80), reds(first))
        assertTrue(first.directory.resolve("event.txt").readText().contains("junction=GREEN_ROUTE turn=7 meters=150"))
        recorder.poll(2)
        repeat(5) { sample(90, State.SEARCHING, 2, cue = JunctionCue.DIAGRAM, turn = turn.copy(distanceMeters = 30)) }
        recorder.poll(3)
        repeat(3) { sample(100 + it, State.SEARCHING, 3, cue = JunctionCue.BLUE_ROUTE, turn = turn.copy(index = 8)) }
        recorder.close()
        write()
        assertEquals(listOf(listOf(10, 20, 40, 80), listOf(100, 102)), store.snapshot().map(::reds))
        assertEquals(0, recorder.dropped)
    }

    @Test fun anUnrecognizedExpansionNeedsACompactPredecessorAndANearbyManeuver() {
        val turn = Maneuver(4, 3, 500)
        recorder.poll(1)
        for (far in listOf(null, turn.copy(distanceMeters = 501), turn.copy(distanceMeters = -1))) {
            sample(10, State.SEARCHING, cue = JunctionCue.COMPACT_CARD, turn = far)
            repeat(4) { sample(20, State.SEARCHING, cue = JunctionCue.EXPANDED_CARD, turn = far) }
        }
        repeat(3) { sample(30, State.SEARCHING, cue = JunctionCue.EXPANDED_CARD, turn = turn) }
        sample(40, State.SEARCHING, cue = JunctionCue.COMPACT_CARD, turn = turn)
        repeat(3) { sample(50 + it, State.SEARCHING, cue = JunctionCue.EXPANDED_CARD, turn = turn) }
        recorder.onResult(1, null, LaneVisionStatus(State.STALLED), emptyList())
        write()
        assertEquals(listOf(40, 50, 52), reds(store.snapshot().single()))
        assertFalse(recorder.receiving)
    }

    @Test fun transientCuesCannotBridgeAGapOrTicketChange() {
        recorder.poll(1)
        repeat(2) { sample(10, State.SEARCHING, cue = JunctionCue.GREEN_ROUTE) }
        sample(20, State.SEARCHING, intervalNs = 1_000_000_000, cue = JunctionCue.GREEN_ROUTE)
        sample(30, State.SEARCHING, cue = JunctionCue.GREEN_ROUTE)
        recorder.poll(2)
        repeat(2) { sample(40, State.SEARCHING, 2, cue = JunctionCue.BLUE_ROUTE) }
        sample(50, State.SEARCHING, 2)
        recorder.close()
        write()
        assertTrue(store.snapshot().isEmpty())
    }

    @Test fun laneLossAndJunctionCaptureKeepTheirOwnTimelines() {
        recorder.poll(1)
        sample(10, State.CONFIRMED)
        write()
        sample(20, State.SEARCHING, cue = JunctionCue.GREEN_ROUTE)
        sample(30, State.SEARCHING, cue = JunctionCue.GREEN_ROUTE)
        sample(40, State.CONFIRMED, cue = JunctionCue.DIAGRAM)
        sample(50, State.CONFIRMED)
        sample(60, State.CONFIRMED)
        write()
        assertEquals(listOf(10, 20, 30, 40), reds(store.snapshot().single { it.name.endsWith("-loss") }))
        assertEquals(listOf(10, 20, 40, 60), reds(store.snapshot().single { it.name.endsWith("-junction") }))
        assertEquals(0, recorder.dropped)
    }

    @Test fun manualMarkKeepsFourDistinctFramesEvenWhenAJunctionIsStillVisible() {
        recorder.poll(1)
        sample(10, State.SEARCHING)
        repeat(4) { sample(20 + it, State.SEARCHING, cue = JunctionCue.GREEN_ROUTE) }
        assertTrue(recorder.mark())
        repeat(3) { sample(24 + it, State.SEARCHING, cue = JunctionCue.GREEN_ROUTE) }
        recorder.close()
        write()
        assertEquals(listOf(23, 24, 25, 26), reds(store.snapshot().single { it.manual }))
        assertEquals(listOf(20, 22), reds(store.snapshot().single { !it.manual }))
        assertEquals(0, recorder.dropped)
    }

    @Test fun eventContainsTheCapturedPixelsAndRecoveryTimelineWithoutRowPadding() {
        recorder.poll(1)
        sample(10, State.CONFIRMED)
        write()
        sample(20, State.CONFIRMED)
        sample(30, State.SEARCHING)
        sample(40, State.CONFIRMING)
        sample(50, State.CONFIRMED)
        assertEquals(1, store.snapshot().size)
        write()
        val event = store.snapshot().single { it.name.endsWith("-loss") }
        val files = event.files.filter { it.extension == "png" }
        assertEquals(4, files.size)
        files.forEachIndexed { index, file ->
            val bitmap = BitmapFactory.decodeFile(file.path)
            val expected = Color.rgb(20 + index * 10, 32, 8)
            assertEquals(expected, bitmap.getPixel(0, 0))
            assertEquals(expected, bitmap.getPixel(1, 1))
        }
        val metadata = event.directory.resolve("event.txt").readText()
        assertTrue(metadata.contains(DiagnosticBuild.description))
        assertTrue(metadata.contains("ticket=1"))
        assertTrue(metadata.contains("sampleNs=2500000000 gapMs=500 state=SEARCHING"))
        assertTrue(metadata.contains("Z sampleNs="))
        assertTrue(metadata.contains("highlightAngle=0"))
    }

    @Test fun stalledWithoutAFrameRecordsTheGapAndNeverMixesDifferentTickets() {
        recorder.poll(1)
        sample(10, State.CONFIRMED)
        write()
        now += 1_500_000_000L
        recorder.onResult(1, null, LaneVisionStatus(State.STALLED), emptyList())
        sample(20, State.CONFIRMED)
        sample(30, State.SEARCHING)
        sample(40, State.CONFIRMED)
        recorder.poll(2)
        sample(50, State.CONFIRMED, ticket = 1)
        assertFalse(recorder.mark())
        write()
        val loss = store.snapshot().single { it.name.endsWith("-loss") }
        val text = loss.directory.resolve("event.txt").readText()
        assertTrue(text.contains("sampleNs=null gapMs=1500 state=STALLED"))
        assertTrue(text.contains("image=unavailable"))
        assertEquals(2, loss.files.count { it.extension == "png" })
    }

    @Test fun aStallRetainsLossEvidenceButCannotBeMarkedAsLive() {
        recorder.poll(1)
        sample(10, State.CONFIRMED)
        write()
        now += 1_500_000_000
        recorder.onResult(1, null, LaneVisionStatus(State.STALLED), emptyList())
        assertFalse(recorder.receiving)
        assertFalse(recorder.mark())
        sample(20, State.CONFIRMED)
        assertTrue(recorder.receiving)
        assertTrue(recorder.mark())
        recorder.close()
        write()
        val events = store.snapshot()
        val loss = events.single { it.name.endsWith("-loss") }
        assertEquals(2, loss.files.count { it.extension == "png" })
        assertTrue(loss.directory.resolve("event.txt").readText().contains("state=STALLED"))
        val marked = events.single { it.manual }
        assertEquals(Color.rgb(20, 32, 8), BitmapFactory.decodeFile(marked.directory.resolve("0.png").path).getPixel(0, 0))
    }

    @Test fun recognitionDelayDoesNotShortenTheManualFrameInterval() {
        recorder.poll(1)
        sample(10, State.SEARCHING)
        assertTrue(recorder.mark())
        sample(20, State.SEARCHING, intervalNs = 200_000_000, delayNs = 350_000_000)
        sample(30, State.SEARCHING, intervalNs = 50_000_000)
        recorder.close()
        write()
        val manual = store.snapshot().single()
        val colors = manual.files.filter { it.extension == "png" }.map {
            BitmapFactory.decodeFile(it.path).getPixel(0, 0)
        }
        assertEquals(listOf(Color.rgb(10, 32, 8), Color.rgb(30, 32, 8)), colors)
    }

    @Test fun manualCaptureDeduplicatesFramesAndFlushesOnStop() {
        recorder.poll(1)
        assertFalse(recorder.mark())
        sample(10, State.SEARCHING)
        assertTrue(recorder.mark())
        sample(10, State.SEARCHING)
        sample(20, State.SEARCHING)
        recorder.close()
        assertFalse(recorder.mark())
        write()
        val manual = store.snapshot().single()
        assertTrue(manual.manual)
        assertEquals(2, manual.files.count { it.extension == "png" })
    }

    @Test fun directionChangesAndDifferentReferencesHaveIndependentRateLimits() {
        recorder.poll(1)
        sample(10, State.CONFIRMED)
        write()
        val turn = listOf(LaneGuidanceLane(1, 2, emptyList(), 90))
        sample(20, State.CONFIRMED, lanes = turn)
        sample(30, State.CONFIRMED, lanes = turn)
        write()
        assertTrue(store.snapshot().any { it.name.endsWith("-changed") })
        now += 61_000_000_000
        sample(40, State.CONFIRMED, lanes = turn)
        write()
        assertEquals(2, store.snapshot().count { it.name.endsWith("-reference") })
    }

    @Test fun busyWriterDropsExtraWorkAndPreservesQueuedPixels() {
        recorder.poll(1)
        for (value in 1..3) {
            sample(10 * value, State.SEARCHING)
            assertTrue(recorder.mark())
            now += 3_000_000_000
            recorder.poll(1)
        }
        assertEquals(2, jobs.size)
        assertEquals(1, recorder.dropped)
        assertTrue(store.snapshot().isEmpty())
        write()
        val colors = store.snapshot().map { event ->
            BitmapFactory.decodeFile(event.directory.resolve("0.png").path).getPixel(1, 1)
        }
        assertEquals(listOf(Color.rgb(10, 32, 8), Color.rgb(20, 32, 8)), colors)
    }
}
