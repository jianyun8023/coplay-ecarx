#!/usr/bin/env bash
# Bug-level Kotlin static analysis via the detekt CLI.
#
# detekt and JDK versions are managed by mise.toml.
#
# Scope: config/detekt/detekt.yml enables bug-level rules only (potential-bugs/coroutines/
# performance minus SpreadOperator) and disables the opinionated style/complexity/naming groups.
# It reports zero issues on the current tree, so it fails only on a NEW likely-bug pattern.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
mkdir -p build/reports/detekt
exec detekt-cli \
  --build-upon-default-config \
  --config "$ROOT/config/detekt/detekt.yml" \
  --parallel \
  --input "shared/src/main/kotlin,mobile/src/main/kotlin" \
  --report "txt:$ROOT/build/reports/detekt/detekt.txt" \
  --report "sarif:$ROOT/build/reports/detekt/detekt.sarif"
