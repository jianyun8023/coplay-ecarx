#!/usr/bin/env bash
set -euo pipefail

if [[ "$#" -lt 2 ]]; then
  echo "usage: $0 <app|shared> <JUnit XML directory>..." >&2
  exit 2
fi
module=$1
shift
case "$module" in
  app|shared) ;;
  *) echo "unknown module: $module" >&2; exit 2 ;;
esac

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output="$ROOT/gradle/test-timings/$module.tsv"
tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT

find "$@" -name 'TEST-*.xml' -type f -print0 |
  xargs -0 grep -h -m1 -o '<testsuite name="[^"]*"[^>]* time="[0-9.]*"' |
  sed -E 's/<testsuite name="([^"]*)".* time="([0-9.]*)"/\1\t\2/' |
  awk -F'\t' '{ if (!($1 in t) || $2 > t[$1]) t[$1] = $2 } END { for (c in t) printf "%s\t%.3f\n", c, t[c] }' |
  LC_ALL=C sort > "$tmp"

if [[ ! -s "$tmp" ]]; then
  echo "no JUnit results found in: $*" >&2
  exit 1
fi
mv "$tmp" "$output"
trap - EXIT
echo "wrote $(wc -l < "$output" | tr -d ' ') classes to ${output#"$ROOT"/}"
