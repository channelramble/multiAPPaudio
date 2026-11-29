# Research notes: multi-app audio and Android Auto on stock Android

Sources: AOSP `frameworks/base` for Android 16 QPR1 (`aosp-mirror` main), Android 16 QPR2
(LineageOS 23.2), Android 17 (LineageOS 24.0), crDroid 16.0, and the Android 16/17 framework jars
(hidden APIs included). Paths below are relative to `frameworks/base`.

Each claim is tagged:
* **[source]** Read directly in AOSP code.
* **[inferred]** Deduced from code plus observed behaviour, not confirmed on a device.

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

The README and `adb/multiappaudio.sh fix-flag on` offer the command. If it's refused, nothing is
changed.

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
in sync with the car's head unit, so it installs such a policy while projecting. This matches:

* multi-app audio not working under Android Auto on the Galaxy, and
* Android Auto deciding which app keeps playing (the YouTube → YouTube Music swap).

To check on your phone: while connected, the app's Android Auto card shows
*External focus policy installed: true*. You can also run `adb shell dumpsys audio | grep -i
"focus policy"`.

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

**What the app does (`core/FocusProxy.kt`).** While Android Auto is connected and a pass-through
app is playing with no other app having the car, the helper requests `AUDIOFOCUS_GAIN` (usage
media) itself, which Android Auto forwards to the car as `AUDIO_FOCUS_GAIN`. "Another app has the
car" means another app is playing (media session or actual audio, including a navigation prompt,
which must not be cut off) or holds audio focus (read from the focus stack while AudioService's
dump is readable). It asks only at a fresh reason (Android Auto connects, a pass-through app
starts, the app that had the car stops or lets go), never on a timer, and once more if Android
Auto's own start-of-session grab lands just after it asked. After losing focus to the car it
leaves it there, so it can't fight the driver switching to another source.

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

**[source] [observed]** The helper's requests pass only because audio hardening isn't fully on.
`HardeningEnforcer#blockFocusMethod` (android16-release) first notes `OP_CONTROL_AUDIO`, which
needs `PROCESS_CAPABILITY_FOREGROUND_AUDIO_CONTROL`. `OomAdjuster` gives a foreground service that
capability only if it was allowed to start "while in use" (`isFgsAllowedWiu_forCapabilities`),
which a service started from boot or after an app update isn't. It then notes
`OP_TAKE_AUDIO_FOCUS`, which is allowed, so the request goes through, but AudioService logs it as
`AudioHardening focus request for req 1 would be ignored for io.github.channelramble.multiappaudio
... level: full` (seen twice in the razr's `dumpsys audio`, 2026-11-29). Full hardening is only
a debugging switch in android16-release (`mShouldEnableAllHardening`, which `cmd audio
set-enable-hardening enable` turns on); with it, the same request fails with
`AUDIOFOCUS_REQUEST_FAILED` and pass-through apps play into a silent car again. **[inferred]** A
later Android, or a higher `targetSdk`, may well enforce it for real, so keep `targetSdk` at 36
until the helper can also ask from a context that has the capability (an activity, or a tap on
its notification), and expect a future Android to need a change here.

**Reports.** The app's problem reports include the telling lines of Android Auto's log, and full
reports its whole service dump. Dumping another app's service needs `PACKAGE_USAGE_STATS` besides
`DUMP` (`ActivityManagerService#doDump` -> `DumpUtils.checkDumpAndUsageStatsPermission`); it is a
development permission, granted once with `pm grant`. The dumps name people's devices: the
Bluetooth stack's own dump lists full addresses and names (its volume memory, the bonded
devices), and Android Auto's car record has the car's Bluetooth address and a vehicle id. Since
reports go into public issues, the app masks every address to its last two bytes, as Android's
own logs do, and takes out device names, the vehicle id and media titles
(`core/ReportRedactor.kt`).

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
  * Players come and go while an app keeps its session id: ExoPlayer generates one id per player
    instance and reuses it for every AudioTrack it creates. So the app holds its effect on a
    session for hours after the last player went away (`AppVolumes.KEEP_MS`), and the next track
    has its level from the first sample. Versions up to 0.5.0 released the effect as soon as the
    player left the dump, then waited for the next scan to attach a new one.
  * **[source]** A kept effect stays enabled, and an enabled `DynamicsProcessing` keeps every app
    off compressed offload up to Android 16 QPR1. Its descriptor doesn't set
    `EFFECT_FLAG_OFFLOAD_SUPPORTED`, and `EffectDescriptorCollection::isNonOffloadableEffectEnabled`
    looks at enabled music effects on any session: `AudioPolicyManager::isOffloadSupported` and
    `openDirectOutput` refuse offload while one exists ("This may prevent offloading in rare
    situations where effects are left active by apps in the background"). Music then decodes on
    the CPU instead of the DSP, which costs some battery in long screen-off listening. 16 QPR2
    scopes the check to the track's own session (and the output mix), so there only the adjusted
    app is affected. Also, while it's enabled, AudioFlinger suspends global (output mix) effects
    on that output (`ThreadBase::checkSuspendOnEffectEnabled`), as for any equalizer app.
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
    rebuild the engine. The app therefore re-checks every effect after the outputs change and
    every ten seconds, and sets the gain again if the engine reports something else.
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
  * Effects live in the app's process, so a foreground service keeps them alive and it restarts at
    boot. If the process dies (an update, a crash), AudioFlinger keeps the effect pinned to the
    other app's session, still at its last gain, until that app releases its audio. The restarted
    helper takes the pinned effect over. Right after a restart that can briefly fail
    (`INVALID_OPERATION` from `createEffect`), so failed sessions are retried with backoff.
  * Some low-latency (AAudio MMAP) game audio can't take effects.
  * Another equalizer app on the same session competes for control of the effect. The app requests
    top priority and logs if it loses control.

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
  can see the package) and returns the stored mode. One gap on Android 15+: `TAKE_AUDIO_FOCUS`
  defaults to `foreground`, and for an app with no stored op the default is evaluated first, so
  an app that never asked for focus reads as `ignore` while it's in the background.

The companion app's service restarts itself on `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`. It is a
`specialUse` foreground service, a type Android 15+ still allows to start from boot. Nothing ever
has to be re-run over ADB.

## 7. What each approach can reach

| Capability | Needs | ADB-only edition |
|---|---|---|
| Multi-app audio mode | shell (write hidden `Settings.System` key) | ADB command |
| Pass-through (never take focus) | shell (`MANAGE_APP_OPS_MODES`) | ADB command |
| Mute an app | shell (`MANAGE_APP_OPS_MODES`) | ADB command |
| Per-app volume levels | `DUMP` (grantable) + `MODIFY_AUDIO_SETTINGS` (normal) | App |
| Pause/resume around calls, auto-switch guard | notification access (grantable) | App |
| Android Auto detection | none (Android Auto's public car-connection provider, car mode) | App |
| Diagnostics (`dumpsys audio`) | `DUMP` | App |
| Clear stuck ducks after navigation prompts | `QUERY_AUDIO_STATE` (shell-only) | Not possible |
| Focus isolation (Android 17) | `MODIFY_AUDIO_SETTINGS_PRIVILEGED` + a live process | Not possible |
| Toggle multi focus without reboot | `MODIFY_AUDIO_ROUTING` + a live process | Not possible (reboot instead) |
