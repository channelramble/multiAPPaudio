package io.github.channelramble.multiappaudio.core

/**
 * The Music balance simulation's stand-in for the phone: what plays when ([Scenario]), and the
 * helper's part of it ([SimDriver]), which steps a balance engine the way AudioControlService
 * steps MusicBalance (meterPlayers, balanceStepNow, trackChanged, stopBalance) and writes down
 * what the engine made of it ([Recording]).
 */

/** What the driver needs of an engine: MusicBalance's own calls, so that another build of the engine can be put through the same. */
internal interface BalanceEngine {
    fun step(now: Long, background: Map<String, MusicBalance.Sound>, primaryDb: Float?): Map<String, Float?>
    fun trackChanged(pkg: String, key: String?, known: Float?, lengthMs: Long?): MusicBalance.Learned?
    fun trackSoFar(pkg: String): MusicBalance.Learned?
    fun primaryStarted(resumed: Boolean)
    fun prime(pkgs: Collection<String>)
    fun releaseAll()
    fun setByHand(pkg: String, gainDb: Float)
    fun held(pkg: String): Float?
    val busy: Boolean
    val hurry: Boolean

    /** For a look inside: how loud the engine takes the primary audio and [pkg]'s track to be right now. */
    fun estimates(pkg: String, now: Long): Pair<Float?, Float?>
}

/** The engine as the app ships it. */
internal class RealEngine(private val balance: MusicBalance = MusicBalance()) : BalanceEngine {
    override fun step(now: Long, background: Map<String, MusicBalance.Sound>, primaryDb: Float?) = balance.step(now, background, primaryDb)
    override fun trackChanged(pkg: String, key: String?, known: Float?, lengthMs: Long?) = balance.trackChanged(pkg, key, known, lengthMs)
    override fun trackSoFar(pkg: String) = balance.trackSoFar(pkg)
    override fun primaryStarted(resumed: Boolean) = balance.primaryStarted(resumed)
    override fun prime(pkgs: Collection<String>) = balance.prime(pkgs)
    override fun releaseAll() = balance.releaseAll()
    override fun setByHand(pkg: String, gainDb: Float) = balance.setByHand(pkg, gainDb)
    override fun held(pkg: String) = balance.held(pkg)
    override val busy: Boolean get() = balance.busy
    override val hurry: Boolean get() = balance.hurry

    /** Read off its report lines (see MusicBalance.summary), to a tenth of a dB. */
    override fun estimates(pkg: String, now: Long): Pair<Float?, Float?> {
        val lines = balance.summary(now)
        fun loudness(line: String?) = line?.substringAfter("loudness ", "")?.substringBefore(" dB")?.replace(',', '.')?.toFloatOrNull()
        return loudness(lines.lastOrNull()) to loudness(lines.firstOrNull { it.startsWith("$pkg: ") })
    }
}

/** A stretch of a scenario that is scored on its own, such as a song's second hearing. */
internal class Span(val name: String, val fromMs: Long, val toMs: Long)

/**
 * The app whose sound is the primary audio: a video player. It is started and stopped as the
 * user would (a scan sees that a moment later), and plays clips one after another from where
 * it is ([at]).
 */
internal class VideoPlayer(val session: Int, val passing: Boolean = false) {
    class Run(val startMs: Long, var stopMs: Long = Long.MAX_VALUE)
    class Segment(val fromMs: Long, val clip: Clip) {
        val toMs: Long get() = fromMs + clip.ms
    }

    val runs = ArrayList<Run>()
    val segments = ArrayList<Segment>()
    var at = 0L
        private set
    private var open: Run? = null

    lateinit var power: FloatArray
    lateinit var meter: SimMeter

    /** The player starts at [atMs]; its first sound comes [soundAfterMs] later. */
    fun start(atMs: Long, soundAfterMs: Long = 0): VideoPlayer {
        check(open == null && atMs >= at) { "player $session: started twice, or back in time" }
        open = Run(atMs).also(runs::add)
        at = atMs + soundAfterMs
        return this
    }

