# AGENTS.md

The handover file for anyone (human or agent) who picks up work on Multi-App Audio. It says what
the project is, how to build, test and release it, what was learned the hard way, and where the
work stands. **Keep the last two sections current: update "Current state" at the end of every
work session.** Details live where they always did (the README for users, `docs/RESEARCH.md` for
platform facts, the code's own comments for the why of each piece); this file is the map.

## What this is

Multi-App Audio is an Android app (`io.github.channelramble.multiappaudio`, repository
`channelramble/multiAPPaudio`) for stock Android 12 and newer, without root:

* **Per-app volume**: a `DynamicsProcessing` effect on each of another app's audio sessions,
  found by reading the system's audio dumps. Controlled from a notification, a Quick Settings
  tile and a panel.
* **Several apps at once**, and **Android Auto pass-through** (an app that never takes audio
  focus keeps playing; a focus helper asks the car for audio on its behalf).
* **Music balance** (0.7.0, in testing): turns a background app (music) down under whatever
  else plays, by measuring how loud both are, and lets it back up when it plays alone.
* Extras: mute apps, pause and resume around calls, reset a level when an app closes, pause and
  play from the panel, problem reports.

Everything system-level is unlocked once over ADB (`adb/multiappaudio.sh`); the app itself only
uses what those grants give it.

## Ground rules

1. **No root, no Shizuku, no dependencies.** The app ships with none (JUnit for tests only). The
   UI is plain Android Views built in code: no Compose, no XML layouts, no AndroidX.
2. **Nothing private in the repository.** No device serials, hardware addresses, account names,
   e-mail addresses, Wi-Fi or Bluetooth device names, vehicle ids, host names or home paths, not
   in code, tests, docs, commit messages or screenshots. Test data is made up. Dumps and
   screenshots from a phone stay outside the working tree. Scan what you push.
3. **Test on a phone before a public release.** Unit tests have missed real bugs every time:
   a helper that wasn't on Android's own list after a restart, a panel that never closed, apps
   judged closed while open. Publish test builds (`-rcN`) freely; tag a public version only
   after the new behaviour has been run on a phone across its failure cases, and after a second
   read of the code by someone who didn't write it.
4. **Do no harm to audio the user didn't ask to change.** Fail towards leaving an app at its
   level. A running app jumping to 100%, or music getting loud by mistake, is the worst bug this
   app can have.
5. **The docs must stay true.** `DocsTest` checks the README, the release notes and
   `docs/RESEARCH.md` against the code. Tag claims in RESEARCH.md as it does: [source],
   [observed], [inferred], [reported], [open]. Say plainly what has not been run on a phone.
6. **Write for the user in plain words**, in the app and in the notes. Lead with what works.
7. **Commits**: a short subject, then what changed and why in prose. End with a
   `Co-Authored-By:` line naming the agent that wrote it. Never commit signing material.

## Layout

```
app/src/main/java/io/github/channelramble/multiappaudio/
  AudioControlService.kt   the helper: a foreground service, all logic on one thread
  Config.kt                every setting (SharedPreferences)
  MainActivity.kt          the main screen: cards, switches, pickers, reports
  MixerPanel.kt            the App volume panel (rows, sliders); hosted by
  MixerActivity.kt           a screen (from the notification and the main screen) or
  MixerDialog.kt             a Quick Settings dialog (from MixerTileService.kt)
  MixerNotification.kt     the notification with - / +; MixerReceiver.kt takes its taps
  MainStatus.kt, MixerStatus.kt   every status text, pure functions, tested
  core/                    everything that can run without a phone (see below)
  ui/                      Expressive.kt (look), ExpressiveSlider.kt, Haptics.kt, Palette.kt
app/src/debug/             debug builds only: SilentPlayerActivity (a test sound source)
app/src/test/              unit tests (JUnit 4, no Robolectric); 585 at the last count
adb/multiappaudio.sh       the one-time setup the user runs over ADB (and its test)
docs/RESEARCH.md           platform facts with sources: read before touching audio behaviour
.github/workflows/         build.yml (every push), release.yml (tags)
.github/release-notes.md   the notes of every version; the top part is for test builds only
tools/autosync.sh          snapshots the working tree to GitHub (see "Auto-sync")
```

`core/` by job:

| Job | Classes |
| --- | --- |
| Read who plays what | `AudioDump` (parses `dumpsys audio` and `media.audio_flinger`), `ScanScheduler`, `PlaybackChanges`, `SessionIds`, `Packages`, `AppAudio` |
| Hold each app's level | `AppVolumes` (which sessions get an effect, keep, repair, drop), `GainEffect` / `DynamicsGain`, `Levels`, `LeftoverEffects`, `Blocked` |
| List apps for the UI | `ActiveApps`, `SessionWatcher` (media sessions; needs notification access) |
| Music balance | `MusicBalance` (the control loop), `HandLevel` (what a level set by hand means), `TrackMemory` (how loud each track gets), `LevelMeter` / `VisualizerMeter` / `LevelMeters` |
| Reset when an app closes | `ClosedApps` |
| The car | `FocusProxy`, `FocusRequests`, `CarWatcher`, `AutoSwitchGuard`, `PassThroughPauses` |
| Reports | `EventLog`, `ProblemReport`, `ReportRedactor` |
| Motorola | `MultiVolume` (their own per-app volume clashes with this app) |

## Build, test, lint

JDK 17 or newer and the Android SDK (compileSdk 36). From the repository root:

```
./gradlew testDebugUnitTest      # the unit tests
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew lintDebug              # CI fails on lint errors
```

CI (`build.yml`) runs all three on every push, plus ShellCheck on the scripts and a release dry
run. A debug build installs beside the release as "MAA dev" (package suffix `.dev`): it can't
replace the release (another signature), but it is a handy second app for tests.

## Releases

* The version being worked on is `baseVersion` in `app/build.gradle.kts`. A tag must match it:
  `vX.Y.Z` is a public release (marked latest), `vX.Y.Z-rcN` a test build (pre-release).
  Pushing the tag is all it takes: `release.yml` builds, signs, verifies and publishes.
* versionCode = major·10000000 + minor·100000 + patch·1000 + stage (rcN → N, final → 999), so
  every test build installs over the one before and the release over all of them.
* `.github/release-notes.md` is published as is. The part between the "Test builds only" marks
  is left out of a public release: put "what to try" there, and say what is untested.
* After a public release, fast-forward the default branch
  (`claude/multi-app-audio-android-auto-y45w56`) to the tag.
* Every build since 0.2.0 is signed with the same key, so updates install over each other with
  the ADB grants kept. `.github/scripts/verify-apk.sh` checks a built APK.
* A cancelled release leaves nothing behind if it is stopped before the publish step; delete
  the tag locally and on the remote before using it again.

## How it works, in one page

`AudioControlService` is a foreground service that starts at boot. All of its state lives on one
`HandlerThread`; a second thread only reads system dumps, which can take a fifth of a second or
hang. Nothing else may touch the state: the screens read `@Volatile` snapshots.

1. **Scan.** A playback callback, media-session cues and timers ask `ScanScheduler` for a scan.
   A scan reads `dumpsys audio` (Android 12 to 16) or `dumpsys media.audio_flinger` (Android
   17, where an app can no longer read the first) through `AudioDump`, which gives players:
   uid, pid, state, usage, session id.
2. **Levels.** `AppVolumes.sync` puts a `DynamicsGain` on every session of an app with a level,
   keeps it for as long as the app's process lives (so the next track starts at the level),
   repairs it when the engine was rebuilt, and drops it when the app is back at 100%.
3. **UI.** `ActiveApps` turns the players into the list the notification and the panel show.
   The panel changes levels through `Config`, then `AudioControlService.volumesChanged`.
4. **Music balance.** A background app alone plays at its own level and nothing is measured.
   While another app plays media too, a 200 ms step reads a `Visualizer` on both apps'
   sessions, `MusicBalance` works out the gain that puts the loud parts of the background
   app's track its offset (4.5 dB unless the user moved its slider while held) under the
   other (a track is judged by its loudest tenth and held to that all through; `TrackMemory`
   keeps how loud each track gets, by a hash of its name), and `AppVolumes.applyHolds`
   puts it on; 30 s after the other's last sound it is let go again. A hold is never above the
   app's own level. The screens show a held app at its held level (`Levels.shown`), and a level
   set while it is held goes through the helper (`AudioControlService.setLevelByHand`), which
   makes it the app's new offset (`HandLevel` has the rules; the app's own level is never
   lowered that way).
