# AGENTS.md

Instructions for coding agents that work on CoPlay.

## Vehicle scope

Production targets Android 9 / API 28, ECARX 753 / Qualcomm 820A, with the vehicle platform signature. Ship ARM64 (`arm64-v8a`) by default; the in-app updater downloads it. ARMv7 (`armeabi-v7a`) and x86_64 (emulator) are opt-in: build and test explicitly with `-PcoplayAbis=arm64-v8a,armeabi-v7a,x86_64` or `scripts/check_rust_android_native.sh armeabi-v7a x86_64`. Other Android releases are for debugging. Runtime, permission setup and recovery must not depend on ADB. Follow [the permission checklist](docs/ADB_AND_PLATFORM_PERMISSIONS.zh-CN.md) and issue #21. [Platform notes](docs/ECARX_753_PLATFORM_NOTES.zh-CN.md) record vendor interfaces, firmware behavior and car verification; register new interfaces, property ids or broadcasts there before use. Keep the bench device and head unit in fixed landscape; never flip the screen or test rotation ([details](docs/TESTING.md)).

## Checks

Use mise for pinned JDK 21 LTS, Rust, Node, Android SDK/NDK, CMake, Python, ast-grep and detekt. At the repository root, `mise run setup` installs tools and Android packages, `mise run build` builds the ARM64 debug APK, and `mise run test` runs Python tooling, Rust and Android JVM suites. Use `mise run gradle <tasks/options>` for Gradle and `mise exec -- <command>` for other tools; see [tasks](docs/BUILD.md#mise-tasks). Sandboxes must allow [mise paths outside the checkout](docs/BUILD.md#mise-paths-outside-the-workspace). Match validation to the change:

- Documentation, comments, credits and translation/string-only edits without behavior, layout, resource key/placeholder or build changes need only `git diff --check` and review of content, references, locales and escaping. Do not run Gradle tests, lint, APK builds or native compilation; leave full checks to CI. Do not delay requested commits/pushes for full local checks.
- For code, behavior or build changes, run relevant local checks; run the full suite only for concrete integration risk, CI failure investigation or user requests.
- If the user says to stop local checks or leave validation to CI, stop the checks and do not restart them unless asked. Report pending CI honestly; do not imply that uncompleted checks passed.

The full CI command from `.github/workflows/android.yml` is a reference, not a requirement for every delivery:

```sh
mise run gradle :shared:testDebugUnitTest :mobile:testDebugUnitTest \
  :mobile:lintDebug :maphost:lintDebug :shared:lintDebug \
  :mobile:assembleDebug :maphost:assembleDebug
```

mise exports `ANDROID_HOME` and `ANDROID_NDK_HOME`. If using `local.properties`, keep `sdk.dir` pointed at the same SDK as `mise where android-sdk`.

Run `mise run architecture` for Rust/Kotlin ownership changes; it runs the required CI rule fixtures and source scan. Findings name the owner and repair; see [architecture rules](docs/ARCHITECTURE.zh-CN.md#可执行的架构规则).

## Task guides

Before editing, read the affected owner's and callers' guides; required guides are not loaded automatically. Read both sides of cross-owner changes. Start with the task row, then follow headings and cross-links; skip unrelated guides.

| Task | Required guide |
| --- | --- |
| Connection lifecycle/recovery, Bluetooth/hotspot, USB/VPN, wired handshake, dashboard content | [Session and transport](docs/agent-guides/SESSION_AND_TRANSPORT.md) |
| Audio/video, codecs, microphone/echo, focus, NowPlaying/artwork/auto-play, shared outputs | [Media](docs/agent-guides/MEDIA.md) |
| RTSP/bplist, pairing/crypto, iAP2, AirPlay/SETUP, timing/screen framing, MQTT | [Protocols](docs/agent-guides/PROTOCOLS.md) |
| HUD/DIM, navigation/lanes, location/EV/speed, identification, HID/touch/wheel keys | [Vehicle](docs/agent-guides/VEHICLE.md) |
| Host views, settings composition/categories, controls, translations or layout | [UI and settings](docs/agent-guides/UI_AND_SETTINGS.md) |

Use current checkout files and the acceptance matrix below. Parent-workspace handoffs, old branches and dated reports are historical evidence, not task gates. Locate moved files with `rg --files` or symbol search.

Keep this entry below 8 KiB. Put detailed contracts in their owning guide and keep this index current; do not append implementation history here.

## Source ownership

See [architecture notes](docs/ARCHITECTURE.zh-CN.md) for layout and ownership. The Rust core migration merged in PR #97; old branches and closed issue #96 are history, not migration tasks. Rust owns protocols, session state, media queues and scheduling, recovery, codec/route decisions, navigation state, vehicle-data conversion and input protocols. Kotlin remains the Android host and platform adapter: UI, lifecycle, permissions, focus requests, Bluetooth/hotspot, USB/VPN, storage and vehicle SDK calls. Platform adapters report events/capabilities and execute core requests; they do not keep a second copy of core state.

The linked ownership guides describe production boundaries. Change one coherent owner and its callers/tests at a time; preserve Android 9 calibration, routing and recovery behavior, and update these rules when ownership changes. Reuse existing Rust media code. Before importing protocol code, compare the relevant [LIVI Rust crates](https://github.com/f-io/LIVI/tree/main/native/crates) and test vectors against our wire behavior; record the source revision, preserve required attribution, and check API 28 and all supported ABIs. Do not import its complete application/runtime merely to reuse a protocol module.

Track current acceptance and remaining work in [the acceptance matrix](docs/RUST_CORE_REMAINING.zh-CN.md), with links to supporting issues/PRs. Closed issues #96/#98/#99 preserve history; their closure does not establish every device/car acceptance item.

Keep shared-only internal-owner contracts in `shared/src/testCoreInternal/kotlin`, included by shared JVM/androidTest source sets only. General `testCore` references and `testCoreShadows` remain available to mobile tests; do not make production internal APIs public to compile fixtures in unrelated modules.

License work targets this repository and its actual dependencies while retaining existing functionality and locally written UI. Follow [the component notices](docs/THIRD_PARTY_NOTICES.md) and the explicit [scoped commercial source option](docs/licenses/CoPlay-Commercial.txt). Before any upstream import (including LIVI code or vectors), check its terms against the intended distribution; protocol comparison is not permission to copy. Preserve attribution for inherited, extracted and translated code. Do not extend a commercial SPDX option to other files without source and rights evidence, or describe the whole application as cleared because its package dependencies are permissively licensed.

Migrated production core facades require native, including protocols, pairing, NTP, session state, media queues/clocks/DSP, navigation/HUD and vehicle conversion. Keep independent Kotlin test references and an explicit required-core load failure at startup. Bouncy Castle and Concentus are test-only; hardware/SDK capability fallbacks have separate platform requirements. Source implementation and necessary compilation do not establish combined device acceptance.

Rust sources live under `native/src/`: `protocols` (wire codecs/crypto/pairing/timing), `session` (lifecycle/recovery/deadlines/subscriptions), `media/audio` and `media/video` (media owners), `vehicle` (HID/vehicle/navigation/location), `platform` (JVM/NDK/shared stream lifetime), and `transport` (USBMUX/Lockdown/NCM). `lib.rs` only assembles these six namespaces. Within the current crate, keep private JNI beside its owner until that owner's split begins; then move JNI to the matching domain module under `native/src/platform/`, out of business files. Follow the [portability invariants](docs/ARCHITECTURE.zh-CN.md#rust-核心可移植性不变量). Do not add root compatibility re-exports, `#[path]` aliases, a catch-all utilities layer or split private state merely to relocate FFI. Preserve target-specific behavior, JNI/C ABI and public/private boundaries when moving code.
