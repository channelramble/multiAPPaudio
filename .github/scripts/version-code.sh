#!/usr/bin/env bash
# Prints the versionCode a version gets, the same rule as versionCodeOf in app/build.gradle.kts:
# 0.6.0-rc3 -> 600003, 0.6.0 -> 600999, 0.6.0-dev -> 600000. Each test build installs over the
# one before and the release over all of them.
#   usage: version-code.sh <version or tag>
set -euo pipefail
v="${1#v}"
if [[ ! "$v" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)(-rc([0-9]+)|-dev)?$ ]]; then
  echo "version-code.sh: $1 isn't x.y.z or x.y.z-rcN" >&2
  exit 1
fi
major=$((10#${BASH_REMATCH[1]}))
minor=$((10#${BASH_REMATCH[2]}))
patch=$((10#${BASH_REMATCH[3]}))
suffix="${BASH_REMATCH[4]}"
rc="${BASH_REMATCH[5]}"
if [ "$suffix" = "-dev" ]; then
  stage=0
elif [ -z "$suffix" ]; then
  stage=999
else
  stage=$((10#$rc))
  if ((stage < 1 || stage > 998)); then
    echo "version-code.sh: rc$rc is out of range (1-998)" >&2
    exit 1
  fi
fi
if ((minor > 99 || patch > 99)); then
  echo "version-code.sh: minor and patch must be under 100 in $1" >&2
  exit 1
fi
echo $((major * 10000000 + minor * 100000 + patch * 1000 + stage))
