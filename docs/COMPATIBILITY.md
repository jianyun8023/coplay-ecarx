# Compatibility

This fork targets only Android 9 (API 28), ECARX 753, Qualcomm 820A with its existing platform signature. Releases ship the ARM64 (`arm64-v8a`) APK by default (the in-app updater downloads it); ARMv7 (`armeabi-v7a`) and x86_64 (emulator) are opt-in builds (`-PcoplayAbis=...`) and are not built or tested by default. Other Android releases are development/debug environments, not production support commitments. The app has no ADB runtime or authorization dependency; see [the permission checklist](ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md).

Current vehicle evidence and remaining acceptance work are tracked in the [acceptance matrix](RUST_CORE_REMAINING.zh-CN.md).

CoPlay is an independent receiver. Public builds require the owner to configure the MFi identity separately. See the [build guide](../BUILD.md) for the source-build and private car-test variants.

| Area | Current scope |
| --- | --- |
| Head unit | Android 9 / API 28, ECARX 753 / 820A; ARM64 (`arm64-v8a`, default), ARMv7 and x86_64 opt-in only; vehicle platform signature required for protected features |
| Phone | Standard, non-jailbroken iPhone with CarPlay enabled; device/iOS compatibility varies |
| Physical evidence | Previous private builds: wired and wireless picture, touch and audio confirmed on the development car with iPhone XS / iOS 18.7.10 |
| Wi-Fi | Auto uses eligible saved/aligned channels; beside a 5 GHz station, explicit 2.4 GHz precedes other 5 GHz/unpinned default fallbacks. Manual channels stay explicit; no band/performance guarantee. |
| Video | Default H.264 / 30 fps; 60 fps and HEVC increase device-specific demands |

## ECARX 753 steering-wheel keys

While CarPlay is connected, direct media mode can assign a short or long press of the factory voice key to Siri. In Android standard media mode with HYWebview, configure the same simulated key in both apps. Active calls keep the factory handling. Vehicle and firmware evidence is in the [platform notes](ECARX_753_PLATFORM_NOTES.zh-CN.md).

## Lynk 01/05 820A factory HiCar

**Settings → Vehicle & controls → Wheel keys → Disable factory HiCar** appears when `com.ecarx.hmi` is
installed, including when it is disabled. The control reads the package's actual state. Changing it
requires the system permission `android.permission.CHANGE_COMPONENT_ENABLED_STATE`; builds without
that permission show a read-only switch. Opening settings does not change HiCar.

Turning the switch on disables factory HiCar to reduce long-press voice-key conflicts with Siri.
It stays disabled after CoPlay closes. Turning the switch off restores HiCar; the head unit may
need a restart before HiCar works again. CoPlay verifies the package state after each change.
This control does not change microphone routing. Host tests cover the settings and package-state
handling; the permission grant and actual voice-key behavior still need an 820A vehicle check.

## Android 9 Wi-Fi Direct and experimental features

The Android 9 path creates or reuses a persistent system profile with the public legacy group API, reads generated credentials and uses the firmware channel setter where available. It serializes pinning/cancellation, avoids foreign groups and removes only its owned active group; persistent profiles are not deleted. Unknown setter outcomes stop startup, and unreliable pinning/cleanup should use the manual car hotspot. See [legacy limits](ANDROID9_WIFI_DIRECT.md).

AAC-LC buffered music is an independent, default-off experiment in the engineering lab under **System & about**. Source-level regression coverage does not establish vehicle audio quality or interruption recovery.

## Current settings and opt-in limits

**Settings → Display** holds resolution, frame rate, icon and text size, CarPlay appearance, dock placement and system bars. Use **System & About → Diagnostics** to export a report.

Call echo cancellation and call voice filtering default to off and apply at the next connection. Audio quality and interruption recovery require vehicle testing.

USB requires a data-capable port and cable. Source-level framing and queue tests do not establish that every connection failure is fixed.

## Known limitations

- If the iPhone leaves its current Wi-Fi network but does not join the car hotspot, check that Auto-Join is enabled for that hotspot. If selecting it manually starts CarPlay without a password prompt, record that distinction in the diagnostic report. AP broadcast information elements can affect automatic joining even when credentials and the subsequent CarPlay transport work.
- Some units stutter, particularly under higher video load. A 2.4 GHz link alone does not prove the cause: interference, firmware and decoder stalls can all contribute. Try Default icons, 30 fps and a lower resolution, then attach a report.
- Wi-Fi Direct can stutter every few seconds while the car's own Wi-Fi client searches for networks. The car has one radio, so each search takes it off the CarPlay channel and audio packets sent meanwhile are lost; a larger music buffer cannot replace them. The built-in car hotspot runs with the client off and is the recommended connection. On the Android 9 target, CoPlay uses `CONNECTIVITY_INTERNAL` to pause automatic joining during Wi-Fi Direct sessions. Its serial worker, leases, durable restore marker and retry/reopen recovery remain active. Missing permission leaves Wi-Fi unchanged. Other apps can still request scans; this native path requires vehicle validation.
- Some iOS/head-unit combinations do not visibly apply icon and text size. Reconnection is implemented; that does not guarantee the iPhone chooses the requested layout.
- A radio that supports joining a 5 GHz network may still reject a 5 GHz Wi-Fi Direct group. The capability flag is diagnostic, not proof of group-owner support.
- Automatic startup depends on the car's firmware and startup permissions.
- USB requires a data port and correct host/device-role behavior.
- Calls, Siri, background reconnection, long journeys and future iOS releases need broader testing.

After reproducing a problem, use **Settings → System & about → Diagnostics → Save diagnostic report**. The confirmation shows the saved path and sharing options. Include the head unit, firmware, iPhone, iOS version, connection mode and failure time. See [privacy and diagnostics](PRIVACY.md).

Reports record requested frequencies, station association state, fallback failures and remembered-configuration events. Android 10+ can verify the actual group frequency; Android 9 reports its accepted channel request as unverified and system-default as channel 0. Wi-Fi credentials and protocol payloads are excluded. A successful hotspot is not itself a successful CarPlay session.

Android references: [SupplicantState](https://developer.android.com/reference/android/net/wifi/SupplicantState), [explicit P2P operating frequency](https://developer.android.com/reference/android/net/wifi/p2p/WifiP2pConfig.Builder#setGroupOperatingFrequency(int)).

## Historical DiPlay Bluetooth reports

Upstream reports describe wireless connection failures on several other platforms. The TopWay Allwinner T8 used a separate factory Bluetooth module, the Changan Allwinner T7 exposed no Android socket manager, and the GAC unit could not keep its Bluetooth adapter enabled. [TopWay investigation](https://github.com/shihabal3amri/DiPlay/pull/590) · [Changan report](https://github.com/shihabal3amri/DiPlay/issues/709) · [GAC report](https://github.com/shihabal3amri/DiPlay/issues/581)
