# Privacy and diagnostics

This policy describes this fork's current Lynk & Co 01 / ECARX 753 configuration.

CoPlay's default product flow uses local authentication and a direct USB/Wi-Fi connection to the iPhone. No account, remote authentication service or automatic diagnostic upload is used in that flow. The iPhone's CarPlay apps have their own internet and privacy behavior.

The head unit stores app preferences, paired-device selections, pairing data and bounded diagnostic logs in app storage. Authentication and pairing material are kept out of Android backup. Uninstalling removes app-private data; exported reports in Downloads remain until you delete them.

Opening **Backup** or the phone-report page starts a temporary HTTP service on the head unit.
A browser with the displayed QR link or an accepted pairing code can export/import the allowed settings
and request a diagnostic report directly from the head unit. The settings document includes app version,
export time and selected preferences; the export whitelist excludes pairing keys, authentication material,
hotspot names/passwords and device-specific consents. These transfers use HTTP to the browser, so keep
the link/code private and review downloaded reports before sharing them. The service has an idle timeout.

**Capture lane samples for this trip** is off by default. During AMap guidance it can store full CarPlay screen images and recognition details in app-private storage. These images can reveal destinations, notifications and other personal information. Disconnecting stops capture. Saved samples remain across trips, with older events replaced as the 256 MiB limit is reached.

Lane samples have their own QR download page. Keep the QR link private and use a trusted local network. After saving the ZIP, confirm removal on the phone to delete the exported samples from the head unit. Closing the page without confirmation leaves them on the head unit. The ZIP on the phone is yours to delete. Keep it out of public bug reports.

Diagnostic export is initiated by you. Reports include app/device versions, display settings and negotiation, connection transitions, Wi-Fi band/channel and state, and decoder recovery events. With the optional wheel key service on, they also list the last hardware keys it was given, as key and scan codes with what CoPlay did with each; a key that writes text is counted and never listed, and no input device name is recorded. The exporter filters protocol payloads, credential-bearing lines and common identifiers. Redaction cannot promise to recognize every vendor-specific string: review reports before posting them publicly. A GitHub issue is public.

On Android 9 and earlier, **Save diagnostic report** asks for storage access and saves to `Download/CoPlay`; if you decline, the fallbacks below apply. When the document picker or Downloads storage is unavailable, reports save under `Android/data/<package>/files/diagnostic-reports/` on primary external storage without requesting storage permission. The confirmation shows the actual TXT file path. The release package is `run.jianyun.coplay`; debug builds use `run.jianyun.coplay.dev`. File managers on newer Android versions may restrict access to `Android/data`; open or share the report from CoPlay. If external storage is also unavailable, reports save in private app storage. Each fallback location retains its newest eight exports, and uninstalling removes them. Sharing grants read access to the selected report only; nothing is sent automatically. On Android 9 and older, other apps with storage permission may be able to read the external reports.

Microphone access supports Siri and calls. Bluetooth/Nearby devices and Wi-Fi/Location permissions support discovery and transport. The optional local VPN permission supports the USB link; it does not provide a remote internet VPN.

If you enable **Report location to iPhone**, grant precise location access and the connected iPhone requests location data, CoPlay reads Android location fixes and sends them to that iPhone as CarPlay GPS data. This can include latitude, longitude, time, accuracy and available speed, bearing or altitude. This forwarding uses the local CarPlay link; subsequent use by iPhone apps is governed by those apps' policies.

When HUD/cluster guidance or vehicle media integration is enabled, navigation instructions, destination names, lane data, song information and artwork may be passed between the connected iPhone and the head unit's selected integration. Android standard (formerly HY proxy) mode passes the relevant media data through Android's standard `MediaSession`, and when **Send artwork broadcasts to HY** is enabled, sends artwork notifications to the installed HYWebview app. Vehicle day/night state and steering-wheel key events are processed locally for the selected features.

Optional Android Usage Access supports automatic hiding/showing of the center-map overlay when the home screen is in front. With that feature enabled and access granted, CoPlay reads foreground-activity events, initially looking back up to ten minutes, and identifies the most recently resumed app package. The monitor holds that package in memory to decide whether a launcher is visible; it does not write the activity history or package names to its diagnostic log or upload them. Disabling the feature stops the monitor. Usage Access can be revoked in Android system settings.

The release package (`run.jianyun.coplay`) supports in-app updates in About; the separate debug package does not. Background update checks are on by default and can be turned off in About. They fetch release metadata from GitHub through the selected download source about once a day when a suitable network is available; metadata requests include the app version in the User-Agent. APK downloads and installation require your foreground actions. The updater looks for the CoPlay release manifest at its [configured source](../app/src/main/kotlin/run/jianyun/coplay/update/UpdateCatalog.kt). Requests to GitHub or a selected mirror are subject to that service's own privacy policy.

You can read bundled licenses offline. Opening a source or download link contacts the external service and is subject to its privacy policy.
