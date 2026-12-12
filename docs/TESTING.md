# Test checklist

Use the [installation guide](INSTALL.md). With the car parked, verify wired and wireless connection, picture, touch and music. Test disconnect/reconnect, then settings Apply/Cancel. Save a diagnostic report after reproducing an issue.

Record the exact candidate APK and each untested setup before a release. Per-build vehicle checklists are kept
with the car-test packages, outside the repository; confirmed results go into the verification matrix of the
[platform notes](ECARX_753_PLATFORM_NOTES.zh-CN.md#7-验证矩阵).

## ECARX capability and cluster ownership baseline

The boundary refactor preserves dev `71737833` behavior. Earlier vehicle feedback is not a new on-car
acceptance of this refactor.

- `EcarxCapabilities.detect` reports identity evidence in the existing order: DIM class, ECARX build
  marker, vendor package, or none. Build/package evidence keeps the existing feature gates and
  calibrated 1920×720 display profile. It does not prove a DIM API, permission or live service exists.
  `dimPresent` and `dimMediaPresent` check classes; adapters still resolve actual service handles.
- `EcarxOutputSettings` only stores values. `NavigationOutputs` is the shared command entry for the
  settings screen and host. `EcarxHudBridge` owns projection intent, retries and the stored last request;
  the host owns the window and Surface. The stored projection switch is not an independent preference:
  both manual and route-driven commands update it, and bridge initialization clears a previous `true`.
- Keep the first-main-frame gate, create the window before enabling projection, and disable projection
  before dismissing it. Keep display 1, empty DIM package/class arguments, retry timing and safe-area
  calibration unchanged. A successful request does not prove a visible instrument panel.

The characterization tests passed before moving the boundaries and must also pass afterwards:
`EcarxCapabilitiesTest`, `EcarxLaneGuidanceFlowTest`, `EcarxClusterFirstFrameTest` and
`EcarxClusterSafeAreaFlowTest`. They cover non-ECARX and vendor-only identities, startup reset,
projection enable/disable, delayed DIM availability, failed release, first-frame gating and physical
safe-area mapping. The refactor additionally asserts the reported detection evidence.

Run the full checks below, then use the vehicle checklist for actual HUD/panel output, route-end
cleanup, background/reconnect and wake-up behavior. Audio adaptation is unchanged. Siri request-failure
and complete call-state coverage remain separate gaps; USB instability is not addressed here.

## Lane sample collection

Use an ECARX device with AMap guidance and start with capture off. Check that the switch is off on startup and resets after a CarPlay disconnect. With capture on, compare sample intervals, processing delay and peak memory against the same drive recording with capture off. Review both full-screen and split-screen PNGs against the event timelines, including manual marks, a lost lane, a gap without a frame and recovery. Check that HUD and cluster preview settings are unchanged.

While parked, use a phone on the same network. Select one of two trips, interrupt the transfer, then retry and open the ZIP. Cancel removal once and verify both trips remain. Confirm removal on the phone and verify the other trip and diagnostic logs remain. Repeat for all trips. Check the 256 MiB limit across restarts, rotation of whole events and the 1 GiB free space stop on a test volume.

## Media session coordination

`CarPlayMediaSession` owns Android media controls, metadata/artwork and the MediaCenter lifecycle.
The former `CarPlayMediaOutput` lifecycle had only one production caller and called back into that
same session; it is now private coordination within the session. `MediaCenterSessionEngine` and
`EcarxMediaCenterTransport` retain their state-machine and vendor-communication boundaries.

Keep the MediaCenter lifecycle lock separate from the Android session monitor, the existing worker
and watchdog threads, main-thread command delivery, owner checks before and after queueing, and
car-video priority. Wheel input channels and audio behavior are unchanged.

`MediaOutputRoutingTest` has 12 cases, including seven callback-chain cases added and passed before
the merge. They use the real transport and dispatch path with fake vendor endpoints: commands arrive
once on main, queued commands are dropped after disconnect/replacement or disabling output, source
selection claims once and sends one play command, phone refusal is reported without retry, and car
video retains priority. These checks complement the existing engine, transport, focus, artwork and
Siri tests; they do not constitute new on-car acceptance.

The 2026-10-29 combined capability/ownership and media-session refactor passed the full command
below: 2,679 tests passed, one existing test skipped, all three lint tasks and Debug builds passed.

## Current Rust-core and video regression evidence

Current build and test totals, source versions, and outstanding device/car acceptance are recorded in
the [acceptance matrix](RUST_CORE_REMAINING.zh-CN.md). The dated results above describe their original
batches. For native input preparation and Rust/JVM checks, use [the build guide](BUILD.md#check-the-source-build).
Kotlin's Android platform fallbacks remain supported; the production core facades require Rust, and
the old Kotlin algorithms are test references only.

For ARM64 device validation, `NativeVideoStartupDeviceTest` includes these configuration-failure regressions:

- `newHevcConfigKeepsItsOnlyIdrWhenOlderConfigFails`: an older Config failure must preserve the newer Config's only HEVC IDR.
- `newHevcConfigKeepsItsOnlyIdrWhenPipeRebuildFails`: the same guarantee while a native-requested rebuild has no Config hold.

Both use the real `VideoDecoder` failure cleanup, confirm the replacement decoder configured successfully,
and then require a rendered frame and the live counters, without sending a replacement HEVC IDR.
`NativeVideoRouteDeviceTest.encryptedScreenStreamHardwareDecodesToSurfaceWithoutPacketCallbacks` separately
checks one encrypted AVC IDR through receiver, native route and Surface, with no Kotlin packet callbacks.
The [acceptance matrix](RUST_CORE_REMAINING.zh-CN.md) summarizes the current validation status;
ARMv7 fallback and x86_64 emulator coverage do not substitute for ARM64 device results.

## Host unit tests

Before adding a case, identify a production change that would make it fail. Keep a Kotlin
reference when a test compares it with the production implementation or an independent
protocol vector. Exercise algorithm boundaries in their owning module and use Android tests
for platform behavior such as rendering, JNI conversion and persistence. When cases share
the same setup and expectation, report the failing input in a single table-driven test.

For appearance and layout tests, see [hotspot callbacks and detached views](pitfalls/001-hotspot-ui-test-repaint.md).

Lane-vision regressions cover the 500 ms grace period after the last matching capture, recovery during the grace period, two-sample confirmation for replacements, immediate withdrawal for unsupported lanes, the one-second sampling deadline, duplicate and out-of-order rejection, and immediate route, session and native-lane invalidation. `HudPublicationTest` and `EcarxLaneGuidanceFlowTest` cover JNI status and deadline transport and rejection of old tickets and frames. `EcarxClusterFirstFrameTest` verifies that a turn change replaces the ImageReader and stopping the stream detaches it. `ClusterLanePreviewViewTest` covers the pending, failure and timeout views without a recognized crop.

`LaneVisionTimestampDeviceTest` checks the actual EGL-to-ImageReader timestamp and verifies that reapplying a mirror does not replay a texture. It passed on the fixed-landscape ARM64/API 28 bench on 2026-12-04. This validates timestamp transport and sample identity, not recognition accuracy or live vehicle output; actual navigation video is still needed to assess recognition accuracy and live capture latency.

`NavigationOutputWorkerTest` covers replacement of pending visual samples, preservation of intervening route events and running samples, release on clear/rejection, a sample dequeued just before its replacement, and a 140-sample burst without overflowing the navigation stream. It also covers the analysis-to-navigation hand-off: preparation and application run on their own workers, and replaced, refused or failed samples are released exactly once. `HudPublicationTest` applies an analyzed frame through JNI and covers the analyzer handle lifecycle, and the core lane-vision tests check that a stored analysis is what confirmation uses. The core `lane_vision::analysis` tests cover reuse only after two agreeing recognitions of unchanged pixels, re-recognition near the known strip when pixels change, fallback to the full search, the one-second reuse limit, the two-second limit for searching near the last strip, the three-second full-search refresh, queue eviction, clearing, and clocks running backwards; nav-vision `fingerprint` tests cover pixel noise, glyph changes inside the strip and changes outside it. `LaneFrameAnalysisTest` checks that a new sampling ticket resets the cache. `EcarxLaneGuidanceFlowTest` verifies capture-ticket reads complete while the navigation lock is held and timing logs follow transition/debug settings.

`LaneVisionTimingDeviceTest` is opt-in: pass the instrumentation argument `laneFrame` with an app-readable path to a known lane fixture. Without it the test is skipped. It sends 40 full-resolution frames through GL, ImageReader, native conversion and recognition, logs individual stages under `LaneVisionTiming`, and summarizes 35 samples after warm-up. On the ARM64/API 28 bench on 2026-12-04, the 1920×1080 `double-right-A` fixture produced three confirmed lanes; baseline total median/P95 was 64.6/86.0 ms and recognition median/P95 was 46.8/62.3 ms. This isolated fixture test excludes continuous decoder/display load, OEM SDK publication and time spent waiting for the next confirming frame; it does not establish live vehicle latency.

`LaneVisionReplayDeviceTest` is also opt-in: pass `laneVideo` with an app-readable path to a recorded CarPlay center-screen MP4, optionally `laneSeconds` (default 120) and `laneMode`. It decodes the recording at its own pace through `GlVideoFanout` into the lane ImageReader at 1920×1080, runs the production sampling path, and probes the navigation lock with a route event every 100 ms and a main-thread-style lock poll every 250 ms. `laneMode=cached` (default) uses the analysis worker hand-off with the recognition cache, `laneMode=split` uses the hand-off with a full search on every sample, and `laneMode=inline` recognizes inside the lock as before the hand-off existed, for A/B runs of the same build. The table records which path each sample took. Results are logged under `LaneVisionReplay` and written to `lane-replay-<mode>.tsv` in the test app's external files directory. On the ARM64/API 28 bench on 2026-12-11, a 10-minute recording of an AMap drive held the navigation lock for a median of 44.7 ms (max 152 ms) per sample before the hand-off and the faster strip search, and 0.1 ms (max 8 ms) after; the route-event wait p90 fell from 28.9 ms to 1.1 ms. The test replays pixels only, without phone guidance events or OEM SDK publication.

For the ECARX microphone lifecycle and the target server's unsupported arbitration, see the
[SDK context and vehicle checks](ECARX_SDK_CONTEXT.zh-CN.md). A successful SDK initialization
or a simulated microphone grant does not establish support on this head unit.

`app` loads Mockito as a Java agent when its test JVM starts, using the same version as
`testImplementation`. Gradle resolves the agent path and tracks it as a test input; no local
init script or dynamic agent attachment is required on JDK 21.

Run the complete unit-test, lint and debug-build command from [BUILD.md](BUILD.md#mise-tasks).
The USB permission command tests need a POSIX shell: `sh` on Linux/macOS, or Git for Windows.
On Windows the tests find the standard `%ProgramFiles%/Git/bin/sh.exe` installation automatically;
set `DIPLAY_TEST_SHELL` to the executable path for a custom installation.
Scripts are sent through stdin so the host cannot reinterpret their embedded quotes.

Robolectric runs every test at API 28 unless the class or method sets `@Config(sdk = ...)`.
Set another level only when the code under test branches on it; the app's minSdk is 28, so
levels below it test unreachable code. JVM unit tests ignore `COPLAY_AUTH_ASSETS_DIR`.

Robolectric uses host files even when executing Android framework code. Journal tests use a narrow
`AtomicFile` rename shadow to reproduce Android's replace-existing behavior on Windows. Update
installation tests use the same FileProvider path shadow as diagnostic export tests. Both retain
the real journal and provider logic; regression tests check stage persistence, sync failure and
rejection of sibling directories outside the provider root.

## Custom stream resolution

In the home settings and the in-session menu, confirm the accepted range is **30–160%**. Try 160%, cancel an edit, save an unrelated setting, and reconnect; the exact saved percentage must survive. Enter 161% in the numeric dialog and confirm it stays open with an error. Reset must only change the draft to 100% until Save/Apply is selected.

On a parked head unit, test a supported setting above 100% with Default, Smaller and Large icon/text sizes. Confirm the display diagnostics show the requested and effective resolution, actual decoder size/rate/alignment support, negotiated canvas and video output. An unsupported enlarged canvas must fall back before advertising it to the phone, with a notice; resolution falls back to 100% if removing the Smaller-size enlargement is insufficient, and 100% is saved for later connections. Compare picture sharpness, touch mapping, audio and sustained video smoothness. Decoder metadata and automated tests cannot establish performance on real hardware, so the contributor's supersampling result needs a signed vehicle retest.

## Diagnostic export without a picker

On an Android 9 emulator or head unit without a document picker, open **Settings → Diagnostics → Save diagnostic report**. Confirm that no picker is required and that the success dialog shows a TXT file under `Android/data/<package>/files/diagnostic-reports/`. Read that file and verify the app/device information and UTF-8 text. Use **View** and **Share** from the confirmation. Export twice and confirm that the reports have distinct file names and the earlier file is not overwritten. On Android 10+, normal exports should still use `Downloads/DiPlay`; **Choose save location** should still open a working picker, and cancelling it should not export anything. If external storage is unavailable, confirm that the private in-app fallback can still be viewed and shared. Do not disable system components on a car to simulate the missing-picker case; use an emulator for that simulation.

Include head-unit model, ECARX/Android, iPhone/iOS, wired/wireless, app version and exact steps. Do not post credentials or unreviewed personal information. See [compatibility](COMPATIBILITY.md) for remaining limitations.

## Wireless and USB car data

- On wireless, with **Report location to iPhone** on, confirm the Bluetooth bootstrap identifies with `location=false vehicleStatus=false`, then the Wi-Fi tunnel receives its own `start-location-information` before its first `location-information`. There must be no location output on Bluetooth and no unsolicited continuation from it.
- On USB, start a fresh wired session rather than plugging into an already active wireless session. Confirm the USB iAP2 link receives StartLocationInformation and carries all location updates itself.
- With **Car battery for the iPhone** on, confirm on wireless that the Bluetooth bootstrap does not advertise Vehicle Status and that the Wi-Fi tunnel receives its own `0xa100 start-vehicle-status` before sending `0xa101 vehicle-status`. On USB, the single wired iAP2 link must receive `0xa100` and send `0xa101`. A missing or stale battery reading must leave Vehicle Status undeclared rather than sending invented values.

## Fixed landscape orientation

The OnePlus 3T bench device and the target head unit are installed and tested in landscape only. There is no
portrait or rotation scenario: do not flip the screen, do not turn auto-rotate on, and do not test rotation,
including during reconnect, resolution changes or a 180-degree turn. A rotated device is a device-state fault
to repair, not a test result to record.

Expected state on the bench device (`Lynkco_01_DCY11`, 1920×1080 panel):

```sh
adb shell settings get system accelerometer_rotation   # 0
adb shell settings get system user_rotation            # 0
adb shell dumpsys window displays | grep -A1 "mDisplayId=0"   # cur=1920x1080
```

Restore it with `adb shell settings put system accelerometer_rotation 0` and
`adb shell settings put system user_rotation 0`, then confirm `cur=1920x1080` before testing again. Auto-rotate is
the only switch that matters: with `accelerometer_rotation=1` this ROM renders 1080×1920 within seconds even
though the mount never moves, and `0` plus `user_rotation=0` returns it to 1920×1080. `CarPlayHostActivity`
declares `fullSensor`, but the ROM clears window orientation requests, so the lock still governs the display;
never reposition the device to force a rotation.

Never start an app with a bare `monkey -p <pkg> -c android.intent.category.LAUNCHER 1`. Monkey injects a rotation
event on its launch path — verbose output prints `Sending rotation degree=…, persist=false`, and
`--pct-rotation 0` does not suppress it — which re-enables auto-rotate and flips the bench to portrait. The
flip only shows for apps that do not pin their own orientation: CoPlay's home activity declares none and the
host is `fullSensor`, while car apps such as `com.ecarx.mycar` pin `screenOrientation="landscape"` and mask it.
Use `am start -W -n <component>` or the launcher card for launch checks, and re-read `accelerometer_rotation`
after any monkey run. The bench image does not yet carry the ROM overlay that pins landscape and disables
auto-rotation (`config_supportAutoRotation=false`, still pending its way into the image), so the 0/0 lock is the
only guard and any rotation event re-opens this fault.

Display-size changes that do not rotate the device stay in scope: changing the custom resolution,
and opening and closing the camera window on the target head unit, must keep the existing CarPlay session and
settle the next `Starting CarPlay controller at` and `Display request` on the landscape dimensions.

## Location reporting

With the car parked, open **Settings → Location → Report location to iPhone**.

- On a fresh installation, the switch is off. Enabling it requests precise location if needed; denying the request or granting only approximate location leaves it off.
- Grant precise location, enable the switch, then reopen Settings to confirm the saved state. With no connection running, the setting applies to the next connection.
- During wired and wireless CarPlay, enabling or disabling the switch reconnects the session. When enabled and requested by the iPhone, check for `start-location-information` and `location-information` in the DiPlay diagnostics; on wireless, also verify that reporting continues after the Bluetooth-to-Wi-Fi handoff.
- Disable the switch and confirm the next session does not advertise location reporting. These checks verify the accessory reporting path; they do not establish which inputs iOS uses in each fused location result.

## Host lifecycle device probe

After the fixed-landscape check, build `:app:assembleDebug` and `:app:assembleDebugAndroidTest` with `mise run gradle`, install both APKs, and grant the debug package microphone and location permissions. Run:

```sh
mise exec -- adb -s <serial> shell am instrument -w -e action host-lifecycle run.jianyun.coplay.dev.test/run.jianyun.coplay.BluetoothMediaProbeInstrumentation
```

The probe performs ten alternating `recreate()`/`finish()` cycles, starts all three host executors and queues a delayed retry before each destruction. It checks executor termination, retry cancellation and owner detachment. Two additional cases create real, unstarted controller/sink resources to verify background stop and adoption followed by stop. These cases require the local bootstrap assets and do not establish a connection to an iPhone. Successful output includes all ten cycles and both `background adopt=` results; any `Probe failed` is a failure even if the shell command exits successfully.

## Vehicle data and automatic hotspot

- Check the current [platform interfaces](ECARX_753_PLATFORM_NOTES.zh-CN.md) before enabling vehicle-data reporting. Without a live provider, battery and wheel-speed reporting must remain unavailable; do not substitute guessed readings or a shell probe.
- For automatic hotspot startup, a fresh preference defaults to enabled and an explicitly saved disabled value remains disabled. Only built-in hotspot mode may start tethering; Same LAN and USB must not apply it.
- On the Android 9 target, test native platform permission grants, hotspot readiness and saved credentials. Missing permissions must produce a useful diagnostic; application setup and recovery must work without ADB.
- Verify actual ECARX media metadata/artwork and navigation through the [acceptance matrix](RUST_CORE_REMAINING.zh-CN.md), including disconnect restoration.

## Steering-wheel dashboard map zoom

- On a fresh installation, wheel zoom is off. Enable the key service explicitly and configure the mode/zoom keys with the car parked. Confirm leaving settings, disabling wheel zoom, or waiting ten seconds cancels a pending key assignment. Subsequent hardware keys must keep their ordinary action.
- With the dashboard map visible, test both toggle and five-second modes. The mode key selects zoom, the zoom keys change the map, and pressing the mode key again restores volume. With the map hidden, stopped, or configured as a turn card, keys must keep their ordinary car action.
- Disconnect/reconnect CarPlay and disable/re-enable wheel zoom while zoom is active. Zoom must stay off until another mode-key press. Repeat while the CarPlay screen moves to the background and while the instrument map/card closes.
- Hold a volume key while a call starts or ends, the zoom timer expires, the map disappears, or the feature is disabled. Confirm every press has its matching release, with no stuck volume action or stray car key action. Test CarPlay and factory Bluetooth calls; audio-mode call detection still needs firmware-specific vehicle confirmation.
- Recheck the current cluster/HUD controls, Same LAN connection, and diagnostic-report export after the update.

## Live dashboard content switching

- With the car parked, switch among Map, Turn card, and Map with the iPhone's turn card. Confirm the live switch keeps the phone connected and wheel zoom is available only for a delivered, visible map.
- Hide/pause the cluster map, choose different content, then resume it. The pause must remain in effect until resume, which shows the latest selection. Recreate the cluster stream to confirm the selection is reapplied after SETUP, with no stale wheel eligibility before delivery. Replace/reconnect the phone after a successful live change and confirm it keeps the selection; failed or stale switches must not overwrite the last accepted choice.
- Interrupt the event channel during a switch. The settings caller must fall back to reconnecting for the latest selection; rapid changes or a replacement controller must not trigger an old reconnect.

## Steering-wheel CarPlay joystick

- On a fresh installation the joystick is off. Turn it on (the key service as for zoom) and check the joystick, previous/next, select and mode keys with the car parked.
- With CarPlay connected, the media key turns the joystick on (toast with the keys, "Joystick on" on the dashboard where the song shows). Previous/next and the volume roller move CarPlay's focus on the main screen (lists, the Maps side panel), play/pause selects and the custom key goes back. The media key turns it off and every key has its usual action again; the custom key switches the map zoom again.
- With "Joystick turns off by itself" on, the joystick ends 15 seconds after the last press and when a route starts; with it off, it stays on until the media key. Disconnect CarPlay or turn the setting off while it is on: it must be off afterwards.
- Without a CarPlay session the media key keeps its factory behavior. During a CarPlay or Bluetooth call every key keeps its usual action, and no press loses its release.

## ECARX Siri output and desktop map sync

- Keep the known-working media channel (for example 3 or 11) and the separate navigation channel (for example 14 or 15). Reconnect CarPlay, then short-press Siri before playing any music. Siri must be audible on the media output, record speech and respond. Repeat while music is playing; navigation and phone-call routing must remain unchanged. Channel 0 still delegates to the system's automatic routing.
- Under Navigation → ECARX navigation, enable **Show CarPlay map on the car home screen** (在车机桌面显示 CarPlay 地图) and grant overlay permission if requested. Start a route, return to the car desktop and compare the map card with the instrument map: both must show CarPlay stream 111, with the card scaled to fit. This must work on a fresh install without the retired `cluster_map_enabled` preference. The full-screen instrument projection switch is not the desktop-card control.
- Turn sync off and return to the desktop: the card must stay hidden while the instrument map continues. Turn it back on and reconnect: the card must return after stream 111 becomes active. Opening CarPlay hides the desktop card; it does not replace CarPlay's main view with the instrument map.
- Automated coverage: `SiriAudioRoutingTest`, `CenterMapFollowsDashboardTest`, and the 1920×1080 screenshot in `EcarxSettingsScreenshotsTest`. These verify route selection, track creation and card wiring, not the vehicle amplifier or physical display output. Test navigation before any music separately: this change does not claim to fix the reported cold-start navigation issue.
