# Build CoPlay

Use this procedure to build the CoPlay app for an Android head unit.
Run the commands from the repository root, where `gradlew` and `settings.gradle.kts` are located.

> Platform signing, `.env`, the car-test APK and MFi identity are specific to this port and live in the
> repository-root [`BUILD.md`](../BUILD.md). This page owns the general toolchain, mise tasks and CI.

## Select the application

Build `:app` for the Android head unit. Debug APKs are written to
`app/build/outputs/apk/debug/CoPlay-v<versionCode>-<abi>-debug.apk`.
The default build produces an ARM64 (`arm64-v8a`) APK for the production target.
Use `-PcoplayAbis=arm64-v8a,armeabi-v7a,x86_64` to add ARMv7 and x86_64. Each APK contains one ABI.

The app owns the Android UI and depends on `:shared` for the platform adapters and the Rust workspace in `native/`.
Its default member `native/core` is `carplay-core` (rlib). The Android crate `native/android` depends on core
and produces the app's `libcarplay_media.so`.

## Prepare the build environment

Install mise 2026.10.8 or newer, then run `mise trust` and `mise run setup` from the repository root. The project pins JDK 21, Rust, Android command-line tools, CMake, ast-grep, detekt, actionlint and ShellCheck in [mise.toml](../mise.toml). SDK platform, Build-Tools and NDK package versions live there too. `mise run setup` installs the tools and Android build packages; on first use, sdkmanager prompts for any required SDK licenses.

To reuse an existing SDK that already contains `cmdline-tools/17.0`, run `mise link android-sdk@17.0 /absolute/path/to/android-sdk` before `mise install`. The plugin exports `ANDROID_HOME` for the selected SDK. Use `mise exec --` for individual commands if shell activation is disabled.

The project also exports `ANDROID_NDK_HOME` and keeps mise's tool paths ahead of system paths,
so child scripts use the same pinned versions. Put machine-specific overrides in the ignored
`mise.local.toml`. Signing and authentication values in `.env` remain inputs to Gradle;
mise does not load that file into unrelated tasks.

### Mise tasks

Run `mise tasks` to list tasks. These commands work without shell activation; additional arguments
are passed to the task's command, for example `mise run gradle :shared:testDebugUnitTest --tests 'package.ClassName'`.

