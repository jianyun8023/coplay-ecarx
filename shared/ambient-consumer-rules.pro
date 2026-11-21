# Entry point launched by app_process from the installed application classpath.
-keep class run.jianyun.coplay.mfi.LocalMfiProbe {
    public static void main(java.lang.String[]);
}

# linux_i2c_jni.c looks up this exception and constructor by name.
-keep class run.jianyun.coplay.transport.LinuxI2cNativeException {
    public <init>(int, java.lang.String);
}

# libcarplay_media calls these from its receiver threads by name (see NativeMedia).
-keepclassmembers class * extends run.jianyun.coplay.airplay.NativeStreamCallbacks {
    void onPacket(long, int, int, long, long);
    void onAudioStarted(int);
    void onAudioWire(byte[], byte[], long, int);
    void onAudioClock(int);
    void onAudioQueueEvent(int, long, long);
    void onConfig(byte[]);
    void onReceiving();
    void onLog(int, java.lang.String);
    void onReport(java.lang.String);
    void onEnded(java.lang.String);
}
-keepclassmembers class * extends run.jianyun.coplay.airplay.NativeVideoCallbacks {
    void onEvent(int, java.lang.String, long, long);
}

# The wired deadline passes opaque values through these JNI entry points.
-keep class run.jianyun.coplay.transport.NativeControlDeadline {
    native <methods>;
}

# Opaque recovery tokens use these primitive JNI entry points.
-keep class run.jianyun.coplay.orchestration.NativeWirelessRecovery {
    native <methods>;
}
-keep class run.jianyun.coplay.orchestration.NativeConnectionRecovery {
    native <methods>;
}
-keep class run.jianyun.coplay.vehicle.NativeWheelInput {
    native <methods>;
}

# The route JNI boundary owns a handle and constructs the existing maneuver DTO.
-keep class run.jianyun.coplay.hud.NativeHudPublication {
    native <methods>;
}
-keep class run.jianyun.coplay.hud.NativeEcarxMqtt {
    native <methods>;
}
-keep class run.jianyun.coplay.hud.NativeRouteGuidance {
    native <methods>;
}
-keep class run.jianyun.coplay.hud.AppleManeuver {
    public <init>(int, int, int, java.lang.String, java.lang.Long, java.lang.Long, java.lang.Long, java.lang.Long);
}

# Pair-verify calls the live platform store and returns its existing key DTO.
-keep class run.jianyun.coplay.airplay.NativePairVerify {
    native <methods>;
    public static byte[] lookup(run.jianyun.coplay.airplay.PairingStore, byte[]);
}
-keepnames class run.jianyun.coplay.airplay.PairingStore
-keep class run.jianyun.coplay.airplay.PairVerify$ControlKeys {
    public <init>(byte[], byte[]);
}

# The control cipher JNI returns the existing plaintext/rest DTO.
-keep class run.jianyun.coplay.airplay.ControlCipher$Decrypted {
    public <init>(byte[], byte[]);
}
# The RTSP JNI codec constructs the existing request/result DTOs directly.
-keep class run.jianyun.coplay.airplay.RtspMessage$Request {
    public <init>(java.lang.String, java.lang.String, java.lang.String, java.util.Map, byte[]);
}
-keep class run.jianyun.coplay.airplay.RtspMessage$Parsed {
    public <init>(java.util.List, byte[]);
}

# Input/vehicle conversion and platform-output accounting use primitive JNI entry points.
-keep class run.jianyun.coplay.airplay.NativeTouchSlots {
    native <methods>;
}
-keep class run.jianyun.coplay.transport.NativeVehicleSpeed {
    native <methods>;
}
-keep class run.jianyun.coplay.media.NativeAudioScheduler {
    native <methods>;
}

# HUD/cluster pure conversion tables (adapters stay Kotlin).
-keep class run.jianyun.coplay.hud.NativeClusterArrow {
    native <methods>;
}
-keep class run.jianyun.coplay.hud.NativeLaneIcon {
    native <methods>;
}
-keep class run.jianyun.coplay.hud.NativeDayNight {
    native <methods>;
}

# IdentificationInformation vehicle components pure TLV encoder.
-keep class run.jianyun.coplay.transport.NativeVehicleIdentification {
    native <methods>;
}

# iAP2 body parameter framing and the DTO its native parser constructs.
-keep class run.jianyun.coplay.iap2.wire.NativeIap2Csm {
    native <methods>;
}
-keep class run.jianyun.coplay.iap2.wire.Iap2Frame {
    public <init>(int, byte[]);
}
-keep class run.jianyun.coplay.iap2.wire.NativeIap2Body {
    native <methods>;
}
-keep class run.jianyun.coplay.iap2.wire.Iap2Parameter {
    public <init>(int, byte[]);
}
-keep class run.jianyun.coplay.iap2.wire.Iap2ProtocolException {
    public <init>(java.lang.String, java.lang.Throwable);
}

-keep class run.jianyun.coplay.transport.NativeIap2Link { native <methods>; }

-keep class run.jianyun.coplay.iap2.wire.NativeIap2Wire { native <methods>; }

# PairSetup keeps the live platform save callback and the store's binary class name.
-keep class run.jianyun.coplay.airplay.NativePairSetup {
    native <methods>;
    public static void save(run.jianyun.coplay.airplay.PairingStore, byte[], byte[]);
}

# Native stateless crypto/DER bridge. Byte-array results need no obfuscated DTO constructors.
-keep class run.jianyun.coplay.airplay.NativeCrypto { native <methods>; }

