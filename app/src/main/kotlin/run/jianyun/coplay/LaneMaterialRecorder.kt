// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

import android.graphics.Bitmap
import run.jianyun.coplay.diagnostics.diagnosticTimestamp
import run.jianyun.coplay.hud.LaneVisionObserver
import run.jianyun.coplay.hud.LaneVisionStatus
import run.jianyun.coplay.hud.LaneVisionStatus.JunctionCue
import run.jianyun.coplay.hud.LaneVisionStatus.State
import run.jianyun.coplay.iap2.message.LaneGuidanceLane
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.Executor

internal class LaneMaterialRecorder(
    private val store: LaneMaterialStore,
    private val writer: Executor,
    private val onFailure: (Throwable) -> Unit,
    private val now: () -> Long = System::nanoTime,
) : LaneVisionObserver {
    private val trip = "v${BuildConfig.VERSION_CODE}-${BuildConfig.SOURCE_REVISION}_" +
        diagnosticTimestamp().replace(":", "") + "_" + UUID.randomUUID().toString().take(8)

    private class Frame(val ticket: Long, val ns: Long, val width: Int, val height: Int, val pixels: ByteArray)
    private class Sample(
        val at: Long, val ns: Long?, val frame: Frame?, val status: LaneVisionStatus,
        val lanes: List<LaneGuidanceLane>, val gapMs: Long?,
    )

    private class Event(val mode: String, val ticket: Long, val startNs: Long, val wallMs: Long) {
        val samples = mutableListOf<Sample>()
        var after = false

        fun parts(trip: String): Sequence<Pair<String, ByteArray>> = sequence {
            val timeline = StringBuilder("${DiagnosticBuild.description} trip=$trip\n")
            timeline.append("at=${diagnosticTimestamp(wallMs)} trigger=$mode ticket=$ticket\n")
            val images = mutableListOf<Frame>()
            for (sample in samples) {
                val frame = sample.frame
                val index = if (frame != null) {
                    val duplicate = images.indexOfFirst { it.pixels.contentEquals(frame.pixels) }
                    if (duplicate >= 0) duplicate else images.size.also { images.add(frame) }
                } else null
                val status = sample.status
                val turn = status.maneuver
                timeline.append("${diagnosticTimestamp(sample.at)} sampleNs=${sample.ns} gapMs=${sample.gapMs} " +
                    "state=${status.state} reason=${status.reason} candidates=${status.candidateLanes} " +
                    "confirmed=${status.confirmedLanes} " +
                    "junction=${status.junctionCue} turn=${turn?.index} meters=${turn?.distanceMeters} " +
                    "lanes=${sample.lanes} image=${index?.let { "$it.png" } ?: "unavailable"}\n")
            }
            yield("event.txt" to timeline.toString().toByteArray())
            for ((index, frame) in images.withIndex()) {
                val argb = IntArray(frame.width * frame.height)
                ByteBuffer.wrap(frame.pixels).asIntBuffer().get(argb)
                for (pixel in argb.indices) argb[pixel] = argb[pixel].rotateRight(8)
                val bitmap = Bitmap.createBitmap(argb, frame.width, frame.height, Bitmap.Config.ARGB_8888)
                val bytes = ByteArrayOutputStream()
                try {
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes)) throw IOException("Lane PNG encoding failed")
                } finally {
                    bitmap.recycle()
                }
                yield("$index.png" to bytes.toByteArray())
            }
        }
    }

    private class JunctionCapture(val event: Event) {
        var hits = 1
        var misses = 0
        val stable get() = hits >= 3
    }

    private val buffers = mutableListOf<ByteArray>()
    private val pending = ArrayDeque<Frame>()
    private val writing = mutableListOf<Event>()
    private var ticket: Long? = null
    private var latest: Sample? = null
    private var event: Event? = null
    private var junction: JunctionCapture? = null
    private var savedTurn: LaneVisionStatus.Maneuver? = null
    private var lastTrigger: Long? = null
    private var normalAt: Long? = null
    private var normalLanes: List<LaneGuidanceLane>? = null
    private var closed = false
    val receiving: Boolean get() = synchronized(this) { latest != null }
    @Volatile var evicted = 0
        private set
    @Volatile var dropped = 0
        private set

    @Synchronized
    fun poll(currentTicket: Long?) {
        if (ticket != currentTicket) {
            finish()
            finishJunction()
            latest = null
            pending.clear()
            lastTrigger = null
            ticket = currentTicket
        } else if (event?.let { now() - it.startNs >= WINDOW_NS } == true) finish()
    }

    fun capture(ticket: Long, ns: Long, width: Int, height: Int, stride: Int, rgba: ByteBuffer) {
        val row = width * 4
        if (stride < row || rgba.remaining() < (height - 1) * stride + row) return
        val size = row * height
        val data = synchronized(this) {
            if (closed || this.ticket != ticket) return
            if (pending.size >= 2) pending.removeFirst()
            fun availableBuffer() = buffers.firstOrNull { bytes ->
                latest?.frame?.pixels !== bytes && pending.none { it.pixels === bytes } &&
                    event?.samples?.none { it.frame?.pixels === bytes } != false &&
                    junction?.event?.samples?.none { it.frame?.pixels === bytes } != false &&
                    writing.none { job -> job.samples.any { it.frame?.pixels === bytes } }
            }
            var free = availableBuffer()
            val batch = junction?.event
            if (free == null && buffers.size >= MAX_BUFFERS && batch != null && batch.samples.first().ns != batch.startNs) {
                batch.samples.removeAt(0)
                free = availableBuffer()
            }
            if (free?.size == size) free else {
                if (free != null) buffers.remove(free)
                if (buffers.size >= MAX_BUFFERS) {
                    dropped++
                    return
                }
                ByteArray(size).also(buffers::add)
            }
        }
        val input = rgba.slice()
        if (stride == row) input.get(data) else for (y in 0 until height) {
            input.position(y * stride)
            input.get(data, y * row, row)
        }
        synchronized(this) {
            if (!closed && this.ticket == ticket) pending.addLast(Frame(ticket, ns, width, height, data))
        }
    }

    @Synchronized
    override fun onResult(ticket: Long, sampleNs: Long?, status: LaneVisionStatus, lanes: List<LaneGuidanceLane>) {
        if (closed || this.ticket != ticket) return
        val time = now()
        val wall = System.currentTimeMillis()
        val frame = pending.firstOrNull { it.ticket == ticket && it.ns == sampleNs }
        if (sampleNs != null) pending.removeAll { it.ns <= sampleNs }
        val before = latest
        val sample = Sample(wall - (time - (sampleNs ?: time)) / 1_000_000, sampleNs, frame, status, lanes,
            before?.ns?.let { ((sampleNs ?: time) - it) / 1_000_000 })
        val confirmed = status.state == State.CONFIRMED
        when {
            status.state == State.STALLED -> {
                finishJunction()
                latest = null
            }
            frame != null -> {
                collectJunction(frame, before, sample)
                latest = sample
            }
        }
        if (event?.let { time - it.startNs >= WINDOW_NS } == true) finish()
        val active = event
        if (active != null) {
            if (frame == null) return
            if (active.mode == "manual") {
                if (frame.ns - (active.samples.last().ns ?: active.startNs) >= 500_000_000L) active.samples.add(sample)
            } else if (!active.after || confirmed) {
                active.samples.add(sample)
                active.after = true
            }
            if (active.samples.size >= 4 || (confirmed && active.mode != "manual")) finish()
        } else if (before?.status?.state == State.CONFIRMED &&
            (!confirmed || lanes != before.lanes) && lastTrigger?.let { time - it < 5_000_000_000L } != true) {
            lastTrigger = time
            event = Event(if (confirmed) "changed" else "loss", ticket, time, wall).apply {
                samples.add(before)
                samples.add(sample)
            }
        } else if (confirmed && frame != null && normalLanes != lanes &&
            normalAt?.let { time - it < 60_000_000_000L } != true) {
            normalLanes = lanes
            normalAt = time
            event = Event("reference", ticket, time, wall).apply { samples.add(sample) }
            finish()
        }
    }

    private fun collectJunction(frame: Frame, before: Sample?, sample: Sample) {
        val recent = before?.takeIf { sample.gapMs != null && sample.gapMs in 1L..999L }
        if (recent == null) finishJunction()
        val active = junction
        val turn = sample.status.maneuver
        val visible = when (sample.status.junctionCue) {
            JunctionCue.NONE, JunctionCue.COMPACT_CARD -> false
            JunctionCue.EXPANDED_CARD -> active != null ||
                (turn != null && turn.distanceMeters in 0..500 && recent?.status?.junctionCue == JunctionCue.COMPACT_CARD)
            else -> true
        }
        if (active == null) {
            if (!visible) return
            if (turn != null && turn.index >= 0 && savedTurn?.route == turn.route && savedTurn?.index == turn.index) return
            val batch = Event("junction", frame.ticket, frame.ns, sample.at)
            if (recent != null) batch.samples.add(recent)
            batch.samples.add(sample)
            junction = JunctionCapture(batch)
        } else if (visible) {
            active.misses = 0
            if (!active.stable) {
                active.hits++
                if (active.stable) active.event.samples.add(sample)
            }
        } else {
            active.misses++
            if (!active.stable || active.misses >= 2) finishJunction(sample)
        }
    }

    private fun finishJunction(after: Sample? = null) {
        val active = junction ?: return
        junction = null
        if (!active.stable) return
        val turn = active.event.samples.last().status.maneuver
        if (after != null) active.event.samples.add(after)
        if (enqueue(active.event)) savedTurn = turn
    }

    @Synchronized
    fun mark(): Boolean {
        val activeTicket = ticket ?: return false
        val sample = latest ?: return false
        if (closed) return false
        finish()
        event = Event("manual", activeTicket, now(), System.currentTimeMillis()).apply { samples.add(sample) }
        return true
    }

    @Synchronized
    fun close() {
        closed = true
        finish()
        finishJunction()
        pending.clear()
        latest = null
        buffers.clear()
    }

    private fun finish() {
        val job = event ?: return
        event = null
        enqueue(job)
    }

    private fun enqueue(job: Event): Boolean {
        if (writing.size >= 2) {
            dropped++
            return false
        }
        writing.add(job)
        writer.execute {
            val name = diagnosticTimestamp(job.wallMs).replace(":", "") + "_${job.startNs}-${job.mode}"
            val result = runCatching { store.save(trip, name, job.parts(trip)) }
            synchronized(this) { writing.remove(job) }
            result.onSuccess { evicted += it }.onFailure(onFailure)
        }
        return true
    }

    companion object {
        private const val MAX_BUFFERS = 6
        private const val WINDOW_NS = 3_000_000_000L
    }
}