| Command | Purpose |
| --- | --- |
| `mise run setup` | Install pinned tools, SDK and NDK |
| `mise run sdk` / `mise run ndk` | Install missing Android packages only |
| `mise run build` | Verify native inputs and build the ARM64 debug APK |
| `mise run build:release` | Verify native inputs, lint and assemble the release APK using your signing inputs |
| `mise run build:source` | Verify native inputs, check tracked source, run JVM tests and Debug lint for app and shared, then build the Debug APK |
| `mise run build:check` | Verify native inputs and production dependencies, run lint, build debug APKs and check Release R8 |
| `mise run native` / `mise run native:prebuilt` | Build and verify Rust ARM64 / verify checked-in C JNI libraries |
| `mise run native:all` | Install extra Rust targets and verify all three ABIs (opt-in) |
| `mise run test` | Run repository tooling, native Rust and JVM suites sequentially |
| `mise run test:tooling` / `test:rust` / `test:android` | Run one suite |
| `mise run test:core` | Test only core, including contracts and doctests, without SDK/NDK |
| `mise run test:platform-smoke` | Test the independent non-Android adapter in `native/platform-smoke` |
| `mise run test:watchdog <Gradle tasks/options>` | Run selected tests with timeout diagnostics |
| `mise run collect:logcat --output <path>` | Collect Android logcat with reconnect and capture status; optional `--duration` seconds / `--max-bytes` body limit |
| `mise run test:pair-vectors` | Verify independent pairing fixtures without rewriting files |
| `mise run generate:pair-vectors [directory]` | Explicitly regenerate independent pairing fixtures |
| `mise run architecture` / `detekt` / `lint:rust` / `lint:android` | Run one static check |
| `mise run portability` | Check core source, Rust platform API references and the all-features Cargo dependency graph |
| `mise run hermes` | Run host-side [repository governance checks](../tools/hermes/README.md) |
| `mise run hermes:audit [task ...]` | Collect checks, per-task exit status, duration and logs; continue after failures |
| `mise run quality:detekt-typed` | Report type-aware Kotlin findings for all production variants using Gradle compiler inputs |
| `mise run check:detekt-typed` | Enforce the selected type-aware Detekt rules in Debug and Release |
| `mise run quality:baseline-audit` | Compare unchanged app/shared baselines with unfiltered Debug/Release Lint evidence |
| `mise run quality:diff <before.json> <after.json> <out.json>` | Compare compatible complete Hermes finding reports |
| `mise run check:jni` | Verify compiled Debug/Release JVM descriptors for Rust exports and native lookups |
| `mise run check:jni-r8` | Verify native callback classes and members in the optimized app Release DEX |
| `mise run release:preflight <tag> <directory>` | Verify prepared release APKs, update manifest, attachments and SHA256SUMS without publishing |
| `mise run lint` | Run all static checks sequentially |
| `mise run coverage` | Generate shared/app Kover XML and HTML reports |
| `mise run check:policy` | Run workflow, public source and license scope checks used by CI |
| `mise run check:public` | Check tracked source for credential containers |
| `mise run check:ci` / `check:licenses` | Validate workflows, governance fixtures and pairing vectors, or compare commercial scope paths and SPDX headers |
| `mise run check:android-deps` | Verify production classpaths, app runtime dependency locks and the runtime notice |
| `mise run check:apk <debug\|public> <abi> <apk>` | Verify packaged ABI and ELF, plus credentials and license assets for public APKs |
| `mise run quality:lint-report` | Summarize Debug and Release lint XML for app and shared, including missing reports |
| `mise run check` | Run the full local checks and Android packaging checks |
| `mise run gradle <tasks/options>` | Prepare the SDK and run the Gradle Wrapper |

`gradle` does not build Android native inputs automatically: run `native` before custom packaging
commands. `build`, `build:release`, `build:source`, `build:check` and `lint:android` include that dependency.
Extra arguments to these tasks go to Gradle, not their dependencies. For a multi-ABI build, run
`native:all` first, then `mise run gradle :app:assembleDebug -PcoplayAbis=arm64-v8a,armeabi-v7a,x86_64`.
Gradle itself stays on the checked-in Wrapper; Android Studio and the host C/C++ compiler are system prerequisites.

CI installs only each job's required tools with `jdx/mise-action` and calls these same tasks.
`MISE_TASK_RUN_AUTO_INSTALL=false` prevents a task from installing unrelated tools in a split job.
The Android packaging job uses `--skip-deps build:check` only after preparing the SDK and downloading
verified native artifacts; Release similarly uses `--skip-deps build:release` after its native step.
For local builds, use the commands in the table with their dependencies enabled.

Tool upgrades are explicit edits to `mise.toml`, followed by `mise install` and the affected checks.
Keep Rust/NDK version assertions in `scripts/check_rust_android_native.sh` and the Gradle SDK settings
aligned when changing those build contracts. Version pins do not freeze Android's rolling `platform-tools` package.

### Mise paths outside the workspace

mise keeps the toolchain and its state outside the checkout, so an agent or build sandbox that
allows only the workspace cannot run `mise`, Gradle or the JVM suites. Allow these paths:

| Path | Why |
| --- | --- |
| `~/.local/share/mise` | Android SDK/NDK, JDK and Rust installs |
| `~/.local/state/mise` | `trusted-configs` links; a new git worktree cannot be trusted without it |
| `~/Library/Caches/mise` on macOS, `~/.cache/mise` on Linux | download and build cache |
| `~/.cache/uv`, `~/Library/Caches/uv` | cache used only by an ad hoc `uv` cache |
| `~/.kotlin` | Kotlin compile-daemon state |
| `~/.gradle`, `~/.m2`, `~/.cargo`, `~/.rustup`, `~/.android` | Gradle, Maven, cargo, rustup and adb state |

