#!/usr/bin/env bash
set -eu
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$repo_root"
exec cargo run --quiet --locked --manifest-path tools/hermes/Cargo.toml -- test-watchdog "$@"
