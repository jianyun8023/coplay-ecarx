# Install and connect

1. Park the car. Install this fork’s Android 9 / ECARX 753 / 820A vehicle build with the matching platform signature. Releases ship the ARM64 APK by default (the in-app updater downloads it); ARMv7 and x86_64 are opt-in builds (`-PcoplayAbis=...`) and are not built or tested by default. Android 10/13 and other releases are development/debug environments. The app needs no network ADB, debugging key or computer authorization step. See [permissions and validation](ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md).
2. Install on the Android head unit using its supported APK installation method. Do not install on the iPhone. Use the same package/variant and a matching signing certificate for an in-place update that preserves settings and pairing records. Do not infer update compatibility from the filename.
3. Open CoPlay. Inspect current grants in **Settings → System & about → Diagnostics → Permission check**; Refresh is read-only. Grant the permissions requested for the features you use: Bluetooth/Nearby devices, Wi-Fi/Location on older Android, and microphone for Siri/calls. Allow notifications for connection controls.
4. On a fresh installation of the public build, import the matching MFi identity under **Settings → System & about → MFi identity → Import identity files**. Close other phone-projection apps before connecting.

## Wireless

Built-in car hotspot is the default. Open **Settings → Connection → Connection setup → Built-in car hotspot**, turn on the car hotspot at 5 GHz if available, and save its exact name and password. Keep Bluetooth and Wi-Fi enabled on the iPhone, pair it with the car, then tap **Connect phone**. On compatible firmware, the Bluetooth handshake supplies hotspot credentials for automatic joining; core CarPlay does not require ADB. If the iPhone does not join automatically, check Auto-Join, test manual joining and record whether CarPlay starts. **Choose iPhone** changes the selected paired device. See [the setup guide](CONNECTION_SETUP.md).

**Existing Wi-Fi / Same LAN** connects through an external router or portable Wi-Fi: connect the car and iPhone to the same network, disable router client isolation, and save that network under **Settings → Connection → Connection setup**. Keep Bluetooth enabled. CoPlay does not join the network or change the default route for you; see [Same LAN setup](EXISTING_WIFI.md). The Local hotspot and Wi-Fi Direct options have been removed; an earlier selection falls back to built-in hotspot. USB remains available.

Automatic built-in-hotspot startup is enabled when no saved preference exists; an explicitly saved choice is retained. On the Android 9 target it uses existing vehicle permissions and system APIs directly, without a debugging authorization step. It preserves saved credentials, prefers 5 GHz only when starting a stopped hotspot, and verifies actual readiness. Boot-open and connect-on-open remain separate settings. See [connection setup](CONNECTION_SETUP.md).

## USB

Connect the iPhone to a USB **data** port with a data-capable cable and choose **Connect with USB**. Approve USB access, Trust/CarPlay and the local VPN permission if requested. The local VPN carries the USB network link; it is not an internet VPN service. Charge-only ports/cables cannot work. For automatic takeover and USB authorization, see **Settings → Connection → Automatic connection → USB connection options**. With wireless configured, plugging in a cable does not take over the session by default.

## Settings

The release build checks for updates through **System & about**. You can turn off automatic checks there or download an available update. **App appearance** selects Light, Dark or Auto for CoPlay. The CarPlay day/night setting is separate.

Swipe down with three fingers in CarPlay for day/night mode, CoPlay settings, CoPlay Home, or the head-unit launcher. Both home shortcuts keep the session connected. To end the session, select **Disconnect and exit** below the four shortcuts.

**Settings → Display** contains icon and text size, resolution, frame rate, CarPlay day/night appearance, picture adjustments, dock position and system bars.

**Settings → Audio** contains media and navigation audio routing. For [buffered music](BUFFERED_AUDIO.md), open **Settings → System & about → Engineering lab → Video and audio**. **Settings → Navigation & cluster** contains location reporting and ECARX navigation controls. **Settings → Vehicle & controls** contains CarPlay gestures, wheel keys and car-button customization. Connection setup, automatic connection and permissions are under **Settings → Connection**; reports are under **Settings → System & about → Diagnostics**.

On the ECARX 753, select the steering-wheel Siri action under **Settings → Vehicle & controls → Wheel keys**. In direct media mode, choose a short or long press. With HYWebview, select the matching simulated key on both sides. See the [owner’s guide](USER-GUIDE.zh-CN.md).

Vehicle-data reporting requires a live provider. On ECARX 753, wheel speed (`ISensor`) and gear (`VHAL`) providers are wired when available (real-car end-to-end PASCD verification pending); battery reporting is not connected on this target, and saved switches alone do not establish support.

The engineering lab contains HEVC, Qualcomm low-latency decoding, buffered music, call voice controls, direct video output and the FPS counter. Direct video output defaults to on. To use picture adjustments, turn it off and reconnect.

Under **System & about**, choose the system language, English, Simplified Chinese or Traditional Chinese. See the [Traditional Chinese overview](../README.zh-TW.md).

## Connection recovery and reports

If the head unit's wallpaper shows through CarPlay's rounded picture corners, see **CarPlay corner mask** in the [owner's display settings guide](USER-GUIDE.zh-CN.md#行车设置).

Updating in place is preferable to uninstalling.

After reproducing the issue, open **Settings → System & about → Diagnostics → Save diagnostic report**. The confirmation shows the saved location. You can also choose a destination or share a reviewed report. Include the head unit and firmware, iPhone and iOS version, connection mode, steps and failure time. See [privacy and diagnostics](PRIVACY.md).

APK installation restrictions are controlled by your car's firmware. ADB is optional if your car supports it, not an app runtime requirement:

```sh
adb install -r "CoPlay-v<versionCode>-arm64-v8a-release.apk"
```

Only use a trusted computer. A different signing certificate cannot update this build; do not uninstall until you have saved any reports you need.
