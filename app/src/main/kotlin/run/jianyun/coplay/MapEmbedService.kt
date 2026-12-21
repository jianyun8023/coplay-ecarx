package run.jianyun.coplay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Parcelable
import android.os.RemoteException
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceControlViewHost
import android.view.TextureView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.RequiresApi

class MapEmbedService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { handle(it); true })
    private val embeds = HashMap<IBinder, Attachment>()
    private var nextId = 0
    private var destroyed = false
    private var stopObservingSharing: (() -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        stopObservingSharing = AirPlayPersistence.observeLauncherMapSharing(this) { enabled ->
            if (!enabled) {
                if (Looper.myLooper() == main.looper) revokeSharing()
                else main.post { revokeSharing() }
            }
        }
    }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    override fun onDestroy() {
        destroyed = true
        stopObservingSharing?.invoke()
        stopObservingSharing = null
        embeds.values.toList().forEach { it.release() }
        embeds.clear()
        super.onDestroy()
    }

    private fun revokeSharing() {
        if (destroyed) return
        val attached = embeds.toMap()
        embeds.clear()
        attached.forEach { (binder, embed) ->
            embed.release()
            send(Messenger(binder), MSG_ERROR, Bundle().apply { putString(KEY_ERROR, ERROR_DISABLED) })
        }
    }

    private fun handle(message: Message) {
        if (destroyed) return
        val client = message.replyTo ?: return
        val caller = packageManager.getNameForUid(message.sendingUid) ?: "uid ${message.sendingUid}"
        when (message.what) {
            MSG_ATTACH -> attach(client, caller, message.sendingUid, message.data)
            MSG_RESIZE -> embeds[client.binder]?.resize?.invoke(message.data.getInt(KEY_WIDTH), message.data.getInt(KEY_HEIGHT))
            MSG_DETACH -> embeds.remove(client.binder)?.release()
        }
    }

    private fun attach(client: Messenger, caller: String, uid: Int, data: Bundle) {
        if (!AirPlayPersistence.loadLauncherMapSharing(this)) return refuse(client, caller, ERROR_DISABLED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) attachHost(client, caller, uid, data)
        else attachSurface(client, caller, uid, data)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun attachHost(client: Messenger, caller: String, uid: Int, data: Bundle) {
        val hostToken = data.getBinder(KEY_HOST_TOKEN) ?: return refuse(client, caller, ERROR_BAD_REQUEST)
        if (!makeRoom(client.binder, uid)) return refuse(client, caller, ERROR_TOO_MANY)
        val key = "launcher:${nextId++}"
        val response = streamState(MapMirrors.streamActive)
        val display = getSystemService(DisplayManager::class.java)?.getDisplay(data.getInt(KEY_DISPLAY_ID))
            ?: return refuse(client, caller, ERROR_BAD_REQUEST)
        val embed = Embed(createDisplayContext(display), client, key, hostToken, display,
            data.getInt(KEY_WIDTH), data.getInt(KEY_HEIGHT))
        response.putParcelable(KEY_SURFACE_PACKAGE, embed.surfacePackage)
        register(client, caller, data, response, Attachment(client.binder, uid, embed::resize, embed::release))
    }

    private fun attachSurface(client: Messenger, caller: String, uid: Int, data: Bundle) {
        @Suppress("DEPRECATION")
        val surface = data.getParcelable<Parcelable>(KEY_SURFACE) as? Surface
            ?: return refuse(client, caller, ERROR_UNSUPPORTED)
        if (!surface.isValid) {
            surface.release()
            return refuse(client, caller, ERROR_BAD_REQUEST)
        }
        if (!makeRoom(client.binder, uid)) {
            surface.release()
            return refuse(client, caller, ERROR_TOO_MANY)
        }
        val key = "launcher:${nextId++}"
        val response = streamState(MapMirrors.streamActive)
        val streamListener: (Boolean) -> Unit = { active -> sendStreamState(client, active) }
        val aspectListener: () -> Unit = { sendStreamState(client, MapMirrors.streamActive) }
        MapMirrors.addStreamListener(streamListener)
        MapMirrors.addAspectListener(aspectListener)
        MapMirrors.set(key, surface)
        register(client, caller, data, response, Attachment(client.binder, uid) {
            MapMirrors.removeStreamListener(streamListener)
            MapMirrors.removeAspectListener(aspectListener)
            MapMirrors.set(key, null)
            surface.release()
        })
    }

    private fun makeRoom(binder: IBinder, uid: Int): Boolean {
        embeds.remove(binder)?.release()
        return embeds.size < MAX_EMBEDS && embeds.values.count { it.uid == uid } < MAX_EMBEDS_PER_UID
    }

    private fun register(client: Messenger, caller: String, data: Bundle, response: Bundle, attachment: Attachment) {
        val binder = client.binder
        try {
            binder.linkToDeath(attachment, 0)
        } catch (_: RemoteException) {
            attachment.dispose()
            return
        }
        embeds[binder] = attachment
        Log.i(TAG, "$caller shows the map ${data.getInt(KEY_WIDTH)}x${data.getInt(KEY_HEIGHT)}")
        send(client, MSG_ATTACHED, response)
    }

    private fun refuse(client: Messenger, caller: String, error: String) {
        Log.w(TAG, "$caller asked for the map: $error")
        send(client, MSG_ERROR, Bundle().apply { putString(KEY_ERROR, error) })
    }

    private fun sendStreamState(client: Messenger, active: Boolean) {
        send(client, MSG_STREAM_STATE, streamState(active))
    }

    private fun streamState(active: Boolean) = Bundle().apply {
        putBoolean(KEY_STREAM_ACTIVE, active)
        putFloat(KEY_STREAM_ASPECT, MapMirrors.streamAspect.toFloat())
    }

    private fun send(client: Messenger, what: Int, data: Bundle) {
        try {
            client.send(Message.obtain(null, what).apply { this.data = data })
        } catch (_: RemoteException) {
            embeds.remove(client.binder)?.release()
        }
    }

    private inner class Attachment(
        private val binder: IBinder,
        val uid: Int,
        val resize: ((Int, Int) -> Unit)? = null,
        val dispose: () -> Unit,
    ) : IBinder.DeathRecipient {
        override fun binderDied() {
            main.post { if (embeds.remove(binder, this)) dispose() }
        }

        fun release() {
            binder.unlinkToDeath(this, 0)
            dispose()
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private inner class Embed(
        context: Context,
        private val client: Messenger,
        private val key: String,
        hostToken: IBinder,
        display: android.view.Display,
        width: Int,
        height: Int,
    ) {
        private val host = SurfaceControlViewHost(context, display, hostToken)
        private var released = false
        private var surface: Surface? = null
        private val waiting = TextView(context).apply {
            text = context.getString(R.string.cluster_waiting_for_map)
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
        }
        private val video = TextureView(context).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, w: Int, h: Int) {
                    if (released) return
                    cropToFill(this@apply, w, h)
                    surface = Surface(texture).also { MapMirrors.set(key, it) }
                }

                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, w: Int, h: Int) = cropToFill(this@apply, w, h)
                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                    MapMirrors.set(key, null)
                    val old = surface
                    surface = null
                    main.postDelayed({ old?.release(); texture.release() }, RELEASE_DELAY_MILLIS)
                    return false
                }
            }
        }
        private val aspectListener: () -> Unit = {
            if (!released) cropToFill(video, video.width, video.height)
        }
        private val streamListener: (Boolean) -> Unit = { active ->
            waiting.visibility = if (active) TextView.GONE else TextView.VISIBLE
            sendStreamState(client, active)
        }
        private val root = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            addView(video, FrameLayout.LayoutParams(-1, -1))
            addView(waiting, FrameLayout.LayoutParams(-1, -1))
            setOnClickListener {
                context.startActivity(CarPlayScreen.intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }

        val surfacePackage: SurfaceControlViewHost.SurfacePackage? get() = host.surfacePackage

        init {
            waiting.visibility = if (MapMirrors.streamActive) TextView.GONE else TextView.VISIBLE
            MapMirrors.addStreamListener(streamListener)
            MapMirrors.addAspectListener(aspectListener)
            host.setView(root, width.coerceAtLeast(1), height.coerceAtLeast(1))
        }

        fun resize(width: Int, height: Int) {
            if (!released && width > 0 && height > 0) host.relayout(width, height)
        }

        fun release() {
            if (released) return
            released = true
            MapMirrors.removeStreamListener(streamListener)
            MapMirrors.removeAspectListener(aspectListener)
            MapMirrors.set(key, null)
            host.release()
        }

    }

    companion object {
        private const val TAG = "CoPlay-MapEmbed"
        private const val RELEASE_DELAY_MILLIS = 1_000L

        private const val MAX_EMBEDS_PER_UID = 4
        private const val MAX_EMBEDS = 8

        const val ACTION = "run.jianyun.coplay.action.EMBED_MAP"

        const val MSG_ATTACH = 1
        const val MSG_RESIZE = 2
        const val MSG_DETACH = 3

        const val MSG_ATTACHED = 101
        const val MSG_STREAM_STATE = 102
        const val MSG_ERROR = 199

        const val KEY_HOST_TOKEN = "hostToken"
        const val KEY_SURFACE = "surface"
        const val KEY_DISPLAY_ID = "displayId"
        const val KEY_WIDTH = "width"
        const val KEY_HEIGHT = "height"
        const val KEY_SURFACE_PACKAGE = "surfacePackage"
        const val KEY_STREAM_ACTIVE = "streamActive"
        const val KEY_STREAM_ASPECT = "streamAspect"
        const val KEY_ERROR = "error"

        const val ERROR_DISABLED = "disabled"
        const val ERROR_UNSUPPORTED = "unsupported"
        const val ERROR_BAD_REQUEST = "bad_request"
        const val ERROR_TOO_MANY = "too_many"

        internal fun cropToFill(view: TextureView, width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            val viewAspect = width.toFloat() / height
            val stream = MapMirrors.streamAspect.toFloat()
            val scaleX = if (viewAspect < stream) stream / viewAspect else 1f
            val scaleY = if (viewAspect > stream) viewAspect / stream else 1f
            view.setTransform(Matrix().apply { setScale(scaleX, scaleY, width / 2f, height / 2f) })
        }
    }
}
