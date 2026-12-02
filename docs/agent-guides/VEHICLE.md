# Vehicle and navigation ownership

Read for HUD/DIM, route guidance/lanes, location/EV/speed reports, identification, HID/touch or wheel keys. For dashboard session content also read [Session and transport](SESSION_AND_TRANSPORT.md#dashboard-content-lifetimes); for NowPlaying and MediaCenter read [Media](MEDIA.md#nowplaying-artwork-and-auto-play). Register vendor interfaces and real-car evidence in the [platform notes](../ECARX_753_PLATFORM_NOTES.zh-CN.md).

These rules are part of [AGENTS.md](../../AGENTS.md). Apply its global ownership and validation rules as well. Paths in code spans are relative to the repository root.

For core/platform changes, follow the [Rust core portability invariants](../architecture/rust-core.md#rust-核心可移植性不变量) and run `mise run portability` from the repository root.

Vehicle owners live in `native/core/src/vehicle/` (`carplay-core`); JNI adapters live in `native/android/src/platform/vehicle/` (`carplay-android`) and consume `carplay_core` contracts. SDK calls remain in Kotlin; core has no platform dependency.

## HUD and route guidance

- Rust `vehicle::hud` owns DIM presentation intent, retry phases, lane cache/selection, applied publication snapshots, refresh and cleanup plans. Kotlin retains DIM objects/callbacks, successful-call commits and persistent settings. Persist release responsibility before opening; clear it only after an accepted hide. Preserve SDK call order and partial-publication cleanup. The process singleton owns its native state; temporary owners serialize use with close. Lane prefetch remains bounded to 32 entries while protecting the selected index.

- Rust `vehicle::route_guidance::lane_update` owns complete 0x5204 lane parsing through the shared Rust iAP2 body parser. Kotlin only assembles immutable lane DTOs. Preserve first outer/inner scalar fields, all known duplicate-field widths, stable lane-index sorting, wire angle order, ±1000 unknown-angle omission and empty-body-only clear semantics.

- Rust `vehicle::route_guidance` owns navigation TLV parsing, maneuver cache, expiry, clearing and ETA state behind `RouteGuidanceState`. Its Glance and ECARX output owners are process singletons; temporary owners close their handles, serialized with queries. Kotlin supplies clocks and live-session state, and retains SDK providers, subscriptions, frame wrapping and platform outputs. Keep the maneuver DTO R8 constructor rules; The navigation facade requires native; the independent Kotlin algorithm is test-only.

- The default-off **AMap lane assistance** switch is in the ECARX settings under **Engineering lab → Display (experimental)**. An active CarPlay session with an active AMap route and no native lane event for that route can sample stream 110 up to five times per second, including after the main window closes. The decoder's texture timestamp identifies each sampled buffer. Rust [lane-vision](../../native/lane-vision/README.md) recognizes lanes, and HUD requires two distinct matching samples before publication. Confirmed lanes use the parsed `0x5204` lane fields and the same HUD publication plan. Route changes and the end of capture invalidate pending samples. A missing result clears visual lanes, and native 0x5204 output takes priority. [Lane guidance decision](../decisions/connection.zh-CN.md#视觉车道使用-0x5204-的车道字段)

- The Rust lane-vision core determines source eligibility and the frame deadline. Android uses that deadline on the capture clock to skip stale frames and schedule the expiry callback. The capture thread converts the acquired RGBA plane into an owned Rust grayscale frame. The Android adapter selects ARM64 NEON when available and otherwise uses scalar CPU conversion. The navigation worker lends the frame to the HUD core and releases it after execution or when the job is discarded.

- The default-off **Cluster lane recognition preview** option in **Engineering lab → Display (experimental)** draws the recognized crop and per-lane arrows in the cluster map's right-side gap, above the arrival strip and left of the menu. The preview follows the same two-frame confirmation and expiry independently of whether OEM DIM accepts lane publication. Hiding the cluster map or using full-screen mirroring hides the preview.

## Vehicle conversion and reporting

- `EcarxVehicleSignalProbe` decodes VHAL door bytes and publishes the door position and nullable
  open state. It publishes usage mode independently and retains raw values for diagnostics.
  An unavailable reading clears that signal in both the Home card and the music-pause policy.
  The first reading after recovery establishes the new baseline for edge-triggered actions.

- Rust `vehicle::{vehicle_status, identification, vehicle_speed}` encode EV status, IdentificationInformation groups 20/21 and PASCD layout/checksum. Identification names use the existing platform string codec; PASCD numbers use the existing platform Formatter, including rounding, signed zero and non-finite spelling. Kotlin retains SDK queries, capability gates and subscriptions. PASCD production speed is fed by `EcarxVehicleSpeedSource` from ECARX `ISensor` 1048832 (m/s) and VHAL `GEAR_SELECTION`; real-car subscription paths have been observed; dynamic PASCD output and actual service-disconnect recovery remain unverified (see `docs/benchmarks/vehicle-speed-2026-11-14.md`).

- Rust `session::report_subscription` owns location/EV reporting subscriptions and deadlines; `vehicle::location` owns NMEA conversion. Location commits its one-second attempt before provider/send; EV commits its thirty-second deadline after successful send. Kotlin retains Calendar/Formatter and provider/transport actions, including their original failure ordering.

## HID, touch and wheel keys

- Rust `vehicle::hid` encodes reports/descriptors (including the media/telephony key press(index)-then-release(0) byte pair), `touch_slots` owns pointer-to-slot state, and `cluster_arrow`, `lane_icon`, `day_night` own pure OEM conversion tables. Kotlin retains Android input, display dimensions, HID UID/metadata and head-unit adapters. Serialize touch report/use/close at the facade; a late report on a closed owner returns no report and Session returns false. An unhighlighted lane may still derive its direction from the raw highlight angle when its angles are empty. Other vehicle conversions require actual production callers before adding new adapters.

Rust `vehicle::wheel_keys` owns WheelKeyPresses disposition/commit rules and WheelSiriKey timing state. Each consumer retains independent opaque values; Kotlin owns the Any-key map with its existing equality, null-key handling and callback execution. Keep absent, recorded PASS and recorded consumption distinct. Remove on UP before querying its disposition; call decide only for an unrecorded first DOWN and commit only after it returns normally, preserving its original Action and reentrant outer-write order. No global key registry, lossy hash identity, timeout or implicit session reset. Single/double Siri calls share one nullable timestamp per instance: rejected single presses refresh it, confirmed doubles clear it, 400 ms single and inclusive 180 ms/configured maximum double boundaries preserve wrapping Long subtraction. Invalid maximum intervals throw before state mutation. Kotlin retains time reads, KeyEvent/settings/session references and Handler; Host/service pending decisions, the 1500 ms release window and VoiceKeyPair remain outside this batch.
