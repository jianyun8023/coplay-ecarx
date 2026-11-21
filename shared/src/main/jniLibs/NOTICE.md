# Prebuilt native libraries — provenance

APK builds consume the two prebuilt C libraries from this directory.
They are rebuilt from `shared/src/main/jni` (`local_hotspot_radio`, `coplay_i2c`)
with NDK `28.2.13676358`. Historical Rust `libcarplay_media.so` copies here are excluded
from Gradle packaging. Rust artifacts must be built and verified from the current source.

## Why the C libraries are checked in

`shared/src/main/jni/` holds the real sources (`local_hotspot_radio.c`,
`linux_i2c_jni.c`) and `Android.mk` / `Application.mk`; upstream builds them with
`ndkBuild`. Ordinary Gradle APK builds do not run `ndk-build`, so the compiled libraries are kept
under `jniLibs/` as prebuilt binaries. They were rebuilt from these sources on 2026-11-21 with NDK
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

Rebuilt from the retained sources on 2026-11-21 with NDK `28.2.13676358` (all three ABI directories are retained in `jniLibs/`; APK builds and GitHub Releases ship ARM64 `arm64-v8a` by default, while `armeabi-v7a` and `x86_64` are opt-in via `-PcoplayAbis=...`):

| ABI | File | Bytes | SHA-256 |
|---|---|---:|---|
| arm64-v8a | liblocal_hotspot_radio.so | 4,896 | `b799491d545116bdab3e92259722872eab0c732336ca802d334ca7e600f6dbde` |
| arm64-v8a | libcoplay_i2c.so | 6,728 | `3fca9ccdf8bd23fc2c42e7170776756323724264d6869eb40b750f12208ec169` |
| armeabi-v7a | liblocal_hotspot_radio.so | 3,532 | `2bc20027c4dee31e83a5d7c296859cfb7478e8920523cca5940dbb0ccb20b505` |
| armeabi-v7a | libcoplay_i2c.so | 4,660 | `38681cf6fe0ef929c2553990812b174a5557001c031ed02eb656d0d4dc752ca0` |
| x86_64 | liblocal_hotspot_radio.so | 4,864 | `5393c4a62de3feffd9fdd4c8f351c81b1d84e3dc3bcb35e8899b5c1d4d4f59c2` |
| x86_64 | libcoplay_i2c.so | 6,616 | `5de1174f8a49d623ebd40bf62eed4775ea989a86b2622bc3b5d28af602e48cba` |

`libandroidx.graphics.path.so` is **not** copied: it ships inside the
`androidx.graphics:graphics-path` AAR and is packaged by Gradle.

## Source and distribution boundary

The table covers the six native binaries rebuilt from the retained C sources. Their bytes and hashes
above match the repository's current files. GPL compliance does not require byte-for-byte
reproducible builds; these binaries are built from the in-repo sources listed above with the pinned
NDK, so they are the corresponding source-built artifacts (they are no longer byte-identical to the
old `CoPlay-0.2.15.apk` copies).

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
USBMUX/Lockdown, iAP2 framing/body/link/file transfer, type130/tunnel queues and the default NCM core.
It owns audio receiver-to-renderer routing, AAC/PCM processing, output scheduling, shared call PCM/capture clocks,
video timing/queues/codec policy, incremental playback state, hotspot address/readiness and Wi-Fi Direct retry policy,
AirPlay info/control/video field schemas and Bonjour publication policy, HID/touch slots,
EV/identification/PASCD/NMEA and existing HUD conversions. Platform SDK actions, hardware keys,
Calendar/Formatter and storage remain Kotlin. The experimental native NCM USB/TUN FD fast path is attempted by default unless explicitly disabled; if it cannot start, the Java I/O adapter still uses the Rust NCM core. It is built from
`../rust/carplay-media` (our code plus [ring 0.17.14](https://crates.io/crates/ring/0.17.14), whose ChaCha20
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
rg --files --hidden shared/src/main/rust/carplay-media \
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

The crate's own code is covered by this repository's GPL license. The licenses of the linked crates are in
[the Rust crate licenses](../../../../docs/licenses/dependencies/Rust-crates-LICENSES.txt).