    fun play(clip: Clip): VideoPlayer {
        check(open != null) { "player $session isn't started" }
        segments += Segment(at, clip)
        at += clip.ms
        return this
    }

    /** It plays on and nothing comes out of it. */
    fun silence(ms: Long): VideoPlayer {
        at += ms
        return this
    }

    fun stop(): VideoPlayer {
        checkNotNull(open) { "player $session isn't started" }.stopMs = at
        open = null
        return this
    }

    fun playing(now: Long): Boolean = runs.any { now >= it.startMs && now < it.stopMs }
}

/**
 * A background app: a music player. [ownDb] is its own level, the one it plays at alone.
 * [named]: its media session says which track plays (the balance is told at each track's
 * start); [lengths]: and how long it is.
 */
internal class MusicApp(val pkg: String, val ownDb: Float = 0f, val named: Boolean = true, val lengths: Boolean = true) {
    class Run(val startMs: Long, var stopMs: Long = Long.MAX_VALUE)
    class Play(val fromMs: Long, val song: Song, val songFromMs: Long, val ms: Long, val told: Boolean) {
        val toMs: Long get() = fromMs + ms
    }

    val runs = ArrayList<Run>()
    val plays = ArrayList<Play>()

    /** When the user set its level while it was held, and to what gain. */
    val hands = ArrayList<Pair<Long, Float>>()
    var at = 0L
        private set
    private var open: Run? = null

    lateinit var power: FloatArray
    lateinit var meter: SimMeter

    /** At [atMs] the user moves its slider to [gainDb] (it is held then: see HandLevel). */
    fun hand(atMs: Long, gainDb: Float): MusicApp {
        hands += atMs to gainDb
        return this
    }

    fun start(atMs: Long): MusicApp {
        check(open == null && atMs >= at) { "$pkg: started twice, or back in time" }
        open = Run(atMs).also(runs::add)
        at = atMs
        return this
    }

    /** [ms] of [song] from [fromMs] into it. A song other than the one before is a new track, and said to be one. */
    fun play(song: Song, fromMs: Long = 0, ms: Long = song.ms - fromMs): MusicApp {
        check(open != null) { "$pkg isn't started" }
        val told = plays.lastOrNull()?.song?.name != song.name
        plays += Play(at, song, fromMs, ms.coerceAtMost(song.ms - fromMs), told)
        at += plays.last().ms
        return this
    }

    /** Silence between two tracks: the player plays on. */
    fun gap(ms: Long): MusicApp {
        at += ms
        return this
    }

    fun stop(): MusicApp {
        checkNotNull(open) { "$pkg isn't started" }.stopMs = at
        open = null
        return this
    }

    fun playing(now: Long): Boolean = runs.any { now >= it.startMs && now < it.stopMs }
}

/** What plays when: the players, the stretches to score, and where it ends. */
internal class Scenario(val id: String, val title: String) {
    /** How far under the primary audio each app is held, where that was settled before the scenario begins (see MusicBalance's offsets). */
    val offsets = HashMap<String, Float>()

    /** The tracks that were heard before the scenario begins, by name, and how loud their loud parts were found to be. */
    val known = HashMap<String, Float>()
    val videos = ArrayList<VideoPlayer>()
    val apps = ArrayList<MusicApp>()
    val spans = ArrayList<Span>()

    /** What is true in it for each app, once worked out (see SimTruth). */
    val truths = HashMap<String, SimTruth>()
    var ms = 0L
        private set
    val frames: Int get() = (ms / FRAME_MS).toInt()

    fun video(session: Int = videos.size + 1, passing: Boolean = false): VideoPlayer = VideoPlayer(session, passing).also(videos::add)

    fun music(pkg: String = "music", ownDb: Float = 0f, named: Boolean = true, lengths: Boolean = true): MusicApp =
        MusicApp(pkg, ownDb, named, lengths).also(apps::add)

    fun span(name: String, fromMs: Long, toMs: Long) {
        spans += Span(name, fromMs, toMs)
    }

