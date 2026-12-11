package run.jianyun.coplay

import android.content.pm.PackageInfo
import android.hardware.display.DisplayManager
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.view.Surface
import run.jianyun.coplay.airplay.AirPlaySession
import run.jianyun.coplay.hud.ClusterMapIntent.*
import run.jianyun.coplay.hud.EcarxOutputSettings
import run.jianyun.coplay.hud.NavigationOutputs
import run.jianyun.coplay.iap2.message.Iap2Messages
import run.jianyun.coplay.iap2.wire.Iap2Frame
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.orchestration.CarPlayController
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedConstruction
import org.mockito.Mockito.*
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
class EcarxClusterFirstFrameTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val controller = mock(CarPlayController::class.java)
    private val sink = mock(AndroidMediaSink::class.java)
    private val session = mock(AirPlaySession::class.java)
    private val surface = mock(Surface::class.java)
    private lateinit var output: EcarxClusterSession
    private lateinit var panels: MockedConstruction<EcarxClusterPresentation>
    private val surfaceCallbacks = mutableListOf<(Surface?) -> Unit>()
    private val frameCallbacks = mutableListOf<(Surface) -> Unit>()
    private val events = mutableListOf<String>()
    private val display = CarPlaySessionDisplay(1920, 1080, Surface.ROTATION_0, true, true, 1920, 1080)

    private fun setGuidanceActive(active: Boolean) {
        val owner = ReflectionHelpers.getStaticField<Any>(Class.forName("run.jianyun.coplay.hud.EcarxHudBridge"), "publication")
        owner.javaClass.getMethod("setGuidanceActive", Boolean::class.javaPrimitiveType).invoke(owner, active)
    }

    @Before fun setup() {
        CarPlayBackgroundSession.clear()
        NavigationOutputs.attachReport(events::add)
        shadowOf(app.packageManager).installPackage(PackageInfo().apply { packageName = "com.ecarx.xui.service" })
        assertEquals(1, ShadowDisplayManager.addDisplay("w1920dp-h720dp"))
        panels = mockConstruction(EcarxClusterPresentation::class.java) { panel, context ->
            assertSame("The window must not retain an Activity context", app, context.arguments()[0])
            @Suppress("UNCHECKED_CAST")
            surfaceCallbacks += context.arguments()[2] as (Surface?) -> Unit
            @Suppress("UNCHECKED_CAST")
            frameCallbacks += context.arguments()[3] as (Surface) -> Unit
            `when`(panel.isShowing).thenReturn(true)
        }
        `when`(controller.activeAirPlaySession()).thenReturn(session)
        `when`(surface.isValid).thenReturn(true)
        CarPlayBackgroundSession.store(controller, sink, 1920, 1080, Any(), display) {}
        CarPlayBackgroundSession.bindEcarxOutputs(app, controller)
        output = ReflectionHelpers.getField(CarPlayBackgroundSession, "clusterOutput")
        NavigationOutputs.onAppOpened(app)
        setGuidanceActive(true)
        val publication = ReflectionHelpers.getStaticField<Any>(
            Class.forName("run.jianyun.coplay.hud.EcarxHudBridge"), "publication",
        )
        publication.javaClass.getMethod("setClusterVisibleWanted", Boolean::class.javaPrimitiveType)
            .invoke(publication, true)
        idle()
    }

    @After fun cleanup() {
        CarPlayBackgroundSession.clear()
        idle()
        panels.close()
        NavigationOutputs.attachReport {}
        setGuidanceActive(false)
        EcarxOutputSettings.setMirrorMainScreen(app, false)
        EcarxOutputSettings.setLaneVisionFallbackEnabled(app, false)
    }

    @Test fun routeAndSurfaceCannotBypassTheCurrentSessionsFirstMainFrame() {
        output.onRouteRequested(SHOWN)
        idle()
        assertTrue(panels.constructed().isEmpty())
        onSurface(surface)
        verifyNoInteractions(sink)
        `when`(session.hasRenderedMainFrame).thenReturn(true)
        output.onSessionChanged()
        idle()
        verify(sink).setSurface(111, surface)
        assertEquals(1, panels.constructed().size)
        clearInvocations(sink)
        `when`(controller.activeAirPlaySession()).thenReturn(mock(AirPlaySession::class.java))
        output.onSessionChanged()
        idle()
        verify(sink).clearSurface(111, surface)
        verify(sink, never()).setSurface(111, surface)
        verify(panels.constructed().single()).dismiss()
    }

    @Test fun activityDestructionAndSameSessionAdoptionKeepTheSameWindowAnd111Surface() {
        openHost()
        val panel = panels.constructed().single()
        val oldHost = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        ReflectionHelpers.setField(oldHost, "controller", controller)
        ReflectionHelpers.setField(oldHost, "sink", sink)
        ReflectionHelpers.setField(oldHost, "activeAirPlaySession", session)
        oldHost.javaClass.getDeclaredMethod("onDestroy").apply { isAccessible = true }.invoke(oldHost)
        CarPlayBackgroundSession.store(controller, sink, 1920, 1080, Any(), display) {}
        CarPlayBackgroundSession.bindEcarxOutputs(app, controller)
        idle()
        assertSame(output, ReflectionHelpers.getField(CarPlayBackgroundSession, "clusterOutput"))
        assertSame(panel, panels.constructed().single())
        verify(panel, never()).dismiss()
        verify(sink, never()).clearSurface(111, surface)
        for (name in listOf("teardownExecutor", "airPlayCommandExecutor")) {
            ReflectionHelpers.getField<ExecutorService>(oldHost, name).shutdownNow()
        }
        ReflectionHelpers.getField<Handler>(oldHost, "mainHandler").removeCallbacksAndMessages(null)
    }

    @Test fun mainSurfaceAttachmentOnlyBinds110() {
        openHost()
        clearInvocations(sink)
        val host = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        ReflectionHelpers.setField(host, "sink", sink)
        val main = mock(Surface::class.java)
        host.javaClass.getDeclaredMethod("attachSurface", Surface::class.java)
            .apply { isAccessible = true }.invoke(host, main)
        verify(sink).setSurface(110, main)
        verifyNoMoreInteractions(sink)
        for (name in listOf("teardownExecutor", "airPlayCommandExecutor")) {
            ReflectionHelpers.getField<ExecutorService>(host, name).shutdownNow()
        }
    }

    @Test fun laneSamplingFollowsTheSessionAfterTheHostDetaches() {
        val host = Any()
        CarPlayBackgroundSession.store(controller, sink, 1920, 1080, host, display) {}
        EcarxOutputSettings.setLaneVisionFallbackEnabled(app, true)
        idle()
        verify(sink).mainScreenReceiving

        CarPlayBackgroundSession.detachHost(host, app)
        clearInvocations(sink)
        shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
        verify(sink).mainScreenReceiving

        CarPlayBackgroundSession.clear(controller)
        clearInvocations(sink)
        shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
        verify(sink, never()).mainScreenReceiving
    }

    @Test fun turnChangesReplaceTheLaneReaderAndStreamStopDetachesIt() {
        val bridgeType = Class.forName("run.jianyun.coplay.hud.EcarxHudBridge")
        val bridge = bridgeType.getField("INSTANCE").get(null)
        val onFrame = bridgeType.getMethod("onFrame", Iap2Frame::class.java, String::class.java)
        val previousSession = ReflectionHelpers.getStaticField<Any?>(bridgeType, "currentSession")
        val previousContext = ReflectionHelpers.getStaticField<Any?>(bridgeType, "context")
        val previousEcarx = ReflectionHelpers.getStaticField<Boolean>(NavigationOutputs::class.java, "useEcarx")
        val reader = mock(ImageReader::class.java)
        val replacementReader = mock(ImageReader::class.java)
        `when`(reader.surface).thenReturn(surface)
        `when`(replacementReader.surface).thenReturn(mock(Surface::class.java))
        `when`(sink.mainScreenReceiving).thenReturn(true)
        ReflectionHelpers.setStaticField(bridgeType, "currentSession", { true })
        ReflectionHelpers.setStaticField(bridgeType, "context", app)
        ReflectionHelpers.setStaticField(NavigationOutputs::class.java, "useEcarx", true)
        mockStatic(ImageReader::class.java).use { readers ->
            readers.`when`<ImageReader> { ImageReader.newInstance(1920, 1080, PixelFormat.RGBA_8888, 2) }
                .thenReturn(reader, replacementReader)
            try {
                onFrame.invoke(bridge, Iap2Messages.buildRaw(0x5202) { u16(1, 7); u8(3, 2) }, "test")
                onFrame.invoke(bridge, Iap2Messages.buildRaw(0x5201) {
                    u8(1, 1); u16List(0x0d, listOf(7)); u32(0x0a, 350); string(0x13, "AMap")
                }, "test")
                EcarxOutputSettings.setClusterLanePreviewEnabled(app, true)
                idle()
                val capture = ReflectionHelpers.getField<LaneVisionCapture>(CarPlayBackgroundSession, "laneVisionCapture")
                val first = ReflectionHelpers.getField<Any?>(capture, "capture")
                assertNotNull("status=${NavigationOutputs.laneVisionStatus()} events=$events", first)
                val firstTicket = ReflectionHelpers.getField<Long>(first, "ticket")
                onFrame.invoke(bridge, Iap2Messages.buildRaw(0x5202) { u16(1, 8); u8(3, 3) }, "test")
                onFrame.invoke(bridge, Iap2Messages.buildRaw(0x5201) { u16List(0x0d, listOf(8)); u32(0x0a, 200) }, "test")
                shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
                val next = ReflectionHelpers.getField<Any?>(capture, "capture")
                assertNotSame(first, next)
                assertSame(replacementReader, ReflectionHelpers.getField<ImageReader>(next, "reader"))
                assertNotEquals(firstTicket, ReflectionHelpers.getField<Long>(next, "ticket"))
                readers.verify({ ImageReader.newInstance(1920, 1080, PixelFormat.RGBA_8888, 2) }, times(2))
                verify(sink).setLaneVisionSurface(replacementReader.surface)
                verify(sink, never()).setLaneVisionSurface(null)
                shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
                assertSame(next, ReflectionHelpers.getField<Any?>(capture, "capture"))
                readers.verify({ ImageReader.newInstance(1920, 1080, PixelFormat.RGBA_8888, 2) }, times(2))
                clearInvocations(sink)
                `when`(sink.mainScreenReceiving).thenReturn(false)
                shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
                assertNull(ReflectionHelpers.getField<Any?>(capture, "capture"))
                verify(sink).setLaneVisionSurface(null)
            } finally {
                EcarxOutputSettings.setClusterLanePreviewEnabled(app, false)
                idle()
                ReflectionHelpers.setStaticField(bridgeType, "currentSession", previousSession)
                ReflectionHelpers.setStaticField(bridgeType, "context", previousContext)
                ReflectionHelpers.setStaticField(NavigationOutputs::class.java, "useEcarx", previousEcarx)
            }
        }
    }

    @Test fun routeEndDisconnectAndRestartClearOnlyTheirOwnSurface() {
        openHost()
        output.onRouteRequested(NO_ROUTE)
        idle()
        verify(sink).clearSurface(111, surface)
        verify(panels.constructed().single()).dismiss()
        output.onRouteRequested(SHOWN)
        idle()
        onSurface(surface)
        `when`(controller.activeAirPlaySession()).thenReturn(null)
        output.onSessionChanged()
        idle()
        verify(panels.constructed().last()).dismiss()
        CarPlayBackgroundSession.clear(controller, keepOwner = true)
        idle()
        verify(controller).clearClusterOutputStateListener(ReflectionHelpers.getField(output, "stateListener"))
        assertNull(ReflectionHelpers.getField(CarPlayBackgroundSession, "clusterOutput"))
    }

    @Test fun junctionImageChangesReachThePanelBeforeTheNextGuidanceTick() {
        val bridgeType = Class.forName("run.jianyun.coplay.hud.EcarxHudBridge")
        val bridge = bridgeType.getField("INSTANCE").get(null)
        val onFrame = bridgeType.getMethod("onFrame", Iap2Frame::class.java, String::class.java)
        val previousSession = ReflectionHelpers.getStaticField<Any?>(bridgeType, "currentSession")
        val previousEcarx = ReflectionHelpers.getStaticField<Boolean>(NavigationOutputs::class.java, "useEcarx")
        ReflectionHelpers.setStaticField(bridgeType, "currentSession", { true })
        ReflectionHelpers.setStaticField(NavigationOutputs::class.java, "useEcarx", true)
        try {
            onFrame.invoke(bridge, Iap2Messages.buildRaw(0x5202) { u16(1, 7); u8(3, 2) }, "test")
            onFrame.invoke(bridge, Iap2Messages.buildRaw(0x5201) {
                u8(1, 1); u16List(0x0d, listOf(7)); u32(0x0a, 350); string(0x13, "AMap")
            }, "test")
            EcarxOutputSettings.setLaneVisionFallbackEnabled(app, true)
            EcarxOutputSettings.setClusterJunctionImageEnabled(app, true)
            var currentImage: Bitmap? = null
            ReflectionHelpers.setField(output, "junctionImage", { currentImage })
            openHost()
            assertTrue(output.updateJunctionEligibility())

            val panel = panels.constructed().single()
            val photo = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            clearInvocations(panel)
            currentImage = photo
            output.onJunctionImageChanged()
            verify(panel, never()).setJunctionImage(photo)
            idle()
            verify(panel).setJunctionImage(photo)

            currentImage = null
            output.onJunctionImageChanged()
            idle()
            verify(panel).setJunctionImage(null)
        } finally {
            EcarxOutputSettings.setClusterJunctionImageEnabled(app, false)
            ReflectionHelpers.setStaticField(bridgeType, "currentSession", previousSession)
            ReflectionHelpers.setStaticField(NavigationOutputs::class.java, "useEcarx", previousEcarx)
        }
    }

    @Test fun hidingAndRestoringReusesTheLiveMapAndAnnouncesItsReadinessAgain() {
        openHost()
        frameCallbacks.single()(surface)
        idle()
        clearInvocations(controller, sink)
        events.clear()
        repeat(2) { output.onRouteRequested(HIDDEN); idle() }
        verify(controller, never()).setClusterOutputVisible(false)
        verify(sink, never()).clearSurface(111, surface)
        verify(panels.constructed().single(), never()).dismiss()
        assertFalse(events.any { "presentation request" in it })
        repeat(2) { output.onRouteRequested(SHOWN); idle() }
        assertEquals(1, events.count { "presentation request show=true" in it })
        assertEquals(1, panels.constructed().size)
        output.onRouteRequested(HIDDEN)
        output.onRouteRequested(NO_ROUTE)
        idle()
        verify(sink).clearSurface(111, surface)
        verify(panels.constructed().single()).dismiss()
    }

    @Test fun aRouteStartingHiddenWaitsForAVisibilityRequestBeforePreparingItsMap() {
        `when`(session.hasRenderedMainFrame).thenReturn(true)
        repeat(2) {
            output.onRouteRequested(HIDDEN)
            output.onSessionChanged()
            idle()
        }
        assertTrue(panels.constructed().isEmpty())
        verifyNoInteractions(sink)
        verify(controller, never()).setClusterOutputVisible(true)
        assertFalse(events.any { "presentation request show=true" in it })

        output.onRouteRequested(SHOWN)
        idle()
        verify(panels.constructed().single()).show()
        surfaceCallbacks.single()(surface)
        verify(sink).setSurface(111, surface)
        verify(controller, atLeastOnce()).setClusterOutputVisible(true)
        assertFalse(events.any { "presentation request show=true" in it })
        frameCallbacks.single()(surface)
        idle()
        assertEquals(1, events.count { "presentation request show=true" in it })
        verify(panels.constructed().single(), never()).dismiss()

        output.onRouteRequested(HIDDEN)
        idle()
        verify(panels.constructed().single(), never()).dismiss()
        output.onRouteRequested(NO_ROUTE)
        idle()
        clearInvocations(controller, sink)
        output.onRouteRequested(HIDDEN)
        output.onSessionChanged()
        idle()
        assertEquals(1, panels.constructed().size)
        verifyNoInteractions(sink)
        verify(controller, never()).setClusterOutputVisible(true)
    }

    @Test fun theWindowWaitsForAValidSurfaceBeforeClaimingProjectionOrPhoneUi() {
        `when`(session.hasRenderedMainFrame).thenReturn(true)
        output.onRouteRequested(SHOWN)
        idle()
        assertEquals(1, panels.constructed().size)
        verify(controller, never()).setClusterOutputVisible(true)
        assertTrue(NavigationOutputs.diagnosticReport(app).contains("projectionWanted=false"))
        onSurface(mock(Surface::class.java))
        verify(controller, never()).setClusterOutputVisible(true)
        onSurface(surface)
        verify(controller, atLeastOnce()).setClusterOutputVisible(true)
        assertFalse(NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))
        frameCallbacks.last()(surface)
        idle()
        assertTrue(NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))
    }

    @Test fun staleControllerClearAndOldOutputCloseCannotReleaseReplacementOwner() {
        openHost()
        val next = mock(CarPlayController::class.java)
        val nextSink = mock(AndroidMediaSink::class.java)
        `when`(next.activeAirPlaySession()).thenReturn(session)
        CarPlayBackgroundSession.store(next, nextSink, 1920, 1080, Any(), display) {}
        CarPlayBackgroundSession.bindEcarxOutputs(app, next)
        val replacement = ReflectionHelpers.getField<EcarxClusterSession>(CarPlayBackgroundSession, "clusterOutput")
        replacement.onRouteRequested(SHOWN)
        idle()
        CarPlayBackgroundSession.clear(controller)
        output.close()
        idle()
        assertSame(replacement, ReflectionHelpers.getField(CarPlayBackgroundSession, "clusterOutput"))
        verify(panels.constructed().last(), never()).dismiss()
        verify(next, never()).clearClusterOutputStateListener(ReflectionHelpers.getField(replacement, "stateListener"))
    }

    @Test fun displayRemovalClosesWindowAndReturningDisplayRestoresRequestedRoute() {
        openHost()
        val listener = ReflectionHelpers.getField<DisplayManager.DisplayListener>(output, "displayListener")
        listener.onDisplayRemoved(1)
        idle()
        verify(sink).clearSurface(111, surface)
        verify(panels.constructed().single()).dismiss()
        listener.onDisplayAdded(1)
        idle()
        assertEquals(2, panels.constructed().size)
    }

    @Test fun lateSurfaceCallbacksFromAnOldWindowCannotDetachTheReplacement() {
        openHost()
        output.onRouteRequested(NO_ROUTE)
        idle()
        output.onRouteRequested(SHOWN)
        idle()
        val replacement = mock(Surface::class.java)
        surfaceCallbacks.last()(replacement)
        clearInvocations(sink)
        surfaceCallbacks.first()(null)
        surfaceCallbacks.first()(surface)
        verifyNoInteractions(sink)
        assertSame(replacement, ReflectionHelpers.getField(output, "surface"))
    }

    @Test fun advancedMirrorUsesMainStreamAndOnlyChangesAtTheNextSession() {
        run.jianyun.coplay.hud.EcarxOutputSettings.setMirrorMainScreen(app, true)
        val mirrored = mock(AirPlaySession::class.java)
        `when`(mirrored.hasRenderedMainFrame).thenReturn(true)
        `when`(controller.activeAirPlaySession()).thenReturn(mirrored)
        output.onRouteRequested(SHOWN)
        idle()
        onSurface(surface)
        verify(sink).setMirrorSurface(110, "ecarx-cluster-main", surface)
        verify(sink, never()).setSurface(111, surface)
        verify(panels.constructed().last()).setVideoSize(1920, 1080)
        assertTrue("Mirror mode does not wait for stream 111", NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))
        verify(controller, never()).setClusterOutputVisible(true)

        run.jianyun.coplay.hud.EcarxOutputSettings.setMirrorMainScreen(app, false)
        clearInvocations(sink)
        output.onSessionChanged()
        idle()
        verify(sink).setMirrorSurface(110, "ecarx-cluster-main", surface)
        verify(sink, never()).setSurface(111, surface)

        `when`(session.hasRenderedMainFrame).thenReturn(true)
        `when`(controller.activeAirPlaySession()).thenReturn(session)
        output.onSessionChanged()
        idle()
        verify(sink).setMirrorSurface(110, "ecarx-cluster-main", null)
        onSurface(surface)
        verify(sink).setSurface(111, surface)
        verify(sink, never()).clearSurface(110, surface)
    }

    @Test fun independentProjectionWaitsForTheCurrentBindingsFirstTextureFrame() {
        events.clear()
        openHost()
        assertFalse("A bound Surface must request phone content before arming the platform projection",
            NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))
        verify(controller, atLeastOnce()).setClusterOutputVisible(true)
        assertTrue("Waiting for pixels retains navigation ownership", NavigationOutputs.diagnosticReport(app).contains(" active=true"))
        assertTrue(events.none { "lifecycle stop" in it || "lane clear" in it })
        frameCallbacks.last()(surface)
        idle()
        assertTrue(NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))
    }

    @Test fun replacingTheSurfaceAndRetogglingWaitAgainAndIgnoreLateFrames() {
        openHost()
        frameCallbacks.last()(surface)
        idle()
        assertTrue(NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))
        events.clear()
        repeat(3) { frameCallbacks.last()(surface); idle() }
        assertTrue(events.none { "presentation request show=true" in it })

        val replacement = mock(Surface::class.java)
        `when`(replacement.isValid).thenReturn(true)
        surfaceCallbacks.last()(replacement)
        assertFalse(NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))
        frameCallbacks.last()(surface)
        idle()
        assertFalse(NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))
        frameCallbacks.last()(replacement)
        idle()
        assertTrue(NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))

        output.onRouteRequested(NO_ROUTE)
        frameCallbacks.last()(replacement)
        idle()
        assertFalse(NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))
        output.onRouteRequested(SHOWN)
        idle()
        onSurface(replacement)
        frameCallbacks.first()(replacement)
        idle()
        assertFalse(NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))
        output.onRouteRequested(NO_ROUTE)
        frameCallbacks.last()(replacement)
        idle()
        assertFalse(NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))
        output.onRouteRequested(SHOWN)
        idle()
        onSurface(replacement)
        frameCallbacks.last()(replacement)
        output.close()
        idle()
        assertFalse(NavigationOutputs.diagnosticReport(app).contains("projectionWanted=true"))
    }

    @Test fun ordinaryDiagnosticsCoalesceWindowFailuresAndObserveRecovery() {
        panels.close()
        var fail = true
        panels = mockConstruction(EcarxClusterPresentation::class.java) { panel, _ ->
            if (fail) doThrow(IllegalStateException("private display name")).`when`(panel).show()
        }
        `when`(session.hasRenderedMainFrame).thenReturn(true)
        output.onRouteRequested(SHOWN)
        idle()
        output.onSessionChanged()
        idle()
        assertEquals(1, events.count { "panel window show-failed" in it })
        assertTrue(events.none { "private display name" in it })
        fail = false
        output.onSessionChanged()
        idle()
        assertEquals(1, events.count { "panel window shown" in it })
    }

    @Test fun ordinaryDiagnosticsObserveEachBindingOnceWithoutClaimingPhysicalDisplay() {
        openHost()
        events.clear()
        repeat(3) {
            output.onRouteRequested(SHOWN)
            output.onSessionChanged()
            idle()
            frameCallbacks.last()(surface)
        }
        assertEquals(1, events.count { "panel video first-frame" in it })
        assertTrue(events.single { "panel video first-frame" in it }.contains("physicalDisplay=unobserved"))
        assertTrue(events.none { "panel intent" in it })

        output.onRouteRequested(NO_ROUTE)
        idle()
        output.onRouteRequested(SHOWN)
        idle()
        onSurface(surface)
        frameCallbacks.first()(surface)
        assertEquals(1, events.count { "panel video first-frame" in it })
        val replacementSession = mock(AirPlaySession::class.java)
        `when`(controller.activeAirPlaySession()).thenReturn(replacementSession)
        frameCallbacks.last()(surface)
        assertEquals(1, events.count { "panel video first-frame" in it })
        `when`(controller.activeAirPlaySession()).thenReturn(session)
        repeat(3) { frameCallbacks.last()(surface) }
        assertEquals(2, events.count { "panel video first-frame" in it })
        assertEquals(1, events.count { "panel surface attached" in it })
        assertEquals(1, events.count { "panel surface detached" in it })
        assertEquals(2, events.count { "panel intent" in it })
    }

    private fun openHost() {
        `when`(session.hasRenderedMainFrame).thenReturn(true)
        output.onRouteRequested(SHOWN)
        idle()
        onSurface(surface)
    }
    private fun onSurface(value: Surface?) = output.javaClass.getDeclaredMethod("onSurface", Surface::class.java)
        .apply { isAccessible = true }.invoke(output, value)
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
}
