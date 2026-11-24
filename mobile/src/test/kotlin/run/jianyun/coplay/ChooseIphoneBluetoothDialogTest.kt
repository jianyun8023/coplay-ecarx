package run.jianyun.coplay

import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowBluetoothAdapter
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** What "Choose iPhone" says when Android's Bluetooth is missing, off, or will not stay on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-w1920dp-h1080dp-land-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class ChooseIphoneBluetoothDialogTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private var activity: CoPlayActivity? = null
    private var controller: ActivityController<CoPlayActivity>? = null
    private var previousChoreographerPaused = false

    @After fun tearDown() {
        // Close any dialog this test opened before tearing the window down.
        ShadowAlertDialog.getShownDialogs().forEach { it.dismiss() }
        // Drive the Activity through its real lifecycle to detach views and cancel animators.
        controller?.let { ctl ->
            ctl.pause()
            ctl.stop()
            ctl.destroy()
        }
        ShadowChoreographer.setPaused(previousChoreographerPaused)
        ShadowBluetoothAdapter.setIsBluetoothSupported(true)
        AppAppearanceRuntime.resetForTest()
        context.getSharedPreferences("coplay_settings", 0).edit().clear().commit()
        context.getSharedPreferences("coplay_settings", 0).edit().clear().commit()
    }

    /** Pause the frame clock before the window is created so Robolectric's visible()/idle() cannot spin an
     *  infinite home animation; the caller restores it in tearDown. Frames are advanced explicitly below. */
    private fun open(): CoPlayActivity {
        previousChoreographerPaused = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(true)
        return Robolectric.buildActivity(CoPlayActivity::class.java).setup()
            .also { controller = it }.get().also { activity = it }
    }

    /** Run already-posted main-thread tasks without draining future/re-posting frame callbacks. */
    private fun settle() {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
    }

    /** Advance the paused frame clock by a bounded number of frames (no runToEndOfTasks). */
    private fun frames(count: Int = 2) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16L * count))
    }

    private fun choosePhone(screen: CoPlayActivity): AlertDialog {
        screen.choosePhone()
        settle()
        frames()
        return ShadowAlertDialog.getLatestAlertDialog()
    }

    private fun texts(dialog: AlertDialog): List<String> = descendants(dialog.window!!.decorView)
        .filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }.toList()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    // Issue 703's screen: the car's own Bluetooth is on, Android has none, and CoPlay asked to turn it on.
    @Test fun aHeadUnitWithoutAndroidBluetoothIsToldSoInsteadOfBeingSentToASwitch() {
        ShadowBluetoothAdapter.setIsBluetoothSupported(false)
        val screen = open()
        val dialog = choosePhone(screen)
        val shown = texts(dialog)
        assertTrue(shown.toString(), screen.getString(R.string.bluetooth_cannot_open_connections) in shown)
        assertFalse(shown.toString(), screen.getString(R.string.turn_on_bluetooth) in shown)
        assertFalse(shown.toString(), screen.getString(R.string.enable_the_car_s_bluetooth_and_pair_your_iphone_first) in shown)
        assertEquals(screen.getString(R.string.got_it), dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
        assertEquals(View.GONE, dialog.getButton(AlertDialog.BUTTON_NEGATIVE).visibility)
    }

    @Test fun bluetoothThatIsOffIsAskedForAsBefore() {
        shadowOf(context.getSystemService(BluetoothManager::class.java).adapter).setEnabled(false)
        val screen = open()
        val dialog = choosePhone(screen)
        val shown = texts(dialog)
        assertTrue(shown.toString(), screen.getString(R.string.turn_on_bluetooth) in shown)
        assertTrue(shown.toString(), screen.getString(R.string.enable_the_car_s_bluetooth_and_pair_your_iphone_first) in shown)
        assertEquals(screen.getString(R.string.open_bluetooth), dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
    }

    // Issue 581's head unit: the switch in Android's settings turns itself off again.
    @Test fun bluetoothStillOffAfterAVisitToItsSettingsGetsTheHint() {
        shadowOf(context.getSystemService(BluetoothManager::class.java).adapter).setEnabled(false)
        val screen = open()
        val hint = screen.getString(R.string.bluetooth_will_not_stay_on_hint)
        val first = choosePhone(screen)
        assertFalse(texts(first).toString(), texts(first).any { hint in it })
        first.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        settle()
        frames()
        assertFalse("first dialog should be dismissed after Open Bluetooth", first.isShowing)

        val second = choosePhone(screen)
        val message = texts(second).single { screen.getString(R.string.enable_the_car_s_bluetooth_and_pair_your_iphone_first) in it }
        assertTrue(message, message.endsWith(hint))
        assertEquals(screen.getString(R.string.open_bluetooth), second.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
    }

    // Declining the dialog is not a visit to the settings: nothing suggests the switch failed.
    @Test fun choosingLaterDoesNotBringTheHint() {
        shadowOf(context.getSystemService(BluetoothManager::class.java).adapter).setEnabled(false)
        val screen = open()
        choosePhone(screen).getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        settle()
        frames()
        val again = texts(choosePhone(screen))
        assertFalse(again.toString(), again.any { screen.getString(R.string.bluetooth_will_not_stay_on_hint) in it })
    }

    @Test fun bluetoothThatIsOnGoesOnToPairing() {
        shadowOf(context.getSystemService(BluetoothManager::class.java).adapter).setEnabled(true)
        val screen = open()
        val shown = texts(choosePhone(screen))
        assertTrue(shown.toString(), screen.getString(R.string.pair_your_iphone) in shown)
        assertFalse(shown.toString(), screen.getString(R.string.turn_on_bluetooth) in shown)
    }

    @Test fun selectingADeviceWaitsForConfirmationAndCancelKeepsTheSavedPhone() {
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(true)
        val first = adapter.getRemoteDevice("00:11:22:33:44:01").also { shadowOf(it).setName("Alice iPhone") }
        val second = adapter.getRemoteDevice("00:11:22:33:44:02").also { shadowOf(it).setName("Work iPhone") }
        shadowOf(adapter).setBondedDevices(setOf(first, second))
        CoPlayPreferences.savePhone(context, first.address, first.name)
        val screen = open()
        val dialog = choosePhone(screen)
        assertEquals(0, dialog.listView.checkedItemPosition)
        shadowOf(dialog).clickOnItem(1)
        assertTrue(dialog.isShowing)
        assertEquals(first.address, CoPlayPreferences.phoneAddress(context))
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        settle()
        assertEquals(first.address, CoPlayPreferences.phoneAddress(context))
        val confirmed = choosePhone(screen)
        shadowOf(confirmed).clickOnItem(1)
        confirmed.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        settle()
        assertEquals(second.address, CoPlayPreferences.phoneAddress(context))
    }

    @Test fun noSavedDeviceRequiresAnExplicitSelectionAndCloseClearsPendingConnection() {
        val screen = open()
        var selected = -1
        var cancelled = false
        val dialog = screen.showDevicePicker(listOf("iPhone", "Work iPhone"), -1, true, {}, { cancelled = true }) { selected = it }
        assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
        assertEquals(-1, dialog.listView.checkedItemPosition)
        shadowOf(dialog).clickOnItem(1)
        assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
        assertEquals(-1, selected)
        dialog.cancel()
        settle()
        assertTrue(cancelled)
        assertEquals(-1, selected)
    }

    @Test fun pairingEntryDoesNotConfirmTheDraft() {
        val screen = open()
        var paired = false
        var confirmed = false
        val dialog = screen.showDevicePicker(listOf("iPhone"), 0, false, { paired = true }, {}) { confirmed = true }
        val footer = dialog.listView.adapter.getView(1, null, dialog.listView)
        footer.findViewById<View>(R.id.devicePickerPair).performClick()
        assertTrue(paired)
        assertFalse(confirmed)
        assertFalse(dialog.isShowing)
    }


    @Test fun anEmptyPickerKeepsPairingAvailableAndCannotConfirm() {
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(true)
        shadowOf(adapter).setBondedDevices(emptySet())
        val screen = open()
        val dialog = choosePhone(screen)
        assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
        assertEquals(1, dialog.listView.adapter.count)
        val footer = dialog.listView.adapter.getView(0, null, dialog.listView)
        assertTrue(footer.findViewById<View>(R.id.devicePickerPair).isEnabled)
    }
}
