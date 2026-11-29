#!/bin/sh
# Multi-App Audio, ADB edition. Every command here is "set and forget": Android persists the
# result across reboots and app updates, so you only ever run each one once.
#
# Needs `adb` on your PATH and USB or wireless debugging enabled. Works on macOS/Linux, and on
# Windows through Git Bash or WSL. (All commands are also listed in the README if you'd rather
# type them yourself.) adb/test-multiappaudio.sh checks what each subcommand sends.
set -eu

APP=io.github.channelramble.multiappaudio
LISTENER=$APP/$APP.MediaListener
TILE=$APP/.MixerTileService
FIX_FLAG=android.media.audio.audio_focus_desktop
MULTI_VOLUME=com.motorola.dynamicvolume

usage() {
    cat <<'USAGE'
Usage: multiappaudio.sh <command> [args]

  setup-app                One-time grants for the companion app (per-app volume, helpers,
                           notification) and its Quick Settings tile
  passthrough PKG...       These apps never take audio focus: they don't pause others, aren't
                           paused by others, and Android Auto can't swap them out
  unpassthrough PKG...     Undo passthrough
  mute PKG...              Silence these apps completely
  unmute PKG...            Undo mute
  enable [--reboot]        Multi-app audio on (applies after one reboot, then forever). Not on
                           Motorola phones: they only use it while Smart Connect shows a desktop
  disable [--reboot]       Multi-app audio off (applies after one reboot)
  fix-flag on|off          Try Google's own fix for the focus-restore bug (reboot after;
                           newer builds may refuse it without root, which is harmless)
  status [PKG...]          Show the current state (and the modes of any PKGs given)

With more than one device connected, pick one: ANDROID_SERIAL=<serial> ./multiappaudio.sh ...

Example (YouTube keeps playing in Android Auto, alongside other apps):
  ./multiappaudio.sh setup-app
  ./multiappaudio.sh passthrough com.google.android.youtube
  ./multiappaudio.sh enable --reboot       (skip this one on a Motorola)
USAGE
}

die() { echo "error: $*" >&2; exit 1; }

need_device() {
    command -v adb >/dev/null 2>&1 || die "adb not found on PATH"
    # adb refuses to choose between devices, and would only say "no device" here.
    if [ -z "${ANDROID_SERIAL:-}" ]; then
        count=$(adb devices 2>/dev/null | awk 'NR > 1 && $2 == "device"' | wc -l | tr -d ' ')
        [ "$count" -le 1 ] || die "more than one device: pick one with ANDROID_SERIAL=<serial> (see adb devices)"
    fi
    [ "$(adb get-state 2>/dev/null || true)" = "device" ] ||
        die "no device (enable USB/wireless debugging and accept the prompt on the phone)"
}

# A system property, without the carriage return older adb versions add.
prop() { adb shell getprop "$1" | tr -d '\r'; }

sdk() {
    v=$(prop ro.build.version.sdk)
    case "$v" in '' | *[!0-9]*) echo 0 ;; *) echo "$v" ;; esac
}

is_motorola() { [ "$(prop ro.product.manufacturer | tr '[:upper:]' '[:lower:]')" = "motorola" ]; }

check_pkg() {
    echo "$1" | grep -Eq '^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$' || die "not a package name: $1"
}

reboot_tip() {
    echo "If you restart the phone, use the power menu or 'adb shell svc power reboot', not"
    echo "'adb reboot', which can lose what was just set."
}

# Motorola's own per-app volume clashes with the app's; only the system app is the real one.
multi_volume_warning() {
    if adb shell pm list packages -s "$MULTI_VOLUME" | tr -d '\r' | grep -qxF "package:$MULTI_VOLUME"; then
        echo "Motorola's Multi-volume is on this phone: turn it off (in Settings, search for"
        echo "\"Multi-volume\"). With both on, apps can go silent, over Bluetooth and in the car too."
    fi
}

# A normal restart. Plain `adb reboot` skips Android's shutdown steps, and app-op and permission
# changes are only written to disk a few seconds after they're made, so it can lose them.
maybe_reboot() {
    if [ "${1:-}" = "--reboot" ]; then
        echo "Restarting the phone..."
        adb shell svc power reboot
    else
        echo "Restart the phone once to apply it (or re-run with --reboot)."
    fi
}

