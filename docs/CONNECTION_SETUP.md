# Built-in car hotspot setup

Production scope: Android 9 / ECARX 753 / 820A, ARM64 (`arm64-v8a`) by default (ARMv7 and x86_64 are opt-in local builds), with the vehicle platform signature. Other devices are debugging environments. See [the permission checklist](ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md).

Install the matching CoPlay APK on the car, not on the iPhone. Update in place with a matching package and signing certificate to preserve settings. Built-in car hotspot is the default; Same LAN and USB remain available. Save the car's actual hotspot credentials before connecting.

## In-session settings and authentication
Swipe down in CarPlay with the configured number of fingers (three by default) and choose **CoPlay settings**. For changes that require a new session, select **Reconnect now** when ready or wait until the next connection.

- **Local offline** is the default. Import the matching identity files under **Settings → System & about → MFi identity** before the first connection.
- If the car uses a CH341 adapter, select **USB/CH341** under **Settings → System & about → Engineering lab → MFI certificate & signing target**. The selection applies at the next connection. Allow USB access when prompted. Connecting this adapter does not switch the iPhone to wired CarPlay.

## Built-in hotspot setup
1. In the car's settings, turn on its built-in Wi-Fi hotspot. Select 5 GHz
   if available. Note the hotspot name and password exactly.
2. Open **Settings → Connection → Connection setup** in CoPlay and choose **Built-in car hotspot (recommended)**.
3. Choose **Read the car hotspot** when available. Otherwise, use **Save and use car hotspot** to enter the existing name and password. Editing the saved details changes the CoPlay copy. To change the hotspot itself, turn it off first and choose **Modify the car hotspot** under **More hotspot settings**.
4. Turn on Bluetooth and Wi-Fi on your phone. Pair it with the car's
   Bluetooth. Allow the app permissions requested on the car.
5. Return to the app and tap Connect phone. Select your phone when asked.
   In CoPlay, use Choose iPhone if you need to select a different phone.
6. Accept the CarPlay prompts on your iPhone.

You do not need to join the hotspot manually on your phone before tapping
Connect phone. The app sends its details over Bluetooth so the phone can
join automatically. Use the car's hotspot, not your phone's Personal Hotspot.
ADB is not required for this connection setup. A car internet plan is not
required; phone internet availability depends on its network settings.
If you change the car hotspot name or password, update it in the app too.
Test one projection app at a time.

## Existing Wi-Fi / Same LAN
Connect the car and iPhone to the same external router or portable Wi-Fi in
system settings. In CoPlay Connection setup, select Existing Wi-Fi / Same LAN
and save that network's exact name and WPA2 password. Keep Bluetooth enabled,
then connect as usual. No car hotspot is created. Disable
router client isolation. See [Existing Wi-Fi](EXISTING_WIFI.md) for build
requirements, network limitations and device validation.

## Vehicle permissions
The Android 9 vehicle build uses system permissions directly for hotspot control, accessibility setup, own-app AppOps, and USB/VPN authorization when the OEM dialog is missing. The app contains no ADB client or debugging-key setup. Missing permissions are reported and do not trigger shell commands.

Automatic hotspot startup is a separate option from opening CoPlay at boot or connecting on app launch. Existing hotspot credentials and active hotspot bands are preserved. It needs vehicle validation with network debugging disabled.

## Testing and reports
Check first connection, reconnect after restarting the app/car, maps,
music/audio, and any instrument-map features supported by your car.
If something fails, note the time and steps, car model, ECARX/Android
version, iPhone/iOS version, and the CoPlay build. Export a diagnostic report
from **Settings → System & about → Diagnostics → Save diagnostic report**. Use the location shown in the confirmation. Review the report before sharing it and remove sensitive details. See [privacy and storage locations](PRIVACY.md).
