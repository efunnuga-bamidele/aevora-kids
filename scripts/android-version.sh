#!/usr/bin/env bash
# Android versionName and versionCode from a release tag, so every release installs as an upgrade.
# Usage: scripts/android-version.sh <tag>      prints "versionName=X.Y.Z" and "versionCode=N" (GITHUB_OUTPUT format)
#        scripts/android-version.sh --self-test
# vMAJOR.MINOR.PATCH with an optional -suffix: versionName MAJOR.MINOR.PATCH, versionCode MAJOR*10000 + MINOR*100 + PATCH.
# MINOR and PATCH must be below 100, or two tags could share a versionCode.
set -euo pipefail

derive() {
  local tag=$1
  if ! [[ $tag =~ ^v([0-9]+)\.([0-9]+)\.([0-9]+)(-[0-9A-Za-z._+-]+)?$ ]]; then
    echo "error: tag '$tag' is not vMAJOR.MINOR.PATCH with an optional -suffix" >&2
    return 1
  fi
  local major=$((10#${BASH_REMATCH[1]})) minor=$((10#${BASH_REMATCH[2]})) patch=$((10#${BASH_REMATCH[3]}))
  if [ "${#BASH_REMATCH[1]}" -gt 5 ] || [ "$minor" -ge 100 ] || [ "$patch" -ge 100 ]; then
    echo "error: tag '$tag': MINOR and PATCH must be below 100 and MAJOR at most 5 digits" >&2
    return 1
  fi
  local code=$((major * 10000 + minor * 100 + patch))
  # Android's versionCode limit.
  if [ "$code" -gt 2100000000 ] || [ "$code" -lt 1 ]; then
    echo "error: tag '$tag' gives versionCode $code, outside 1..2100000000" >&2
    return 1
  fi
  echo "versionName=$major.$minor.$patch"
  echo "versionCode=$code"
}

self_test() {
  local fails=0 got
  expect() {
    got=$(derive "$1" 2>/dev/null | tr '\n' ' ') || got=error
    if [ "$got" = "$2" ]; then echo "ok   $1 -> $got"; else echo "FAIL $1 -> '$got', expected '$2'"; fails=$((fails + 1)); fi
  }
  expect v0.1.2 'versionName=0.1.2 versionCode=102 '
  expect v1.2.3-rc1 'versionName=1.2.3 versionCode=10203 '
  expect v0.1.1 'versionName=0.1.1 versionCode=101 '
  expect v2.0.0 'versionName=2.0.0 versionCode=20000 '
  expect v1.99.99 'versionName=1.99.99 versionCode=19999 '
  expect v0.10.0-beta.2 'versionName=0.10.0 versionCode=1000 '
  expect v0.01.02 'versionName=0.1.2 versionCode=102 '
  expect vfoo error
  expect v1.2 error
  expect 1.2.3 error
  expect v1.2.3.4 error
  expect v1.100.0 error
  expect v1.2.100 error
  expect v1.2.3- error
  expect v0.0.0 error
  expect '' error
  [ "$fails" -eq 0 ] && echo "self-test passed" || { echo "self-test: $fails failed"; return 1; }
}

case "${1:-}" in
  --self-test) self_test ;;
  '') echo "usage: $0 <tag> | --self-test" >&2; exit 2 ;;
  *) derive "$1" ;;
esac