A nested agent sandbox needs the same roots; Codex, for example, takes them in
`[sandbox_workspace_write] writable_roots` and also needs `network_access = true`, because the
Gradle wrapper's cross-process file lock uses a local socket. `mise trust` writes outside the
workspace too, so a fresh worktree fails with `error parsing config file: <path>/mise.toml`
until `~/.local/state/mise` is writable.

### Host prerequisites

The production head unit runs Android 9 (API 28), the minimum supported by the main APK. The shared library retains API 24 for isolated adapter regression tests. Newer Android versions can be used to test the main app. Build prerequisites:

- JDK 21.
- Android SDK Platform 37 (`platforms;android-37.0`).
- Android SDK Build-Tools 36.0.0.
- Android SDK Platform-Tools.
- Rust 1.97.1 for core unit tests, JVM JNI tests, and cross-compiling the Android native library.
- Android NDK 28.2.13676358 to build the Rust library packaged by `shared` and the main app.
- CMake and a host C/C++ build toolchain for bundled libopus and host JNI tests.
- The pinned host Rust toolchain runs Hermes artifact provenance checks and Gradle JNI staging.

Use the Gradle wrapper included in this repository.
The first build needs an internet connection to download dependencies.
ECARX adapters resolve the head unit's interfaces through reflection and dynamic proxies.
No ECARX compilation JAR, private Maven repository or vendor SDK download is needed for builds or tests.
The unused recovered GKUI Policy declaration module has been removed.
The test fixtures cannot catch a misspelled vendor method. To check the adapters' method names and signatures against a head-unit AdaptAPI JAR you keep outside the repository, add `-PecarxAdaptapiJar=<path>` to `:shared:testDebugUnitTest`. Without it, `EcarxAdaptapiAbiTest` is skipped.
See [the SDK context](ECARX_SDK_CONTEXT.zh-CN.md) for the runtime contract and remaining provenance limits.

1. Open the repository root in Android Studio.
2. Run `mise run ndk` to install the Android components, then select the SDK directory printed by `mise where android-sdk`.
3. Set **Gradle JDK** to the directory printed by `mise exec -- printenv JAVA_HOME`.
4. Wait for Gradle sync to finish.

If the root `local.properties` specifies `sdk.dir`, point it at the same SDK as mise. For example:

```properties
sdk.dir=/absolute/path/to/Android/sdk
```

Keep `local.properties` outside Git.
Check the Java version before the build:

```sh
mise exec -- java -version
```

The output must identify Java 21.
On Windows, use `mise exec -- gradlew.bat` in place of `mise run gradle` in the commands below.
The native Android build scripts use Linux/macOS NDK host directories. For Windows Gradle builds,
use the matching ARM64 (or requested ABI) libraries and receipts from Android checks, or build them on Linux/macOS,
then select their directory with `COPLAY_JNI_LIBS_DIR` as described below.

### Prepare Rust Android inputs

Before building an APK or AAR, build and verify the current Rust sources for the default ARM64 ABI:

```sh
mise run native
```

`native/build.sh` explicitly builds `-p carplay-android --lib` from the workspace; the default core member alone does not produce JNI libraries. The verification script scans `native/android/src`, excluding `platform/transport/ncm_host_test.rs` from the Android contract.

