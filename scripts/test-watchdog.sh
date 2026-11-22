#!/usr/bin/env bash
# Usage: scripts/test-watchdog.sh :common:testDebugUnitTest --tests '...'
# STARTUP_SECS=900 (before first test), NO_PROGRESS_SECS=60 (during tests),
# TOTAL_SECS=2400 (whole invocation, 0 to disable),
# ARTIFACT_DIR=build/test-watchdog, JAVA_BIN_DIR (optional, contains jcmd).
# The invocation uses a single-use Gradle daemon so the wrapper can stop only its own process group.
set -eu
repo_root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$repo_root"
exec python3 scripts/test-watchdog.py "$@"
