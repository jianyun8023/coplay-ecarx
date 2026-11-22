package run.jianyun.coplay

import android.content.ActivityNotFoundException
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Resources
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.os.Looper
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.view.ViewGroup
import android.view.Surface
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import run.jianyun.coplay.host.R
import run.jianyun.coplay.media.AndroidMediaSink
import run.jianyun.coplay.orchestration.CarPlayController
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 33], qualifiers = "en-w1920dp-h1080dp-land-mdpi", manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class CarButtonImagePickerTest {
    @Test fun carButtonHasOneImageChoiceThatOpensDocumentLocations() = withHome { activity ->
        val buttons = homeButtons(activity)
        val choose = buttons.single { it.text == activity.getString(R.string.choose_image) }
        choose.performClick()
        assertDocumentFilter(shadowOf(activity).nextStartedActivityForResult.intent)
        assertNull(shadowOf(activity).nextStartedActivityForResult)
    }

    @Test fun homeChoiceFallsBackOnlyWhenDocumentPickerIsMissingAndReportsFinalFailure() = withHome { activity ->
        val events = mutableListOf<String>()
        var contentMissing = false
        ReflectionHelpers.setField(activity, "iconDocumentPicker", launcher(ActivityResultContracts.OpenDocument()) {
            events.add("document")
            throw ActivityNotFoundException("No document picker")
        })
        ReflectionHelpers.setField(activity, "iconPicker", launcher(ActivityResultContracts.GetContent()) {
            assertEquals("image/*", it)
            events.add("content")
            if (contentMissing) throw ActivityNotFoundException("No content picker")
        })
        val choose = homeButtons(activity).single { it.text == activity.getString(R.string.choose_image) }
        choose.performClick()
        assertEquals(listOf("document", "content"), events)
        contentMissing = true
        choose.performClick()
        assertEquals(listOf("document", "content", "document", "content"), events)
        assertEquals(activity.getString(R.string.this_head_unit_has_no_image_picker), ShadowToast.getTextOfLatestToast())
    }

    @Test fun otherDocumentFailuresDoNotLaunchASecondPicker() {
        val denied = SecurityException("No document access")
        var contentLaunches = 0
        val result = launchCarButtonImagePicker(
            openDocument = { throw denied },
            getContent = { contentLaunches++ },
        )
        assertSame(denied, result.exceptionOrNull())
        assertEquals(0, contentLaunches)
    }

    @Test fun withoutASystemDocumentPickerTheContentPickerGoesFirst() {
        val events = mutableListOf<String>()
        launchCarButtonImagePicker(
            openDocument = { events.add("document") },
            getContent = { events.add("content"); throw ActivityNotFoundException("No content picker") },
            documentPickerIsSystem = false,
        )
        assertEquals(listOf("content", "document"), events)
    }

    @Test fun onlyNonSystemDocumentHandlersCountAsNoSystemPicker() {
        val context = RuntimeEnvironment.getApplication()
        assertTrue(context.documentPickerIsSystem())
        installDocumentHandler("app.interceptor", 0)
        assertFalse(context.documentPickerIsSystem())
        installDocumentHandler("com.android.documentsui", ApplicationInfo.FLAG_SYSTEM)
        assertTrue(context.documentPickerIsSystem())
    }

    private fun installDocumentHandler(packageName: String, flags: Int) {
        val packages = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        val activity = ActivityInfo().apply {
            this.packageName = packageName
            name = "$packageName.Picker"
            applicationInfo = ApplicationInfo().apply { this.packageName = packageName; this.flags = flags }
        }
        packages.addOrUpdateActivity(activity)
        packages.addIntentFilterForActivity(ComponentName(packageName, activity.name), IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType("image/*")
        })
    }

    @Test fun vehicleSettingsUseThePackagedDefaultIcon() {
        withHome { activity ->
            AirPlayPersistence.clearCustomAirPlayIcon(activity)
            val controls = LinearLayout(activity)
            activity.carButtonControls(controls)
            val preview = views(controls).filterIsInstance<ImageView>().single()
            assertPackagedDefaultIcon(activity.resources, preview)
        }

    }

    @Test fun savingCarButtonNameMarksTheActiveSessionWithoutStoppingIt() = withHome { activity ->
        val session = mock(CarPlayController::class.java)
        val sink = mock(AndroidMediaSink::class.java)
        val previousName = AirPlayPersistence.loadOemLabel(activity)
        var stops = 0
        CarPlayBackgroundSession.store(session, sink, 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480)) {
            stops++
        }
        CarPlayBackgroundSession.active = true
        PendingReconnect.clear()
        try {
            activity.coordinator.navigate(run.jianyun.coplay.navigation.Screen.Settings(activity.settingsCategory))
            activity.coordinator.updateSettingsCategory(SettingsCategory.VEHICLE)
            activity.render()
            fun reconnectButton() = views(activity.window.decorView).filterIsInstance<Button>().single {
                it.text == activity.getString(R.string.settings_reconnect_now)
            }
            assertFalse(reconnectButton().isShown)
            val name = views(activity.window.decorView).filterIsInstance<Button>().single {
                it.text.startsWith(activity.getString(R.string.car_button_name) + " · ")
            }
            name.performClick()
            val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            views(dialog.window!!.decorView).filterIsInstance<EditText>().single().setText("My car")
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))

            assertEquals("My car", AirPlayPersistence.loadOemLabel(activity))
            assertTrue(PendingReconnect.isPending(session))
            assertTrue(reconnectButton().isShown)
            assertSame(session, CarPlayBackgroundSession.snapshot()?.controller)
            assertEquals(0, stops)
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally {
            AirPlayPersistence.saveOemLabel(activity, previousName)
            PendingReconnect.clear()
        }
    }

    private fun assertPackagedDefaultIcon(resources: Resources, preview: ImageView) {
        val actual = (preview.drawable as BitmapDrawable).bitmap
        val expected = BitmapFactory.decodeResource(resources, R.raw.ic_car_home)
        assertTrue(actual.sameAs(expected))
    }

    private fun assertDocumentFilter(intent: Intent) {
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, intent.action)
        assertEquals(listOf("image/*"), intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList())
        assertTrue(!intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
    }

    private fun homeButtons(activity: CoPlayActivity): List<Button> {
        val controls = LinearLayout(activity)
        activity.carButtonControls(controls)
        return views(controls).filterIsInstance<Button>().toList()
    }

    private fun <I, O> launcher(contract: ActivityResultContract<I, O>, onLaunch: (I) -> Unit) =
        object : ActivityResultLauncher<I>() {
            override fun launch(input: I, options: ActivityOptionsCompat?) = onLaunch(input)
            override fun unregister() = Unit
            override fun getContract() = contract
        }

    private fun withHome(check: (CoPlayActivity) -> Unit) {
        CarPlayBackgroundSession.clear()
        val previouslyPaused = ShadowChoreographer.isPaused()
        // setup() already makes the window visible and drains its pending work.
        ShadowChoreographer.setPaused(true)
        try {
            val controller = Robolectric.buildActivity(CoPlayActivity::class.java)
            val activity = controller.get()
            activity.setTheme(android.R.style.Theme_Material_NoActionBar)
            controller.setup()
            try {
                check(activity)
            } finally {
                ShadowAlertDialog.getShownDialogs().forEach { it.dismiss() }
                controller.pause().stop().destroy()
            }
        } finally {
            ShadowChoreographer.setPaused(previouslyPaused)
            CarPlayBackgroundSession.clear()
        }
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }
}