    /** Everything is said: players still playing play to the end, [tailMs] after the last sound. */
    fun end(tailMs: Long = 0): Scenario {
        ms = maxOf(videos.maxOfOrNull { it.at } ?: 0L, apps.maxOfOrNull { it.at } ?: 0L) + tailMs
        val n = frames
        for (video in videos) {
            video.runs.filter { it.stopMs == Long.MAX_VALUE }.forEach { it.stopMs = ms }
            video.power = FloatArray(n)
            for (segment in video.segments) lay(video.power, segment.clip.power, 0, segment.fromMs, segment.clip.ms)
            video.meter = SimMeter(video.power)
        }
        for (app in apps) {
            app.runs.filter { it.stopMs == Long.MAX_VALUE }.forEach { it.stopMs = ms }
            app.power = FloatArray(n)
            for (play in app.plays) lay(app.power, play.song.clip.power, play.songFromMs, play.fromMs, play.ms)
            app.meter = SimMeter(app.power)
        }
        return this
    }

    private fun lay(line: FloatArray, clip: FloatArray, clipFromMs: Long, atMs: Long, ms: Long) {
        val from = (clipFromMs / FRAME_MS).toInt()
        val at = (atMs / FRAME_MS).toInt()
        for (i in 0 until (ms / FRAME_MS).toInt()) {
            if (at + i >= line.size || from + i >= clip.size) break
            line[at + i] = clip[from + i]
        }
    }
}

/** How the helper goes about it: the timings that aren't the engine's. */
internal class SimOptions(
    /** A step every this long, and this long while the engine hurries or the primary audio has no reading yet. */
    val stepMs: Long = 200,
    val hurryMs: Long = 50,
    /** A player that starts or stops is seen this long after (the playback callback, then a dump). */
    val scanMs: Long = 100,
    /** A primary app's readings count from this long after its meter went on (its track's line has to be read first). */
    val primaryFirstMs: Long = 200,
    /** A background app's, from this long after. */
    val backgroundFirstMs: Long = 100,
    /** The music app names its track this long after the track's first sound. */
    val trackLagMs: Long = 0,
    /** The meters' window, in 20 ms (see SimMeter.read). */
    val meterFrames: Int = METER_FRAMES,
    /** Whether each step's view of the engine's own estimates is written down (slower). */
    val trace: Boolean = false,
)

/** One step as the helper made it. */
internal class StepRecord(
    val at: Long, val primary: Float?, val heard: Map<String, Float?>, val gains: Map<String, Float?>, val hurry: Boolean,
    val primaryEstimate: Float?, val loudEstimate: Map<String, Float?>,
)

/** What came of a run: the gain each app's sound was played at in every 20 ms, and every step. */
internal class Recording(val scenario: Scenario, val options: SimOptions) {
    val gain = HashMap<String, FloatArray>()
    val steps = ArrayList<StepRecord>()

    /** Steps at which the engine put an app above its own level, and the most it was above. */
    var aboveOwn = 0
    var aboveOwnDb = 0f

    /** What was remembered of the tracks by the end. */
    var remembered = ""
}

