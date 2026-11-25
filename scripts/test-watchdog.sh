#!/usr/bin/env bash
set -eu
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$repo_root"
exec python3 scripts/test-watchdog.py "$@"