-keep class run.jianyun.coplay.airplay.NativeNtpTiming { native <methods>; }
-keep class run.jianyun.coplay.airplay.NativeAirPlayNegotiation { native <methods>; }

-keep class run.jianyun.coplay.media.NativeVideoPolicy { native <methods>; }
-keep class run.jianyun.coplay.media.NativeVideoFlow { native <methods>; }
-keep class run.jianyun.coplay.airplay.NativeScreenCodec { native <methods>; }
-keep class run.jianyun.coplay.airplay.NativeMicrophonePacketizer { native <methods>; }

-keep class run.jianyun.coplay.orchestration.NativeCarPlayController { native <methods>; }
-keep class run.jianyun.coplay.transport.NativeIap2Handshake { native <methods>; }
-keep class run.jianyun.coplay.orchestration.NativeStartupWatchdog { native <methods>; }

# USBMUX bridges return only bootstrap arrays/strings; protocol exception has a String-only ctor.
-keep class run.jianyun.coplay.transport.NativeUsbMux { native <methods>; }
-keep class run.jianyun.coplay.transport.NativeNcm { native <methods>; }
-keep class run.jianyun.coplay.transport.IphoneUsbException$Protocol {
    public <init>(java.lang.String);
}
-keep class run.jianyun.coplay.transport.NativeLockdown { native <methods>; }
-keepclassmembers class run.jianyun.coplay.transport.LockdownXmlTokens {
    public java.lang.Object[] next(int);
    public long[] integer(java.lang.String);
    public java.lang.String data(java.lang.String);
}
-keepclassmembers class run.jianyun.coplay.transport.LockdownXmlInput {
    public java.lang.Object[] next();
}
-keepclassmembers class run.jianyun.coplay.transport.LockdownIo {
    public long now();
    public void verify();
    public byte[] recv(int, long);
}
-keep class run.jianyun.coplay.transport.NativeIap2FileTransfer { native <methods>; }
-keep class run.jianyun.coplay.airplay.NativeDataStream { native <methods>; }
-keep class run.jianyun.coplay.airplay.NativeMfiSap { native <methods>; }
-keep class run.jianyun.coplay.airplay.NativeIapStreamQueue { native <methods>; }
-keep class run.jianyun.coplay.media.NativeAac { native <methods>; }
-keepclassmembers class run.jianyun.coplay.airplay.MfiSapPlatform {
    public int kind();
    public byte[] certificate();
    public int major();
    public byte[] sign(byte[]);
    public byte[][] baa();
}

-keep class run.jianyun.coplay.transport.NativeIap2ReportSubscription {
    native <methods>;
}
-keep class run.jianyun.coplay.transport.NativeNmeaLocation {
    native <methods>;
}

-keep class run.jianyun.coplay.media.NativePlaybackCore { *; }
-keep class run.jianyun.coplay.media.PlaybackMetadataCore { *; }
-keep class run.jianyun.coplay.media.CarPlayNowPlaying {
    public <init>(java.lang.String, java.lang.String, java.lang.String, java.lang.Integer, java.lang.String, java.lang.Long, java.lang.Long, boolean);
}
-keep class run.jianyun.coplay.media.CarPlayGlanceSong {
    public <init>(java.lang.String, java.lang.String, boolean);
}

# Shared call PCM/clock ownership and CarPlay-to-platform route decisions.
-keep class run.jianyun.coplay.media.NativeEchoReference { native <methods>; }
-keep class run.jianyun.coplay.media.NativeMicrophone { native <methods>; }
-keep class run.jianyun.coplay.media.NativeCaptureStats { native <methods>; }
-keepnames class run.jianyun.coplay.media.EchoReference
-keepclassmembers class run.jianyun.coplay.media.EchoReference {
    public long retainForNativeCapture();
}
-keepclassmembers class run.jianyun.coplay.media.MicrophoneUplink {
    private boolean captureRunning();
    private run.jianyun.coplay.media.EchoReference captureEchoSource();
    private void restorePlatformEchoCancellation();
}
-keepclassmembers class run.jianyun.coplay.media.AudioRenderer {
    private boolean aacInputRunning();
    private void pcmInputResult(int, int, int);
    private boolean decoderOutputRunning();
    private void decoderOutputFormat(android.media.MediaCodec);
    private void decoderOutputSize(int);
    private void writePcm(java.nio.ByteBuffer, int);
    private void decoderInputResult(int, int);
    private void drainCodec(android.media.MediaCodec);
}
-keep class run.jianyun.coplay.media.NativeAudioRouting { native <methods>; }
-keep class run.jianyun.coplay.network.NativeP2pStartup { native <methods>; }

-keep class run.jianyun.coplay.network.NativeHotspotAddress { native <methods>; }

# AirPlay capability declarations and event/control bodies use this JNI boundary.
-keep class run.jianyun.coplay.airplay.NativeAirPlayProtocol { native <methods>; }
-keep class run.jianyun.coplay.airplay.NativeClusterContent { native <methods>; }
-keep class run.jianyun.coplay.orchestration.NativeControllerDashboard { native <methods>; }

-keep class run.jianyun.coplay.network.NativeHotspotRecovery { native <methods>; }

-keep class run.jianyun.coplay.iap2.message.NativeLaneGuidance { native <methods>; }

-keepclassmembers class run.jianyun.coplay.hud.EcarxProjectionChannel {
    private boolean mqttConnect();
    private java.lang.String mqttConnectReason();
    private java.lang.String mqttPublish(java.lang.String, java.lang.String);
    private void mqttDrop();
}