# Sets an app-op for each package and reads it back. A package that can't be set (not installed,
# a typo) doesn't stop the others; the script fails at the end, naming it.
appop() { # op mode pkg...
    op=$1; mode=$2; shift 2
    [ $# -gt 0 ] || die "give at least one package name"
    for pkg in "$@"; do check_pkg "$pkg"; done
    failed=""
    for pkg in "$@"; do
        if adb shell cmd appops set "$pkg" "$op" "$mode"; then
            echo "$pkg: $(adb shell cmd appops get "$pkg" "$op" | tr -d '\r')"
        else
            echo "$pkg: couldn't set $op (is it installed?)" >&2
            failed="$failed $pkg"
        fi
    done
    reboot_tip
    [ -z "$failed" ] || die "not set for:$failed"
}

[ $# -gt 0 ] || { usage; exit 1; }
cmd=$1; shift

case "$cmd" in
    enable)
        need_device
        if is_motorola; then
            echo "This is a Motorola phone. It only uses multi-app audio mode while Smart Connect shows"
            echo "a desktop on another screen, so the setting would do nothing here; it was left alone."
            echo "To have an app play alongside the others, make it pass-through instead:"
            echo "  $0 passthrough <package>"
            multi_volume_warning
            exit 1
        fi
        adb shell settings put system multi_audio_focus_enabled 1
        echo "Multi-app audio enabled (stored in Settings.System; survives reboots)."
        maybe_reboot "${1:-}"
        ;;
    disable)
        need_device
        adb shell settings put system multi_audio_focus_enabled 0
        echo "Multi-app audio disabled."
        maybe_reboot "${1:-}"
        ;;
    passthrough)   need_device; appop TAKE_AUDIO_FOCUS ignore "$@" ;;
    unpassthrough)
        # Back to Android's own default: "foreground" from Android 16 (API 36), "allow" before.
        # ("default" would store MODE_DEFAULT, which audio treats as not allowed.)
        need_device
        if [ "$(sdk)" -ge 36 ]; then mode=foreground; else mode=allow; fi
        appop TAKE_AUDIO_FOCUS "$mode" "$@" ;;
    mute)          need_device; appop PLAY_AUDIO ignore "$@" ;;
    unmute)        need_device; appop PLAY_AUDIO allow "$@" ;;
    setup-app)
        need_device
        adb shell pm list packages "$APP" | tr -d '\r' | grep -qxF "package:$APP" ||
            die "install the Multi-App Audio app first"
        # The App volume notification; a runtime permission from Android 13 on.
        if [ "$(sdk)" -ge 33 ]; then
            adb shell pm grant "$APP" android.permission.POST_NOTIFICATIONS
        fi
        adb shell pm grant "$APP" android.permission.DUMP
        adb shell pm grant "$APP" android.permission.PACKAGE_USAGE_STATS ||
            echo "(usage access not granted; only problem reports lose Android Auto's log)"
        adb shell cmd notification allow_listener "$LISTENER"
        # Quick Settings' edit screen works on every version; the app's own button needs 13.
        adb shell cmd statusbar add-tile "$TILE" >/dev/null 2>&1 ||
            echo "(couldn't add the App volume tile; add it in Quick Settings' edit screen)"
        echo "Granted notifications, DUMP, usage access and notification access to $APP (all"
        echo "survive reboots), and added the App volume tile to Quick Settings."
        multi_volume_warning
        reboot_tip
        ;;
    fix-flag)
        need_device
        case "${1:-}" in
            on)  adb shell device_config override media_audio "$FIX_FLAG" true ;;
            off) adb shell device_config clear_override media_audio "$FIX_FLAG" ;;
            *)   die "use: fix-flag on|off" ;;
        esac
        echo "If there was no error above, restart once to apply it (power menu, or"
        echo "'adb shell svc power reboot')."
        ;;
    status)
        need_device
        for pkg in "$@"; do check_pkg "$pkg"; done
        note=""
        if is_motorola; then note=" (Motorola: only applied while Smart Connect shows a desktop)"; fi
        echo "multi_audio_focus_enabled setting: $(adb shell settings get system multi_audio_focus_enabled | tr -d '\r')$note"
        adb shell dumpsys audio | grep -E "Multi Audio Focus enabled|External focus policy|No external focus policy" |
            sed 's/^[[:space:]]*/  /' || true
        multi_volume_warning
        for pkg in "$@"; do
            echo "$pkg:"
            adb shell cmd appops get "$pkg" TAKE_AUDIO_FOCUS | sed 's/^/  /'
            adb shell cmd appops get "$pkg" PLAY_AUDIO | sed 's/^/  /'
        done
        ;;
    -h|--help|help) usage ;;
    *) usage; exit 1 ;;
esac
