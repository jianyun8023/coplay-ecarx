// SPDX-License-Identifier: GPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import run.jianyun.coplay.airplay.*
import run.jianyun.coplay.hud.*
import run.jianyun.coplay.location.AndroidCarPlayLocationProvider
import run.jianyun.coplay.media.*
import run.jianyun.coplay.orchestration.*
import run.jianyun.coplay.transport.*
import java.io.File
import java.util.Locale

/** Window/permission facts and the Host's current settings, frozen on the UI thread. */
internal data class HostStartupRequest(
    val width: Int, val height: Int, val rotation: Int,
    val hideTopBar: Boolean, val hideBottomBar: Boolean, val statusBarShown: Boolean?,
    val useWirelessTransport: Boolean, val wirelessHotspotMode: WirelessHotspotMode,
    val locationReportingEnabled: Boolean, val vehicleSpeedSupported: Boolean,
    val existingWifiSsid: String, val existingWifiPassphrase: String, val existingWifiInterface: String,
    val displayScalePercent: Int, val fps: Int, val hevcEnabled: Boolean,
    val blackCornerRadiusDp: Int, val disableSafeArea: Boolean, val drawOutside: Boolean,
    val advancedMapping: Boolean, val microphone: Boolean, val bluetoothAddress: String?,
    val knobInput: Boolean, val appName: String,
)

internal data class PreparedHostDisplay(
    val air: AirPlayConfig,
    val display: CarPlaySessionDisplay,
    val scalePercent: Int,
    val scaleRejected: Boolean,
    val streamAspect: Double?,
    val invalidCustomIcon: Boolean,
    val requestDiagnostic: String,
    val decoderDiagnostic: String,
    val effectiveDiagnostic: String,
)

/** No transport, Surface, observers or live streams are started during preparation. */
internal class PreparedHostSession(
    val runtime: CarPlayRuntimeConfig,
    val identity: AirPlayIdentity,
    val pairings: PairingStore,
    val video: PreparedHostDisplay,
    val sink: AndroidMediaSink,
    val engine: CarPlayMediaEngine,
) {
    // The engine has no close API or live streams before controller.start(). Its state is GC-owned.
    fun close() = sink.close()
}

/** The only successful assembly value; no nullable runtime members can escape. */
internal data class AssembledHostSession(
    val controller: CarPlayController,
    val sink: AndroidMediaSink,
    val engine: CarPlayMediaEngine,
    val display: CarPlaySessionDisplay,
)

/** Keep the existing missing/unusable accessory identity route back to Home. */
internal class HostBootstrapFailure(cause: Throwable) : IllegalStateException("Accessory bootstrap unavailable", cause)

