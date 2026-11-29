**Set each app's volume, 0-100%, right from the notification shade.** Multi-App Audio also lets
several apps play at the same time and stops Android Auto from pausing YouTube. For Pixels and
other phones running stock Android 12 or newer. No root: a one-time setup over ADB unlocks it.

### New in 0.6.0

- **New tracks no longer start loud.** An app's level used to be taken off when its track ended
  and put back a moment after the next one started, so each new video or song began at full
  volume. The level now stays attached to the app's audio between tracks, goes on before a new
  player makes a sound whenever Android shows it in time, and is applied the instant playback
  changes instead of 0.3 seconds later.
- **Pass-through apps are heard in the car.** Android Auto only asks the car for its audio when an
  app takes audio focus, which a pass-through app never does, so YouTube on its own played into a
  silent car (with the car's volume display stuck). Android Auto's own log confirmed it. While
  Android Auto is connected, the app now asks in YouTube's place when it plays and no other app or
  navigation prompt has the car, and once you switch the car to another source it leaves it
  there. This is new, and so far it has been tried in one car (a Uconnect head unit, wired
  Android Auto) with one phone (a Motorola razr fold 2026). It's on by default; **Android Auto >
  Play pass-through apps in the car on their own** turns it off.
- **Reports show what Android Auto did.** Copy report includes Android Auto's own log of what it
  asked the car for and what the car answered (with the new optional usage-access permission).
  Reports now take out Bluetooth addresses and device names, start by saying what's left in them,
  and Copy report fits in a GitHub issue.
- **Levels repair themselves.** Each one is checked against the audio engine and set again if a
  switch to Bluetooth or Android Auto, or an audio restart, reset it. One broken effect no longer
  stops the others from being applied.
- **The app shows whether each setup command took effect.** Pass-through and mute are read back
  from Android: the cards say what's set, and only list the commands still to run. Apps you untick
  keep their undo command until it's been run.
- **Setup that sticks.** The instructions now restart the phone with `adb shell svc power reboot`.
  Plain `adb reboot`, run right after the setup commands, could throw away the DUMP grant and the
  YouTube pass-through before Android had saved them. If per-app volume or pass-through never
  worked for you, open the app and run what it shows.
- **Honest about Motorola.** Motorola phones only apply multi-app audio mode while Smart Connect
  shows a desktop on another screen. The app now says so instead of showing "On", and points to
  pass-through apps, which do play alongside everything else there. On any other phone that
  keeps the switch but ignores it, the app notices and says that too.
- **Warns about Motorola's Multi-volume.** Motorola's own per-app volume clashes with this one:
  with both on, apps can go silent, over Bluetooth and in the car too. Turn it off (in Settings,
  search for "Multi-volume"). The app shows when Multi-volume has been setting levels, for which apps,
  and opens its settings for you.
- **0% is silent.** It used to leave a faint trace on loud material.
- **Low-latency game audio is listed** as "Can't adjust" on Android 17 instead of not showing up.

### New in 0.5.0

- **Hold - or + in the slider panel** for 2 seconds and the level keeps moving by 1% every half
  second until you let go. A quick tap still moves one step.

### New in 0.4.0

- **- and + on the sliders.** Each app in the slider panel has - / + buttons beside its slider.
- **1% steps by default.** The notification's and the panel's - / + now change the level by 1% a
  tap; pick 2, 5, 10, 20 or 25% in the app.

### New in 0.3.0

- **App volume from the notification shade.** It lists the apps playing right now. Expand the App
  volume notification for - and + buttons, or tap it for sliders over whatever you're using.
  There's also an App volume Quick Settings tile.
- **0-100% by default.** Turn on **Allow boost above 100%** for up to 200%. Each - / + tap changes
  the level by 10%; pick 5, 10, 20 or 25% in the app.
- **Per-app volume works on Android 17.** Android 17 no longer lets apps read `dumpsys audio`, so
  the app couldn't see what was playing. It now reads the audio engine's track list instead, with
  the same one-time DUMP grant.
- **Survives app updates.** Volume effects re-attach on their own after the app restarts.
- **Simpler main screen.** One card per feature with a status line; details under **Read more**.

> **Upgrading from v0.1.0:** uninstall it first. v0.1.0 was signed with a temporary key, so this
> release can't install over it. From v0.2.0 on, every update installs over the last one.

### Install

With USB debugging on and the phone plugged in, run these once:

```sh
# Download and install this version
curl -LO https://github.com/channelramble/multiAPPaudio/releases/download/{{TAG}}/MultiAppAudio.apk
adb install -r MultiAppAudio.apk

# One-time setup for the app
adb shell pm grant io.github.channelramble.multiappaudio android.permission.POST_NOTIFICATIONS
adb shell pm grant io.github.channelramble.multiappaudio android.permission.DUMP
adb shell pm grant io.github.channelramble.multiappaudio android.permission.PACKAGE_USAGE_STATS
adb shell cmd notification allow_listener io.github.channelramble.multiappaudio/io.github.channelramble.multiappaudio.MediaListener
adb shell cmd statusbar add-tile io.github.channelramble.multiappaudio/.MixerTileService
adb shell cmd appops set com.google.android.youtube TAKE_AUDIO_FOCUS ignore
adb shell settings put system multi_audio_focus_enabled 1
adb shell svc power reboot
```

**Motorola phones:** turn off Motorola's own **Multi-volume** first (in Settings, search for
"Multi-volume"): with both on, apps can go silent. Leave out the `multi_audio_focus_enabled` line
too; it does nothing on a Motorola.

After the reboot, pull down the notification shade and start something playing. Already on
v0.2.0 or later? Just install the new APK; the setup carries over.

What each line does, first-time ADB setup, and uninstalling are in the
[README](https://github.com/channelramble/multiAPPaudio/blob/{{TAG}}/README.md) for this version.
0.6.0 was tested on a Motorola razr fold 2026 (Android 16), including in a car over wired Android
Auto; earlier versions also on a Pixel 10 Pro Fold (Android 17) and the Android 14 and 17
emulators. If something doesn't behave, use **Diagnostics > Copy report** in the app and open an
issue with it. A report shows which apps played and when, and call and car connection times;
Bluetooth addresses and device names are taken out, but read it before you post it, because
issues are public.
