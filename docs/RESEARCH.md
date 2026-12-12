# Research notes: multi-app audio and Android Auto on stock Android

Sources: AOSP `frameworks/base` for Android 16 QPR1 (`aosp-mirror` main), Android 16 QPR2
(LineageOS 23.2), Android 17 (LineageOS 24.0), crDroid 16.0, and the Android 16/17 framework jars
(hidden APIs included); AOSP release branches (android12-release to android17-release) where a
claim names one; Android Auto 18.1's APK; and dumps and logs from a Motorola razr fold 2026. Paths
below are relative to `frameworks/base`, except AudioFlinger's and the audio policy's, which are in
`frameworks/av`.

Each claim is tagged:
* **[source]** Read directly in AOSP code.
* **[inferred]** Deduced from code plus observed behaviour, not confirmed on a device.
* **[observed]** Seen on a device: its dumps, its logs, or what it did.
* **[reported]** What a user saw, with no log to confirm it.
* **[open]** Not worked out yet.

The project is **ADB-only**: every system-level change is a one-time `adb shell` command that
Android persists, and the companion app only uses permissions granted once over ADB. Mechanisms
that need a live shell-privileged process (sections 2.2 and 3.1) are documented because they are
what a Shizuku- or root-based tool would use, but this project does not use them.

## 1. Why a Pixel pauses the other app

**[source]** All focus arbitration happens in
`services/core/java/com/android/server/audio/MediaFocusControl.java` (`requestAudioFocus`). A new
`AUDIOFOCUS_GAIN` request calls `propagateFocusLossFromGain_syncAf`. That sends
`AUDIOFOCUS_LOSS` to the previous owner, and well-behaved players pause. Since Android 12 the
framework also fades out the loser's players (`FocusRequester#frameworkHandleFocusLoss`), so even
apps that ignore the loss go quiet.

## 2. AOSP already contains a multi-app audio mode

**[source]** `MediaFocusControl` has a second path, gated by `mMultiAudioFocusEnabled`:

```java
if (mMultiAudioFocusEnabled && (focusChangeHint == AudioManager.AUDIOFOCUS_GAIN)) {
    if (isForCall) { /* calls still take focus from everyone in the list */ }
    else {
        mMultiAudioFocusList.add(nfr);                 // no loss sent to anyone
        nfr.handleFocusGainFromRequest(AUDIOFOCUS_REQUEST_GRANTED);
        return AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }
}
```

* Plain `GAIN` requests (music, video) all coexist.
* Transient requests (navigation prompts, assistant) and calls still go through the normal stack.
  They still duck or pause everything in the multi list.
* The mode comes from `Settings.System.MULTI_AUDIO_FOCUS_ENABLED` (`"multi_audio_focus_enabled"`,
  `@hide @Readable`), read when AudioService starts (`AudioService#isMultiFocus` on A17). That means
  **the setting is applied at every boot with no process of ours running**.
* **[source]** SettingsProvider lets the shell uid write any `Settings.System` key
  (`SettingsProvider#enforceRestrictedSystemSettingsMutationForCallingPackage`), so
  `adb shell settings put system multi_audio_focus_enabled 1` works without root. It takes effect
  at the next boot and then stays on.
* **[source]** A regular app can't write this key, even with `WRITE_SECURE_SETTINGS` granted over
  ADB. The same check exempts only system, shell, root and privileged apps; for anything else it
  throws for keys outside `Settings.System.PUBLIC_SETTINGS`. That's why switching it on is an ADB
  command and the app only reads it (reading is allowed because the key is `@Readable`).
* It can also be toggled live with `IAudioService#setMultiAudioFocusEnabled(boolean)`, which needs
  `MODIFY_AUDIO_ROUTING`. The shell holds that permission, but only a running shell process could
  use it. Not needed here: the setting plus one reboot does the same.
* Custom ROMs expose this same mode as a toggle (crDroid 12's "multi-media focus"; AxionOS's
  "Multi-Audio Focus").
* **[inferred]** Samsung's feature changes focus arbitration at this same layer. Whether it uses
  this exact code path, I can't tell from AOSP.

### 2.0 Motorola gates the mode on Smart Connect

**[source]** Read from the `services.jar` of a Motorola razr fold 2026 (Android 16, build
W3WBS36.36-123-2-1). Motorola's `MediaFocusControl#requestAudioFocus` enters the multi-focus
branch only if all of these hold:

* `mMultiAudioFocusEnabled`, **and**
* `com.motorola.internal.app.MotoDesktopManager.isDesktopOrMobileUiConnected(context)`: some
  display is in Smart Connect's desktop, mobile UI or app-stream mode, **and**
* the request is `GAIN` or `GAIN_TRANSIENT`, with content type music or movie and usage media
  or game.

It logs each decision (`mMultiAudioFocusEnabled: …, isDesktopOrMobileUiConnected: …`, then
`enter multi AudioFocus`). Smart Connect (`com.motorola.mobiledesktop`) and Motorola's task bar are
the only preinstalled apps that reference the setting; they switch it on for a desktop session.
AudioService follows the setting live there (`settings put` changed `Multi Audio Focus enabled`
in `dumpsys audio` with no restart).

**[observed]** With the setting on and no external display, `dumpsys audio` showed
`Multi Audio Focus enabled :true` and Apple Music holding `GAIN` in the ordinary focus stack, with
an empty multi list. Stock Android never puts a `GAIN` request in the stack in this mode, which is
how the app detects a build that ignores it (`AudioDump.mediaGainInFocusStack`).

On such a phone the setting is useless, and pass-through (section 3.2) is what lets an app play
alongside others.

### 2.1 The AOSP bug (and Google's fix, which is off on phones)

**[source]** When an interruption ends, `MediaFocusControl#notifyTopOfAudioFocusStack` only gives
focus back to multi-list members that are *locked* owners:

```java
for (FocusRequester multifr : mMultiAudioFocusList) {
    if (isLockedFocusOwner(multifr)) { multifr.handleFocusGain(AUDIOFOCUS_GAIN); }
}
```

Normal media apps are never locked owners, so they never get `AUDIOFOCUS_GAIN` back. The framework
un-ducks a player only in `FocusRequester#handleFocusGain` / `handleFocusGainFromRequest` (via
`PlaybackActivityMonitor#restoreVShapedPlayers`). The results:

* After a Maps prompt, music **stays ducked** until the app pauses and resumes.
* After a call, apps that paused don't resume on their own.

**[source]** Google fixed this in Android 16 QPR2 / 17. The fix sits behind the read-write aconfig
flag `android.media.audio.audio_focus_desktop` (namespace `media_audio`, "audio focus for desktop
behaviors"). That flag is meant for desktop devices and is off on phones:

```java
if (audioFocusDesktop()) {
    if ((canReassignAudioFocus && multifr.toAudioFocusInfo().isLossReceivedTransient())
            || isLockedFocusOwner(multifr)) { multifr.handleFocusGain(AUDIOFOCUS_GAIN); }
}
```

Turning that flag on from the shell is uncertain:

* A17's `device_config` CLI refuses aconfig writes without root (`DeviceConfigService`,
  `Flags.checkRootAndReadOnly()`).
* Newer builds limit which namespaces the shell may write (`protect_device_config_flags`).

The app (**Multi-app audio > Read more**), the README and `adb/multiappaudio.sh fix-flag on` offer
the command, each with its undo (`device_config clear_override media_audio
android.media.audio.audio_focus_desktop`, `fix-flag off`); either takes a restart. The override is
sticky, and the flag is meant for desktops, so the undo matters if focus behaves worse with it. If
the command is refused, nothing is changed.

### 2.2 Repairing it needs a live shell process (not used here)

A shell-privileged helper (Shizuku, root) could register a read-only focus follower (`AudioPolicy`
with an `AudioPolicyFocusListener`; needs `MODIFY_AUDIO_ROUTING`). Once the focus stack is empty
again and the audio mode is back to `MODE_NORMAL`, it could do two things:

1. **Un-ducks stuck players.** It reads `IAudioService#getFocusDuckedUidsForTest()`
   (`QUERY_AUDIO_STATE`). For each ducked uid it issues a test-API `AUDIOFOCUS_GAIN` request
   attributed to that uid (`requestAudioFocusForTest`, `AUDIOFOCUS_FLAG_TEST`) and abandons it
   immediately.
   * In multi-focus mode such a request is granted *without propagating any loss*.
   * It runs `handleFocusGainFromRequest`, the exact framework code path that un-ducks the uid.
   * It only runs when multi focus is on and no external focus policy is installed. Otherwise the
     request would be a real focus grab.
