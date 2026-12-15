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
  robolectric)
    digest=$({
      git grep -hoE 'org\.robolectric:robolectric:[0-9.]+' -- '*.gradle' '*.gradle.kts'
      git grep -hoE 'sdk *= *\[?[0-9][0-9, ]*\]?' -- ':(glob)*/src/test*/**' | grep -oE '[0-9]+'
    } | sort -u | sha256sum | cut -c1-40)
    printf '%s-%s-%s\n' "$kind" "$(uname -s)" "$digest"
    exit 0
    ;;
  *)
    echo "usage: $0 host-core | rust-android <abi> | robolectric" >&2
    exit 2
    ;;
esac

digest=$(git ls-tree -r HEAD -- "${paths[@]}" | sha256sum | cut -c1-40)
printf '%s-%s-%s\n' "$kind" "$(uname -s)" "$digest"
