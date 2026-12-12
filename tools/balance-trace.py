#!/usr/bin/env python3
"""Turns Music balance's debug log into a table and a few numbers.

On the phone:  adb shell setprop log.tag.MAABalance DEBUG
Then:          adb logcat -v time -s MAABalance | tools/balance-trace.py
or, afterwards: adb logcat -d -v time -s MAABalance | tools/balance-trace.py --every 5

Each line of the log is one step of the balance (one a second, and every step while an app is
on its way down). The table has, per background app: what its meter read, how loud the balance
takes its track to be, the gain it is held at (and the percent its slider shows); and what the
other audio read and is taken to be. The summary says how much the gain moved, which is what
"it keeps changing" sounds like, and where it spent its time.

Package names are shortened to their last part. Nothing here is specific to anyone's phone.
"""
import argparse
import math
import re
import sys

LINE = re.compile(
    r"(?P<time>\d\d:\d\d:\d\d)\.(?P<ms>\d+).*?background=\{(?P<background>[^}]*)\} "
    r"primary=(?P<primary>\S+) gains=\{(?P<gains>[^}]*)\} rows=(?P<rows>-?\d+) \| (?P<summary>.*)"
)
APP = re.compile(
    r"(?P<pkg>[\w.]+): loudness (?P<loud>[-\d.?]+) dB"
    r"(?:, this track's loud parts (?P<parts>[-\d.]+) dB over (?P<heard>\d+) s)?"
    r"(?:, known from before at (?P<known>[-\d.]+) dB)?"
    r", (?:held (?P<offset>[-\d.]+) dB under the rest|offset not found yet)"
)
PRIMARY = re.compile(r"primary audio: loudness (?P<loud>[-\d.?]+) dB")


def number(text):
    try:
        value = float(text)
    except (TypeError, ValueError):
        return None
    return value if math.isfinite(value) else None


def pairs(text):
    found = {}
    for part in text.split(", "):
        if "=" in part:
            name, value = part.rsplit("=", 1)
            found[name.strip()] = number(value)
    return found


def short(pkg):
    return pkg.rsplit(".", 1)[-1]


def percent(gain_db):
    return "own" if gain_db is None else "%d%%" % round(100 * 10 ** (gain_db / 20))


def cell(value, width=6):
    return (" " * (width - 1) + "-") if value is None else ("%*.1f" % (width, value))


def seconds(clock):
    h, m, s = (int(x) for x in clock.split(":"))
    return h * 3600 + m * 60 + s


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--every", type=int, default=1, help="print one row for every N seconds (default 1)")
    parser.add_argument("--app", help="only this background app (the last part of its package name)")
    args = parser.parse_args()

    rows = []
    for line in sys.stdin:
        match = LINE.search(line)
        if not match:
            continue
        readings = pairs(match["background"])
        gains = pairs(match["gains"])
        primary_now = number(match["primary"])
        primary_est = PRIMARY.search(match["summary"])
        for app in APP.finditer(match["summary"]):
            pkg = app["pkg"]
            if pkg not in gains and pkg not in readings:
                continue
            if args.app and short(pkg) != args.app:
                continue
            rows.append({
                "time": match["time"], "t": seconds(match["time"]) + int(match["ms"][:3].ljust(3, "0")) / 1000,
                "app": short(pkg), "now": readings.get(pkg), "est": number(app["loud"]),
                "parts": number(app["parts"]), "known": number(app["known"]), "offset": number(app["offset"]),
                "gain": gains.get(pkg), "primary": primary_now,
                "primary_est": number(primary_est["loud"]) if primary_est else None,
            })
    if not rows:
        print("no balance lines found: is log.tag.MAABalance set to DEBUG, and does a background app play under something?")
        return 1

    print("time      app            music   est  parts known |  other   est | under |   gain  slider")
    last_printed = {}
    for row in rows:
        if row["t"] - last_printed.get(row["app"], -1e9) < args.every - 0.05:
            continue
        last_printed[row["app"]] = row["t"]
        print("%s  %-13s %s %s %s %s | %s %s | %s | %s  %6s" % (
            row["time"], row["app"][:13], cell(row["now"]), cell(row["est"], 5), cell(row["parts"]),
            cell(row["known"], 5), cell(row["primary"]), cell(row["primary_est"], 5), cell(row["offset"], 5),
            cell(row["gain"]), percent(row["gain"]),
        ))

    print()
    for app in sorted({row["app"] for row in rows}):
        mine = [row for row in rows if row["app"] == app]
        held = [row for row in mine if row["gain"] is not None]
        span = mine[-1]["t"] - mine[0]["t"]
        print("%s: %d steps over %d s, held in %d of them" % (app, len(mine), span, len(held)))
        if len(held) < 2:
            continue
        gains = sorted(row["gain"] for row in held)
        pick = lambda share: gains[min(len(gains) - 1, int(share * len(gains)))]
        moved_up = sum(max(0.0, b["gain"] - a["gain"]) for a, b in zip(held, held[1:]))
        moved_down = sum(max(0.0, a["gain"] - b["gain"]) for a, b in zip(held, held[1:]))
        minutes = max(span / 60, 1 / 60)
        print("  gain: lowest %.1f dB (%s), middle %.1f dB (%s), highest %.1f dB (%s)" % (
            gains[0], percent(gains[0]), pick(0.5), percent(pick(0.5)), gains[-1], percent(gains[-1])))
        print("  moved up %.1f dB and down %.1f dB in all: %.1f dB a minute" % (moved_up, moved_down, (moved_up + moved_down) / minutes))
        other = [row["primary_est"] for row in held if row["primary_est"] is not None]
        if other:
            print("  the other audio was taken to be between %.1f and %.1f dB" % (min(other), max(other)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