The script retains `libcarplay_media.so` and a `provenance.json` receipt for each built ABI in
`.native/rust-android/`. It checks ELF architecture and shared-library type, the Java JNI
exports and `JNI_OnLoad`. To also build ARMv7/x86_64 (opt-in), run `mise run native:all`.
To build only selected ABIs, install the corresponding targets with `mise exec -- rustup target add`
and pass ABIs explicitly, for example `mise run native armeabi-v7a x86_64`.
With more than one ABI it also requires identical JNI export sets across them.
For ARM64, it also diffs the sorted `Java_*` and `JNI_OnLoad` export names against
[`tools/hermes/portability/android-jni-baseline.txt`](../tools/hermes/portability/android-jni-baseline.txt).
This baseline comes from the built Android library (607 Java exports plus `JNI_OnLoad`),
so the 13 host-only NCM test exports are excluded. Added or removed symbols fail the check;
intentional ABI changes require review before updating the baseline.
Gradle verifies these receipts before staging its generated JNI directory. It copies the existing
C prebuilts from `shared/src/main/jniLibs/`, but never packages the historical Rust libraries there.

Receipts bind the library bytes to the current `native/` workspace inputs (both members' sources/manifests,
`core/build.rs`, root `Cargo.lock` and toolchain configuration), build/verification scripts,
and Gradle staging script. They include per-file hashes
so a source mismatch names the first changed, added or removed path; a library-byte mismatch has
a separate error. The fingerprint does not require Git, so uncommitted edits and source archives
are checked too. Cargo output and common OS and editor cache files are excluded, but real
hidden inputs such as `.cargo/config.toml` remain included.

Missing ABIs or receipts, outdated receipt formats, changed sources and mismatched library bytes
stop packaging with a rebuild command. Run `mise run native` again; calling
`native/build.sh` alone does not produce verified receipts. A default ARM64 build requires the ARM64 receipt. For a multi-ABI package, every requested ABI must have a matching receipt. Receipts
detect accidental stale or mixed artifacts, not malicious forgery.

To use another output directory, set `COPLAY_JNI_LIBS_DIR` to the same absolute path for both
the native check script and Gradle. `mise run gradle clean` removes generated staging but preserves
`.native/` for revalidation. JVM-only tests build the host JNI library separately and do not
require Android native artifacts.

## Build the main app

For a source build without runtime authentication assets:

```sh
mise run build
```

Check that this file exists:

```text
app/build/outputs/apk/debug/CoPlay-v<versionCode>-arm64-v8a-debug.apk
```

The debug application ID is `run.jianyun.coplay.dev`.
The release application ID is `run.jianyun.coplay`.

The source APK contains no accessory identity unless you supply runtime authentication assets.
Standalone CarPlay needs these assets to connect to an iPhone.
Use the car-test procedure below for that purpose.
Tests generate synthetic identities at runtime.
Keep test private keys outside Git.

### Use Android Studio

1. Open **Run → Edit Configurations**.
2. Select an **Android App** configuration, or create one.
3. Set **Module** to `app`.
4. Select this configuration in the toolbar.
5. Select the Android device.
6. Click **Run** to install the main debug app.

To build an APK without installation, run `:app:assembleDebug` in the Android Studio terminal.
Select the APK from the `app` output directory.

## Check the source build

For standalone core tests, install only host Rust/CMake and provide a host C/C++ compiler:

```sh
mise install rust cmake
MISE_TASK_RUN_AUTO_INSTALL=false mise run test:core
```

This task has no SDK/NDK or Gradle dependency. Core owns bundled/static libopus and the sole
Speex build in [`native/core/build.rs`](../native/core/build.rs); the C sources and pairing
test vectors remain in the repository's shared directories. Run from a repository checkout.
To explicitly remove Android settings after mise has prepared the environment:

```sh
mise exec -- env -u ANDROID_HOME -u ANDROID_SDK_ROOT -u ANDROID_NDK_HOME -u ANDROID_NDK \
  -u NDK_HOME -u NDK_ROOT -u CMAKE_TOOLCHAIN_FILE -u CARGO_BUILD_TARGET \
  -u RUSTFLAGS -u CARGO_ENCODED_RUSTFLAGS -u OPUS_ANDROID_ABI -u OPUS_ANDROID_PLATFORM \
  cargo test --locked --manifest-path native/Cargo.toml -p carplay-core
```