/** Concrete startup boundary, with checkpoints for failure and blocking tests. No Host state lives here. */
internal class CarPlayHostSessionFactory(
    private val checkpoint: (Stage, AndroidMediaSink?) -> Unit = { _, _ -> },
) {
    enum class Stage { PREPARING, SINK_CREATED, ENGINE_CREATED, PREPARED, CONTROLLER_CREATED }

    fun prepare(context: Context, request: HostStartupRequest,
        onScreenStreamChanged: (Int, Boolean) -> Unit, onAudioDiagnostic: (String) -> Unit): Result<PreparedHostSession> {
        var sink: AndroidMediaSink? = null
        return runCatching {
            checkpoint(Stage.PREPARING, null)
            val identity = AirPlayPersistence.loadIdentity(context)
            val runtime = createRuntimeConfig(context, request, identity)
            runCatching { CoPlayBootstrap.ensure(context, runtime.mfiTarget) }
                .getOrElse { throw HostBootstrapFailure(it) }
            val video = prepareDisplay(context, request, identity)
            val pairs = AirPlayPersistence.loadPairings(context) { id, key -> AirPlayPersistence.savePairing(context, id, key) }
            val mediaSink = createMediaSink(context, request, video.air, onScreenStreamChanged, onAudioDiagnostic)
            sink = mediaSink
            checkpoint(Stage.SINK_CREATED, mediaSink)
            val captureDir = File(context.filesDir, "audio-captures").takeIf { File(context.filesDir, "audio-capture.enabled").exists() }
            val engine = CarPlayMediaEngine(mediaSink, request.microphone, captureDir)
            checkpoint(Stage.ENGINE_CREATED, mediaSink)
            PreparedHostSession(runtime, identity, pairs, video, mediaSink, engine).also { checkpoint(Stage.PREPARED, mediaSink) }
        }.onFailure { failure ->
            runCatching { sink?.close() }.exceptionOrNull()?.let(failure::addSuppressed)
        }
    }

    /** Register platform adapters only on the main thread, after the Host accepts the preparation. */
    fun assemble(context: Context, prepared: PreparedHostSession,
        listener: (() -> CarPlayController?) -> AirPlaySessionListener,
        statusReporter: (CarPlayStatus) -> Unit, log: (String) -> Unit): Result<AssembledHostSession> {
        var controller: CarPlayController? = null
        var location: Iap2LocationProvider? = null
        return runCatching {
            val cfg = prepared.runtime
            val gps = if (cfg.locationReportingEnabled) AndroidCarPlayLocationProvider(context) else null
            location = gps
            if (gps != null && cfg.identification.vehicleSpeedEnabled)
                location = VehicleSpeedLocationProvider(gps, EcarxVehicleSpeedSource(context, log), log)
            // The listener retains this exact controller even when the Host replaces its field (F12).
            lateinit var next: CarPlayController
            next = CarPlayController(context, cfg, prepared.video.air, prepared.identity, prepared.pairings,
                listener { next }, prepared.engine, statusReporter,
                { AirPlayPersistence.loadLockdownRecord(context) }, { AirPlayPersistence.saveLockdownRecord(context, it) },
                { AirPlayPersistence.clearLockdownRecord(context) }, location)
            controller = next
            checkpoint(Stage.CONTROLLER_CREATED, prepared.sink)
            AssembledHostSession(next, prepared.sink, prepared.engine, prepared.video.display)
        }.onFailure { failure ->
            // Once constructed, the controller owns location cleanup; before that, assembly owns it.
            runCatching { if (controller != null) controller.close() else location?.close() }
                .exceptionOrNull()?.let(failure::addSuppressed)
            runCatching { prepared.close() }.exceptionOrNull()?.let(failure::addSuppressed)
        }
    }

    internal fun createRuntimeConfig(context: Context, request: HostStartupRequest, airPlayIdentity: AirPlayIdentity): CarPlayRuntimeConfig = with(request) {
        val mfiTarget = AirPlayPersistence.loadMfiTarget(context)
        val p = AirPlayPersistence
        val deviceId = CoPlayBootstrap.deviceId(airPlayIdentity)
        val id = deviceId.replace(":", "")
        CarPlayRuntimeConfig(
            mfiTarget = mfiTarget,
            ch341Devices = if (mfiTarget == MfiTarget.USB_CH341) listOf(UsbDeviceId(0x1a86, 0x5512)) else emptyList(),
            linuxI2cPath = p.loadMfiI2cPath(context).trim().takeIf { mfiTarget == MfiTarget.I2C },
            remoteMfiServer = p.loadRemoteMfiServer(context).trim().ifEmpty { null },
            remoteMfiToken = p.loadRemoteMfiToken(context).ifEmpty { null },
            hostMac = deviceId.split(':').map { it.toInt(16).toByte() }.toByteArray(),
            identification = Iap2IdentificationConfig("Lynk&Co", p.loadModel(context).trim(), p.loadManufacturer(context).trim(), "COPLAY-" + id,
                "0.1.0", "1.0", 3, locationInformationEnabled = locationReportingEnabled,
                chargingConnectors = EvChargingConnectors.GB_T,
                vehicleSpeedEnabled = locationReportingEnabled && vehicleSpeedSupported),
            label = "Lynk&Co", hostName = "lynkco-" + id.lowercase(Locale.ROOT),
            transport = if (useWirelessTransport) CarPlayTransport.WIRELESS else CarPlayTransport.WIRED,
            wirelessHotspotMode = wirelessHotspotMode,
            manualHotspotSsid = p.loadManualHotspotSsid(context), manualHotspotPassphrase = p.loadManualHotspotPassphrase(context),
            manualHotspotBand = p.loadManualHotspotBand(context), manualHotspotChannel = p.loadManualHotspotChannel(context),
            manualHotspotSecurity = p.loadManualHotspotSecurity(context), manualHotspotInterface = p.loadManualHotspotInterface(context).trim().ifEmpty { null },
            wirelessBluetoothDeviceAddress = CoPlayPreferences.phoneAddress(context), locationReportingEnabled = locationReportingEnabled,
            wifiP2pPreferredChannel = p.loadWifiP2pPreferredChannel(context), existingWifiSsid = existingWifiSsid,
            existingWifiPassphrase = existingWifiPassphrase, existingWifiInterface = existingWifiInterface.trim().ifEmpty { null },
        )
    }

    fun prepareDisplay(context: Context, request: HostStartupRequest, airPlayIdentity: AirPlayIdentity): PreparedHostDisplay = with(request) {
        val p = AirPlayPersistence
        val w = (width and -2).coerceAtLeast(2)
        val h = (height and -2).coerceAtLeast(2)
        val mm = AirPlayDisplaySettings.resolvePhysicalSizeMm(w, h, p.loadWidthPhysicalMm(context))
        val base = AirPlayDisplayConfig(w, h, mm.widthMm, mm.heightMm, fps,
            if (knobInput) 3 else 1)
        val hevc = HevcSupport.usable(hevcEnabled, HevcSupport.decoders())
        val requested = displayScalePercent
        val candidate = CarPlayDisplayScale.applyPercent(base, requested)
        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        var decoderDetails = "not queried"
        val reason = when {
            candidate.widthPixels <= w && candidate.heightPixels <= h -> null
            maxOf(candidate.widthPixels, candidate.heightPixels) > 3840 || minOf(candidate.widthPixels, candidate.heightPixels) > 2160 -> "4k_limit"
            else -> runCatching {
                val codec = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                    !it.isEncoder && it.supportedTypes.any { type -> type.equals(mime, true) }
                } ?: return@runCatching "decoder_unavailable"
                val hardware = if (Build.VERSION.SDK_INT >= 29) codec.isHardwareAccelerated
                    else !codec.name.startsWith("OMX.google.") && !codec.name.startsWith("c2.android.")
                val video = codec.getCapabilitiesForType(mime).videoCapabilities
                decoderDetails = "codec=" + codec.name + " hardware=" + hardware + " alignment=" +
                    video?.widthAlignment + "x" + video?.heightAlignment
                when {
                    !hardware -> "software_decoder"
                    video?.areSizeAndRateSupported(candidate.widthPixels,
                        candidate.heightPixels, candidate.fps.toDouble()) != true -> "size_rate_unsupported"
                    else -> null
                }
            }.getOrElse { "decoder_query_failed" }
        }
        val effectiveScale = if (reason == null) displayScalePercent else 100
        val canvas = if (reason == null) candidate else base
        val requestDiagnostic = "Display request resolution=" + requested + "% window=" +
            width + "x" + height + " candidate=" + candidate.widthPixels + "x" + candidate.heightPixels + " fps=" + candidate.fps
        val decoderDiagnostic = "Decoder " + mime + " " + decoderDetails + " capability=" + (reason ?: "supported")
        val effectiveDiagnostic = "Display effective resolution=" + effectiveScale + "% canvas=" + canvas.widthPixels + "x" + canvas.heightPixels +
                " physicalMm=" + canvas.widthPhysicalMm + "x" + canvas.heightPhysicalMm + " fps=" + canvas.fps
        val masks = blackCornerRadiusDp == CarPlayBlackCornerOverlay.IPHONE_MASK
        val skipSafe = masks || disableSafeArea
        val negotiatedAreas = CarPlayViewAreas.build(canvas.widthPixels, canvas.heightPixels, CarPlayDock.load(context))
        val main = canvas.copy(
            safeArea = if (skipSafe) null else AirPlaySafeArea.toInsets(p.loadSafeAreaRect(context, width, height),
                width, height, canvas.widthPixels, canvas.heightPixels),
            safeAreaDrawOutside = !masks && drawOutside, mainDisplayCornerMasks = true.takeIf { skipSafe },
            useIphoneCornerMask = masks, mainDisplayDisableSafeArea = skipSafe,
            viewAreas = negotiatedAreas?.areas, initialViewArea = negotiatedAreas?.current ?: 0,
        )
        val content = p.loadClusterContent(context)
        var streamAspect: Double? = null
        val cluster = when {
            EcarxCapabilities.detect(context).identified -> {
                streamAspect = MapMirrors.PHYSICAL_STREAM_ASPECT
                val rect = p.loadClusterSafeAreaRect(context)
                CarPlayClusterDisplay.config(1920, 720, 100, content = content).copy(safeArea = rect?.let {
                    AirPlaySafeArea.toInsets(it, 1920, 720, 1920, 720)
                } ?: CarPlayClusterDisplay.ECARX_SAFE_AREA)
            }
            p.loadLauncherMapSharing(context) -> {
                streamAspect = MapMirrors.VIRTUAL_STREAM_ASPECT
                CarPlayClusterDisplay.config(1280, 720, 100, content = content, baseSafeArea = CarPlayClusterDisplay.VIRTUAL_SAFE_AREA_PERCENT)
            }
            else -> null
        }
        val custom = p.loadCustomAirPlayIconFile(context)?.takeIf { it.canRead() }?.let { runCatching { it.readBytes() }.getOrNull() }
        val fitted = custom?.let(AirPlayIconSizing::fit)
        val icon = fitted ?: run {
            checkNotNull(context.resources.openRawResource(R.raw.ic_car_home).use { AirPlayIconSizing.fit(it.readBytes()) })
        }
        val device = CoPlayBootstrap.deviceId(airPlayIdentity)
        val air = AirPlayConfig(appName, device, bluetoothAddress ?: device,
            "950.7.1", main, cluster, rightHandDrive = p.loadRightHandDrive(context), hevc = hevc,
            disableAudioOutput = p.loadCarBluetoothAudio(context), microphone = microphone,
            microphoneOpus = OpusEncoderSupport.isAvailable(), manufacturer = p.loadManufacturer(context).trim(),
            model = p.loadModel(context).trim(), oemLabel = p.loadOemLabel(context), icons = listOf(AirPlayIcon(icon.first, icon.first, icon.second)),
            mainBufferedAudio = p.loadMainBufferedAudio(context), speechWithout8And16Khz = p.loadSpeechWithout8And16Khz(context),
            callAtCallRate = p.loadCallAtCallRate(context))
        PreparedHostDisplay(air, CarPlaySessionDisplay(main.widthPixels, main.heightPixels, rotation, hideTopBar, hideBottomBar,
            width, height, negotiatedAreas, statusBarShown), effectiveScale, reason != null, streamAspect,
            custom != null && fitted == null, requestDiagnostic, decoderDiagnostic, effectiveDiagnostic)
    }

    private fun createMediaSink(context: Context, request: HostStartupRequest, air: AirPlayConfig,
        onScreenStreamChanged: (Int, Boolean) -> Unit, onAudioDiagnostic: (String) -> Unit): AndroidMediaSink = with(request) {
        val cluster = air.cluster
        val p = AirPlayPersistence
        AndroidMediaSink(context = context, videoWidth = air.main.widthPixels, videoHeight = air.main.heightPixels,
            clusterVideoWidth = cluster?.widthPixels ?: 0, clusterVideoHeight = cluster?.heightPixels ?: 0,
            advancedAudioChannelMapping = advancedMapping, audioFocusEnabled = p.loadAudioFocusEnabled(context),
            audioFocusAutoYield = p.loadAudioFocusAutoYield(context), mediaChannel = p.loadMediaAudioChannel(context),
            navigationChannel = p.loadNavigationAudioChannel(context), navigationAttenuationDb = p.loadNavigationAudioAttenuationDb(context),
            navigationFollowsIphone = p.loadNavigationFollowsIphone(context),
            mediaBufferMillis = p.loadMediaBufferMillis(context, useWirelessTransport), callEchoCancellation = p.loadCallEchoCancellation(context),
            callVoiceFilter = p.loadCallVoiceFilter(context), callSpeakerphone = { p.loadCallSpeakerphone(context) },
            mainVideoFrameRate = fps, vendorLowLatencyDecoder = p.loadLowLatencyDecoder(context),
            navigationPromptAudioFocus = p.loadNavigationPromptAudioFocus(context), debugLogsEnabled = { p.loadDebugLogsEnabled(context) },
            onScreenStreamActiveChanged = onScreenStreamChanged,
            onMediaAudioChanged = CarPlayMediaSession::onMediaAudioChanged, onAudioDiagnostic = onAudioDiagnostic)
    }
}
