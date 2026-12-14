# Host UI and settings rules

These rules apply with [AGENTS.md](../../AGENTS.md). For recovery and reconnect execution, see [Session and transport](SESSION_AND_TRANSPORT.md#host-recovery).

## Ownership

- `CoPlayActivity` coordinates the settings screen, Android permissions, update and backup flows. `HomeCockpitScreen` lays out the Home page (see below). `CoPlayTheme` + `CoPlayTokens` own appearance and style.
- `CarPlayHostActivity` owns the foreground session and window lifecycle. `QuickControlSheet` renders four shortcuts and a separate disconnect button from host callbacks. `CarPlayBackgroundSession` hands a running session between hosts. `CarPlayNightSync` owns the CarPlay day/night decision while the host is resumed or a session exists, sends it to the session and publishes it to `AppAppearanceRuntime`; the host only renders it.
- Home projection requests keep the host window transparent and pass input through until the current session's main-video first-frame callback. Keep the video views attached and visible while decoding. Home reads pending progress and invokes the host's retry action. It keeps polling while visible beneath the waiting host and stops live updates after the reveal. Already-rendered sessions can reopen without another first-frame callback. See [the window decision](../decisions/app.zh-CN.md#从首页连接时首帧后才显示投屏窗口).
- `EcarxClusterSession` owns the retained cluster window and one-second update tick. `EcarxClusterPresentation` hosts the texture and `ClusterGuidanceStripView`. `ClusterGuidanceStrip` renders the `CarPlayGlance` snapshot and uses `GlanceText` for distance and duration. Keep route state in its existing owner.
- `CoPlayUpdates` owns update checks, downloads, verification and installation for the Activity lifetime. `CoPlayDiagnosticReport` builds the report with the application context.

## Home screen composition

The Home page is built with native Android Views composed in Kotlin. The current layout, artwork, text roles and rendered examples are maintained in [DESIGN.md](../../DESIGN.md).

- [CoPlayTokens.kt](../../app/src/main/kotlin/run/jianyun/coplay/ui/tokens/CoPlayTokens.kt) defines shared style values. [CoPlayUiTokens.kt](../../app/src/main/kotlin/run/jianyun/coplay/ui/tokens/CoPlayUiTokens.kt) holds dimensions for controls, spacing and corners. Use the shared tokens and [automotive text roles](../../app/src/main/kotlin/run/jianyun/coplay/ui/components/CoPlayAutomotiveText.kt) instead of literal colours, sizes or radii in components.
- `CoPlayTheme` resolves the shared palette and persists appearance changes. The existing host
  appearance lifecycle rebuilds the view tree, restores focus and binds the current snapshots.
- `HomeCockpitScreen` owns the measured viewport, column proportions and row heights.
  `HomeHeader`, `ConnectionCard`, `NavigationCard`, `MediaCard` and
  `VehicleCard` own their contents. Pass callbacks when constructing the screen. The activity
  connects them to existing actions and state sources.
- `HomeKit` supplies native layout and control primitives. `CoPlayArtwork` composes theme-specific materials and vehicle artwork. Preserve view IDs in `res/values/ids.xml` when changing composition.
- Business state stays in its existing owners (`CarPlayGlance`, `CarPlayMediaSession`,
  `HomeVehicleTelemetry`, `SessionController`). Components render state; they never fabricate it.
- `HomeViewState` belongs to one rendered page. While the host is started and Home is visible,
  it reads guidance, lanes and media from the same `CarPlaySessionGateway` on session notifications
  and UI ticks. The tick advances elapsed playback between NowPlaying updates. Hidden Home
  unsubscribes from session notifications and defers live card binding. It pulls the latest
  snapshots when visible again.
- `HomeVehicleController` subscribes to the vehicle SDK while the host is started and the Home
  card is attached. Replacing the card during a theme change reuses that subscription.
  While Home is hidden, the controller keeps the latest vehicle snapshot for the next visible bind.
  The picker edits an ordered draft of four metrics. Save commits that order for both Home layouts
  and settings backup. Apply the host's system-bar preferences to the picker window when it opens.
- The Home connection card displays the transport, hotspot mode and manual SSID of the published
  controller. In standby it shows the saved wireless setup. USB takeover preserves that setup.
- Verify with `CoPlayUiScreenshotsTest` (1920×944 and 1920×1080, both appearances). Add new strings to
  the default, Simplified Chinese and Traditional Chinese directories.

## Settings

`SettingsInformationArchitecture.primaryCategories` defines the six rail destinations. A setting appears in one category based on the driver's goal. Advanced display, transport and recovery controls belong in the engineering lab off System & about. Keep headings brief and explanation next to the action that needs it.

- Settings uses `CoPlayTokens.Color.settings` and shares the dark palette, header and card materials with Home. Settings rows, selectors and dialog choices share `settingsRowSurface`. The expanded shell keeps the rail and reconnect action visible while the category scrolls.
- Use `SettingsSection` and its category assignment for a settings card. Update `SettingsLayoutPolicyTest.everySettingsSectionHasExactlyOneDestination` and relevant UI assertions when assignments change.
- Use an inline selector for two or three options. Use named dp dimensions for control heights and gaps, and keep controls reachable when the OEM dock reduces the window height.
- After saving a setting that needs a new connection, call `markReconnectNeeded()`. Reconnect a live session only after the driver's explicit confirmation.
- Add settings strings to the default, Simplified Chinese and Traditional Chinese resource directories. `SettingsTranslationsTest` checks key coverage.
- On ECARX, Diagnostics hosts the session-only lane capture switch and batch picker. The quick control sheet offers a mark action while capture is active. Keep this switch out of preferences and settings backups. The QR screen serves only the selected batch until exit or timeout.
- Verify layout using the 1920×1080 landscape screenshot test in both appearances. Confirm all six rail destinations fit above the target device's dock.

## Device picker and asset pack v2

- `AppDialogs.showDevicePicker` renders paired devices as a single-choice draft. Only confirmation invokes the existing save/continue callback; cancelling or closing discards the draft. Preselect the saved address only if it is still paired, never the first device by default. Keep pairing available in the empty state and as a separate list entry.
- The confirm action says “Use this device” when opened from settings and “Connect device” when continuing a pending wireless connection. Selecting a different phone in settings does not silently reconnect a live session.
- `ic_settings_{phone,hotspot,network,plus}` are native VectorDrawables converted from the user-provided `CoPlay_设置页与弹窗_独立素材包_v2/02_图标/SVG` assets (24-unit grid, 1.8-unit round strokes). Native views display localized text and the actual device state.
- The pack supplies surface/selection styling; `DESIGN.md` retains the large automotive typography and >=64dp touch targets. Light mode retains the established blue action palette from the reference boards. Keep extended hotspot explanations under “More hotspot settings”.
- Verify picker draft/confirm/cancel/empty behavior with `ChooseIphoneBluetoothDialogTest` and the Chinese, Traditional Chinese and English layouts at 1920×944 / 1280×720 (1.3 font scale) with `DevicePickerScreenshotsTest`. Screenshot renders are layout checks, not real-car acceptance.

## Preference files

`PreferenceFiles` names the four credential-encrypted files for settings, identity, runtime state and diagnostics. Keep the device-encrypted `coplay_boot` file limited to the auto-start boolean. The backup codec transfers only allowlisted typed settings and never reads the identity store. Backup import accepts only the versioned CoPlay format.
