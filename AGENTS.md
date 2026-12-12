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
app/src/test/              unit tests (JUnit 4, no Robolectric); 717 at the last count, with
                           Music balance's simulation (Sim*.kt, MusicBalanceSimTest; reports in
                           app/build/sim/) and randomized invariants (BalanceFuzz, *Invariants*)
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
| Music balance | `MusicBalance` (the control loop), `HandLevel` and `HandGestures` (what a level set by hand means), `BalanceLevels` (Normal, Low, Lowest and the slider), `TrackMemory` (how loud each track gets), `LevelMeter` / `VisualizerMeter` / `LevelMeters` |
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
   While another app plays media that can be heard (a muted feed video doesn't count), a
   200 ms step reads a `Visualizer` on both apps' sessions, `MusicBalance` works out the gain
   that puts the loud parts of the background app's track its offset (4.5 dB unless the user
   moved its slider while held) plus the user's choice of how loud the music stays (`down`:
   Normal 0, Low 4, Lowest 10 dB, or the slider's) under the other, and
   `AppVolumes.applyHolds` puts it on. A track is judged by its loudest tenth and held to that
   all through; `TrackMemory` keeps how loud each track gets, by a hash of its name. The
   other's loudness is a slow estimate that ignores pauses, the quiet before the first word
   and a silent room, and is found again quickly for each new player. 30 s after the other's
   last sound (10 s once its player is gone) the music is let go again. A hold is never above
   the app's own level. The screens show a held app at its held level (`Levels.shown`), and a
   level set while it is held goes through the helper (`AudioControlService.setLevelByHand`):
   while the other plays it becomes the app's offset, and while that is paused a level
   higher than the hold only stands until it plays on (`HandLevel` and `HandGestures` have the
   rules; the app's own level is never lowered that way).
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
is how 0.7.0's Music balance was first run (Android 14, 16 and 17, arm64 images on an Apple
Silicon Mac; `default` images are AOSP without Google apps). Android 14's image is worth its
2 GB: its audio server prints its tables differently (see `docs/RESEARCH.md`), and Music
balance did nothing there until rc7.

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
Keep the emulator's screen on while testing (`adb shell svc power stayon true`): a test
player started while it sleeps can't start its foreground service, and Android freezes it
ten seconds after it leaves the screen, which looks like the helper not seeing it.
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

*Last updated 2026-12-12.*

**Public release: v0.6.2** (2026-12-04): per-app volume, pass-through and the car helper, touch
feedback, the two-line panel rows, reset on closing. Tested on a Motorola razr fold 2026
(Android 16); earlier versions also on a Pixel 10 Pro Fold (Android 17).