The workspace defaults to core. Use `mise run test:rust` or the following command to also run
the Android adapter's host unit tests, including Linux NCM/receiver tests, plus contracts and doctests.
Both enable `nav-vision/image-io`, so the nav-vision CLI and its `roi` test target are built
(the `roi` cases themselves stay ignored without external frames):

```sh
mise exec -- cargo test --locked --manifest-path native/Cargo.toml --workspace --features nav-vision/image-io
```

macOS tests do not execute Linux-only cases; host tests do not establish Android-only vpipe acceptance.
The independent adapter task uses `native/platform-smoke/Cargo.toml`, a separate workspace excluded
from the production workspace; `cargo test --workspace` does not include it. See the
[acceptance matrix](RUST_CORE_REMAINING.zh-CN.md) for validation boundaries.

Run both Rust packages' tests, then the Android/JVM tests, lint checks, and main debug build:

```sh
mise run test
mise run build:check
```

Check that Gradle reports `BUILD SUCCESSFUL`.
JVM test tasks build and load the host Rust JNI library with `cargo build --locked -p carplay-android --lib`
from `native/`, using `build/native-core-tests` as the target directory. From the repository root,
`mise run test:rust` runs the Rust tests for `carplay-core`, `carplay-android` and `nav-vision`
with `nav-vision/image-io` enabled. Prepare the current Android native inputs
as described above before running tasks that package an APK/AAR. To run the repository tooling suite
without installing the Android toolchain (also works from a source archive):

```sh
mise install rust ast-grep
MISE_TASK_RUN_AUTO_INSTALL=false mise run test:tooling
```

The Android checks, release, and source-only workflows build and verify the ARM64 ABI artifact
and use the same Gradle staging path. The Android checks workflow retains the freshly built
libraries and receipts as an Actions artifact; it and the release workflow select their artifact
directory through `COPLAY_JNI_LIBS_DIR`. The source-only workflow uses `.native/rust-android/`.
None of these workflows overwrites the checked-in Rust libraries or depends on byte-for-byte
equality with them.
The first JVM or shared device test build downloads the [pinned Concentus sources](../shared/src/testCore/java/org/concentus/README.md) from GitHub. Gradle verifies the ZIP checksum and builds a test-only JAR.
Shared-only contracts that access internal core owners live in `shared/src/testCoreInternal/kotlin`
and are included only in shared JVM/Android tests. App tests reuse the general test references and
real-host JNI shadows without compiling those internal contracts.
For the complete CI procedure, see [the Android workflow](../.github/workflows/android.yml).
That workflow checks and builds `:app`, and its full suite runs Release R8 optimization. Current device acceptance is recorded in
the [acceptance matrix](RUST_CORE_REMAINING.zh-CN.md), separately from CI results.

## Build a standalone car-test APK

Prepare an external directory with these runtime authentication files:

```text
runtime-assets/
└── offline-mfi/
    ├── identity.pk8
    └── certificate.p7b
```

Use only the intended runtime files in this directory.
Keep the directory and its private key outside Git.
The build rejects unexpected credential containers in APK assets.

1. Set `COPLAY_AUTH_ASSETS_DIR` to the absolute directory path.
2. Run the standalone debug task.

```sh
COPLAY_AUTH_ASSETS_DIR=/absolute/path/to/runtime-assets mise run gradle :app:assembleStandaloneDebug
```

The task stops if either required file is absent or empty.
Its ARM64 APK output is `app/build/outputs/apk/debug/CoPlay-v<versionCode>-arm64-v8a-debug.apk`.
ARMv7 and x86_64 splits are built only when requested with `-PcoplayAbis=arm64-v8a,armeabi-v7a,x86_64`.
Check both files in the APK against your selected local inputs:

- `assets/offline-mfi/identity.pk8`.
- `assets/offline-mfi/certificate.p7b`.

Use this APK for a standalone connection test.
Update the existing test app with the same signing key to keep its settings.
Different signing keys cannot update the same installed application.

## Build a release APK

