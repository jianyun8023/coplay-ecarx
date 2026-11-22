# CoPlayActivity C2 Refactor — Status

Goal: split the 6105-line `CoPlayActivity` God Activity into a Clean-lite layered architecture
(Coordinator + Controller/ViewState + UseCase + Port/Adapter + Strategy registry + StateMachine),
guarded by golden screenshots + pure-logic unit tests, verified per phase, on `coplay`.

## Result: `CoPlayActivity` 6105 -> 654 lines (~ -89%)

## Layers / files created
- Port/Adapter: `port/SettingsRepository.kt`, `adapter/AirPlaySettingsRepository.kt`,
  `port/CarPlaySessionGateway.kt`, `adapter/CarPlaySessionAdapter.kt`, `app/AppServices.kt`.
- UI kit base: `CoPlayViewBuilders.kt` (internal, reusable palette/dp/card/row/label/button/toggle…),
  `ui/overlay/OverlaySliderRow.kt`.
- Feature renderers/controllers (CoPlayActivity extensions, same package):
  `HomePageRenderer`, `SettingsSections`, `SettingsPageController`, `SettingsWidgetsController`,
  `WheelKeyController`, `ConnectionSetupController`, `DisplaySettingsController`, `SessionController`,
  `DiagnosticsController`, `AboutUpdateController`, `AppearanceController`, `OverlayController`,
  `InputController`, `PageShellRenderer`, `ui/home/HomeVehicleController`.
- State owners (ViewState): `HomeViewState`, `SettingsViewState`, `SessionViewState`,
  `AppearanceState`, `OverlayState`, `SetupState`, `WindowKeyLearning`.
- Pure policy / state machine (Strategy/StateMachine): `SettingsReadiness` (+`SettingsStateTest`),
  `CoPlayBackPolicy` (+`CoPlayBackPolicyTest`), `SettingsCategoryPresentation`
  (+`SettingsCategoryPresentationTest`), `CoPlayFormatters`, `DiagnosticsReportFormatter` (+tests).

## Safety net
- Golden screenshots (`CoPlayUiScreenshotsTest`: all SettingsCategory dark+light, home, picture,
  quick-control, setup).
- Pure unit tests: SettingsReadiness, CoPlayBackPolicy, SettingsCategoryPresentation, formatters,
  diagnostics formatter.
- Test fixture stability: paused-frame fixture for Activity-opening Robolectric tests
  (ChooseIphoneBluetoothDialogTest, ExternalIntentExtrasTest, night mode), sandbox-only animation
  guards (indeterminate ProgressBar / AudioEqualizer) that never change on-device animation.

## Device verification (1920x1080, density 160, landscape)
- Settings page renders correctly (rail, connection settings, readiness) — `device/settings-landscape.png`.
- Home launch auto-shows `carplay-starting` (no iPhone attached) — `device/home-landscape.png`.
  (Installed build; a fresh release rebuild+install for this exact commit is a separate step.)

## Known remaining
- Night mode: 3 window-visibility assertions on `carplay_night_time_note.isShown` pending (assertions
  kept; need bounded layout flush, not weakened).
- Full `:common:testDebugUnitTest` still blocked by cross-class frame/coroutine leaks in the
  Robolectric/JDK25 environment (a few Activity-opening tests leak frame callbacks into later tests);
  classes pass individually. Merged watchdog captures evidence but its own process-group kill needs a
  safe (baseline-daemon-excluding) fix.
- Further ViewState/navigation split (`page`/`settingsCategory`) and full Coordinator wiring is follow-up.

## Verify
```
./gradlew :common:testDebugUnitTest --tests "run.jianyun.coplay.CoPlayUiScreenshotsTest" \
  --tests "run.jianyun.coplay.*PolicyTest" --tests "run.jianyun.coplay.SettingsCategoryPresentationTest"
scripts/test-watchdog.sh :common:testDebugUnitTest   # bounded full run + evidence on stall
```
