# Host UI and settings rules

These rules apply with [AGENTS.md](../../AGENTS.md). For recovery and reconnect execution, see [Session and transport](SESSION_AND_TRANSPORT.md#host-recovery).

## Ownership

- `CoPlayActivity` coordinates the settings screen, Android permissions, update and backup flows. `HomePane` lays out the connection and auxiliary action cards. `CoPlayPalette` provides semantic colors for the app and host controls.
- `CarPlayHostActivity` owns the foreground session and window lifecycle. `QuickControlSheet` renders the six actions from host callbacks. `CarPlayBackgroundSession` hands a running session between hosts.
- `EcarxClusterSession` owns the retained cluster window and one-second update tick. `EcarxClusterPresentation` hosts the texture and `ClusterGuidanceStripView`. `ClusterGuidanceStrip` renders the `CarPlayGlance` snapshot and uses `GlanceText` for distance and duration. Keep route state in its existing owner.
- `CoPlayUpdates` owns update checks, downloads, verification and installation for the Activity lifetime. `CoPlayDiagnosticReport` builds the report with the application context.

## Settings

`SettingsInformationArchitecture.primaryCategories` defines the six rail destinations. A setting appears in one category based on the driver's goal. Advanced display, transport and recovery controls belong in the engineering lab off System & about. Keep headings brief and explanation next to the action that needs it.

- Use `SettingsSection` and its category assignment for a settings card. Update `SettingsLayoutPolicyTest.everySettingsSectionHasExactlyOneDestination` and relevant UI assertions when assignments change.
- Use an inline selector for two or three options. Use named dp dimensions for control heights and gaps, and keep controls reachable when the OEM dock reduces the window height.
- After saving a setting that needs a new connection, call `markReconnectNeeded()`. Reconnect a live session only after the driver's explicit confirmation.
- Add settings strings to the default, Simplified Chinese and Traditional Chinese resource directories. `SettingsTranslationsTest` checks key coverage.
- Verify layout using the 1920×1080 landscape screenshot test in both appearances. Confirm all six rail destinations fit above the target device's dock.

## Preference files

`PreferenceFiles` names the four credential-encrypted files for settings, identity, runtime state and diagnostics. Keep the device-encrypted `coplay_boot` file limited to the auto-start boolean. The backup codec transfers only allowlisted typed settings and never reads the identity store. Old DiPlay settings arrive through backup import.
