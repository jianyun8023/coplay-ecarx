from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


class CorePortabilityTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='coplay-portability-')
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.source = self.root / 'native/core/src/lib.rs'
        self.contract = self.root / 'native/core/tests/contract.rs'
        self.allowlist = self.root / 'config/portability/core-portability-allowlist.txt'
        for path, content in [
            (self.source, 'pub fn answer() -> u32 { 42 }\n'),
            (self.contract, '#[test] fn pure() { assert_eq!(2 + 2, 4); }\n'),
            (self.allowlist, ''),
        ]:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
        (self.root / 'scripts').mkdir()
        self.script = self.root / 'scripts/check_core_portability.sh'
        shutil.copyfile(Path(__file__).with_name(self.script.name), self.script)

    def check_gate(self, expected_status, expected_output):
        result = subprocess.run(
            ['bash', str(self.script)], cwd=self.root, text=True, capture_output=True,
        )
        output = result.stdout + result.stderr
        self.assertEqual(result.returncode, expected_status, output)
        self.assertIn(expected_output, output)
        return output

    def test_pure_core_passes(self):
        self.check_gate(0, 'scanned 2 Rust files; allowlist=0; violations=0')

    def test_platform_dependencies_fail_in_sources_and_contracts(self):
        cases = [
            ('use jni_sys::jint;', 'core-jni'),
            ('fn read(env: *mut JNIEnv) {}', 'core-jni'),
            ('use jni::JNIEnv;', 'core-jni'),
            ('extern crate jni_sys as bridge;', 'core-jni'),
            ('extern "system" fn Java_example() {}', 'core-jni'),
            ('fn close(fd: i32) { unsafe { libc::close(fd); } }', 'core-libc'),
            ('use libc::{close as close_fd, c_int};', 'core-libc'),
            ('extern crate libc as system;', 'core-libc'),
            ('use carplay_android::platform;', 'core-platform'),
            ('use carplay_media::platform::stream;', 'core-platform'),
            ('extern crate carplay_media as android;', 'core-platform'),
            ('use crate::platform::stream;', 'core-platform'),
            ('use crate::{platform as host};', 'core-platform'),
            ('use super::platform;', 'core-platform'),
            ('fn open() { platform::stream::open(); }', 'core-platform'),
            ('fn open() -> platform::Stream { todo!() }', 'core-platform'),
            ('mod platform;', 'core-platform'),
        ]
        for path in (self.source, self.contract):
            original = path.read_text()
            for source, rule in cases:
                with self.subTest(path=path.relative_to(self.root), source=source):
                    path.write_text(source)
                    output = self.check_gate(1, f'[{rule}]')
                    self.assertIn(str(path.relative_to(self.root)), output)
            path.write_text(original)

    def test_multiline_target_os_fails(self):
        cases = [
            '#[cfg(target_os = "android")] fn os() {}',
            '#![cfg(\n target_os = "android"\n)]',
            '#[cfg(\n all(feature = "jni",\n target_os = "android")\n)] fn os() {}',
            '#[cfg(any(test, all(\n target_os = "linux", feature = "host")))] fn os() {}',
            '#[cfg_attr(\n all(test, target_os = "android"), allow(dead_code)\n)] fn os() {}',
            'fn os() -> bool { cfg!(\n any(test, target_os = "android")\n) }',
            'fn forward() { select!(target_os = "android"); }',
        ]
        for path in (self.source, self.contract):
            original = path.read_text()
            for source in cases:
                with self.subTest(path=path.relative_to(self.root), source=source):
                    path.write_text(source)
                    self.check_gate(1, '[core-target-os]')
            path.write_text(original)

    def test_macro_definitions_and_unparsable_sources_are_rejected(self):
        cases = [
            ('macro_rules! only { () => { #[cfg(target_os = "android")] fn os() {} }; }',
             'core-macro-definition'),
            ('#[macro_export] macro_rules! m { () => {} }', 'core-macro-definition'),
            ('#[cfg(test)] mod t { macro_rules! m { () => {} } }', 'core-macro-definition'),
            # `macro` 2.0 parses as ERROR nodes; the gate must fail instead of passing silently.
            ('pub macro m { () => { () } }', 'core-parse-error'),
        ]
        for path in (self.source, self.contract):
            original = path.read_text()
            for source, rule in cases:
                with self.subTest(path=path.relative_to(self.root), source=source):
                    path.write_text(source)
                    self.check_gate(1, f'[{rule}]')
            path.write_text(original)

    def test_comments_strings_and_platform_values_are_allowed(self):
        self.source.write_text('''
//! jni_sys::JNIEnv libc::close crate::platform carplay_media
/* #[cfg(target_os = "android")] */
const NOTE: &str = r#"jni_sys libc carplay_android #[cfg(target_os = "android")]"#;
#[cfg(test)]
fn describe() {
    let platform = "JNIEnv";
    assert_eq!(platform, "JNIEnv");
}
''')
        self.check_gate(0, 'portability ratchet ok')

    def test_ordinary_names_are_not_target_os_selection(self):
        self.source.write_text(
            'fn ordinary() { let target_os = "metadata"; let _ = target_os; }\n'
            'struct S { target_os: u32 }\n'
            'fn takes(target_os: i32) -> i32 { target_os }\n'
        )
        self.check_gate(0, 'portability ratchet ok')

    def test_android_files_are_not_scanned(self):
        for file in ('src/platform/adapter.rs', 'tests/contract.rs'):
            path = self.root / 'native/android' / file
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('''
use jni_sys::JNIEnv;
use carplay_media::platform;
#[cfg(
    target_os = "android"
)]
unsafe fn close(fd: i32) { libc::close(fd); }
''')
        self.check_gate(0, 'scanned 2 Rust files; allowlist=0; violations=0')

    def test_no_platform_exclusion_inside_core(self):
        path = self.source.parent / 'platform/adapter.rs'
        path.parent.mkdir()
        path.write_text('use jni_sys::JNIEnv;')
        self.check_gate(1, 'native/core/src/platform/adapter.rs [core-jni]')

    def test_missing_source_roots_fail(self):
        for name in ('native/core', 'native/core/src', 'native/core/tests'):
            with self.subTest(name=name):
                path = self.root / name
                saved = self.root / 'saved-root'
                path.rename(saved)
                self.check_gate(1, f'missing source root {name}')
                saved.rename(path)

    def test_missing_entry_fails_even_with_other_rust_sources(self):
        self.source.rename(self.source.with_name('owner.rs'))
        self.check_gate(1, 'missing core entry native/core/src/lib.rs')

    def test_empty_contract_source_tree_fails(self):
        self.contract.unlink()
        self.check_gate(1, 'no Rust sources in native/core/tests')

    def test_missing_allowlist_fails(self):
        self.allowlist.unlink()
        self.check_gate(1, 'missing config/portability/core-portability-allowlist.txt')

    def test_allowlist_cannot_hide_dependencies(self):
        self.source.write_text('use jni_sys::JNIEnv;')
        self.allowlist.write_text('native/core/src/lib.rs\n')
        self.check_gate(1, 'must remain empty')


if __name__ == '__main__':
    unittest.main()
