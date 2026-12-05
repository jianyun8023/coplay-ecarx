#!/usr/bin/env bash
set -euo pipefail

kind=${1:-}
case "$kind" in
  host-core)
    paths=(native shared/src/main/jni mise.toml gradle/native-core-tests.gradle)
    ;;
  rust-android)
    abi=${2:?rust-android needs an ABI}
    kind="rust-android-$abi"
    paths=(native shared/src/main/jni shared/rust-android-inputs.gradle
      scripts/check_rust_android_native.sh tools/hermes mise.toml)
    ;;
  *)
    echo "usage: $0 host-core | rust-android <abi>" >&2
    exit 2
    ;;
esac

digest=$(git ls-tree -r HEAD -- "${paths[@]}" | sha256sum | cut -c1-40)
printf '%s-%s-%s\n' "$kind" "$(uname -s)" "$digest"
