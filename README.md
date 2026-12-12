# Multi-App Audio

**An Android app that sets each app's volume, from 0 to 100%, right from the notification shade.**
It also lets several apps play at the same time and stops Android Auto from pausing YouTube. For
Pixels and other phones running stock Android 12 or newer. No root: a one-time setup over ADB
unlocks it, and from then on everything happens in the app.

## Features

* **Per-app volume.** Turn YouTube down to 40% while Spotify stays at 100%. Pull down the
  notification shade and the **App volume** notification lists what's playing right now:
  * expand it for **- / +** buttons (1% per tap, or 2, 5, 10, 20 or 25%),
  * tap it for **sliders** that open over whatever app you're using, with - / + beside each,
  * or use the **App volume Quick Settings tile**.

  Each app's level is remembered and applies whenever it plays. Need more than 100%? Turn on
  **Allow boost above 100%** for up to 200%, with a limiter against clipping.
* **Music balance.** Keep music in the background: while a video or a podcast plays in another
  app, the app you choose is turned down to sit under it, and kept there from song to song.
  When it plays alone again it comes back up. Nothing to set, though you can choose how far
  under it stays: Normal, Low, Lowest, or anywhere with a slider.
* **Several apps at once** (Samsung-style multi-app audio). Music and videos stop pausing each
  other. Calls, alarms and navigation prompts still interrupt.
* **Android Auto fix.** Android Auto can't pause YouTube or swap in YouTube Music, and YouTube
  plays alongside your other audio in the car, or on its own: the app asks the car for audio on
  its behalf. Pick more apps in the app.
* **Mute any app completely.** Pick the apps in the app.
* **Pause and resume around calls.** Media picks up again when a call ends, which Android doesn't
  do on its own when several apps play at once.

Everything survives reboots and updates. The app has no internet permission. Music balance asks
for the Record audio permission, which Android requires for measuring how loud apps play; the app
doesn't use the microphone and keeps no sound. Allow it "While using the app": what is allowed
"Only this time" is taken away again a while after you leave the app.

## Install