5. **The car.** With Android Auto projecting, `FocusProxy` takes audio focus for pass-through
   apps that play alone, since Android Auto only asks the car for audio when an app takes focus.

## Platform facts that took effort

All of these are in `docs/RESEARCH.md` with their sources; this is the short list of what
trips people up.

* Session ids come from the dumps; the DUMP permission is granted over ADB. Android 17 closed
  `dumpsys audio` to apps: AudioFlinger's dump is the source there.
* An effect on a session is kept by Android even if this app's process dies. `LeftoverEffects`
  and `AppVolumes.adoptLeftovers` clean up after a helper that was killed.
* An effect whose session has no player is parked and put back on the next player with that
  session id before a sound comes out: that is how a level survives a track change.
* AudioFlinger's "Notification Clients" list (pid, uid, name) names every live process that has
  used audio. A process is only on it once it has used audio itself, and the list empties when
  the audio server restarts. `ClosedApps` and the helper's own sanity checks go by it.
* Effect order is by insert preference, not by creation: the visualizer is always first,
  DynamicsProcessing last, and DynamicsProcessing is the chain's volume controller. So a
  visualizer on a session with this app's effect reads the sound before any volume; without, it
  reads it after all volume. AudioFlinger's track table gives each track's volumes.
* Creating a `Visualizer` needs RECORD_AUDIO, on any session, in front or not. It starts no
  recording and shows no indicator.
