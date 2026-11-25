#!/usr/bin/env bash
set -euo pipefail

missing=()
for package in "$@"; do
  directory=${package//;/\/}
  if [[ ! -f "$ANDROID_HOME/$directory/package.xml" ]]; then
    missing+=("$package")
  fi
done
if (( ${#missing[@]} == 0 )); then
  exit 0
fi

if [[ ${GITHUB_ACTIONS:-} == true ]]; then
  sdkmanager --sdk_root="$ANDROID_HOME" --install "${missing[@]}" < <(yes)
else
  sdkmanager --sdk_root="$ANDROID_HOME" --install "${missing[@]}"
fi

for package in "${missing[@]}"; do
  directory=${package//;/\/}
  if [[ ! -f "$ANDROID_HOME/$directory/package.xml" ]]; then
    echo "Android SDK package was not installed: $package" >&2
    exit 1
  fi
done