/** The helper's part: AudioControlService's handling of Music balance, with the phone left out. */
internal class SimDriver(
    private val scenario: Scenario, private val engine: BalanceEngine, private val options: SimOptions = SimOptions(),
    private val memory: TrackMemory = TrackMemory(),
) {
    private val balancing = scenario.apps.map { it.pkg }.toSet()
    private val recording = Recording(scenario, options)

    // As of the last scan (see AudioControlService.meterPlayers).
    private var playingBackground: Set<String> = emptySet()
    private var primarySessions: Set<Int> = emptySet()
    private val silentSessions = HashSet<Int>()
    private val primaryHeardAt = HashMap<Int, Long>()

    /** AudioControlService.heardSessions: the primary sessions heard within the hold, paused ones too. */
    private val heardSessions = HashMap<Int, Long>()

    /** When each metered session got its meter. */
    private val backgroundSince = HashMap<String, Long>()
    private val primarySince = HashMap<Int, Long>()

    private var stepping = false
    private var stepAt = NEVER
    private var releaseAt = NEVER
    private var filled = 0

    private class Event(val at: Long, val order: Int, val run: () -> Unit)

    fun run(): Recording {
        for (app in scenario.apps) recording.gain[app.pkg] = FloatArray(scenario.frames) { app.ownDb }
        for ((name, loud) in scenario.known) memory.remember(name, loud, whole = true)
        val events = ArrayList<Event>()
        for (video in scenario.videos) for (run in video.runs) {
            events += Event(run.startMs + options.scanMs, 0) { scan(run.startMs + options.scanMs) }
            if (run.stopMs < scenario.ms) events += Event(run.stopMs + options.scanMs, 0) { scan(run.stopMs + options.scanMs) }
        }
        for (app in scenario.apps) {
            for (run in app.runs) {
                events += Event(run.startMs + options.scanMs, 0) { scan(run.startMs + options.scanMs) }
                if (run.stopMs < scenario.ms) events += Event(run.stopMs + options.scanMs, 0) { scan(run.stopMs + options.scanMs) }
            }
            for ((at, gain) in app.hands) events += Event(at, 2) { engine.setByHand(app.pkg, gain) }
            if (app.named) for (play in app.plays) if (play.told) {
                val at = (play.fromMs + options.trackLagMs).coerceAtLeast(0)
                events += Event(at, 1) { trackChanged(app, play.song) }
            }
        }
        events.sortWith(compareBy<Event> { it.at }.thenBy { it.order })
        var next = 0
        while (true) {
            val eventAt = if (next < events.size) events[next].at else NEVER
            // What is due first; of two things due at once, the scan (it is what starts the stepping), then the timer.
            val now = minOf(eventAt, releaseAt, stepAt)
            if (now >= scenario.ms) break
            fill(now)
            when (now) {
                eventAt -> events[next++].run()
                releaseAt -> release()
                else -> step(now)
            }
            hold()
        }
        fill(scenario.ms)
        recording.remembered = memory.saved()
        return recording
    }

    /** The gain every app is played at from now until something changes it. */
    private val current = HashMap<String, Float>()

    private fun hold() {
        for (app in scenario.apps) current[app.pkg] = engine.held(app.pkg) ?: app.ownDb
    }

    private fun fill(until: Long) {
        val to = ((until + FRAME_MS - 1) / FRAME_MS).toInt().coerceAtMost(scenario.frames)
        for (app in scenario.apps) {
            val gain = current[app.pkg] ?: app.ownDb
            val line = recording.gain.getValue(app.pkg)
            for (i in filled until to) line[i] = gain
        }
        filled = maxOf(filled, to)
    }

    /** AudioControlService.meterPlayers. */
    private fun scan(now: Long) {
        val background = scenario.apps.filter { it.playing(now) }.map { it.pkg }.toSet()
        val sessions = scenario.videos.filter { it.playing(now) }.map { it.session }.toSet()
        val starting = sessions - primarySessions
        if (starting.isNotEmpty()) {
            heardSessions.entries.removeAll { now - it.value !in 0 until MusicBalance.HOLD_MS }
            engine.primaryStarted(resumed = starting.all { it in heardSessions })
        }
        silentSessions.retainAll(sessions)
        primaryHeardAt.keys.retainAll(sessions)
        val before = playingBackground
        playingBackground = background
        primarySessions = sessions
        if (sessions.any { it !in silentSessions }) engine.prime(balancing - background + (background - before))
        when {
            background.isEmpty() -> {
                stopBalance()
                // Nothing plays at all: what is held stays so for a while, and is let go then.
                if (sessions.isEmpty() && engine.busy) {
                    if (releaseAt == NEVER) releaseAt = now + MusicBalance.HOLD_MS
                } else {
                    releaseAt = NEVER
                }
            }
            sessions.isNotEmpty() || engine.busy -> {
                releaseAt = NEVER
                backgroundSince.keys.retainAll(background)
                primarySince.keys.retainAll(sessions)
                for (pkg in background) backgroundSince.getOrPut(pkg) { now }
                for (session in sessions) primarySince.getOrPut(session) { now }
                if (!stepping) {
                    stepping = true
                    stepAt = now
                }
            }
            else -> {
                releaseAt = NEVER
                stopBalance()
            }
        }
    }

    /** AudioControlService.balanceRelease: nothing has played for a while. */
    private fun release() {
        releaseAt = NEVER
        if (!stepping && primarySessions.isEmpty() && engine.busy) engine.releaseAll()
    }

    /** AudioControlService.stopBalance. */
    private fun stopBalance() {
        if (!stepping && backgroundSince.isEmpty() && primarySince.isEmpty()) return
        stepping = false
        stepAt = NEVER
        backgroundSince.clear()
        primarySince.clear()
        for (pkg in balancing) engine.trackSoFar(pkg)?.let { memory.remember(it.key, it.loudDb, it.whole) }
    }

    /** AudioControlService.trackChanged. */
    private fun trackChanged(app: MusicApp, song: Song) {
        engine.trackChanged(app.pkg, song.name, memory.known(song.name), song.ms.takeIf { app.lengths })
            ?.let { memory.remember(it.key, it.loudDb, it.whole) }
    }

    /** AudioControlService.balanceStepNow. */
    private fun step(now: Long) {
        val youngest = maxOf(backgroundSince.values.maxOrNull() ?: 0L, primarySince.values.maxOrNull() ?: 0L)
        val background = HashMap<String, MusicBalance.Sound>()
        val heard = HashMap<String, Float?>()
        for (app in scenario.apps) {
            if (app.pkg !in playingBackground) continue
            val since = backgroundSince[app.pkg]
            // Its reading waits for its track's line: until then it isn't measured, which says nothing.
            val counts = since != null && now - since >= options.backgroundFirstMs
            val level = if (counts) app.meter.read(now, since!!, options.meterFrames) else null
            heard[app.pkg] = level
            background[app.pkg] = MusicBalance.Sound(level, app.ownDb, measured = counts)
        }
        var primary: Float? = null
        for (video in scenario.videos) {
            val since = primarySince[video.session] ?: continue
            val made = video.meter.read(now, since, options.meterFrames)?.takeIf { now - since >= options.primaryFirstMs }
            primary = MusicBalance.sum(primary, made)
            if (made != null && made > MusicBalance.PRIMARY_GATE_DB) {
                primaryHeardAt[video.session] = now
                heardSessions[video.session] = now
                silentSessions -= video.session
            }
            if (now - maxOf(since, primaryHeardAt[video.session] ?: 0L) >= SILENT_AFTER_MS) silentSessions += video.session
        }
        val gains = engine.step(now, background, primary)
        for (app in scenario.apps) {
            val gain = gains[app.pkg] ?: continue
            if (gain > app.ownDb + 1e-4f) {
                recording.aboveOwn++
                recording.aboveOwnDb = maxOf(recording.aboveOwnDb, gain - app.ownDb)
            }
        }
        val estimates = if (options.trace) scenario.apps.associate { it.pkg to engine.estimates(it.pkg, now) } else emptyMap()
        recording.steps += StepRecord(
            now, primary, heard, gains, engine.hurry, estimates.values.firstOrNull()?.first, estimates.mapValues { it.value.second },
        )
        if (primarySessions.isEmpty() && !engine.busy) stopBalance()
        // Another app has just started and how loud it is isn't on hand yet: the next look comes soon.
        val waiting = primarySessions.isNotEmpty() && primary == null && now - youngest < ROWS_WAIT_MS
        if (stepping) stepAt = now + if (engine.hurry || waiting) options.hurryMs else options.stepMs
    }

    private companion object {
        const val NEVER = Long.MAX_VALUE

        // AudioControlService's own.
        const val ROWS_WAIT_MS = 3_000L
        const val SILENT_AFTER_MS = 3_000L
    }
}
