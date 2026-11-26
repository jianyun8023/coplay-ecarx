#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
cd "$ROOT"
mkdir -p build/reports/detekt
sources=()
for module in shared app samples/maphost; do
  for variant in main debug release test androidTest testCore testCoreInternal testCoreShadows; do
    for language in kotlin java; do
      path="$module/src/$variant/$language"
      if [[ -d "$path" ]]; then sources+=("$path"); fi
    done
  done
done
input=$(IFS=:; printf '%s' "${sources[*]}")
exec detekt-cli \
  --build-upon-default-config \
  --config "$ROOT/tools/hermes/quality/detekt.yml" \
  --parallel \
  --fail-on-severity Info \
  --input "$input" \
  --report "checkstyle:$ROOT/build/reports/detekt/detekt.xml" \
  --report "sarif:$ROOT/build/reports/detekt/detekt.sarif"
