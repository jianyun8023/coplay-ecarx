#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
mkdir -p build/reports/detekt
exec detekt-cli \
  --build-upon-default-config \
  --config "$ROOT/config/detekt/detekt.yml" \
  --parallel \
  --input "shared/src/main/kotlin,app/src/main/kotlin" \
  --report "txt:$ROOT/build/reports/detekt/detekt.txt" \
  --report "sarif:$ROOT/build/reports/detekt/detekt.sarif"
