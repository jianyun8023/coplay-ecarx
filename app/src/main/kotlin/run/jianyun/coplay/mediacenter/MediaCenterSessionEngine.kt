package run.jianyun.coplay.mediacenter

import android.net.Uri
import run.jianyun.coplay.media.CarPlayNowPlaying
import run.jianyun.coplay.media.OwnershipView
import run.jianyun.coplay.media.PlaybackMetadataCore
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

internal class MediaCenterSessionEngine(
    private val worker: Executor,
    private val factory: (Any, () -> Boolean) -> MediaCenterTransport,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    data class Desired(val owner: Any, val now: CarPlayNowPlaying, val artwork: Uri?, val view: OwnershipView, val valid: () -> Boolean)
    data class Status(val phase: String, val detail: String, val registered: Boolean, val accepted: Boolean, val uncertain: Boolean, val claimed: Boolean = false, val artworkSupported: Boolean = false)
    private val desiredLock = Any()
    private val operationLock = Any()
    @Volatile private var operationOwner: Any? = null
    @Volatile private var desired: Desired? = null
    @Volatile private var status = Status("IDLE", "NONE", false, false, false)
    @Volatile private var registeredOwner: Any? = null
    @Volatile private var operationAt = 0L
    @Volatile private var operation = "NONE"
    private val scheduled = AtomicBoolean(false)
    private val dirty = AtomicBoolean(false)
    @Volatile private var transport: MediaCenterTransport? = null
    private var currentOwner: Any? = null
    private var failedOwner: Any? = null
    @Volatile private var timedOutOwner: Any? = null
    private var uncertainOwner: Any? = null
    private var publication = PlaybackMetadataCore.publicationCreate()
    @Volatile private var selectionOwner: Any? = null

    fun update(value: Desired?) { synchronized(desiredLock) { desired = value }; queue() }
    fun stop(owner: Any) {
        val changed = synchronized(desiredLock) {
            if (desired?.owner === owner) { desired = null; true } else false
        }
        if (changed) queue()
    }
    fun snapshot(): Status = status
    fun cleanForOtherBackend(): Boolean = desired == null && !scheduled.get() && !dirty.get() &&
        transport == null && registeredOwner == null && operationAt == 0L && !status.uncertain
    fun canSelect(owner: Any): Boolean = ownsCallbacks(owner) && operation == "NONE"
    fun select(owner: Any) { if (canSelect(owner)) { selectionOwner = owner; queue() } }
    fun reclaim(owner: Any) { selectionOwner = owner; queue() }
    fun reselect(owner: Any, ready: () -> Boolean, complete: (Boolean?) -> Unit) {
        if (!canSelect(owner)) return complete(null)
        worker.execute {
            var accepted: Boolean? = null
            if (canSelect(owner) && ready()) {
                reconcile(owner) { accepted = it }
            }
            complete(accepted)
        }
    }
    fun ownsCallbacks(owner: Any): Boolean = registeredOwner === owner && currentFrame(owner) != null &&
        transport?.connected == true

    fun tick() {
        synchronized(operationLock) {
            val at = operationAt
            if (at != 0L && clock() - at >= TIMEOUT_MILLIS) {
                timedOutOwner = operationOwner
                status = status.copy(phase = "TIMEOUT_UNCERTAIN", detail = operation, uncertain = true)
            }
        }
        queue()
    }

    private fun queue() {
        dirty.set(true)
        if (!scheduled.compareAndSet(false, true)) return
        worker.execute {
            try {
                while (dirty.getAndSet(false)) reconcile()
            } finally {
                scheduled.set(false)
                if (dirty.get()) queue()
            }
        }
    }

    private fun currentFrame(owner: Any): Desired? = desired?.takeIf {
        it.owner === owner && runCatching(it.valid).getOrDefault(false) && !status.uncertain
    }

    private fun reconcile(manualOwner: Any? = null, onClaim: (Boolean) -> Unit = {}) {
        if (transport?.connected == false) {
            failedOwner = currentOwner
            status = status.copy(phase = "UNAVAILABLE", detail = "SERVICE_DISCONNECTED", accepted = false, claimed = false)
            cleanup()
        }
        val previous = currentOwner
        if (previous != null && currentFrame(previous) == null) cleanup()
        val owner = desired?.owner ?: return
        if (manualOwner != null && manualOwner !== owner) return
        if (status.uncertain || failedOwner === owner || uncertainOwner === owner || timedOutOwner === owner) return
        if (transport == null) {
            if (currentFrame(owner) == null) return
            currentOwner = owner
            publication = PlaybackMetadataCore.publicationCreate()
            try {
                phase("CONNECTING")
                val connection = factory(owner) { currentFrame(owner) != null }
                transport = connection
                connection.connect()
                finishOperation()
                val frame = currentFrame(owner) ?: return cleanup()
                phase("REGISTERING")
                connection.register(frame.now, frame.artwork)
                finishOperation()
                if (!connection.registered) {
                    uncertainOwner = owner
                    status = Status("REGISTRATION_UNCERTAIN", "NO_TOKEN", false, false, true)
                    cleanup(); return
                }
                registeredOwner = owner
                if (currentFrame(owner) == null) return cleanup()
                status = Status("REGISTERED", "NONE", true, false, false, artworkSupported = connection.artworkSupported)
            } catch (error: Exception) {
                val attempted = operation == "REGISTERING"
                finishOperation()
                failedOwner = owner
                status = Status(if (attempted) "REGISTRATION_UNCERTAIN" else "UNAVAILABLE",
                    error.javaClass.simpleName, transport?.registered == true, false, attempted)
                if (attempted && transport?.registered != true) uncertainOwner = owner
                cleanup(); return
            } catch (_: LinkageError) {
                val attempted = operation == "REGISTERING"
                finishOperation(); failedOwner = owner
                status = Status(if (attempted) "REGISTRATION_UNCERTAIN" else "UNAVAILABLE", "LINKAGE", transport?.registered == true, false, attempted)
                cleanup(); return
            }
        }
        val connection = transport ?: return
        if (currentOwner !== owner) return cleanup()
        val frame = currentFrame(owner) ?: return cleanup()
        try {
            if (manualOwner != null && (frame.view.held || !frame.now.playing)) return
            val selected = manualOwner != null || selectionOwner === frame.owner
            selectionOwner = null
            val plan = PlaybackMetadataCore.publicationPlan(publication, frame.now, frame.artwork?.toString(), selected, frame.view)
            val published = frame.now.copy(playing = plan.publishPlaying)
            val claimed = if (plan.requestPlay) {
                phase("REQUEST_PLAY")
                val granted = connection.requestPlay()
                finishOperation()
                granted
            } else null
            if (currentFrame(owner) == null) return cleanup()
            if (claimed != null) {
                status = status.copy(phase = "REGISTERED", claimed = claimed,
                    detail = if (claimed) "PLAY_GRANTED" else "PLAY_NOT_GRANTED")
                onClaim(claimed)
            }
            if (plan.publishMetadata) {
                phase("PUBLISHING")
                val accepted = connection.publish(published, frame.artwork)
                finishOperation()
                if (currentFrame(owner) == null) return cleanup()
                status = Status("REGISTERED", if (accepted) "PLAYBACK_ACCEPTED" else "PLAYBACK_REJECTED", true, accepted, false, status.claimed, connection.artworkSupported)
                PlaybackMetadataCore.publicationCommit(publication, published, frame.artwork?.toString())
            }
        } catch (error: Exception) {
            finishOperation(); failedOwner = currentOwner
            status = status.copy(phase = "PUBLISH_FAILED", detail = error.javaClass.simpleName, accepted = false)
            cleanup()
        } catch (_: LinkageError) {
            finishOperation(); failedOwner = currentOwner
            status = status.copy(phase = "PUBLISH_FAILED", detail = "LINKAGE", accepted = false)
            cleanup()
        }
    }

    private fun cleanup() {
        val original = transport ?: return
        registeredOwner = null
        val before = status
        val hadToken = original.registered
        var cleaned = !hadToken && !status.uncertain
        try {
            if (hadToken) {
                phase("CLEARING")
                try { original.clear() } catch (_: Exception) {  } catch (_: LinkageError) { }
                phase("UNREGISTERING")
                cleaned = original.unregister()
            }
        } catch (_: Exception) { cleaned = false } catch (_: LinkageError) { cleaned = false }
        finally {
            try { original.close() } catch (_: Exception) { cleaned = false } catch (_: LinkageError) { cleaned = false }
            finishOperation()
            transport = null; currentOwner = null
            publication = PlaybackMetadataCore.publicationCreate()
            status = if (cleaned) {
                if (before.phase == "UNAVAILABLE" || before.phase == "PUBLISH_FAILED")
                    before.copy(registered = false, accepted = false, uncertain = false, claimed = false)
                else Status("IDLE", "CLEANED", false, false, false)
            }
                else Status("CLEANUP_UNCERTAIN", "RESTART_REQUIRED", false, false, true)
        }
    }

    private fun phase(value: String) = synchronized(operationLock) {
        operationOwner = currentOwner
        operation = value; operationAt = clock().coerceAtLeast(1L)
        status = status.copy(phase = value)
    }
    private fun finishOperation() = synchronized(operationLock) { operationAt = 0L; operation = "NONE"; operationOwner = null }

    companion object { private const val TIMEOUT_MILLIS = 8_000L }
}
