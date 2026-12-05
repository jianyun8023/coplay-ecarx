#!/usr/bin/env bash
set -euo pipefail

missing_packages() {
  missing=()
  for package in "$@"; do
    directory=${package//;/\/}
    if [[ ! -f "$ANDROID_HOME/$directory/package.xml" ]]; then
      missing+=("$package")
    fi
  done
}

missing_packages "$@"
if (( ${#missing[@]} == 0 )); then
  exit 0
fi

if [[ ${GITHUB_ACTIONS:-} == true ]]; then
  for attempt in 1 2 3; do
    sdkmanager --sdk_root="$ANDROID_HOME" --install "${missing[@]}" < <(yes) || true
    missing_packages "$@"
    if (( ${#missing[@]} == 0 )); then
      exit 0
    fi
    echo "Android SDK install attempt $attempt left: ${missing[*]}" >&2
  done
else
  sdkmanager --sdk_root="$ANDROID_HOME" --install "${missing[@]}"
  missing_packages "$@"
fi

for package in "${missing[@]}"; do
  echo "Android SDK package was not installed: $package" >&2
done
if (( ${#missing[@]} > 0 )); then
  exit 1
fi
