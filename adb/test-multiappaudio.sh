#!/bin/sh
# Runs multiappaudio.sh against a fake adb that records what it's asked and answers like a phone,
# and checks the commands each subcommand sends, Motorola included. No device needed.
#   usage: adb/test-multiappaudio.sh
set -eu

here=$(cd "$(dirname "$0")" && pwd)
script="$here/multiappaudio.sh"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/bin"

# The fake adb. FAKE_DEVICES, FAKE_MANUFACTURER, FAKE_SDK, FAKE_PACKAGES, FAKE_SYSTEM_PACKAGES and
# FAKE_MISSING (packages appops refuses) describe the phone; each call is appended to FAKE_LOG.
cat > "$work/bin/adb" <<'FAKE'
#!/bin/sh
echo "$*" >> "$FAKE_LOG"
state="$FAKE_LOG.appops"
case "$*" in
    devices)
        echo "List of devices attached"
        i=0
        while [ "$i" -lt "$FAKE_DEVICES" ]; do printf 'serial%s\tdevice\n' "$i"; i=$((i + 1)); done ;;
    get-state)
        if [ "$FAKE_DEVICES" -eq 1 ] || { [ "$FAKE_DEVICES" -gt 1 ] && [ -n "${ANDROID_SERIAL:-}" ]; }; then
            echo device
        else
            echo "error: no devices/emulators found" >&2; exit 1
        fi ;;
    "shell getprop ro.product.manufacturer") echo "$FAKE_MANUFACTURER" ;;
    "shell getprop ro.build.version.sdk") echo "$FAKE_SDK" ;;
    "shell pm list packages "*)
        for last; do :; done
        case "$*" in
            *" -s "*) pool=$FAKE_SYSTEM_PACKAGES ;;
            *) pool="$FAKE_PACKAGES $FAKE_SYSTEM_PACKAGES" ;;
        esac
        for p in $pool; do if [ "$p" = "$last" ]; then echo "package:$p"; fi; done ;;
    "shell cmd appops set "*)
        set -- $*
        for p in $FAKE_MISSING; do
            if [ "$p" = "$5" ]; then echo "Error: Unknown package: $5" >&2; exit 255; fi
        done
        echo "$5 $6 $7" >> "$state" ;;
    "shell cmd appops get "*)
        set -- $*
        mode=$(grep "^$5 $6 " "$state" 2>/dev/null | tail -n 1 | cut -d' ' -f3)
        echo "$6: ${mode:-default}; time=+1s ago" ;;
esac
FAKE
chmod +x "$work/bin/adb"

failures=0
fail() { echo "FAIL ($name): $*" >&2; failures=$((failures + 1)); }

# A phone as each test starts: one Pixel on Android 16 with the app installed.
fresh() {
    name=$1
    export FAKE_DEVICES=1 FAKE_MANUFACTURER=Google FAKE_SDK=36 FAKE_MISSING=""
    export FAKE_PACKAGES="io.github.channelramble.multiappaudio" FAKE_SYSTEM_PACKAGES=""
    unset ANDROID_SERIAL
    export FAKE_LOG="$work/log"
    : > "$FAKE_LOG"
    rm -f "$FAKE_LOG.appops"
}

# SH=dash or SH=bash runs the script under that shell instead of sh.
run() {
    set +e
    PATH="$work/bin:$PATH" "${SH:-sh}" "$script" "$@" > "$work/out" 2>&1
    status=$?
    set -e
}

sent() { grep -qxF "$1" "$FAKE_LOG" || fail "didn't send: $1"; }
never_sent() { if grep -qF "$1" "$FAKE_LOG"; then fail "sent: $1"; fi; }
said() { grep -qF "$1" "$work/out" || fail "didn't say: $1"; }
exited() { [ "$status" -eq "$1" ] || fail "exit status $status, expected $1"; }
in_order() {
    a=$(grep -nxF "$1" "$FAKE_LOG" | head -n 1 | cut -d: -f1)
    b=$(grep -nxF "$2" "$FAKE_LOG" | head -n 1 | cut -d: -f1)
    if [ -z "$a" ] || [ -z "$b" ] || [ "$a" -ge "$b" ]; then fail "'$1' should come before '$2'"; fi
}

fresh "passthrough sets and reads back each app"
run passthrough com.google.android.youtube com.example.player
exited 0
sent "shell cmd appops set com.google.android.youtube TAKE_AUDIO_FOCUS ignore"
sent "shell cmd appops get com.google.android.youtube TAKE_AUDIO_FOCUS"
sent "shell cmd appops set com.example.player TAKE_AUDIO_FOCUS ignore"
said "com.google.android.youtube: TAKE_AUDIO_FOCUS: ignore"
said "svc power reboot"

