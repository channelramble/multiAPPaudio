**Set each app's volume, 0-100%, right from the notification shade.** Multi-App Audio also lets
several apps play at the same time and stops Android Auto from pausing YouTube. For Pixels and
other phones running stock Android 12 or newer. No root: a one-time setup over ADB unlocks it.

<!-- Test builds only: release-notes.sh leaves this part out of a full release, down to its end mark. -->
### Since the 0.6.0-rc8 test build

- **Screen fixes** (new in rc11), from going through the app on a razr fold: the light theme is
  readable over a dark wallpaper, short buttons line up with the rest, long package names fit on
  one line in the app pickers, and a Motorola no longer shows a switch that does nothing there.
  On a Motorola the Multi-app audio card now shows what plays apps together there, the
  pass-through apps you chose ("On for YouTube"), with the button to choose them; that Motorola
  doesn't use Android's own switch is a footnote (rc13).
- **No more loud starts** (new in rc10). In rc9 an app's level was dropped after 3 minutes
  without sound, so playing again after a longer pause began at full volume and then dropped. The
  level now stays for as long as the app is running. And when an app has just been opened, its
  level is in place before its first sound, where it used to arrive 0.1 to 0.2 seconds late
  (needs media control, the notification-access line of the setup).
- **Pass-through apps pause when Android Auto disconnects**, as every other app does when the
  phone leaves the car. New switch, on by default: **Android Auto > Pause pass-through apps when
  Android Auto disconnects**.
- **The car helper is more careful** than in rc8, the build tried in the car. It waits until
  another app has really stopped, holds the car for 12 seconds after YouTube stops, never asks
  during a call, and asks at most four times a minute. Switching the car to the radio sticks, even
  when a notification, a navigation prompt or a call ends afterwards. Not on Android 17, which doesn't let
  apps see who has audio focus: there a navigation prompt or another app stopping still brings
  the car back to the phone. It also notices a video that was already playing by the time it saw
  YouTube's media session.
- **An app's level is only for its media.** Its calls, ringtones, alarms and notifications are
  left alone.
- **A new look**, and the App volume panel drops down from the top. Unmute brings an app back to
  its level from before.
- **Undo lines that work.** The old ones could leave an app unable to take audio focus or play.
  If an app has acted up since you ran its undo line, tick it in Choose apps, untick it again, and
  run the line the card then shows.
- **Reports.** **Diagnostics > Saved reports** opens, shares or deletes the automatic ones, and the
  car's are kept apart from Bluetooth ones. Reports take out addresses, device names, song and
  video titles and dialed numbers, and Copy report fits in a GitHub issue. The ones rc8 and
  earlier saved have nothing taken out, so they aren't listed; the helper deletes them after two
  weeks. A full report now has the Bluetooth app's own state too: each device, and the volume
  Android remembers for it.
- **Less work in the background.** The helper reads the audio state far less often.
- **Keep the App volume notification** switched off now shows a plain "Helper running for …"
  notification instead of the controls.

### What to try in this build

- **Loud starts.** Turn an app down, close it (swipe it away), open it and press play: the first
  sound should already be quiet. Pause for five minutes or more, then play: the same.
- **In the car**, as with rc8: YouTube on its own should be heard. Switch the car to the radio: it
  should stay there. Pause YouTube for more than 3 seconds, then play: the car should come back to
  the phone.
- **Unplug** while YouTube plays: it should pause within a few seconds.
- **A call** while YouTube plays in the car: it should pause, and pick up again after the call.
- **Turn a messaging app down to 0%** (play a voice message in it, so it shows in the panel) and
  have someone call you on it: the ringtone should play at its normal volume.
- **In the panel**, mute an app, close the panel, open it again and unmute: the level should come
  back.
- **After a drive**, open **Diagnostics > Saved reports**. If something went wrong, share a report
  in an issue, after reading it: issues are public.
<!-- End of the test-build part. -->