* A Quick Settings tile that opens a screen gets a launch animation in the tile's colour, which
  an app can't turn off; the tile shows a dialog instead (`TileService.showDialog`). Such a
  dialog sits above every app and never closes by itself: `MixerDialog` lists what it listens
  for.
* Motorola gates Android's "multi audio focus" setting, and ships its own per-app volume
  (Multi-volume) that clashes with this app and can't be read or changed from outside.
* `adb reboot` right after granting app-ops loses them; reboot with
  `adb shell svc power reboot`.

## Testing on a phone

* Setup: `adb/multiappaudio.sh` (the README walks through it).
* The helper's own log is mirrored to logcat: `adb logcat -s MultiAppAudio`. Music balance logs
  each second after `adb shell setprop log.tag.MAABalance DEBUG`. "Copy report" on the main
  screen has the state of every part, with private details redacted.
* **A sound source that bothers nobody**: the debug build's `SilentPlayerActivity` plays
  silence as media, so the release app lists "MAA dev" like any app, and it can be paused,
  released, given a media session and killed at will:
  `adb shell am start -n io.github.channelramble.multiappaudio.dev/io.github.channelramble.multiappaudio.SilentPlayerActivity [--es do pause|release|touch|idle] [--ez session true] [--ef level -20]`.
  With `--ef level <dB>` it plays white noise at that RMS level instead (heard, at the phone's
  media volume: turn that down first), which is what Music balance needs: change the level
  and watch the correction follow. A second copy, to have a background app and a primary one,
  is built with `./gradlew assembleDebug -PdevSuffix=.dev2` ("MAA dev2").
* Read levels from the main screen's App volume status line with `uiautomator dump`. With the
  tile's dialog up, a dump may return the screen behind it: tap by coordinates from a
  screenshot. A floating video window swallows taps on whatever is under it.
* Touch feedback can be checked without feeling it: `adb shell dumpsys vibrator_manager` lists
  recent vibrations by package and time.
* Who is on AudioFlinger's client list: `adb shell dumpsys media.audio_flinger`, the lines
  after "Notification Clients".
* `adb shell cmd statusbar click-tile` is no stand-in for a tap on a tile: it stops reaching
  the tile service after a few uses.
* Leave the phone as it was: media volume, levels, stay-awake off, test apps removed.

## Testing on an emulator

