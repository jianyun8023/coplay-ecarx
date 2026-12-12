// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import run.jianyun.coplay.hud.NavigationOutputs
import java.io.File
import java.util.concurrent.Executors

internal object LaneMaterials {
    private val writer = Executors.newSingleThreadExecutor { task -> Thread(task, "coplay-lane-storage") }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var storage: LaneMaterialStore? = null

    @Volatile var active: LaneMaterialRecorder? = null
        private set
    var error: Int? = null
        private set

    fun store(context: Context): LaneMaterialStore =
        storage ?: LaneMaterialStore(File(context.noBackupFilesDir, "lane-samples")).also { storage = it }

    fun start(context: Context) {
        if (active != null) return
        val app = context.applicationContext
        error = null
        lateinit var recorder: LaneMaterialRecorder
        recorder = LaneMaterialRecorder(store(app), writer, { failure ->
            main.post {
                if (active === recorder) stop()
                val message = if (failure is LaneMaterialStore.LowSpace) R.string.lane_samples_space else R.string.lane_samples_error
                error = message
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
                NavigationOutputs.diagnostic("lane samples paused error=${failure.javaClass.simpleName}")
            }
        })
        active = recorder
        CarPlayBackgroundSession.updateLaneSampling()
        NavigationOutputs.diagnostic("lane samples enabled ${DiagnosticBuild.description}")
    }

    fun stop() {
        val recorder = active ?: return
        active = null
        recorder.close()
        CarPlayBackgroundSession.updateLaneSampling()
        NavigationOutputs.diagnostic("lane samples stopped dropped=${recorder.dropped} evicted=${recorder.evicted}")
    }

    fun read(context: Context, done: (List<LaneMaterialStore.Event>?) -> Unit) {
        val store = store(context)
        writer.execute {
            val result = runCatching { store.snapshot() }.getOrNull()
            main.post { done(result) }
        }
    }

    fun mark(context: Context) {
        val marked = active?.mark() == true
        Toast.makeText(context, if (marked) R.string.lane_samples_marked else R.string.lane_samples_waiting,
            Toast.LENGTH_SHORT).show()
    }
}