### New in 0.6.0

- **New tracks no longer start loud.** An app's level used to be taken off when its track ended
  and put back a moment after the next one started, so each new video or song began at full
  volume. The level now stays attached to the app's audio for as long as the app is running, is
  put in place before a freshly opened app makes its first sound (with media control granted),
  and is otherwise applied the instant playback changes instead of 0.3 seconds later.
- **An app's level is only for its media.** Its calls, ringtones, alarms, notifications and
  accessibility sounds are left alone, so turning a messaging app down can't silence its ringtone.
- **Pass-through apps are heard in the car.** Android Auto only asks the car for its audio when an
  app takes audio focus, which a pass-through app never does, so YouTube on its own played into a
  silent car (with the car's volume display stuck). Android Auto's own log confirmed it. While
  Android Auto is connected, the app now asks in YouTube's place when it plays and no other app or
  navigation prompt has the car, and once you switch the car to another source it leaves it
  there. On Android 17, which doesn't let apps see who has audio focus, a navigation prompt or
  another app stopping afterwards still brings the car back to the phone. This is new, and so far
  it has been tried in one car (a Uconnect head unit, wired Android Auto) with one phone (a
  Motorola razr fold 2026). It's on by default; **Android Auto > Play pass-through apps in the
  car on their own** turns it off.
- **Pass-through apps pause when Android Auto disconnects**, as every other app does when the
  phone leaves the car. **Android Auto > Pause pass-through apps when Android Auto disconnects**,
  on by default.
- **Reports show what Android Auto did.** Copy report includes Android Auto's own log of what it
  asked the car for and what the car answered (with the new optional usage-access permission).
  Reports now take out Bluetooth addresses and device names, start by saying what's left in them,
  and Copy report fits in a GitHub issue.
- **Automatic reports you can open and share.** **Diagnostics > Saved reports** lists the reports
  the app saved by itself, to open, share or delete. The car's are kept apart from Bluetooth ones,
  and backups leave them out.
- **Levels repair themselves.** Each one is checked against the audio engine and set again if a
  switch to Bluetooth or Android Auto, or an audio restart, reset it. One broken effect no longer
  stops the others from being applied.
- **The app shows whether each setup command took effect.** Pass-through and mute are read back
  from Android: the cards say what's set, and only list the commands still to run. Apps you untick
  keep their undo command until it's been run.
- **Undo lines that work.** They used to set Android's "default", which left the app unable to
  take audio focus or play. They now put back Android's own default. If an app has acted up since
  you ran its undo line, tick it in Choose apps, untick it again, and run the line the card then
  shows.
- **Setup that sticks.** The instructions now restart the phone with `adb shell svc power reboot`.
  Plain `adb reboot`, run right after the setup commands, could throw away the DUMP grant and the
  YouTube pass-through before Android had saved them. If per-app volume or pass-through never
  worked for you, open the app and run what it shows.
- **A new look.** The App volume panel drops down from the top (or rises from the bottom), frosted
  over what's behind it where the phone allows. Unmute brings an app back to its level from
  before, even after the panel has closed.
- **Keep the App volume notification** switched off now hides the controls, with a plain "Helper
  running for …" notification instead.
- **Honest about Motorola.** Motorola phones only apply Android's multi-app audio mode while
  Smart Connect shows a desktop on another screen. There the Multi-app audio card now shows the
  pass-through apps instead, which do play alongside everything else ("On for YouTube"), with
  the button to choose them. On any other phone that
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
# On Android 12 the next line prints an error: ignore it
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
Auto, and on a Pixel 10 Pro Fold (Android 17); earlier versions also on the Android 14 and 17
emulators. If something doesn't behave, use **Diagnostics > Copy report** in the app and open an
issue with it. A report shows which apps played and when, call and car connection times and your
audio devices by type; Bluetooth addresses (all but the last two bytes), device names and the
titles of what was playing are taken out. Read it before you post it: issues are public.