No phone at hand is no reason to ship blind: Android's audio system runs the same in the
emulator, and a clean image has nothing private on it, so its screenshots can be shown. This
is how 0.7.0's Music balance was first run (Android 16 and 17, arm64 images on an Apple
Silicon Mac; `default` images are AOSP without Google apps).

```
sdkmanager --install "emulator" "system-images;android-36;default;arm64-v8a"   # 37.0 for Android 17
echo no | avdmanager create avd -n maa16 -k "system-images;android-36;default;arm64-v8a" -d pixel_7
emulator -avd maa16 -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect &
adb wait-for-device    # then wait for: adb shell getprop sys.boot_completed  ->  1
```

`-no-audio` keeps the host silent; the audio server inside still mixes, so effects and
measurements work. Then three copies of the debug build: the helper under test and two test
players (see `SilentPlayerActivity`).

```
./gradlew assembleDebug                       && cp app/build/outputs/apk/debug/app-debug.apk maa.dev.apk
./gradlew assembleDebug -PdevSuffix=.dev2     && cp app/build/outputs/apk/debug/app-debug.apk maa.dev2.apk
./gradlew assembleDebug -PdevSuffix=.dev3     && cp app/build/outputs/apk/debug/app-debug.apk maa.dev3.apk
P=io.github.channelramble.multiappaudio
for f in maa.dev*.apk; do adb install -r $f; done
for g in DUMP POST_NOTIFICATIONS RECORD_AUDIO; do adb shell pm grant $P.dev android.permission.$g; done
adb shell cmd notification allow_listener $P.dev/$P.MediaListener     # media control
adb shell setprop log.tag.MAABalance DEBUG
adb shell am start -n $P.dev/$P.MainActivity
adb shell am start -n $P.dev2/$P.SilentPlayerActivity --ef level -14   # "music"
adb shell am start -n $P.dev3/$P.SilentPlayerActivity --ef level -22   # "video"
adb logcat -s MultiAppAudio MAABalance
```

Things to know: every copy logs under the same tag, and a test player that was reinstalled
starts its own (useless) helper, so read the log by pid when in doubt. To change the helper's
saved settings by hand (`run-as ... shared_prefs/config.xml`), take its notification access
away first (`cmd notification disallow_listener`), then `am force-stop`: with the access,
Android starts the process again at once and the running app writes its own copy back.
`uiautomator dump` waits for the screen to stand still, so it can't see a slider that Music
balance is moving: read the helper's log (`MAABalance`) or take screenshots for that. `MixerActivity` isn't
exported: open the panel with the main screen's "Open App volume". `adb shell wm density 480`
makes the screen 360dp wide to check narrow layouts (`wm density reset` after). The emulator
has no vibrator. `-PdevLabel="Some Name"` gives a copy another name. The images take about
2 GB each: remove them (`sdkmanager --uninstall ...`, `avdmanager delete avd -n ...`) when the
machine is short of disk.

## Auto-sync

`tools/autosync.sh` pushes a snapshot of the working tree to the branch `autosync/<branch>`,
without touching the working tree, the index or the local branch, and without forcing. It is
meant to run every 10 minutes from a scheduler, so that work in progress is never on one machine
only. Each snapshot's parents are the last snapshot and the branch's own head, so real commits
stay reachable and nothing is rewritten. CI skips these branches.

* What goes in: every tracked file as it is on disk, and new files that are source or text.
  Other new files (images, dumps) wait for a real commit.
* What holds it back: a new line that matches a private pattern: hardware addresses by default,
  plus one regular expression per line from the file named by `MAA_AUTOSYNC_PATTERNS` (default
  `~/.config/multiappaudio/autosync-patterns`). **Create that file on any machine that runs the
  sync**, with the serials, names and addresses of the devices used there; it must never be
  committed. A run that is held back says which file matched and exits 3.
* To schedule it on macOS, a LaunchAgent with `StartInterval` 600 that runs the script in the
  working tree; on Linux, a cron line `*/10 * * * * cd <tree> && tools/autosync.sh`. The
  scheduler's log is the only place a held-back run shows: look at it now and then.
