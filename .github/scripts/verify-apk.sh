#!/usr/bin/env bash
# Checks a signed release APK before it's published, and lays out the files to upload: the
# signature verifies, it's signed with the pinned release key (SIGNING=stable), and its version
# is the one the tag asks for. Used by release.yml, and by build.yml's dry run, so a broken check
# shows up on an ordinary push instead of while publishing.
#   usage: verify-apk.sh <apk>
#   env:   TAG, SIGNING (stable or one-off), MMA_VERSION_NAME, ANDROID_HOME
# Writes MultiAppAudio-$TAG.apk (and .sha256), MultiAppAudio.apk and signature.txt to the current
# folder, and APK and CERT_SHA256 to $GITHUB_ENV.
set -euo pipefail
apk="$1"
here="$(cd "$(dirname "$0")" && pwd)"
[ -f "$apk" ] || { echo "::error::No APK at $apk"; exit 1; }

# The newest stable build-tools: a preview (36.0.0-rc1) can be broken.
installed=("$ANDROID_HOME"/build-tools/*)
bt="$(printf '%s\n' "${installed[@]##*/}" | grep -E '^[0-9]+\.[0-9]+\.[0-9]+$' | sort -V | tail -n 1 || true)"
[ -n "$bt" ] || { echo "::error::No stable build-tools in $ANDROID_HOME/build-tools"; exit 1; }
tools="$ANDROID_HOME/build-tools/$bt"

"$tools/apksigner" verify --verbose --print-certs "$apk" > signature.txt
cat signature.txt
cert="$(grep -m1 'certificate SHA-256 digest' signature.txt | awk '{print $NF}' || true)"
[ -n "$cert" ] || { echo "::error::apksigner printed no certificate"; exit 1; }
if [ "$SIGNING" = "stable" ]; then
  expected="$(tr -d '[:space:]' < .github/signing-cert.sha256)"
  if [ "$cert" != "$expected" ]; then
    echo "::error::Signing certificate $cert does not match the pinned $expected (.github/signing-cert.sha256)."
    exit 1
  fi
fi

# The whole output to a file first: cutting the pipe short would fail the step under pipefail.
"$tools/aapt2" dump badging "$apk" > badging.txt
name="$(sed -n "s/^package: .* versionName='\([^']*\)'.*/\1/p" badging.txt)"
code="$(sed -n "s/^package: .* versionCode='\([0-9]*\)'.*/\1/p" badging.txt)"
want="$("$here/version-code.sh" "$MMA_VERSION_NAME")"
if [ "$name" != "$MMA_VERSION_NAME" ] || [ "$code" != "$want" ]; then
  echo "::error::The APK is version '$name' ($code), but $TAG needs $MMA_VERSION_NAME ($want)."
  exit 1
fi
echo "Version $name, versionCode $code, signed by $cert"

out="MultiAppAudio-$TAG.apk"
cp "$apk" "$out"
if command -v sha256sum > /dev/null; then sha256sum "$out" > "$out.sha256"; else shasum -a 256 "$out" > "$out.sha256"; fi
# The same file under a fixed name, so releases/latest/download/MultiAppAudio.apk always works.
cp "$apk" MultiAppAudio.apk
{
  echo "APK=$out"
  echo "CERT_SHA256=$cert"
} >> "${GITHUB_ENV:-/dev/null}"
