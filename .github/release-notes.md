**Set each app's volume, 0-100%, right from the notification shade.** Multi-App Audio also lets
several apps play at the same time and stops Android Auto from pausing YouTube. For Pixels and
other phones running stock Android 12 or newer. No root: a one-time setup over ADB unlocks it.

<!-- Test builds only: release-notes.sh leaves this part out of a full release, down to its end mark. -->
### What to try in this test build

Music balance is new, and this build changes how it works: nothing is turned down until
something else plays. It has run on Android 16 and Android 17 emulators with test signals, where
it measured and held as it should; it has not run on a phone, with a real music or video app,
or been heard by anyone. How it sounds is yours to judge.

- **Turn it on:** tap the balance button (a beam with two weights, beside an app's speaker in
  the App volume panel) on your music app, or use **Music balance** on the app's main screen.
  The first time, the app opens to ask for a permission (see below for why). Playing alone, the
  music should stay exactly as loud as it was.
- **Start a video in another app:** the music should dip under it within about a second, and
  its slider should show where it now is, around 30% for a loud track under a talk. It should
  stay there through the whole song: a louder part should bring it down within a second, and
  the intro, a break or the ending should not bring it back up (this is what changed in rc6;
  before, quiet parts were turned up to 60 or 70%). A song you have played under a video
  before should be right from its first second; a quieter one you haven't should come up over
  a minute or two.
- **Too loud or too quiet under the video?** Move the music's slider while both play. It should
  stay that far under the video from then on, also for the next song and the next video.
  Tapping its percentage should put it back to normal.
- **Pause the video:** nothing should change for half a minute; then the music should come back
  up to its own level over a few seconds. Play the video again and it should dip again.
  Impatient? Pull the music's slider all the way up while the video is paused: you should
  have it back at once, and it should still dip under the next video.
- **Start the music while a video already plays:** it should start under the video, not at
  full level.
- **A music app you had turned down by hand** (say to 30%) before turning the balance on should
  stay exactly where it was under the video. Its own level is the most it is ever played at:
  tap its percentage, or set it to 100% while it plays alone, to give the balance room.
- **Off:** tap the button again; the app should be back at its own level.
- If it does nothing, or does the wrong thing, **Copy report** on the main screen has what it
  measured; `adb shell setprop log.tag.MAABalance DEBUG` makes it log each second.
- Since rc2 (a second reading of the code by someone who hadn't written it): moving a held
  app's slider through 0, or past where you meant to stop, no longer raises the app's own
  level; a tap on - / + while the video is paused changes how far under the music is held and
  not its own level; a video that opens on a quiet second no longer takes the music away for
  ten; tapping the percentage resets how far under at any time. Since rc3: trying a held app
  louder than its own level and turning it back down later no longer leaves its own level up.
- From an earlier test build, still to try: **Playing / Paused** as a button, and mute and the
  percentage looking like buttons.
<!-- End of the test-build part. -->

### New in 0.7.0

- **Music balance.** Keeps music in the background, with nothing to set. Choose your music app
  (the balance button beside its speaker in the panel, or **Music balance** on the main
  screen). Alone, it plays at its own level as always. When a video or a podcast starts in
  another app, the music dips under it within about a second and is kept there. Each song is
  held by its loud parts all the way through, so a louder song comes down and a quiet intro or
  break isn't turned up; it remembers how loud each track gets (as a code, not its title), so
  a song heard before is right from its first second. A quieter or louder video takes the
  music with it.
  Half a minute after the other app has gone quiet, the music comes back up. While it is held,
  the music's slider shows where it is, and moving it sets how far under it stays from then
  on; tapping its percentage puts it back to normal. Every other app is left alone. A song it
  has never heard can't be known before it plays, so the first moment of a much louder one is
  still loud. To
  measure how loud apps play, Android requires the Record audio permission, which the app asks
  for when you turn this on; it doesn't use the microphone and keeps no sound. Games and apps
  with low-latency or direct audio can't be measured.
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