2. **Resumes apps that paused themselves.** For apps that got a notified transient loss while
   playing, it sends `play()` through their MediaSession. That is what `AUDIOFOCUS_GAIN` would have
   triggered.

The ADB-only edition can do the second half for **calls**: with notification access it can see and
control media sessions, and `AudioManager#addOnModeChangedListener` (public) says when a call starts
and ends. Stuck ducks after a navigation prompt can't be cleared without `QUERY_AUDIO_STATE`, which
can't be granted to an app. Pausing and playing the affected app clears it.

## 3. Why multi-app audio stops working in Android Auto

**[source]** An audio policy can register as the **external focus policy**
(`AudioPolicy.Builder#setIsAudioFocusPolicy`). In `MediaFocusControl#requestAudioFocus` that path
runs **before** the multi-focus path:

```java
if (mFocusPolicy != null) {
    if (notifyExtFocusPolicyFocusRequest_syncAf(afiForExtPolicy, fd, cb)) {
        return AudioManager.AUDIOFOCUS_REQUEST_WAITING_FOR_EXT_POLICY;
    } ...
}
// multi audio focus handling only happens below this point
```

With an external focus policy installed, every request is handed to that policy, which decides
alone. `mMultiAudioFocusEnabled` is never consulted.

**[inferred]** Android Auto (`com.google.android.projection.gearhead`) must keep phone-side focus
in sync with the car's head unit, and one way to do that is to install such a policy while
projecting. That would match:

* multi-app audio not working under Android Auto on the Galaxy, and
* Android Auto deciding which app keeps playing (the YouTube → YouTube Music swap).

**[observed]** It doesn't always work that way. On the razr fold 2026 with a Uconnect head unit
there was no external focus policy (section 4.1): Android Auto held ordinary `GAIN` focus and
followed the focus stack as a focus listener. So which of the two it does depends on the phone and
the car (or Android Auto's version), and the policy above is still only inferred.

To check on your phone: while connected, the app's **Android Auto > Read more** shows "Android
Auto deciding audio focus right now: yes" (or "no"; on Android 17, which doesn't let apps read
this, "unknown"). You can also run `adb shell dumpsys audio | grep -i "focus policy"`.

### 3.1 Focus isolation (Android 17; needs a live shell process, not used here)

**[source]** Android 17 added **focus isolation**
(`AudioManager#enterFocusIsolation(uid)` → `IAudioService#enterFocusIsolation(int, IBinder)`,
permission `MODIFY_AUDIO_SETTINGS_PRIVILEGED`, which the shell holds):

* An isolated uid's requests are always granted.
* They don't affect other apps, and other apps don't affect them.
* The isolation check runs *before* the external-policy check. The Javadoc says "Isolated uids are
  not impacted by external policy based focus requests."
* The client-side `AudioManager` wrapper is gated by the `audio_focus_isolation` flag. The
  server-side `AudioService#enterFocusIsolation` is not, so the helper calls the binder method
  directly.
* The isolation is tied to a binder token held by the caller, and ends when that process dies.

That last point rules it out for an ADB-only setup: a one-shot `adb shell` command exits
immediately, there is no shell command for it, and a normal app can't be granted
`MODIFY_AUDIO_SETTINGS_PRIVILEGED`.

### 3.2 AppOps "pass-through" (what this project uses)

**[source]** `IAudioService#requestAudioFocus` calls `HardeningEnforcer#blockFocusMethod`
*before* `MediaFocusControl`, so this also happens before the external focus policy.

* If `OP_TAKE_AUDIO_FOCUS` isn't allowed for the app, the request fails with
  `AUDIOFOCUS_REQUEST_FAILED`.
* Who is affected depends on the version:
  * **Android 16:** only apps with `targetSdk >= 35`. Older targets are waved through.
  * **Android 17:** broader. The deny is honoured for any non-privileged app, except apps
    targeting < 35 while the `hardening_partial` flag is off. "Privileged" means holding
    `MODIFY_AUDIO_ROUTING`, `MODIFY_AUDIO_SETTINGS_PRIVILEGED` or `MODIFY_PHONE_STATE`, which
    YouTube and YouTube Music don't.
* The app therefore never enters anyone's focus arbitration: it can't pause others, can't be
  paused by them, and Android Auto never sees it.
* Downside: players that refuse to start without focus (for example ExoPlayer with
  `handleAudioFocus=true`) won't play at all. If a pass-through app won't start, set it back to
  Android's default: `allow`, or `foreground` from Android 16, where that became the op's default
  (`AppOpsManager`: `MODE_ALLOWED` up to android15-release, `MODE_FOREGROUND` from
  android16-release). **[source]** Not `default`: the shell stores that as `MODE_DEFAULT`, which
  `HardeningEnforcer`/`MediaFocusControl` and AudioFlinger's `OpPlayAudioMonitor` treat as not
  allowed, so the app would stay blocked (or muted, for `PLAY_AUDIO`).
* These apps also don't get focus losses for calls. Outside Android Auto the framework mutes media
  during calls anyway (`MediaFocusControl` → `mutePlayersForCall`). The companion app also pauses
  them while a call is ringing or active and resumes them afterwards.
* AppOps modes are persisted by the system: `cmd appops set <pkg> TAKE_AUDIO_FOCUS ignore` once,
  and it survives reboots with nothing running.

## 4. The YouTube → YouTube Music swap in Android Auto

