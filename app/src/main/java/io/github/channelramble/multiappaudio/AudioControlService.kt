package io.github.channelramble.multiappaudio

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioTrack
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.provider.Settings
import io.github.channelramble.multiappaudio.core.ActiveApps
import io.github.channelramble.multiappaudio.core.AppAudio
import io.github.channelramble.multiappaudio.core.AppLabels
import io.github.channelramble.multiappaudio.core.AppOpModes
import io.github.channelramble.multiappaudio.core.AppVolumes
import io.github.channelramble.multiappaudio.core.AudioDump
import io.github.channelramble.multiappaudio.core.AutoSwitchGuard
import io.github.channelramble.multiappaudio.core.CarWatcher
import io.github.channelramble.multiappaudio.core.ClosedApps
import io.github.channelramble.multiappaudio.core.EventLog
import io.github.channelramble.multiappaudio.core.FocusProxy
import io.github.channelramble.multiappaudio.core.FocusRequests
import io.github.channelramble.multiappaudio.core.LeftoverEffects
import io.github.channelramble.multiappaudio.core.LevelMeters
import io.github.channelramble.multiappaudio.core.HandGestures
import io.github.channelramble.multiappaudio.core.HandLevel
import io.github.channelramble.multiappaudio.core.Levels
import io.github.channelramble.multiappaudio.core.MusicBalance
import io.github.channelramble.multiappaudio.core.NotificationPacer
import io.github.channelramble.multiappaudio.core.PassThroughPauses
import io.github.channelramble.multiappaudio.core.PlaybackChanges
import io.github.channelramble.multiappaudio.core.ProblemReport
import io.github.channelramble.multiappaudio.core.ScanScheduler
import io.github.channelramble.multiappaudio.core.SessionIds
import io.github.channelramble.multiappaudio.core.SessionWatcher
import io.github.channelramble.multiappaudio.core.TrackMemory
import io.github.channelramble.multiappaudio.core.UidPackages
import io.github.channelramble.multiappaudio.core.VisualizerMeter
import io.github.channelramble.multiappaudio.core.packagesForUid
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.concurrent.thread

/**
 * Background service for the features that need a live process: per-app volume effects, the
 * App volume notification, the Android Auto focus helper and auto-switch guard, and pausing
 * pass-through apps for calls and when Android Auto disconnects. It starts at boot by itself and
 * stops itself when none of those features is in use. Everything else (multi-app audio,
 * pass-through, mute) is a persisted system setting applied once over ADB and needs no process at
 * all.
 *
 * Once [onDestroy] has run nothing acts for this instance any more: every callback and timer
 * checks [stopping], and the cleanup drops what's left on the service thread.
 */
class AudioControlService : Service() {

    /** What the UI shows; written on the service thread. */
    data class Snapshot(
        val dumpAvailable: Boolean = false,
        val multiFocusLive: Boolean? = null,
        val externalFocusPolicy: Boolean? = null,
        val car: String = "not watched",
        val sessionsWatched: Boolean = false,
        val sessions: List<String> = emptyList(),
        val volumes: List<String> = emptyList(),
        /** What Music balance holds and has measured (see MusicBalance.summary), for reports. */
        val balance: List<String> = emptyList(),
        val guardFixes: Int = 0,
        val silentOutput: Boolean = false,
        /** What the Android Auto focus helper is doing (see FocusProxy). */
        val proxy: String = "off",
        /**
         * Why Android refused the focus helper's last request for audio focus, and what helps, or
         * null when it wasn't refused. FocusProxy then waits for a new reason to ask (it never
         * retries on its own), so [proxy] alone can't tell this from the car having taken its
         * audio back.
         */
        val proxyRefused: String? = null,
        /**
         * Where the last player scan came from and how long it took, e.g. "audio, 38 ms", and
         * whether scans are slowed down or one is stuck.
         */
        val scan: String = "none yet",
    )

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler

    /**
     * Player scans read the system dump here, one at a time, and post what they read back to the
     * service thread: a dump can take a while (or hang in the audio service), and the car helper,
     * the call handling and the guard must never wait for one.
     */
    private lateinit var dumpThread: HandlerThread
    private lateinit var dumpHandler: Handler
    private lateinit var audioManager: AudioManager

    /** Which apps a player's uid belongs to, asked by AppVolumes and ActiveApps alike, cached. */
    private lateinit var uidPackages: UidPackages
    private lateinit var volumes: AppVolumes
    private lateinit var sessions: SessionWatcher
    private lateinit var guard: AutoSwitchGuard
    private lateinit var car: CarWatcher
    private lateinit var proxy: FocusProxy
    private lateinit var pauses: PassThroughPauses

