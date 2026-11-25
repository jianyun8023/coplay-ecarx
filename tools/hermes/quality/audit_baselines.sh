#!/usr/bin/env bash
set -uo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../../.."
rm -f build/reports/hermes/app-lint-baseline.json build/reports/hermes/shared-lint-baseline.json
for module in app shared; do
  rm -f "$module/build/reports/lint-full-debug.xml" "$module/build/reports/lint-full-release.xml"
done
status=0
for variant in debug release; do
  tasks=":app:lintDebug :shared:lintDebug"
  if [[ "$variant" == release ]]; then tasks=":app:lintRelease :shared:lintRelease"; fi
  ./gradlew -I tools/hermes/quality/lint-audit.init.gradle -PhermesLintVariant="$variant" $tasks --continue --no-configuration-cache || status=1
done
cargo run --quiet --locked --manifest-path tools/hermes/Cargo.toml -- lint-baselines || status=1
exit "$status"
