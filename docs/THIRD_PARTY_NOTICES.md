# Credits and license notices

## Receiver

DiPlay is a modified version of [xcertplay by shilapi](https://github.com/shilapi/xcertplay). The upstream receiver is licensed under GNU GPL version 3; the full text is in `LICENSE`; the original README is in the upstream repository.

This repository retains component-specific licenses. [GPLv3 section 13](https://www.gnu.org/licenses/gpl.en.html#section13)
permits combination with AGPLv3 code; the GPL portion retains its terms and AGPL network-source requirements
apply to the combination. The AGPL portions must not be relabeled as GPL.

Upstream credits [LIVI](https://github.com/f-io/LIVI) and [Showcase](https://github.com/amineross/showcase) for protocol research. Existing source comments and attribution are preserved.

Based on LIVI by Lasse Heitgres (https://github.com/f-io/LIVI)

The bplist, control-cipher, HID and pair-verify primitive tests reuse LIVI's protocol golden-vector data at revision `6ac88bab7351a39b0cffac20c5dcf92ca848319b`; the RTSP standard response cases were compared with the same revision. The HID implementation and retained test references keep their Kotlin-port provenance; bplist, RTSP, ControlCipher and pairing replacements are recorded below. Pair-verify reuses HKDF, Ed25519, labelled ChaCha and TLV8 vectors, not a complete handshake transcript. LIVI is GPL-3.0-or-later, with the attribution requirement in its [NOTICE](https://github.com/f-io/LIVI/blob/6ac88bab7351a39b0cffac20c5dcf92ca848319b/NOTICE). This notice is also packaged in the app's open-source notices.

The bplist and RTSP Rust codec/JNI implementations and their five Kotlin
facade/reader files were independently replaced from reviewed functional
contracts, consumer interfaces and public JNI API documentation. Their explicit
paths in [CoPlay-Commercial.txt](licenses/CoPlay-Commercial.txt) offer
`GPL-3.0-only OR LicenseRef-CoPlay-Commercial`. Implementers did not read the
replaced target bodies or history; reviewers did and checked compatibility.
This process record is not certified clean-room or whole-application clearance.
The retained `native/src/protocols/{bplist,rtsp}/tests.rs`, Kotlin test references
and LIVI vectors remain outside the commercial scope, with their original terms
and attribution. Called owners retain their own provenance.

The later ControlCipher replacement covers exactly
`native/src/protocols/control_cipher/{mod,jni}.rs` and
`shared/src/main/kotlin/run/jianyun/coplay/airplay/{ControlCipher,NativeControlCipher}.kt`.
Its implementers used reviewed behavior contracts and public APIs without reading
the replaced target bodies or history. The core implementer also inspected the
existing crypto wrapper API and body; the new owner uses ring directly and does
not call or relicense that wrapper. The JNI boundary uses jni-sys directly.
These four paths offer the same scoped GPL/commercial alternative. The original
seven Rust tests remain in `control_cipher/tests.rs`, with their original GPL
terms and LIVI attribution; Kotlin reference algorithms remain test-only and
outside this option. Other crypto, pairing, session and platform owners are not
included. See the [source provenance record](licenses/CoPlay-source-provenance.md#controlcipher).

The subsequent crypto/pairing replacement covers eight Rust and eight Kotlin
production paths listed in [CoPlay-Commercial.txt](licenses/CoPlay-Commercial.txt):
crypto and its JNI boundary, PairVerify, PairSetup/SRP, TLV8, the Kotlin facades,
PairingStore and AirPlayIdentity. Implementers did not read their assigned old
targets; reviewers supplied functional contracts and checked compatibility.
A separate implementer replaced the identity model, which the other implementers
had already read as a dependency. These paths offer the same scoped alternative.
The seventeen original Rust tests remain GPL-only in `crypto/tests.rs`,
`pair_verify/tests.rs`, `pair_setup/tests.rs` and `pair_setup/srp/tests.rs`.
Their LIVI data, old Kotlin references and independently generated transcript
fixtures retain their original attribution and terms. Existing permissive
dependencies remain separately licensed; no runtime dependency was added.
Unlisted authentication, session, transport, media and platform code remains
outside this option. See the [source provenance record](licenses/CoPlay-source-provenance.md#crypto与配对).

## Home and settings UI

The current UI contains both locally written code and retained
[DiAuto](https://github.com/shihabal3amri/DiAuto) / DiPlay code. The latter keeps
AGPL-3.0-only terms; the full license is in `docs/licenses/DiAuto-AGPL-3.0.txt`.
Review implementation history within each file rather than treating an entire
file as unchanged upstream code:

- `CoPlayActivity.kt` was substantially decomposed on November 22, 2026 and
  integrated the new cockpit and settings on November 23. On November 24 its
  host implementation and the base view builders were replaced from behavior
  contracts, retaining existing platform-controller interfaces.
- `CoPlayControls.kt` retains local automotive styling, measurement and choice
  rendering. The previously retained platform drawing, search input and glyph
  alignment were replaced; shared alignment now lives in `SettingsTextAlignment.kt`.
- `update/CoPlayUpdates.kt` and `update/UpdateInstallerLaunch.kt` replace update
  coordination and installer launch while preserving ABI selection, mirror
  fallback, checksums, APK identity checks and public-copy validation.
- Locale handling, diagnostic report/preview, back policy, formatting and overlay
  slider implementations were also replaced in the same batch.

Implementing agents used compatibility contracts without reading the replaced
implementations. The coordinating reviewer had read existing source. This is a
record of the implementation process, not certified clean-room or legal clearance.
Called controllers, state declarations, resources and receiver code retain their
individual provenance and terms.

A follow-up review retained the identified local routing, Home refresh and USB
settings bridge implementations, and rebuilt seven state declarations and two
settings mappings from consumer contracts. A further batch replaced four settings,
setup and page controllers, both phone HTML pages, and the two C auxiliary libraries
and their NDK declarations. A subsequent batch replaced CarPlayHostActivity and
eleven dashboard controllers/renderers/dialog builders from reviewed behavior
contracts, preserving local UI components and existing platform/session owners.
Together with the protocol replacements, the explicit scope now lists 101 paths:
77 Kotlin files, fourteen Rust files, two HTML pages, three C files, one C header,
two NDK build files and two local brand vectors.
Compatible identifiers and declarations retain their recorded lineage;
see [the source provenance record](licenses/CoPlay-source-provenance.md). This
count does not inventory all inherited application code or clear referenced assets.

The current cockpit layout, cards and styling also contain substantial locally
written CoPlay code. Do not describe the whole current UI as copied from DiAuto,
or treat every new file as independent merely because it was added locally.
The original source files explicitly listed in
[CoPlay-Commercial.txt](licenses/CoPlay-Commercial.txt) offer
`AGPL-3.0-only OR LicenseRef-CoPlay-Commercial` (CarPlayHostActivity, AppDialogs,
the thirteen bplist/RTSP/ControlCipher source files, the sixteen crypto/pairing
source files and the two brand vectors retain `GPL-3.0-only`
as their open-source alternative), based on the maintainer's rights
confirmation, source-history review and the recorded replacement process. The commercial option covers only those
files, not their dependencies or unlisted referenced assets. Existing open-source grants
remain available. The combined application still contains upstream GPL/AGPL code.

## CoPlay icon

CoPlay uses original vector artwork in `app/src/main/res/drawable/ic_coplay.xml` and its
adaptive launcher resources. The historical DiPlay artwork was distributed as `ic_carplay.png`.
The unchanged local `ic_coplay.xml` geometry and its new monochrome notification
derivative are explicitly included in the commercial option. This does not cover
unlisted launcher files or third-party marks.
CarPlay is an Apple Inc. mark.

The settings and navigation glyphs use Google Material Symbols/Icons under
Apache-2.0 at revision `10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7`; their source paths,
conversion and retained attribution are in
[Material-icons-NOTICE.txt](licenses/dependencies/Material-icons-NOTICE.txt).
The maintainer confirmed the current local cockpit/vehicle artwork was generated
with ChatGPT. That statement does not cover historical upstream artwork or grant
third-party trademark rights. Unused legacy placeholder/store images and the
unreferenced navigation test PCM have been removed.

The tracked cockpit artwork can be traced to the following introduction commits.

| Resource files | Introduction |
| --- | --- |
| `art_home_album_{dark,light}.webp` and `art_home_connection_{brand,connecting,mfi_required,waiting}.xml` | `3f005a55` |
| `art_home_{ambient,car_lighting,edge,grain}_{dark,light}.webp`, `art_home_round_shadow.webp` and `art_home_soft_shadow.9.png` | `600fabd4` |
| `art_home_{car,car_01,map,scenic}_{dark,light}.webp` | `2ba662da` |
| `art_home_car_05_{dark,light}.webp` | `d6ed146b` |

The [release audit](audit/SECTION7-RELEASE-AUDIT.zh-CN.md#b2-图标位图与-material-组件逐项对应) tracks the missing source inputs and rights evidence for artwork outside the recorded grants.

## ECARX and Geely runtime interfaces

AdaptAPI calls use runtime reflection and dynamic proxies. The vendor compilation JAR is no longer
included or needed for application builds or tests. Test-only endpoint fixtures contain app-owned
test behavior and are excluded from APKs.

The unused `sdk/ecarx-policy` module of declarations, constants and throwing stubs recovered from
GKUI 3.3.9 has been removed, including its Gradle registration. Historical Git revisions may still
contain these files and the former AdaptAPI JAR; this cleanup does not rewrite history or establish
a vendor redistribution grant for those historical copies.

`shared/src/main/aidl/com/geely/lib/oneosapi/input/` contains two reverse-engineered Binder interface
declarations. These declarations describe IPC signatures rather than the vendor service implementation.
`IInputManager.aidl` and `IInputListener.aidl` first entered this repository in `4a896ea4`.
The [release audit](audit/SECTION7-RELEASE-AUDIT.zh-CN.md#a3-声明stub厂商实现和本地封装分别记录)
records their transaction order, calling code and outstanding vendor rights evidence.

## Runtime dependencies

- AndroidX — Android Open Source Project; Apache License 2.0.
- Kotlin standard library — JetBrains; Apache License 2.0.
- Material Components, Media3 and WorkManager — Google / Android Open Source Project; Apache License 2.0.
- Guava (including failureaccess and the empty listenablefuture conflict-avoidance artifact), Error Prone annotations, JetBrains annotations and JSpecify — Apache License 2.0.
- JmDNS — JmDNS contributors; Apache License 2.0.
- SLF4J — QOS.ch; MIT license.
- ZXing Core — ZXing authors; Apache License 2.0. See [the upstream project](https://github.com/zxing/zxing).

Bouncy Castle 1.79 (The Legion of the Bouncy Castle Inc.; MIT-style license) is retained only for independent tests, not the production runtime.

Gradle dependency declarations and version catalog accompany the source. License files available in the resolved artifacts are included under `docs/licenses/dependencies/`.

The resolved Android component versions and verbatim embedded notices are recorded
in [JVM-runtime-NOTICES.txt](licenses/dependencies/JVM-runtime-NOTICES.txt).
After changing app runtime dependencies, regenerate the Debug and Release locks with
`mise run gradle :app:dependencies --write-locks`. Review the resolved POMs and archive notices,
update the notice, then run `mise run check:android-deps` to verify both classpaths.
This is a dependency-resolution snapshot, including metadata-only modules, not a
claim that every component survives R8 into a particular APK. Bouncy Castle,
Concentus and LIVI test fixtures must be assessed in their actual source sets;
test references are not automatically production runtime dependencies.

## Native call echo cancellation

DiPlay vendors a subset of [SpeexDSP 1.2.1](https://github.com/xiph/speexdsp/tree/SpeexDSP-1.2.1) from Xiph.org Foundation and its contributors, including the acoustic echo canceller, preprocessor and FFT/filterbank support. Cargo statically links it into `libcarplay_media.so` for the optional experimental **Call echo cancellation** feature. Rust owns microphone buffers and invokes `shared/src/main/jni/speex_echo.c` directly; there is no separate Speex JNI library.

SpeexDSP uses a BSD-style three-clause license. The original distribution terms are in
[the vendored COPYING file](../shared/src/main/jni/speexdsp/COPYING). The APK also includes
[the file-specific notices](licenses/dependencies/SpeexDSP-source-NOTICES.txt) for Epic Games' 2004–2006
preprocessor copyright and the OggVorbis copyright retained in the SpeexDSP types header, plus
[the KISS FFT license](licenses/dependencies/KISS-FFT-LICENSE.txt) with Mark Borgerding's attribution.
See [the vendoring notes](../shared/src/main/jni/speexdsp/README.md) for the source version and build configuration.

The replacement project bridge `shared/src/main/jni/speex_echo.c` and its header `speex_echo.h`
offer `AGPL-3.0-only OR LicenseRef-CoPlay-Commercial` under [the scoped commercial option](licenses/CoPlay-Commercial.txt).
The vendored SpeexDSP subset and the Rust receiver retain their respective licenses.

## Opus codec (libopus)

Opus audio is decoded and the microphone is encoded by the reference [libopus](https://github.com/xiph/opus)
(1.5 series), statically linked into `libcarplay_media.so` from the sources vendored by
[libopus_sys 0.3.3](https://crates.io/crates/libopus_sys/0.3.3). libopus is BSD-3-Clause and keeps the
copyright notices of Xiph.Org, Skype Limited, Octasic, Jean-Marc Valin, Timothy B. Terriberry, CSIRO,
Gregory Maxwell, Mark Borgerding, Erik de Castro Lopo, Mozilla and Amazon; the full text is in
[Opus-COPYING.txt](licenses/dependencies/Opus-COPYING.txt). libopus_sys itself is MIT licensed.

DiPlay retains [Concentus](https://github.com/lostromb/concentus), Logan Stromberg's pure-Java port of the Opus reference library from Xiph.Org Foundation, Skype Limited, Microsoft Corporation and other contributors, only as an independent test oracle. It is excluded from production source sets; the production software Opus encoder uses the statically linked libopus.

Concentus uses the Opus BSD-style license. The full copyright notices, redistribution conditions and disclaimer are retained in [the vendored LICENSE file](../shared/src/testCore/java/org/concentus/LICENSE). The [vendoring notes](../shared/src/testCore/java/org/concentus/README.md) identify the source commit.

## Media data plane (ring)

The CarPlay control, event, screen and audio streams use ChaCha20-Poly1305 in `libcarplay_media.so` from [ring 0.17.14](https://github.com/briansmith/ring)
by Brian Smith, which carries ChaCha20 and Poly1305 assembly from Google's [BoringSSL](https://boringssl.googlesource.com/boringssl)
and, through it, OpenSSL. They are compiled with this repository's `carplay-media` crate into `libcarplay_media.so`, built and verified from current source via `scripts/check_rust_android_native.sh` (ARM64 default; ARMv7 and x86_64 are opt-in local targets). The crate also links jni-sys, libc, cfg-if
and getrandom, each dual-licensed MIT or Apache-2.0.

ring's own code and `untrusted` use ISC-style licenses. Code taken from BoringSSL keeps its Apache-2.0, ISC or
OpenSSL notices. ring's embedded Fiat Cryptography code also carries its own Apache-2.0 notice. The full texts
are in [the Rust crate licenses](licenses/dependencies/Rust-crates-LICENSES.txt),
and [native provenance](../shared/src/main/jniLibs/NOTICE.md) records the source, hashes and rebuild command.
Protocol, session, screen, crypto and audio data-plane facades require the native Rust core; Android codec and audio output capability fallbacks (such as AudioTrack when AAudio cannot open) are separate platform behavior.

## Pairing and protocol cryptography

`curve25519-dalek 5.0.0` supplies raw X25519 arithmetic under BSD-3-Clause; `subtle 2.6.1`
uses BSD-3-Clause. SRP uses `num-bigint 0.5.1`, `num-integer 0.1.47` and `num-traits 0.2.19`
under the MIT option of their dual licenses. The license bundle also retains MIT notices for
build/target-specific dependencies `autocfg 1.5.1`, `cpufeatures 0.3.1`,
`curve25519-dalek-derive 0.1.1`, `fiat-crypto 0.3.0`, `rustc_version 0.4.1` and `semver 1.0.28`.
Verbatim notices from the locked crate versions are included in
[the Rust crate licenses](licenses/dependencies/Rust-crates-LICENSES.txt), packaged with the APK.

The MfiSAP `/auth-setup` runtime uses RustCrypto [aes 0.8.4](https://github.com/RustCrypto/block-ciphers/tree/f2dbee516b4d0cf4cb4f3045d09e35b5fd80087b/aes)
and [ctr 0.9.2](https://github.com/RustCrypto/block-modes/tree/65320945adb1b6f7290e61b033f9e04ccdb2581b/ctr)
for AES-128-CTR. Their additional locked dependencies are `cipher 0.4.4`, `crypto-common 0.1.7`,
`inout 0.1.4`, `generic-array 0.14.7`, `typenum 1.20.1`, `version_check 0.9.5` and
`cpufeatures 0.2.17` (separate from the `cpufeatures 0.3.1` above; the set includes build/target-specific dependencies).
These nine crate notices use MIT, choosing the MIT option where dual-licensed. Their unmodified
upstream license texts and copyrights, source archive checksums and revision links are retained in
[the same license bundle](licenses/dependencies/Rust-crates-LICENSES.txt); exact package versions and
registry checksums are fixed in [Cargo.lock](../native/Cargo.lock).

## Rust standard library

`libcarplay_media.so` incorporates Rust standard library code from the pinned Rust 1.97.1 toolchain.
[Rust-1.97.1-stdlib-NOTICES.txt](licenses/dependencies/Rust-1.97.1-stdlib-NOTICES.txt) includes the
toolchain's standard library copyright report in plain text, the applicable license texts, and additional
notices for the Android runtime libraries identified in the local build evidence. The complete standard
library report also covers other targets and build dependencies. The individual libraries linked into a
given APK depend on the ABI and final link.

## Experimental authentication data

Historical upstream preview APKs included an accessory certificate/key pair recovered from public
Carlinkit C2Air Allwinner V821 firmware. Those data were not newly issued credentials for DiPlay
and were not relicensed as project source code; their continued acceptance and general redistribution
were unresolved.

Current public CI APKs from this fork contain no MFi identity. Local standalone car-test builds may
explicitly inject externally provisioned identity files; that input must be assessed separately for
permitted use and redistribution. The source archive contains no authentication private key, and
Android signing keys are not distributed in the APK.

## Retired download website

The old DiAuto-derived static website, generator and Pages deployment workflow have been removed.
The retained upstream README archives and their historical screenshot preserve attribution and
context; their upstream links are not this fork's distribution channel. DiAuto-derived app UI and
its AGPL license text remain in the project. Removing the workflow does not unpublish any already
deployed remote Pages site.

## Binary release delivery

Source distributions include the GPL text at `LICENSE`, the AGPL text at `docs/licenses/DiAuto-AGPL-3.0.txt`,
this file, `NOTICE.md`, and the component license files linked above. Keep those texts and applicable
copyright notices with redistributions.

The shared library's asset task copies the GPL/AGPL texts, the scoped CoPlay commercial option, these notices, `NOTICE.md`, native
provenance, the component license files in `docs/licenses/dependencies/`, SpeexDSP COPYING, Concentus LICENSE and
source availability information into every consuming APK's `assets/licenses/`. The main app's
**About → Licenses and source** entry reads these files offline, including selectable text and
clickable source URLs. It does not replace the component-specific license terms.

The Android release workflow supplies `CoPlay-licenses.zip` extracted from those APK assets and
`CoPlay-source.tar.gz` archived from the same Git commit as the APK, together with the repository
and commit in `SOURCE-REVISION.txt` and checksums in `SHA256SUMS.txt`. All files accompany the APK
in published Releases and the manual signed-build artifact. The separate Android TV source APK
workflow also includes the Debug APK with its embedded notices, the source archive, revision and
checksums. Local distributors must include their actual modified sources; a link to the default branch does not identify an uncommitted local build.

The archive includes the current native sources and build scripts. On November 24, 2026,
both C helper implementations (`local_hotspot_radio` and `coplay_i2c`) and their NDK build
declarations were replaced from caller contracts and public platform interfaces. Six binaries
were built with NDK `28.2.13676358`; two independent builds produced matching bytes for all
three ABIs. The source/build files are explicitly listed in the scoped commercial option.
The former upstream implementations and their November 21 builds remain in Git history.
This does not relicense the Kotlin callers, Rust receiver or combined APK. See
[the native provenance record](../shared/src/main/jniLibs/NOTICE.md).
