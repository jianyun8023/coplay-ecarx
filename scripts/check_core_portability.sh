#!/usr/bin/env bash
# Portability ratchet for the Rust core.
#
# Goal: an OS port should only add a platform layer, with an empty diff in the core. The two
# conditions that can be checked statically today are:
#   1. core files (everything outside native/src/platform) do not reference JNI types;
#   2. core files do not carry `cfg(... target_os ...)`.
#
# The remaining debt is listed in config/portability/core-portability-allowlist.txt. The list may
# only shrink: a new offender fails the gate, and an entry that no longer offends fails it too, so
# a resolved refactor has to record its progress instead of silently regressing later.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

ALLOWLIST="config/portability/core-portability-allowlist.txt"
if [ ! -f "$ALLOWLIST" ]; then
  echo "portability: missing $ALLOWLIST"
  exit 1
fi

jni_files() {
  grep -rlE 'jni_sys|JNIEnv' native/src --include='*.rs' | grep -v '^native/src/platform/' || true
}
cfg_files() {
  grep -rlE 'cfg\([^)]*target_os' native/src --include='*.rs' | grep -v '^native/src/platform/' || true
}

verify_tmp="$(mktemp -d)"
trap 'rm -rf "$verify_tmp"' EXIT
current="$verify_tmp/current.txt"
allowlist_sorted="$verify_tmp/allowlist.txt"
{ jni_files; cfg_files; } | sort -u > "$current"

sort -u "$ALLOWLIST" > "$allowlist_sorted"

added="$(comm -13 "$allowlist_sorted" "$current")"
resolved="$(comm -23 "$allowlist_sorted" "$current")"
jni_count="$(jni_files | wc -l | tr -d ' ')"
cfg_count="$(cfg_files | wc -l | tr -d ' ')"
allow_count="$(wc -l < "$allowlist_sorted" | tr -d ' ')"

echo "portability: core debt files=$allow_count (jni outside platform=$jni_count, cfg outside platform=$cfg_count)"

status=0
if [ -n "$added" ]; then
  echo "FAIL: new core file depends on JNI or target-specific cfg; move it into native/src/platform:"
  printf '%s\n' "$added" | sed 's/^/  + /'
  status=1
fi
if [ -n "$resolved" ]; then
  echo "FAIL: these allowlist entries no longer offend; delete them so the ratchet keeps its value:"
  printf '%s\n' "$resolved" | sed 's/^/  - /'
  status=1
fi
if [ "$status" -eq 0 ]; then
  echo "portability ratchet ok"
fi
exit "$status"
