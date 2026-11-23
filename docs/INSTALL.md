# Install and connect

1. Park the car. Install this fork’s Android 9 / ECARX 753 / 820A vehicle build with the matching platform signature. Releases ship the ARM64 APK by default (the in-app updater downloads it); ARMv7 and x86_64 are opt-in builds (`-PcoplayAbis=...`) and are not built or tested by default. Android 10/13 and other releases are development/debug environments. The app needs no network ADB, debugging key or computer authorization step. See [permissions and validation](ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md).
2. Install on the Android head unit using its supported APK installation method. Do not install on the iPhone. Use the same package/variant and a matching signing certificate for an in-place update that preserves settings and pairing records. Do not infer update compatibility from the filename.
3. Open CoPlay. Inspect current grants in **Settings → System & about → Diagnostics → Permission check**; Refresh is read-only. Grant the permissions requested for the features you use: Bluetooth/Nearby devices, Wi-Fi/Location on older Android, and microphone for Siri/calls. Allow notifications for connection controls.
4. On a fresh installation of the public build, import the matching MFi identity in **Settings → System & about**. Close other phone-projection apps before connecting.

## Wireless

Built-in car hotspot is the default. Open **Settings → Connection → Connection setup → Built-in car hotspot**, turn on the car hotspot at 5 GHz if available, and save its exact name and password. Keep Bluetooth and Wi-Fi enabled on the iPhone, pair it with the car, then tap **Connect phone**. On compatible firmware, the Bluetooth handshake supplies hotspot credentials for automatic joining; core CarPlay does not require ADB. If the iPhone does not join automatically, check Auto-Join, test manual joining and record whether CarPlay starts. **Choose iPhone** changes the selected paired device. See [the setup guide](CONNECTION_SETUP.md).

Wi-Fi Direct is an alternative on Android 7.0+ when the head unit implements the needed firmware APIs. Android 7.0–9 uses generated group credentials and cannot verify the requested frequency; Android 10+ retains negotiated-frequency verification. Legacy pinning/cleanup limits are in [Android 9 Wi-Fi Direct](ANDROID9_WIFI_DIRECT.md). **Existing Wi-Fi / Same LAN** connects through an external router or portable Wi-Fi: connect the car and iPhone to the same network, disable router client isolation, and save that network under **Settings → Connection → Connection setup**. Keep Bluetooth enabled. CoPlay does not join the network or change the default route for you; see [Same LAN setup](EXISTING_WIFI.md). The Local hotspot option has been removed; existing selections migrate to built-in hotspot. USB remains available.

In **Settings → Connection → Connection setup → Wi-Fi Direct → Preferred channel**, Auto keeps automatic selection: beside a 5 GHz station it tries eligible saved/aligned channels and explicit 2.4 GHz before other 5 GHz/system-default fallbacks. It does not guarantee a band. **Auto · 5 GHz** and **Auto · 2.4 GHz** constrain automatic attempts to the chosen band where supported; legacy Android cannot verify the negotiated frequency. You may save a supported 2.4/5 GHz channel for the next connection; an active session continues until reconnect. If the radio rejects it or creates a different channel, choose Auto or another channel and reconnect. Regional/radio support still applies, and channel choice does not establish stutter as fixed.

Automatic built-in-hotspot startup is enabled when no saved preference exists; an explicitly saved choice is retained. On the Android 9 target it uses existing vehicle permissions and system APIs directly, without a debugging authorization step. It preserves saved credentials, prefers 5 GHz only when starting a stopped hotspot, and verifies actual readiness. Boot-open and connect-on-open remain separate settings. See [connection setup](CONNECTION_SETUP.md).

## USB

Connect the iPhone to a USB **data** port with a data-capable cable and choose **Connect with USB**. Approve USB access, Trust/CarPlay and the local VPN permission if requested. The local VPN carries the USB network link; it is not an internet VPN service. Charge-only ports/cables cannot work. If wired CarPlay drops every few seconds and the iPhone reconnects by itself, try **Settings → Connection → USB connection → iPhone charging → Reduced**, then **Low**; the iPhone then charges more slowly.