    /** The helper's own audio focus request, made on a pass-through app's behalf (see FocusRequests). */
    private val focusRequests = FocusRequests(
        object : FocusRequests.Audio {
            override fun request(listener: (Int) -> Unit): Pair<Any, Int> {
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build()
                    )
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener({ change -> listener(change) }, handler)
                    .build()
                val result = audioManager.requestAudioFocus(request)
                proxyRefused = if (result == AudioManager.AUDIOFOCUS_REQUEST_FAILED) refusal() else null
                return request to result
            }

            override fun abandon(request: Any) {
                audioManager.abandonAudioFocusRequest(request as AudioFocusRequest)
            }
        },
    ) { change -> live("proxy focus") { onProxyFocusChange(change) } }

    /** See Snapshot.proxyRefused. */
    private var proxyRefused: String? = null
    private var explainedRefusal = false

    /** Whether a pass-through app was playing at the last [updateProxy]. */
    private var passThroughPlaying = false
    private lateinit var labels: AppLabels
    private lateinit var activeApps: ActiveApps
    private lateinit var notification: MixerNotification

    private var playbackCallbackRegistered = false
    private var deviceCallbackRegistered = false
    private var modeListenerRegistered = false

    /** When player scans run (see ScanScheduler). Service thread only, like everything below. */
    private val scans = ScanScheduler(SystemClock::elapsedRealtime)
    private var scanSeq = 0

    /** The scan whose result is awaited; 0 once none is, or it was given up on (see [scanTimedOut]). */
    private var awaitedScan = 0
    private var warnedSlowScan = false

    /**
     * Set by [onDestroy]: a dump finishing after that must not attach anything again, a queued
     * notification update must not post it again, and no callback may pause, play or ask for focus.
     */
    @Volatile
    private var stopping = false

    /** What the playback callback showed last, to tell which changes are worth a scan. */
    private val playback = PlaybackChanges()

    /** When something other than notification and UI sounds was last seen playing (elapsedRealtime). */
    private var lastPlayingAt = 0L

    /** Scans up to this time also check every effect against the engine (see AppVolumes.sync). */
    private var verifyUntil = 0L

    /** False until the device callback has delivered the outputs that were already connected. */
    private var devicesSeen = false
    private var lastAutoReportAt = 0L

    /**
     * What the car callback said last, whether that was Android Auto itself (not car mode alone),
     * and since when (elapsedRealtime) it has said connected.
     */
    private var carWasConnected = false
    private var carWasProjecting = false
    private var carConnectedAt = 0L

    /** The problems already reported during this car connection (see [symptomReport]). */
    private val symptomsReported = HashSet<String>()
    private var lastMode = AudioManager.MODE_NORMAL
    private var lastDump: AudioDump? = null

    /**
     * When [lastDump] was started (elapsedRealtime): the car helper must tell a dump taken before
     * its own request or loss from one taken after it (see FocusProxy.Inputs.focusAt).
     */
    private var lastDumpAt = 0L

    /** Chosen pass-through apps and whether Android really refuses their focus requests; see [refusesFocus]. */
    private var refusing: Map<String, Boolean> = emptyMap()
    private var refusingAt = 0L

    /** Apps chosen to be muted and whether Android really mutes them; see [mutedByAndroid]. */
    private var muting: Map<String, Boolean> = emptyMap()
    private var mutingAt = 0L
    private var warnedNoDump = false

    /**
     * The apps with a level set when the playback callback and the session watcher were last set
     * up (see [applyVolumesFromConfig]); null before the first time.
     */
    private var listenedFor: Set<String>? = null

    private val closedApps = ClosedApps()

    // Music balance (see MusicBalance and LevelMeter). Service thread only, but for the two
    // values the screens read.
    private lateinit var meters: LevelMeters
    private lateinit var balance: MusicBalance

    /** The background apps: Config.balancing, while Android lets the app measure. */
    private var balancing: Set<String> = emptySet()

    /** Whether the balance is stepping: a background app plays while another app does, or is still held. */
    private var balanceStepping = false

    /**
     * As of the last scan: the background apps that play, the other apps that play media, and
     * the sessions those play on.
     */
    private var playingBackground: Set<String> = emptySet()
    private var primaryApps: Set<String> = emptySet()
    private var primarySessions: Set<Int> = emptySet()

    /**
     * The sessions among [primarySessions] that were measured and gave no sound for a while (a
     * video on mute, an app that keeps a silent player open), and when each last gave any;
     * and the ones Android refused a meter on. Nothing is put under either ahead of time (see
     * [meterPlayers]): whether they can be heard isn't known.
     */
    private val silentSessions = HashSet<Int>()
    private val primaryHeardAt = HashMap<Int, Long>()

    /** The primary sessions heard within the last [MusicBalance.HOLD_MS], paused ones too: one that plays again is playing on (see [meterPlayers]). */
    private val heardSessions = HashMap<Int, Long>()

    /** Whether the last scan found a media player of another app playing silenced (see [onPlaybackChanged]). */
    private var silencedAbout = false

    /** The apps whose players the music was last held under (see [meterPlayers]). */
    private var heldUnderApps: Set<String> = emptySet()
    private val unmeasurable = HashSet<Int>()

    /** How loud the tracks heard so far get (see TrackMemory); kept in a settings file of its own, left out of backups. */
    private lateinit var tracks: TrackMemory

    /** The gestures on background apps' levels: a slider's drag, or taps that follow each other closely (see [levelSetByHand]). */
    private val hands = HandGestures(GESTURE_MS)

    /**
     * When everything is to be let go, nothing having played since (see [balanceRelease]); 0
     * for not at all. A time and not only a timer: a sleeping phone's timers stand still.
     */
    private var releaseAt = 0L

    /**
     * Each session's track as AudioFlinger last printed it, for its volumes; when that was, and
     * the phone's media volume then. A track's volume changes with the phone's, so a reading
     * from another volume is no good ([ROWS_STALE]: none is).
     */
    private var trackRows: Map<Int, AudioDump.Player> = emptyMap()

    /** The sessions whose volume another app's effect holds, from the same reading as [trackRows]. */
    private var volumeHeld: Set<Int> = emptySet()

    /** What is held as last saved, and when (see [saveHolds]). */
    private var savedHolds: Map<String, Float> = emptyMap()
    private var holdsSavedAt = 0L
    private var rowsAt = 0L

    /** Not before this is the list read again: the last reading failed, [rowsFailures] times in a row by now. */
    private var rowsRetryAt = 0L
    private var rowsFailures = 0
    private var rowsVolume = ROWS_STALE
    private var rowsAsked = false

    /** The list is to be read again at the next step whatever its age: something it says may just have changed. */
    private var rowsWanted = false

    /**
     * Counted up whenever the phone's media volume or its output may have changed: a track
     * list that was asked for before that isn't from the volume it is labelled with.
     */
    private var rowsEpoch = 0

    /**
     * Until when the list is read again every second: the volume, the output or a track has
     * just changed, and what follows from that (a track moved to its new output, an app's
     * own volume for its next track) settles over a moment.
     */
    private var rowsHurryUntil = 0L

    /** The phone's volume and [rowsEpoch] when the scan under way began: an AudioFlinger scan has the tracks' volumes in it. */
    private var scanVolume = ROWS_STALE
    private var scanEpoch = 0

    /** session -> since when its readings have been louder than sound can be (see [balanceStepNow]). */
    private val impossibleSince = HashMap<Int, Long>()

    /** Whether the last step found nothing to measure often (see [balanceStepNow]); whether the media volume was at nothing then. */
    private var balanceIdle = false
    private var volumeWasZero = false

    /** How many steps of the balance have failed in a row, and when it was stopped for that (see [stepBalance]). */
    private var stepFailures = 0
    private var balanceFailedAt = 0L

    /** The apps with a meter on a session, as last logged. */
    private var measuredApps: Set<String> = emptySet()

    /** When [stepBalance] last looked at its debug switch. */
    private var balanceLoggedAt = 0L

    /**
     * The level Music balance holds each app at under something right now, in percent: what
     * its slider and the notification show in place of its own level (see Levels.shown), and
     * what a level set by hand is about (see [heldUnder] for which holds count). Empty while
     * nothing is held so.
     */
    @Volatile
    var balanceLevels: Map<String, Int> = emptyMap()
        private set

    /** [balanceLevels] as the notification last showed them: it isn't posted again for every percent. */
    private var notifiedLevels: Map<String, Int> = emptyMap()

    /** Where each held app is to the percent, which [balanceLevels] follows at a little distance (see [applyHolds]). */
    private var heldLevels: Map<String, Int> = emptyMap()

    /** Why Music balance can't do its work right now, in a sentence for the screens; null when it can. */
    @Volatile
    var balanceTrouble: String? = null
        private set

    /** An app paused with the panel's button at [at] (elapsedRealtime); [stopped] once it was seen not playing. */
    private class PausedHere(val at: Long) {
        var stopped = false
    }

    /** The apps paused with the panel's button and listed for it (see [setPlaying]). Service thread only. */
    private val pausedHere = HashMap<String, PausedHere>()

    /** The apps that go back to 100% when they close (Config.resettable), as of the last change. */
    private var resettable: Set<String> = emptySet()

    /** The ones of them with a player at the last scan. */
    private var playingResettable: Set<String> = emptySet()

    /** Whether the saved levels have been taken in once (see [watchForClosing]). */
    private var levelsLoaded = false

    /** The apps with a media session as last taken in (see [noteSessions]). */
    private var sessionApps: Set<String> = emptySet()

    /** How long until the next look for closed apps by itself (see [lookForClosedApps]). */
    private var closedLookEvery = CLOSED_LOOK_MIN_MS

    /** Keeps notification updates under Android's rate limit, the last one always landing. */
    private val pacer = NotificationPacer()

    /** The apps playing right now (see ActiveApps), in display order; published from the service thread. */
    @Volatile
    var mixerApps: List<ActiveApps.App> = emptyList()
        private set

    /**
     * Something is playing while the phone's media volume for the current output is 0 or muted,
     * so nothing can be heard whatever each app's level is. Android remembers a media volume per
     * Bluetooth device, and for one without volume sync (many cars) the car's own knob never
     * changes it: once it is 0 it stays 0, and every connection plays silence.
     */
    @Volatile
    var silentOutput = false
        private set

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Every stream reports its own new output and volume; only media's matter here. One
            // that doesn't say which it is counts: better a look too many.
            val stream = intent.getIntExtra(EXTRA_STREAM_TYPE, AudioManager.STREAM_MUSIC)
            val alias = intent.getIntExtra(EXTRA_STREAM_TYPE_ALIAS, stream)
            if (stream != AudioManager.STREAM_MUSIC && alias != AudioManager.STREAM_MUSIC) return
            handler.post {
                live("volume changed") {
                    rowsOutdated() // each track's volume is another now (see balanceStepNow)
                    publishApps()
                }
            }
        }
    }

    /**
     * An app was installed, removed or updated: a uid may belong to other packages now, and an
     * updated app may have a new name or icon.
     */
    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            uidPackages.clear() // safe from any thread, like labels.clear()
            labels.clear()
            handler.post { live("packages") { notification.forgetIcons() } } // icons are the service thread's
        }
    }

    /**
     * The phone's language changed. Android doesn't restart the helper for that, and only drops
     * its own cache of app names: the ones here would stay in the old language, and in its order.
     */
    private val localeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            labels.clear()
            handler.post {
                live("language") {
                    notification.forgetIcons()
                    // Sorted by the new names; the notification follows, as its key has them.
                    publishApps(readMediaVolume = false)
                }
            }
        }
    }

    /** False while `dumpsys audio` can't be read, so nothing can be detected or adjusted. */
    @Volatile
    var canReadPlayers = true
        private set

    /** Some player changed; [onPlaybackChanged] decides whether that's worth a look. */
    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            live("playback changed") { onPlaybackChanged(configs.orEmpty()) }
        }
    }

    /**
     * The output changed (Bluetooth, Android Auto, a headset). Android moves each session's effect
     * to the new output and may rebuild its engine there, so check every level afterwards.
     */
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = live("outputs") {
            // The media volume is the new output's own (see silentOutput), even with no level set.
            publishApps()
            outputsChanged()
            // Registering reports the devices already there; only a new one is worth a report.
            val initial = !devicesSeen
            devicesSeen = true
            if (!initial && addedDevices.orEmpty().any { it.isSink && it.type in BLUETOOTH_OUTPUTS }) {
                scheduleAutoReports("Bluetooth output connected", REPORT_BLUETOOTH, BLUETOOTH_REPORT_DELAYS_MS)
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = live("outputs") {
            publishApps()
            outputsChanged()
        }
    }

    // Registered with an executor that already runs on the service thread.
    private val modeListener = AudioManager.OnModeChangedListener { mode ->
        live("audio mode") { onAudioModeChanged(mode) }
    }

    private val scanTick = Runnable { live("rescan") { startScan() } }

    private val scanWatchdog = Runnable { live("rescan") { scanTimedOut() } }

    /** Runs the car helper again when it asked to be (a settle, a hold, a retry). */
    private val proxyTick = Runnable { live("proxy") { updateProxy() } }

    private val applyVolumes = Runnable { live("apply volumes") { applyVolumesFromConfig() } }

    private val retryRescan = Runnable { live("retry") { requestScans(0) } }

    /** The regular look for apps that have closed, and the second of the two after a hint. */
    private val closedLook = Runnable { live("closed apps") { lookForClosedApps(regular = true) } }
    private val closedLookAgain = Runnable { live("closed apps") { lookForClosedApps(regular = false) } }
    private val closedLookNow = Runnable { live("closed apps") { lookForClosedApps(regular = false) } }

    private val notificationUpdate = Runnable { live("notification") { postNotification(confirm = false) } }

    /** Posts the notification once more after a quick run of updates (see NotificationPacer). */
    private val confirmNotification = Runnable { live("notification") { postNotification(confirm = true) } }

    /** Drops apps that stopped playing a moment ago from the list. */
    private val expireApps = Runnable { live("expire apps") { publishApps() } }

    private val periodic = object : Runnable {
        override fun run() {
            live("periodic") { periodicCheck() }
            if (!stopping) handler.postDelayed(this, PERIODIC_MS)
        }
    }

    /** Checks the levels against their engines between scans (see [verifyEffects]). */
    private val verifyTick = object : Runnable {
        override fun run() {
            live("verify") { verifyEffects() }
            if (!stopping) handler.postDelayed(this, AppVolumes.CHECK_MS)
        }
    }

    /** Runs a callback from Android or a timer unless this helper is stopping, logging instead of crashing. */
    private inline fun live(where: String, block: () -> Unit) {
        if (!stopping) log.guard(where, block)
    }

    override fun onCreate() {
        super.onCreate()
        labels = AppLabels(packageManager)
        notification = MixerNotification(this, labels)
        startInForeground()
        thread = HandlerThread("audio-control").also { it.start() }
        handler = Handler(thread.looper)
        dumpThread = HandlerThread("audio-dump").also { it.start() }
        dumpHandler = Handler(dumpThread.looper)
        audioManager = getSystemService(AudioManager::class.java)
        uidPackages = UidPackages({ uid -> packageManager.packagesForUid(uid) }, SystemClock::elapsedRealtime)
        volumes = AppVolumes(uidPackages::get, log) { verifySoon() }
        activeApps = ActiveApps(uidPackages::get, packageName)
        sessions = SessionWatcher(this, Config.listenerComponent(this), handler, log,
            // Each on its own, so one going wrong can't hold up the others, or reconcile() when
            // the watcher starts there.
            object : SessionWatcher.Listener {
                // guard is assigned right below; the watcher only starts later, in reconcile().
                override fun onStateChanged(pkg: String, old: Int, new: Int) = live("session state") {
                    guard.onStateChanged(pkg, old, new)
                    updateProxy()
                }

                // An adjusted app is loading or changing track: its next player is about to
                // appear, so keep looking until it does.
                override fun onActivity(pkg: String) = live("session cue") {
                    releaseIfDue()
                    if (!volumes.isAdjusted(pkg)) return@live
                    expectItsSession(pkg)
                    requestScans(*SESSION_SCANS_MS, important = true)
                }

                override fun onTrack(pkg: String, track: String?) = live("track") { trackChanged(pkg, track) }

                // A session found playing, or one gone, is news for the car helper either way.
                // Asking again changes nothing unless it has a fresh reason (FocusProxy).
                override fun onSessionsChanged() = live("sessions") {
                    updateProxy()
                    // A media session that went away may be an app closing.
                    noteSessions()
                    closedLookSoon()
                    // And an app paused from the panel is only listed while it has one.
                    if (pausedHere.isNotEmpty()) publishApps(readMediaVolume = false)
                }
            })
        guard = AutoSwitchGuard(sessions, handler, log)
        proxy = FocusProxy(focusRequests, log)
        pauses = PassThroughPauses(
            object : PassThroughPauses.Gate {
                override fun playingPackages() = if (sessions.isRunning) sessions.playingPackages() else emptySet()
                override fun stateOf(pkg: String) = sessions.stateOf(pkg)
                override fun pause(pkg: String, why: String) = !stopping && sessions.pause(pkg, why)
                override fun play(pkg: String, why: String) = !stopping && sessions.play(pkg, why)
                override fun schedule(task: Runnable, delayMs: Long) {
                    handler.postDelayed(task, delayMs)
                }

                override fun cancel(task: Runnable) = handler.removeCallbacks(task)
            },
            log,
        )
        // The application's context: its receiver is then this watcher's to unregister (see
        // onDestroy), not one Android finds "leaked" by a service that has gone.
        car = CarWatcher(applicationContext, handler, log) { connected -> live("car") { onCarChanged(connected) } }
        meters = LevelMeters(VisualizerMeter.FACTORY, log)
        balance = Config.of(this).let {
            it.migrateBalanceOffsets()
            tracks = TrackMemory(getSharedPreferences(TRACKS_FILE, MODE_PRIVATE).getString(TRACKS_KEY, "").orEmpty())
            MusicBalance(it.balanceOffsets, it.balanceLast, it.balanceHeld(System.currentTimeMillis(), HELD_FRESH_MS), it.balanceDownDb.toFloat())
        }
        log.add("service", "started (Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT})")
        findLeftovers()
        trimOldReports()
        handler.postDelayed(periodic, PERIODIC_MS)
        handler.postDelayed(verifyTick, AppVolumes.CHECK_MS)
        // A new output brings the media volume Android remembers for it, and no volume change is
        // sent for that (the device callback isn't always on): the media volume warning needs
        // both. Only Android sends these.
        val volume = IntentFilter().apply {
            addAction(VOLUME_CHANGED)
            addAction(STREAM_DEVICES_CHANGED)
        }
        registerReceiver(volumeReceiver, volume, Context.RECEIVER_EXPORTED)
        // Only Android sends these. Unregistered in onDestroy, like the one above.
        val packages = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        registerReceiver(packageReceiver, packages, Context.RECEIVER_EXPORTED)
        // Only Android sends this one either.
        registerReceiver(localeReceiver, IntentFilter(Intent.ACTION_LOCALE_CHANGED), Context.RECEIVER_EXPORTED)
        instance = this // last: callers use the handler and helpers set up above
    }

    /**
     * Looks once for effects a helper stopped without cleaning up left on other apps' sessions
     * (see LeftoverEffects), and hands them to AppVolumes, which takes them over or removes them.
     * It's an AudioFlinger dump, so it runs on the dump thread like the scans, never beside one;
     * posted before any scan, it's also known before the first scan attaches anything.
     */
    private fun findLeftovers() {
        dumpHandler.post {
            if (stopping) return@post
            log.guard("leftover effects") {
                val found = LeftoverEffects.find(this) ?: return@guard
                if (found.gains.isNotEmpty()) handler.post { live("leftover effects") { volumes.adoptLeftovers(found.gains) } }
                if (found.meters.isNotEmpty() && Config.canMeasure(this)) {
                    handler.post { live("leftover meters") { meters.clearLeftovers(found.meters) } }
                }
            }
        }
    }

    /**
     * Deletes automatic reports older than [AUTO_REPORT_MAX_AGE_MS]: only the newest few of each
     * kind are kept, but those would otherwise stay for good, full system dumps and all. File
     * work, so on a thread of its own, once per start.
     */
    private fun trimOldReports() {
        thread(name = "old reports") {
            log.guard("old reports") {
                val gone = ProblemReport.trimAutomatic(this, AUTO_REPORT_MAX_AGE_MS)
                if (gone > 0) log.add("report", "deleted $gone automatic report(s) older than ${AUTO_REPORT_MAX_AGE_MS / DAY_MS} days")
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        requestReconcile()
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        // From here on nothing acts for this instance: whatever is queued on the service thread
        // checks this, and an update already due can't post the notification again after Android
        // has taken it down with the service.
        stopping = true
        handler.removeCallbacks(notificationUpdate)
        handler.removeCallbacks(confirmNotification)
        // Registered with this service's context, which Android tears down as soon as onDestroy
        // returns: it would report the receivers leaked and unregister them ahead of the cleanup.
        runCatching { unregisterReceiver(volumeReceiver) }
        runCatching { unregisterReceiver(packageReceiver) }
        runCatching { unregisterReceiver(localeReceiver) }
        handler.post {
            handler.removeCallbacksAndMessages(null)
            // On this thread like everything of the balance's: what it holds and what it has
            // heard of the tracks that play, for the next start.
            log.guard("stopping") {
                if (balance.changed) {
                    balance.changed = false
                    Config.of(this).balanceOffsets = balance.offsets()
                }
                saveHolds(SystemClock.elapsedRealtime(), force = true)
                for (pkg in balancing) balance.trackSoFar(pkg)?.let { tracks.remember(it.key, it.loudDb, it.whole) }
                saveTracks()
            }
            pauses.release()
            meters.releaseAll()
            volumes.releaseAll()
            proxy.release()
            sessions.stop()
            car.stop()
            if (playbackCallbackRegistered) audioManager.unregisterAudioPlaybackCallback(playbackCallback)
            if (deviceCallbackRegistered) audioManager.unregisterAudioDeviceCallback(deviceCallback)
            if (modeListenerRegistered) audioManager.removeOnModeChangedListener(modeListener)
            log.add("service", "stopped")
            // An update that slipped past [stopping] would leave an ordinary App volume notification
            // behind, outliving the helper. Android ignores this for a running helper's own
            // notification, so one that has started again meanwhile keeps its.
            runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID) }
            // A dump still running finishes on its own; its result has nowhere to go.
            dumpThread.quitSafely()
            thread.quitSafely()
        }
        super.onDestroy()
    }

    /** Looks again at what's needed (settings, notification access). Safe from any thread. */
    fun requestReconcile() {
        handler.post { live("reconcile") { reconcile() } }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // --------------------------------------------------------------------------- behaviour

    private fun reconcile() {
        val cfg = Config.of(this)
        if (!cfg.needsService(this) && !panelOpen) {
            log.add("service", "nothing to do, stopping")
            stopSelf()
            return
        }

        val before = volumes.targets
        volumes.targets = cfg.volumes
        watchForClosing(cfg, before)
        watchBalance(cfg)
        listenedFor = adjustedApps(cfg)
        updatePlaybackCallback(cfg)

        val access = Config.hasNotificationAccess(this)
        // The car helper needs to know about calls even without notification access.
        val callHelpers = cfg.aaProxy || access && (cfg.aaGuard || cfg.pauseOnCall || cfg.resumeAfterCall)
        updateSessionWatcher(cfg)
        if (cfg.aaProxy || access && (cfg.aaGuard || cfg.pauseOnCarExit) || cfg.autoReports) {
            car.start()
        } else {
            car.stop()
            // Not watching isn't the car leaving: nothing is paused, and the next connection is new.
            carWasConnected = false
            carWasProjecting = false
        }

        if (callHelpers && !modeListenerRegistered) {
            audioManager.addOnModeChangedListener({ r -> handler.post(r) }, modeListener)
            modeListenerRegistered = true
            lastMode = audioManager.mode
        } else if (!callHelpers && modeListenerRegistered) {
            audioManager.removeOnModeChangedListener(modeListener)
            modeListenerRegistered = false
        }

        guard.enabled = cfg.aaGuard
        guard.windowMs = cfg.guardWindowSeconds * 1000L
        guard.protectedPackages = cfg.passThroughPackages
        // Android Auto's own swaps only; car mode alone can be any app's doing (see CarWatcher).
        guard.active = car.isProjecting
        updateProxy()
        requestScans(0, important = true)
        publishApps()
        refreshSnapshot()
    }

    /**
     * Android Auto connected or disconnected, or car mode came or went (see CarWatcher). The car
     * helper and the pauses count car mode as being in the car; the guard, which pauses apps on
     * a pattern only Android Auto's swaps make, counts Android Auto alone. Leaving the car pauses
     * the pass-through apps, which Android Auto's own focus grab on the way out can't reach.
     */
    private fun onCarChanged(connected: Boolean) {
        val was = carWasConnected
        val wasProjecting = carWasProjecting
        val projecting = car.isProjecting
        carWasConnected = connected
        carWasProjecting = projecting
        guard.active = projecting
        updateProxy()
        // Who holds focus right now decides whether the helper has to speak up.
        requestScans(*CAR_SCANS_MS, important = true)
        // Android Auto connecting while car mode was on already is a connection of its own.
        if (connected && !was || projecting && !wasProjecting) {
            carConnectedAt = SystemClock.elapsedRealtime()
            symptomsReported.clear()
            // "Android Auto connected" or "car mode", so a report says which it was.
            scheduleAutoReports(car.description, REPORT_CAR, AUTO_REPORT_DELAYS_MS)
        } else if (!connected && was) {
            pauses.carDisconnected(pauseSettings(Config.of(this)))
            // A refusal belongs to that drive; the next one starts with a clean card.
            proxyRefused = null
        }
        refreshSnapshot()
    }

    private fun pauseSettings(cfg: Config) =
        PassThroughPauses.Settings(cfg.passThroughPackages, cfg.pauseOnCall, cfg.resumeAfterCall, cfg.pauseOnCarExit)

    /**
     * Feeds the Android Auto focus helper what it decides on: whether the car is connected, which
     * apps are playing (by media session and by actual audio, either is enough), who holds audio
     * focus when Android lets the app read that, calls, and the multi-app audio mode. Service
     * thread only.
     */
    private fun updateProxy() {
        if (stopping) return
        val cfg = Config.of(this)
        proxy.enabled = cfg.aaProxy
        val now = SystemClock.elapsedRealtime()
        val connected = car.isConnected
        val refused = refusingPassThrough(cfg.passThroughPackages, now)
        val sessionPlaying = if (sessions.isRunning) sessions.playingPackages() else emptySet()
        // Android Auto's own sounds and this app don't count as another app having the car.
        val playing = (sessionPlaying + activeApps.playingNow()) - setOf(packageName, ProblemReport.ANDROID_AUTO)
        val holder = focusHolder(now)
        val passThroughPlaying = playing.any { it in refused }
        this.passThroughPlaying = passThroughPlaying
        val inputs = FocusProxy.Inputs(
            car = connected,
            passThroughPlaying = passThroughPlaying,
            // An app that plays normally, or holds focus (a paused player keeps it, and so does a
            // pass-through app Android lets through after all), has the car already.
            othersHaveCar = playing.any { it !in refused } || holder != null,
            anyPlaying = playing.isNotEmpty(),
            // The dump's own word isn't enough: Motorola reports the mode on without applying it,
            // and there a request would pause whatever plays.
            multiFocus = FocusProxy.multiFocusLive(lastDump, Build.MANUFACTURER),
            inCall = audioManager.mode != AudioManager.MODE_NORMAL,
            projecting = car.isProjecting,
            holder = whoHoldsFocus(now),
            focusAt = lastDumpAt,
            carTookFocus = androidAutoTookFocus(now),
        )
        handler.removeCallbacks(proxyTick)
        proxy.update(inputs, now)?.let { at -> scheduleProxy(at, now) }
        // A paused app keeping focus has the car; when it lets go nothing starts or stops playing,
        // so look again now and then while the car would otherwise be left out.
        if (connected && cfg.aaProxy && passThroughPlaying && holder != null && playing.none { it !in refused }) {
            requestScans(FOCUS_POLL_MS, important = true)
        }
    }

    private fun scheduleProxy(at: Long, now: Long) {
        handler.removeCallbacks(proxyTick)
        handler.postDelayed(proxyTick, (at - now).coerceAtLeast(0))
    }

    /** A focus change for the helper's current request (see FocusRequests). */
    private fun onProxyFocusChange(change: Int) {
        val now = SystemClock.elapsedRealtime()
        proxy.onFocusChange(change, now)?.let { at -> scheduleProxy(at, now) }
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            // Who took it decides what comes next; have a fresh look.
            requestScans(0, important = true)
            // Android Auto's own grab as it connects is expected; later, the car may go quiet.
            if (passThroughPlaying && now - carConnectedAt > FocusProxy.CONNECT_GRACE_MS) {
                symptomReport("the car helper lost audio focus")
            }
        }
    }

    /**
     * Why Android refused the helper's focus request, for the snapshot; the first time, also why
     * and what helps, in the log. Android's audio hardening, where it's fully on (Android 17 for
     * apps built for it, or `cmd audio set-hardening 1`), lets only an app the user is
     * using take focus, and a helper started in the background (after a restart or an update)
     * only counts as one once the app has been opened: starting it from the screen gives the
     * running helper that standing for as long as it runs.
     */
    private fun refusal(): String {
        val inUse = runCatching {
            getSystemService(AppOpsManager::class.java)
                .unsafeCheckOpNoThrow(OP_CONTROL_AUDIO, Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED
        }.getOrNull()
        val why = if (inUse == false) REFUSED_IN_BACKGROUND else REFUSED
        if (!explainedRefusal) {
            explainedRefusal = true
            log.add(
                "proxy",
                if (inUse == false) {
                    "Android refused the car helper's request for audio focus: its audio hardening only lets an app " +
                        "in use take focus, and the helper was started in the background. Open Multi-App Audio once, " +
                        "then pause and play the video"
                } else {
                    "Android refused the car helper's request for audio focus; it asks again when a pass-through app next starts"
                },
            )
        }
        symptomReport("Android refused the car helper's request for audio focus")
        return why
    }

    /**
     * The chosen pass-through apps whose focus requests Android really refuses, so they play
     * into the car without it hearing about them. Re-read every minute (an update can change it).
     */
    private fun refusingPassThrough(chosen: Set<String>, now: Long): Set<String> {
        if (chosen != refusing.keys || now - refusingAt > REFUSING_REFRESH_MS) {
            refusing = chosen.associateWith { refusesFocus(it) }
            refusingAt = now
        }
        return refusing.filterValues { it }.keys
    }

    /**
     * Whether Android refuses [pkg]'s focus requests. Pass-through is the TAKE_AUDIO_FOCUS app-op
     * set to "ignore". From Android 15 AudioService enforces that op only for apps built for
     * Android 15 or newer (targetSdk 35+; HardeningEnforcer.blockFocusMethod lets older ones
     * through), so an older app asks for focus normally and must not be treated as pass-through:
     * the helper would take focus from it and pause it. Unreadable counts as refused: the user
     * chose it.
     */
    private fun refusesFocus(pkg: String): Boolean {
        if (AppOpModes.isIgnored(this, pkg, AppOpModes.TAKE_AUDIO_FOCUS) == false) return false
        if (Build.VERSION.SDK_INT < 35) return true
        val target = runCatching { packageManager.getApplicationInfo(pkg, 0).targetSdkVersion }.getOrNull() ?: return true
        return target >= 35
    }

    /**
     * Another app holding audio focus, from a recent dump: a media app that paused but kept its
     * focus still has the car, and a prompt or notification sound must not be cut off. Null when
     * nobody but Android Auto or this app holds it, or when it can't be told (Android 17 locks
     * AudioService's dump; multi-focus mode keeps media apps off the stack).
     */
    private fun focusHolder(now: Long): String? {
        val dump = lastDump ?: return null
        if (!dump.focusReadable || now - lastDumpAt > FOCUS_FRESH_MS) return null
        dump.multiFocusList.firstOrNull { it.pkg != packageName && it.pkg != ProblemReport.ANDROID_AUTO }?.let { return it.pkg }
        val top = dump.focusStack.lastOrNull() ?: return null
        return top.pkg.takeIf { it != packageName && it != ProblemReport.ANDROID_AUTO }
    }

    /**
     * Who holds audio focus as the car sees it, Android Auto included (FocusProxy.holderOf), from
     * the same recent dump as [focusHolder]; null when it can't be told. Android Auto taking focus
     * from an app is how the car switching to the radio shows.
     */
    private fun whoHoldsFocus(now: Long): FocusProxy.Holder? {
        val dump = lastDump ?: return null
        if (!dump.focusReadable || now - lastDumpAt > FOCUS_FRESH_MS) return null
        return FocusProxy.holderOf(dump.focusStack)
    }

    /**
     * From the same dump as [whoHoldsFocus]: whether Android Auto's latest request took focus from
     * an app (the car picking another source) or from nobody (an app had let go); null if unknown,
     * as before Android 16, whose log has no losses (FocusProxy.carTookFocus).
     */
    private fun androidAutoTookFocus(now: Long): Boolean? {
        val dump = lastDump ?: return null
        if (!dump.focusReadable || now - lastDumpAt > FOCUS_FRESH_MS) return null
        return FocusProxy.carTookFocus(dump.focusEvents, Build.VERSION.SDK_INT)
    }

    /**
     * Media sessions are watched for the call and Android Auto helpers, and while any app has a
     * level set: a session that starts loading is the earliest sign that a player is coming.
     */
    private fun updateSessionWatcher(cfg: Config) {
        val want = Config.hasNotificationAccess(this) &&
            (cfg.aaGuard || cfg.aaProxy || cfg.pauseOnCall || cfg.resumeAfterCall || cfg.pauseOnCarExit || cfg.hasLevels)
        if (want) sessions.start() else sessions.stop()
    }

    /**
     * Playback changes drive per-app volume and keep the list of playing apps current. Whatever
     * the helper runs for, something reads that list (the notification, the panel, the media
     * volume warning, the car helper), so the callback is on whenever it runs: a list left to
     * itself went stale, and then warned that the media volume was 0 with nothing playing.
     */
    private fun updatePlaybackCallback(cfg: Config) {
        if (!playbackCallbackRegistered) {
            // The first callback is then compared with what plays now, not with the last time.
            playback.reset(audioManager.activePlaybackConfigurations.map(::playerOf))
            audioManager.registerAudioPlaybackCallback(playbackCallback, handler)
            playbackCallbackRegistered = true
        }
        val wantDevices = cfg.hasLevels || cfg.autoReports
        if (wantDevices && !deviceCallbackRegistered) {
            devicesSeen = false
            audioManager.registerAudioDeviceCallback(deviceCallback, handler)
            deviceCallbackRegistered = true
        } else if (!wantDevices && deviceCallbackRegistered) {
            audioManager.unregisterAudioDeviceCallback(deviceCallback)
            deviceCallbackRegistered = false
        }
    }

    /**
     * Some player started, stopped or changed. Most of these calls are notification sounds and a
     * player's own follow-up reports, which show nothing new (see PlaybackChanges). When a media
     * player starts or stops and a level is set, look right away and again shortly after: the
     * first look catches a player that just started, the later ones catch the next player while
     * it's still being set up (a new track usually follows the old one stopping), which is early
     * enough to have its level in place before it makes a sound.
     */
    private fun onPlaybackChanged(configs: List<AudioPlaybackConfiguration>) {
        val now = SystemClock.elapsedRealtime()
        log.guard("balance") { releaseIfDue(now) }
        val change = playback.update(configs.map(::playerOf), now)
        if (playback.playing) lastPlayingAt = now
        // Without notification access the car helper learns who is playing from scans alone, and
        // an open panel shows what they found: neither is slowed down. Nor is Music balance
        // while the music plays: the other app's next sound is to be measured, not missed.
        val forCar = proxy.enabled && car.isConnected
        val balanceWatch = balancing.isNotEmpty() && playingBackground.isNotEmpty()
        val important = forCar || panelOpen || balanceWatch
        val levels = volumes.hasTargets()
        when (change) {
            // With a level set, a player that has just started may be playing too loud right now.
            PlaybackChanges.Change.MEDIA ->
                if (levels) requestScans(*PLAYBACK_SCANS_MS, important = important, urgent = true)
                else requestScans(*LIST_SCANS_MS, important = important)
            // A navigation prompt or the assistant can have a level too: one look, right away.
            PlaybackChanges.Change.OTHER -> requestScans(*if (levels) FIRST_LOOK_MS else LIST_SCANS_MS, important = important)
            // A notification sound holds focus, and the car helper must not cut it off. An alarm
            // or ringtone can also start on a session that carries an app's level, and only a scan
            // sees that and takes the level off (AppVolumes.sync): one look as one starts, while
            // any level is on a session.
            PlaybackChanges.Change.QUIET -> when {
                forCar -> requestScans(*LIST_SCANS_MS, important = true)
                playback.quietStarted && volumes.attachedCount() > 0 -> requestScans(*FIRST_LOOK_MS)
            }
            // Maybe a player being set up: one look puts its level in place before it starts.
            PlaybackChanges.Change.HIDDEN -> if (levels) requestScans(*FIRST_LOOK_MS, important = balanceWatch)
            // A player that plays silenced (a feed's video) and is given its voice changes
            // nothing an app is shown: Android hides each player's muted state from it
            // (AudioPlaybackConfiguration.anonymizedCopy). With one about while the music
            // plays, any change is worth a look.
            PlaybackChanges.Change.NONE -> if (balanceWatch && silencedAbout) requestScans(*FIRST_LOOK_MS, important = true)
        }
    }

    private fun playerOf(config: AudioPlaybackConfiguration) =
        PlaybackChanges.Player(PlaybackChanges.keyOf(config.toString()), config.audioAttributes.usage)

    /**
     * Every [PERIODIC_MS] a scan re-checks each level against its engine, which only matters while
     * something plays or just did. With nothing playing there is nothing to get wrong, and a new
     * player is announced by the playback callback, so then only a slow check runs, in case one
     * got past it.
     */
    private fun periodicCheck() {
        // Losing notification access can come without a word (see MediaListener): sessions it
        // can no longer follow mustn't be acted on.
        if (sessions.isRunning && !Config.hasNotificationAccess(this)) {
            log.add("session", "media control was turned off")
            reconcile()
        }
        // A safety net for a cue that was missed: the car helper only acts on a fresh reason.
        updateProxy()
        if (!volumes.hasTargets()) {
            publishApps()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (audioManager.activePlaybackConfigurations.any { !PlaybackChanges.isQuiet(it.audioAttributes.usage) }) {
            lastPlayingAt = now
        }
        val lastScan = scans.lastEndAt
        if (now - lastPlayingAt < RECENT_PLAYBACK_MS || lastScan == null || now - lastScan >= IDLE_CHECK_MS) {
            requestScans(0)
        } else {
            publishApps()
        }
    }

    /**
     * Asks for a player scan after each of [delaysMs]; see ScanScheduler for how they're merged,
     * spaced and slowed down, and for [important]. Service thread only.
     */
    private fun requestScans(vararg delaysMs: Long, important: Boolean = false, urgent: Boolean = false) {
        scans.request(*delaysMs, important = important, urgent = urgent)
        armScan()
    }

    /** This app's newest own audio session id (see [expectItsSession]); 0 before the first. */
    private var ownSessionId = 0

    /**
     * An adjusted app's media session says it is getting ready to play. Its level goes on the
     * session ids handed out since the last time this was asked, one of which is most likely
     * its player's (see SessionIds and AppVolumes.expect), so that it is there before the first
     * sound. Sessions that have a player already are the scans' business.
     */
    private fun expectItsSession(pkg: String) {
        // Playing at its level already: it has its session. Guessing then would only risk putting
        // its level on a session another app is about to play on.
        if (sessions.stateOf(pkg) == PlaybackState.STATE_PLAYING && volumes.hasLiveSession(pkg)) return
        val newest = runCatching { audioManager.generateAudioSessionId() }.getOrDefault(AudioManager.ERROR)
        if (newest <= 0) return
        val fresh = SessionIds.between(ownSessionId, newest)
        ownSessionId = newest
        val known = lastDump?.players?.mapTo(HashSet()) { it.sessionId }.orEmpty()
        volumes.expect(pkg, fresh, known, SystemClock.elapsedRealtime())
    }

    private fun armScan() {
        handler.removeCallbacks(scanTick)
        if (stopping) return
        val at = scans.nextAt() ?: return
        handler.postDelayed(scanTick, (at - SystemClock.elapsedRealtime()).coerceAtLeast(0))
    }

    /** Starts the scan that's due. The dump is read on the dump thread and comes back to [scanDone]. */
    private fun startScan() {
        if (stopping) return
        if (!scans.start()) {
            armScan()
            return
        }
        val seq = ++scanSeq
        awaitedScan = seq
        if (balancing.isNotEmpty()) {
            scanVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            scanEpoch = rowsEpoch
        }
        handler.removeCallbacks(scanWatchdog)
        handler.postDelayed(scanWatchdog, SCAN_TIMEOUT_MS)
        dumpHandler.post {
            val started = SystemClock.elapsedRealtime()
            val capture = runCatching { readPlayers() }
            val took = SystemClock.elapsedRealtime() - started
            handler.post { log.guard("rescan") { scanDone(seq, capture, took, started) } }
        }
    }

    /**
     * The scan's dump, on the dump thread: [AudioDump.capture], which also keeps why it failed for
     * the screens, together with that reason (see [AudioDump.Capture.problem]).
     */
    private fun readPlayers(): AudioDump.Capture {
        val started = SystemClock.elapsedRealtime()
        val dump = AudioDump.capture(this)
        // capture() has just set it, on this thread.
        val failure = if (dump == null) AudioDump.lastFailure ?: "unknown" else null
        return AudioDump.Capture(dump, failure, SystemClock.elapsedRealtime() - started)
    }

    /**
     * The dump hasn't come back in [SCAN_TIMEOUT_MS]: the audio service is stuck or very slow.
     * Stop waiting for it. What it read is old by the time it comes, so it's dropped then, and the
     * next scan starts after it: never two dumps at once.
     */
    private fun scanTimedOut() {
        if (awaitedScan == 0) return
        awaitedScan = 0
        if (!warnedSlowScan) {
            warnedSlowScan = true
            log.add("volume", "a player scan hasn't come back in ${SCAN_TIMEOUT_MS / 1000} s; carrying on without it")
        }
        refreshSnapshot()
    }

    /** [startedAt]: when the dump was started (elapsedRealtime), which is what it shows. */
    private fun scanDone(seq: Int, result: Result<AudioDump.Capture>, took: Long, startedAt: Long) {
        if (stopping) return
        val attachmentsBefore = volumes.attachments
        val metersBefore = meters.attachments
        try {
            if (seq == awaitedScan) {
                awaitedScan = 0
                handler.removeCallbacks(scanWatchdog)
                warnedSlowScan = false
                result.exceptionOrNull()?.let { log.add("error", "rescan: ${it.javaClass.simpleName}: ${it.message}") }
                applyScan(result.getOrElse { AudioDump.Capture(null, "${it.javaClass.simpleName}: ${it.message}", -1) }, startedAt)
            }
        } finally {
            // A scan that put a level on a new session is worth keeping up (see ScanScheduler).
            // Counted, not compared by size: at AppVolumes.MAX_EFFECTS a new one evicts an old one.
            // One that found a new session to measure for Music balance is, too: scrolling
            // through short clips would otherwise slow the scans down until the clips went
            // unmeasured, and the music came back up over them.
            scans.finished(took, foundNew = volumes.attachments != attachmentsBefore || meters.attachments != metersBefore)
            armScan()
            // Only now: until finished() the snapshot would call this scan one that never came back.
            refreshSnapshot()
        }
    }

    /** Check every effect on the next few scans, and scan now. Service thread only. */
    private fun verifySoon() {
        verifyUntil = SystemClock.elapsedRealtime() + VERIFY_WINDOW_MS
        requestScans(0, important = true)
    }

    /**
     * Every AppVolumes.CHECK_MS while something plays, checks the levels against their engines
     * without a dump (AppVolumes.verifyAll). During steady playback a scan can be 30 s away, and
     * an engine reset under a playing app plays it at 100% until something notices.
     */
    private fun verifyEffects() {
        if (!playback.playing || volumes.attachedCount() == 0) return
        // A lost effect leaves its app at 100% until a scan puts a new one on.
        if (volumes.verifyAll(SystemClock.elapsedRealtime())) requestScans(0, important = true)
    }

    private fun outputsChanged() {
        rowsOutdated()
        if (!volumes.hasTargets()) return
        verifyUntil = SystemClock.elapsedRealtime() + VERIFY_WINDOW_MS
        requestScans(*OUTPUT_SCANS_MS, important = true)
    }

    /**
     * Saves the audio state [delaysMs] after something happened ([reason]), once things have
     * settled and something is probably playing: Android Auto or a Bluetooth output connecting, or
     * a sign the car went quiet ([symptomReport]). Each [kind] of report is kept apart, so
     * everyday earbud connections can't push the car's out. Service thread only.
     */
    private fun scheduleAutoReports(reason: String, kind: String, delaysMs: LongArray, stillDue: () -> Boolean = { true }) {
        if (!Config.of(this).autoReports || !AudioDump.hasPermission(this)) return
        for (delay in delaysMs) {
            handler.postDelayed({ live("auto report") { if (stillDue()) autoReport(reason, kind) } }, delay)
        }
    }

    /**
     * A report at the moment the car may have gone quiet: [what] happened while Android Auto is
     * connected, or car mode is on (the media volume at 0, the car helper losing or being refused
     * focus while a pass-through app plays). The reports taken after connecting often miss it,
     * since that app tends to start minutes later. Once per connection for each kind of problem.
     */
    private fun symptomReport(what: String) {
        if (!car.isConnected || !symptomsReported.add(what)) return
        val connection = carConnectedAt
        scheduleAutoReports("${car.description}: $what", REPORT_CAR, SYMPTOM_REPORT_DELAYS_MS) {
            // Android Auto takes focus on its way out while the car still counts as connected (a
            // disconnect is only taken once read twice): the end of a drive isn't a car gone quiet.
            val sameDrive = car.isConnected && carConnectedAt == connection
            // Should it stay connected after all, a later sign of the same kind is still reported.
            if (sameDrive && car.isDoubting) symptomsReported.remove(what)
            sameDrive && !car.isDoubting
        }
    }

    private fun autoReport(reason: String, kind: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAutoReportAt < AUTO_REPORT_GAP_MS || !Config.of(this).autoReports) return
        // In the car its Bluetooth connects too; the car's own reports cover that.
        if (kind == REPORT_BLUETOOTH && car.isConnected) return
        lastAutoReportAt = now
        val settings = Config.of(this).describe(this)
        val helper = buildSnapshot().toString()
        // The dumps take a moment; keep them off this thread so levels aren't held up.
        thread(name = "report") {
            log.guard("auto report") {
                // read(), not capture(): the report's dump mustn't change what the screens show about the scans.
                val summary = ProblemReport.summary(this, settings, helper, log.dump(), AudioDump.read(this))
                val file = ProblemReport.saveAutomatic(this, ProblemReport.full(this, reason, summary), kind)
                log.add("report", if (file != null) "saved ${file.name} ($reason)" else "couldn't save a report ($reason)")
            }
        }
    }

    /** What the helper knows right now, for a report. Never blocks: see [snapshot]. */
    fun describe(): String = snapshot().toString()

    /** Refreshes the player list now, e.g. when the panel opens. Safe from any thread. */
    fun requestRescan() {
        handler.post { live("rescan") { requestScans(0, important = true) } }
    }

    /**
     * The panel's Playing / Paused button: pauses [pkg], or has it play again, through its media
     * session. An app paused here stays in the list, as paused, until it plays again or its
     * media session goes: the list is then where it is played again from. Safe from any thread.
     */
    fun setPlaying(pkg: String, play: Boolean) {
        handler.post {
            live("play or pause") {
                if (!sessions.isRunning) return@live
                if (play) {
                    sessions.play(pkg, "App volume's button")
                } else if (sessions.pause(pkg, "App volume's button")) {
                    pausedHere[pkg] = PausedHere(SystemClock.elapsedRealtime())
                }
                publishApps(readMediaVolume = false)
            }
        }
    }

    /**
     * Applies the saved volumes right away (slider drags, notification buttons) against the last
     * known players instead of re-reading `dumpsys audio`; new players arrive through the playback
     * callback. Bursts collapse into one pass. Safe from any thread.
     */
    fun applyVolumesNow() {
        handler.removeCallbacks(applyVolumes)
        handler.post(applyVolumes)
    }

    private fun applyVolumesFromConfig() {
        val cfg = Config.of(this)
        val before = volumes.targets
        volumes.targets = cfg.volumes
        watchForClosing(cfg, before)
        watchBalance(cfg)
        // Slider drags come this way. The callback and the session watcher only change when an
        // app gets a level or goes back to 100%, and checking them costs calls into Android.
        val adjusted = adjustedApps(cfg)
        if (adjusted != listenedFor) {
            listenedFor = adjusted
            updatePlaybackCallback(cfg)
            updateSessionWatcher(cfg)
        }
        // The last known players are right for a level that's being dragged; a scan follows in
        // case the app started something since.
        lastDump?.let { syncVolumes(it) }
        if (lastDump == null) {
            requestScans(0, important = true)
        } else if (!scans.hasDue) {
            requestScans(FOLLOW_UP_SCAN_MS, important = true)
        }
        // A level can't change the media volume or what plays, and that scan reads them again.
        publishApps(readMediaVolume = false)
        // The levels just reset (or capped) may have been all it ran for, as reconcile() checks.
        if (!panelOpen && !cfg.needsService(this)) {
            log.add("service", "nothing to do, stopping")
            stopSelf()
        }
    }

    /** The apps with a level of their own: one other than 100%, or Music balance's. */
    private fun adjustedApps(cfg: Config): Set<String> = cfg.volumes.filterValues { it != 0f }.keys + cfg.balancing

    // ------------------------------------------------------------------ Music balance

    /**
     * The settings changed: which apps are background apps. One that no longer is plays at its
     * own level from now; what the balance knows of it (how far under the rest the user wants
     * it) is kept for the next time.
     */
    private fun watchBalance(cfg: Config) {
        val wanted = if (Config.canMeasure(this)) cfg.balancing else emptySet()
        for (pkg in balancing - wanted) {
            balance.release(pkg)
            // What it plays is no longer followed: what was heard of its track is kept, and
            // nothing that comes later is counted as that track's.
            balance.trackChanged(pkg, null, null)?.let { tracks.remember(it.key, it.loudDb, it.whole) }
        }
        val joined = wanted - balancing
        // An app that becomes a background app may be the very one the others were held
        // under: what was heard as "everything else" is heard anew, without it.
        if (balancing.isNotEmpty() && (wanted - balancing).isNotEmpty()) balance.forgetPrimary(SystemClock.elapsedRealtime())
        if (wanted != balancing) {
            log.add("balance", if (wanted.isEmpty()) "off" else "holding ${wanted.sorted().joinToString()} under whatever else plays")
        }
        balancing = wanted
        volumes.balanced = wanted
        // How loud the music stays (the main screen's Normal, Low, Lowest or its slider).
        balance.down = cfg.balanceDownDb.toFloat()
        // What a new background app plays right now, if its media session says.
        for (pkg in joined) sessions.track(pkg)?.let { trackChanged(pkg, it) }
        if (wanted.isEmpty()) {
            stopBalance()
            balance.releaseAll()
            disarmRelease()
            playingBackground = emptySet()
            primaryApps = emptySet()
            primarySessions = emptySet()
            silentSessions.clear()
            primaryHeardAt.clear()
            heardSessions.clear()
            heldUnderApps = emptySet()
            unmeasurable.clear()
        }
        // What is held goes on with the first effect put on (after a restart, too), not after it.
        applyHolds()
        saveHolds(SystemClock.elapsedRealtime(), force = false)
    }

    /**
     * After a scan: whether there is anything to balance, and which sessions to measure for it.
     * The background apps' own, and the media anything else plays (the primary audio). Only
     * media: a navigation or assistant prompt is no reason to turn the music down further, and
     * a game isn't measured because a meter on a session can cost its next sound the
     * low-latency path. And only players that can be heard: one whose app has turned it all
     * the way down (a feed's videos play that way until they are tapped), or that Android
     * mutes, is no more primary audio than a paused one, and a meter on each would keep the
     * balance busy for nothing.
     *
     * Nothing is measured while a background app plays alone: there is nothing to hold it
     * under, and it plays at its own level.
     */
    private fun meterPlayers(dump: AudioDump) {
        if (balancing.isEmpty()) return
        val volume = if (dump.source == AudioDump.AUDIO_FLINGER) scanVolume else ROWS_STALE
        val wanted = LinkedHashMap<Int, String>()
        val others = LinkedHashMap<Int, String>()
        val background = HashSet<String>()
        val primary = HashSet<String>()
        // Whether the app the music was held under has a media player that doesn't play right
        // now but is still there (paused, stopped, silenced): it may play on. And whether any
        // app has one that plays silenced.
        var lingering = false
        var silenced = false
        for (p in dump.players) {
            if (p.state == "released" || p.sessionId <= 0) continue
            if (!AppAudio.isAppUid(p.uid) || !AppAudio.isAppUsage(p.usage)) continue
            val pkgs = uidPackages.get(p.uid)
            val pkg = pkgs.firstOrNull { it in balancing } ?: pkgs.firstOrNull() ?: continue
            val started = p.state == "started"
            when {
                pkg == packageName -> continue
                pkg in balancing -> if (started) {
                    background += pkg
                    wanted[p.sessionId] = pkg
                }
                p.usage in NOT_PRIMARY_USAGES -> continue
                // A player of an app the music was held under, paused or stopped: it may play
                // on (see primaryGone below).
                !started -> if (pkg in heldUnderApps) lingering = true
                // AudioFlinger doesn't say why a track's whole volume is nothing: with the
                // phone's volume up, it is the player's own doing.
                p.silenced || (volume > 0 && p.mixerDb.let { it != null && it <= AudioDump.MUTED_DB }) -> {
                    silenced = true
                    if (pkg in heldUnderApps) lingering = true
                }
                else -> {
                    primary += pkg
                    others[p.sessionId] = pkg
                }
            }
        }
        silencedAbout = silenced
        // The apps the music is held under: the last ones that played, for as long as it is
        // held (not only the last scan's: the second scan after a pause has none playing).
        if (primary.isNotEmpty()) heldUnderApps = primary else if (!balance.busy) heldUnderApps = emptySet()
        val sessions = others.keys.toSet()
        if (Log.isLoggable(BALANCE_LOG_TAG, Log.DEBUG)) {
            Log.d(BALANCE_LOG_TAG, "scan: background=$background primary=$primary sessions=$sessions lingering=$lingering silenced=$silenced stepping=$balanceStepping")
        }
        // Where meters run short (LevelMeters.MAX_METERS): the background apps' sessions come
        // first, then the others that have been heard, and the ones known to be silent last.
        for ((session, pkg) in others) if (session !in silentSessions) wanted[session] = pkg
        for ((session, pkg) in others) if (session in silentSessions) wanted[session] = pkg
        val now = SystemClock.elapsedRealtime()
        releaseIfDue(now)
        val stepFailed = balanceFailedAt != 0L && now - balanceFailedAt < BALANCE_FAILED_MS
        // The other app's player is gone, not paused: nothing is about to play on, and the
        // music needn't wait half a minute for it.
        val gone = primary.isEmpty() && !lingering
        if (gone) balance.primaryGone()
        // A player that has just started (or started again) may be as loud as the last one or
        // not at all: how loud it is, is found quickly again. One that was heard a moment ago
        // and plays on after a pause is told apart: see MusicBalance.primaryStarted.
        val starting = sessions - primarySessions
        if (starting.isNotEmpty()) {
            heardSessions.entries.removeAll { now - it.value !in 0 until MusicBalance.HOLD_MS }
            balance.primaryStarted(resumed = starting.all { it in heardSessions })
        }
        silentSessions.retainAll(sessions)
        primaryHeardAt.keys.retainAll(sessions)
        impossibleSince.keys.retainAll(sessions)
        unmeasurable.retainAll(sessions)
        // A background app that doesn't play goes where it was last held for as long as
        // something else plays: its next song then starts there, not at its own level. One
        // that has only just started is no further than its first moment: the same for it.
        // Not under a player that is known to give no sound: the music would start quiet
        // for nothing, every time.
        playingBackground.let { before ->
            playingBackground = background
            primaryApps = primary
            primarySessions = sessions
            if (audiblePrimary() && !stepFailed) balance.prime(balancing - background + (background - before))
        }
        when {
            background.isEmpty() -> {
                stopBalance()
                if (primary.isEmpty()) {
                    // Nothing plays at all. What was put somewhere ahead of its app playing
                    // was put there for an app that has gone again: no reason is left for it.
                    // What was held under sound stays so for a while (a pause in both), and
                    // is let go then, so that the music doesn't start quiet tomorrow.
                    balance.releasePrimed()
                    if (balance.busy) armRelease(if (gone) MusicBalance.GONE_HOLD_MS else MusicBalance.HOLD_MS) else disarmRelease()
                } else {
                    disarmRelease()
                }
            }
            (primary.isNotEmpty() || balance.busy) && !stepFailed -> {
                disarmRelease()
                meters.sync(wanted, now)
                metersChanged(sessions)
                // AudioFlinger's own list has each track's volume in it; after any other scan
                // a player that is new is asked about at the next step (see balanceStepNow).
                if (dump.source == AudioDump.AUDIO_FLINGER && scanEpoch == rowsEpoch) {
                    takeRows(dump.players, dump.volumeHeld(Process.myPid()), scanVolume, lastDumpAt)
                }
                if (!balanceStepping) {
                    balanceStepping = true
                    stepFailures = 0
                    handler.removeCallbacks(balanceStep)
                    handler.post(balanceStep)
                }
            }
            else -> {
                disarmRelease()
                stopBalance()
                // Resting after its steps kept failing: nothing is left held with nothing
                // stepping to let it go.
                if (stepFailed && balance.busy) letGoOfAll()
            }
        }
        applyHolds()
    }

    /** The meters may be others now: which sessions can't be measured, and a line in the log for which apps are. */
    private fun metersChanged(sessions: Set<Int> = primarySessions) {
        unmeasurable += meters.refused().filter { it in sessions }
        unmeasurable -= meters.sessions().keys
        val measured = meters.sessions().values.toSortedSet()
        if (measured != measuredApps) {
            measuredApps = measured
            log.add("balance", "measuring ${measured.joinToString().ifEmpty { "nothing: no session takes a meter" }}")
        }
    }

    private val balanceStep = Runnable { live("balance") { stepBalance() } }

    /** Nothing has played for a while ([armRelease]): every background app is at its own level again. */
    private val balanceRelease = Runnable {
        live("balance") {
            releaseAt = 0L
            if (!balanceStepping && primaryApps.isEmpty() && balance.busy) letGoOfAll()
        }
    }

    private fun letGoOfAll() {
        balance.releaseAll()
        applyHolds()
        saveHolds(SystemClock.elapsedRealtime(), force = true)
    }

    /**
     * The time to let everything go came while the phone slept on its timer (a Handler's
     * clock stands still then): done now, at the first sign of life, before the music that is
     * about to play is given the level it was held at an hour ago.
     */
    private fun releaseIfDue(now: Long = SystemClock.elapsedRealtime()) {
        if (releaseAt == 0L || now < releaseAt) return
        disarmRelease()
        if (balance.busy) letGoOfAll()
    }

    /** Everything is let go [after] ms from now, unless that is due sooner already or something plays before. */
    private fun armRelease(after: Long) {
        val at = SystemClock.elapsedRealtime() + after
        if (releaseAt != 0L && releaseAt <= at) return
        releaseAt = at
        handler.removeCallbacks(balanceRelease)
        handler.postDelayed(balanceRelease, after)
    }

    private fun disarmRelease() {
        if (releaseAt == 0L) return
        releaseAt = 0L
        handler.removeCallbacks(balanceRelease)
    }

    /** Whether another app plays media that may be heard: not only players known to be silent, or that can't be measured. */
    private fun audiblePrimary(): Boolean = primarySessions.any { it !in silentSessions && it !in unmeasurable }

    /**
     * Whether [pkg] is held under something right now: under sound the balance has heard and
     * still goes by; or, while nothing is measured because the app itself doesn't play, under
     * another app that does. Held on a guess, on its way back up, or kept where it was while
     * nothing plays at all, it isn't: its controls show its own level then, and set it.
     */
    private fun heldUnder(pkg: String, now: Long): Boolean =
        pkg in balancing && balance.held(pkg) != null && if (balanceStepping) balance.holding(pkg, now) else audiblePrimary()

    /**
     * Whether what the background apps are held under can be heard right now, as far as that
     * can be told: another app plays and gave sound a moment ago (a pause between sentences
     * isn't silence), or, while nothing is measured, plays and isn't known to be silent.
     */
    private fun primarySounds(now: Long): Boolean =
        if (balanceStepping) primaryApps.isNotEmpty() && balance.heardWithin(now, PRIMARY_JUST_MS) else audiblePrimary()

    private fun heldPercent(gainDb: Float): Int = AppVolumes.dbToPercent(gainDb.coerceAtLeast(AppVolumes.QUIETEST_HELD_DB))

    /** Stops measuring and stepping. What is held stays held: see [balanceRelease] and [stepBalance]. */
    private fun stopBalance() {
        if (!balanceStepping && meters.count() == 0) return
        balanceStepping = false
        handler.removeCallbacks(balanceStep)
        meters.releaseAll()
        measuredApps = emptySet()
        impossibleSince.clear()
        balanceIdle = false
        saveBalance()
        saveHolds(SystemClock.elapsedRealtime(), force = true)
        // What was heard of the tracks that play is worth keeping: the rest of them goes unmeasured.
        for (pkg in balancing) balance.trackSoFar(pkg)?.let { tracks.remember(it.key, it.loudDb, it.whole) }
        saveTracks()
    }

    /**
     * [pkg]'s media session has gone on to another track ([track], see SessionWatcher; null
     * when it doesn't say which, or no longer says). The balance is told, with how loud that
     * track got the last time if it was heard before, and what it heard of the one that ended
     * is kept.
     */
    private fun trackChanged(pkg: String, track: String?) {
        if (pkg !in balancing) return
        // An app may play each track at a volume of its own (to even them out): its line in
        // the track list is read again now, and closely for a while.
        rowsWanted = true
        rowsHurryUntil = SystemClock.elapsedRealtime() + ROWS_YOUNG_MS
        val key = track?.let { TrackMemory.key(pkg, it) }
        balance.trackChanged(pkg, key, key?.let(tracks::known), track?.let(TrackMemory::lengthMs))
            ?.let { tracks.remember(it.key, it.loudDb, it.whole) }
        saveTracks()
    }

    private fun saveTracks() {
        if (!tracks.changed) return
        tracks.changed = false
        getSharedPreferences(TRACKS_FILE, MODE_PRIVATE).edit().putString(TRACKS_KEY, tracks.saved()).apply()
    }

    /**
     * Puts on what the balance holds, and publishes for the screens the level of each app that
     * is held under something ([heldUnder]), which is what its slider shows in place of its
     * own (see Levels.shown).
     *
     * The screens follow at a little distance. Both loudnesses are estimates that never quite
     * stand still, and a percentage that followed each small move of theirs wouldn't either
     * (TalkBack reads every change of a slider it is on). A level that has moved by
     * [SHOW_PERCENT] or more shows at once; one that has stood still for a moment shows
     * exactly; the notification, which costs more to change, waits for [NOTIFY_PERCENT].
     */
    private fun applyHolds() {
        val holds = balance.holds().filterKeys { it in balancing }
        volumes.applyHolds(holds)
        hands.keep(holds.keys)
        val now = SystemClock.elapsedRealtime()
        // Not an app whose audio can't be adjusted right now ("Can't adjust"): its hold isn't
        // on anything, and its controls must not say it is.
        val blocked = if (holds.isEmpty()) emptySet() else volumes.blockedPackages()
        // Held under something, or on its way back up while it plays: what is heard is shown,
        // and a move down on a control must make it quieter (see levelSetByHand).
        val levels = holds.filterKeys { it !in blocked && (heldUnder(it, now) || it in playingBackground) }.mapValues { heldPercent(it.value) }
        if (levels == heldLevels) return
        heldLevels = levels
        val shown = balanceLevels
        val moved = levels.keys != shown.keys || levels.any { (pkg, level) -> abs(level - (shown[pkg] ?: level)) >= SHOW_PERCENT }
        handler.removeCallbacks(settleHeldLevels)
        if (moved) publishHeldLevels() else handler.postDelayed(settleHeldLevels, NOTIFY_SETTLE_MS)
    }

    /** The screens are told where each held app is right now; the notification too, if that is far from what it shows. */
    private fun publishHeldLevels() {
        val levels = heldLevels
        balanceLevels = levels
        val moved = levels.keys != notifiedLevels.keys ||
            levels.any { (pkg, level) -> abs(level - (notifiedLevels[pkg] ?: level)) >= NOTIFY_PERCENT }
        if (moved) showHeldLevels()
    }

    private val settleHeldLevels = Runnable {
        live("balance") {
            balanceLevels = heldLevels
            if (balanceLevels != notifiedLevels) showHeldLevels()
        }
    }

    /** After a level was set by hand: every screen says exactly where it is now. */
    private fun showHandLevel() {
        handler.removeCallbacks(settleHeldLevels)
        balanceLevels = heldLevels
        showHeldLevels()
    }

    /** The notification shows the held levels as they are now, at its own pace. */
    private fun showHeldLevels() {
        notifiedLevels = balanceLevels
        if (stopping) return
        handler.removeCallbacks(notificationUpdate)
        handler.postDelayed(notificationUpdate, pacer.delayFor(SystemClock.elapsedRealtime()))
    }

    /**
     * One step of Music balance, [BALANCE_STEP_MS] after the last while there is something to
     * balance: reads how loud each measured session is, has [MusicBalance] work out where each
     * background app is held, and puts it there.
     *
     * What a meter reads depends on the session (see LevelMeter). On one with this app's effect
     * it is the sound as the app made it, so the app's own volume is added from AudioFlinger's
     * track list, and for a primary app this app's level for it. On one without, it is the
     * sound as it goes out, and the phone's volume is taken off again (the track's whole volume
     * less the app's own part), since the background app's reading doesn't have it either. A
     * primary app whose track isn't in a list from the phone's current volume isn't counted
     * until it is: its reading would be off by however far the volume moved.
     *
     * A background app's reading waits for its track's line too, for a moment: counted without
     * its own volume it would read too loud. The volume shaper's part is left out of its
     * reading: that is Android ducking or fading it, which the balance must not work against.
     */
    private fun stepBalance() {
        if (!balanceStepping) return
        var next = BALANCE_STEP_MS
        var done = false
        try {
            next = balanceStepNow()
            done = true
        } finally {
            if (done) {
                stepFailures = 0
            } else if (++stepFailures >= STEP_FAILURES) {
                // It fails every time: what it holds would stay held with nothing watching.
                giveUpBalance()
            }
            // Whatever went wrong in this step, the next one comes.
            if (balanceStepping) handler.postDelayed(balanceStep, next)
        }
    }

    /** The steps keep failing: everything goes back to its own level, and the balance rests for [BALANCE_FAILED_MS]. */
    private fun giveUpBalance() {
        balanceFailedAt = SystemClock.elapsedRealtime()
        log.add("balance", "its steps keep failing: everything is let go, and it rests for ${BALANCE_FAILED_MS / 1000} s")
        runCatching { balance.releaseAll() }
        runCatching { applyHolds() }
        runCatching { stopBalance() }
        balanceStepping = false
        handler.removeCallbacks(balanceStep)
    }

    /** The step itself. Returns how long until the next. */
    private fun balanceStepNow(): Long {
        val now = SystemClock.elapsedRealtime()
        val volume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        // The phone's media volume is at nothing (muted reads as 0 too): nobody hears a thing,
        // and what plays without this app's effect can't be measured. Everything stays as it
        // is until the volume is back: let go meanwhile, the music would stand at its own
        // level for a moment then.
        if (volume == 0) {
            volumeWasZero = true
            return BALANCE_IDLE_MS
        }
        if (volumeWasZero) {
            volumeWasZero = false
            // Back from nothing, with no other app playing any more: what was kept held while
            // nobody could hear is let go at once, not after a wait and a climb.
            if (primaryApps.isEmpty() && balance.busy) letGoOfAll()
        }
        // A meter that was refused or lost is tried again here, not only at the next scan.
        if (meters.retry(now)) metersChanged()
        val levels = meters.read(now)
        val rowsFresh = rowsVolume == volume
        // A track's line only counts once it was read a moment after its session got its
        // meter: the line of a player that was paused says nothing about the one that plays
        // now, and a track that has only just started is still on its way up to its volume
        // (read then, a "video" at -20 dB came out as louder than full scale, or as nothing
        // for a second). So the list is read once that moment has passed, and again until it
        // has such a line; a player's first seconds (apps fade in) get another look every
        // second; after that every [ROWS_REFRESH_MS] will do. Only for sessions that give
        // sound, or are new enough that they may yet: a silent player needs no line.
        val sessions = meters.sessions()
        var missing = false
        var needed = false
        var primaryLive = false // another app's session gives sound, or may yet: it is new
        var youngest = 0L
        var awaited = false // a primary session's first reading can't be counted yet
        val heard = HashMap<String, Float?>()
        val read = HashSet<String>() // the background apps with a reading that counts, sound or silence
        var primary: Float? = null
        for ((session, pkg) in sessions) {
            val level = levels[session]
            val since = meters.since(session) ?: 0L
            val row = trackRows[session]
            val ours = volumes.gainOn(session)
            val young = now - since < ROWS_WAIT_MS
            // The line of a track that didn't play when the list was read has no volume to go
            // by: a paused track's is on its way to nothing.
            val current = row?.takeIf { rowsAt - since >= ROWS_SETTLE_MS && it.state == "started" }
            val settled = now - since >= ROWS_SETTLE_MS
            if (pkg in balancing) {
                // Without this app's effect on it there is nothing to hold it with.
                if (ours == null) continue
                // No line for its track from since its meter went on, and still time to wait for one.
                val waiting = (row == null || rowsAt < since) && young
                if (!waiting) read += pkg
                if (level != null) {
                    needed = true
                    if (waiting) missing = true
                    if (now - since < ROWS_YOUNG_MS) youngest = maxOf(youngest, since)
                }
                heard[pkg] = MusicBalance.sum(heard[pkg], if (waiting) null else level?.plus(row?.trackDb ?: 0f))
                continue
            }
            if (level != null || session !in silentSessions) primaryLive = true
            // May it sound? It does, or it is too new to tell.
            if (level != null || now - since < NEW_SESSION_MS) {
                needed = true
                if (now - since < ROWS_YOUNG_MS) youngest = maxOf(youngest, since)
                if (current == null && young) {
                    awaited = true
                    if (settled) missing = true
                }
            }
            if (level != null) {
                val mixer = current?.mixerDb
                // What the app itself and Android's fades make of it, before the phone's volume.
                val own = current?.let { (it.trackDb ?: 0f) + (it.shaperDb ?: 0f) }
                // Android mutes this player, or its app has it turned all the way down:
                // whatever passes its meter, nothing of it is heard.
                val silenced = mixer != null && mixer <= AudioDump.MUTED_DB
                var unsure = false
                val made = when {
                    silenced -> null
                    // Counted without its app's own volume it would read too loud: it waits
                    // for its line like a background app's does, a moment.
                    ours != null -> if (own != null || !young) level + ours + (own ?: 0f) else null.also { unsure = true }
                    // Another app's effect holds its volume (an equalizer's): read as made, too.
                    current != null && session in volumeHeld -> level + (own ?: 0f)
                    rowsFresh && mixer != null && own != null -> {
                        // Sound can't be louder than full scale before the phone's volume: a
                        // reading that says so was taken against the wrong volume, and is
                        // none. The list is read again for it right away, for a while.
                        val out = level - (mixer - own)
                        if (out <= IMPOSSIBLE_DB) {
                            impossibleSince.remove(session)
                            out
                        } else {
                            unsure = true
                            if (now - impossibleSince.getOrPut(session) { now } < ROWS_WAIT_MS) missing = true
                            null
                        }
                    }
                    else -> null.also { unsure = true }
                }
                primary = MusicBalance.sum(primary, made)
                // Sound that can't be told for what it is yet is sound all the same.
                if (unsure || (made != null && made > MusicBalance.PRIMARY_GATE_DB)) {
                    primaryHeardAt[session] = now
                    heardSessions[session] = now
                    silentSessions -= session
                }
            }
            // Measured for a while now, and nothing has come out of it.
            if (now - maxOf(since, primaryHeardAt[session] ?: 0L) >= SILENT_AFTER_MS) silentSessions += session
        }
        val every = when {
            missing -> ROWS_MISSING_MS
            now - youngest < ROWS_YOUNG_MS || now < rowsHurryUntil -> ROWS_YOUNG_REFRESH_MS
            else -> ROWS_REFRESH_MS
        }
        if (needed && now >= rowsRetryAt && (!rowsFresh || rowsWanted || now - rowsAt >= every)) askRows(volume)
        // Every background app that plays is in it, measured or not: one that can't be
        // measured isn't taken down, and one that was is still let go.
        // While nothing else gives sound and nothing is held, the steps are a second apart
        // (see below), and a reading a second would make the music's tracks out quieter
        // than they are: it isn't counted then.
        val background = playingBackground.associateWith {
            if (balanceIdle) MusicBalance.Sound(null, volumes.targets[it] ?: 0f, measured = false)
            else MusicBalance.Sound(heard[it], volumes.targets[it] ?: 0f, measured = it in read)
        }
        val gains = balance.step(now, background, primary)
        applyHolds()
        if (balance.changed) saveBalance()
        saveHolds(now, force = false)
        // For a look at what it does on a phone: adb shell setprop log.tag.MAABalance DEBUG.
        // Once a second, and every step while an app is on its way down: how fast that goes
        // is the thing to see.
        if (now - balanceLoggedAt >= BALANCE_LOG_MS || balance.hurry) {
            balanceLoggedAt = now
            if (Log.isLoggable(BALANCE_LOG_TAG, Log.DEBUG)) {
                Log.d(BALANCE_LOG_TAG, "background=$heard primary=$primary gains=$gains rows=${if (rowsFresh) trackRows.size else -1} | ${balance.summary(now).joinToString("; ")}")
            }
        }
        // The other app is gone and everything is back at its own level: nothing left to do
        // until a scan finds another.
        if (primaryApps.isEmpty() && !balance.busy) stopBalance()
        balanceIdle = !primaryLive && !balance.busy && !balance.hurry && !awaited
        return when {
            // An app is on its way down; or another app has just started and how loud it is
            // isn't on hand yet: the sooner it is, the shorter the music plays over it at
            // its own level.
            balance.hurry || awaited -> BALANCE_HURRY_MS
            // Another app has a player going that has given no sound for a while (a page
            // that keeps one open, a game between sounds), and nothing is held: a look a
            // second is enough to notice when it does.
            balanceIdle -> BALANCE_IDLE_MS
            else -> BALANCE_STEP_MS
        }
    }

    /**
     * Saves where each background app is held, for a restart to start from: when the apps held
     * have changed or one has moved by [HOLD_SAVE_DB], at most every [HOLD_SAVE_MS]; every
     * [HELD_KEEP_MS] while any is held, so that a restart can tell it was a moment ago; and
     * when the stepping stops ([force]).
     */
    private fun saveHolds(now: Long, force: Boolean) {
        val holds = balance.holds()
        val same = holds.keys == savedHolds.keys
        val moved = !same || holds.any { (pkg, gain) -> abs(gain - (savedHolds[pkg] ?: gain)) >= HOLD_SAVE_DB }
        val due = when {
            force -> holds != savedHolds || holds.isNotEmpty()
            moved -> now - holdsSavedAt >= HOLD_SAVE_MS || !same
            else -> holds.isNotEmpty() && now - holdsSavedAt >= HELD_KEEP_MS
        }
        if (!due) return
        val cfg = Config.of(this)
        if (holds != savedHolds) cfg.balanceLast = balance.last()
        cfg.saveBalanceHeld(holds.keys, System.currentTimeMillis())
        savedHolds = holds
        holdsSavedAt = now
    }

    private fun saveBalance() {
        if (!balance.changed) return
        balance.changed = false
        Config.of(this).balanceOffsets = balance.offsets()
        // Said once it has settled: a slider that is dragged changes it many times a second.
        handler.removeCallbacks(logBalance)
        handler.postDelayed(logBalance, BALANCE_SETTLED_MS)
    }

    private val logBalance = Runnable {
        live("balance") { log.add("balance", balance.summary(SystemClock.elapsedRealtime()).joinToString("; ")) }
    }

    /**
     * An App volume control (the panel's slider, - / + there or in the notification) set [pkg]
     * to [percent], from the level it showed ([shown], where the control says). What that
     * means for a background app is HandLevel's to say: its own level, or, held under
     * something, where it is to be held. Events that follow each other closely are one gesture
     * (HandGestures) and mean the same thing throughout, whatever happens to the app
     * meanwhile; only where the gesture ends up counts, for the app's own level and for how
     * far under the rest it is held.
     */
    private fun levelSetByHand(pkg: String, requested: Int, shownByControl: Int? = null) {
        val cfg = Config.of(this)
        val now = SystemClock.elapsedRealtime()
        val own = cfg.level(pkg)
        val heldGain = balance.held(pkg)?.takeIf { pkg in balancing }
        // Where the app plays right now, as its controls are to show it.
        val actual = Levels.shown(own, heldGain?.let(::heldPercent))
        var percent = requested
        var shown = shownByControl
        // A step (- or +) from a level the control showed a moment ago that isn't where the
        // app plays (a hold began, or ended, after the control last looked): where it would
        // move the music the other way than asked, it is the same step from where it plays.
        if (shown != null && shown != actual && abs(percent - shown) <= cfg.volumeStep &&
            (percent < shown && percent > actual || percent > shown && percent < actual)
        ) {
            percent = AppVolumes.stepPercent(actual, percent > shown, cfg.maxPercent, cfg.volumeStep)
            shown = actual
            if (percent == actual) return
        }
        val g = hands.touch(pkg, now) {
            val gain = heldGain ?: return@touch null
            // Its audio can't be adjusted right now: its controls show its own level.
            if (pkg in volumes.blockedPackages()) return@touch null
            val under = heldUnder(pkg, now)
            // Held under something, or on its way back up (or about to be held again) while
            // it plays: its controls show where it is (see applyHolds).
            if (!under && pkg !in playingBackground) return@touch null
            balance.beginHand(pkg)
            // What its control showed, where that is known: the level may have moved a point
            // since. And where it belongs under the other, if it is only up there for now.
            HandGestures.Held(
                shown ?: Levels.shown(own, heldPercent(gain)),
                Levels.shown(own, heldPercent(balance.belongs(pkg) ?: gain)),
                sounding = under && primarySounds(now),
                climbing = !under,
            )
        }
        // Muted, its own level is the one it comes back to.
        if (g.heldBefore != null && percent > 0) cfg.unmute(pkg, percent)
        val result = hands.decide(g, percent, cfg.level(pkg))
        val gain = AppVolumes.percentToDb(percent)
        when (result.does) {
            HandLevel.Does.OWN -> balance.release(pkg)
            HandLevel.Does.HOLD -> balance.setByHand(pkg, gain)
            HandLevel.Does.FOR_NOW -> {
                balance.undoHand(pkg)
                balance.setForNow(pkg, gain)
            }
            HandLevel.Does.BACK -> balance.undoHand(pkg)
            HandLevel.Does.LET_GO -> {
                balance.undoHand(pkg)
                balance.release(pkg)
            }
            HandLevel.Does.MUTE -> {
                balance.undoHand(pkg)
                cfg.mute(pkg)
            }
        }
        result.own?.let { cfg.setLevel(pkg, it) }
        if (balance.changed) saveBalance()
        applyVolumesFromConfig()
        saveHolds(now, force = false)
        showHandLevel()
    }

    /**
     * The panel's level button: [pkg] back to normal. Its own level to 100%, and how far under
     * the rest it is held back to where every app starts; held under something right now, it
     * goes there at once.
     */
    private fun levelResetByHand(pkg: String) {
        val cfg = Config.of(this)
        val now = SystemClock.elapsedRealtime()
        hands.forget(pkg)
        if (!heldUnder(pkg, now)) balance.release(pkg)
        balance.resetOffset(pkg)
        cfg.setLevel(pkg, 100)
        if (balance.changed) saveBalance()
        applyVolumesFromConfig()
        saveHolds(now, force = false)
        showHandLevel()
    }

    /** See [levelSetByHand]. Safe from any thread. */
    fun setLevelByHand(pkg: String, percent: Int, shown: Int? = null) {
        handler.post { live("level") { levelSetByHand(pkg, percent, shown) } }
    }

    /** See [levelResetByHand]. Safe from any thread. */
    fun resetLevelByHand(pkg: String) {
        handler.post { live("level") { levelResetByHand(pkg) } }
    }

    /**
     * One - / + tap of the notification for [pkg], from the level the notification shows for
     * it as this thread knows it: taps in quick succession each count, where a level read on
     * the way in could be the one from before the last tap; and a held level that has moved
     * a point or two since the notification last showed it doesn't turn a - into a +. Safe
     * from any thread.
     */
    fun stepLevelByHand(pkg: String, up: Boolean) {
        handler.post {
            live("level") {
                val cfg = Config.of(this)
                val held = (notifiedLevels[pkg] ?: balanceLevels[pkg])?.takeIf { pkg in balancing }
                val from = Levels.shown(cfg.level(pkg), held)
                val to = AppVolumes.stepPercent(from, up, cfg.maxPercent, cfg.volumeStep)
                if (to != from) levelSetByHand(pkg, to, from)
            }
        }
    }

    /**
     * The phone's media volume or its output may have changed: the track list on hand is from
     * before, one being read right now is too, and the next few are read close together.
     */
    private fun rowsOutdated() {
        rowsEpoch++
        rowsVolume = ROWS_STALE
        rowsHurryUntil = SystemClock.elapsedRealtime() + ROWS_YOUNG_MS
    }

    /**
     * Reads AudioFlinger's track list for each track's volume, on the dump thread like every
     * dump. [volume]: the phone's media volume right now.
     */
    private fun askRows(volume: Int) {
        if (rowsAsked) return
        rowsAsked = true
        rowsWanted = false
        val epoch = rowsEpoch
        val asked = SystemClock.elapsedRealtime()
        val own = Process.myPid()
        dumpHandler.post {
            var dump: AudioDump? = null
            if (!stopping) {
                log.guard("track volumes") {
                    dump = AudioDump.raw(this, AudioDump.AUDIO_FLINGER)
                        ?.let { AudioDump.parse(it, AudioDump.AUDIO_FLINGER) }?.takeIf { it.unparsed == null }
                }
            }
            handler.post {
                rowsAsked = false
                live("track volumes") {
                    val read = dump
                    when {
                        read == null -> {
                            // Couldn't be read: what was known stays (an app's own volume
                            // doesn't change with the phone's), and it's asked again after a
                            // while, a longer one each time.
                            rowsFailures++
                            val wait = ROWS_RETRY_MS shl (rowsFailures - 1).coerceAtMost(ROWS_RETRY_MAX_SHIFT)
                            rowsRetryAt = SystemClock.elapsedRealtime() + wait
                            if (rowsFailures == ROWS_UNREADABLE) log.add("balance", "can't read the track list for each app's volume; other apps can't be measured without it")
                        }
                        // The volume or the output changed while it was read: its volumes may
                        // be from before or after. The next step asks again.
                        epoch != rowsEpoch -> rowsFailures = 0
                        else -> {
                            rowsFailures = 0
                            takeRows(read.players, read.volumeHeld(own), volume, asked)
                        }
                    }
                }
            }
        }
    }

    /**
     * [players] as AudioFlinger printed them at [at] while the phone's media volume was
     * [volume], and the sessions whose volume another app's effect holds ([held]). A session
     * with several tracks goes by the one that plays loudest: that is the one its meter
     * mostly hears.
     */
    private fun takeRows(players: List<AudioDump.Player>, held: Set<Int>, volume: Int, at: Long) {
        rowsAt = at
        rowsVolume = volume
        volumeHeld = held
        trackRows = players.filter { it.sessionId > 0 && it.mixerDb != null }.groupBy { it.sessionId }
            .mapValues { (_, tracks) ->
                tracks.filter { it.state == "started" }.maxByOrNull { it.mixerDb ?: Float.NEGATIVE_INFINITY } ?: tracks.first()
            }
    }

    /** Why Music balance can't work right now, for the screens (see [balanceTrouble]). */
    private fun balanceTroubleNow(cfg: Config): String? {
        val chosen = cfg.balancing
        if (chosen.isEmpty()) return null
        if (!Config.canMeasure(this)) return "Music balance needs a permission: open Multi-App Audio to allow it."
        val deaf = meters.unmeasured(chosen)
        if (deaf.isNotEmpty()) return "Music balance can't measure ${MainStatus.join(deaf.map(labels::label).sorted())} right now."
        if (balanceStepping && rowsFailures >= ROWS_UNREADABLE) {
            return "Music balance can't read how loud other apps play on this phone right now, so nothing is held under them."
        }
        // The other app can't be measured: nothing is held under it, and the user should know why.
        val unheard = meters.unmeasured(primaryApps)
        if (unheard.isNotEmpty() && unheard.containsAll(primaryApps)) {
            return "Music balance can't measure ${MainStatus.join(unheard.map(labels::label).sorted())} right now, so nothing is held under it."
        }
        // More players at once than it has meters for: the ones left out may be the ones heard.
        val crowded = meters.crowdedOut()
        if (crowded.isNotEmpty()) {
            return "Music balance can't measure everything that plays right now (${MainStatus.join(crowded.map(labels::label).sorted())}): too many players at once."
        }
        return null
    }

    private fun balanceSummary(): List<String> {
        if (balancing.isEmpty()) return emptyList()
        val metered = meters.sessions().entries.sortedBy { it.key }.joinToString { "${it.value} on ${it.key}" }
        return balance.summary(SystemClock.elapsedRealtime()) +
            "measuring: ${metered.ifEmpty { "nothing" }}; track volumes known for ${trackRows.size} session(s)"
    }

    // ------------------------------------------------------------------ back to 100% on closing

    /**
     * The levels or the setting changed: which apps go back to 100% when they close (see
     * ClosedApps), and a regular look for the ones that have, for as long as there are any.
     * The first time, the levels are the saved ones: an app that isn't running by then has
     * closed since its level was set, so none of them counts as set just now.
     */
    private fun watchForClosing(cfg: Config, before: Map<String, Float>) {
        val added = cfg.resettable - resettable
        resettable = cfg.resettable
        // An app back at 100%, or left out, starts from nothing if it gets a level again.
        closedApps.keep(resettable)
        if (resettable.isEmpty()) {
            handler.removeCallbacks(closedLook)
            handler.removeCallbacks(closedLookAgain)
            handler.removeCallbacks(closedLookNow)
            playingResettable = emptySet()
        } else {
            var lookSoon = false
            if (levelsLoaded) {
                for (pkg in resettable) {
                    if (before[pkg] == volumes.targets[pkg]) continue
                    closedApps.levelSet(pkg)
                    lookSoon = true
                }
            }
            // An app that joins them (the setting went on, or it was ticked) may have closed already.
            if (lookSoon || levelsLoaded && added.isNotEmpty()) closedLookSoon()
            else if (!handler.hasCallbacks(closedLook)) handler.postDelayed(closedLook, CLOSED_FIRST_LOOK_MS)
        }
        levelsLoaded = true
    }

    /** Takes in which apps have a media session now; the ones that lost theirs may have closed. */
    private fun noteSessions() {
        val now = if (sessions.isRunning) sessions.packages() else emptySet()
        for (pkg in sessionApps - now) closedApps.sessionEnded(pkg)
        sessionApps = now
    }

    /** Something hints that an app may have closed, or should be seen running: look shortly, and once more. */
    private fun closedLookSoon() {
        if (resettable.isEmpty()) return
        closedLookEvery = CLOSED_LOOK_MIN_MS
        handler.removeCallbacks(closedLook)
        handler.removeCallbacks(closedLookAgain)
        handler.postDelayed(closedLook, CLOSED_LOOK_SOON_MS)
        // A process can outlive its last player or media session by a few seconds.
        handler.postDelayed(closedLookAgain, CLOSED_LOOK_AGAIN_MS)
    }

    /**
     * Reads which apps still run, on the dump thread like every dump, and puts the ones that
     * have closed back to 100%. AudioFlinger's dump has the running processes and, in the same
     * reading, the players, so an app that plays is never taken for a closed one.
     *
     * Nothing tells an app that another one has closed, and one that sits there without a
     * player or media session gives no hint when it goes. So the looks go on by themselves:
     * closely after the last hint, when an app is most likely to be closed, then less and less
     * often, up to [CLOSED_LOOK_MS]. The timers don't run while the phone sleeps. A [regular]
     * look sets the next one; a look in between leaves the next one where it is.
     */
    private fun lookForClosedApps(regular: Boolean) {
        if (resettable.isEmpty()) return
        if (regular || !handler.hasCallbacks(closedLook)) {
            handler.removeCallbacks(closedLook)
            handler.postDelayed(closedLook, closedLookEvery)
            closedLookEvery = (closedLookEvery * 2).coerceAtMost(CLOSED_LOOK_MS)
        }
        val own = Process.myPid()
        dumpHandler.post {
            if (stopping) return@post
            log.guard("closed apps") {
                var raw = AudioDump.raw(this, AudioDump.AUDIO_FLINGER) ?: return@guard
                // This process is in the list once it has used audio itself, which is how a
                // list is known to have been read right. It may not have yet: right after it
                // starts, or since the audio server last started. One call puts it there.
                if (AudioDump.clientsOf(raw)?.pids?.contains(own) == false) {
                    AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC)
                    raw = AudioDump.raw(this, AudioDump.AUDIO_FLINGER) ?: return@guard
                }
                val clients = AudioDump.clientsOf(raw)?.takeIf { own in it.pids } ?: return@guard
                val players = AudioDump.parse(raw, AudioDump.AUDIO_FLINGER).takeIf { it.unparsed == null }?.players
                handler.post { live("closed apps") { resetClosedApps(clients, players) } }
            }
        }
    }

    /** After a scan: notes which resettable apps play, and looks for closed ones when one stopped. */
    private fun watchPlayers(dump: AudioDump) {
        if (resettable.isEmpty()) return
        val playing = playingAmong(dump.players, resettable)
        val stopped = (playingResettable - playing).isNotEmpty()
        playingResettable = playing
        // An app playing from a process the last look didn't know: closed and opened again,
        // maybe. Looked at right away, so that its level goes back as it starts, not mid-song.
        val newProcess = dump.players.any { p ->
            p.state != "released" && uidPackages.get(p.uid).any { it in resettable && closedApps.isNewProcess(it, p.pid) }
        }
        if (newProcess && !handler.hasCallbacks(closedLookNow)) handler.post(closedLookNow)
        // Android 17's scan is AudioFlinger's dump: it says who runs in the same breath.
        val clients = dump.clients?.takeIf { Process.myPid() in it.pids }
        if (clients != null) resetClosedApps(clients, dump.players)
        if (stopped) closedLookSoon()
    }

    private fun playingAmong(players: List<AudioDump.Player>, apps: Set<String>): Set<String> {
        val playing = HashSet<String>()
        for (p in players) {
            if (p.state == "released") continue
            for (pkg in uidPackages.get(p.uid)) if (pkg in apps) playing += pkg
        }
        return playing
    }

    /**
     * [players] are the ones in the same reading as [clients], or null when that reading's
     * couldn't be read: then the last scan's stand in. Not both, though: a player that the last
     * scan saw and that is gone by now would pass a closed app off as one that plays unlisted.
     */
    private fun resetClosedApps(clients: AudioDump.Clients, players: List<AudioDump.Player>?) {
        val apps = resettable
        if (apps.isEmpty()) return
        val playing = playingAmong(players ?: lastDump?.players.orEmpty(), apps)
        noteSessions()
        val closed = closedApps.look(apps, ::uidOf, clients, playing, sessionApps.takeIf { sessions.isRunning })
        if (closed.isEmpty()) return
        val cfg = Config.of(this)
        var any = false
        for (pkg in closed.sorted()) {
            val was = cfg.level(pkg)
            if (cfg.setLevel(pkg, 100)) {
                any = true
                log.add("volume", "${labels.label(pkg)} has closed: back to 100% (was ${MixerNotification.percentText(was)})")
            }
        }
        if (any) applyVolumesFromConfig()
    }

    private fun uidOf(pkg: String): Int? = runCatching { packageManager.getPackageUid(pkg, 0) }.getOrNull()

    private fun syncVolumes(dump: AudioDump) {
        val now = SystemClock.elapsedRealtime()
        volumes.sync(dump.players, now, verify = now <= verifyUntil)
        handler.removeCallbacks(retryRescan)
        volumes.nextRetryAt()?.let { at ->
            handler.postDelayed(retryRescan, (at - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        }
    }

    /**
     * Publishes the playing apps for the notification and the panel: each with why its level
     * can't reach it, if it can't, and whether Android mutes it. [readMediaVolume]: look at the
     * phone's media volume again for the [silentOutput] warning (two calls into Android).
     */
    private fun publishApps(readMediaVolume: Boolean = true) {
        if (stopping) return
        val now = SystemClock.elapsedRealtime()
        val reasons = volumes.blockReasons()
        val muted = mutedByAndroid(now)
        val controllable = sessions.isRunning
        balanceTrouble = balanceTroubleNow(Config.of(this))
        val playingNow = activeApps.playingNow()
        pausedHere.entries.removeAll { (pkg, since) ->
            when {
                // Its media session is gone, and with it the way to play it again.
                !controllable || !sessions.has(pkg) -> true
                pkg !in playingNow -> false.also { since.stopped = true }
                // It plays again, or never stopped: an app may take a moment, not forever.
                else -> since.stopped || now - since.at >= PAUSED_HERE_GRACE_MS
            }
        }
        mixerApps = activeApps.list(now, pausedHere.keys, labels::label).map { app ->
            val reason = reasons[app.pkg]
            app.copy(
                blocked = reason != null, blockReason = reason, muted = app.muted || app.pkg in muted,
                controllable = controllable && sessions.has(app.pkg),
            )
        }
        if (readMediaVolume) {
            val silent = mixerApps.any { it.state == ActiveApps.State.PLAYING } &&
                (audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 || audioManager.isStreamMute(AudioManager.STREAM_MUSIC))
            if (silent != silentOutput) {
                silentOutput = silent
                log.add("volume", if (silent) "the phone's media volume is 0 on this output while apps are playing" else "the phone's media volume is back up")
                if (silent) symptomReport("the phone's media volume is 0")
            }
        }
        handler.removeCallbacks(expireApps)
        activeApps.nextExpiry()?.let { handler.postDelayed(expireApps, (it - now).coerceAtLeast(0)) }
        handler.removeCallbacks(notificationUpdate)
        handler.postDelayed(notificationUpdate, pacer.delayFor(now))
    }

    /**
     * The apps chosen to be muted that Android does mute (PLAY_AUDIO set to ignore), where the
     * dump doesn't say which players Android mutes: AudioFlinger's dump never does (Android 17),
     * nor AudioService's before Android 14 (see AppAudio.isMutedByAppOps). Read again every
     * minute, or when the choice changes, like [refusingPassThrough].
     */
    private fun mutedByAndroid(now: Long): Set<String> {
        val dumpTells = lastDump?.source == AudioDump.AUDIO_SERVICE && Build.VERSION.SDK_INT >= 34
        val chosen = if (dumpTells) emptySet() else Config.of(this).mutedPackages
        if (chosen != muting.keys || now - mutingAt > MUTED_REFRESH_MS) {
            muting = chosen.associateWith { AppOpModes.isIgnored(this, it, AppOpModes.PLAY_AUDIO) == true }
            mutingAt = now
        }
        return muting.filterValues { it }.keys
    }

    /**
     * Posts the notification if it changed, or once more if [confirm] (see NotificationPacer).
     * With the App volume notification switched off it's the plain helper one, which has no list
     * to go stale but still warns of a media volume at 0.
     */
    private fun postNotification(confirm: Boolean) {
        if (stopping) return
        val cfg = Config.of(this)
        val key: String
        val build: () -> Notification
        if (cfg.volumeNotification) {
            // A held app shows where it is held, not its own level: that is what its - / + move.
            val volumesNow = cfg.volumes +
                notifiedLevels.mapValues { (pkg, held) -> AppVolumes.percentToDb(Levels.shown(cfg.level(pkg), held)) }
            val maxPercent = cfg.maxPercent
            val hasDump = AudioDump.hasPermission(this)
            key = MixerNotification.key(mixerApps, volumesNow, hasDump, canReadPlayers, maxPercent, silentOutput, labels::label)
            build = { notification.build(mixerApps, volumesNow, hasDump, canReadPlayers, maxPercent, silentOutput) }
        } else {
            // No controls, but a silence nothing else would explain is still worth saying.
            val text = if (silentOutput) MixerNotification.SILENT_OUTPUT else helperText(cfg)
            key = "helper|$text"
            build = { notification.buildHelper(text) }
        }
        if (!pacer.shouldPost(key, confirm)) return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, build())
        val now = SystemClock.elapsedRealtime()
        handler.removeCallbacks(confirmNotification)
        pacer.posted(key, now, confirm)?.let { at -> handler.postDelayed(confirmNotification, at - now) }
    }

    /** What the plain helper notification says is running (see MixerNotification.helperText). */
    private fun helperText(cfg: Config): String {
        val access = Config.hasNotificationAccess(this)
        return MixerNotification.helperText(
            levels = cfg.hasLevels,
            car = cfg.aaProxy && cfg.passThroughPackages.isNotEmpty() || access && (cfg.aaGuard || cfg.pauseOnCarExit),
            calls = access && (cfg.pauseOnCall || cfg.resumeAfterCall),
        )
    }

    /**
     * Takes in what a scan read. A dump that lists players in a format this version can't read
     * ([AudioDump.unparsed]) counts as no dump: read as nothing playing, it would empty the list,
     * let go of every level and tell the car helper nothing plays. Either way the last good dump
     * stays in [lastDump], and the screens say the players can't be read.
     */
    private fun applyScan(capture: AudioDump.Capture, startedAt: Long) {
        val dump = capture.dump?.takeIf { it.unparsed == null }
        canReadPlayers = dump != null
        if (dump != null) lastDumpAt = startedAt
        lastDump = dump ?: lastDump
        if (dump == null) {
            if (!warnedNoDump) {
                warnedNoDump = true
                if (AudioDump.hasPermission(this)) {
                    log.add("volume", "can't read audio sessions (${capture.problem})")
                } else {
                    log.add("volume", "can't read audio sessions: grant DUMP once with: ${Adb.grantDump(this)}")
                }
            }
            publishApps()
            return
        }
        warnedNoDump = false
        log.guard("balance") { releaseIfDue() }
        syncVolumes(dump)
        checkProcesses(dump)
        watchPlayers(dump)
        // Whatever goes wrong in the balance, the list, the car helper and the screens still
        // get this scan.
        log.guard("balance") { meterPlayers(dump) }
        activeApps.update(dump.players, SystemClock.elapsedRealtime())
        updateProxy()
        publishApps()
    }

    /**
     * An effect is kept on a session without a player for as long as its app runs, so the app's
     * next sound has its level from the start (see AppVolumes). Which processes run comes from
     * AudioFlinger's dump: the scan's own on Android 17, so there every scan tells; otherwise
     * one more read now and then, on the dump thread like every dump. This process is always in
     * that list; a list without it was misread and is ignored.
     */
    private fun checkProcesses(dump: AudioDump) {
        val own = Process.myPid()
        if (dump.source == AudioDump.AUDIO_FLINGER) {
            dump.clientPids?.takeIf { own in it }?.let { volumes.processesSeen(it, SystemClock.elapsedRealtime()) }
            return
        }
        if (!volumes.processCheckDue(SystemClock.elapsedRealtime())) return
        dumpHandler.post {
            if (stopping) return@post
            log.guard("running apps") {
                val pids = AudioDump.raw(this, AudioDump.AUDIO_FLINGER)?.let(AudioDump::clientPidsOf)
                if (pids != null && own in pids) {
                    handler.post { live("running apps") { volumes.processesSeen(pids, SystemClock.elapsedRealtime()) } }
                }
            }
        }
    }

    /**
     * Calls. Pass-through apps never receive focus losses, so they'd keep playing through a call:
     * pause them and resume them afterwards (see PassThroughPauses).
     */
    private fun onAudioModeChanged(mode: Int) {
        if (mode == lastMode) return
        updateProxy()
        val callStarting = lastMode == AudioManager.MODE_NORMAL && mode != AudioManager.MODE_NORMAL
        val callEnded = lastMode != AudioManager.MODE_NORMAL && mode == AudioManager.MODE_NORMAL
        lastMode = mode
        if (callStarting) {
            log.add("call", "call/ringing started")
            pauses.callStarted(pauseSettings(Config.of(this)), car.isConnected)
        } else if (callEnded) {
            log.add("call", "call ended")
            val multiFocusOn = Settings.System.getInt(contentResolver, MULTI_FOCUS_SETTING, 0) == 1
            pauses.callEnded(pauseSettings(Config.of(this)), car.isConnected, multiFocusOn)
        }
    }

    @Volatile
    private var cachedSnapshot = Snapshot()

    /** Rebuilds what the UI reads next, so its first look after a change is current. Service thread only. */
    private fun refreshSnapshot() {
        cachedSnapshot = buildSnapshot()
    }

    /**
     * Called from the UI thread. Never blocks: returns the last snapshot and asks the service thread
     * (the only thread that touches the state) for a fresh one, ready for the next UI poll.
     */
    fun snapshot(): Snapshot {
        handler.post { cachedSnapshot = buildSnapshot() }
        return cachedSnapshot
    }

    private fun buildSnapshot(): Snapshot = Snapshot(
        dumpAvailable = canReadPlayers,
        multiFocusLive = lastDump?.multiAudioFocusEnabled,
        externalFocusPolicy = lastDump?.externalFocusPolicy,
        car = if (car.isRunning) car.description else "not watched",
        sessionsWatched = sessions.isRunning,
        sessions = sessions.summary().toList(),
        volumes = volumes.summary(),
        balance = balanceSummary(),
        guardFixes = guard.totalFixes,
        silentOutput = silentOutput,
        proxy = proxy.describe(),
        proxyRefused = proxyRefused,
        scan = (lastDump?.let { "${it.source}, ${AudioDump.lastCaptureMs} ms" } ?: "none yet") + when {
            scans.isRunning && awaitedScan == 0 -> ", the last one hasn't come back"
            scans.isSlowedDown -> ", slowed down while playback keeps changing"
            else -> ""
        },
    )

    private fun startInForeground() {
        notification.createChannel()
        val cfg = Config.of(this)
        val first = if (cfg.volumeNotification) {
            notification.build(emptyList(), cfg.volumes, AudioDump.hasPermission(this), readable = true, cfg.maxPercent)
        } else {
            notification.buildHelper(helperText(cfg))
        }
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, first)
        }
    }

    companion object {
        const val MULTI_FOCUS_SETTING = "multi_audio_focus_enabled"

        /** AudioManager.VOLUME_CHANGED_ACTION: sent by the system on every stream volume change. */
        private const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"

        /** AudioManager.STREAM_DEVICES_CHANGED_ACTION (hidden, protected): a stream moved to other outputs. */
        private const val STREAM_DEVICES_CHANGED = "android.media.STREAM_DEVICES_CHANGED_ACTION"

        /** AudioManager.EXTRA_VOLUME_STREAM_TYPE (hidden): which stream it was. */
        private const val EXTRA_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"

        /** AudioManager.EXTRA_VOLUME_STREAM_TYPE_ALIAS (hidden): the stream whose volume the changed one shares. */
        private const val EXTRA_STREAM_TYPE_ALIAS = "android.media.EXTRA_VOLUME_STREAM_TYPE_ALIAS"
        private const val NOTIFICATION_ID = 1

        /** Scans after a media player started or stopped while a level is set: now, then as the next player appears. */
        private val PLAYBACK_SCANS_MS = longArrayOf(0, 120, 400, 1_200)

        /** Scans after a playback change when only the list of playing apps needs refreshing. */
        private val LIST_SCANS_MS = longArrayOf(250)

        /** One look right away, for a player that may need a level and comes alone. */
        private val FIRST_LOOK_MS = longArrayOf(0)

        /** Scans while an adjusted app's media session is loading or changing track. */
        private val SESSION_SCANS_MS = longArrayOf(0, 120, 300, 550, 900, 1_400, 2_000, 3_000)

        /** Scans after the outputs changed: the session moves to its new output within a moment. */
        private val OUTPUT_SCANS_MS = longArrayOf(150, 700, 2_000)
        private const val FOLLOW_UP_SCAN_MS = 400L

        /**
         * Music balance: how often it steps (sooner while an app is on its way down, so that it
         * goes in small steps), and how often it reads each track's volume again.
         */
        private const val BALANCE_STEP_MS = 200L
        private const val BALANCE_HURRY_MS = 50L
        private const val ROWS_REFRESH_MS = 15_000L

        /** How often it steps while nothing it measures gives sound and nothing is held, or the phone's volume is at nothing. */
        private const val BALANCE_IDLE_MS = 1_000L

        /** A session this new may yet give sound: its track's line is asked for, and the steps come close together. */
        private const val NEW_SESSION_MS = 600L

        /** After this many failed steps in a row the balance lets everything go and rests this long (see giveUpBalance). */
        private const val STEP_FAILURES = 10
        private const val BALANCE_FAILED_MS = 60_000L

        /** No media volume: the track list on hand is from another volume, or there is none. */
        private const val ROWS_STALE = -1

        /**
         * How long a new session's reading waits for its track's line, how often the list is
         * read again meanwhile, and how long a failed reading of the list waits for the next.
         */
        private const val ROWS_WAIT_MS = 3_000L
        private const val ROWS_MISSING_MS = 120L

        /** A line read sooner than this after its session got its meter isn't gone by (see balanceStepNow). */
        private const val ROWS_SETTLE_MS = 150L
        private const val ROWS_RETRY_MS = 3_000L
        private const val ROWS_RETRY_MAX_SHIFT = 5 // tops out at a minute and a half

        /** After this many failed readings in a row the screens say that the list can't be read. */
        private const val ROWS_UNREADABLE = 3

        /** A player's first seconds, in which the list is read again this often (see balanceStepNow). */
        private const val ROWS_YOUNG_MS = 6_000L
        private const val ROWS_YOUNG_REFRESH_MS = 1_000L

        /** Louder than this before the phone's volume, a primary app's reading is a mistake. */
        private const val IMPOSSIBLE_DB = 3f

        /** A measured session that gave no sound for this long counts as silent (see silentSessions). */
        private const val SILENT_AFTER_MS = 3_000L

        /** How far a held app has to move, and how long apart, to be saved again. */
        private const val HOLD_SAVE_DB = 1f
        private const val HOLD_SAVE_MS = 5_000L

        /**
         * While anything is held, that is written down again this often, and a helper that
         * starts takes what was written within [HELD_FRESH_MS] as still held.
         */
        private const val HELD_KEEP_MS = 20_000L
        private const val HELD_FRESH_MS = 60_000L

        /** Where TrackMemory is kept: see res/xml/data_extraction_rules.xml, which leaves it out of backups. */
        private const val TRACKS_FILE = "tracks"
        private const val TRACKS_KEY = "loudness"

        /** How far a held level has to move before the notification shows it anew, in percent; and how long it has to stand still to be shown exactly. */
        private const val NOTIFY_PERCENT = 3
        private const val NOTIFY_SETTLE_MS = 2_000L

        /** How far a held level has to move before the sliders show it anew, in percent. */
        private const val SHOW_PERCENT = 2

        /** How long after its last sound another app that plays still counts as heard: a pause between sentences isn't silence (see [primarySounds]). */
        private const val PRIMARY_JUST_MS = 3_000L

        /** Levels set for one app no further apart than this are one gesture (see levelSetByHand). */
        private const val GESTURE_MS = 1_500L

        /** App audio that isn't primary audio: prompts over what plays, and games (see meterPlayers). */
        private val NOT_PRIMARY_USAGES = setOf("USAGE_GAME", "USAGE_ASSISTANCE_NAVIGATION_GUIDANCE", "USAGE_ASSISTANT")
        private const val BALANCE_LOG_TAG = "MAABalance"
        private const val BALANCE_LOG_MS = 1_000L

        /** How long after an offset last changed it is written to the helper's log. */
        private const val BALANCE_SETTLED_MS = 1_500L

        /** How long an app has to stop playing after the panel's button paused it, before it's taken to play on. */
        private const val PAUSED_HERE_GRACE_MS = 5_000L

        /**
         * Looking for closed apps: after the helper starts or the setting goes on, then by itself
         * every [CLOSED_LOOK_MIN_MS], doubling up to [CLOSED_LOOK_MS] until the next hint.
         */
        private const val CLOSED_FIRST_LOOK_MS = 3_000L
        private const val CLOSED_LOOK_MIN_MS = 15_000L
        private const val CLOSED_LOOK_MS = 5 * 60_000L

        /** After a hint (a player or media session gone, a level set on an app not seen running). */
        private const val CLOSED_LOOK_SOON_MS = 1_500L
        private const val CLOSED_LOOK_AGAIN_MS = 8_000L
        private const val VERIFY_WINDOW_MS = 3_000L

        /**
         * How long a dump may take before it's given up on: they take 13-60 ms on the razr fold
         * 2026, so this is far past any healthy one.
         */
        private const val SCAN_TIMEOUT_MS = 5_000L

        /** Scans after Android Auto connects or disconnects, to see who holds focus as it settles. */
        private val CAR_SCANS_MS = longArrayOf(0, 600, 1_800, 4_000)

        /** How old a dump may be for its focus stack to count. */
        private const val FOCUS_FRESH_MS = 12_000L

        /** How often to look at the focus stack while a paused app keeps the car from the helper. */
        private const val FOCUS_POLL_MS = 4_000L
        private const val REFUSING_REFRESH_MS = 60_000L
        private const val MUTED_REFRESH_MS = 60_000L

        /** Kinds of automatic report, each with its own few kept (see ProblemReport.saveAutomatic). */
        private const val REPORT_CAR = ProblemReport.TRIGGER_CAR
        private const val REPORT_BLUETOOTH = ProblemReport.TRIGGER_BLUETOOTH

        /** After Android Auto connects: once settled, and once something has probably started playing. */
        private val AUTO_REPORT_DELAYS_MS = longArrayOf(20_000, 75_000)
        private val BLUETOOTH_REPORT_DELAYS_MS = longArrayOf(20_000)

        /** After a sign the car went quiet: long enough to show what came of it. */
        private val SYMPTOM_REPORT_DELAYS_MS = longArrayOf(5_000)
        private const val AUTO_REPORT_GAP_MS = 10_000L

        private const val DAY_MS = 24 * 60 * 60_000L

        /** Automatic reports older than this are deleted when the helper starts. */
        private const val AUTO_REPORT_MAX_AGE_MS = 14 * DAY_MS
        private val BLUETOOTH_OUTPUTS = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST,
            AudioDeviceInfo.TYPE_HEARING_AID,
        )
        /** How often [periodicCheck] runs. */
        private const val PERIODIC_MS = 30_000L

        /** It scans while something plays or played this recently, and otherwise once every [IDLE_CHECK_MS]. */
        private const val RECENT_PLAYBACK_MS = 60_000L
        private const val IDLE_CHECK_MS = 5 * 60_000L

        /**
         * AppOpsManager.OPSTR_CONTROL_AUDIO (hidden): allowed while Android counts the app as in
         * use, which its audio hardening asks of a focus request (HardeningEnforcer).
         */
        private const val OP_CONTROL_AUDIO = "android:control_audio"
        private const val REFUSED_IN_BACKGROUND =
            "Android refused it: the helper was started in the background. Open the app once, then pause and play"
        private const val REFUSED = "Android refused its request for audio focus"

        val log = EventLog()

        @Volatile
        var instance: AudioControlService? = null
            private set

        /** While the App volume panel is open the service runs regardless of settings. */
        @Volatile
        var panelOpen = false

        /**
         * Starts the service if some feature needs it, stops it otherwise. Safe to call anytime.
         * [background]: started without the app on screen ("after a restart", "after an
         * update"); whether that worked is kept in Config.startFailure for the main screen.
         */
        fun refresh(context: Context, background: String? = null) {
            restoreTile(context)
            val intent = Intent(context, AudioControlService::class.java)
            val cfg = Config.of(context)
            try {
                if (cfg.needsService(context) || panelOpen) {
                    context.startForegroundService(intent)
                } else {
                    context.stopService(intent)
                }
                // A start from the background that worked, or wasn't needed, clears an old failure.
                if (background != null && cfg.startFailure != null) cfg.startFailure = null
            } catch (t: Throwable) {
                // e.g. ForegroundServiceStartNotAllowedException when the app's battery use is
                // restricted. Opening the app starts it again, which would hide this, so it's kept.
                log.add("service", "couldn't start ${background ?: "now"}: ${t.javaClass.simpleName}")
                if (background != null) {
                    val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
                    cfg.startFailure = "The helper couldn't start $background ($time, ${t.javaClass.simpleName})"
                }
            }
        }

        /** Notification access may have been granted or taken away (see MediaListener). Safe from any thread. */
        fun accessChanged(context: Context) {
            instance?.requestReconcile() ?: refresh(context)
        }

        /**
         * The 0.6.0-rc3 test build switched the Quick Settings tile's component off on Motorola
         * phones. That setting outlives an update, so switch it back on wherever it's found.
         */
        private fun restoreTile(context: Context) {
            runCatching {
                val tile = ComponentName(context, MixerTileService::class.java)
                val pm = context.packageManager
                if (pm.getComponentEnabledSetting(tile) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                    pm.setComponentEnabledSetting(tile, PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP)
                }
            }
        }

        /** Call after changing a saved volume: applies it immediately. */
        fun volumesChanged(context: Context) {
            instance?.applyVolumesNow() ?: refresh(context)
        }

        /** The level [pkg] plays at, in percent: where Music balance holds it, or its own. */
        fun shownLevel(cfg: Config, pkg: String): Int =
            Levels.shown(cfg.level(pkg), if (pkg in cfg.balancing) instance?.balanceLevels?.get(pkg) else null)

        /**
         * The panel's level button: [pkg] back to normal (see [levelResetByHand] for a
         * background app). Returns whether that changed anything.
         */
        fun resetLevelByHand(context: Context, pkg: String): Boolean {
            val cfg = Config.of(context)
            val service = instance
            if (service == null || pkg !in cfg.balancing) {
                if (!cfg.setLevel(pkg, 100)) return false
                volumesChanged(context)
                return true
            }
            // Nothing to put back: at 100%, not held, and as far under the rest as any app.
            val held = service.balanceLevels[pkg] != null
            val moved = cfg.balanceOffsets[pkg]?.let { abs(it - MusicBalance.DEFAULT_OFFSET_DB) > 0.05f } == true
            if (!held && !moved && cfg.level(pkg) == 100) return false
            service.resetLevelByHand(pkg)
            return true
        }

        /**
         * An App volume control set [pkg] to [percent], from the level it showed ([shown]: the
         * control's own idea of it, where it has one). A background app's level goes through
         * the helper, which knows whether it is held under something right now (see
         * [levelSetByHand]); any other is saved as it always was. Returns whether that
         * changed anything.
         */
        fun setLevelByHand(context: Context, pkg: String, percent: Int, shown: Int? = null): Boolean {
            val cfg = Config.of(context)
            val service = instance
            if (service == null || pkg !in cfg.balancing) {
                if (!cfg.setLevel(pkg, percent)) return false
                volumesChanged(context)
                return true
            }
            if (percent.coerceIn(0, cfg.maxPercent) == (shown ?: shownLevel(cfg, pkg))) return false
            service.setLevelByHand(pkg, percent.coerceIn(0, cfg.maxPercent), shown)
            return true
        }

        /** One - / + tap of the notification for [pkg], of the step in Settings, from the level it plays at. */
        fun stepLevelByHand(context: Context, pkg: String, up: Boolean) {
            val cfg = Config.of(context)
            val service = instance
            if (service == null || pkg !in cfg.balancing) {
                if (cfg.stepLevel(pkg, up)) volumesChanged(context)
            } else {
                service.stepLevelByHand(pkg, up)
            }
        }
    }
}