Release automation signs the APK without bundling MFi authentication files.
Set the signing variables below. For a local release without a bundled identity, explicitly pass an empty `COPLAY_AUTH_ASSETS_DIR`. If the variable is unset, [Gradle](../app/build.gradle.kts) reads the value from the root `.env`, including for ordinary Debug and Release builds.

| Variable | Value |
| --- | --- |
| `ANDROID_KEYSTORE_PATH` | Path to your Android signing keystore |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Signing key alias |
| `ANDROID_KEY_PASSWORD` | Signing key password |

Keep the keystore and passwords outside Git.
Run the release checks and build:

```sh
COPLAY_AUTH_ASSETS_DIR="" mise run test:android
COPLAY_AUTH_ASSETS_DIR="" mise run build:release
```

The default output is a single ARM64 APK under `app/build/outputs/apk/release/`:
`CoPlay-v<versionCode>-arm64-v8a-release.apk`. ARMv7 and x86_64 release APKs appear only when built
with `-PcoplayAbis=arm64-v8a,armeabi-v7a,x86_64`. Each APK carries exactly one ABI.
Release builds enable R8 code and resource optimization. The main app disables name obfuscation and
retains `SourceFile`/`LineNumberTable` metadata because its diagnostics identify app frames by package
and report exception class names. Inlining, class merging and line-number remapping still require the
matching `app/build/outputs/mapping/release/mapping.txt` for accurate retracing; save it with each APK.
For example, run `retrace CoPlay-v146-mapping.txt crash.txt` with the SDK command-line tools.
The APK excludes the Android signing key.
An in-place update can reuse valid MFi files already installed in the app's private directory.
A fresh install or cleared app data needs separately provisioned authentication or a supported hardware authenticator.
For an explicit standalone local car-test build only, set `COPLAY_AUTH_ASSETS_DIR` as described above.
That opt-in embeds the runtime identity in the APK, where recipients can extract it.

### GitHub Release automation

