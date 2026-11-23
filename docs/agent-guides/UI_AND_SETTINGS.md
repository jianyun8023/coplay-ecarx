# Host UI and settings rules

These rules apply with [AGENTS.md](../../AGENTS.md). For recovery and reconnect execution, see [Session and transport](SESSION_AND_TRANSPORT.md#host-recovery).

## Ownership

- `CoPlayActivity` coordinates the settings screen, Android permissions, update and backup flows. `HomeCockpitScreen` lays out the Home page (see below). `CoPlayTheme` + `CoPlayTokens` own appearance and style.
- `CarPlayHostActivity` owns the foreground session and window lifecycle. `QuickControlSheet` renders the six actions from host callbacks. `CarPlayBackgroundSession` hands a running session between hosts.
- `EcarxClusterSession` owns the retained cluster window and one-second update tick. `EcarxClusterPresentation` hosts the texture and `ClusterGuidanceStripView`. `ClusterGuidanceStrip` renders the `CarPlayGlance` snapshot and uses `GlanceText` for distance and duration. Keep route state in its existing owner.
- `CoPlayUpdates` owns update checks, downloads, verification and installation for the Activity lifetime. `CoPlayDiagnosticReport` builds the report with the application context.

## Home screen composition

The Home page is built with native Android Views composed in Kotlin. The current layout, artwork, text roles and rendered examples are maintained in [DESIGN.md](../../DESIGN.md).

- `ui/tokens/CoPlayTokens.kt` is the single source of style: colour, typography, spacing, radius,
  surface finishes, border, icon, component size and touch-target tokens. Components must not carry literal
  colours, radii, sizes or font sizes; a token edit has to change every component.
- `CoPlayTheme` resolves the shared palette and persists appearance changes. The existing host
  appearance lifecycle rebuilds the view tree, restores focus and binds the current snapshots.
- `HomeCockpitScreen` owns the measured viewport, column proportions and row heights.
  `HomeHeader`, `ConnectionCard`, `NavigationCard`, `MediaCard`, `QuickActionBar` and
  `VehicleCard` own their contents. Pass callbacks when constructing the screen. The activity
  connects them to existing actions and state sources.
- `HomeKit` supplies native layout and control primitives. `CoPlayArtwork` composes theme-specific materials and vehicle artwork. Preserve view IDs in `res/values/ids.xml` when changing composition.
- Business state stays in its existing owners (`CarPlayGlance`, `CarPlayMediaSession`,
  `HomeVehicleTelemetry`, `SessionController`). Components render state; they never fabricate it.
- Verify with `CoPlayUiScreenshotsTest` (1920×944 and 1920×1080, both appearances). Add new strings to
  the default, Simplified Chinese and Traditional Chinese directories.

## Settings

`SettingsInformationArchitecture.primaryCategories` defines the six rail destinations. A setting appears in one category based on the driver's goal. Advanced display, transport and recovery controls belong in the engineering lab off System & about. Keep headings brief and explanation next to the action that needs it.

- Settings uses the Home dashboard palette, header panorama and card surfaces from `CoPlayTokens` and `CoPlayArtwork`. The expanded shell keeps the rail and reconnect action visible while the category scrolls.
- Use `SettingsSection` and its category assignment for a settings card. Update `SettingsLayoutPolicyTest.everySettingsSectionHasExactlyOneDestination` and relevant UI assertions when assignments change.
- Use an inline selector for two or three options. Use named dp dimensions for control heights and gaps, and keep controls reachable when the OEM dock reduces the window height.
- After saving a setting that needs a new connection, call `markReconnectNeeded()`. Reconnect a live session only after the driver's explicit confirmation.
- Add settings strings to the default, Simplified Chinese and Traditional Chinese resource directories. `SettingsTranslationsTest` checks key coverage.
- Verify layout using the 1920×1080 landscape screenshot test in both appearances. Confirm all six rail destinations fit above the target device's dock.

## Preference files

`PreferenceFiles` names the four credential-encrypted files for settings, identity, runtime state and diagnostics. Keep the device-encrypted `coplay_boot` file limited to the auto-start boolean. The backup codec transfers only allowlisted typed settings and never reads the identity store. Backup import accepts only the versioned CoPlay format.
