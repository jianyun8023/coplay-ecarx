// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.content.Intent
import android.content.pm.PackageInfo
import android.os.Looper
import android.widget.Button
import android.widget.Switch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "zh-rCN-w1920dp-h1080dp-land-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class LaneMaterialSettingsTest {
    @Test fun startsOffStopsOnDisconnectAndScopesTheQrPageToTheSelectedBatch() {
        val paused = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(true)
        val intent = Intent(RuntimeEnvironment.getApplication(), CoPlayActivity::class.java).putExtra("page", "settings")
        val controller = Robolectric.buildActivity(CoPlayActivity::class.java, intent)
        val activity = controller.get()
        shadowOf(activity.packageManager).installPackage(PackageInfo().apply { packageName = "com.ecarx.xui.service" })
        controller.setup()
        shadowOf(Looper.getMainLooper()).idle()
        val store = LaneMaterials.store(activity)
        try {
            activity.openSettingsCategory(SettingsCategory.ABOUT)
            fun toggle() = activity.descendants(activity.window.decorView).filterIsInstance<Switch>()
                .single { it.contentDescription == activity.getString(R.string.lane_samples) }
            fun download(title: Int) = activity.descendants(activity.window.decorView).filterIsInstance<Button>()
                .single { it.text == activity.getString(title) }.performClick()
            assertFalse(toggle().isChecked)
            assertNull(LaneMaterials.active)
            toggle().toggle()
            assertTrue(toggle().isChecked)
            assertNotNull(LaneMaterials.active)
            CarPlayBackgroundSession.active = true
            CarPlayBackgroundSession.active = false
            assertNull(LaneMaterials.active)
            activity.render()
            assertFalse(toggle().isChecked)
            store.save("v15-rev_2026-12-12T021530.123Z_1234", "2026-12-12T021530.123Z_1-manual",
                sequenceOf("0.png" to byteArrayOf(42)))
            toggle().toggle()
            download(R.string.lane_samples_stop_export)
            assertNull(LaneMaterials.active)
            awaitSettingsWork { activity.page == "backup" }
            val batch = activity.diagnosticsState.laneTransfer!!
            val page = activity.laneMaterialPage(batch).decodeToString()
            assertTrue(page.contains("2026-12-12T02:15:30.123Z"))
            assertTrue(page.contains("v15-rev"))
            assertFalse(page.contains("{{"))
            assertFalse(page.contains("href=\"export\""))
            activity.navigateBack()
            assertNull(activity.diagnosticsState.laneTransfer)
            assertNull(activity.backupServer)
            assertEquals(1, store.snapshot().size)
            store.save("v16-rev_2026-12-13T021530.123Z_5678", "2026-12-13T021530.123Z_2-loss",
                sequenceOf("0.png" to byteArrayOf(51)))
            for (selected in listOf(1, 2, 0)) {
                download(R.string.lane_samples_export)
                awaitSettingsWork { ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true }
                val dialog = ShadowAlertDialog.getLatestAlertDialog()
                assertEquals(3, dialog.listView.count)
                shadowOf(dialog).clickOnItem(selected)
                awaitSettingsWork { activity.page == "backup" }
                val expected = when (selected) {
                    1 -> listOf("v16")
                    2 -> listOf("v15")
                    else -> listOf("v15", "v16")
                }
                assertEquals(expected, activity.diagnosticsState.laneTransfer!!.events.map { it.trip.substringBefore('-') })
                activity.navigateBack()
                assertEquals(2, store.snapshot().size)
            }
        } finally {
            ShadowAlertDialog.getShownDialogs().forEach { it.dismiss() }
            LaneMaterials.stop()
            activity.stopBackupServer()
            store.clear(store.snapshot())
            controller.pause().stop().destroy()
            ShadowChoreographer.setPaused(paused)
        }
    }
}
