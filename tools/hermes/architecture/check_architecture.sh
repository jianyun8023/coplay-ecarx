#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../../.."
ast-grep test --skip-snapshot-tests
cargo test --quiet --locked --manifest-path tools/hermes/Cargo.toml architecture::
ast-grep scan native shared/src app/src samples/maphost/src
cargo run --quiet --locked --manifest-path tools/hermes/Cargo.toml -- architecture
