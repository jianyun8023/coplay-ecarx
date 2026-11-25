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
rule:
  kind: identifier
  regex: '^target_os$'
  inside:
    any:
      - kind: attribute
        has: { kind: identifier, regex: '^(cfg|cfg_attr)$' }
      - kind: macro_invocation
        has: { field: macro, regex: '(^|::)cfg$' }
    stopBy: end
message: Move target_os selection into the platform crate.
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
print('portability ratchet ok')
PY
