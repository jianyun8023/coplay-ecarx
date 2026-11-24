# Prebuilt native libraries — provenance

APK builds consume the two prebuilt C libraries from this directory.
They are rebuilt from `shared/src/main/jni` (`local_hotspot_radio`, `coplay_i2c`)
with NDK `28.2.13676358`. Historical Rust `libcarplay_media.so` copies here are excluded
from Gradle packaging. Rust artifacts must be built and verified from the current source.

## Why the C libraries are checked in

`shared/src/main/jni/` holds the real sources (`local_hotspot_radio.c`,
`linux_i2c_jni.c`) and `Android.mk` / `Application.mk`; build them with
`ndk-build`. Ordinary Gradle APK builds do not run `ndk-build`, so the compiled libraries are kept
under `jniLibs/` as prebuilt binaries. They were rebuilt from the replacement sources on 2026-11-24 with NDK
`28.2.13676358` with the API 24 baseline from an ASCII-only checkout path. Rebuild with:

```sh
$ANDROID_NDK_HOME/ndk-build APP_ABI="arm64-v8a armeabi-v7a x86_64" \
  NDK_PROJECT_PATH=shared/src/main/jni \
  APP_BUILD_SCRIPT=shared/src/main/jni/Android.mk \
  NDK_APPLICATION_MK=shared/src/main/jni/Application.mk
# then copy libs/<abi>/*.so into shared/src/main/jniLibs/<abi>/
```

The NDK's GNU make cannot handle a checkout path containing non-ASCII characters; keep the build
path ASCII-only. Alternatively the `externalNativeBuild` block can be put back in
`shared/build.gradle` and the C sources compiled during the APK build.

## Integrity

Rebuilt from the replacement sources on 2026-11-24 with NDK `28.2.13676358` (all three ABI directories are retained in `jniLibs/`; APK builds and GitHub Releases ship ARM64 `arm64-v8a` by default, while `armeabi-v7a` and `x86_64` are opt-in via `-PcoplayAbis=...`):

| ABI | File | Bytes | SHA-256 |
|---|---|---:|---|
| arm64-v8a | liblocal_hotspot_radio.so | 4,896 | `e8872d987f521681c0935fa8edcb350cc8b2b41a4cfc61c4cc39634159525cf0` |
| arm64-v8a | libcoplay_i2c.so | 6,552 | `ecb530569aad19a80741c7cd5452f54ef29b66a3c3a95f33dbc1a5b6d4b3f0b2` |
| armeabi-v7a | liblocal_hotspot_radio.so | 3,468 | `b96981f2c853b9ea3eedb246ec574c07cb49b73e674a99e33221ae1fc365beb0` |
| armeabi-v7a | libcoplay_i2c.so | 4,500 | `a1dbff7a42ab2f9b33ca19ad7b1eff11bfaf938575acb0b15055959c4ac83c24` |
| x86_64 | liblocal_hotspot_radio.so | 4,848 | `e35aa370b9208f7833c48d49c904832a5ff3c6bc994d55896fd9f20a9bfa1c4f` |
| x86_64 | libcoplay_i2c.so | 6,392 | `c13c5d9de0156205e67540ec148e5351a803796d8b5beaa154272b776bdd93f2` |

`libandroidx.graphics.path.so` is **not** copied: it ships inside the
`androidx.graphics:graphics-path` AAR and is packaged by Gradle.

## Source and distribution boundary

The table covers six binaries built from the current C sources. On 2026-11-24 both C implementations
and their NDK build declarations were replaced from Kotlin caller contracts and public JNI/Linux
interfaces. The implementing agent did not read the previous implementations; the coordinating
reviewer had read them and supplied compatibility requirements, including I2C EINTR retries.
This is a source-process record, not legal certification. The new source/build files offer
`AGPL-3.0-only OR LicenseRef-CoPlay-Commercial` within the explicit commercial source list.
The former upstream implementations and their 2026-11-21 builds remain part of Git history.

Two separate builds of each current ABI produced identical bytes. ELF architecture, API 24 notes,
SONAMEs and JNI exports were checked; the Kotlin callers were exercised through a host JNI build
with simulated system calls. Actual vehicle drivers and hardware were not retested in this batch.
The byte hashes above identify the installed builds, not a proprietary license for their Kotlin
callers, the Rust receiver or the combined application.

`Android.mk` declares only `coplay_i2c` and `local_hotspot_radio`.

SpeexDSP and `../jni/speex_echo.c` are now compiled by the Rust crate's `build.rs` and statically
linked into `libcarplay_media.so`. Its content-bound receipts include both the C bridge and vendored
Speex sources/headers. The separate `libspeex_echo.so` prebuilts are no longer packaged.

