package run.jianyun.coplay

import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.widget.doOnTextChanged
import org.bouncycastle.asn1.ASN1Encodable
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import run.jianyun.coplay.app.AppServices
import run.jianyun.coplay.port.CarPlaySessionGateway
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import run.jianyun.coplay.airplay.CarPlayMediaButton
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.iap2.message.Iap2Messages
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.orchestration.CarPlayController
import run.jianyun.coplay.orchestration.CarPlayTransport
import run.jianyun.coplay.network.WirelessHotspotMode
import run.jianyun.coplay.ui.home.MediaCard
import run.jianyun.coplay.ui.home.HomeVehicleTelemetry
import run.jianyun.coplay.ui.home.NavigationCard
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN-w1920dp-h1080dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeConnectedStateTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @After fun tearDown() {
        CarPlayBackgroundSession.clear()
        CarPlayGlance.setConnected(false)
        MfiIdentityStore.directory(app.noBackupFilesDir).deleteRecursively()
        AppAppearanceRuntime.resetForTest()
    }

    private fun installSyntheticMfiIdentity() {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"))
        val pair = generator.generateKeyPair()
        val algorithm = AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256)
        val name = X500Name("CN=CoPlay synthetic test only")
        val tbs = V3TBSCertificateGenerator().apply {
            setSerialNumber(ASN1Integer(BigInteger.ONE))
            setSignature(algorithm)
            setIssuer(name)
            setSubject(name)
            setStartDate(Time(Date(0)))
            setEndDate(Time(Date(4102444800000L)))
            setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(pair.public.encoded))
        }.generateTBSCertificate()
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(pair.private)
        signer.update(tbs.encoded)
        val certificate = DERSequence(arrayOf<ASN1Encodable>(tbs, algorithm, DERBitString(signer.sign()))).encoded
        MfiIdentityStore.install(app.noBackupFilesDir, pair.private.encoded, certificate)
    }

    private fun attachActiveSession(wireless: Boolean, onStop: (() -> Unit) -> Unit = { done ->
        CarPlayBackgroundSession.clear()
        done()
    }) {
        installSyntheticMfiIdentity()
        AirPlayPersistence.saveWirelessEnabled(app, wireless)
        AirPlayPersistence.saveManualHotspotSsid(app, "AndroidAP_2645")
        CarHotspotSettings.setOffReportIgnored(app, true)
        CoPlayPreferences.savePhone(app, "AA:BB:CC:DD:EE:FF", "Q-iPhone")
        val display = CarPlaySessionDisplay(
            width = 1920,
            height = 968,
            rotation = 0,
            hideTopBar = false,
            hideBottomBar = false,
            windowWidth = 1920,
            windowHeight = 968,
        )
        CarPlayBackgroundSession.store(
            controller = mock(CarPlayController::class.java).also {
                `when`(it.transport).thenReturn(if (wireless) CarPlayTransport.WIRELESS else CarPlayTransport.WIRED)
                `when`(it.wirelessHotspotMode).thenReturn(WirelessHotspotMode.MANUAL)
                `when`(it.manualHotspotSsid).thenReturn("AndroidAP_2645")
            },
            sink = mock(AndroidMediaSink::class.java),
            width = 1920,
            height = 968,
            owner = Any(),
            display = display,
            stop = onStop,
        )
        CarPlayBackgroundSession.active = true
    }

    @Test fun nowPlayingSnapshotExtrapolatesAndClampsElapsedTime() {
        val playing = CarPlayMediaSession.NowPlayingUiSnapshot(
            title = "晴天",
            durationMillis = 200_000L,
            elapsedMillis = 50_000L,
            elapsedUpdatedAtMs = 1_000L,
            playing = true,
            connected = true,
        )
        assertEquals(65_000L, playing.currentElapsedMillis(nowElapsedRealtimeMs = 16_000L))
        assertEquals(200_000L, playing.currentElapsedMillis(nowElapsedRealtimeMs = 500_000L))

        val paused = playing.copy(playing = false)
        assertEquals(50_000L, paused.currentElapsedMillis(nowElapsedRealtimeMs = 99_000L))

        val unknown = playing.copy(elapsedMillis = null)
        assertNull(unknown.currentElapsedMillis(nowElapsedRealtimeMs = 10_000L))
    }

    @Test fun homeMusicCardDispatchesTransportCommandsOnlyWhenConnectedAndDeduplicatesSourceApp() {
        var returnedToCarPlay = 0
        val commands = mutableListOf<Int>()
        val card = MediaCard(
            context = app,
            palette = CoPlayPalette.DARK,
            compact = false,
            onReturnToCarPlay = { returnedToCarPlay++ },
            onMediaCommand = { commands += it },
        )

        val prev = views(card).filterIsInstance<ImageButton>()
            .single { it.contentDescription == app.getString(R.string.home_music_prev) }
        val playPause = views(card).filterIsInstance<ImageButton>()
            .single { it.contentDescription == app.getString(R.string.home_music_play_pause) }
        val next = views(card).filterIsInstance<ImageButton>()
            .single { it.contentDescription == app.getString(R.string.home_music_next) }

        card.bind(CarPlayMediaSession.NowPlayingUiSnapshot(connected = false), CarPlayGlance.Snapshot(connected = false))
        assertFalse(prev.isEnabled)
        assertFalse(playPause.isEnabled)
        assertFalse(next.isEnabled)
        prev.performClick(); playPause.performClick(); next.performClick(); card.performClick()
        assertTrue(commands.isEmpty())
        assertEquals(0, returnedToCarPlay)

        card.bind(
            media = CarPlayMediaSession.NowPlayingUiSnapshot(
                title = "晴天",
                artist = "周杰伦",
                album = "叶惠美",
                sourceApp = "Apple Music",
                durationMillis = 269_000L,
                elapsedMillis = 108_000L,
                elapsedUpdatedAtMs = 0L,
                playing = true,
                connected = true,
            ),
            glance = CarPlayGlance.Snapshot(connected = true, song = "晴天 — 周杰伦", playing = true),
        )
        assertTrue(prev.isEnabled)
        assertTrue(playPause.isEnabled)
        assertTrue(next.isEnabled)
        prev.performClick()
        playPause.performClick()
        next.performClick()
        card.performClick()
        assertEquals(
            listOf(CarPlayMediaButton.PREVIOUS, CarPlayMediaButton.PLAY_PAUSE, CarPlayMediaButton.NEXT),
            commands,
        )
        assertEquals(1, returnedToCarPlay)

        val visibleTexts = views(card).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
        assertEquals(1, visibleTexts.count { it == "Apple Music" })
        assertTrue("叶惠美" in visibleTexts)
        assertTrue("01:48" in visibleTexts)
        assertTrue("04:29" in visibleTexts)
    }

    @Test fun homeNavigationCardReturnsToCarPlayOnlyWhenConnectedAndHidesDuplicateDestination() {
        var returns = 0
        val card = NavigationCard(
            context = app,
            palette = CoPlayPalette.DARK,
            compact = false,
            onReturnToCarPlay = { returns++ },
        )

        card.bind(CarPlayGlance.Snapshot(connected = false))
        card.performClick()
        assertEquals(0, returns)
        val mapArt = card.findViewById<ImageView>(R.id.navMapArt)
        assertEquals(View.VISIBLE, mapArt.visibility)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, mapArt.importantForAccessibility)
        card.bind(CarPlayGlance.Snapshot(connected = true))
        assertEquals(View.VISIBLE, mapArt.visibility)

        card.bind(
            CarPlayGlance.Snapshot(
                connected = true,
                maneuverType = 2,
                distanceMeters = 420,
                road = "陆家嘴环路",
                destination = "陆家嘴环路",
                remainingMeters = 2_400L,
                remainingSeconds = 360L,
            ),
        )
        assertEquals(View.VISIBLE, mapArt.visibility)
        card.performClick()
        assertEquals(1, returns)
        val visibleTexts = views(card).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
        assertTrue("陆家嘴环路" in visibleTexts)
        assertFalse(visibleTexts.any { it.startsWith("前往 ") })
    }

    @Test fun connectedUsbHomeReturnsToStandbyWhenDisconnectCompletesAfterRerender() {
        lateinit var completeStop: () -> Unit
        attachActiveSession(wireless = false) { done -> completeStop = done }
        AirPlayPersistence.saveWirelessEnabled(app, true)
        CarPlayBackgroundSession.usbTakeover = true
        val controller = Robolectric.buildActivity(
            CoPlayActivity::class.java,
            Intent(app, CoPlayActivity::class.java).putExtra("page", "home"),
        ).setup()
        try {
            val activity = controller.get()
            val root = activity.window.decorView
            val visibleConnected = views(root).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.toList()
            assertTrue(visibleConnected.any { it.text == activity.getString(R.string.home_usb_carplay) })
            assertTrue(visibleConnected.any { it.text == activity.getString(R.string.home_link_usb) })
            assertTrue(visibleConnected.any { it.text == activity.getString(R.string.home_badge_connected) })

            val link = root.findViewById<ImageView>(R.id.homeLinkIcon)
            assertEquals(R.drawable.ic_cp_usb, shadowOf(link.drawable).createdFromResId)
            val openCarPlay = visibleConnected.filterIsInstance<Button>()
                .single { it.text == activity.getString(R.string.open_carplay) }
            openCarPlay.performClick()
            assertEquals(CarPlayScreen.intent(activity).component, shadowOf(activity).nextStartedActivity.component)

            val disconnectBtn = visibleConnected.filterIsInstance<Button>()
                .single { it.text == activity.getString(R.string.disconnect) }
            disconnectBtn.performClick()
            activity.render()
            assertFalse(disconnectBtn.isAttachedToWindow)

            CarPlayBackgroundSession.clear()
            completeStop()
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(View.GONE, root.findViewById<Button>(R.id.homeDisconnectButton).visibility)
            val updatedLink = root.findViewById<ImageView>(R.id.homeLinkIcon)
            assertEquals(R.drawable.ic_cp_wifi, shadowOf(updatedLink.drawable).createdFromResId)
            val visibleAfterStop = views(root).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }
            assertTrue(activity.getString(R.string.connect_phone) in visibleAfterStop)
            assertTrue(activity.getString(R.string.home_badge_ready) in visibleAfterStop)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun liveGlanceFramesPropagateToHomeNavigationAndMusicCards() {
        attachActiveSession(wireless = true)
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.EXISTING_WIFI)
        AirPlayPersistence.saveManualHotspotSsid(app, "next-hotspot")
        val controller = Robolectric.buildActivity(
            CoPlayActivity::class.java,
            Intent(app, CoPlayActivity::class.java).putExtra("page", "home"),
        ).setup()
        try {
            val activity = controller.get()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertTrue(activity.homeState.homeLinkValue!!.text.endsWith("AndroidAP_2645"))
            CarPlayGlance.setConnected(true)
            CarPlayGlance.onFrame(Iap2Messages.buildRaw(0x5202) {
                u16(1, 7)
                u8(3, 2)
                string(4, "深南大道")
            })
            CarPlayGlance.onFrame(Iap2Messages.buildRaw(0x5201) {
                u8(1, 1)
                u32(0x0a, 600)
                u16List(0x0d, listOf(7))
            })
            CarPlayGlance.onFrame(Iap2Messages.buildRaw(0x5001) {
                group(0) { string(1, "七里香"); string(12, "周杰伦") }
                group(1) { u8(0, 1) }
            })
            CarPlayGlance.onFrame(Iap2Messages.buildRaw(0x5204) {
                u16(0, 42); u16(1, 1)
                group(2) { u16(0, 0); u8(1, 0); i16(2, 0) }
                group(2) { u16(0, 1); u8(1, 2); i16(2, 0); i16(3, 90) }
            })
            shadowOf(Looper.getMainLooper()).idle()

            val visibleTexts = views(activity.window.decorView)
                .filterIsInstance<TextView>()
                .filter { it.visibility == View.VISIBLE }
                .map { it.text.toString() }
            assertTrue("深南大道" in visibleTexts)
            assertTrue("七里香" in visibleTexts)
            assertTrue("周杰伦" in visibleTexts)
            assertEquals(View.VISIBLE, activity.window.decorView.findViewById<View>(R.id.navLaneStrip).visibility)

            CarPlayGlance.onFrame(Iap2Messages.buildRaw(0x5204) { })
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(View.GONE, activity.window.decorView.findViewById<View>(R.id.navLaneStrip).visibility)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun cardsReadOnlyTheSessionGatewayAcrossTicksAndPageChanges() {
        val original = AppServices.carPlaySession
        val session = mock(CarPlaySessionGateway::class.java)
        val glance = CarPlayGlance.Snapshot(connected = true, maneuverType = 2, road = "Gateway Road")
        SystemClock.sleep(1_000)
        val media = CarPlayMediaSession.NowPlayingUiSnapshot(connected = true, title = "Gateway Song",
            playing = true, durationMillis = 60_000, elapsedMillis = 8_000, elapsedUpdatedAtMs = SystemClock.elapsedRealtime())
        val lanes = listOf(LaneGuidanceLane(0, 2, listOf(90), 90))
        `when`(session.glanceSnapshot()).thenReturn(glance)
        `when`(session.mediaSnapshot()).thenReturn(media)
        `when`(session.currentLanes()).thenReturn(lanes)
        val controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent(app, CoPlayActivity::class.java).putExtra("page", "home"))
        AppServices.carPlaySession = session
        try {
            val activity = controller.setup().get()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            val root = activity.window.decorView
            assertEquals(View.VISIBLE, root.findViewById<View>(R.id.navLaneStrip).visibility)
            val elapsed = root.findViewById<TextView>(R.id.musicElapsedView)
            val before = elapsed.text.toString()
            SystemClock.sleep(2_000)
            activity.refreshStatus()
            assertFalse(before == elapsed.text.toString())
            `when`(session.currentLanes()).thenReturn(emptyList())
            activity.refreshStatus()
            assertEquals(View.GONE, root.findViewById<View>(R.id.navLaneStrip).visibility)

            activity.page = "settings"
            activity.render()
            assertNull(activity.homeState.homeCardTitle)
            assertNull(activity.homeState.homeStatusIcon)
            assertNull(activity.homeState.homeDeviceSummary)
            activity.page = "home"
            activity.render()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertTrue(views(root).filterIsInstance<TextView>().any { it.text == "Gateway Road" })
            assertTrue(views(root).filterIsInstance<TextView>().any { it.text == "Gateway Song" })
        } finally {
            controller.pause().stop().destroy()
            AppServices.carPlaySession = original
        }
    }

    @Test
    @Config(sdk = [28, 33])
    fun hiddenHomeSkipsLiveCardUpdatesAndDisplaysLatestSnapshotsWhenShown() {
        val original = AppServices.carPlaySession
        val session = mock(CarPlaySessionGateway::class.java)
        val initialGlance = CarPlayGlance.Snapshot(connected = true, maneuverType = 2, road = "First Road")
        val initialMedia = CarPlayMediaSession.NowPlayingUiSnapshot(connected = true, title = "First Song")
        `when`(session.glanceSnapshot()).thenReturn(initialGlance)
        `when`(session.mediaSnapshot()).thenReturn(initialMedia)
        `when`(session.currentLanes()).thenReturn(emptyList())
        val controller = Robolectric.buildActivity(
            CoPlayActivity::class.java,
            Intent(app, CoPlayActivity::class.java).putExtra("page", "home"),
        )
        AppServices.carPlaySession = session
        try {
            val activity = controller.setup().get()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            val screen = checkNotNull(activity.homeState.screen)
            val road = screen.findViewById<TextView>(R.id.navSecondaryText)
            val song = screen.findViewById<TextView>(R.id.musicTitleView)
            val speed = views(screen.homeVehicleCard).filterIsInstance<TextView>().filter { it.id == R.id.tileValue }.elementAt(2)
            activity.homeVehicle.bindSnapshotForTest(HomeVehicleTelemetry.Snapshot(speedKmh = 15f))
            assertEquals("First Road", road.text.toString())
            assertEquals("First Song", song.text.toString())
            assertEquals("15", speed.text.toString())

            activity.window.decorView.visibility = View.INVISIBLE
            clearInvocations(session)
            `when`(session.glanceSnapshot()).thenReturn(initialGlance.copy(road = "Latest Road"))
            `when`(session.mediaSnapshot()).thenReturn(initialMedia.copy(title = "Latest Song"))
            activity.homeVehicle.bindSnapshotForTest(HomeVehicleTelemetry.Snapshot(speedKmh = 23f))
            activity.refreshStatus()
            shadowOf(Looper.getMainLooper()).idle()
            verifyNoInteractions(session)
            assertEquals("First Road", road.text.toString())
            assertEquals("First Song", song.text.toString())
            assertEquals("15", speed.text.toString())

            activity.window.decorView.visibility = View.VISIBLE
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            assertEquals("Latest Road", road.text.toString())
            assertEquals("Latest Song", song.text.toString())
            assertEquals("23", speed.text.toString())
        } finally {
            controller.pause().stop().destroy()
            AppServices.carPlaySession = original
        }
    }

    @Test fun unchangedConnectionStatusDoesNotRewriteHomeLabels() {
        val controller = Robolectric.buildActivity(
            CoPlayActivity::class.java,
            Intent(app, CoPlayActivity::class.java).putExtra("page", "home"),
        ).setup()
        try {
            val activity = controller.get()
            val state = activity.homeState
            val labels = listOf(state.homeCardTitle, state.homeLinkValue, state.homeConnectionHint,
                state.homeDeviceValue, state.homeDeviceSummary, state.homeStatusBadgeText)
            var writes = 0
            labels.forEach { checkNotNull(it).doOnTextChanged { _, _, _, _ -> writes++ } }
            val link = checkNotNull(state.homeLinkIcon)
            val drawable = link.drawable
            repeat(3) { activity.refreshStatus() }
            assertEquals(0, writes)
            assertSame(drawable, link.drawable)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun vehicleReaderFollowsTheVisibleHomeCardAndSurvivesARedraw() {
        val controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent(app, CoPlayActivity::class.java).putExtra("page", "settings")).setup()
        val activity = controller.get()
        fun reader() = ReflectionHelpers.getField<HomeVehicleTelemetry?>(activity.homeVehicle, "telemetry")
        try {
            assertNull(reader())
            activity.page = "home"
            activity.render()
            val first = reader()
            assertNotNull(first)
            activity.render()
            assertSame(first, reader())
            controller.pause().stop()
            assertNull(reader())
            controller.restart().start().resume()
            assertNotNull(reader())
            activity.page = "settings"
            activity.render()
            assertNull(reader())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(views(view.getChildAt(i)))
    }
}
