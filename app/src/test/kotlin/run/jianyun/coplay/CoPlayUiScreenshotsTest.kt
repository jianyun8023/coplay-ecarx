package run.jianyun.coplay

import run.jianyun.coplay.app.AppServices
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.os.Looper
import android.os.Build
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemProperties
import run.jianyun.coplay.glance.CarPlayGlance
import run.jianyun.coplay.connection.ConnectionPhase
import run.jianyun.coplay.connection.FailureReason
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.network.CarHotspotSettings
import run.jianyun.coplay.network.WirelessStartupFailure
import run.jianyun.coplay.orchestration.CarPlayController
import run.jianyun.coplay.orchestration.CarPlayTransport
import run.jianyun.coplay.orchestration.CarPlayStatus
import run.jianyun.coplay.network.WirelessHotspotMode
import run.jianyun.coplay.transport.VehicleGear
import run.jianyun.coplay.ui.home.MediaCard
import run.jianyun.coplay.ui.tokens.CoPlayTokens
import run.jianyun.coplay.ui.home.NavigationCard
import run.jianyun.coplay.ui.home.HomeVehicleMetric
import run.jianyun.coplay.hud.EcarxVehicleSignalProbe.Door
import run.jianyun.coplay.ui.home.HomeVehicleTelemetry
import run.jianyun.coplay.ui.home.HomeVehicleTelemetry.TirePosition
import run.jianyun.coplay.ui.overlay.QuickControlSheet
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "zh-rCN-w1920dp-h1080dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoPlayUiScreenshotsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val outputDir = File("build/reports/coplay-oem-ui").apply { mkdirs() }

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

    private fun startConnectedSession(phoneName: String = "Q-iPhone", hotspotName: String = "AndroidAP_2645") {
        installSyntheticMfiIdentity()
        CoPlayPreferences.savePhone(app, "AA:BB:CC:DD:EE:FF", phoneName)
        AirPlayPersistence.saveManualHotspotSsid(app, hotspotName)
        AirPlayPersistence.saveWirelessEnabled(app, true)
        CarHotspotSettings.setOffReportIgnored(app, true)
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
                `when`(it.transport).thenReturn(CarPlayTransport.WIRELESS)
                `when`(it.wirelessHotspotMode).thenReturn(WirelessHotspotMode.MANUAL)
                `when`(it.manualHotspotSsid).thenReturn(hotspotName)
            },
            sink = mock(AndroidMediaSink::class.java),
            width = 1920,
            height = 968,
            owner = Any(),
            display = display,
        ) { done ->
            CarPlayBackgroundSession.clear()
            done()
        }
        CarPlayBackgroundSession.active = true
    }

    private fun sampleVehicleSnapshot() = HomeVehicleTelemetry.Snapshot(
        fuelLiters = 39.4f,
        rangeKm = 400f,
        odometerKm = 63_883f,
        serviceDistanceKm = 5200f,
        speedKmh = 62f,
        gear = VehicleGear.DRIVE,
        usageMode = 13,
        doorsOpen = Door.entries.associateWith { false },
        tires = mapOf(
            1 to HomeVehicleTelemetry.TireReading(240f, HomeVehicleTelemetry.TIRE_WARN_NONE, false),
            3 to HomeVehicleTelemetry.TireReading(244f, HomeVehicleTelemetry.TIRE_WARN_NONE, false),
            2 to HomeVehicleTelemetry.TireReading(238f, HomeVehicleTelemetry.TIRE_WARN_NONE, false),
            4 to HomeVehicleTelemetry.TireReading(242f, HomeVehicleTelemetry.TIRE_WARN_NONE, false),
        ),
    )

    private fun sampleAlbumArt(): Bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888).also { bmp ->
        val c = Canvas(bmp)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, 0f, 192f, 192f, 0xFFE86A42.toInt(), 0xFF4B2E83.toInt(), Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, 192f, 192f, bg)
        val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFC168.toInt() }
        c.drawCircle(96f, 84f, 34f, sun)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 255, 255, 255)
            style = Paint.Style.STROKE
            strokeWidth = 5f
        }
        c.drawCircle(96f, 96f, 62f, ring)
    }

    private fun sampleLanes(): List<LaneGuidanceLane> = listOf(
        LaneGuidanceLane(index = 0, status = 0, angles = listOf(-90), highlightAngle = null),
        LaneGuidanceLane(index = 1, status = 0, angles = listOf(0), highlightAngle = null),
        LaneGuidanceLane(index = 2, status = 2, angles = listOf(0, 90), highlightAngle = 90),
        LaneGuidanceLane(index = 3, status = 2, angles = listOf(90), highlightAngle = 90),
    )

    @Test fun rendersHomeSettingsAndQuickControlSheetInDarkAndLight() {
        val sampleVehicle = sampleVehicleSnapshot()

        for (appearance in listOf(AppAppearance.DARK, AppAppearance.LIGHT)) {
            AirPlayPersistence.saveAppAppearance(app, appearance)
            CarPlayBackgroundSession.clear()
            MfiIdentityStore.directory(app.noBackupFilesDir).deleteRecursively()

            val homeController = Robolectric.buildActivity(
                CoPlayActivity::class.java,
                Intent(app, CoPlayActivity::class.java).putExtra("page", "home"),
            ).setup()
            try {
                val activity = homeController.get()
                activity.homeVehicle.bindSnapshotForTest(sampleVehicle)
                val root = activity.window.decorView
                layout(root, 1920, 944)
                capture(root, File(outputDir, "home-${appearance.key}-1920x944.png"))
                assertFitsInViewport(root.findViewById(R.id.homeDeviceCell), 1920, 944)
                assertFitsInViewport(root.findViewById(R.id.homeLinkCell), 1920, 944)
                val readings = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toSet()
                for (expected in listOf("39.4", "L", "400", "km")) {
                    assertTrue("Missing vehicle reading $expected", expected in readings)
                }
                for (tileId in listOf(R.id.vehicleTile0, R.id.vehicleTile1, R.id.vehicleTile2)) {
                    val reading = root.findViewById<View>(tileId).findViewById<LinearLayout>(R.id.tileReading)
                    assertEquals("Tile $tileId reading should stay inline on 1920x944 at fontScale=1.0", LinearLayout.HORIZONTAL, reading.orientation)
                }
            } finally {
                homeController.pause().stop().destroy()
            }

            startConnectedSession()
            if (appearance == AppAppearance.DARK) ShadowSystemProperties.override("persist.device.car.config.01.cache", "128")
            val sampleArtwork = sampleAlbumArt()
            val connectedController = Robolectric.buildActivity(
                CoPlayActivity::class.java,
                Intent(app, CoPlayActivity::class.java).putExtra("page", "home"),
            ).setup()
            try {
                val activity = connectedController.get()
                activity.homeVehicle.bindSnapshotForTest(sampleVehicle)
                val liveGlance = CarPlayGlance.Snapshot(
                    connected = true,
                    maneuverType = 2,
                    drivingSide = 0,
                    distanceMeters = 350,
                    road = "世纪大道",
                    arrivalEpochSeconds = 1_763_735_520L,
                    remainingSeconds = 1_080L,
                    remainingMeters = 12_600L,
                    song = "晴天 — 周杰伦",
                    playing = true,
                    destination = "陆家嘴中心",
                )
                val liveMedia = CarPlayMediaSession.NowPlayingUiSnapshot(
                    title = "晴天",
                    artist = "周杰伦",
                    album = "叶惠美",
                    sourceApp = "Apple Music",
                    durationMillis = 269_000L,
                    elapsedMillis = 108_000L,
                    elapsedUpdatedAtMs = 0L,
                    playing = true,
                    artwork = sampleArtwork,
                    artworkId = 1,
                    connected = true,
                )
                activity.homeState.homeNavigationCard!!.bind(liveGlance, sampleLanes())
                activity.homeState.homeMusicCard!!.bind(liveMedia, liveGlance)
                val root = activity.window.decorView
                layout(root, 1920, 944)
                capture(root, File(outputDir, "home-connected-live-${appearance.key}-1920x944.png"))

                val texts = views(root).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.toList()
                assertTrue(texts.any { it.text == activity.getString(R.string.home_badge_connected) })
                assertFalse(texts.any { it.text == activity.getString(R.string.home_identity_ready) })
                assertTrue(texts.any { it.text == activity.getString(R.string.home_connected_subtitle) })
                assertEquals(1, texts.count { it.text == "Q-iPhone" })
                assertTrue(texts.any { it.text.toString().contains("AndroidAP_2645") })
                assertFalse(texts.any { it.text == activity.getString(R.string.home_identity_missing) })
                val openCarPlayBtn = texts.filterIsInstance<Button>().single { it.text == activity.getString(R.string.open_carplay) }
                val disconnectBtn = texts.filterIsInstance<Button>().single { it.text == activity.getString(R.string.disconnect) }
                assertTrue(openCarPlayBtn.isEnabled)
                assertTrue(disconnectBtn.isEnabled)
                assertFitsInViewport(openCarPlayBtn, 1920, 944)
                assertFitsInViewport(disconnectBtn, 1920, 944)

                assertTrue(texts.any { it.text == activity.getString(R.string.home_nav_guiding_badge) })
                assertTrue(texts.any { it.text == "350" })
                assertTrue(texts.any { it.text == "世纪大道" })
                assertTrue(texts.any { it.text == "前往 陆家嘴中心" })
                assertEquals(View.VISIBLE, root.findViewById<View>(R.id.navLaneStrip).visibility)
                assertTrue(texts.any { it.text == "晴天" })
                assertTrue(texts.any { it.text == "周杰伦" })
                assertTrue(texts.any { it.text == "叶惠美" })
                assertTrue(texts.any { it.text == "Apple Music" })
                assertTrue(texts.any { it.text == "01:48" })
                assertTrue(texts.any { it.text == "04:29" })
                assertTrue(texts.any { it.text == "62" })
                assertNull(root.findViewById<View>(R.id.tileGearBadge))

                val nearTurn = liveGlance.copy(distanceMeters = 41, road = "进入 无名道路", destination = "")
                activity.homeState.homeNavigationCard!!.bind(nearTurn, sampleLanes())
                activity.homeState.homeMusicCard!!.bind(liveMedia.copy(title = "位置 - 庄心妍", artist = "我会比较安静", album = ""), nearTurn)
                layout(root, 1920, 1080)
                val eta = root.findViewById<TextView>(R.id.navEtaValue)
                assertTrue(eta.text.matches(Regex("[0-2][0-9]:[0-5][0-9]")))
                assertVisibleAtFullSize(root.findViewById(R.id.navLaneStrip))
                assertFullyVisibleText(root.findViewById(R.id.navPrimaryText))
                assertFullyVisibleText(root.findViewById(R.id.navPrimaryUnit))
                assertFullyVisibleText(root.findViewById(R.id.navSecondaryText))
                assertFullyVisibleText(root.findViewById(R.id.musicTitleView))
                capture(root, File(outputDir, "home-near-turn-${appearance.key}-1920x1080.png"))

                val noRoute = CarPlayGlance.Snapshot(connected = true)
                activity.homeState.homeNavigationCard!!.bind(noRoute)
                activity.homeState.homeMusicCard!!.bind(liveMedia.copy(playing = false), noRoute)
                layout(root, 1920, 944)
                val paused = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
                assertEquals(1, paused.count { it == activity.getString(R.string.home_glance_paused) })
                assertTrue(root.findViewById<View>(R.id.musicProgressBar).isShown)
                capture(root, File(outputDir, "home-paused-${appearance.key}-1920x944.png"))
                activity.homeState.homeNavigationCard!!.bind(noRoute)
                activity.homeState.homeMusicCard!!.bind(liveMedia.copy(
                    title = null, artist = null, album = null, sourceApp = null, playing = false, artwork = null,
                ), noRoute)
                layout(root, 1920, 944)
                val emptyLabels = views(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toSet()
                assertTrue(activity.getString(R.string.home_glance_idle_headline) in emptyLabels)
                assertTrue(activity.getString(R.string.home_music_idle_headline) in emptyLabels)
                assertFalse(activity.getString(R.string.home_music_idle_artist) in emptyLabels)
                assertFalse(activity.getString(R.string.home_glance_idle_detail) in emptyLabels)
                assertFalse(root.findViewById<View>(R.id.musicProgressBar).isShown)
                assertHitTarget(root.findViewById(R.id.musicPlayPauseButton))
                capture(root, File(outputDir, "home-connected-empty-${appearance.key}-1920x944.png"))

                if (appearance == AppAppearance.DARK) {
                    val standbyGlance = CarPlayGlance.Snapshot(
                        connected = true,
                        song = "夜曲 — 周杰伦",
                        playing = false,
                    )
                    val standbyMedia = CarPlayMediaSession.NowPlayingUiSnapshot(
                        title = null,
                        artist = null,
                        album = null,
                        sourceApp = null,
                        durationMillis = 226_000L,
                        elapsedMillis = 64_000L,
                        elapsedUpdatedAtMs = 0L,
                        playing = false,
                        artwork = null,
                        connected = true,
                    )
                    activity.homeState.homeNavigationCard!!.bind(standbyGlance)
                    activity.homeState.homeMusicCard!!.bind(standbyMedia, standbyGlance)
                    layout(root, 1920, 944)
                    capture(root, File(outputDir, "home-connected-standby-dark-1920x944.png"))
                    val standbyTexts = views(root).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }.toSet()
                    assertTrue(activity.getString(R.string.home_nav_footer_connected) in standbyTexts)
                    assertTrue("夜曲" in standbyTexts)
                    assertTrue("周杰伦" in standbyTexts)
                    assertTrue(activity.getString(R.string.home_glance_paused) in standbyTexts)

                    val metrics = HomeVehicleMetric.loadSelected(AppServices.settings, activity)
                    HomeVehicleMetric.saveSelected(AppServices.settings, activity, listOf(
                        HomeVehicleMetric.FUEL_LEVEL, HomeVehicleMetric.RANGE, HomeVehicleMetric.TIRE_PRESSURE, HomeVehicleMetric.DAY_NIGHT,
                    ))
                    activity.homeVehicle.bindSnapshotForTest(sampleVehicle)
                    activity.homeState.homeMusicCard!!.bind(standbyMedia.copy(artwork = sampleArtwork, sourceApp = "Music"), standbyGlance)
                    layout(root, 1920, 1080)
                    capture(root, File(outputDir, "home-connected-standby-dark-1920x1080.png"))
                    HomeVehicleMetric.saveSelected(AppServices.settings, activity, metrics)
                }
            } finally {
                ShadowSystemProperties.override("persist.device.car.config.01.cache", "")
                connectedController.pause().stop().destroy()
                sampleArtwork.recycle()
            }

            shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.ecarx.xui.service" })
            val settingsController = Robolectric.buildActivity(
                CoPlayActivity::class.java,
                Intent(app, CoPlayActivity::class.java).putExtra("page", "settings"),
            ).setup()
            try {
                val activity = settingsController.get()
                views(activity.window.decorView)
                    .single {
                        it.contentDescription == activity.getString(
                            R.string.settings_open_category,
                            activity.getString(R.string.settings_display),
                        )
                    }.performClick()
                val root = activity.window.decorView
                layout(root, 1920, 944)
                capture(root, File(outputDir, "settings-display-connected-${appearance.key}-1920x944.png"))
                val settingsTexts = views(root).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.map { it.text.toString() }.toSet()
                assertTrue(activity.getString(R.string.open_carplay) in settingsTexts)
                assertTrue("Q-iPhone" in settingsTexts)
                views(root).filterIsInstance<Button>().single {
                    it.text.startsWith(activity.getString(R.string.carplay_night_mode) + VALUE_SEPARATOR)
                }.performClick()
                shadowOf(Looper.getMainLooper()).idle()
                val dialog = ShadowAlertDialog.getLatestAlertDialog()
                val decor = dialog.window!!.decorView
                assertEquals(activity.appDialogWidth(), decor.width)
                capture(decor, File(outputDir, "settings-night-picker-${appearance.key}.png"))
                val choices = dialog.findViewById<android.widget.GridView>(R.id.settingsChoiceGrid)
                assertEquals(2, choices.numColumns)
                assertEquals(5, choices.count)
                assertTrue(choices.getChildAt(0).height >= activity.dp(88))
                val cardOutline = Outline().also { decor.background.getOutline(it) }
                val dark = appearance == AppAppearance.DARK
                val dialogRadius = if (dark) CoPlayTokens.DarkMaterial.cardRadius else CoPlayTokens.Radius.card
                val buttonRadius = if (dark) CoPlayTokens.DarkMaterial.controlRadius else CoPlayTokens.Radius.control
                assertEquals(activity.dp(dialogRadius).toFloat(), cardOutline.radius, 0.1f)
                val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                val cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
                val footer = save.parent as ViewGroup
                assertTrue(save.width >= decor.width / 3)
                assertEquals(cancel.width, save.width)
                assertTrue(footer.paddingBottom >= activity.dp(CoPlayTokens.Space.cardPaddingCompact))
                for (button in listOf(cancel, save)) {
                    assertTrue(button.height >= activity.dp(CoPlayTokens.Size.secondaryAction))
                    val outline = Outline().also { button.background.getOutline(it) }
                    assertEquals(activity.dp(buttonRadius).toFloat(), outline.radius, 0.1f)
                }
                dialog.dismiss()
            } finally {
                settingsController.pause().stop().destroy()
                shadowOf(app.packageManager).removePackage("com.ecarx.xui.service")
            }

            var homeClicked = false
            val sheet = QuickControlSheet(
                context = app,
                palette = CoPlayPalette.of(appearance == AppAppearance.DARK),
                nightMode = CarPlayNightMode.VEHICLE,
                automaticMode = CarPlayNightMode.VEHICLE,
                selectNightMode = {},
                settings = {},
                openHome = { homeClicked = true },
                launcher = {},
                disconnect = {},
                close = {},
                nightActive = appearance == AppAppearance.DARK,
                wirelessTransport = true,
            )
            layout(sheet, 1920, 1080)
            capture(sheet, File(outputDir, "quick-control-${appearance.key}-1920x1080.png"))
            layout(sheet, 1920, 944)
            capture(sheet, File(outputDir, "quick-control-${appearance.key}-1920x944.png"))
            val sheetTexts = views(sheet).filterIsInstance<TextView>().map { it.text.toString() }.toList()
            assertFalse(app.getString(R.string.close) in sheetTexts)
            assertTrue(app.getString(R.string.quick_control_home) in sheetTexts)
            assertFalse("画面调节" in sheetTexts)
            val row2Col1Tile = sheet.findViewById<View>(R.id.quickTile3)
            assertEquals(
                app.getString(R.string.quick_control_home),
                row2Col1Tile.contentDescription,
            )
            row2Col1Tile.performClick()
            assertTrue(homeClicked)

            CarPlayPicture.preferences(app).edit()
                .putInt(CarPlayPicture.BRIGHTNESS, 12)
                .putInt(CarPlayPicture.CONTRAST, 114)
                .putInt(CarPlayPicture.SATURATION, 108)
                .putInt(CarPlayPicture.WARMTH, -6)
                .commit()
            val pictureBackdrop = android.widget.FrameLayout(app).apply {
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    if (appearance == AppAppearance.DARK) {
                        intArrayOf(0xFF0E1824.toInt(), 0xFF152938.toInt(), 0xFF0B1117.toInt())
                    } else {
                        intArrayOf(0xFFD9E6F2.toInt(), 0xFFEAF0F6.toInt(), 0xFFC5D5E4.toInt())
                    },
                )
                val panel = CarPlayPicturePanel(
                    context = app,
                    adjustmentsAvailable = true,
                    initialPalette = CoPlayPalette.of(appearance == AppAppearance.DARK),
                    close = {},
                )
                addView(
                    panel,
                    android.widget.FrameLayout.LayoutParams(460, 606, android.view.Gravity.END or android.view.Gravity.TOP).apply {
                        topMargin = 16
                        marginEnd = 16
                    },
                )
            }
            layout(pictureBackdrop, 1920, 1080)
            capture(pictureBackdrop, File(outputDir, "picture-panel-${appearance.key}-1920x1080.png"))
            val pictureTexts = views(pictureBackdrop).filterIsInstance<TextView>().map { it.text.toString() }.toList()
            assertTrue(app.getString(R.string.picture_adjustments) in pictureTexts)
            assertTrue("+12" in pictureTexts)
            assertTrue("114%" in pictureTexts)
            assertTrue("-6" in pictureTexts)
            val scroll = pictureBackdrop.findViewById<android.widget.ScrollView>(R.id.pictureSlidersScroll)
            assertTrue(
                "All 4 sliders should fit inside the 606dp floating picture panel without clipping (scrollHeight=${scroll.height}, childHeight=${scroll.getChildAt(0).height})",
                scroll.getChildAt(0).height <= scroll.height,
            )
            CarPlayPicture.preferences(app).edit().clear().commit()
        }
    }

    @Test fun homeVehicleCustomizeDialogUpdatesSelectedFourMetrics() {
        HomeVehicleMetric.saveSelected(AppServices.settings, app, HomeVehicleMetric.DEFAULTS)
        val controller = Robolectric.buildActivity(
            CoPlayActivity::class.java,
            Intent(app, CoPlayActivity::class.java).putExtra("page", "home"),
        ).setup()
        try {
            val activity = controller.get()
            val customize = views(activity.window.decorView).filterIsInstance<TextView>()
                .single { it.text == activity.getString(R.string.home_vehicle_customize) }
            customize.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = activity.homeVehicle.pickerForTest()!!
            assertTrue(dialog.isShowing)
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)

            val dialogRoot = dialog.window!!.decorView
            val doorsLabel = views(dialogRoot).filterIsInstance<TextView>()
                .first { it.text == activity.getString(R.string.home_vehicle_metric_doors) }
            (doorsLabel.parent.parent as View).performClick()
            assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)

            val tpmsLabel = views(dialogRoot).filterIsInstance<TextView>()
                .first { it.text == activity.getString(R.string.home_vehicle_metric_tire_pressure) }
            (tpmsLabel.parent.parent as View).performClick()
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)

            fun move(root: View, metric: HomeVehicleMetric, action: Int) = views(root).single {
                it.contentDescription == activity.getString(action, activity.getString(metric.labelRes))
            }
            val tire = HomeVehicleMetric.TIRE_PRESSURE
            assertFalse(move(dialogRoot, tire, R.string.home_vehicle_move_later).isEnabled)
            repeat(3) { move(dialogRoot, tire, R.string.home_vehicle_move_earlier).performClick() }
            assertFalse(move(dialogRoot, tire, R.string.home_vehicle_move_earlier).isEnabled)
            move(dialogRoot, tire, R.string.home_vehicle_move_later).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            capture(dialogRoot, File(outputDir, "vehicle-card-order.png"))
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val ordered = listOf(HomeVehicleMetric.FUEL_LEVEL, tire, HomeVehicleMetric.RANGE, HomeVehicleMetric.SPEED)
            assertEquals(ordered, HomeVehicleMetric.loadSelected(AppServices.settings, app))
            val secondSlot = activity.findViewById<View>(R.id.vehicleTile1)
            assertEquals(activity.getString(tire.labelRes), secondSlot.findViewById<TextView>(R.id.tileLabel).text)

            customize.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val reopened = activity.homeVehicle.pickerForTest()!!
            val labels = HomeVehicleMetric.entries.map { activity.getString(it.labelRes) }
            assertEquals(ordered.map { activity.getString(it.labelRes) }, views(reopened.window!!.decorView)
                .filterIsInstance<TextView>().map { it.text.toString() }.filter { it in labels }.take(4).toList())
            reopened.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
            reopened.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(ordered, HomeVehicleMetric.loadSelected(AppServices.settings, app))
            customize.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val reset = activity.homeVehicle.pickerForTest()!!
            reset.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
            reset.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(HomeVehicleMetric.DEFAULTS, HomeVehicleMetric.loadSelected(AppServices.settings, app))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(qualifiers = "zh-rTW-w420dp-h720dp-port-mdpi")
    fun narrowVehiclePickerMovesCardsWithinOneColumn() {
        AirPlayPersistence.saveAppAppearance(app, AppAppearance.LIGHT)
        val controller = Robolectric.buildActivity(CoPlayActivity::class.java,
            Intent(app, CoPlayActivity::class.java).putExtra("page", "home")).setup()
        try {
            val activity = controller.get()
            activity.findViewById<View>(R.id.vehicleCustomizeChip).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = activity.homeVehicle.pickerForTest()!!
            val root = dialog.window!!.decorView
            val move = views(root).single { it.contentDescription == activity.getString(
                R.string.home_vehicle_move_earlier, activity.getString(HomeVehicleMetric.RANGE.labelRes)) }
            val choice = move.parent as View
            assertEquals(1, (choice.parent as ViewGroup).childCount)
            assertFitsInViewport(move, root.width, root.height)
            move.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            capture(root, File(outputDir, "vehicle-card-order-compact.png"))
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(HomeVehicleMetric.RANGE, HomeVehicleMetric.loadSelected(AppServices.settings, app).first())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun clusterSafeAreaPresetsFitInDarkAndLight() {
        for (appearance in listOf(AppAppearance.DARK, AppAppearance.LIGHT)) {
            AirPlayPersistence.saveAppAppearance(app, appearance)
            val controller = Robolectric.buildActivity(CoPlayActivity::class.java).setup()
            try {
                val activity = controller.get()
                activity.openClusterSafeAreaEditor(Button(activity))
                val root = activity.clusterSafeAreaDialog!!.window!!.decorView
                val buttons = views(root).filterIsInstance<Button>().toList()
                for ((mode, label) in listOf("standard" to R.string.settings_cluster_safe_area_standard,
                    "amap" to R.string.settings_cluster_safe_area_amap)) {
                    val selected = buttons.single { it.text == activity.getString(label) }
                    selected.performClick()
                    for (height in listOf(944, 1080)) {
                        layout(root, (1920 * 0.90).toInt(), (height * 0.85).toInt())
                        assertEquals(selected, buttons.single { it.isSelected })
                        for (button in buttons) {
                            assertHitTarget(button)
                            assertFullyVisibleText(button)
                            assertFitsInViewport(button, root.width, root.height)
                        }
                        val preview = views(root).filterIsInstance<SafeAreaEditorView>().single()
                        assertTrue(preview.height > 0)
                        assertFitsInViewport(preview, root.width, root.height)
                        capture(root, File(outputDir, "cluster-$mode-${appearance.key}-1920x$height.png"))
                    }
                }
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    @Test fun settingsCategoryPagesRenderInDarkAndLight() {
        for (appearance in listOf(AppAppearance.DARK, AppAppearance.LIGHT)) {
            AirPlayPersistence.saveAppAppearance(app, appearance)
            val controller = Robolectric.buildActivity(
                CoPlayActivity::class.java,
                Intent(app, CoPlayActivity::class.java).putExtra("page", "settings"),
            ).setup()
            try {
                val activity = controller.get()
                for (category in SettingsCategory.entries) {
                    activity.openSettingsCategory(category)
                    val root = activity.window.decorView
                    layout(root, 1920, 944)
                    val key = category.name.lowercase()
                    capture(root, File(outputDir, "settings-$key-${appearance.key}-1920x944.png"))
                    val texts = views(activity.settingsState.rootScroll!!).filterIsInstance<TextView>()
                        .filter { it.isShown }.map { it.text.toString() }.toList()
                    val expectedTitle = activity.getString(categoryTitleRes(category))
                    assertTrue(
                        "Category $category should render page title '$expectedTitle'; got ${texts.take(14)}",
                        texts.contains(expectedTitle),
                    )
                }
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    @Test fun setupGuidePageRenders() {
        for (appearance in listOf(AppAppearance.DARK, AppAppearance.LIGHT)) {
            AirPlayPersistence.saveAppAppearance(app, appearance)
            val controller = Robolectric.buildActivity(
                CoPlayActivity::class.java,
                Intent(app, CoPlayActivity::class.java).putExtra("page", "setup"),
            ).setup()
            try {
                val activity = controller.get()
                val root = activity.window.decorView
                layout(root, 1920, 944)
                capture(root, File(outputDir, "setup-guide-${appearance.key}-1920x944.png"))
                assertTrue(
                    "Setup guide should show the connection step",
                    views(root).filterIsInstance<TextView>().any { it.isShown && it.text == activity.getString(R.string.setup_connection_title) },
                )
                for (step in 1..run.jianyun.coplay.setup.SetupGuide.STEP_DONE) {
                    activity.setupState.setupStep = step
                    activity.render()
                    layout(root, 1920, 944)
                    capture(root, File(outputDir, "setup-step-$step-${appearance.key}-1920x944.png"))
                }
            } finally {
                controller.pause().stop().destroy()
            }
        }
    }

    private data class HomeViewport(
        val locale: String,
        val appearance: AppAppearance,
        val height: Int,
        val fontScale: Float,
        val configuredHeight: Int = height,
        val width: Int = 1920,
    ) {
        fun captureName(state: String) =
            "api${Build.VERSION.SDK_INT}-$locale-${appearance.key}-${width}x$height-font$fontScale-$state.png"
    }

    @Test
    fun wideHomeSharesCardBoundsAcrossThemesAndSystemBarViewports() {
        data class Geometry(val cards: List<Rect>, val primaryCenterY: Int)

        val cardIds = listOf(R.id.heroCard, R.id.homeNavigationCard, R.id.homeMusicCard, R.id.homeVehicleCard)
        val cases = listOf(
            HomeViewport("zh-rCN", AppAppearance.LIGHT, 1080, 1f) to listOf(944, 968, 1056, 1080, 944),
            HomeViewport("zh-rCN", AppAppearance.LIGHT, 1056, 1.25f, width = 1600) to listOf(944, 1056),
        )
        installSyntheticMfiIdentity()
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.EXISTING_WIFI)
        CarHotspotSettings.setOffReportIgnored(app, true)
        ShadowSystemProperties.override("persist.device.car.config.01.cache", "128")
        for ((viewport, heights) in cases) {
            fun measure(appearance: AppAppearance): List<Geometry> = buildList {
                withHomeViewport(viewport.copy(appearance = appearance)) { activity, root ->
                    val home = root.findViewById<View>(R.id.homeCockpitRoot)
                    val primary = root.findViewById<View>(R.id.homePrimaryButton)
                    val pageBottom = CoPlayTokens.dp(activity, CoPlayTokens.Space.pageBottom)
                    for (height in heights) {
                        layout(root, viewport.width, height)
                        val bounds = cardIds.map { id ->
                            val card = root.findViewById<View>(id)
                            assertVisibleAtFullSize(card)
                            Rect().also { assertTrue(card.getGlobalVisibleRect(it)) }
                        }
                        val homeBounds = Rect()
                        val primaryBounds = Rect()
                        assertTrue(home.getGlobalVisibleRect(homeBounds))
                        assertHitTarget(primary)
                        assertTrue(primary.getGlobalVisibleRect(primaryBounds))
                        val (hero, navigation, media, vehicle) = bounds
                        assertEquals(pageBottom, homeBounds.bottom - hero.bottom)
                        assertEquals(hero.bottom, vehicle.bottom)
                        assertEquals(hero.top, navigation.top)
                        assertEquals(navigation.top, media.top)
                        val visible = views(home).filterIsInstance<TextView>().filter { it.isShown }
                        for (id in listOf(R.string.home_glance_idle_headline, R.string.home_glance_idle_detail,
                            R.string.home_music_idle_headline, R.string.home_music_idle_artist, R.string.existing_wifi_hint)) {
                            assertFullyVisibleText(visible.single { it.text == activity.getString(id) })
                        }
                        add(Geometry(bounds, primaryBounds.centerY()))
                        capture(home, File(phase2Output, viewport.copy(appearance = appearance, height = height).captureName("shared-home")))
                    }
                }
            }

            val light = measure(AppAppearance.LIGHT)
            val dark = measure(AppAppearance.DARK)
            assertEquals(light.map(Geometry::cards), dark.map(Geometry::cards))
            for ((lightFrame, darkFrame) in light.zip(dark)) {
                assertTrue("Primary action centers should be within one touch target across themes",
                    kotlin.math.abs(lightFrame.primaryCenterY - darkFrame.primaryCenterY) <= CoPlayTokens.Touch.minimum)
            }
            if (heights.first() == heights.last()) {
                assertEquals(light.first(), light.last())
                assertEquals(dark.first(), dark.last())
            }
        }
    }

    @Test
    fun connectionArtMatchesTheVehicleAndThemeInTheDockedHome() {
        startConnectedSession()
        for (appearance in listOf(AppAppearance.LIGHT, AppAppearance.DARK)) {
            val day = appearance == AppAppearance.LIGHT
            val cases = listOf(
                Triple("128", "01", R.drawable.art_home_car_01_matte),
                Triple("133", "05", R.drawable.art_home_car_05_matte),
                Triple("", "unknown", null),
            )
            val viewport = HomeViewport("zh-rCN", appearance, 944, 1f)
            for ((config, model, resource) in cases) {
                ShadowSystemProperties.override("persist.device.car.config.01.cache", config)
                withHomeViewport(viewport) { _, root ->
                    layout(root, 1920, viewport.height)
                    val card = root.findViewById<LinearLayout>(R.id.heroCard)
                    capture(card, File(phase2Output, viewport.captureName("vehicle-$model")))
                    val introduction = card.getChildAt(0)
                    if (resource == null) {
                        assertNull(introduction.background)
                    } else {
                        val art = introduction.background as LayerDrawable
                        val lighting = art.getDrawable(0)
                        assertEquals(if (day) R.drawable.art_home_car_lighting_light else R.drawable.art_home_car_matte_shadow, shadowOf(lighting).createdFromResId)
                        val car = art.getDrawable(1)
                        assertTrue(lighting.bounds.left < car.bounds.left)
                        assertEquals(resource, shadowOf(car).createdFromResId)
                        assertTrue(kotlin.math.abs(introduction.height / 2 - car.bounds.centerY()) <= 1)
                        assertTrue(car.bounds.top >= 0 && car.bounds.bottom <= introduction.height)
                        assertEquals(introduction.width, car.bounds.right)
                    }
                    assertHitTarget(root.findViewById(R.id.homePrimaryButton))
                }
            }
        }
    }

    @Test
    fun homePhasesAndFailureReasonFitAboveTheVehicleDock() {
        val cases = listOf(
            HomeViewport("en", AppAppearance.LIGHT, 944, 1.3f),
            HomeViewport("zh-rTW", AppAppearance.DARK, 944, 1.3f),
        )
        installSyntheticMfiIdentity()
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.EXISTING_WIFI)
        CarHotspotSettings.setOffReportIgnored(app, true)
        for (viewport in cases) withHomeViewport(viewport) { activity, root ->
            val badge = root.findViewById<TextView>(R.id.homeStatusBadgeText)
            val primary = root.findViewById<Button>(R.id.homePrimaryButton)
            val usb = root.findViewById<Button>(R.id.homeUsbButton)
            val disconnect = root.findViewById<Button>(R.id.homeDisconnectButton)
            val machine = activity.connectionMachine
            assertEquals(viewport.fontScale, activity.resources.configuration.fontScale, 0.01f)
            assertEquals(ConnectionPhase.Idle, machine.phase)

            fun assertPhase(label: Int, icon: Int) {
                layout(root, 1920, viewport.height)
                assertEquals(activity.getString(label), badge.text)
                assertHomeBadgesFit(root, icon)
                assertEquals(activity.resources.spToPx(CoPlayTokens.Type.status), badge.textSize, 1f)
                assertEquals(activity.getString(R.string.connect_phone), primary.text)
                assertTrue(primary.isEnabled)
                assertHitTarget(primary)
                assertHitTarget(usb)
                assertEquals(View.GONE, disconnect.visibility)
            }

            assertPhase(R.string.home_badge_ready, R.drawable.art_home_connection_waiting)
            val metrics = views(root.findViewById(R.id.homeVehicleCard)).filter { it.id == R.id.tileValue }.toList()
            assertEquals(4, metrics.size)
            assertTrue(metrics.map { (it as TextView).text.toString() }.none { it == "0" || it == "0.0" })
            metrics.forEach(::assertVisibleAtFullSize)
            assertFalse(views(root.findViewById(R.id.homeVehicleCard)).any { it.id == R.id.tileUnit && it.isShown })
            capture(root, File(phase2Output, viewport.captureName("idle")))

            machine.begin()
            activity.refreshStatus()
            assertPhase(R.string.home_badge_preparing, R.drawable.art_home_connection_connecting)
            capture(root, File(phase2Output, viewport.captureName("preparing")))

            machine.waiting()
            activity.refreshStatus()
            assertPhase(R.string.home_badge_connecting, R.drawable.art_home_connection_connecting)
            capture(root, File(phase2Output, viewport.captureName("waiting")))

            LastConnectionProblem.follow(activity, CarPlayStatus.Failed(
                message = "test fixture",
                startupFailure = WirelessStartupFailure.FIRST_TCP_TIMEOUT,
            ))
            machine.fail(FailureReason.TIMEOUT)
            activity.refreshStatus()
            assertPhase(R.string.home_badge_attention, if (viewport.appearance == AppAppearance.DARK) R.drawable.art_home_connection_brand_matte else R.drawable.art_home_connection_brand)
            val reason = activity.homeState.homeLastProblem!!
            assertTrue(reason.text.contains(activity.getString(R.string.first_tcp_timeout)))
            assertFullyVisibleText(reason)
            capture(root, File(phase2Output, viewport.captureName("failed")))
            LastConnectionProblem.clear(activity)

            machine.cancel()
            activity.refreshStatus()
            assertPhase(R.string.home_badge_ready, R.drawable.art_home_connection_waiting)

            activity.setupError = activity.getString(R.string.setup_error_auth_missing)
            activity.refreshStatus()
            layout(root, 1920, viewport.height)
            assertHomeBadgesFit(root, R.drawable.art_home_connection_mfi_required)
            assertFalse(primary.isEnabled)
        }
    }

    @Test
    fun connectedHomeKeepsPrimaryActionNavigationMediaAndFourReadingsLegible() {
        val cases = listOf(
            HomeViewport("zh-rCN", AppAppearance.DARK, 1080, 1f),
            HomeViewport("zh-rCN", AppAppearance.LIGHT, 1080, 1f),
            HomeViewport("zh-rCN", AppAppearance.DARK, 944, 1f, configuredHeight = 1080),
            HomeViewport("zh-rCN", AppAppearance.LIGHT, 944, 1f, configuredHeight = 1080),
            HomeViewport("en", AppAppearance.LIGHT, 944, 1.3f, configuredHeight = 1080),
            HomeViewport("zh-rTW", AppAppearance.DARK, 944, 1.3f, configuredHeight = 1080),
        )
        for (viewport in cases) {
            startConnectedSession(phoneName = "Demo iPhone", hotspotName = "Demo Wi-Fi")
            HomeVehicleMetric.saveSelected(AppServices.settings, app, HomeVehicleMetric.DEFAULTS)
            val albumArt = sampleAlbumArt()
            try {
                withHomeViewport(viewport) { activity, root ->
                    val road = if (viewport.locale == "en") "Northbound Sunshine Boulevard" else "世纪大道东向辅路"
                    val track = if (viewport.locale == "en") "A Long Drive Through the Mountains" else "沿着海岸看日出"
                    val glance = CarPlayGlance.Snapshot(
                        connected = true, maneuverType = 2, distanceMeters = 350, road = road,
                        destination = if (viewport.locale == "en") "The Central Station" else "陆家嘴中心",
                        remainingMeters = 12_600, remainingSeconds = 1_080, arrivalEpochSeconds = 1_763_735_520,
                    )
                    activity.homeState.homeNavigationCard!!.bind(glance, sampleLanes())
                    val media = CarPlayMediaSession.NowPlayingUiSnapshot(
                        connected = true, playing = true, title = track, artist = "CoPlay Test",
                        sourceApp = "Music", durationMillis = 269_000, elapsedMillis = 108_000,
                        artwork = albumArt,
                    )
                    val music = activity.homeState.homeMusicCard!!
                    music.bind(media, glance)
                    val vehicle = activity.homeVehicle
                    val snapshot = sampleVehicleSnapshot()
                    vehicle.bindSnapshotForTest(snapshot)
                    layout(root, 1920, viewport.height)
                    capture(root, File(phase2Output, viewport.captureName("connected-artwork")))
                    val matte = viewport.appearance == AppAppearance.DARK
                    assertHomeBadgesFit(root, if (matte) R.drawable.art_home_connection_brand_matte else R.drawable.art_home_connection_brand)
                    assertIcon(root.findViewById(R.id.homeDeviceIcon), R.drawable.ic_cp_phone)
                    assertIcon(root.findViewById(R.id.homeLinkIcon), R.drawable.ic_cp_wifi)
                    assertIcon(root.findViewById(R.id.musicStatusIcon), R.drawable.ic_dp_audio)

                    val navigation = root.findViewById<View>(R.id.homeNavigationCard)
                    val guidanceRow = navigation.parent as View
                    val rightColumn = guidanceRow.parent as LinearLayout
                    assertEquals(2, rightColumn.childCount)
                    val vehiclePanel = root.findViewById<View>(R.id.homeVehicleCard)
                    assertTrue(rightColumn.getChildAt(1) === vehiclePanel)
                    assertEquals(CoPlayTokens.dp(activity, CoPlayTokens.Space.sectionGap), vehiclePanel.top - guidanceRow.bottom)
                    assertTrue(guidanceRow.height.toFloat() / (guidanceRow.height + vehiclePanel.height) in 0.59f..0.61f)
                    val power = root.findViewById<TextView>(R.id.vehiclePowerState)
                    assertEquals(activity.getString(R.string.home_vehicle_power_state,
                        activity.getString(R.string.home_vehicle_power_driving)), power.text)
                    assertFullyVisibleText(power)

                    val primary = root.findViewById<Button>(R.id.homePrimaryButton)
                    assertEquals(ConnectionPhase.Connected, activity.connectionMachine.phase)
                    assertEquals(activity.getString(R.string.open_carplay), primary.text)
                    assertEquals(activity.resources.spToPx(CoPlayTokens.Type.action), primary.textSize, 1f)
                    assertHitTarget(primary)
                    assertHitTarget(root.findViewById(R.id.homeDisconnectButton))
                    assertHitTarget(root.findViewById(R.id.musicPlayPauseButton))
                    assertHitTarget(root.findViewById(R.id.vehicleCustomizeChip))
                    assertHitTarget(root.findViewById(R.id.headerThemeButton))
                    assertHitTarget(root.findViewById(R.id.headerSettingsButton))
                    assertHitTarget(root.findViewById(R.id.headerCarHomeButton))

                    val hero = root.findViewById<View>(R.id.heroCard)
                    val stage = root.findViewById<View>(R.id.homeStageContainer)
                    val ratio = hero.width.toFloat() / (stage.width - stage.paddingLeft - stage.paddingRight)
                    assertTrue("Connection width share $ratio (concept 39.5%)", ratio in 0.37f..0.41f)
                    val distance = root.findViewById<TextView>(R.id.navPrimaryText)
                    assertEquals("350", distance.text)
                    val valuePx = activity.resources.spToPx(CoPlayTokens.Type.navDistance)
                    assertEquals(valuePx, distance.textSize, 1f)
                    assertFullyVisibleText(distance)
                    assertFullyVisibleText(root.findViewById(R.id.navPrimaryUnit))
                    val roadView = root.findViewById<TextView>(R.id.navSecondaryText)
                    assertEquals(road, roadView.text)
                    assertFullyVisibleText(roadView)
                    assertTrue(root.findViewById<View>(R.id.navArrowIcon).width >= 56)
                    val title = root.findViewById<TextView>(R.id.musicTitleView)
                    assertEquals(track, title.text)
                    assertTrue(title.textSize >= activity.resources.spToPx(CoPlayTokens.Type.cardTitle) - 1f)
                    assertFullyVisibleText(title, allowEllipsis = true)
                    val vehicleCard = root.findViewById<View>(R.id.homeVehicleCard)
                    val shortStage = viewport.height == 944
                    assertVisibleAtFullSize(root.findViewById(R.id.navTripDetails))
                    assertVisibleAtFullSize(root.findViewById(R.id.navLaneStrip))
                    val mapArt = root.findViewById<ImageView>(R.id.navMapArt)
                    if (viewport.fontScale >= 1.25f) {
                        assertEquals(View.GONE, mapArt.visibility)
                    } else {
                        assertVisibleAtFullSize(mapArt)
                        if (matte) {
                            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, mapArt.importantForAccessibility)
                            assertEquals(0, (mapArt.parent as ViewGroup).indexOfChild(mapArt))
                        } else {
                            assertDisjoint(mapArt, roadView)
                            assertDisjoint(mapArt, root.findViewById(R.id.navTripDetails))
                        }
                    }
                    assertVisibleAtFullSize(vehicleCard)
                    val heroBounds = Rect()
                    val vehicleBounds = Rect()
                    hero.getGlobalVisibleRect(heroBounds)
                    vehicleCard.getGlobalVisibleRect(vehicleBounds)
                    assertEquals("Both columns finish on the same baseline", heroBounds.bottom, vehicleBounds.bottom)
                    assertEquals(
                        LinearLayout.HORIZONTAL,
                        root.findViewById<LinearLayout>(R.id.vehicleGrid).orientation,
                    )
                    val readings = views(vehicleCard).filterIsInstance<TextView>().filter { it.id == R.id.tileValue }.toList()
                    assertEquals(4, readings.size)
                    val speedTile = vehicleCard.findViewById<View>(R.id.vehicleTile2)
                    assertEquals(activity.getString(R.string.home_vehicle_metric_speed) + " 62 km/h", speedTile.contentDescription)
                    readings.forEach(::assertVisibleAtFullSize)
                    val metricValuePx = activity.resources.spToPx(CoPlayTokens.Type.keyValue)
                    for (value in listOf("39.4", "400", "62")) {
                        val reading = readings.single { it.text == value }
                        assertEquals(metricValuePx, reading.textSize, 1f)
                        assertFullyVisibleText(reading)
                    }
                    for (unit in views(vehicleCard).filterIsInstance<TextView>().filter { it.id == R.id.tileUnit && it.isShown }) {
                        assertTrue(unit.textSize >= activity.resources.spToPx(CoPlayTokens.Type.unit) - 1f)
                        assertFullyVisibleText(unit)
                    }
                    val dashboardPalette = CoPlayTokens.Color.dashboard(activity.palette)
                    assertMetricIcons(vehicleCard, dashboardPalette.accent, listOf(
                        R.drawable.ic_cp_fuel, R.drawable.ic_cp_range, R.drawable.ic_cp_speed, R.drawable.ic_cp_doors,
                    ))
                    val fuelIcon = vehicleCard.findViewById<View>(R.id.vehicleTile0).findViewById<ImageView>(R.id.tileMetricIcon)
                    vehicle.bindSnapshotForTest(snapshot.copy(lowFuelWarning = true))
                    assertEquals(dashboardPalette.warning, fuelIcon.imageTintList?.defaultColor)
                    vehicle.bindSnapshotForTest(snapshot)
                    assertEquals(dashboardPalette.accent, fuelIcon.imageTintList?.defaultColor)
                    val expectedArtworkEdge = CoPlayTokens.dp(
                        activity,
                        if (viewport.fontScale >= 1.25f) {
                            CoPlayTokens.Size.artworkShort
                        } else {
                            CoPlayTokens.Size.artwork
                        },
                    )
                    assertMediaLayout(root, expectedArtworkEdge)
                    music.bind(media.copy(artwork = null), glance)
                    layout(root, 1920, viewport.height)
                    assertMediaLayout(root, expectedArtworkEdge)
                    capture(root, File(phase2Output, viewport.captureName("connected-placeholder")))

                    val nav = activity.homeState.homeNavigationCard!!
                    val strip = root.findViewById<View>(R.id.navLaneStrip)
                    val laneBand = strip.parent as View
                    val tripBounds = Rect()
                    root.findViewById<View>(R.id.navTripDetails).getGlobalVisibleRect(tripBounds)
                    nav.bind(glance, emptyList())
                    layout(root, 1920, viewport.height)
                    assertEquals(View.GONE, laneBand.visibility)
                    assertEquals("350", distance.text.toString())
                    assertFullyVisibleText(roadView)
                    val boundsWithoutLanes = Rect()
                    root.findViewById<View>(R.id.navTripDetails).getGlobalVisibleRect(boundsWithoutLanes)
                    assertEquals(tripBounds, boundsWithoutLanes)
                    capture(root, File(phase2Output, viewport.captureName("guiding-without-lanes")))

                    val unknownLane = LaneGuidanceLane(0, 0, emptyList(), null)
                    nav.bind(glance, listOf(unknownLane))
                    assertEquals(View.GONE, laneBand.visibility)
                    nav.bind(glance, listOf(unknownLane.copy(highlightAngle = 0)))
                    assertEquals(View.VISIBLE, laneBand.visibility)
                    nav.bind(glance, sampleLanes())

                    if (!shortStage) {
                        layout(root, 1920, 944)
                        assertVisibleAtFullSize(hero)
                        assertVisibleAtFullSize(vehicleCard)
                        hero.getGlobalVisibleRect(heroBounds)
                        vehicleCard.getGlobalVisibleRect(vehicleBounds)
                        assertEquals(heroBounds.bottom, vehicleBounds.bottom)
                        layout(root, 1920, viewport.height)
                        vehicle.bindSnapshotForTest(HomeVehicleTelemetry.Snapshot())
                        layout(root, 1920, viewport.height)
                        assertEquals(View.GONE, power.visibility)
                        val waiting = activity.getString(R.string.home_vehicle_signal_unavailable)
                        assertFullyVisibleText(views(vehicleCard).filterIsInstance<TextView>().single { it.isShown && it.text == waiting })
                        val doors = vehicleCard.findViewById<View>(R.id.vehicleTile3)
                        assertEquals(View.GONE, doors.findViewById<View>(R.id.tileDoorConfirmation).visibility)
                        for (detail in views(vehicleCard).filterIsInstance<TextView>().filter { it.id == R.id.tileDetail && it.isShown }) {
                            assertFullyVisibleText(detail)
                        }
                        vehicle.bindSnapshotForTest(sampleVehicleSnapshot())
                        layout(root, 1920, viewport.height)
                    }
                    HomeVehicleMetric.saveSelected(AppServices.settings, activity, listOf(
                        HomeVehicleMetric.LOCATION_SOURCE, HomeVehicleMetric.ODOMETER,
                        HomeVehicleMetric.DAY_NIGHT, HomeVehicleMetric.TIRE_PRESSURE,
                    ))
                    vehicle.bindSnapshotForTest(sampleVehicleSnapshot())
                    music.bind(media, glance)
                    layout(root, 1920, viewport.height)
                    capture(root, File(phase2Output, viewport.captureName("custom-metrics-artwork")))
                    assertMetricIcons(vehicleCard, dashboardPalette.accent, listOf(
                        R.drawable.ic_home_location,
                        R.drawable.ic_home_odometer,
                        if (activity.appNight) R.drawable.ic_cp_moon else R.drawable.ic_cp_sun,
                        R.drawable.ic_home_tire,
                    ))
                    val tireTile = vehicleCard.findViewById<View>(R.id.vehicleTile3)
                    capture(tireTile, File(phase2Output, viewport.captureName("four-tires")))
                    val tireIcon = tireTile.findViewById<ImageView>(R.id.tileMetricIcon)
                    val lowTire = HomeVehicleTelemetry.TireReading(180f, HomeVehicleTelemetry.TIRE_WARN_HARD, true)
                    vehicle.bindSnapshotForTest(snapshot.copy(tires = snapshot.tires + (TirePosition.FRONT_LEFT.sensorId to lowTire)))
                    assertEquals(dashboardPalette.danger, tireIcon.imageTintList?.defaultColor)
                    assertTrue(primary.isFocusable)
                    assertTrue(primary.requestFocusFromTouch())
                    assertTrue(primary.isFocused)
                    assertTrue(primary.foreground is StateListDrawable)
                }
            } finally {
                albumArt.recycle()
            }
            CarPlayBackgroundSession.clear()
        }
    }

    @Test
    fun compactHomeShowsBothVehicleRowsAfterScrolling() {
        val viewport = HomeViewport("zh-rCN", AppAppearance.DARK, 850, 1f, width = 480)
        withHomeViewport(viewport) { activity, root ->
            activity.homeVehicle.bindSnapshotForTest(sampleVehicleSnapshot())
            layout(root, viewport.width, viewport.height)
            val stage = root.findViewById<LinearLayout>(R.id.homeStageContainer)
            assertEquals(listOf(R.id.heroCard, R.id.homeNavigationCard, R.id.homeMusicCard, R.id.homeVehicleCard),
                (0 until stage.childCount).map { stage.getChildAt(it).id })
            val scroll = root.findViewById<android.widget.ScrollView>(R.id.homeStageScroll)
            scroll.scrollTo(0, stage.height)
            capture(root, File(phase2Output, "api28-zh-rCN-dark-480x850-vehicle.png"))
            for (id in listOf(R.id.vehicleTile0, R.id.vehicleTile1, R.id.vehicleTile2, R.id.vehicleTile3)) {
                val tile = root.findViewById<View>(id)
                assertFullyVisibleText(tile.findViewById(R.id.tileLabel))
                assertFullyVisibleText(tile.findViewById(R.id.tileValue))
            }
            assertFullyVisibleText(root.findViewById(R.id.vehicleCardTitle))
            assertFullyVisibleText(root.findViewById(R.id.vehiclePowerState))

            HomeVehicleMetric.saveSelected(AppServices.settings, activity, HomeVehicleMetric.DEFAULTS.dropLast(1) + HomeVehicleMetric.TIRE_PRESSURE)
            val tires = mapOf(
                1 to HomeVehicleTelemetry.TireReading(238f, 0, false),
                2 to HomeVehicleTelemetry.TireReading(null, HomeVehicleTelemetry.TIRE_WARN_FAULT, false),
                3 to HomeVehicleTelemetry.TireReading(190f, HomeVehicleTelemetry.TIRE_WARN_HARD, true),
            )
            activity.homeVehicle.bindSnapshotForTest(sampleVehicleSnapshot().copy(tires = tires))
            layout(root, viewport.width, viewport.height)
            scroll.scrollTo(0, stage.height)
            val tile = root.findViewById<View>(R.id.vehicleTile3)
            assertWheelDiagram(tile, listOf("238", "190!", "--", "--"))
            assertTrue(tile.contentDescription.contains(activity.getString(R.string.home_vehicle_tire_fault)))
            assertTrue(tile.findViewById<TextView>(R.id.tileDetail).text.contains(activity.getString(R.string.home_vehicle_wheel_fr)))
            capture(tile, File(phase2Output, "api28-compact-tire-alerts.png"))

            activity.homeVehicle.bindSnapshotForTest(HomeVehicleTelemetry.Snapshot())
            layout(root, viewport.width, viewport.height)
            scroll.scrollTo(0, stage.height)
            assertWheelDiagram(tile, List(4) { "--" })
            assertEquals(activity.getString(R.string.home_vehicle_tires_unavailable), tile.findViewById<TextView>(R.id.tileDetail).text)
            capture(tile, File(phase2Output, "api28-compact-no-tire-data.png"))
            HomeVehicleMetric.saveSelected(AppServices.settings, activity, HomeVehicleMetric.DEFAULTS)
            activity.homeVehicle.bindSnapshotForTest(sampleVehicleSnapshot())
            layout(root, viewport.width, viewport.height)
            scroll.scrollTo(0, stage.height)
            assertEquals(View.GONE, tile.findViewById<View>(R.id.tileTireDiagram).visibility)
            assertFullyVisibleText(tile.findViewById(R.id.tileValue))
        }
    }

    private fun android.content.res.Resources.spToPx(sp: Float): Float =
        android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP,
            sp,
            displayMetrics,
        )

    private fun assertHomeBadgesFit(root: View, icon: Int) {
        val brand = root.findViewById<ImageView>(R.id.homeBrandBadge)
        val badge = root.findViewById<View>(R.id.homeStatusBadge)
        val primary = root.findViewById<View>(R.id.homePrimaryButton)
        assertIcon(brand, icon)
        assertVisibleAtFullSize(badge)
        assertFullyVisibleText(root.findViewById(R.id.homeStatusBadgeText))
        assertTrue("The phase badge takes the full action width", badge.width < primary.width)
        assertDisjoint(brand, badge)
        assertDisjoint(brand, primary)
        assertDisjoint(badge, primary)
    }

    private fun assertMediaLayout(root: View, edge: Int) {
        val artwork = root.findViewById<View>(R.id.musicArtwork)
        val title = root.findViewById<TextView>(R.id.musicTitleView)
        val artist = root.findViewById<TextView>(R.id.musicArtistView)
        val play = root.findViewById<View>(R.id.musicPlayPauseButton)
        val progress = root.findViewById<View>(R.id.musicProgressBar)
        assertVisibleAtFullSize(artwork)
        assertEquals(edge, artwork.width)
        assertEquals(edge, artwork.height)
        assertFullyVisibleText(title, allowEllipsis = true)
        assertFullyVisibleText(artist)
        assertHitTarget(play)
        assertVisibleAtFullSize(progress)
        for (neighbor in listOf(title, artist, play, progress)) assertDisjoint(artwork, neighbor)
        assertDisjoint(play, progress)
    }

    private fun assertMetricIcons(card: View, tint: Int, resources: List<Int>) {
        val tiles = listOf(R.id.vehicleTile0, R.id.vehicleTile1, R.id.vehicleTile2, R.id.vehicleTile3)
        for ((id, resource) in tiles.zip(resources)) {
            val tile = card.findViewById<View>(id)
            val icon = tile.findViewById<ImageView>(R.id.tileMetricIcon)
            val value = tile.findViewById<TextView>(R.id.tileValue)
            assertFullyVisibleText(tile.findViewById(R.id.tileLabel))
            assertIcon(icon, resource)
            assertEquals(tint, icon.imageTintList?.defaultColor)
            val iconEdge = CoPlayTokens.dp(card.context, CoPlayTokens.Icon.control)
            assertEquals(iconEdge, icon.width)
            assertEquals(iconEdge, icon.height)
            if (resource == R.drawable.ic_home_tire) {
                assertWheelDiagram(tile, listOf("240", "244", "238", "242"))
                assertTrue(!value.isShown)
                continue
            }
            assertFullyVisibleText(value)
            val unit = tile.findViewById<TextView>(R.id.tileUnit)
            if (unit.isShown) assertFullyVisibleText(unit)
            val detail = tile.findViewById<TextView>(R.id.tileDetail)
            if (detail.isShown) assertFullyVisibleText(detail)
            assertDisjoint(icon, value)
            val confirmation = tile.findViewById<ImageView>(R.id.tileDoorConfirmation)
            if (resource == R.drawable.ic_cp_doors) {
                assertIcon(confirmation, R.drawable.ic_vehicle_confirmation)
                assertDisjoint(confirmation, value)
                assertDisjoint(confirmation, detail)
            } else {
                assertEquals(View.GONE, confirmation.visibility)
            }
        }
    }

    private fun assertWheelDiagram(tile: View, expected: List<String>) {
        val diagram = tile.findViewById<View>(R.id.tileTireDiagram)
        val car = diagram.findViewById<ImageView>(R.id.tileTireCar)
        assertVisibleAtFullSize(car)
        assertFullyVisibleText(tile.findViewById(R.id.tileTireUnit))
        assertFullyVisibleText(tile.findViewById(R.id.tileDetail))
        val carBounds = Rect().also { car.getGlobalVisibleRect(it) }
        for ((position, text) in TirePosition.entries.zip(expected)) {
            val value = diagram.findViewWithTag<TextView>(position)
            assertEquals(position.name, text, value.text.toString())
            assertFullyVisibleText(value)
            val box = Rect().also { value.getGlobalVisibleRect(it) }
            val left = position == TirePosition.FRONT_LEFT || position == TirePosition.REAR_LEFT
            val front = position == TirePosition.FRONT_LEFT || position == TirePosition.FRONT_RIGHT
            assertTrue(if (left) box.right <= carBounds.left else box.left >= carBounds.right)
            assertTrue(if (front) box.centerY() < carBounds.centerY() else box.centerY() > carBounds.centerY())
        }
    }

    private fun assertIcon(view: ImageView, resource: Int) {
        assertVisibleAtFullSize(view)
        assertEquals(resource, shadowOf(view.drawable).createdFromResId)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, view.importantForAccessibility)
    }

    private fun assertDisjoint(first: View, second: View) {
        val firstBounds = Rect()
        val secondBounds = Rect()
        assertTrue(first.getGlobalVisibleRect(firstBounds))
        assertTrue(second.getGlobalVisibleRect(secondBounds))
        assertFalse("${first.id} $firstBounds overlaps ${second.id} $secondBounds", Rect.intersects(firstBounds, secondBounds))
    }

    private val phase2Output = File("build/reports/coplay-home-phase2")

    private fun withHomeViewport(viewport: HomeViewport, test: (CoPlayActivity, View) -> Unit) {
        val oldQualifiers = RuntimeEnvironment.getQualifiers()
        val oldFontScale = RuntimeEnvironment.getFontScale()
        RuntimeEnvironment.setQualifiers("${viewport.locale}-w${viewport.width}dp-h${viewport.configuredHeight}dp-" +
            (if (viewport.width < viewport.configuredHeight) "port" else "land") + "-mdpi")
        RuntimeEnvironment.setFontScale(viewport.fontScale)
        AirPlayPersistence.saveAppAppearance(app, viewport.appearance)
        CarHotspotSettings.setEnabled(app, false)
        AppAppearanceRuntime.resetForTest()
        phase2Output.mkdirs()
        val controller = Robolectric.buildActivity(
            CoPlayActivity::class.java,
            Intent(app, CoPlayActivity::class.java).putExtra("page", "home"),
        ).setup()
        try {
            test(controller.get(), controller.get().window.decorView)
        } finally {
            controller.pause().stop().destroy()
            RuntimeEnvironment.setQualifiers(oldQualifiers)
            RuntimeEnvironment.setFontScale(oldFontScale)
        }
    }

    private fun assertHitTarget(view: View) {
        assertTrue(view.isClickable)
        assertTrue(view.isFocusable)
        assertVisibleAtFullSize(view)
        assertTrue("Touch target ${view.contentDescription ?: view.id} is ${view.width} x ${view.height}", view.width >= 64 && view.height >= 64)
    }

    private fun assertFullyVisibleText(view: TextView, allowEllipsis: Boolean = false) {
        assertVisibleAtFullSize(view)
        val textLayout = view.layout
        assertTrue("No text layout for '${view.text}'", textLayout.lineCount > 0)
        assertTrue("Clipped text '${view.text}'", textLayout.height <= view.height - view.totalPaddingTop - view.totalPaddingBottom)
        if (!allowEllipsis) {
            assertEquals("Truncated text '${view.text}'", view.text.length, textLayout.getLineEnd(textLayout.lineCount - 1))
            assertTrue("Ellipsized text '${view.text}'", (0 until textLayout.lineCount).all { textLayout.getEllipsisCount(it) == 0 })
        }
    }

    private fun assertVisibleAtFullSize(view: View) {
        val bounds = Rect()
        val name = if (view is TextView) view.text else view.contentDescription ?: view.id
        assertTrue("Expected '$name' to be visible", view.getGlobalVisibleRect(bounds))
        assertEquals("Visible width of '$name'", view.width, bounds.width())
        assertEquals("Visible height of '$name'", view.height, bounds.height())
    }

    private fun categoryTitleRes(category: SettingsCategory): Int = when (category) {
        SettingsCategory.OVERVIEW -> R.string.connection
        SettingsCategory.CONNECTION -> R.string.connection
        SettingsCategory.DISPLAY -> R.string.settings_display
        SettingsCategory.AUDIO -> R.string.audio
        SettingsCategory.NAVIGATION -> R.string.settings_navigation_cluster
        SettingsCategory.VEHICLE -> R.string.settings_vehicle_controls
        SettingsCategory.DIAGNOSTICS -> R.string.diagnostics
        SettingsCategory.ADVANCED -> R.string.settings_engineering_lab
        SettingsCategory.LANGUAGE -> R.string.language_section_title
        SettingsCategory.ABOUT -> R.string.settings_system_about
    }

    private fun assertFitsInViewport(view: View, width: Int, height: Int) {
        val bounds = Rect()
        assertTrue(view.getGlobalVisibleRect(bounds))
        assertTrue("Expected bounds $bounds inside 0..$width x 0..$height",
            bounds.left >= 0 && bounds.top >= 0 && bounds.right <= width && bounds.bottom <= height)
    }

    private fun layout(root: View, width: Int, height: Int) {
        repeat(2) {
            root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, width, height)
            if (it == 0) shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun capture(root: View, file: File) {
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        try {
            root.draw(Canvas(bitmap))
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(views(view.getChildAt(i)))
    }
}
