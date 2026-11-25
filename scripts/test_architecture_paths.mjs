import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { cpSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import test from 'node:test';

const core = 'native/core/src';
const android = 'native/android/src';
const platform = `${android}/platform`;
const binding = 'external fun read(): Long';
const loader = 'fun load() = System.loadLibrary("carplay_media")';
const oracle = 'import org.concentus.OpusDecoder';
const pointer = 'unsafe fn read(p: *const u8) -> u8 { *p }';
const close = 'fn read(fd: i32) { unsafe { libc::close(fd); } }';
const schedule = 'fn retry() { std::thread::sleep(delay); }';
const pathAlias = '#[path = "../old.rs"] mod compat;';
const panic = 'extern "system" fn Java_example() { panic!(); }';
const unwrap = 'extern "system" fn Java_example(v: Vec<i64>) -> i32 { let w: [i64; 5] = v.try_into().unwrap(); 0 }';
const checked = 'extern "system" fn Java_example() -> i32 { input().unwrap_or(-1) }';

// ast-grep's snippet tests exercise the matcher without applying its files/ignores.
const scenarios = [
  ['architecture rules apply at their production source paths', [
    ['mobile/src/main/kotlin/Binding.kt', binding, 'dp-host-jni'],
    ['samples/maphost/src/release/kotlin/Map.kt', binding, 'dp-host-jni'],
    ['shared/src/main/kotlin/Owner.kt', binding],
    ['mobile/src/debug/kotlin/Host.kt', loader, 'dp-core-loader'],
    ['shared/src/main/kotlin/run/jianyun/coplay/airplay/NativeMedia.kt', loader],
    ['mobile/src/main/kotlin/Host.kt', 'val hasCore = NativeMedia.available', 'dp-core-fallback'],
    ['mobile/src/main/kotlin/Guard.kt', 'fun begin() { check(NativeMedia.available) }', 'dp-core-fallback'],
    ['shared/src/main/kotlin/Codec.kt', oracle, 'dp-test-oracle'],
    ['shared/src/testCore/kotlin/Codec.kt', oracle],
    ['mobile/src/test/kotlin/Host.kt', binding],
    [`${core}/lib.rs`, 'pub use media::audio;', 'dp-rust-crate-root'],
    [`${core}/vehicle/mod.rs`, pathAlias, 'dp-rust-module-path'],
    ['native/core/tests/contract.rs', pathAlias, 'dp-rust-module-path'],
    [`${platform}/vehicle/mod.rs`, pathAlias, 'dp-rust-module-path'],
    ['native/android/tests/contract.rs', pathAlias, 'dp-rust-module-path'],
    ['native/platform-smoke/src/lib.rs', pathAlias, 'dp-rust-module-path'],
    ['native/platform-smoke/tests/contract.rs', pathAlias, 'dp-rust-module-path'],
    [`${core}/protocols/rtsp/mod.rs`, pointer, 'dp-rust-protocol-unsafe'],
    [`${core}/protocols/rtsp/jni.rs`, pointer, 'dp-rust-protocol-unsafe'],
    [`${core}/protocols/bplist/mod.rs`, pointer, 'dp-rust-protocol-unsafe'],
    [`${core}/protocols/bplist/jni.rs`, pointer, 'dp-rust-protocol-unsafe'],
    [`${core}/protocols/bplist/jni/convert.rs`, pointer, 'dp-rust-protocol-unsafe'],
    [`${platform}/protocols/bplist.rs`, pointer],
    [`${core}/protocols/iap2_body.rs`, pointer, 'dp-rust-protocol-unsafe'],
    [`${platform}/protocols/iap2_body.rs`, pointer],
    [`${core}/protocols/iap2_csm.rs`, pointer, 'dp-rust-protocol-unsafe'],
    [`${platform}/protocols/iap2_csm.rs`, pointer],
    [`${core}/protocols/iap2_wire.rs`, pointer, 'dp-rust-protocol-unsafe'],
    [`${platform}/protocols/iap2_wire.rs`, pointer],
    [`${core}/protocols/mqtt/jni.rs`, panic, 'dp-jni-panic'],
    [`${core}/transport/lockdown/jni.rs`, unwrap, 'dp-jni-panic'],
    [`${platform}/protocols/mqtt.rs`, panic, 'dp-jni-panic'],
    [`${platform}/transport/lockdown.rs`, unwrap, 'dp-jni-panic'],
    [`${platform}/protocols/rtsp.rs`, checked],
    [`${platform}/transport/usbmux.rs`, 'unsafe extern "system" fn Java_example(env: Env) { (env.GetArrayLength.unwrap())(env, a); }'],
    [`${platform}/jvm.rs`, 'extern "C" fn JNI_OnLoad() -> i32 { load().expect("library") }', 'dp-jni-panic'],
    [`${core}/session/controller/mod.rs`, schedule, 'dp-session-thread'],
    [`${platform}/session/controller.rs`, schedule],
    [`${core}/media/audio/receiver.rs`, close, 'dp-receiver-close'],
    [`${core}/media/audio/buffered.rs`, close, 'dp-receiver-close'],
    [`${core}/media/video/receiver.rs`, close, 'dp-receiver-close'],
    [`${platform}/stream.rs`, close],
    [`${platform}/media/receiver.rs`, close],
    [`${platform}/media/buffered.rs`, close],
  ]],
  ['crate roots allow their own namespace declarations', [
    [`${core}/lib.rs`, '//! Core\n#![allow(dead_code)]\npub mod media; pub mod protocols; pub mod session; pub mod transport; pub mod vehicle;'],
    [`${android}/lib.rs`, '//! Android\n#![allow(dead_code)]\n/* adapters */\n#[allow(unused)]\npub mod platform;'],
  ]],
  ['core root rejects the platform namespace', [
    [`${core}/lib.rs`, 'pub mod platform;', 'dp-rust-crate-root'],
  ]],
  ...['media', 'protocols', 'session', 'transport', 'vehicle'].flatMap(owner => [
    [`Android root rejects the ${owner} namespace`, [
      [`${android}/lib.rs`, `pub mod ${owner};`, 'dp-rust-platform-crate-root'],
    ]],
    [`Android root rejects the ${owner} alias`, [
      [`${android}/lib.rs`, `pub use carplay_core::${owner};`, 'dp-rust-platform-crate-root'],
    ]],
  ]),
];

for (const [name, cases] of scenarios) test(name, t => {
  const root = mkdtempSync(join(tmpdir(), 'coplay-architecture-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  cpSync('sgconfig.yml', join(root, 'sgconfig.yml'));
  cpSync('config/architecture/rules', join(root, 'config/architecture/rules'), { recursive: true });

  for (const directory of ['native', 'shared', 'mobile', 'samples']) mkdirSync(join(root, directory));

  const expected = [];
  for (const [file, source, rule] of cases) {
    mkdirSync(join(root, dirname(file)), { recursive: true });
    writeFileSync(join(root, file), source + '\n');
    if (rule) expected.push(`${file} ${rule}`);
  }
  const scan = spawnSync('ast-grep', ['scan', '--json=compact', 'native', 'shared', 'mobile', 'samples'], {
    cwd: root, encoding: 'utf8',
  });
  assert.ifError(scan.error);
  assert.equal(scan.status, expected.length ? 1 : 0, scan.stderr);
  const findings = JSON.parse(scan.stdout).map(({ file, ruleId }) => `${file} ${ruleId}`);
  assert.deepEqual(findings.sort(), expected.sort());
});