* To pick up someone's work in progress: `git fetch origin autosync/<branch>` and look at the
  tip. Don't build on a snapshot's history; take the files.

## Current state

*Last updated 2026-12-11.*

**Public release: v0.6.2** (2026-12-04): per-app volume, pass-through and the car helper, touch
feedback, the two-line panel rows, reset on closing. Tested on a Motorola razr fold 2026
(Android 16); earlier versions also on a Pixel 10 Pro Fold (Android 17).

**In testing: 0.7.0** on the branch `music-balance`. `v0.7.0-rc1` (2026-12-10) had the first
Music balance; `v0.7.0-rc2` to `v0.7.0-rc4` (2026-12-11) have the one described here, rc3
with what the second review found, rc4 with what a bug-test pass of rc3 as published found on
the Android 16 emulator (one thing: a held app raised above its own level and lowered again
seconds later kept the raised own level). rc4 ran on the Pixel 10 Pro Fold (Android 17) with
the real YouTube and YouTube Music on 2026-12-11 and did what it does on the emulators (see
`docs/RESEARCH.md`); `v0.7.0-rc5` only keeps the music from going a little too far down in
the first moment of a video that resumes, seen there. The owner then listened to rc5 (a talk
in YouTube over a drum and bass track in YouTube Music): good around 30%, too loud when the
quiet parts of the song were turned up to 60 or 70%. `v0.7.0-rc6` answers that: a track is
judged by its loud parts and held to that all the way through, each track's loudness is
remembered, and the starting offset is the one that gave "around 30%" (4.5 dB). rc6 is the
one to test. The Motorola has not had any of them.

* `v0.6.3-rc1` (2026-12-05, branch `panel-buttons`): Playing / Paused as a button, mute and the
  percentage as filled buttons. Never released on its own; it is part of 0.7.0.
* rc1's Music balance held a background app around the level the user set, all the time, and
  took an app at 100% down to 30% when it was turned on. The owner turned that down: it makes
  an app quieter for someone who isn't playing anything else. **rc2's is hands-off**: a
  background app plays at its own level alone, is turned down under another app only while
  that one sounds, and comes back up half a minute after. Nothing to set; the slider of a held
  app shows where it is and sets how far under it stays (kept per app).
* Two independent reviews of the code (one per design) and two rounds on emulators found the
  bugs listed in the commits; all are fixed and tested. Unit tests: 585. The second review's
  main finds: two ways a held app's own level went up unasked (its slider taken through 0, or
  dragged past where the hand came to rest), a tap during a paused video that became the
  app's own level, a quiet first second of a video that took the music away for ten, and a
  one-second sound that held the music for thirty with two background apps chosen. What a
  level set by hand means is now one pure function, `core/HandLevel`, with its own tests.

**Run on emulators (Android 16 and 17, 2026-12-10 and -11), with noise of known levels from
test players** (details and numbers in `docs/RESEARCH.md`): the permission flow; measuring
another app's session, from the background too; readings exact and independent of this app's
gain and of the media volume; a background app alone: untouched and unmeasured; another app
starting over it: under it in about a second; a louder and a quieter "song"; a quieter and a
louder "video"; the video paused for a moment, for longer than half a minute, and resumed;
a sound of a second; music starting under a video that already plays; a silent player in
another app; two background apps; the slider, - / +, the level button and mute on a held app,
in the panel, the tile's dialog and the notification; a level moved while the video is paused;
an app the user had at 30% keeping its relation; the helper killed, and updated, while it
holds an app; both apps paused and the music played alone later; the phone's volume changed
under it; the balance switched off, and the permission taken away, while it holds an app; a
held app's slider taken through 0 and dragged past its mark; a video that opens on a quiet
second; with rc3 as published: the permission prompt from the panel's button, sixty quick
taps on the notification's - / + (all counted), reset on closing for a background app, the
music app closed while held and opened again under the video, the phone's volume at 0, two
other apps at once, boost on a held app, a two-minute random soak (no crash, no error, the
music never above its own level).

