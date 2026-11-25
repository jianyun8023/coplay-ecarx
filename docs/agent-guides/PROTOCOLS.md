# Protocol ownership

Read for RTSP/bplist, pairing/crypto, iAP2, AirPlay/SETUP, timing, screen framing or MQTT. For handshake execution and USBMUX/Lockdown also read [Session and transport](SESSION_AND_TRANSPORT.md); for stream/renderer actions read [Media](MEDIA.md); for navigation and vehicle payloads read [Vehicle](VEHICLE.md).

These rules are part of [AGENTS.md](../../AGENTS.md). Apply its global ownership and validation rules as well. Paths in code spans are relative to the repository root.

For core/platform changes, follow the [Rust core portability invariants](../ARCHITECTURE.zh-CN.md#rust-核心可移植性不变量) and run `bash scripts/check_core_portability.sh` from the repository root.

Protocol owners live in `native/core/src/protocols/` (`carplay-core`); JNI adapters live in `native/android/src/platform/protocols/` (`carplay-android`) and consume `carplay_core` contracts. Core has no JNI or platform dependency.

## Control framing, plist and iAP2

- Rust `protocols::rtsp` owns control request framing and response encoding behind `RtspMessage`, plus each `RtspInput` reader's encrypted and plaintext residue; only complete messages cross JNI, and the reader borrows the existing cipher under its close monitor. Kotlin retains socket I/O and reader teardown; `platform::protocols::rtsp` constructs existing DTOs with bounded local references and UTF-16 strings. Keep the DTO constructor R8 rules, US_ASCII behavior, ProtocolException and receive limits. Rust `protocols::bplist` owns binary plist layout, types and decoding budgets behind `BplistCodec`; `platform::protocols::bplist` maps Java collections/scalars and delegates malformed UTF-16 replacement to the platform charset. Encoding has a shared native/fallback depth limit of 128; decoding retains its 32-level and work/payload limits. Rust `protocols::control_cipher` owns control/event framing, AEAD keys and independent wrapping counters. `ControlCipher` serializes operations and close; `AirPlaySession` closes both owners and rejects late installation. Close the event socket before waiting for its write lock. Keep the Decrypted DTO R8 constructor rule. Rust `iap2_body` owns CSM parameter framing and builder schema rules (type, unknown/repeated/required fields); `iap2_wire` owns scalars, list/terminator layout and typed field sizes. Kotlin retains immutable DTOs, descriptive schema metadata, its builder/reader API and platform UTF-8 conversion; schema errors carry input indexes so UTF-16 field names remain intact. `iap2_csm` owns bounded outer framing, resynchronization and link splitting; `iap2_link` owns synchronization, sequence/ACK/window state, retransmission, bounded queues and timers. These protocol facades require native; CSM/link serialize use with close and the link pump owns its engine with `use`. Old Kotlin algorithms are test-only.

The bplist JNI boundary distinguishes wire conversion from internal DTO conversion.
Wire encoding keeps the existing unsigned/negative-number and platform charset
rules; DTO conversion preserves boxed numeric types, null, Date and raw UTF-16.
Use one collection traversal with an explicit conversion mode. Snapshot map
entries and convert every key before fetching values; preserve callback order
and the original pending Java Throwable. Reuse JDK class/method bindings within
one conversion and release its local references with that call, including on
failure. Do not turn this into a global JNI cache or a second protocol model.

RTSP `Input` owns both residue buffers and the delivery commit. Its delivery
operation lends complete requests to the JNI materializer and consumes their
plaintext only after the complete return DTO is available. Parse or materializer
failure retains plaintext; cipher failure retains encrypted input under the
existing cipher's counter rules. Stateless parsing still returns the exact
unfinished suffix, and the Unicode `header` formatter remains available to
AirPlay control commands. Keep these responsibilities in the current owners.

ControlCipher directly uses ring for control/event AEAD; its two pre-bound keys
and wrapping counters stay in that owner. Reuse each operation's output buffer
for per-frame crypto rather than adding per-frame buffers or another crypto
wrapper. Read-key rejection occurs only once a complete frame exists; successful
frames commit their counters even if a later frame or JNI result construction
fails. Do not return partial plaintext on authentication failure. The caller owns
the unfinished suffix; JNI returns the original input array when nothing was
consumed. Keep encrypt, decrypt, RTSP borrowing and close under the same Kotlin
monitor, with zero handle representing closed. Do not add a second closed flag
or move session/socket lifetime into the cipher.

## Pairing and authentication

The independent crypto/pairing owners keep protocol state in Rust. `Step::Save`
carries a request-specific enrollment/key snapshot; never hold a native state
borrow or lock while calling the platform store. A native active-call strong
reference pins PairSetup through reentrant handle/close, without adding Kotlin
reference counts. Preserve the original request's M6 key after reentry. Shared
crypto primitives receive typed key sizes; each private JNI boundary owns JVM
range/exception behavior. Keep StreamKey opening in place with no successful
frame allocation and preserve its failure buffer contract. Deterministic seed
injection and retained GPL tests belong only to test builds.

The core's public `protocols::crypto::SecureRandom` capability is supplied by
`platform::protocols::secure_random` at JNI calls. Keep entropy requests lazy at
the existing handshake steps, including salt-before-private SRP generation and
failure short-circuiting; the core never selects or reads an OS random source.

- Rust `protocols::pair_verify` owns the complete M1/M2/M3/M4 handshake, ephemeral/shared/encryption keys, verification result and control keys. `PairVerify` serializes all handle use and close; `AirPlaySession` closes it after transport teardown. Kotlin supplies the live PairingStore lookup and platform UTF-8 conversion. Keep the lookup callback, PairingStore class name and ControlKeys constructor R8 rules. Preserve partial M1 commits, prior verified keys across new/failed handshakes, raw transcripts with first-32-byte crypto keys, and BC 1.79's canonical/low-order Ed25519 rejection boundary. Rust `protocols::pair_setup` owns the full SRP/M1–M6 exchange and proof/signature state. Kotlin retains platform PairingStore callbacks, identity storage and JCA hardware-key actions; Rust owns crypto primitives and MFi DER/raw conversion. Preserve save-before-sign ordering and close/reentry behavior. `num-bigint` modular exponentiation remains variable-time, matching the former BigInteger boundary; do not describe it as constant-time. BC is an independent test oracle, not a production provider.

- Rust `protocols::{auth_setup, data_stream, iap_stream_queue}` own MFiSAP transcripts/crypto/OPACK, type130 framing/counters and the bounded tunnel queue. Platform certificate/signature/BAA callbacks preserve original Throwable identity; Kotlin retains socket actions and wait/notify. Close sockets before destroying their owners.

## Timing and screen framing

- Rust `protocols::timing` owns request/reply timing, peer correlation, sample selection and clock filtering; Kotlin owns sockets and clock reads. Preserve sample windows, signed/wrapping arithmetic and rounding calibration. Rust `media::video::{annexb, codec}` own screen timestamp/NAL/config layout; `ScreenStream` requires native framing/decryption and keeps platform sockets/callbacks. JNI startup failure releases its descriptor rather than selecting a Kotlin receiver.

## AirPlay declarations, commands and SETUP

- Rust `protocols::airplay` owns AirPlay capability/info declarations, fixed event/command bodies, VideoInCar control messages, Bonjour TXT/connect-probe wire values, bounded TCP probe retry plans, the SETUP streams-versus-peer and remote-command envelope selection, control-command interpretation (noise, duck, UI kind and navigation entity), the Siri request/release action sequence, video URL playability rules (http/https plus app-scheme acceptance and local/FairPlay exclusion), and the SETUP stream-field interpretation, reply dict layout, DataStream-Salt key derivation and microphone parameter rules (audioType request rule with explicit-input priority, wait-for-downlink flag, port validity, Opus frame length, bitrate and clock). The parameter rules reuse `media::audio` capture calibration. NativeAirPlayProtocol translates the native SETUP maps once into named audio, microphone and data-stream plans; engines consume typed fields. Kotlin supplies immutable configuration, platform text conversions (audio type and UUID normalization) and SDK/session actions: it binds the sockets, builds the platform MicrophoneConfig DTO and executes the plan; the unsigned reply encoding still used by feedback and buffered stays next to those owners. Android NSD FAILURE_ALREADY_ACTIVE resolution retries remain SDK-operation adapters. No second protocol encoder remains in production.

Buffered-audio SETUP validation and its reply layout belong to protocols::airplay::setup; NativeAirPlayProtocol translates the native result once into a named plan. Preserve shk byte-array/length checks, native audio-format selection, optional ct/spf and Java Number longValue/intValue semantics, short-circuit rejection and the type/dataPort/audioBufferSize Int field order. Buffered control method/field interpretation belongs to the existing media::audio::buffered owner, alongside its anchor/state/reply rules. Preserve rtpTime.longValue then rate.doubleValue reads even for unknown/GETANCHOR methods, numeric-only flushUntilTS and original exception identities. Kotlin supplies a raw Long timestamp plus its presence; the buffered JNI owns U32 normalization, keeping missing values distinct from all negative timestamps. Only accepted SETRATE actions read the session NTP clock. Kotlin retains stream lookup, peer/socket facts, creation/binding, locks, cleanup callbacks and platform execution. Native direct media delivery remains with its existing owner.

## MQTT

- Rust `protocols::mqtt` owns MQTT framing/ACKs/packet IDs, projection and ongoing JSON messages, successful-publication state, one fresh-connection retry, subscriptions and privacy-filtered observer summaries/deduplication. Kotlin retains sockets/executors/locks, platform UTF-8/JSONObject parsing, configuration and diagnostic presentation. Opaque GC values carry state without a native close lifetime. Preserve publisher versus observer ACK strictness, the existing three-byte remaining-length limit, connect-failure stop, commit-after-PUBACK and ongoing enqueue-time deduplication. Keep publisher JNI callback R8 names; never reuse the OEM MQTT client ID.
