#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."
ast-grep test --skip-snapshot-tests
node --test scripts/test_architecture_paths.mjs
ast-grep scan native/src shared/src mobile/src samples/maphost/src