SpeexDSP's BSD-style notices remain in `../jni/speexdsp/COPYING` and its source headers.
Release builds ship the ARM64 (`arm64-v8a`) APK by default; ARMv7 (`armeabi-v7a`) and `x86_64` remain available as explicit opt-in local builds (`-PcoplayAbis=...`).
Keep the applicable licenses and corresponding source when redistributing native binaries.

## Rust CarPlay core

`libcarplay_media.so` contains the migrated CarPlay core (see `docs/ARCHITECTURE.zh-CN.md`): it receives and opens the CarPlay
screen and audio streams, owns compressed audio queues, buffered-music anchors/controls/backpressure and music clock trim,
runs the video decode loop, decodes and encodes Opus, processes PCM, plays through AAudio,
frames/encodes RTSP and binary plists, owns PairVerify/PairSetup/SRP/MFiSAP, control/event encryption, NTP and route guidance,
controller/VPN/wireless generations, recovery, watchdogs, AirPlay negotiation and iAP2 handshake/reporting state,
USBMUX/Lockdown, iAP2 framing/body/link/file transfer, type130/tunnel queues and the NCM core.
It owns audio receiver-to-renderer routing, AAC/PCM processing, output scheduling, shared call PCM/capture clocks,
video timing/queues/codec policy, incremental playback state, hotspot address/readiness and Wi-Fi Direct retry policy,
AirPlay info/control/video field schemas and Bonjour publication policy, HID/touch slots,
EV/identification/PASCD/NMEA and existing HUD conversions. Platform SDK actions, hardware keys,
Calendar/Formatter and storage remain Kotlin. The native library forwards wired NCM packets between the USB and TUN descriptors. It is built from
[`native/`](../../../../native/) (the repository's receiver code plus [ring 0.17.14](https://crates.io/crates/ring/0.17.14), whose ChaCha20
and Poly1305 come from BoringSSL's assembly; [libopus](https://github.com/xiph/opus) 1.5 series, vendored through [libopus_sys 0.3.3](https://crates.io/crates/libopus_sys/0.3.3) and compiled statically with its NEON/SSE assembly; libopus_sys (MIT), jni-sys and libc).
The C libopus and SpeexDSP are compiled into this same `.so` from vendored sources; no separate
`libopus.so` or `libspeex_echo.so` is shipped. `Cargo.lock` pins every crate.
Build it from the repository root with
`ANDROID_NDK_HOME=/path/to/ndk/28.2.13676358 scripts/check_rust_android_native.sh`;
it needs Rust 1.97.1 and rustup target `aarch64-linux-android` by default (plus `armv7-linux-androideabi`
and `x86_64-linux-android` when those targets are passed explicitly). The script checks ELF architecture, all Java JNI exports,
`JNI_OnLoad` and identical JNI export sets, then writes content-bound per-ABI provenance receipts.
Gradle stages the verified artifacts for the requested ABIs (default `arm64-v8a`) from `.native/rust-android` (or `COPLAY_JNI_LIBS_DIR`)
and the C prebuilts into a generated JNI directory. Missing, stale or mismatched Rust inputs
fail before APK/AAR packaging. Android checks, Release and source-only builds use this same contract.
See `docs/BUILD.md` for local setup. `cargo test` in the crate directory runs the host tests.

The provenance receipt digest is the SHA-256 of the sorted per-file `shasum -a 256` output, including repository-relative paths,
for the crate's Rust sources, manifests/lockfile, toolchain pin, build script and any crate Cargo configuration:

```sh
rg --files --hidden native \
  -g '*.rs' -g 'Cargo.toml' -g 'Cargo.lock' -g 'build.sh' \
  -g 'rust-toolchain.toml' -g '**/.cargo/config*' -g '*.cmake' -g '!**/target/**' |
  LC_ALL=C sort | xargs shasum -a 256 | shasum -a 256
```

The historical prebuilt `libcarplay_media.so` copies that used to sit in `jniLibs/<abi>/` (last rebuilt on 2026-11-13 with Rust `1.97.1` and NDK `28.2.13676358`) were removed on
2026-11-17: they were never packaged (Gradle stages Rust libraries from verified source builds) and only
duplicated an old binary. Rust libraries are built and verified from current source with
`scripts/check_rust_android_native.sh`; a required-core load failure stays explicit, and real SDK capability
fallback (for example AudioTrack when AAudio cannot open) remains platform behavior, with no production
Kotlin protocol/DSP substitute.

The crate's own code is covered by this repository's GPL license. See the
[Rust crate licenses](../../../../docs/licenses/dependencies/Rust-crates-LICENSES.txt) and the
[Rust 1.97.1 standard library notices](../../../../docs/licenses/dependencies/Rust-1.97.1-stdlib-NOTICES.txt)
for the linked dependencies and runtime materials.
