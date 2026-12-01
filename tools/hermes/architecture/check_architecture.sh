#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../../.."
rm -f build/reports/hermes/architecture.json
ast-grep test --skip-snapshot-tests
cargo test --quiet --locked --manifest-path tools/hermes/Cargo.toml architecture::
ast-grep scan native shared/src app/src tools scripts build.gradle.kts settings.gradle.kts app/build.gradle.kts
cargo run --quiet --locked --manifest-path tools/hermes/Cargo.toml -- architecture
