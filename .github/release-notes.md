**Set each app's volume, 0-100%, right from the notification shade.** Multi-App Audio also lets
several apps play at the same time and stops Android Auto from pausing YouTube. For Pixels and
other phones running stock Android 12 or newer. No root: a one-time setup over ADB unlocks it.

<!-- Test builds only: release-notes.sh leaves this part out of a full release, down to its end mark. -->
### What to try in this test build

Music balance after a full review: two independent readings of its code, a simulation that
played 40 kinds of listening through it and scored every step, and randomized tests that
attack its rules. rc4 to rc6 ran on a Pixel 10 Pro Fold with YouTube and YouTube Music, and
rc5 and rc6 were listened to there. This build has run on Android 14, 16 and 17 emulators with
test signals; it has not run on a phone yet.

- **Choose how far under the music stays:** on the main screen, under **Music balance**,
  **How loud the music stays**: **Lowest**, **Low** or **Normal** (how rc6 did it), or
  **Fine-tune with a slider**, which has the three marked on it. While the slider is on, the
  three can't be chosen; turned off, the one lit is in effect again. Change it while a video
  plays: the music should move there at once, and still follow each song as before.
- **Android 12, 13 and 14:** Music balance never held anything there before this build (the
  audio server lists its tracks a little differently). It should work there now.
- **Pause the video and turn the music up:** it should stay where you put it while the video is
  paused, and go back under the video when it plays on, also if you turn it down a little
  again before that. Turning it down below where it was held, or either way while the video
  plays, sets how far under it stays, as before. A drag that ends on mute, or back where it
  began, should change nothing about how far under.
- **While the music comes back up after a video,** its slider should show where it is, and
  - should make it quieter (in rc6 a tap on - there could make it jump to nearly 100%).
- **Close the video app** (not just pause it): the music should be back about ten seconds
  after the video's last sound, not thirty.
- **Scroll a feed of videos that play muted** while the music plays: the music shouldn't move.
- **A video that opens on a few quiet seconds, a pause in its first seconds, a long silence in
  a talk, a quieter video after an ad:** the music should neither dive nor stay too loud.
- **Move the music's slider while an unknown, quiet song plays:** it should stay where you put
  it (rc6 let it creep back up over a minute), and the next song should sit where that implies.
- The main screen's App volume card and the tile should show a held app's level, "(held)".
- If it does nothing, or does the wrong thing, **Copy report** on the main screen has what it
  measured; `adb shell setprop log.tag.MAABalance DEBUG` makes it log each second.
<!-- End of the test-build part. -->

### New in 0.7.0

- **Music balance.** Keeps music in the background, with nothing to set. Choose your music app
  (the balance button beside its speaker in the panel, or **Music balance** on the main
  screen). Alone, it plays at its own level as always. When a video or a podcast starts in
  another app, the music dips under it within about a second and is kept there. Each song is
  held by its loud parts all the way through, so a louder song comes down and a quiet intro or
  break isn't turned up; with media control it remembers how loud each track gets (as a code,
  not its title), so a song heard before is right from its first second. A quieter or louder
  video takes the music with it. Half a minute after the other app has gone quiet (ten seconds
  after it has closed), the music comes back up. **How loud the music stays** is yours to
  choose: Normal, Low, Lowest, or anywhere with a slider. While it is held, the music's slider
  shows where it is, and moving it while both play sets how far under it stays from then on;
  tapping its percentage puts it back to normal. Every other app keeps its level. A song it
  has never heard can't be known before it plays, so the first moment of a much louder one is
  still loud. To measure how loud apps play, Android requires the Record audio permission,
  which the app asks for when you turn this on; it doesn't use the microphone and keeps no
  sound. Games and apps with low-latency or direct audio can't be measured.
- **Pause and play from the panel.** An app's **Playing** label is now a button: tap it to pause
  the app, tap **Paused** to play it again. An app you paused there stays in the list until it
  plays again or closes, so it can be picked up where it was left. Needs media control
  (notification access); without it the label stays a label.
- **Mute and the percentage look like the buttons they are**, filled like - and +.

### New in 0.6.2

- **Touch feedback throughout.** A slider now feels like it moves: a soft tick for every percent
  it passes, a bump at either end, and with boost on a notch at 100%. The - and + buttons click
  for each step and knock twice when there's nowhere left to go. Mute, the percentage, switches,
  buttons and dialogs answer the finger too, and dragging the panel shut you can feel the point
  past which letting go closes it. It follows the phone's own touch feedback setting and needs
  no new permission. The notification's - and + are the exception: Android runs those taps, not
  the app.

- **A longer slider.** Mute and the percentage moved up beside the app's state, so the slider's
  line holds only -, the slider and +.
- **Reset an app to 100% when it closes** (optional, in the App volume card). The panel only
  lists apps that are playing, so a level left on an app that has since closed was out of reach
  there. With this on, an app goes back to 100% once Android has ended it: swiped away, stopped,
  or cleared from memory in the background. A paused app that still runs keeps its level.
  **Choose apps** picks the ones it applies to. It is most exact with media control granted
  (notification access): an app's media session then shows that it's still open.
- **Reset all to 100%** is easier to find: a button in the App volume card whenever any app has
  a level, running or not.

### New in 0.6.1

- **No flash of colour when the tile opens the panel.** Android grows a Quick Settings tile into
  the screen it opens, in the tile's own colour, which for this see-through panel was a flash of
  accent colour across the whole screen. The tile now shows the panel directly instead. Nothing
  else changes: it closes with Back, a tap outside, Home or Recents, as before. Checked on a
  Pixel 10 Pro Fold with Android 17.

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
