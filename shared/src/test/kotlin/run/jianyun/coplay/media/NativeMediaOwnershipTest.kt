package run.jianyun.coplay.media

import run.jianyun.coplay.airplay.CarPlayMediaButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeMediaOwnershipTest {
    private fun facts(now: Long, suspended: Boolean = false) = OwnershipFacts(suspended, now)

    private fun displacedPresence(): MediaPresence {
        val presence = MediaPresence()
        val (ownership, _) = MediaOwnership.start(presence, facts(0))
        ownership.focusLost(presence, facts(1, suspended = true))
        assertTrue(presence.displaced)
        return presence
    }

    @Test fun presentSessionStartResetsAStaleSuspensionAndIgnoresItsOwnStaleFact() {
        val presence = MediaPresence()
        val (ownership, effects) = MediaOwnership.start(presence, facts(1, suspended = true))
        assertEquals(OwnershipEffects(sessionReset = true), effects)
        assertEquals(OwnershipEffects(), ownership.nowPlaying(presence, true, 0, "song", null, null, facts(2, suspended = true)))
        assertFalse(presence.displaced)
        assertEquals(OwnershipEffects(), MediaOwnership.start(presence, facts(1)).second)
    }

    @Test fun focusLossPausesRetriesOnceAndDisplacesUntilAUserResume() {
        val presence = MediaPresence()
        val (ownership, _) = MediaOwnership.start(presence, facts(0))
        ownership.nowPlaying(presence, true, 0, "song", null, "artist", facts(10))
        val lost = ownership.focusLost(presence, facts(20, suspended = true))
        assertTrue(lost.sendPause && lost.yieldSource && lost.presenceChanged)
        val timer = lost.schedule!!
        assertEquals(OwnershipTimer.PAUSE_TIMEOUT, timer.timer)
        assertEquals(2_000L, timer.delayMillis)
        assertTrue(presence.displaced)
        val retry = ownership.timer(presence, timer.timer, timer.generation, facts(2_020, suspended = true))
        assertTrue(retry.sendPause)
        assertEquals(OwnershipEffects(), ownership.timer(presence, timer.timer, timer.generation, facts(2_030, true)))
        val last = ownership.timer(presence, retry.schedule!!.timer, retry.schedule!!.generation, facts(4_020, true))
        assertEquals(OwnershipEffects(), last)
        val resumed = ownership.userResume(presence, facts(5_000, suspended = true))
        assertEquals(OwnershipEffects(sendPlay = true, resumeOutput = true, reclaim = true, presenceChanged = true), resumed)
        assertFalse(presence.displaced)
    }

    @Test fun displacementSurvivesSessionEndHoldsTheNextSessionAndOnlyExitClearsIt() {
        val presence = displacedPresence()
        assertEquals(OwnershipEffects(), MediaOwnership.end(presence))
        assertEquals(OwnershipEffects(suspendOutput = true), MediaOwnership.outputAttached(presence))
        val (held, effects) = MediaOwnership.start(presence, facts(3, suspended = true))
        assertTrue(effects.suspendOutput && effects.yieldSource && !effects.sessionReset)
        assertEquals(OwnershipSchedule(OwnershipTimer.SETTLE_CHECK, 5_000, 1), effects.schedule)
        assertTrue(held.mediaStreamStarted(presence, facts(4, suspended = true)).sendPause)
        assertFalse(held.mediaStreamEnded(presence, facts(5, suspended = true)).sendPause)
        assertTrue(presence.userExit())
        assertFalse(presence.displaced)
        assertFalse(presence.userExit())
        assertEquals(OwnershipEffects(sessionReset = true), MediaOwnership.end(presence))
        assertEquals(OwnershipEffects(), MediaOwnership.outputAttached(presence))
    }

    @Test fun routeReadsTheCapturedViewAndTheCallSiteFacts() {
        val headUnit = MediaKeyFacts(headUnitKeys = true, headUnitRegistered = true, schedulerSuspended = false, foreignMusic = false)
        val presence = MediaPresence()
        val (active, _) = MediaOwnership.start(presence, facts(0))
        val open = OwnershipView.capture(active, presence)
        assertEquals(MediaKeyRoute.FORWARD, MediaOwnership.route(open, MediaKeyInput.HeadUnitPlay, headUnit))
        assertEquals(MediaKeyRoute.SELECT, MediaOwnership.route(open, MediaKeyInput.HeadUnitSourceSelect, headUnit))
        assertEquals(MediaKeyRoute.DROP,
            MediaOwnership.route(open, MediaKeyInput.VehicleKey(CarPlayMediaButton.NEXT, headUnitHandles = true), headUnit))
        assertEquals(MediaKeyRoute.FORWARD,
            MediaOwnership.route(open, MediaKeyInput.VehicleKey(CarPlayMediaButton.NEXT, headUnitHandles = false), headUnit))
        active.focusLost(presence, facts(1, suspended = true))
        assertEquals(MediaKeyRoute.SELECT, MediaOwnership.route(open, MediaKeyInput.HeadUnitSourceSelect, headUnit))
        val yielded = OwnershipView.capture(active, presence)
        assertEquals(MediaKeyRoute.RESUME_THEN_PLAY, MediaOwnership.route(yielded, MediaKeyInput.HeadUnitPlay, headUnit))
        assertEquals(MediaKeyRoute.RESUME_THEN_PLAY, MediaOwnership.route(yielded, MediaKeyInput.HeadUnitSourceSelect, headUnit))
        assertEquals(MediaKeyRoute.DROP, MediaOwnership.route(yielded, MediaKeyInput.SystemPause, headUnit))
        assertEquals(MediaKeyRoute.RESUME_THEN_PLAY,
            MediaOwnership.route(yielded, MediaKeyInput.ReceiverUi(CarPlayMediaButton.PLAY_PAUSE), headUnit))
        assertEquals(MediaKeyRoute.DROP, MediaOwnership.route(yielded, MediaKeyInput.ReceiverUi(CarPlayMediaButton.NEXT), headUnit))
        val android = headUnit.copy(headUnitKeys = false, headUnitRegistered = false)
        assertEquals(MediaKeyRoute.RESUME_THEN_PLAY,
            MediaOwnership.route(yielded, MediaKeyInput.VehicleKey(CarPlayMediaButton.PLAY, headUnitHandles = true), android))
        assertEquals(MediaKeyRoute.DROP,
            MediaOwnership.route(yielded, MediaKeyInput.VehicleKey(CarPlayMediaButton.PREVIOUS, headUnitHandles = true), android))
        val noSession = OwnershipView.capture(null, presence)
        assertEquals(MediaKeyRoute.DROP, MediaOwnership.route(noSession, MediaKeyInput.HeadUnitSkip, headUnit))
    }

    @Test fun nowPlayingWithoutElapsedPassesMissingValueAndTrackChangesRebaseline() {
        val presence = MediaPresence()
        val (ownership, _) = MediaOwnership.start(presence, facts(0))
        ownership.nowPlaying(presence, false, null, "a", null, null, facts(1))
        ownership.focusLost(presence, facts(2, suspended = true))
        val candidate = ownership.nowPlaying(presence, true, -7, "a", null, null, facts(500, suspended = true))
        assertEquals(OwnershipTimer.SUSTAIN_CHECK, candidate.schedule!!.timer)
        assertNull(ownership.nowPlaying(presence, true, null, "b", "album", null, facts(600, true)).schedule)
        val sustained = ownership.timer(presence, OwnershipTimer.SUSTAIN_CHECK, candidate.schedule!!.generation, facts(1_700, true))
        assertEquals(OwnershipTimer.SUSTAIN_CHECK, sustained.schedule!!.timer)
        val resumed = ownership.timer(presence, OwnershipTimer.SUSTAIN_CHECK, sustained.schedule!!.generation, facts(2_900, true))
        assertTrue(resumed.resumeOutput && resumed.reclaim && !resumed.sendPlay)
    }

    @Test fun publicationHoldFollowsTheViewAndCommitsMaskedPlaying() {
        val owner = PlaybackMetadataCore.publicationCreate()
        val track = CarPlayNowPlaying(title = "song", playing = true, sourceApp = "music")
        val displaced = OwnershipView.capture(null, displacedPresence())
        val held = PlaybackMetadataCore.publicationPlan(owner, track, null, false, displaced)
        assertFalse(held.requestPlay)
        assertTrue(held.publishMetadata)
        assertFalse(held.publishPlaying)
        PlaybackMetadataCore.publicationCommit(owner, track.copy(playing = held.publishPlaying), null)
        assertFalse(PlaybackMetadataCore.publicationPlan(owner, track, null, false, displaced).publishMetadata)
        assertTrue(PlaybackMetadataCore.publicationPlan(owner, track, null, true, displaced).requestPlay)
        val released = PlaybackMetadataCore.publicationPlan(owner, track, null, false, OwnershipView.capture(null, MediaPresence()))
        assertTrue(released.requestPlay && released.publishMetadata && released.publishPlaying)
    }

    @Test fun capturedViewsAreSnapshotsOfTheTokens() {
        val presence = MediaPresence()
        val before = OwnershipView.capture(null, presence)
        val (ownership, _) = MediaOwnership.start(presence, facts(0))
        ownership.focusLost(presence, facts(1, suspended = true))
        val owner = PlaybackMetadataCore.publicationCreate()
        val track = CarPlayNowPlaying(title = "song", playing = true, sourceApp = "music")
        assertTrue(PlaybackMetadataCore.publicationPlan(owner, track, null, false, before).publishPlaying)
        assertFalse(PlaybackMetadataCore.publicationPlan(owner, track, null, false,
            OwnershipView.capture(ownership, presence)).publishPlaying)
    }

    @Test fun autoPlayGivesUpWhileDisplacedWithoutChangingTheCheckBudget() {
        val recovery = AutoPlayRecovery()
        val present = OwnershipView.capture(null, MediaPresence())
        recovery.reset()
        assertEquals(AutoPlayRecovery.Action.WAIT, recovery.check(true, present))
        assertEquals(AutoPlayRecovery.Action.GIVE_UP, recovery.check(false, OwnershipView.capture(null, displacedPresence())))
        assertEquals(1, recovery.checks)
        recovery.reset()
        assertEquals(AutoPlayRecovery.Action.SEND, recovery.check(false, present))
    }
}