You need a computer with `adb` and your phone with USB debugging on
([first-time ADB setup](#first-time-adb-setup)). Plug the phone in and run these once:

```sh
# Download and install the app
curl -LO https://github.com/channelramble/multiAPPaudio/releases/latest/download/MultiAppAudio.apk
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

After the reboot, pull down the notification shade and start something playing. That's the whole
setup. The next section explains each line, and the app shows what took effect: open it once and
check that no card is asking for a command.

**Restart with `adb shell svc power reboot`, not `adb reboot`.** Android saves app-op and
permission changes a few seconds after they're made, and `adb reboot` cuts the system off without
its normal shutdown, so run straight after the setup it can throw them away. If you set the app up
with an older version of these instructions and something never worked, open the app: it now shows
any command that didn't stick, ready to copy.

**Motorola phones:** turn off Motorola's own **Multi-volume** first (in Settings, search for
"Multi-volume"). It also sets a volume per app, and this app can't control it or read its
settings, so the two clash: with both on, apps can go silent, over Bluetooth and in the car as
well as on the phone. Leave out the `multi_audio_focus_enabled` line too; it does nothing on a
Motorola ([why](#things-to-know)).

**Windows:** in PowerShell, type `curl.exe` instead of `curl`. Or download
[`MultiAppAudio.apk`](https://github.com/channelramble/multiAPPaudio/releases/latest/download/MultiAppAudio.apk)
in a browser and run the rest from the same folder.

**Prefer a script?** [`adb/multiappaudio.sh`](adb/multiappaudio.sh) runs the same setup on macOS,
Linux, or Git Bash on Windows: `setup-app`, then `passthrough com.google.android.youtube`, then
`enable --reboot`. It reads back what it set, knows about Motorola phones, and asks which phone
to use when more than one is connected.

**Updating:** install the new APK the same way (`adb install -r MultiAppAudio.apk`), or open it on
the phone. The setup commands don't need to be run again.

### What the setup commands do

| Command | What it's for |
|---|---|
| `pm grant … android.permission.POST_NOTIFICATIONS` | Lets the App volume notification show, on Android 13 and newer; the app also asks for this the first time you open it. Android 12 has no such permission (notifications need no grant there), so on 12 this line prints an error you can ignore. |
| `pm grant … android.permission.DUMP` | Lets the app read Android's list of audio streams, so it knows which app is playing each one. Per-app volume needs it. |
| `pm grant … android.permission.PACKAGE_USAGE_STATS` | Optional. Lets problem reports include Android Auto's own log of what it asked the car for. Android requires it, besides DUMP, to read another app's service state. |
| `cmd notification allow_listener …` | Lets the app pause and resume media players, for the call and Android Auto helpers. It never reads your notifications. |
| `cmd statusbar add-tile …` | Adds the **App volume** tile to Quick Settings. You can also add it yourself in Quick Settings' edit screen, or from the app on Android 13 and newer. |
| `cmd appops set com.google.android.youtube TAKE_AUDIO_FOCUS ignore` | The Android Auto fix for YouTube: it never takes audio focus, so it can't be paused or swapped out, and it plays alongside other apps. To skip it, leave the line out and untick YouTube under **Android Auto > Choose apps** in the app, which otherwise keeps asking for it. |
| `settings put system multi_audio_focus_enabled 1` + a restart | Turns on Android's own multi-app audio mode, so media apps stop pausing each other. |

Android stores each of these and re-applies it at every boot.

### First-time ADB setup

1. On the phone: **Settings > About phone**, tap **Build number** 7 times. Then **Settings >
   System > Developer options** and turn on **USB debugging**.
2. On the computer, install ADB (Android's platform tools):
   * macOS: `brew install android-platform-tools`
   * Windows: `winget install Google.PlatformTools`
   * Linux: `sudo apt install adb` (or your distro's package)
   * Or download [platform-tools](https://developer.android.com/tools/releases/platform-tools).
3. Plug the phone in, run `adb devices`, and tap **Allow** on the phone.

## Using the app

**App volume.** Pull down the notification shade:

* The collapsed **App volume** notification shows each playing app and its level, like
  `YouTube 40% · Spotify 100%`.
* Expand it for **-** and **+** on each app.
* Tap it for sliders, with **-** and **+** beside each for fine steps; hold one for 2 seconds and it
  keeps going by 1% every half second. Tap an app's speaker icon to mute it, and again to bring it
  back to where it was. Tap its percentage to reset it to 100%. With media control granted, tap
  **Playing** to pause the app and **Paused** to play it again.
* The Quick Settings tile opens the same sliders.

Only apps playing right now are listed. An app drops off a few seconds after it stops (one you
paused from the panel stays until it plays again or closes), and its level comes back when it
plays again. The level stays attached to the app's audio between tracks,
so the next track starts at your level instead of at full volume.

**In the Multi-App Audio app:**

* **App volume:** where the volume panel opens (top or bottom), **Allow boost above 100%** (up to
  200%), **Each - / + tap changes volume by** (1, 2, 5, 10, 20 or 25%; 1% by default), **Keep the
  App volume notification**, **Reset an app to 100% when it closes** (off by default; **Choose
  apps** picks which), and **Reset all to 100%**, which also reaches apps that aren't running.
* **Music balance:** the switch, **Choose background apps**, and **How loud the music stays**:
  **Lowest**, **Low** or **Normal**, or **Fine-tune with a slider** for anything between and
  around them (the three are marked on it). The balance button beside an app's speaker in the
  panel makes that app a background app. While a background app is held under something, its
  slider shows where, and moving it sets how far under it stays.
* **Multi-app audio:** shows whether it's on, and **Resume media after calls**.
* **Android Auto:** **Choose apps** to add more pass-through apps besides YouTube, plus **Play
  pass-through apps in the car on their own**, **Undo automatic source switches**, **Pause
  pass-through apps during calls** and **Pause pass-through apps when Android Auto disconnects**.
* **Mute apps:** **Choose apps** to silence completely.
* **Setup** and **Diagnostics:** what's granted, **Copy report** if something doesn't work, and the
  reports the app saves by itself (**Saved reports**).

Adding pass-through or muted apps is the one thing Android only allows over ADB. The app gives you
a ready-to-copy command for each app you pick; run it once, like the setup.

With **Keep the App volume notification** off, the notification shade has no app list and no - / +
buttons; the tile and the app still open the sliders. The helper then runs only while app levels
or the Android Auto and call helpers need it (with the default settings, the Android Auto helper
always does), and its notification is a plain **Helper running for …** on its own **Background
helper** channel. It still says when the phone's media volume is 0.

## Things to know

* **Motorola phones: turn off Multi-volume.** Motorola ships its own per-app volume, called
  Multi-volume (in Settings, search for it). It works inside the audio system, underneath this
  app, and Motorola keeps it closed: another app can't change it or read its settings. With both
  on, apps can go silent (it happened over Bluetooth, over Android Auto and with the phone's
  own volume), an app's level is the two multiplied, and neither screen shows the other's part.
  Turn Multi-volume off and set app volumes here. The app can see when Multi-volume has been
  setting levels and for which apps, and warns you with a shortcut to its settings, but it can't
  see the switch itself or turn it off for you.
* **Motorola phones don't use multi-app audio mode.** Motorola's software only applies it while
  Smart Connect shows a desktop on another screen, so on the phone itself the setting does
  nothing; the app says so and hides the command. Per-app volume works, and pass-through apps
  still play alongside everything else, which gets you the same result one app at a time.
* **An app's level is only for its media.** It changes the app's media, game, navigation and
  assistant sound. Its calls, ringtones, alarms, notifications and accessibility sounds are left
  alone, so turning a messaging app down can't silence its ringtone.
* **Some apps can't be adjusted.** If an app shows **Can't adjust**, the panel says why when it can
  tell. Low-latency audio, which many games use, can never take the volume effect, and up to
  Android 16 neither can short sounds played through Android's SoundPool, which games use too.
  Use the app's own volume setting for those. Otherwise closing and reopening the app usually
  fixes it.
* **Equalizer apps.** Some equalizer apps use the same effect as App volume, and only one of them
  can control it for a given app's audio. App volume takes it back once, and while it has it, the
  equalizer doesn't change that app's sound. If the equalizer takes it again, the app shows
  **Can't adjust**: turn the equalizer off for that app, or leave that app at 100% here.
* **Music balance, in more detail.** A background app plays at its own level for as long as
  nothing else plays; nothing is measured then. A video playing muted in a feed doesn't count.
  When another app starts to sound, both are measured several times a second and the
  background app is turned down until it sits a set distance under the other, within about a
  second. A song is judged by its loud parts and held to that all the way through: a louder
  song comes down within a second, and its quiet intro, the break before its drop and its
  ending stay quieter instead of being turned up (they would be the loudest thing in the room
  just before the loud part comes back). With media control granted the app knows when the
  track changes, and remembers how loud each track gets, so a song it has heard for half a
  minute or more under something before is right from its first second; one it hasn't heard
  and that is much quieter than the last comes up over a few minutes, that once (10 dB takes
  about three). What is remembered is a code for each track and a number, not its title, and
  it is left out of backups. Pauses between sentences, the quiet before a video's first word
  and a room with nobody speaking don't count as a quieter video; a quieter video after an ad
  in the same player is found within seconds. Half a minute after the other app's last sound
  (sooner after a sound of a few seconds, and ten seconds after the other app has closed) the
  music comes back up to its own level, gently.
  **How far under:** **Normal** is the balance as it comes, **Low** keeps the music a little
  further under the rest, **Lowest** a good way further, and the slider goes anywhere from a
  little closer than Normal to well under Lowest. None of them is a fixed volume: the music is
  still measured and held song by song, only with a lower aim. A change is in effect at once.
  Turning the slider off goes back to the level that is lit; on again, it is where you left it.
  **By hand:** while it is held, a background app's slider shows where it is right now. Move
  it (or - / +) while the other app plays, and that becomes how far under it stays, for that
  app, from then on. While the other app is paused, turning it down does the same, and turning
  it up plays the music that loud until the other app plays on; pulled all the way up, you
  have the music back at its own level at once. Its own level, the one it plays at alone, is
  never lowered that way. While the music comes back up after the other app has stopped, its
  slider shows where it is: turned down, that becomes its own level; turned up, it goes on up
  from there. Tap its percentage to put the app back to normal (100%, and the usual distance). An app you had turned down by hand to sit under the other already keeps
  that relation when you turn the balance on.
  **Limits:** an app is never played louder than its own level, so leave that at 100% to give
  the balance room; it can't measure games or apps with low-latency or direct audio (the music
  then plays as if they weren't there); the first moment of a much louder song it has never
  heard is still loud; and without media control, or with an app that doesn't name its tracks,
  a quieter song after a loud one comes up only after a silence between them, or over several
  minutes.
* **The first sound after opening an app.** With media control granted, an app's level is in
  place before its first sound: the app sees a media app getting ready and puts the level on the
  audio session it is about to use. Without media control it can only find the session once it
  plays, so the first 0.1 to 0.2 seconds after opening an app come out at full volume. Either
  way, after that first time the level stays in place for everything the app plays, for as long
  as the app is running.
* **Force stop and Clear storage don't undo app volumes.** If the helper is stopped without a
  chance to clean up (Force stop, Stop in Quick Settings' active apps, Clear storage, a crash),
  Android keeps each adjusted app at its last level until that app closes its audio. Open
  Multi-App Audio to bring the helper back: it takes the levels over again and puts apps you no
  longer adjust back to 100%. Before uninstalling, tap **Reset all to 100%**.
* **Battery and sound effects while an app is adjusted.** An app's level stays on its audio for
  as long as that app is running (or 6 hours after its last sound, where the phone can't tell),
  so its next track never starts loud. Up to Android 16 QPR1 that has a small cost: in that
  time no app's music can use compressed offload, the phone's low-power way of playing music,
  so long listening with the screen off uses a little more battery. From Android 16 QPR2 on, only the adjusted app's own music
  is affected. And like any equalizer app, the effect can make Android pause a sound effect set
  for the whole phone on that output while it's on (on the razr fold 2026, Dolby wasn't paused).
* **Music stays quieter after a navigation prompt.** This is an Android 16/17 bug in multi-app
  audio mode; pause and play to fix it. Google's own fix is behind a flag you can try, also in the
  app's **Multi-app audio > Read more**. Newer builds may refuse it without root, which is harmless:

  ```sh
  adb shell device_config override media_audio android.media.audio.audio_focus_desktop true
  adb shell svc power reboot
  ```

  If audio focus behaves worse with it, undo it:

  ```sh
  adb shell device_config clear_override media_audio android.media.audio.audio_focus_desktop
  adb shell svc power reboot
  ```
* **A pass-through app won't start.** Some players refuse to start without audio focus. Untick the
  app under **Android Auto > Choose apps**, then run its undo line once from a computer. The line
  is in **Android Auto > Read more**, and on the card under **No longer chosen here** once the app
  is unticked.
* **In the car, if something's wrong, copy a report.** With usage access granted (the optional
  setup line), **Diagnostics > Copy report** includes Android Auto's own log of what it asked the
  car for and what the car answered.
* **Automatic reports.** **Save a report when a car or Bluetooth connects** (in Diagnostics, on by
  default) saves a full report by itself: 20 seconds and 75 seconds after Android Auto connects, a
  few seconds after a sign that the car went quiet (the phone's media volume at 0, or the car
  helper losing or being refused audio focus), and 20 seconds after a Bluetooth output connects,
  unless Android Auto is connected. It keeps the newest four from the car and two from Bluetooth, in
  `Android/data/io.github.channelramble.multiappaudio/files/reports` on the phone. Backups and
  moving to a new phone leave them out, and the helper deletes any older than two weeks.
  **Diagnostics > Saved reports** opens, shares or deletes them, and turning the switch off offers
  to delete them too. To copy them to a computer:

  ```sh
  adb pull /sdcard/Android/data/io.github.channelramble.multiappaudio/files/reports
  ```
* **Unplugging ends Android Auto.** As the phone leaves the car, Android Auto takes audio focus,
  which pauses the other apps. A pass-through app doesn't hear of it, so this app pauses it a few
  seconds later (**Pause pass-through apps when Android Auto disconnects**, on by default; it
  needs media control). Anything still playing moves to the phone's Bluetooth output: the car's
  Bluetooth, or earbuds if they are connected too, at that device's own volume.
* **Silence over a car's Bluetooth.** Android remembers a media volume for each Bluetooth device.
  A car that doesn't sync volume with the phone never changes it from its own knob, so if it is
  ever saved as 0, every connection plays silence. The app's notification says when the phone's
  media volume is at 0 while apps are playing. Turn it up on the phone while connected to the car
  and it's remembered.
* **A pass-through app playing alone in the car.** Android Auto only asks the car for its audio
  when an app on the phone takes audio focus, and a pass-through app never does. On its own it
  would play into a car that isn't listening: the video runs, nothing is heard, and the car shows
  its volume but won't change it. So while Android Auto is connected and a pass-through app is
  playing, with no other app or navigation prompt having the car, this app asks for focus in its
  place (**Play pass-through apps in the car on their own**, on by default). Android Auto's own
  log and code confirm both halves.
  * After the app stops it holds on for 12 seconds, so a pause or the next video doesn't send
    the car away and back.
  * If the car takes its audio back (you pick the radio, a call), the app leaves it there, also
    when another app, a notification sound or a navigation prompt stops afterwards. It asks
    again only when a pass-through app starts anew (you press play after a pause of more than 3
    seconds; the app playing it again after a call doesn't count) or Android Auto connects
    again. When the app that had the car stops and lets go by itself, the pass-through app gets
    the car back (on Android 12 to 15 not always: then press play again). It never asks during a
    call, and at most four times a minute.
  * On Android 17, which doesn't let apps see who has audio focus, the app can't tell the car
    taking its audio back from another app taking it. There, after you pick the radio, another
    app or a navigation prompt stopping still makes it ask, and the car switches back to the
    phone.
  * So far it has been tried in one car, a Uconnect head unit over wired Android Auto, with one
    phone, a Motorola razr fold 2026 (Android 16). Not yet with wireless Android Auto, or on a
    phone with multi-app audio mode on, such as a Pixel. If your car misbehaves, turn the switch
    off and send a report.
* **Which apps the Android Auto fix covers.** On Android 16 it only applies to apps targeting
  Android 15 or newer; on Android 17 it covers almost everything. Also worth doing once: in
  Android Auto's settings, turn off starting media automatically, and in YouTube Music, turn off
  letting external devices start playback.
* **Media control from Settings.** Instead of the `allow_listener` command you can turn on
  notification access in Settings. Sideloaded apps may first need **Allow restricted settings**
  on the app's info page.

0.6.0 was tested on a Motorola razr fold 2026 (Android 16): per-app volume, pass-through and the
car helper, in one car over wired Android Auto. Per-app volume was also tested on a Pixel 10 Pro
Fold (Android 17), and earlier versions on the Android 14 and 17 emulators. If something doesn't behave, send
**Diagnostics > Copy report** in an [issue](https://github.com/channelramble/multiAPPaudio/issues).

**Issues are public, so read a report before you post it.** It shows which apps played and when,
call and car connection times, and your audio devices by type; a full report also has Android's
own audio, media and Bluetooth state. The app takes Bluetooth addresses (all but the last two
bytes), device names and the titles of what was playing out of every report.

## Uninstall

In the app, tap **Reset all to 100%** first: Android keeps the volume effect on an app that's
playing at that moment until that app closes its audio. Then undo the setup and remove the app:

```sh
adb shell settings put system multi_audio_focus_enabled 0
adb shell cmd appops set com.google.android.youtube TAKE_AUDIO_FOCUS foreground   # "allow" on Android 15 and older
adb uninstall io.github.channelramble.multiappaudio
adb shell svc power reboot
```

If you added pass-through or muted apps, the app's **Read more** sections list their undo commands;
run those before uninstalling.

## Verify the download

Releases are signed with the project's release key. Its certificate SHA-256 is:

```
3bf35b33f7ec1bb42634e2dfa4fb144447701f2a5f57801f218b780324a86ee0
```

The same value is in [`.github/signing-cert.sha256`](.github/signing-cert.sha256), and the release
workflow refuses to publish an APK signed with any other key. To check a download, run
`apksigner verify --print-certs MultiAppAudio.apk`, or use an app such as AppVerifier.

## How it works

* **Per-app volume** works like an equalizer app: it attaches Android's `DynamicsProcessing`
  effect to each app's audio session and sets its gain. The `DUMP` grant lets it read which app
  owns each session. That's `dumpsys audio` up to Android 16, and AudioFlinger's track list on
  Android 17, which locks the former away from apps. The effect goes on as soon as a session
  exists, before it plays, and stays on between tracks. Each one is checked against the audio
  engine regularly and repaired if a route change or an audio restart reset it.
* **Music balance** puts Android's `Visualizer` on the background app's audio session and on
  the other apps' media sessions, in its level-only mode (no sound is captured), and reads how
  loud each plays. Where this app's own effect is on a session the reading is the sound as the
  app made it; elsewhere the phone's volume is taken off again with the volumes AudioFlinger
  lists for each track. `core/MusicBalance.kt` works out the gain from those readings several
  times a second, and the same effect as per-app volume puts it on.
* **Multi-app audio, pass-through and mute** are Android's own settings and app-ops. They're set
  over ADB because Android doesn't let apps change them, and the app shows their state.
* **The helper** is a small foreground service, and its notification is the App volume control
  (or a plain one, with **Keep the App volume notification** off). It restarts after reboots and
  updates.

The details, with AOSP source references, are in [`docs/RESEARCH.md`](docs/RESEARCH.md).

**Building from source** (JDK 17 or 21 and the Android SDK): `./gradlew assembleDebug` builds
`app/build/outputs/apk/debug/app-debug.apk`. It installs beside the release as **MAA dev**, its own
package (`io.github.channelramble.multiappaudio.dev`), so it needs its own setup commands; it shows
them with its package name. Set up one of the two at a time: both would adjust the same apps.
`./gradlew testDebugUnitTest` runs the tests.

`./gradlew assembleRelease` on its own leaves the APK unsigned, and Android won't install that. To
sign it with your own key, set `MMA_KEYSTORE` (the path of a PKCS12 keystore, absolute or from the
repository root), `MMA_KEYSTORE_PASSWORD`, `MMA_KEY_ALIAS` and `MMA_KEY_PASSWORD`. A build signed
with another key can't install over the published release: uninstall that first
(`adb uninstall io.github.channelramble.multiappaudio`), which also drops its grants, so run the
setup commands again afterwards.

`app/` is a plain Android app with no dependencies (JUnit for the tests only):

* `core/AudioDump.kt` reads the audio stream list (`dumpsys audio`, or `media.audio_flinger` on
  Android 17).
* `core/AppVolumes.kt` decides which audio sessions get a volume effect, keeps them there and
  repairs them; `core/GainEffect.kt` is the `DynamicsProcessing` effect itself.
  `core/AppAudio.kt` says which audio is an app's own (what the controls list and a level
  reaches), and `core/LeftoverEffects.kt` finds effects a stopped helper left behind.
* `core/AppOpModes.kt` reads back whether the pass-through and mute commands took effect.
* `core/MultiVolume.kt` spots Motorola's Multi-volume at work from the audio server's log.
* `core/MusicBalance.kt` is Music balance's control loop; `core/LevelMeter.kt` measures, with
  `core/TrackMemory.kt` (how loud each track gets), `core/HandLevel.kt` (what a level set by
  hand means) and `core/BalanceLevels.kt` (Normal, Low, Lowest and the slider).
* `core/ActiveApps.kt` works out which apps are playing right now.
* `MixerNotification.kt`, `MixerActivity.kt` and `MixerTileService.kt` are the App volume
  notification, slider panel and Quick Settings tile.
* `core/CarWatcher.kt`, `core/SessionWatcher.kt` and `core/AutoSwitchGuard.kt` are the Android
  Auto and call helpers; `core/FocusProxy.kt` asks the car for audio on a pass-through app's
  behalf, and `core/PassThroughPauses.kt` pauses pass-through apps for calls and when Android
  Auto disconnects.
* `core/ProblemReport.kt` writes the problem reports, and `core/ReportRedactor.kt` takes Bluetooth
  addresses and device names out of them. `SavedReports.kt` and `ReportsProvider.kt` list, open
  and share the automatic ones.
* `AudioControlService.kt` is the foreground service that hosts all of the above.
