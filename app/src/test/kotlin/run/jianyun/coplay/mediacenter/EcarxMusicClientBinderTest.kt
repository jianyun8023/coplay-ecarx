package run.jianyun.coplay.mediacenter

import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import run.jianyun.coplay.MediaPowerDiagnostics
import run.jianyun.coplay.media.MediaPresence
import run.jianyun.coplay.media.OwnershipView
import run.jianyun.coplay.airplay.CarPlayMediaButton
import run.jianyun.coplay.media.CarPlayNowPlaying
import run.jianyun.coplay.mediacenter.EcarxMediaCenterTransportTest.InMusicService
import run.jianyun.coplay.mediacenter.EcarxMediaCenterTransportTest.Platform
import run.jianyun.coplay.mediacenter.EcarxMediaCenterTransportTest.Service
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class EcarxMusicClientBinderTest {
    private companion object {
        val present: OwnershipView = OwnershipView.capture(null, MediaPresence())
    }
    private val context get() = RuntimeEnvironment.getApplication()
    private val track = CarPlayNowPlaying(title = "Actual title", artist = "Actual artist", album = "Actual album",
        durationMillis = 120_000, elapsedMillis = 42_000, playing = true)
    private val calls = mutableListOf<Int>()
    private val offMain = mutableListOf<Int>()
    private var accept = true

    @Before fun resetBefore() { MediaPowerDiagnostics.resetForTest() }
    @After fun resetAfter() { MediaPowerDiagnostics.resetForTest() }

    @Test fun interfaceTransactionIsAnsweredBySuperWithTheDescriptor() {
        val (t, p) = registered(); val binder = music(p)
        assertEquals(1598968902, IBinder.INTERFACE_TRANSACTION)
        assertEquals(EcarxMusicClientBinder.DESCRIPTOR, binder.interfaceDescriptor)
        assertNull(binder.queryLocalInterface(EcarxMusicClientBinder.DESCRIPTOR))
        val reply = Parcel.obtain()
        assertTrue(binder.transact(IBinder.INTERFACE_TRANSACTION, Parcel.obtain(), reply, 0))
        assertEquals(EcarxMusicClientBinder.DESCRIPTOR, reply.readString())
        t.unregister(); t.close()
    }

    @Test fun everyDefinedCodeWritesNoExceptionAndItsReply() {
        val (t, p) = registered(); assertTrue(t.publish(track, null)); val binder = music(p)
        for (code in 1..4) transact(binder, code).expect(true)
        transact(binder, 8) { writeInt(6) }.expect(true)
        transact(binder, 8) { writeInt(1) }.expect(false)
        transact(binder, 10).run { readException(); assertSame(p.service.wirePlayback, readStrongBinder()); done() }
        transact(binder, 11).run { readException(); assertArrayEquals(intArrayOf(6), createIntArray()); done() }
        transact(binder, 12).run { readException(); assertEquals(6, readInt()); done() }
        transact(binder, 13).run { readException(); assertEquals(42_000L, readLong()); done() }
        transact(binder, 14) { writeInt(6) }.run {
            readException(); assertEquals(1, readInt()); assertEquals(1, readInt())
            assertEquals("Actual title", readString()); assertEquals(120_000L, readLong()); done()
        }
        transact(binder, 14) { writeInt(1) }.run { readException(); assertEquals(0, readInt()); done() }
        transact(binder, 9) { writeInt(1); writeString("unparsed media") }.expect(false)
        transact(binder, 17) { writeInt(6); writeString(null) }.expect(false)
        transact(binder, 19) { writeStrongBinder(Binder()) }.expect(false)
        transact(binder, 20) { writeStrongBinder(Binder()) }.expect(false)
        transact(binder, 21) { writeInt(6); writeString("media") }.expect(false)
        transact(binder, 25) { writeString(context.packageName) }.noExceptionOnly()
        transact(binder, 26).expect(false)
        for (code in listOf(5, 6, 7, 15, 16, 18, 22, 23, 24)) transact(binder, code) { writeInt(1); writeInt(1) }.expect(false)
        idle()
        assertEquals(listOf(CarPlayMediaButton.PLAY, CarPlayMediaButton.PAUSE, CarPlayMediaButton.NEXT,
            CarPlayMediaButton.PREVIOUS, EcarxMediaCenterTransport.SELECT_SOURCE), calls)
        t.unregister(); t.close()
    }

    @Test fun replyDataFollowsTheLatestPublicationAndClear() {
        val (t, p) = registered(); val binder = music(p)
        assertTrue(t.publish(track.copy(title = "Next", elapsedMillis = 7_000), null))
        transact(binder, 13).run { readException(); assertEquals(7_000L, readLong()) }
        transact(binder, 14) { writeInt(6) }.run { readException(); assertEquals(1, readInt()); readInt(); assertEquals("Next", readString()) }
        t.clear()
        transact(binder, 13).run { readException(); assertEquals(0L, readLong()) }
        transact(binder, 14) { writeInt(6) }.run { readException(); assertEquals(0, readInt()) }
        t.unregister(); t.close()
    }

    @Test fun commandRepliesComeFromTheTransportCallbackOnTheCallingThread() {
        val (t, p) = registered(); val binder = music(p)
        val worker = Executors.newSingleThreadExecutor()
        try {
            worker.submit {
                for (code in 1..4) transact(binder, code).expect(true)
                transact(binder, 8) { writeInt(6) }.expect(true)
            }.get(3, TimeUnit.SECONDS)
        } finally { worker.shutdownNow() }
        val all = listOf(CarPlayMediaButton.PLAY, CarPlayMediaButton.PAUSE, CarPlayMediaButton.NEXT,
            CarPlayMediaButton.PREVIOUS, EcarxMediaCenterTransport.SELECT_SOURCE)
        assertEquals(all, calls)
        assertEquals(all, offMain)
        t.unregister(); t.close()
    }

    @Test fun aRejectedCommandOrSelectionIsReportedAsNotHandled() {
        accept = false
        val (t, p) = registered(); val binder = music(p)
        for (code in 1..4) transact(binder, code).expect(false)
        transact(binder, 8) { writeInt(6) }.expect(false)
        assertEquals(listOf(CarPlayMediaButton.PLAY, CarPlayMediaButton.PAUSE, CarPlayMediaButton.NEXT,
            CarPlayMediaButton.PREVIOUS, EcarxMediaCenterTransport.SELECT_SOURCE), calls)
        t.unregister(); t.close()
    }

    @Test fun callbacksFromAnOlderRegistrationAreDropped() {
        val (old, oldPlatform) = registered(); val stale = music(oldPlatform)
        transact(stale, 3).expect(true)
        assertTrue(old.unregister()); old.close()
        assertEquals(listOf(CarPlayMediaButton.NEXT), calls)
        calls.clear()
        transact(stale, 1).expect(false)
        transact(stale, 8) { writeInt(6) }.expect(false)
        transact(stale, 10).run { readException(); assertNull(readStrongBinder()) }
        transact(stale, 11).run { readException(); assertArrayEquals(intArrayOf(), createIntArray()) }
        transact(stale, 12).run { readException(); assertEquals(-1, readInt()) }
        transact(stale, 13).run { readException(); assertEquals(0L, readLong()) }
        transact(stale, 14) { writeInt(6) }.run { readException(); assertEquals(0, readInt()) }
        val (current, platform) = registered(); val fresh = music(platform)
        assertNotSame(stale, fresh)
        transact(stale, 2).expect(false)
        transact(fresh, 2).expect(true)
        idle()
        assertEquals(listOf(CarPlayMediaButton.PAUSE), calls)
        platform.connection!!.onServiceDisconnected(MediaCenterProbe.component)
        transact(fresh, 4).expect(false)
        idle()
        assertEquals(listOf(CarPlayMediaButton.PAUSE), calls)
        current.unregister(); current.close()
    }

    @Test fun focusChangeSourceChangeAndExitOnlyLog() {
        val (t, p) = registered(); val binder = music(p)
        transact(binder, 25) { writeString(context.packageName) }.noExceptionOnly()
        transact(binder, 17) { writeInt(6); writeString(null) }.expect(false)
        transact(binder, 26).expect(false)
        idle()
        assertTrue(calls.isEmpty())
        assertEquals(0, p.service.claims)
        assertTrue(t.registered)
        val report = MediaPowerDiagnostics.report()
        assertTrue(report.any { "onMediaCenterFocusChanged previous=${context.packageName}" in it })
        assertTrue(report.any { "onSourceChanged type=6" in it })
        assertTrue(report.any { "onExit" in it })
        t.unregister(); t.close()
    }

    @Test fun undefinedCodesGoToSuperAndWrongDescriptorsAreRejected() {
        val (t, p) = registered(); val binder = music(p)
        for (code in listOf(0, 27, IBinder.FIRST_CALL_TRANSACTION + 100)) {
            val reply = Parcel.obtain()
            assertFalse(binder.transact(code, token(), reply, 0))
            assertEquals(0, reply.dataSize())
        }
        val reply = Parcel.obtain()
        binder.transact(1, Parcel.obtain().apply { writeInterfaceToken("ecarx.xsf.mediacenter.IOther") }, reply, 0)
        try { reply.readException(); fail() } catch (_: SecurityException) { }
        idle()
        assertTrue(calls.isEmpty())
        t.unregister(); t.close()
    }

    @Test fun registerInMusicUsesTheRealPackageAndANewBinderPerRegistration() {
        val (first, p1) = registered(); val s1 = p1.service as InMusicService
        assertEquals(1, s1.inMusicRegistrations); assertEquals(0, s1.registrations); assertNull(s1.client)
        assertEquals(context.packageName, s1.packageName)
        assertArrayEquals(intArrayOf(6), s1.sourceList)
        assertTrue(first.registered)
        assertTrue(MediaPowerDiagnostics.report().any { "register registerInMusic package=${context.packageName}" in it })
        assertTrue(first.unregister()); first.close()
        val (second, p2) = registered()
        assertNotSame(s1.musicClient, music(p2))
        second.unregister(); second.close()
    }

    @Test fun missingContractFallsBackToRegisterMusicOnTheSameTransport() {
        val missingMethod = Platform(Service())
        assertNull(missingMethod.contract().music)
        assertTrue(missingMethod.contract().musicUnavailable.startsWith("NoSuchMethodException"))
        val legacy = transport(missingMethod).apply { connect(); register(track, null) }
        assertEquals(1, missingMethod.service.registrations); assertNotNull(missingMethod.service.client)
        assertTrue(MediaPowerDiagnostics.report().any { "register registerMusic contract=NoSuchMethodException" in it })
        legacy.unregister(); legacy.close()
        val service = InMusicService()
        val missingClass = Platform(service, EcarxMediaCenterTransportTest.inMusicTypes().copy(musicStub = null))
        val t = transport(missingClass).apply { connect(); register(track, null) }
        assertTrue(t.registered)
        assertEquals(0, service.inMusicRegistrations); assertEquals(1, service.registrations)
        t.unregister(); t.close()
    }

    @Test fun throwingOrTokenlessRegisterInMusicStaysUncertainAndNeverRegistersTwice() {
        for (configure in listOf<(InMusicService) -> Unit>({ it.inMusicError = true }, { it.inMusicToken = false })) {
            val service = InMusicService().apply(configure)
            val platform = Platform(service)
            var transports = 0
            val engine = MediaCenterSessionEngine(Executor { it.run() }, { _, valid ->
                transports++
                EcarxMediaCenterTransport(context, { calls += it; true }, valid, platform)
            })
            val owner = Any()
            engine.update(MediaCenterSessionEngine.Desired(owner, track, null, present) { true })
            repeat(3) { engine.tick() }
            assertTrue(engine.snapshot().uncertain)
            assertFalse(engine.ownsCallbacks(owner))
            assertEquals(1, transports)
            assertEquals(1, service.inMusicRegistrations); assertEquals(0, service.registrations)
            assertNull(service.client)
        }
    }

    private fun transport(platform: Platform) = EcarxMediaCenterTransport(context, { command ->
        if (Looper.myLooper() !== Looper.getMainLooper()) offMain += command
        calls += command; accept
    }, { true }, platform)

    private fun registered(): Pair<EcarxMediaCenterTransport, Platform> {
        val platform = Platform(InMusicService())
        return transport(platform).apply { connect(); register(track, null) } to platform
    }

    private fun music(platform: Platform): IBinder = checkNotNull((platform.service as InMusicService).musicClient)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()


    private fun token(): Parcel = Parcel.obtain().apply { writeInterfaceToken(EcarxMusicClientBinder.DESCRIPTOR) }

    private fun transact(binder: IBinder, code: Int, write: Parcel.() -> Unit = {}): Parcel {
        val reply = Parcel.obtain()
        assertTrue(binder.transact(code, token().apply(write), reply, 0))
        return reply
    }

    private fun Parcel.expect(value: Boolean) {
        readException(); assertEquals(if (value) 1 else 0, readInt()); done()
    }

    private fun Parcel.noExceptionOnly() {
        assertEquals(4, dataSize()); readException(); done()
    }

    private fun Parcel.done() = assertEquals(0, dataAvail())
}