The [Android checks workflow](../.github/workflows/android.yml) has a fast lane and a full suite.
Pull requests run repository policy, standalone core, all three Rust workspace packages,
the independent non-Android adapter, architecture/portability/Detekt rules, the JVM tests and the
ARM64 Debug APK with its APK check. Pushes to `coplay`, `dev` and `main` and manual runs add the
full suite with Rust Android libraries for ARM64, ARMv7 and x86_64, Debug and Release Lint, Release R8,
type-aware Detekt, JNI contracts before and after R8, and non-blocking Kover coverage. To catch
Lint, type-aware Detekt, R8 and JNI regressions before merging, run `mise run check`
locally. Pushes limited to [ordinary documentation](BRANCHING.md#检查范围) skip the heavy jobs and still
report the aggregate `check` result.

The Rust jobs install only Rust/CMake/ast-grep and clear Android variables after mise prepares the
Rust test environment. Standalone core and the adapter use their own cached host target directories
(`native/target/core-host` and `native/platform-smoke/target`); the workspace cache remains
`native -> target`, and Linux NCM/receiver tests stay in the full workspace suite.

JVM tests run in class shards: `TEST_SHARD=<index>/<count>` selects one shard, balanced by the
per-class seconds in `gradle/test-timings/<module>.tsv`; classes missing from that file are assigned
by a name hash, so every class runs in exactly one shard. Refresh the timings from a CI run's
`unit-test-reports-*` artifacts with `bash scripts/update_test_timings.sh <app|shared> <directory>...`.
Kover instruments test tasks only when a Kover task is requested, so plain test runs skip the agent.
The host Rust library for JVM tests and the ARM64 Rust Android library are cached in Actions by the
Git content of their inputs (`scripts/ci_cache_key.sh`); with `COPLAY_HOST_CORE_PREBUILT=true`,
`prepareHostCoreForTests` reuses the restored library instead of running Cargo. The restored Android
library still passes the provenance check against the checkout before packaging. Gradle's
configuration cache is kept between runs with the `GRADLE_ENCRYPTION_KEY` repository secret.
Robolectric downloads its Android runtime jars from Maven Central into `~/.m2/repository` at test
time, and Maven Central rate-limits runners that fetch them on every run (HTTP 429). The
`robolectric` key in `scripts/ci_cache_key.sh` hashes the Robolectric versions and the SDK levels
the tests request. The unit test, coverage and Release jobs restore that cache; only a passing
coverage run on a push saves it, because coverage runs every JVM test class.

The build job summarizes available Android Lint XML even when the build step fails.
Its `build-reports` artifact includes the original XML, HTML and Hermes Markdown reports;
missing XML remains explicitly unverified rather than appearing as zero findings.

The [Release workflow](../.github/workflows/release.yml) runs on a published GitHub Release
or manual dispatch. It runs Hermes, the Rust and JVM tests, dependency checks and compiled JNI
signature checks on the selected ref before signing. It rebuilds and verifies the native library,
runs app Release lint and signs the ARM64 Release APK. A published Release receives
`CoPlay-v<versionCode>-arm64-v8a-release.apk`, `CoPlay-v<versionCode>-mapping.txt` and `SHA256SUMS.txt`.
`coplay-update.json` carries an `apks` map so each device downloads the package built for its own ABI; the
top-level `apk` remains the ARM64 default.
The mapping is included in the checksums and retained as a Release asset beyond the Actions artifact retention period.
A manually dispatched run builds the selected ref
and uploads the same files as the `CoPlay-signed-release` Actions artifact without publishing a Release.

The released tag supplies `.github/workflows/release.yml` and the source to build.
Creating a release branch, pushing a tag alone, or saving an unpublished draft does not publish an APK.
Increment `app`'s `versionCode` before each new version; the workflow uses the checked-out source value.

Configure these repository Actions secrets:

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded existing platform signing keystore |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Existing signing key alias |
| `ANDROID_KEY_PASSWORD` | Signing key password |

Only the Release job uses the secrets. After its native verification, it restores the keystore in the runner's temporary
directory, removes it after use, verifies the APK signature for Android 9, and rejects bundled MFi or key containers.
No MFi secrets are required or uploaded. Keep the same signing identity for updates and vehicle platform permissions.

The public source archive matches the release tag.
It excludes runtime identities, signing keys, local configuration, and build output.
The retired `build-beta.py` helper is no longer part of the build procedure.

APKs include GPL, AGPL, component license texts, copyright notices and source information in
`assets/licenses/`. In the main app, open **About → Licenses and source** to read them offline.
The Android release workflow attaches `CoPlay-licenses.zip`, `CoPlay-source.tar.gz`,
`SOURCE-REVISION.txt` and `SHA256SUMS.txt` beside the APK. The source archive is generated from the
same commit as the APK; the revision file identifies that commit. Manual Actions builds include
the same files in the `CoPlay-signed-release` artifact.

When distributing a locally modified build, provide the source actually used, including local
changes. Check the remaining native source correspondence limits in [the notices](THIRD_PARTY_NOTICES.md)
and [the native provenance record](../shared/src/main/jniLibs/NOTICE.md); attaching the repository
archive does not establish correspondence for extracted native binaries.

## Correct build problems

| Symptom | Action |
| --- | --- |
| Gradle cannot find the Android SDK | Run through mise; align `sdk.dir` in `local.properties` with `mise where android-sdk`. |
| A required SDK or NDK package is absent | Run `mise run ndk` from the repository root. |
| Java or Gradle JDK version is incorrect | Run through mise; select the `mise exec -- printenv JAVA_HOME` directory in Android Studio. |
| Local authentication is missing on a fresh install | [Import the matching identity](INSTALL.md) on the head unit. For a private test APK with a bundled identity, see [standalone builds](#build-a-standalone-car-test-apk). |
| Standalone task reports missing authentication files | Check the external directory path and both required files. |
| Android rejects an app update | Use the same application ID and signing key as the installed app. |
