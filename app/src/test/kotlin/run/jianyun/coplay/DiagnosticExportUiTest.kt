package run.jianyun.coplay

import android.content.ActivityNotFoundException
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.core.app.ActivityOptionsCompat
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.robolectric.shadows.ShadowChoreographer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en-w1920dp-h1080dp-land-mdpi", shadows = [FileProviderPathTestShadow::class])
class DiagnosticExportUiTest {
    private var previousPaused = false

    @Before fun pauseFrames() {
        previousPaused = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(true)
    }

    @After fun restoreFrames() { ShadowChoreographer.setPaused(previousPaused) }

    @Test fun exportKeepsCurrentAndLegacyIdentitySeparateWithCaptureHealth() {
        val controller = Robolectric.buildActivity(CoPlayActivity::class.java).setup()
        val context = controller.get().applicationContext
        val folder = File(context.filesDir, "logs").apply { mkdirs() }
        val legacy = File(folder, "previous.log")
        legacy.writeText("CoPlay log started 2026-11-14 13:33:05.000 pid=21672\n13:33:10.000  old connection timeout\n")
        val current = File(folder, "coplay.log")
        current.writeText("CoPlay log started 2026-11-15T14:17:46.233Z pid=7042 ${DiagnosticBuild.description}\n" +
            "2026-11-15T14:20:00.000Z  current connected\n")
        val earlierBuild = File(folder, "previous-2.log")
        earlierBuild.writeText("CoPlay log started 2026-11-14T09:00:00.000Z pid=703 version=${BuildConfig.VERSION_NAME} " +
            "buildNumber=${BuildConfig.VERSION_CODE - 1} revision=b32044005af8\n" +
            "2026-11-14T09:05:00.000Z  earlier build connected\n")
        try {
            val task = FutureTask { diagnosticReportText(context, setupReady = false) }
            Thread(task).start()
            val report = task.get(5, TimeUnit.SECONDS)
            assertTrue(report.indexOf("--- coplay.log ---") < report.indexOf("--- previous.log ---"))
            val history = report.substringAfter("--- previous.log ---").substringBefore("--- previous-2.log ---")
            assertTrue(history.contains("scope=history buildMatch=unknown timestamps=legacy"))
            assertTrue(history.contains("version=unknown revision=unknown (legacy file; report version does not apply)"))
            assertTrue(history.contains("13:33:10.000  old connection timeout"))
            val latest = report.substringAfter("--- coplay.log ---").substringBefore("--- previous.log ---")
            val match = if (BuildConfig.SOURCE_REVISION == "unknown") "unknown" else "same"
            assertTrue(latest.contains("scope=latest buildMatch=$match timestamps=UTC"))
            assertTrue(latest.contains(DiagnosticBuild.description))
            assertTrue(latest.contains("2026-11-15T14:20:00.000Z  current connected"))
            val different = report.substringAfter("--- previous-2.log ---")
            assertTrue(different.contains("scope=history buildMatch=different timestamps=UTC"))
            assertTrue(different.contains("buildNumber=${BuildConfig.VERSION_CODE - 1} revision=b32044005af8"))
            assertTrue(report.contains("Log capture observedAt="))
            assertTrue(report.contains("Log export finishedAt="))
        } finally {
            current.delete()
            legacy.delete()
            earlierBuild.delete()
            controller.pause().stop().destroy()
        }
    }

    @Test fun commitDistinguishesLogsWithTheSameVersionAndBuildNumber() {
        val current = BuildConfig.SOURCE_REVISION
        val otherRevision = if (current == "b32044005af8") "a2aaf7b0b2a4" else "b32044005af8"
        val earlier = DiagnosticBuild.description.substringBefore(" revision=") + " revision=$otherRevision"
        assertEquals(if (current == "unknown") "unknown" else "different", DiagnosticBuild.relationToLog(" $earlier"))
    }

    @Test fun missingPickerSavesAReportAndProvidesSelectableTextInsideCoPlay() {
        val controller = Robolectric.buildActivity(CoPlayActivity::class.java).setup()
        val activity = controller.get()
        val context = activity.applicationContext
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = "ecarx.naviservice"
            applicationInfo = ApplicationInfo().apply { packageName = "ecarx.naviservice"; enabled = true }
        })
        val authority = "${context.packageName}.diagnostic-reports"
        val info = context.packageManager.resolveContentProvider(authority, PackageManager.GET_META_DATA)!!
        ShadowContentResolver.registerProviderInternal(authority, DiagnosticReportProvider().apply { attachInfo(context, info) })
        val missingPicker = object : ActivityResultLauncher<String>() {
            override fun launch(input: String, options: ActivityOptionsCompat?) {
                throw ActivityNotFoundException("No DocumentsUI")
            }
            override fun unregister() = Unit
            override fun getContract() = androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")
        }
        ReflectionHelpers.setField(activity, "export", missingPicker)
        SettingsActionDiagnostics.record(context, SettingsActionDiagnostics.Action.MANUAL_HOTSPOT,
            "phase=finished enabled=true result=TIMED_OUT after=OFF")
        try {
            activity.chooseReportDestination()
            val saved = awaitAlertDialog()
            val reports = File(context.getExternalFilesDir(null)!!, "diagnostic-reports")
            val file = reports.listFiles()!!.single()
            assertTrue(file.name.endsWith(".txt"))
            assertTrue(descendants(saved.window!!.decorView).filterIsInstance<TextView>()
                .any { it.text.contains(file.absolutePath) })
            assertTrue(file.readText().contains("Android 9 / API 28"))
            val report = file.readText()
            assertTrue(report.contains("Report createdAt="))
            assertTrue(report.contains("Media integration savedMode="))
            assertTrue(report.contains("Wheel Siri enabled="))
            assertTrue(report.contains("--- Home gear (CarPropertyManager, area 0) ---"))
            assertTrue(report.contains("Android media session:"))
            assertTrue(report.contains("CarPlay media dispatch since process start:"))
            assertTrue(report.contains("Cluster artwork:"))
            assertTrue(report.contains("Navigation MQTT status="))
            assertTrue(report.contains("ihu/info/phoneprojection count="))
            assertTrue(report.contains("ihu/heartbeat/navigation count="))
            assertTrue(report.contains("Factory HiCar:"))
            assertTrue(report.contains("Platform signature check="))
            assertTrue(report.contains("USB devices:"))
            assertTrue(report.contains("USB setup permissions:"))
            assertTrue(report.contains("Permission BLUETOOTH_PRIVILEGED="))
            assertTrue(report.contains("Bluetooth settings:"))
            assertTrue(report.contains("Manual hotspot: capability="))
            assertTrue(report.contains("Firmware: product="))
            assertTrue(report.contains("action=MANUAL_HOTSPOT phase=finished enabled=true result=TIMED_OUT after=OFF"))
            saved.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
            val viewer = awaitAlertDialog(exclude = saved)
            assertTrue(descendants(viewer.window!!.decorView).filterIsInstance<TextView>()
                .any { it.isTextSelectable && it.text.contains("Android 9 / API 28") })
            viewer.dismiss()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun awaitAlertDialog(
        exclude: android.app.AlertDialog? = null,
        timeoutMs: Long = 5_000,
    ): android.app.AlertDialog {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16))
            val candidate = ShadowAlertDialog.getLatestAlertDialog()
            if (candidate != null && candidate !== exclude) return candidate
            Thread.sleep(20)
        }
        fail("no alert dialog appeared within ${timeoutMs}ms")
        throw AssertionError("unreachable")
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