**[inferred]** YouTube isn't an Android Auto media source. Android Auto's media UI (and the head
unit's "resume media" behaviour) keeps treating the last Android Auto media app as the current
source. When YouTube takes focus while projecting, Android Auto's focus policy sees it, and Android
Auto ends up resuming its own source. YouTube then gets a focus loss and pauses.

What this project does about it:

1. **AppOps pass-through (one ADB command).** YouTube's focus requests never reach Android Auto's
   policy, so they can't trigger the swap.
2. **Undo auto-switch guard (companion app, notification access).** Needed if Android Auto (or YouTube itself) pauses YouTube through
   some other path. The rule: while projecting, if a pass-through app is stopped within N seconds
   (default 15) of starting and another app starts within 4 s of that, pause the other app and
   resume the pass-through app. It gives up after 2 tries per minute, so it can't loop against
   Android Auto.
3. **Settings worth changing by hand.**
   * Android Auto: turn off automatic media start/resume on connect.
   * YouTube Music: turn off letting external devices start playback.

### 4.1 What a drive showed, and what Android Auto does

**[observed]** Motorola razr fold 2026 (Android 16), Android Auto 18.1 (versionCode 181664444) on a
Uconnect head unit, four wired sessions on 2026-11-28. Android Auto keeps its own audio log in
its service dump (`dumpsys activity service com.google.android.projection.gearhead`, "[AUDIO]
Dumping the last N logs"), and every session reads the same:

```
CAR.AUDIO.AFM : Requesting initial Android audio focus
CAR.AUDIO.FOCUS : Sending AUDIO_FOCUS_RELEASE to HU for app null due to Android focus change: LOSS
CAR.GAL.AUDIO.LITE : Got audio focus state from car:AUDIO_FOCUS_STATE_LOSS
CAR.AUDIO.CHANNEL : disabling stream: MEDIA, had focus: false
CAR.AUDIO.MEDIA : Requesting bottom half for stream
CAR.AUDIO.CHANNEL : No bottom half immediately available for stream MEDIA. Waiting 500 ms for focus response.
CAR.AUDIO.CHANNEL : Couldn't get bottom half for 0
```

* At the start of a session Android Auto takes the phone's audio focus itself (an ordinary
  `AUDIOFOCUS_GAIN`, flags `DELAY_OK`, usage `UNKNOWN`), which pauses whatever was playing, and
  tells the car it needs no audio. The car answers `AUDIO_FOCUS_STATE_LOSS`.
* It keeps capturing the phone's media mix. When sound shows up ("Requesting bottom half"), it can
  only send it if the car has given it media focus; it hadn't, so the sound was dropped. This
  happened in all four sessions, including the 9.5-minute one, and Android Auto never once sent
  the car `AUDIO_FOCUS_GAIN`. The car showed its volume (stuck at 22, per the driver) but had no
  phone audio to play.
* No external focus policy is involved (`No external focus policy`; its audio policy has
  `is focus policy= false`). Android Auto follows the focus stack as a focus listener: its log
  shows `Received onAudioFocusGrant` / `onAudioFocusLoss` for every app.

**[source]** Android Auto's code (dexdump of the 18.1 APK; names are obfuscated):

* The focus listener's filter (`jir.e(AudioFocusInfo)`) ignores only call usages, notification
  sounds (`USAGE_NOTIFICATION` with `CONTENT_TYPE_SONIFICATION`) and Android Auto's own request.
  Every other app's focus change is handled. There is no check for media apps or sessions.
* The handler (`jgw.m(int)`) maps the Android focus state to a request to the car: `GAIN` ->
  `AUDIO_FOCUS_GAIN`, `GAIN_TRANSIENT` -> transient, `GAIN_TRANSIENT_MAY_DUCK` -> may-duck,
  anything else -> `AUDIO_FOCUS_RELEASE`, and logs "Sending %s to HU for app %s due to Android
  focus change: %s". It holds a request back only while waiting for the car's previous answer,
  during a voice session ("Deferring GAIN focus request received during voice session"), during a
  call, or when it already has enough focus.

So a pass-through app, which never asks for focus, is captured but never heard: nothing takes
focus from Android Auto, so it never asks the car. Section 3.2's "Android Auto never sees it"
cuts both ways.

**[observed]** Each session ended with the cable: "Critical error 3 detail: 52 msg: io error",
then the USB connection reported disconnected about three seconds later.

**[observed]** On the way out Android Auto takes the phone's audio focus once more: its log says
`CAR.AUDIO.AFM : Request android audio focus on exit` at all four disconnects, and at 22:43:08.532
`dumpsys audio` shows its `GAIN` request (usage media). That pauses every app that follows focus,
but not a pass-through app: a report taken 22 s after the 22:43 disconnect still had YouTube
playing, into the car's Bluetooth, while YouTube Music and Apple Music were paused. So when the car
watcher goes from connected to not connected, the helper pauses the pass-through apps whose media
session is playing (`core/PassThroughPauses.kt`; **Pause pass-through apps when Android Auto
disconnects**, on by default, needs media control). The watcher only takes a disconnect once
Android Auto's provider has said so twice, 3 s apart (`core/CarWatcher.kt`): right after its
process restarts, the provider says "not connected" until Android Auto has told it again, and that
must not pause YouTube mid-drive.

**What the app does (`core/FocusProxy.kt`).** While Android Auto is connected and a pass-through
app is playing with no other app having the car, the helper requests `AUDIOFOCUS_GAIN` (usage
media) itself, which Android Auto forwards to the car as `AUDIO_FOCUS_GAIN`. "Another app has the
car" means another app is playing (media session or actual audio, including a navigation prompt,
which must not be cut off) or holds audio focus (read from the focus stack while AudioService's
dump is readable). It asks only at a fresh reason (Android Auto connects, a pass-through app
starts, the app that had the car stops or lets go), never on a timer, and once more if Android
Auto's own start-of-session grab lands just after it asked. After losing focus to the car it
leaves it there, so it can't fight the driver switching to another source. It tells that apart
from an app letting go by MediaFocusControl's event log ("focus commands as seen by
MediaFocusControl", in the same dump as the stack). When the car switches source, Android Auto's
request ("upon loss from HU") takes focus from whoever had the car, and the loser's permanent loss
follows it: `handleLoss` printed without a code (AUDIOFOCUS_LOSS is -1, which FocusRequestEvent
leaves out), or `dispatch: loss after fade` up to a few seconds later when its sound was faded out
first [observed: 11-28 22:41:49-51, YouTube Music after Android Auto's grab as it connected].
When the app that had the car lets go first, Android Auto releases the car and, on the car's
answer, takes focus again, and that request takes focus from nobody. Only the first is the car's
choice: then no app stopping and no prompt ending is a reason any more, only a pass-through app
starting anew or a new connection (Android Auto starting while car mode is on counts as one).
FocusRequester writes these losses to the log from Android 16 only (15 QPR2's does too, but it
has 15's API level, so the app goes by API 36): before that the log has requests and abandons
alone, and its abandons name no package. There, and where the log no longer has Android Auto's
request (it keeps only the last 50 events), Android Auto taking focus after an app had it, more
than 15 s into a connection, counts as the car's choice, so an app letting go counts as one too
unless a look catches the stack empty in between. The play that `PassThroughPauses` gives a
pass-through app it paused for a call isn't a fresh start either: it doesn't take the car back
from the radio. Android 17, which doesn't let apps see who has audio
focus (it locks AudioService's dump, section 5), shows neither the stack nor the log, so there
the helper can't tell the car taking focus from another app taking it. After the driver picks
the radio, an app or a navigation prompt that stops playing is still a reason to ask, and the
request takes the car back from the radio. Notification sounds don't count there: only players
are seen, and theirs aren't app audio. Multi-app audio mode counts only where Android applies it
(`FocusProxy.multiFocusLive`: not on Motorola, not with an external focus policy, not while a
media app holds plain focus in the ordinary stack).

**[observed]** On the razr fold, with car mode standing in for Android Auto: the helper took focus
when YouTube played alone, gave it back when YouTube paused or car mode ended, and took it again
when YouTube resumed. A specialUse foreground service is allowed to: `TAKE_AUDIO_FOCUS` defaults
to `foreground`, which `AppOpsUidStateTrackerImpl#evalMode` allows up to `UID_STATE_FOREGROUND`.

**[observed]** In the car (2026-11-29): test build v0.6.0-rc8 on the razr fold, wired Android Auto
to the Uconnect head unit. The driver reported that it works perfectly: YouTube on its own is
heard in the car. That build predates the later rules (the settle after another app stops, the
start gap, the hold after a stop, no requests in a call, at most four a minute), which haven't
been in a car yet. Not tried: wireless Android Auto, a second car, or a phone with multi-app
audio mode live.

**[source] [observed]** The `TAKE_AUDIO_FOCUS` app-op is one check; Android's audio hardening is
another, and it can refuse the helper's requests. `HardeningEnforcer#blockFocusMethod` also notes
`OP_CONTROL_AUDIO`, which a process passes only with `PROCESS_CAPABILITY_FOREGROUND_AUDIO_CONTROL`.
`OomAdjuster` gives a foreground service that capability only if it was allowed "while in use"
(`isFgsAllowedWiu_forCapabilities`), and a start from `BOOT_COMPLETED`, from `MY_PACKAGE_REPLACED`
or from the notification listener's bind isn't. A `startForegroundService` from a visible activity
is, and `ActiveServices#setFgsRestrictionLocked` keeps that for the rest of the service's life:
opening the app once gives the running helper the capability until it stops. Without it, the
request is one that "full" hardening refuses:

* Android 16 (android16-release) refuses it only with full hardening on, which there is a
  debugging switch (`mShouldEnableAllHardening`, turned on by `cmd audio set-hardening 1`, below).
  Otherwise the request goes through, and AudioService logs `AudioHardening focus request for req
  1 would be ignored for io.github.channelramble.multiappaudio ... level: full` (seen twice in the
  razr's `dumpsys audio`, 2026-11-29).
* Android 17 (android17-release) refuses it for an app that targets API 37 or newer
  (`isPreCinnamonBun`), isn't privileged and doesn't hold `BLUETOOTH_CONNECT`, while its
  `hardening_strict` flag is on. This app targets 36, so there too it is only logged.

Refused, the request returns `AUDIOFOCUS_REQUEST_FAILED`, and pass-through apps play into a silent
car again. The helper then checks `OP_CONTROL_AUDIO` for itself, says once in its log what helps
(open the app, then pause and play), shows the refusal in what the screen reads
(`Snapshot.proxyRefused`) and saves a car report. The focus helper doesn't retry on its own; it
asks again at its next fresh reason. Keep `targetSdk` at 36 until the helper can also ask from a
context that has the capability (an activity, or a tap on its notification). Before raising it,
try the car helper under full hardening: restart the phone or install the build over the last
one, don't open the app, run `adb shell cmd audio set-hardening 1`, then play a pass-through app
in the car.

* That command turns full hardening on, on Android 16 and 17. It must answer
  `calling AudioManager.setEnableHardening(true)` (16) or
  `calling AudioManager.setHardeningOverride(HARDENING_ENABLE)` (17); on 16 the log line above
  then says `ignored` instead of `would be ignored`.
* `set-hardening 0` undoes it on 16, as does a restart. On 17 use `clear-hardening`:
  `set-hardening 0` there turns hardening off altogether.
* **[source]** Not `set-enable-hardening`, though Android 16's own help (`cmd audio` with nothing
  after it) calls it that: `AudioManagerShellCommand#onCommand` only knows `set-hardening` (and
  `clear-hardening` from 17). Any other subcommand falls through its switch and returns 0 without
  printing anything, so a check with it passes without testing anything.

**Reports.** The app's problem reports include the telling lines of Android Auto's log, and full
reports its whole service dump. Dumping another app's service needs `PACKAGE_USAGE_STATS` besides
`DUMP` (`ActivityManagerService#doDump` -> `DumpUtils.checkDumpAndUsageStatsPermission`); it is a
development permission, granted once with `pm grant`. The dumps name people's devices: the
Bluetooth stack's own dump lists full addresses and names (its volume memory, the bonded
devices), and Android Auto's car record has the car's Bluetooth address and a vehicle id. Since
reports go into public issues, the app masks every address to its last two bytes, as Android's
own logs do, and takes out device names, the vehicle id and media titles
(`core/ReportRedactor.kt`).

Automatic reports are taken where nobody has a hand free: 20 s and 75 s after Android Auto
connects, and, once per connection for each, 5 s after a sign that the car went quiet (the phone's
media volume at 0, the helper losing its focus more than 15 s into the connection while a
pass-through app plays, or Android refusing its request). The pass-through app often starts
minutes after connecting, which the first two miss. A Bluetooth output gets one 20 s after it
connects, and none while Android Auto is connected, since the car's own Bluetooth connects too.
Two reports are at least 10 s apart. Each kind keeps its own newest few
(`ProblemReport.saveAutomatic`: four from the car, two from Bluetooth), so earbuds connecting at
home can't push a drive's reports out. They stay in the app's own folder, which Android 11+ hides
from file managers, so the app lists, opens and shares them itself (`SavedReports`, through its own
read-only `ReportsProvider`), and Auto Backup and device transfer leave them out
(`res/xml/data_extraction_rules.xml`, `backup_rules.xml`).

**[observed]** The same evening's Bluetooth silence had nothing to do with focus. The Bluetooth
stack's `AvrcpVolumeManager` keeps a volume per device (`dumpsys bluetooth_manager`, "Device
Volume Memory Map") and had `Uconnect : 0`. The head unit doesn't support absolute volume
(`avrcpSupportsAbsoluteVolume … support=false`), so each time it became the active A2DP device
AudioService applied index 0 (`onSetBtActiveDevice dev:0x80 volIdx:0`), the resulting
`VOLUME_CHANGED` was stored again as 0, and the car's own knob could never change it. A set of
earbuds that was also in range took over as the active device every time the car's A2DP dropped,
at its own remembered volume. The app can't write that memory; it reports when the phone's media
volume is 0 while apps are playing (`AudioControlService.silentOutput`).

Still unknown:

* Whether the head unit or Android Auto's autoplay starts another media app when the helper's
  request gives the phone the car's audio.
* Whether YouTube pauses itself when it detects car mode or projection.
* With multi-app audio on (other phones), a `GAIN` request sends no loss to Android Auto. Its
  focus listener still sees the grant, so it should still ask the car; not yet seen.

## 5. Per-app volume and mute without root or Shizuku

**[source]** AOSP has no per-app volume. The `…StreamVolumeForUid` methods in AudioService set a
*stream's* volume on behalf of an app (used for remote MediaSession volume), not a separate level
per app. Samsung's Sound Assistant implements per-app volume inside its own audio framework.

**Mute (ADB only).** `OP_PLAY_AUDIO` (`cmd appops set <pkg> PLAY_AUDIO ignore`) silences an app's
players at the system level. PlaybackActivityMonitor reports these players as muted with
`MUTED_BY_OP_PLAY_AUDIO` ("opPlayAudio" in `dumpsys audio`). The mode is persisted by AppOps, and
the app keeps playing silently.

**Volume levels (companion app).** This uses the equalizer-app technique:

* Any app with `MODIFY_AUDIO_SETTINGS` (a normal permission) can attach an audio effect to another
  app's audio session.
* The app attaches `android.media.audiofx.DynamicsProcessing` (public since API 28) and sets its
  input gain: negative to turn an app down, up to +6 dB with a limiter to boost it.
* Finding each app's session ids takes a system dump that needs `android.permission.DUMP`. That
  is a development permission a user can grant once with `pm grant`. The app reads the dump
  in-process through the public `Debug.dumpService(…)`, no shell involved:
  * Up to Android 16, `dumpsys audio`. PlaybackActivityMonitor lists every player as
    `AudioPlaybackConfiguration piid:… u/pid:UID/PID state:… attr:… usage=… sessionId:N …`.
  * Android 17 locks AudioService's dump for apps: `Debug.dumpService("audio", …)` throws
    `SecurityException: Access denied, requires: anyOf={MODIFY_AUDIO_ROUTING, QUERY_AUDIO_STATE,
    MODIFY_AUDIO_SETTINGS_PRIVILEGED}`, and none of those can be granted over ADB (no
    `development` flag). `dumpsys media.audio_flinger` still only needs `DUMP`, and each
    playback thread lists its tracks as `Id Active pid/uid Session PortId State Flags Format
    ChannelMask SampleRate StreamType Usage …`, with usage as `audio_usage_t` in hex. Builds
    differ after the sample rate (the Pixel 10 Pro Fold's CP3A.260905.009 adds an `x` column), so
    the app finds the usage column from the header line. The app falls back to that. Verified on
    the Android 17 emulator image (CE2A.260420.019) and a Pixel 10 Pro Fold (CP3A.260905.009).
  * AudioService's focus details (the multi-focus flag, an external focus policy) have no
    AudioFlinger equivalent, so on Android 17 the app can't confirm them.
* **[source]** How long an effect lasts, and why new tracks used to start loud
  (`frameworks/av/services/audioflinger/AudioFlinger.cpp`, Android 16 QPR2):
  * Creating an effect takes a reference on its session for the creating process
    (`AudioEffect::set` → `acquireAudioSessionId`). `purgeStaleEffects_l` only removes effects
    whose session has no reference left, so an effect outlives the player it was created for.
  * An effect on a session with no player isn't lost. `createEffect` says: "If no output thread
    contains the requested session ID, park the effect to the orphan chains. The effect chain
    will be moved to the correct output thread when a track with the same session ID is created."
    `createTrack` does that move ("move effect chain to this output thread if an effect on same
    session was waiting for a track to be created") before the track can play.
  * **[source] [observed]** That also works for a session nothing has played on yet, which is how
    a freshly started app gets its level before its first sound. A scan can only find a session
    once it has a player, and an app creates its player and starts it within 2 ms **[observed:
    YouTube Music on a Pixel 10 Pro Fold, Android 17: "new player" at :59.829, "started" at
    :59.831]**, so the level used to land 90 to 200 ms later (one AudioFlinger dump, 40 to 230
    ms there while music starts, plus the effect), heard as loud, then dropping. But session ids
    come from one counter for the whole phone, each 8 above the last
    (`AudioFlinger::nextUniqueId`), and an app takes its id when it builds its player: ExoPlayer
    in its constructor, before the app's media session exists. So when an adjusted app's media
    session appears, starts loading or changes track, the helper asks for a session id of its own
    (`AudioManager.generateAudioSessionId`) and puts the app's level on the ids handed out since
    it last asked (`core/SessionIds.kt`, `AppVolumes.expect`). **[observed]** on the Pixel: YouTube
    Music's id was the one right before the helper's own, in six fresh starts out of six, 0.3 to
    13 s before its first sound, and the dump then showed the effect chain on the track's thread.
    A wrong guess sits on an id nothing plays on and is dropped after ten minutes; one that turns
    out to be another app's comes off at the scan that app's start causes, and isn't guessed
    again. Without media control there are no cues, and the first 0.1 to 0.2 s after an app
    starts stay at full volume **[observed: 202, 110 and 123 ms]**.
  * **[source]** Why the Quick Settings tile shows the panel in a dialog (`MixerDialog`,
    `TileService.showDialog`) and not as a screen: a tile that opens a screen gets SystemUI's
    launch animation, and an app can't opt out. `CustomTile.startActivityAndCollapse` builds an
    `ActivityTransitionAnimator.Controller` from the tile that was tapped; its ghost
    (`GhostedViewTransitionAnimatorController`) draws the tile's own background, the accent colour
    while the tile is active, growing to the opening window's bounds over 500 ms, under a layer
    in the window's background colour (transparent for a translucent window, behind a flag) that
    is then cut out to show the window (android16-release). For the see-through panel that was a
    flash of colour across the whole screen. A tile's dialog is shown by the app itself.
  * **[observed: Pixel 10 Pro Fold, Android 17, tile recorded at 60 fps]** With the tile lit, the
    screen-opening tile grew a square of the accent colour over the screen (up to a third of it
    that colour in one frame); as a dialog nothing of the kind shows. The dialog's window is of
    type `QS_DIALOG`: above every app, under the status bar and the shade, and it keeps the
    focus while the app under it changes. So nothing closes it for the user, and it has to see
    them leave: Home and Recents (key or gesture) arrive as `ACTION_CLOSE_SYSTEM_DIALOGS`
    (the gesture's reason reads `recentapps`); none is sent as the dialog opens. The
    home gesture on the home screen itself sends nothing; the dialog only gets a touch that
    starts in the gesture strip and is then cancelled, and closes on that. Turning the screen
    and switching between light and dark reach it as a configuration change (the launcher on
    the folded Pixel doesn't turn; Settings does). `cmd statusbar click-tile` is no stand-in
    for a tap: after the first few it stopped reaching the tile service.
  * **[source + observed]** Telling that an app has closed (`core/ClosedApps`, for "reset to
    100% when it closes"): AudioFlinger's dump lists its "Notification Clients", one line per
    live process that has used audio, as `pid uid name` (`AudioFlinger::dumpClients`, the same
    in android12-release to android14-release; seen on a razr with Android 16: 28 processes,
    the audio server itself among them as uid 1041). A process is dropped from it when it dies.
    So an app whose uid is in no line has no process left that ever played: it has closed, or
    has started again without a sound yet. What the list can't tell, each handled by keeping
    the level: an app that is open and hasn't played, or whose audio comes from a helper
    process of its own that it replaces while it stays open (its media session, readable with
    notification access, shows that it runs); an app whose audio another process plays for it
    is never listed; the list starts empty again when the audio server restarts (its own pid
    in the list changes), and apps only rejoin as they next use audio. A process that has
    only called `AudioTrack.getNativeOutputSampleRate` is listed too, which is how the helper
    makes sure it is in the list itself before it trusts one. Nothing tells an app that
    another has closed, so the list is read 1.5 s and 8 s after a hint (a player or media
    session gone, a level set), then every 15 s, doubling up to 5 minutes; at once when an
    app plays from a process the last reading didn't have.
    **[observed: razr, Android 16, with a debug build that plays silence]** Turning the
    setting on put an app that wasn't running back to 100% within seconds and left two
    running ones. A playing app that was killed went back within 3 s. Paused, and with its
    player released but its process alive, it kept its level. Left out in Choose apps, it
    kept its level when killed, and went back 2 s after it was ticked again.
  * **[source + observed on emulators]** Music balance (`core/MusicBalance`, `core/LevelMeter`)
    measures how loud apps play with the `Visualizer` effect in `MEASUREMENT_MODE_PEAK_RMS`: the
    RMS over its last 25 buffers, in millibels below full scale, -9600 for silence or for
    nothing in two seconds (`EffectVisualizer.cpp`, android16-release). The buffers are its
    output thread's: 25 x 1088 frames at 48 kHz, 0.57 s, on the emulator's mixer ("Normal frame
    count" in the thread's dump), and **[inferred]** up to about a second on a deep-buffer
    thread. So a session that has just begun to sound reads low for that long, by how much of
    the window is still silence (10 log10(k/25) with k of the 25 buffers sounding), and a paused
    session is fed silence. What it measures depends on the session:
    * Effects run in the order of their insert preference, whatever order they were created
      in (`EffectChain::getInsertIndex_l`): the visualizer is `INSERT_FIRST`, DynamicsProcessing
      `INSERT_LAST`. So on a session with this app's effect the visualizer reads the sound
      before this app's gain.
    * DynamicsProcessing is `EFFECT_FLAG_VOLUME_CTRL` and answers `EFFECT_CMD_SET_VOLUME` with
      unity ("apply no volume before effect"), taking the volume as its output gain. The mixer
      hands all of a track's volume (the app's own, the volume shaper's, the phone's) to the
      chain's volume controller (`MixerThread::prepareTracks_l`, `EffectChain::setVolume_l`).
      So with this app's effect on a session, the visualizer there reads the app's sound as
      the app made it, the same at any media volume; without, it reads the sound after all
      volume.
    * **[source + observed: Android 14 (API 34) emulator, 2026-12-12]** Up to Android 14, and in
      the first Android 15 release, the track table's client column is `Client` with the pid
      alone, not `Client(pid/uid)` (`Tracks.cpp` of android-12.0.0_r1, 13.0.0_r1, 14.0.0_r1 and
      15.0.0_r1), and up to Android 14 an effect's state line has no `Internal` column
      (`Effects.cpp`; 15.0.0_r1 has it). Builds before 0.7.0-rc7 read no track at all there, so
      no other app's loudness was ever known and Music balance held nothing on Android 12 to
      14. A track's uid now comes from the "Notification Clients" list (`pid uid name` on all
      of them); a dump of the API 34 emulator is a test fixture.
    * To compare the two, AudioFlinger's track table has each track's volumes: `G db` is all of
      it (set before the volume is handed to an effect, so it reads the same either way),
      `L dB` / `R dB` the app's own, `VS dB` the volume shaper's, each printed `%5.2g`. A
      reading from a session without this app's effect has `G - (L + VS)` taken off again: the
      phone's part. The table is read again whenever the media volume has changed.
    * Which sessions have a volume controller is in the dump too: each effect is listed under
      its session with its state and its flags in hex, where `(flags & 0x1C0) == 0x40` is
      `EFFECT_FLAG_VOLUME_CTRL`. On a razr the app sessions also carry Qualcomm's volume
      listener and Dolby's effect, which only ask to be told the volume (0x80) and hold
      nothing. Another app's DynamicsProcessing (an equalizer app's) does hold it, so a
      primary session with one is read as "before all volume" as well.
    * **[source]** The playback callback an app gets hides each player's muted state:
      `AudioPlaybackConfiguration.anonymizedCopy` sets it to 0 for an app without
      MODIFY_AUDIO_ROUTING (android-14.0.0_r1 and 16.0.0_r1), as it hides the uid and the
      session. So a feed video that plays muted and is then unmuted shows no change there, and
      only a scan of the dump (`mutedState:clientVolume`, or a track volume of -inf in
      AudioFlinger's table) tells. While the music plays beside such a player, every playback
      change is followed by a scan.
    * Android ducks and fades a player with a volume shaper (`VS dB`), not with the track's
      own volume. The background app's reading leaves it out, or the balance would turn the
      music back up under a navigation prompt; the primary's keeps it, since a faded-out
      video is a quieter one. Prompts themselves (navigation, assistant) aren't measured as
      primary audio.
    * Creating a visualizer needs RECORD_AUDIO on any session
      (`AudioFlinger::createEffect`), by a check that passes for any app holding the
      permission, in front or not (`recordingAllowed`: only a hard denial fails it), and that
      starts no recording op, so no microphone indicator shows. Nothing checks whose session
      it is (there is a TODO about that in `createEffect`).
    * A software effect is refused on a session that has a low-latency (fast) track, and a
      new track on a session with one loses the fast path ("Do not accept FAST flag if the
      session has software effects"), so games (USAGE_GAME) aren't measured at all. Direct
      output threads refuse every effect.
    * **[observed: Android 16 (API 36) and Android 17 (API 37) emulator images, AOSP, arm64,
      2026-12-10]** with a debug build as the helper and two more copies of it playing white
      noise of a known RMS level (`SilentPlayerActivity`): a visualizer on another app's
      session is created with RECORD_AUDIO granted "while using the app", also while the helper
      has no screen in front. Noise made at -14 dB reads -14.0 dB on the session with this
      app's effect, whatever this app's gain (-10.5 dB, -60 dB) and whatever the media volume
      (track `G` at -33 dB). Noise made at -22 dB on a session without reads -21.5 dB once the
      phone's part of the track's volume is taken off, at any media volume; with this app's
      effect on that session too and a level of -6.3 dB it comes to -27.8 dB. A track whose app
      set its own volume to half (`AudioTrack.setVolume(0.5)`) prints `L dB` and `R dB` as -6
      and counts as 6 dB quieter. AudioFlinger lists the visualizer before DynamicsProcessing
      on the shared session. The helper's steps cost under 1% of one core.
    * A track's line in that table describes the track at the moment the table was printed.
      **[observed: Android 16 emulator]** Read against the line of the same session from
      while its player was paused, a "video" that had just resumed measured +67 dB, and the
      music stayed loud for seconds until the next reading of the table. A line now counts
      only when the table was read after the session got its meter and the track played
      then; the table is read again every second during a player's first six (apps fade in
      with a volume shaper), then every 15 s; and a reading above full scale before the
      phone's volume is thrown away. **[observed: the same]** A line read in the first
      moment of a track is no better: AudioService calls a player started a little before
      its track is active, and a track that has just become active is still on its way up to
      its volume, so that the same "video" read as louder than full scale in two starts out
      of five. A line counts from 150 ms after the session got its meter.
    * **[observed: the same emulator images, 2026-12-10 and -11, with the build that holds a
      background app only while something else sounds]** "Music" (noise at -14 dB) alone, with
      the balance on: no visualizer on any session, no steps. A "video" (noise at -20 dB)
      started in the other test player: its loudness was on hand 0.2 to 0.3 s after the helper
      saw the player start (the track's line has to be read a moment after the track began,
      see above; five runs on Android 16), the music went down 1.6 dB every 50 ms from then,
      and was 6 dB under the video, at -11.5 dB, 0.6 to 0.7 s after the video started. A "song" 6 dB louder was down within a second; one 6 dB quieter came
      up 3.8 dB in 10 s and 5.2 dB in 20 s. The video paused: the music stayed for 30 s, then
      came up 2 dB a second, and the visualizers were gone. The next "video" 10 dB quieter,
      after a pause of 2 s: the music was 6 dB further down 2 s after it started, stayed
      there until the video had played for 6 s (it may only have been a quiet beginning),
      and was within 1 dB of its place a second later (from rc7 those first seconds last 3 s,
      and a video is measured against how loud the last one was: see below). A "video" that began with a second at
      -50 dB and went on at -20 dB: the music went 6 dB under its usual place, not 25, and
      was back 4 s after. One 16 dB louder in the same player, with no pause: the music came
      up over some 15 s. A sound of about a second from the other player: the
      music went down, was on its way back some 3 s after the sound ended, and at its own
      level about 9 s after it began. The music started under a video that already played:
      its effect was at the last held gain before its first sound. Started under a player
      that had been measured and gave no sound: at its own level from the start, and held
      within a second of that player starting to sound. Two background apps under one video:
      each held by its own loudness. The app the music was held under made a background app
      as well: it stayed at its own level, and the music came back up from 3 s later. The
      helper killed, and replaced by an update, while it held the music: the new one put its
      effect on at the held gain. The phone's volume moved by 4 and 8 steps: the video's
      loudness read within 0.8 dB of before. An app at 30% by hand: untouched for 11 s of
      both playing, then held at that very level, 4.9 dB under the video. A held app (own
      level 47%) dragged down to nothing and back up to 30%, and up to 80% and back to 33%:
      held there each time, its own level still 47%. One tap on + while the video was paused:
      held 1% higher, own level untouched; dragged to the top while it was paused: at its own
      level at once, and under the video again when that played on. Muted before the video
      started and unmuted during it: at its held level from the first step.
    * **[observed: Pixel 10 Pro Fold, Android 17, 0.7.0-rc4, 2026-12-11, YouTube Music under
      a talk in YouTube, speaker at volume 3 of 25]** Both apps' sessions take a visualizer,
      and both play together (YouTube as a pass-through app). Their tracks' lines read `L dB`
      and `R dB` 0 and `VS dB` 0: neither app sets its loudness with the track's volume, so
      whatever normalising they do is in the sound that is measured. The talk's loudness
      estimate stayed between -17 and -20 dB while single readings ran from -14 to -35 dB
      (pauses); songs measured from -16 dB (a quiet part) to -10 dB, and one that went from
      -16.5 to -11 dB was taken down by 5 dB within three seconds. Held 6 dB under the talk,
      a loud song stood at 19 to 23% on its slider. The talk paused from the panel: the music
      stayed 28 s, then came up 2 dB a second. Resumed: YouTube's first sound came 0.8 s after
      its player was called started, and read 20 dB too quiet for the first few steps (rc4
      took the music 3 dB too far down for two seconds on that; see `FIRST_MS`); the music
      was in its place half a second after the first sound. The music paused and started
      again under the talk: at its held gain from the first step. The helper took 1.9% of one
      core while it held the music, measured over 30 s with none of its screens open.
    * **[reported by the owner, 2026-12-11, Pixel, rc5]** A talk over a drum and bass track:
      right "around 30%", too loud in "some parts of the song" where the music stood at 60 to
      70%. **[observed in the log of the same kind of session]** Those are the song's quiet
      parts: its intro read -26 dB, a part before the drop -16.5 dB, the drop -11 dB, and rc5's
      estimate of "how loud this music is" followed each within seconds, so the quiet parts
      were turned up by what they were quieter. From rc6 a track is judged by the level its
      loudest tenth reaches and held to that; the estimate comes down no faster than 4 dB a
      minute, and only as far as that level. The numbers above for "a song 6 dB quieter came
      up 3.8 dB in 10 s" describe the builds before it. **[observed: Android 16 emulator,
      rc6's code]** under a "talk" at -19 dB, a "song" never heard before with an intro at
      -22 dB, a drop at -11, a break at -18: 25% all the way through, where the last track
      had left it (a track's first half minute doesn't bring the estimate down). The next
      track, never heard, at -16 all through: 26% after 35 s, 42% after 95 s. The first one
      again, on its intro: 24% within six seconds and through the intro, from what was
      remembered of it (a hash and -10.5 dB, in a file of its own). A track skipped after
      45 s of its intro was not remembered, and was not turned up the next time.
    * **[inferred: a simulation, 2026-12-12]** `MusicBalanceSimTest` plays 40 kinds of
      listening through the engine as the service steps it: talks with the syllables and breaths
      of two synthetic voices (macOS `say`, as 20 ms levels) and pauses of their own, songs with
      intros, breaks and drops, ads, jingles, applause, room tone, feeds, a level set by hand,
      through a model of the visualizer's window. Each step is scored against where the music
      should be: its loud parts 4.5 dB under the talk's loudness (the 40th percentile of its
      readings while speaking, which is where rc6's estimate settles, on the phone too). Over
      six sets of material, rc6 against rc7: more than 3 dB too loud 5987 s against 3141 s, and
      as heard (the music's sound of the moment) 2832 s against 925 s; more than 6 dB too quiet
      9248 s against 8020 s; the talk over a drum and bass track its owner liked settles within
      0.15 dB of where rc6 had it. What changed for it is in the commit "the engine after the
      simulation". It is a model: no phone, no real app, no ear.
    * **[observed: Android 14, 16 and 17 emulator images, 2026-12-12, rc7's code]** "Music"
      at -14 dB alone: no meter, no steps. A "video" at -20 dB starting: the music under it
      0.2 to 0.5 s after its first reading, held at -10.0 dB (4.5 dB under), on all three; on
      Android 14 that is new (see above). Paused after 15 s: held 15 s, then let go. The video
      app closed after it had played for half a minute: the music on its way up 10 s after
      the last sound, at its own level 5 s later. A video playing with its own volume at 0
      (as in a feed): no meter after its first moment, nothing held; unmuted, held within a
      second. The phone's media volume at 0: no steps, the hold kept; back up, held where it
      was. On Android 14: three taps on + while the video played moved the offset from 4.5
      to 3.8 dB at once, and it stayed; five taps on + while it was paused played the music
      higher until the video played on, and the offset stayed 3.8; three taps on - while it
      was paused made it 4.6 dB. On Android 16, how loud the music stays: Low held it 8.5 dB
      under the video, Lowest 14.5, Normal 4.5, the slider at 7 dB quieter than Normal 11.5,
      each within a second of the change.
    * Not known yet: how rc7 sounds, on any phone; whether a gain moved in steps of 1.6 dB
      every 50 ms can be heard as steps; how the simulation's speech compares with real
      talks. Not run: Bluetooth, the car, the Motorola.
  * **[source]** Touch feedback goes through `View.performHapticFeedback` (`ui/Haptics`): no
    permission, the phone's touch feedback setting applies, and the maker's tuning is used. How
    Android plays the constants (`HapticFeedbackVibrationProvider`, android16-release), lightest
    first: texture tick (`CLOCK_TICK`, `SEGMENT_FREQUENT_TICK`; `TOGGLE_OFF` is a low tick), tick
    (`CONTEXT_CLICK`, `SEGMENT_TICK`, `GESTURE_END`; `TOGGLE_ON` at half strength), click
    (`VIRTUAL_KEY`, `CONFIRM`), heavy click (`LONG_PRESS`), double click (`REJECT`).
    `TEXT_HANDLE_MOVE` only plays where the phone's configuration allows it, and `KEYBOARD_TAP`
    follows the keyboard's vibration setting, so neither is used. `Switch` has no feedback of
    its own. The slider plays at most one grain every 28 ms, so that
    a fast drag doesn't run them into a buzz (SystemUI's own volume slider spaces its ticks by
    progress instead). **[observed]** Tried by the user on a Moto razr fold (Android 16) and
    kept as it is.
  * **[observed]** A scan must not wait for the previous one's rest when a player has just
    started: with dumps of up to 230 ms, twice that again was up to half a second at full volume.
    Such a scan now starts as soon as the dump thread is free (`ScanScheduler`, urgent).
  * Players come and go while an app keeps its session id: ExoPlayer generates one id per player
    instance and reuses it for every AudioTrack it creates **[observed]** (on the razr, YouTube
    Music and Apple Music each kept one session id for a whole evening). So the app holds its
    effect on a session after the last player went away, for as long as the app's process runs,
    and the next track has its level from the first sample, also after a long pause. A session
    id dies with its process, which the app reads from AudioFlinger's dump: "Notification
    Clients" lists every live process that has used audio (`AudioDump.clientPidsOf`,
    `AppVolumes.processesSeen`). An effect whose app was in that list and is gone from it is
    released; one that was never seen in it goes after six hours (`AppVolumes.KEEP_MS`), a
    running app's after a day (`KEEP_RUNNING_MS`, only against a reused process id).
    Each app keeps four such effects at most (`MAX_KEPT_PER_APP`), so an app that plays each sound
    on a new session can only push out its own. Versions up to 0.5.0 released the effect as soon
    as the player left the dump, then waited for the next scan to attach a new one; the 0.6.0 test
    builds up to rc8 kept it for six hours, and rc9 for three minutes because of the next point,
    which brought the loud starts back whenever an app played again after a longer pause.
  * **[source]** A kept effect stays enabled, and an enabled `DynamicsProcessing` keeps every app
    off compressed offload up to Android 16 QPR1. Its descriptor doesn't set
    `EFFECT_FLAG_OFFLOAD_SUPPORTED`, and `EffectDescriptorCollection::isNonOffloadableEffectEnabled`
    looks at enabled music effects on any session (it has no session filter in android12-release
    to android16-qpr1-release): `AudioPolicyManager::isOffloadSupported` and `openDirectOutput`
    refuse offload while one exists ("This may prevent offloading in rare situations where effects
    are left active by apps in the background"). Music then decodes on the CPU instead of the DSP,
    which costs some battery in long screen-off listening. 16 QPR2 scopes the check to the track's
    own session (and the output mix), so there only the adjusted app is affected. That cost is
    accepted while the adjusted app runs: turning the effect off, or dropping it, would start the
    app's next sound at 100%.
  * **[source]** Also, while it's enabled, AudioFlinger suspends the global (output mix) effects on
    that output (`ThreadBase::checkSuspendOnEffectEnabled`: "This gives the priority to well
    behaved effect control panels and applications not using global effects"), as for any
    equalizer app. **[observed]** Not every one: on the razr fold 2026, Dolby's `DAP` on session 0
    stayed enabled and not suspended next to our enabled effect on session 401 (and another app's
    Loudness Enhancer). **[inferred]** That build exempts it.
  * A player is listed from the moment it's created (`state:idle` in `dumpsys audio`, a stopped
    track in AudioFlinger), so a scan that runs before it starts attaches in time. Nothing tells
    an app that a player was created, though: `PlaybackActivityMonitor#trackPlayer` dispatches
    no callback, and the first one comes with `PLAYER_STATE_STARTED`. The public callback also
    carries no owner or session (`AudioPlaybackConfiguration#anonymizedCopy` clears both), which
    is why the dump is needed at all. With notification access the app scans while an adjusted
    app's MediaSession is buffering or changing track, which is usually early enough.
* **[source]** `DynamicsProcessing` takes over the session's volume. Its descriptor sets
  `Flags::Volume::CTRL` (`media/libeffects/dynamicsproc/aidl/DynamicsProcessing.cpp`), so
  AudioFlinger hands the track's whole volume (stream volume, ducking, fades) to the effect and
  mixes the track at unity; the effect applies it as its output gain
  (`DynamicsProcessingContext::setVolumeStereo`). Two consequences:
  * Volume changes on an adjusted app are stepped by the effect instead of ramped by the mixer.
  * The effect's state matters on every output. When a session moves to another output (Bluetooth,
    Android Auto's capture mix) its chain is moved and reconfigured (`setCommon`), which doesn't
    rebuild the engine. The app therefore reads every effect's gain back after the outputs change
    or control of an effect changes hands, every 10 s (`AppVolumes.CHECK_MS`) for each playing
    adjusted app without a dump (`AppVolumes.verifyAll`), and at each scan for any effect not
    checked in the last 10 s, and sets the gain again if the engine reports something else.
* **[observed]** On the Motorola razr fold 2026 (Qualcomm, Dolby) the audio server itself adds two
  effects to every playing music session: `Qti-MusicVolumeListener` and Dolby's `Music Volume
  Listener`, both "volume: requires indication". They come and go with playback; ours stays (the
  kept effect was still on the session, alone, while the app was paused, and no new attach was
  needed on resume). In the chain the Qualcomm listener sits before `DynamicsProcessing`, so by
  `EffectChain::setVolume_l` it is told the volume the controller hands back (unity) instead of
  the real one. Whatever it tunes from the music volume is then tuned for full volume while an
  app is adjusted. Not something an app can change.
* **Motorola's Multi-volume** (`com.motorola.dynamicvolume`, `/product/priv-app/MotoMultiVolume`)
  is a second per-app volume on Motorola phones, used from the system volume panel. It clashes
  with this one.
  * **[source]** It is a privileged app (`MODIFY_AUDIO_ROUTING`). It keeps a level per app and per
    output type in its own database (`relative_volume`, `app_volume`, `auto_mute`, each with a
    `device_type` column) and applies them inside the audio server through Motorola additions to
    `android.media.AudioSystem`, reached by reflection (the phone has
    `ro.audio.relative_volume=true`).
  * **[observed]** `dumpsys media.audio_flinger` shows how: its "App setParameters" log has
    entries from Multi-volume's uid such as `u1=10388;v1=1.0;` (app uid, level), sent when an
    app starts playing and after each media volume change. Moving an app's slider in its own
    screen sends `uid=10387;app_volume=0.25118938` (the app's saved level) for each step.
    `uid=-1;app_volume=1.0` came twice just before; **[inferred]** -1 stands for every app, and
    the app reads it that way.
  * **[observed]** It's closed to other apps. Its provider answers
    `SecurityException: … not allowed, unless system app`, binding its service needs
    `MEDIA_CONTENT_CONTROL`, and its switch is in none of the Settings tables. So this app can't
    read whether it's on, read its levels, or change them.
  * What the app does instead (`core/MultiVolume.kt`): AudioFlinger's setParameters log only
    needs `DUMP`, which the app already has. It reads Multi-volume's entries from it: that it was
    setting levels, when, for which apps and to what. That is evidence of use, not the switch: no
    entry only means nothing was set lately.
  * **[observed]** When it was switched off (razr fold, 2026-11-28 22:23) its last entry was one
    reset, `uid=10387;app_volume=1.0`, for the app it had turned down, and then nothing: no
    `u1=`/`v1=` entry followed in the next three hours, through volume key presses and track
    changes, which had each produced one before. So the app takes a reset as the app back at 100%, and a reset
    after Multi-volume's last level as "maybe off". The log keeps old entries until the phone
    restarts, and has no year (an entry dated after the dump's "Now" is from the year before),
    so a level older than 30 minutes no longer counts as Multi-volume at work now.
  * The two work at different layers (Multi-volume inside the audio server, this app as an effect
    on the session), so with both set an app's volume is the product and neither UI shows the
    other's part. Hence the advice to turn Multi-volume off. Leaving app volumes to Multi-volume
    instead was tried and dropped: only what it does can be read, not its switch or its levels.
  * **[reported]** On the razr fold 2026, with Multi-volume on, apps were silent over Bluetooth,
    over Android Auto and with the phone's own volume. **[open]** How: no app volume was set in
    this app at the time, and the logs from then had been overwritten before they were read. Its
    per-output levels (`device_type`) and its Auto mute are the candidates.
* Limitations:
  * An app's level only reaches its own audio (`core/AppAudio.kt`, one rule for the engine and the
    App volume list): the usages media, game, navigation guidance, assistant and unknown. A
    session that also carries a call, a ringtone, an alarm, a notification, an accessibility or
    sonification sound, or a system usage gets no effect, and loses one it had: an app's level
    must never silence its ringtone or the other side of a call. A usage the dump couldn't read
    counts as app audio, so a format change can't hide every app.
  * Effects live in the app's process, so a foreground service keeps them alive and it restarts at
    boot. **[source]** If the process dies without releasing them (Force stop, Stop in Quick
    Settings' active apps, Clear storage, a crash, an update), AudioFlinger keeps each effect on
    the other app's session, enabled and at its last gain, until that app releases its audio: an
    effect created on a session some process holds is pinned (`AudioFlinger::createEffect`), and
    `~EffectHandle` disconnects without unpinning. The restarted helper finds them in `dumpsys
    media.audio_flinger`: a `DynamicsProcessing` effect with "0 Clients" (a live app's effect
    always has one) is a leftover (`core/LeftoverEffects.kt`). Once such a session shows a player,
    an adjusted app's effect is taken over at its level, and any other is taken over at 100% and
    released, which removes it (`AppVolumes.adoptLeftovers`, run once each time the helper starts,
    before its first scan attaches anything). Right after a restart a takeover can
    briefly fail (`INVALID_OPERATION` from `createEffect`), so failed sessions are retried with
    backoff.
  * Some low-latency (AAudio MMAP) game audio can't take effects (`checkEffectCompatibility_l`).
    Up to Android 16, SoundPool's tracks list no session of their own, so an app that plays only
    through it can't be adjusted either. Both show as "Can't adjust".
  * **[source]** Another app's `DynamicsProcessing` on the same session shares its engine, and of
    equal priorities the newest handle controls it (`EffectBase::addHandle`). The app asks for top
    priority. If an equalizer app that does too attaches later, the app attaches again once, which
    takes control back (and rebuilds the engine without that equalizer's settings). If the
    equalizer takes it again, the app leaves it and shows "Can't adjust", so the two never fight
    over it.
  * **[source]** A kept effect can't follow its session onto every output.
    `AudioFlinger::createTrack` moves the session's chain to the new track's thread but ignores
    what `moveEffectChain_ll` returns. Where software effects aren't allowed
    (`checkEffectCompatibility_l`: a DIRECT output, such as hi-res PCM on some phones, or a fast
    track), the chain stays behind and the track plays at full volume, while the effect still
    reads back its gain. Not caught yet: it would take AudioFlinger's dump read thread by thread.

## 6. Set and forget: what persists

| One-time step | Persists across reboots? | Stored by |
|---|---|---|
| `settings put system multi_audio_focus_enabled 1` (+ one reboot) | Yes | SettingsProvider; AudioService reads it at every boot |
| `cmd appops set <pkg> TAKE_AUDIO_FOCUS ignore` | Yes | AppOpsService |
| `cmd appops set <pkg> PLAY_AUDIO ignore` | Yes | AppOpsService |
| `pm grant <app> android.permission.DUMP` | Yes (until the app is uninstalled) | PackageManager permission state |
| `cmd notification allow_listener <component>` | Yes | NotificationManagerService |
| `device_config override media_audio …audio_focus_desktop true` (if accepted) | Yes (local overrides are sticky) | DeviceConfig / aconfig storage |

**[source]** "Persists" has a delay. `AppOpsService` writes a changed mode to disk ten seconds
later (`scheduleFastWriteLocked`: `postDelayed(mWriteRunner, 10 * 1000)`) or when the framework
shuts down (`AppOpsService#shutdown`, called from the normal shutdown sequence); permission state
is written with a short delay as well. `adb reboot` sets `sys.powerctl` and lets init take the
system down, so that shutdown sequence never runs. **[observed]** On a Motorola razr fold
(Android 16), `cmd appops set … TAKE_AUDIO_FOCUS ignore` and `pm grant … DUMP` followed within two
seconds by `adb reboot` were both gone after the restart, while the Settings.System value survived.
`adb shell svc power reboot` goes through PowerManager and the normal shutdown, which writes
everything first. The instructions use it, and the app reads each setting back instead of assuming
it's there:

* **[source]** App-ops: `AppOpsManager#unsafeCheckOpRawNoThrow(op, uid, package)` needs no
  permission for another app's op (`AppOpsService#checkOperationImpl` only checks that the caller
  can see the package) and returns the stored mode. One gap on Android 16+: `TAKE_AUDIO_FOCUS`
  defaults to `foreground`, and for an app with no stored op the default is evaluated first, so
  an app that never asked for focus reads as `ignore` while it's in the background.

The companion app's service restarts itself on `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`. It is a
`specialUse` foreground service, a type Android 15+ still allows to start from boot. Nothing ever
has to be re-run over ADB. Started that way, from the background, it can't take audio focus under
full audio hardening until the app has been opened (section 4.1).

A foreground service has to show a notification. Here it is the App volume controls; with **Keep
the App volume notification** off, the helper runs only while something needs it (app levels, the
Android Auto or call helpers) and shows a plain "Helper running for …" one on its own "Background
helper" channel, which still warns of a media volume at 0. **[source]** That channel is created at
`IMPORTANCE_MIN`, but `NotificationManagerService` raises a foreground service's channel from min
to low unless the user has set it, so it shows like the App volume one. Either way the playback
callback stays registered while the helper runs, so the list of playing apps, and the media volume
warning that depends on it, can't go stale.

## 7. What each approach can reach

| Capability | Needs | ADB-only edition |
|---|---|---|
| Multi-app audio mode | shell (write hidden `Settings.System` key) | ADB command |
| Pass-through (never take focus) | shell (`MANAGE_APP_OPS_MODES`) | ADB command |
| Mute an app | shell (`MANAGE_APP_OPS_MODES`) | ADB command |
| Per-app volume levels | `DUMP` (grantable) + `MODIFY_AUDIO_SETTINGS` (normal) | App |
| Pause/resume around calls, pause on leaving the car, auto-switch guard | notification access (grantable) | App |
| Android Auto detection | none (Android Auto's public car-connection provider, car mode) | App |
| Diagnostics (`dumpsys audio`) | `DUMP` | App |
| Clear stuck ducks after navigation prompts | `QUERY_AUDIO_STATE` (shell-only) | Not possible |
| Focus isolation (Android 17) | `MODIFY_AUDIO_SETTINGS_PRIVILEGED` + a live process | Not possible |
| Toggle multi focus without reboot | `MODIFY_AUDIO_ROUTING` + a live process | Not possible (reboot instead) |