**In testing: 0.7.0** on the branch `music-balance`. `v0.7.0-rc1` (2026-12-10) had the first
Music balance; rc2 to rc4 (2026-12-11) the hands-off one (nothing changes until something
else plays); rc4 ran on the Pixel 10 Pro Fold with the real YouTube and YouTube Music; rc5
kept the music from going too far down as a video resumes; rc6 judges a track by its loud
parts (the owner had heard quiet parts turned up to 60 or 70% under a talk) and remembers
each track, with the starting offset that gave the owner's "around 30%" (4.5 dB). The owner
liked rc6 ("you did FANTASTIC with the audio balance") and asked for two things on
2026-12-12: a very in-depth review of the balancing, "refine it to be PERFECT", and then a
choice of how loud the music stays (Normal; Low, "a tad lower"; Lowest, "way lower"; and a
polished slider with the three marked on it, which, while in use, makes the three
unselectable; "the same logic used to balance music, just aiming for the respective lower
volume amounts"). **rc7 has both.**

* The review (2026-12-12), five helpers on rc6's code: two independent reads (engine;
  service and screens), research (how the visualizer measures, what the literature says
  about speech over music: keep 4.5 dB), a simulation that scores every step of 40 kinds of
  listening (`MusicBalanceSimTest`; kept in the tests) and randomized invariant tests (21
  reproductions, all fixed; kept too). What came of it, by commit: Music balance never worked
  on Android 12 to 14 (the track table's format), now it does; a level set by hand counts
  where the hand comes to rest and only for what it was about (a drag to mute or back where
  it began changes nothing; turned up against a paused video it is "for now"); a hand's
  level under a track not known yet no longer creeps up; muted players don't count; meters
  are retried and backed off; track volumes are labelled with the right media volume; a hold
  that ran out while the phone slept is let go at the first sign of life; ten failed steps
  let everything go; the primary's first seconds, a silent room, a quieter video after an ad
  and blips are handled as the simulation scored best; the screens say when an app is held;
  the permission prompt has no dead ends.
* rc7 ran on the Android 14, 16 and 17 emulators (numbers in `docs/RESEARCH.md`): held within
  half a second on all three, a closed video app lets the music up after 10 s, a muted video
  changes nothing, the phone's volume at 0 stops the steps, the hand rules and the level
  choice do what they say; the permission prompt: "Not now" switches the balance off, the
  explanation comes back after the screen is turned, and after two "Don't allow"s (Android
  then answers without asking) the way to the app's settings is offered; after the second
  reads, on Android 16: a - while the music climbs back up makes it quieter, turned up and
  then down a little while paused stays "for now", an unmuted feed video is under the music
  within a second, the level buttons and the slider's names fit at the largest text, and
  the slider switched off goes back to the lit level. **rc7 has not run on a phone.**
* Second reads of the reworked code by the same two reviewers (2026-12-12) found, among
  others: a level turned up while the video was paused and then down a little was taken for
  "how far under" (6 dB louder for good); a provisional offset measured from where the music
  happened to be; a pause in a video's first seconds left the music 13 dB too quiet for ten;
  and, worst, while the music climbed back up after a video its controls showed 100%, so a
  tap on - made it jump to 99%. All fixed in rc7, with tests, the first-seconds rule after
  scoring it in the simulation (the dip after an early pause 8.7 -> 3 dB). Unit tests: 717.

**Not run anywhere yet:** rc7 on a phone; the Motorola with any of them; whether YouTube keeps
one audio session from video to video; whether a gain moved in steps can be heard as steps;
Bluetooth and the car; Android ducking the music under a navigation prompt; an equalizer
app's effect on the primary's session; more than eight sessions wanting a meter; a phone
that sleeps through the release (covered by a point in time, never run).

**Decisions made without asking, to confirm with the owner:** reset on closing is off by
default; tapping "Paused" plays the app again and a paused app stays listed. Music balance:
the music comes back up 30 s after the other app's last sound, 10 s once that app's player
is gone; a background app is never played louder than its own level; an app the user had
turned down by hand keeps that relation instead of the usual distance; moving a held app's
slider while the other plays changes how far under it is held, for good; while the other is
paused, turning it down below its hold does the same and anything above it only lasts until
it plays on (all the way up lets it go); while it climbs back up after the other app, a
move down is its own level from then and a move up goes on up from there; the level button
puts both an app's level and that distance back to normal. The level choice: Low is 4 dB and Lowest 10 dB further under than Normal, the slider
runs from 3 dB closer than Normal to 16 dB further, the buttons run from Lowest on the left
to Normal on the right like the slider, the slider is switched on with "Fine-tune with a
slider" (off goes back to the lit level, on again to where the slider was left), and an
app's own offset is counted from the chosen level.

## Backlog and open questions

* Music balance, from the review, not done: weigh what is measured by the speech band
  (300 to 4000 Hz) rather than broadband RMS, which overrates bass-heavy music by 4 to 7 dB
  against midrange-dense music (log the share in debug builds on a phone first); a quiet rule
  for pauses in a video's first 3 s (the simulation's best candidate, `acquireQuietDb`); undo
  the meter window's dilution at a session's start; a track change acted on at once, not at
  the next step; applause (no fix found); `TRACK_GAP_MS` sits inside the meter window, so a
  gap under about 1.2 s doesn't register; stepping every 300 ms would save a third of the
  steps with no measurable difference. From the service review, not done: a meter on an
  audio-only primary that plays offloaded (Android 16 QPR2 and later) may knock it off the
  offload path (not examined; skip such sessions?); a background app at 100% gets an adjusted
  app's full upkeep (scans, effect checks) while it plays alone; a hold saved a moment before
  a reboot is restored after it (freshness is wall-clock only); a permission taken away kills
  the helper and the next one doesn't take its old meters off; a second media session of the
  background app can be taken for a track change; the slider could mark the own level while
  the app is held.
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
