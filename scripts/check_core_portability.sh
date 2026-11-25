#!/usr/bin/env bash
# Core source and contract tests must stay independent of Android/JNI and OS selection.
# Use the existing Rust parser so comments, strings and multiline cfg stay unambiguous.
# This source gate does not replace Cargo dependency-graph or cross-platform build checks.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/.."
exec python -B - <<'PY'
import json
from pathlib import Path
import subprocess
import sys

roots = (Path('native/core/src'), Path('native/core/tests'))
for directory in (Path('native/core'), *roots):
    if not directory.is_dir():
        sys.exit(f'portability: missing source root {directory}')
if not (roots[0] / 'lib.rs').is_file():
    sys.exit('portability: missing core entry native/core/src/lib.rs')

sources = []
for directory in roots:
    files = sorted(path for path in directory.rglob('*.rs') if path.is_file())
    if not files:
        sys.exit(f'portability: no Rust sources in {directory}')
    sources.extend(str(path) for path in files)

allowlist = Path('config/portability/core-portability-allowlist.txt')
if not allowlist.is_file():
    sys.exit(f'portability: missing {allowlist}')
if allowlist.read_text().strip():
    sys.exit(f'portability: {allowlist} must remain empty; move platform dependencies into native/android')

rules = r'''
id: core-jni
language: Rust
severity: error
rule:
  any:
    - kind: identifier
    - kind: type_identifier
  regex: '^(jni_sys|jni|JNIEnv|JavaVM|JNI_OnLoad|Java_.*)$'
message: Move JNI types and entry points into native/android.
---
id: core-libc
language: Rust
severity: error
rule:
  kind: identifier
  regex: '^libc$'
message: Move direct libc use into native/android.
---
id: core-platform
language: Rust
severity: error
rule:
  any:
    - all:
        - kind: identifier
        - regex: '^(carplay_android|carplay_media)$'
    - all:
        - kind: identifier
        - regex: '^platform$'
        - any:
            - inside: { kind: scoped_identifier }
            - inside: { kind: scoped_type_identifier }
            - inside: { kind: scoped_use_list }
            - inside: { kind: use_declaration, stopBy: end }
            - inside: { kind: mod_item }
message: Dependencies must point from the platform crate to carplay_core, never back to platform.
---
id: core-target-os
language: Rust
severity: error
# Only a cfg attribute or a cfg! macro selects an OS; anchored on the `( target_os =` shape so a
# plain `let target_os` is not a false positive. Macro definitions are rejected separately, so a
# cfg hidden in an unexpanded macro body cannot exist in the core.
rule:
  kind: identifier
  regex: '^target_os$'
  any:
    - inside:
        any:
          - kind: attribute
            has: { kind: identifier, regex: '^(cfg|cfg_attr)$' }
          - kind: macro_invocation
            has: { field: macro, regex: '(^|::)cfg$' }
        stopBy: end
    # Named arguments only exist inside a macro call, so this cannot match ordinary code.
    - all:
        - inside: { kind: macro_invocation, stopBy: end }
        - follows: { regex: '^\($' }
        - precedes: { regex: '^=$' }
message: Move target_os selection into the platform crate.
---
id: core-macro-definition
language: Rust
severity: error
rule:
  kind: macro_definition
message: Do not define macros in the portable core; write a function or put the macro in native/android. Token-tree bodies cannot be checked for cfg or #[path].
---
id: core-parse-error
language: Rust
severity: error
# An unparsable file hides its contents from every other rule (e.g. `macro` 2.0 items become ERROR
# nodes). Fail instead of silently passing.
rule:
  kind: ERROR
message: The core source is not valid Rust this gate can analyze; fix the syntax or extend the gate.
'''

# Explicit files also cover ignored/hidden Rust sources; scan failures are never treated as clean.
scan = subprocess.run(
    ['ast-grep', 'scan', '--inline-rules', rules, '--json=compact', *sources],
    text=True, capture_output=True,
)
if scan.returncode not in (0, 1):
    sys.exit(f'portability: ast-grep failed ({scan.returncode}):\n{scan.stderr}')
findings = json.loads(scan.stdout)
offenders = sorted({(item['file'], item['ruleId']) for item in findings})
print(f'portability: scanned {len(sources)} Rust files; allowlist=0; violations={len(offenders)}')
if offenders:
    print('FAIL: move JNI, libc, platform references and target_os selection out of core:')
    for file, rule in offenders:
        print(f'  {file} [{rule}]')
    sys.exit(1)
if scan.returncode:
    sys.exit(f'portability: ast-grep failed without findings:\n{scan.stderr}')

# The source scan cannot see Cargo renames or transitive crates, so also walk the resolved
# dependency graph of carplay-core. Transitive libc (ring/getrandom) is allowed by policy; a JNI
# or platform-crate dependency is not.
if not Path('native/Cargo.toml').is_file():
    print('portability: dependency closure skipped (no native/Cargo.toml)')
    print('portability ratchet ok')
    sys.exit(0)
metadata = subprocess.run(
    ['cargo', 'metadata', '--format-version', '1', '--locked',
     '--manifest-path', 'native/Cargo.toml'],
    text=True, capture_output=True,
)
if metadata.returncode != 0:
    sys.exit(f'portability: cargo metadata failed ({metadata.returncode}):\n{metadata.stderr}')
data = json.loads(metadata.stdout)
names = {package['id']: package['name'] for package in data['packages']}
nodes = {node['id']: node for node in data['resolve']['nodes']}
core = next((id_ for id_, name in names.items() if name == 'carplay-core'), None)
if core is None:
    sys.exit('portability: carplay-core is missing from the workspace metadata')
banned = {'jni', 'jni-sys', 'carplay-android'}
seen, hits, stack = set(), set(), [core]
while stack:
    current = stack.pop()
    if current in seen:
        continue
    seen.add(current)
    for dep in nodes[current]['deps']:
        kinds = dep.get('dep_kinds') or [{'kind': None}]
        if all(kind.get('kind') in ('dev', 'build') for kind in kinds):
            continue
        name = names[dep['pkg']]
        if name in banned:
            hits.add(f'{names[current]} -> {name}')
        stack.append(dep['pkg'])
if hits:
    print('FAIL: the carplay-core dependency closure reaches JNI or the platform crate:')
    for hit in sorted(hits):
        print(f'  {hit}')
    sys.exit(1)
print(f'portability: carplay-core dependency closure clean ({len(seen)} packages)')
print('portability ratchet ok')
PY