fresh "a package that can't be set doesn't stop the rest"
export FAKE_MISSING="com.typo"
run passthrough com.a com.typo com.b
exited 1
sent "shell cmd appops set com.a TAKE_AUDIO_FOCUS ignore"
sent "shell cmd appops set com.b TAKE_AUDIO_FOCUS ignore"
said "not set for: com.typo"

fresh "a name that isn't a package changes nothing"
run mute com.example.app youtube
exited 1
never_sent "appops set"
said "not a package name: youtube"

fresh "undo restores Android's own defaults"
run unpassthrough com.google.android.youtube
sent "shell cmd appops set com.google.android.youtube TAKE_AUDIO_FOCUS foreground"
export FAKE_SDK=35
run unpassthrough com.google.android.youtube
sent "shell cmd appops set com.google.android.youtube TAKE_AUDIO_FOCUS allow"
run unmute com.google.android.youtube
sent "shell cmd appops set com.google.android.youtube PLAY_AUDIO allow"

fresh "setup-app grants everything the README's setup does"
run setup-app
exited 0
sent "shell pm grant io.github.channelramble.multiappaudio android.permission.POST_NOTIFICATIONS"
sent "shell pm grant io.github.channelramble.multiappaudio android.permission.DUMP"
sent "shell pm grant io.github.channelramble.multiappaudio android.permission.PACKAGE_USAGE_STATS"
sent "shell cmd notification allow_listener io.github.channelramble.multiappaudio/io.github.channelramble.multiappaudio.MediaListener"
sent "shell cmd statusbar add-tile io.github.channelramble.multiappaudio/.MixerTileService"
said "svc power reboot"
if grep -qF "Multi-volume" "$work/out"; then fail "warned about Multi-volume on a Pixel"; fi

fresh "setup-app on Android 12 has no notification permission to grant"
export FAKE_SDK=31
run setup-app
exited 0
never_sent "POST_NOTIFICATIONS"
sent "shell pm grant io.github.channelramble.multiappaudio android.permission.DUMP"

fresh "setup-app needs the app"
export FAKE_PACKAGES=""
run setup-app
exited 1
never_sent "pm grant"
said "install the Multi-App Audio app first"

fresh "setup-app on a Motorola warns about Multi-volume"
export FAKE_MANUFACTURER=motorola FAKE_SYSTEM_PACKAGES="com.motorola.dynamicvolume"
run setup-app
exited 0
said "Motorola's Multi-volume is on this phone: turn it off"

fresh "an app merely named like Multi-volume isn't Motorola's"
export FAKE_PACKAGES="io.github.channelramble.multiappaudio com.motorola.dynamicvolume"
run setup-app
if grep -qF "Multi-volume" "$work/out"; then fail "warned about a non-system Multi-volume"; fi

fresh "enable writes the setting, then restarts the normal way"
# shellcheck disable=SC3044 # "enable" is multiappaudio.sh's subcommand here, not bash's builtin
run enable --reboot
exited 0
in_order "shell settings put system multi_audio_focus_enabled 1" "shell svc power reboot"
if grep -qxF "reboot" "$FAKE_LOG"; then fail "used plain adb reboot"; fi

fresh "enable on a Motorola explains Smart Connect and changes nothing"
export FAKE_MANUFACTURER=motorola
# shellcheck disable=SC3044 # as above
run enable --reboot
exited 1
never_sent "settings put"
never_sent "svc power reboot"
said "Smart Connect"
said "passthrough"

fresh "status on a Motorola says the setting needs Smart Connect"
export FAKE_MANUFACTURER=motorola
run status com.google.android.youtube
exited 0
said "(Motorola: only applied while Smart Connect shows a desktop)"
sent "shell cmd appops get com.google.android.youtube TAKE_AUDIO_FOCUS"

fresh "two devices need ANDROID_SERIAL"
export FAKE_DEVICES=2
run passthrough com.google.android.youtube
exited 1
said "more than one device"
never_sent "appops set"
export ANDROID_SERIAL=serial1
run passthrough com.google.android.youtube
exited 0
sent "shell cmd appops set com.google.android.youtube TAKE_AUDIO_FOCUS ignore"

if [ "$failures" -gt 0 ]; then
    echo "$failures check(s) failed" >&2
    exit 1
fi
echo "multiappaudio.sh: all checks passed"
