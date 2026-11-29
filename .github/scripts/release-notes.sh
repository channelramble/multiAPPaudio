#!/usr/bin/env bash
# Writes a release's notes to stdout: .github/release-notes.md with {{TAG}} filled in, so the
# install commands download this very build and the README link is the README it shipped with,
# then the checksums to verify the download. A test build (a tag with a suffix) gets a banner
# saying so, since it isn't what releases/latest serves.
#   usage: release-notes.sh <tag> <apk sha-256> <certificate sha-256> <stable|one-off>
set -euo pipefail
tag="$1" apk_sha="$2" cert="$3" signing="$4"
if [ -z "$apk_sha" ] || [ -z "$cert" ]; then
  echo "::error::release-notes.sh needs the APK and certificate checksums" >&2
  exit 1
fi
case "$tag" in *-*) test_build=true ;; *) test_build=false ;; esac

# A full release drops the part meant for testers, so it can't ship in the release notes by mistake.
if [ "$test_build" = true ]; then
  source_notes="$(cat .github/release-notes.md)"
else
  source_notes="$(sed '/<!-- Test builds only/,/<!-- End of the test-build part. -->/d' .github/release-notes.md)"
fi
# Bash's own replacement: CI's ShellCheck fails sed on a here-string (SC2001). The replacement is
# unquoted because macOS's bash 3.2 would keep the quotes; a tag has no & for bash 5.2 to expand.
notes="${source_notes//"{{TAG}}"/$tag}"
if grep -q '{{' <<< "$notes"; then
  echo "::error::A placeholder is left in .github/release-notes.md: $(grep -m1 '{{' <<< "$notes")" >&2
  exit 1
fi
if [ "$test_build" = true ] && grep -q 'releases/latest/download' <<< "$notes"; then
  echo "::error::A test build's notes point at releases/latest, which serves the last full release, not $tag" >&2
  exit 1
fi

if [ "$test_build" = true ]; then
  echo "> **This is a test build, $tag, not the current release.** It's for trying fixes before they"
  echo "> ship. The commands below install this build. To check which version is on the phone, open"
  echo "> its App info page (Settings > Apps > Multi-App Audio): it should say version ${tag#v}."
  echo
fi
printf '%s\n' "$notes"
echo
echo "### Verification"
echo
echo "- APK SHA-256: \`$apk_sha\`"
echo "- Signing certificate SHA-256: \`$cert\`"
if [ "$signing" = "one-off" ]; then
  echo "- Signed with a one-off key generated for this build. A later release signed"
  echo "  with a different key won't install over this one; uninstall first in that case."
fi