## Settings

The release build checks for updates through **System & about**. You can turn off automatic checks there or download an available update. **App appearance** selects Light, Dark or Auto for CoPlay. The CarPlay day/night setting is separate.

Swipe down with three fingers in CarPlay for day/night mode, CoPlay settings, CoPlay Home, or the head-unit launcher. Both home shortcuts keep the session connected. To end the session, select **Disconnect and exit** below the four shortcuts.

**Settings → Display** contains icon and text size, resolution, frame rate, CarPlay day/night appearance, picture adjustments, dock position and system bars.

**Settings → Audio** contains media/navigation audio routing and the music-buffer choice. **Settings → Navigation & cluster** contains location reporting and ECARX navigation controls. **Settings → Vehicle & controls** contains CarPlay gestures, wheel keys and car-button customization. Connection setup, automatic connection and permissions are under **Settings → Connection**; reports are under **Settings → System & about → Diagnostics**.

On the ECARX 753, select the steering-wheel Siri action under **Settings → Vehicle & controls → Wheel keys**. In direct media mode, choose a short or long press. With HYWebview, select the matching simulated key on both sides. See the [owner’s guide](USER-GUIDE.zh-CN.md).

Vehicle-data reporting requires a live provider. On ECARX 753, wheel speed (`ISensor`) and gear (`VHAL`) providers are wired when available (real-car end-to-end PASCD verification pending); battery reporting is not connected on this target, and saved switches alone do not establish support.

The engineering lab contains HEVC, Qualcomm low-latency decoding, buffered music, call voice controls, direct video output and the FPS counter. Direct video output defaults to on. To use picture adjustments, turn it off and reconnect.

Under **System & about**, choose the system language, English, Simplified Chinese or Traditional Chinese. See the [Traditional Chinese overview](../README.zh-TW.md).

## Connection recovery and reports

If the head unit's wallpaper shows through CarPlay's rounded picture corners (#635), open the in-CarPlay settings menu and choose **Safe area → Black rounded corners**. The default is **Off**. A manual 12–48 dp radius previews immediately; pick the smallest radius that covers the wallpaper. **iPhone mask (experimental)** instead negotiates CarPlay's `cornerMasks` feature at the **next connection**, accepts the iPhone's `topLeftCornerMask` grayscale PNG, and mirrors its per-pixel coverage to all four corners. This is intended to reproduce the iPhone's actual contour rather than guess a circular radius. This mode depends on iOS offering a mask and still needs verification on the target head unit. It drops the main display's safe-area declaration (required by iOS for this feature), which may change UI placement. If the mask is absent or invalid, the app retains a local 24 dp approximation instead. Both modes fill the corners black above TextureView or SurfaceView output without intercepting touches. Save the setting and reconnect to apply the native mode; turn it Off if the picture or layout is wrong. **Square corners, no safe area** remains the established alternative for a rectangular picture.

If reinstalling left an old group, close other projection apps, then use **Settings → Connection → Wireless connection help → Reset CarPlay Wi-Fi**. CoPlay asks before removing an unrecognized Wi-Fi Direct group. Updating in place is preferable to uninstalling.

After reproducing the issue, open **Settings → System & about → Diagnostics → Save diagnostic report**. The confirmation shows the saved location. You can also choose a destination or share a reviewed report. Include the head unit and firmware, iPhone and iOS version, connection mode, steps and failure time. See [privacy and diagnostics](PRIVACY.md).

APK installation restrictions are controlled by your car's firmware. ADB is optional if your car supports it, not an app runtime requirement:

```sh
adb install -r "CoPlay-v<versionCode>-arm64-v8a-release.apk"
```

Only use a trusted computer. A different signing certificate cannot update this build; do not uninstall until you have saved any reports you need.