**Not run anywhere yet:** the Motorola; whether YouTube keeps one audio session from video
to video; how it sounds, and so whether the offset of
`MusicBalance.DEFAULT_OFFSET_DB` and the speeds are right by ear, and whether a gain moved in
steps can be heard as steps; Bluetooth and the car; Android ducking the music under a
navigation prompt; an equalizer app's effect on the primary's session; touch feedback on the
new buttons. From the second review, not yet looked at: the release timer and a phone that
sleeps (covered by a point in time now, never run); more than eight sessions wanting a meter.

**Decisions made without asking, to confirm with the owner:** reset on closing is off by
default; tapping "Paused" plays the app again and a paused app stays listed. Music balance:
the music comes back up 30 s after the other app's last sound (rc1 left it where it was, which
the owner had accepted, but with nothing turned down beforehand there would be no way back);
a background app is never played louder than its own level; an app the user had turned down
by hand keeps that relation instead of the usual distance; moving a held app's slider changes
how far under it is held, for good, also while the video is paused, unless it is pulled all
the way up then, which lets it go; and the level button puts both an app's level and that
distance back to normal.

## Backlog and open questions

* **Asked for by the owner on 2026-12-12, next after the review below:** a choice on the main
  screen of how loud Music balance keeps the music under the rest. "The current level will be
  the normal balance option, a tad lower will be low, and way lower will be LOWEST", plus a
  slider for anything between and around them: polished, not marked experimental, with
  Normal, Low and Lowest marked on it "to give some context to finite adjustments", and while
  the slider is in use the three options can't be selected. "These will not be finite levels,
  rather the same logic used to balance music, just aiming for the respective lower volume
  amounts based on setting." A start is parked on the local branch `balance-levels-wip`
  (`core/BalanceLevels`, `MusicBalance.down`, the settings, marks on `ExpressiveSlider`; the
  main screen's controls, tests and docs are missing).
* **In progress since 2026-12-12:** the owner asked for "a very in depth review of how the
  audio balancing works", to refine it "to be PERFECT", before the choice above is built. Five
  helpers were set on rc6's code: a simulation that scores the engine on realistic scenarios,
  randomized invariant tests, two independent reviews (engine; service and screens) and
  research into how Android's visualizer measures and what the literature says about speech
  over music. Their worktrees are siblings of this one (`mma-sim`, `mma-fuzz`, `mma-review`)
  and are removed when their results are in.

* Music balance: use the DynamicsProcessing limiter as a ceiling for the first second of a
  louder song never heard before; a setting for how long the music waits before it
  comes back up, if 30 s turns out wrong in use; a way to see and set "how far under" as a
  number, if the slider alone confuses. The other app's loudness is only known about half a
  second after it starts (a scan, then on Android 12 to 16 one more reading of AudioFlinger's
  track list): the music is at its own level for that long.
* The notification's - / + have no touch feedback: it would need the VIBRATE permission and a
  check that a vibration from a broadcast receiver is allowed.
* An app that isn't running has no row in the panel. Its level can only be reset from the main
  screen ("Reset all to 100%") or by reset on closing. A line in the panel for such apps was
  considered and not built.
* Reset on closing: the audio-server-restart handling and the media-session rules are covered
  by unit tests only; on Android 17 the check runs off every scan and has not been watched on a
  phone. Browsers that play each tab from another process lose their level when a tab closes.
* Android 17 in general gets less testing than Android 16: check there before a release.
* The main screen draws about three frames a second while it is open and nothing changes
  (`dumpsys gfxinfo`; its poll sets texts that haven't changed). Nothing on a phone's GPU, but
  it is most of the app's processor time on an emulator: measure the helper with no screen of
  the app in front (0.6% of a core while Music balance holds an app, nothing while it doesn't).
* The pre-release list on GitHub is long (every rc since 0.6.0). Deleting old ones was offered,
  not asked for.

## Keeping this file useful

* "Current state" and "Backlog" are the parts that rot. When you finish a session: what was
  released or tagged, what is on which branch, what has and hasn't run on a phone, and any
  decision you made that the owner hasn't confirmed.
* A fact about Android goes into `docs/RESEARCH.md` with its source; only the one-line version
  belongs here.
* If a rule here turns out wrong, change the rule and say why in the commit.
