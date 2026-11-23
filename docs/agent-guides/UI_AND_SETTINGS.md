# Host UI and settings rules

These rules apply with [AGENTS.md](../../AGENTS.md). For recovery and reconnect execution, see [Session and transport](SESSION_AND_TRANSPORT.md#host-recovery).

## Ownership

- `CoPlayActivity` coordinates the settings screen, Android permissions, update and backup flows. `HomeCockpitScreen` lays out the Home page (see below). `CoPlayTheme` + `CoPlayTokens` own appearance and style.
- `CarPlayHostActivity` owns the foreground session and window lifecycle. `QuickControlSheet` renders the six actions from host callbacks. `CarPlayBackgroundSession` hands a running session between hosts.
- `EcarxClusterSession` owns the retained cluster window and one-second update tick. `EcarxClusterPresentation` hosts the texture and `ClusterGuidanceStripView`. `ClusterGuidanceStrip` renders the `CarPlayGlance` snapshot and uses `GlanceText` for distance and duration. Keep route state in its existing owner.
- `CoPlayUpdates` owns update checks, downloads, verification and installation for the Activity lifetime. `CoPlayDiagnosticReport` builds the report with the application context.

## Home screen composition

The Home page is **Kotlin View Composition + Custom Views + Design Tokens**. No XML, no ViewBinding,
no ConstraintLayout (on API 28 its solver recursed on the nested cards and froze the host — commit
`72e6f624`).

- `ui/tokens/CoPlayTokens.kt` is the single source of style: colour, typography, spacing, radius,
  elevation, border, icon, component size and touch-target tokens. Components must not carry literal
  colours, radii, sizes or font sizes; a token edit has to change every component.
- `CoPlayTheme` resolves the shared palette and persists appearance changes. The existing host
  appearance lifecycle rebuilds the view tree, restores focus and binds the current snapshots.
- `HomeCockpitScreen` owns the measured viewport, column proportions and row heights.
  `HomeHeader`, `ConnectionCard`, `NavigationCard`, `MediaCard`, `QuickActionBar` and
  `VehicleCard` own their contents. Pass callbacks when constructing the screen. The activity
  connects them to existing actions and state sources.
- The dark and light concept previews govern visual proportions. Keep the four shortcuts between
  the navigation/media row and vehicle readings. Leave the OEM bars to the system.
- `HomeKit` supplies native layout and control primitives. `CoPlayArtwork` applies the themed
  edge light, tiled grain and pre-rendered contact shadows within the bounds of each control.
  The mountain panorama fills the app header. The SUV and its studio lighting share the lower
  right of the connection introduction, above the actions.
  The navigation card gives the illustrated route marker its own column during guidance and gives
  that space to directions in compact or large-text layouts. The lane band collapses when no
  displayed lane has a direction. The turn, road and trip details still render. The media card falls
  back to the themed music illustration when artwork is unavailable. View ids live in `res/values/ids.xml`.
- Measure against the space left below the header. In the wide 944 and 1080 layouts the two columns
  finish together, with four vehicle metrics in one row. Preserve the compact stacked layout for
  narrower screens and the driver's font setting and touch targets at both dashboard heights.
- Business state stays in its existing owners (`CarPlayGlance`, `CarPlayMediaSession`,
  `HomeVehicleTelemetry`, `SessionController`). Components render state; they never fabricate it.
- Verify with `CoPlayUiScreenshotsTest` (1920×944 and 1920×1080, both appearances). Add new strings to
  the default, Simplified Chinese and Traditional Chinese directories.

## Settings

`SettingsInformationArchitecture.primaryCategories` defines the six rail destinations. A setting appears in one category based on the driver's goal. Advanced display, transport and recovery controls belong in the engineering lab off System & about. Keep headings brief and explanation next to the action that needs it.

- Use `SettingsSection` and its category assignment for a settings card. Update `SettingsLayoutPolicyTest.everySettingsSectionHasExactlyOneDestination` and relevant UI assertions when assignments change.
- Use an inline selector for two or three options. Use named dp dimensions for control heights and gaps, and keep controls reachable when the OEM dock reduces the window height.
- After saving a setting that needs a new connection, call `markReconnectNeeded()`. Reconnect a live session only after the driver's explicit confirmation.
- Add settings strings to the default, Simplified Chinese and Traditional Chinese resource directories. `SettingsTranslationsTest` checks key coverage.
- Verify layout using the 1920×1080 landscape screenshot test in both appearances. Confirm all six rail destinations fit above the target device's dock.

## Preference files

`PreferenceFiles` names the four credential-encrypted files for settings, identity, runtime state and diagnostics. Keep the device-encrypted `coplay_boot` file limited to the auto-start boolean. The backup codec transfers only allowlisted typed settings and never reads the identity store. Old DiPlay settings arrive through backup import.
