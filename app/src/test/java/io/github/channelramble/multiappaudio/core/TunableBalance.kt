package io.github.channelramble.multiappaudio.core

import kotlin.math.abs
import kotlin.math.exp

/**
 * The numbers MusicBalance goes by, to be changed one at a time in the simulation
 * ([MusicBalanceSimTest]). As they are here they are the engine's as it was when the simulation
 * was written (0.7.0-rc6), whatever MusicBalance's own have become since: the "before" of every
 * before and after ([now] is the "after"). See MusicBalance's companion for what each one means.
 */
internal class Tuning(
    var primaryMinDb: Float = -45f,
    var defaultOffsetDb: Float = 4.5f,
    var minOffsetDb: Float = -12f,
    var maxOffsetDb: Float = 40f,
    var minAdoptDb: Float = 3f,
    var adoptMs: Long = 10_000L,
    var settleMs: Long = 1_500L,
    var minGainDb: Float = -40f,
    var riseMs: Long = 500L,
    var fallDbPerS: Float = 0.07f,
    var heardFade: Float = 0.99616f,
    var unnamedFade: Float = 0.98851f,
    var loudShare: Float = 0.1f,
    var minHeardS: Float = 5f,
    var usualLoudDb: Float = -14f,
    var minTrackS: Int = 30,
    var wholeShare: Float = 0.6f,
    var wholeS: Float = 150f,
    var introS: Int = 30,
    var knownHoldsS: Int = 60,
    var usualShare: Float = 0.3f,
    var trackGapMs: Long = 700L,
    var downDbPerS: Float = 30f,
    var upDbPerS: Float = 1.5f,
    var releaseDbPerS: Float = 2f,
    var hurryDb: Float = 2f,
    var firstMs: Long = 500L,
    var acquireMs: Long = 3_000L,
    var acquireRiseMs: Long = 300L,
    var acquireFallMs: Long = 1_500L,
    var primaryRiseMs: Long = 10_000L,
    var primaryFallMs: Long = 15_000L,
    var primaryQuietDb: Float = 15f,
    var primaryQuietMs: Long = 4_000L,
    var reacquireGapMs: Long = 4_000L,
    var earlyMs: Long = 6_000L,
    var earlyDropDb: Float = 6f,
    var firstAnchorDb: Float = 12f,
    var minHoldMs: Long = 2_500L,
    var holdMs: Long = 30_000L,
    var graceMs: Long = 3_000L,

    // What the engine doesn't have: each is off (null, false, or the engine's own way) until a trial sets it.

    /** While the primary's first sound still fills the meter ([firstMs]), a louder reading is taken at once: the meter only reads too low then. */
    var firstJump: Boolean = false,

    /** The same, but only where nothing was known of the primary before (its first reading, of a meter still filling, was all there was to go by). */
    var coldJump: Boolean = false,

    /** A reading this far above the estimate isn't believed until that has lasted [loudMs]: applause isn't a louder video. */
    var loudDb: Float? = null,
    var loudMs: Long = 8_000L,

    /** In the primary's first seconds too, a reading this far under the estimate isn't believed until it has lasted [acquireQuietMs]. */
    var acquireQuietDb: Float? = null,
    var acquireQuietMs: Long = 1_000L,

    /** And while it waits like that, its first seconds don't run out: what comes after the wait is still found quickly. */
    var acquireQuietHolds: Boolean = false,

    /** Sound fainter than this isn't taken for the video's own for up to [faintMs]: its loudness is looked for from its first real sound. */
    var faintDb: Float? = null,
    var faintMs: Long = 15_000L,

    /** And while that lasts, the estimate there was before isn't moved by it either. */
    var faintFreeze: Boolean = false,

    /** After a long silence the primary isn't taken to be more than this much quieter than the last one was, to begin with. */
    var coldFloorDb: Float? = null,

    /** While the primary's first sound still fills the meter ([firstMs]), a quieter reading doesn't take the estimate down. */
    var firstNoFall: Boolean = false,

    /** In the primary's first seconds, a reading less than this far above the estimate takes it up with [acquireNearMs] instead of [acquireRiseMs]: found quickly from afar, without ending up on its loudest word. */
    var acquireNearDb: Float? = null,
    var acquireNearMs: Long = 1_500L,

    /** A reading counts as at most this far above the estimate: applause doesn't pull it up as fast as it is loud. */
    var riseCapDb: Float? = null,

    /** The primary's loudness as this percentile of its readings over the last [windowMs], once its first seconds are over, instead of the follower. */
    var percentile: Int? = null,
    var windowMs: Long = 25_000L,

    /** For a track never heard before: how fast the estimate comes down, and from when. */
    var unknownFallDbPerS: Float? = null,
    var unknownIntroS: Int? = null,

    /** And its fall growing with how much of the track was heard: twice as fast after this many seconds, three times after twice as many. */
    var unknownFallGrowS: Int? = null,

    // What a second reading of the engine proposed (each off until a trial sets it).

    /** [TunableBalance.primaryStarted] only notes that a player started: what it resets is reset at the next sound heard. */
    var deferStart: Boolean = false,

    /**
     * The first seconds' floor goes under the estimate instead of under the gain: the primary
     * isn't taken to be quieter than the last one was (for [firstMs]), or more than
     * [earlyDropDb] quieter (until [earlyMs]). The music then goes with the track that plays
     * now, and an app that is held doesn't have to wait.
     */
    var floorOnPrimary: Boolean = false,

    /** In the primary's first seconds its loudness is the level this share of what was heard of it so far is under, not a follower's. */
    var acquirePercentile: Int? = null,

    /**
     * No reading within [lowDb] of the estimate for [lowMs]: what is heard is believed with
     * [lowTauMs] instead of [primaryFallMs]. [lowBand]: readings beyond [primaryQuietDb] don't
     * count for that either way.
     */
    var lowDb: Float? = null,
    var lowMs: Long = 4_000L,
    var lowTauMs: Long = 4_000L,
    var lowBand: Boolean = false,

    /**
     * And only where what was heard in that time went up and down by this much (its first
     * [lowSkipMs] left out, in which the meter empties): speech does, a room doesn't.
     */
    var lowSpreadDb: Float? = null,
    var lowSkipMs: Long = 600L,
    var lowForgetDbPerS: Float = 1.5f,

    /** Once the quiet wait is over, a reading more than this far under the estimate isn't heard at all. [unheardFaint]: and only if it is as faint as [primaryMinDb]. */
    var unheardDb: Float? = null,
    var unheardFaint: Boolean = false,

    /** And only while it stays within this much of itself (see [lowSpreadDb]): a room does, a faint voice doesn't. Needs [lowDb]. */
    var unheardSteadyDb: Float? = null,

    /** Readings from this far under the estimate on pull it down less and less, to nothing at [primaryQuietDb]. */
    var taperFromDb: Float? = null,

    /** For this long after an app's meter went on, a louder reading doesn't take its track's loudness up: its window has only just begun, and what it reads is one beat as often as the music. */
    var loudAfterMs: Long = 0L,

    /** Only a track heard whole moves what an app's tracks are usually like. */
    var usualWholeOnly: Boolean = false,

    /** For an app that doesn't name its tracks, a silence is the next track only after this many seconds of the one before. */
    var gapMinTrackS: Int? = null,

    /** What is known of a track stands for this share of its length, where that is known: at least [knownHoldsS], at most [knownHoldsMaxS]. */
    var knownHoldsShare: Float? = null,
    var knownHoldsMaxS: Float = 300f,

    /** Sound after a silence counts the hold anew, from what was left of it. */
    var blipHold: Boolean = false,

    /** After a level was set by hand, what the track's loudness estimate still comes down is taken up by the offset, not by the gain. */
    var pinFoldsFalls: Boolean = false,

    /** A level set by hand becomes an offset only once the primary has been heard for [earlyMs]. */
    var pinUntilEarly: Boolean = false,

    /** Or once both have sounded for this long since: the level stays where the hand put it meanwhile, and the estimates it is measured by have had time. */
    var pinMs: Long? = null,

    /** A room with nobody speaking (see [unheardDb]) keeps the video going for the rule that finds sound after a silence anew ([reacquireGapMs]). */
    var faintKeepsOn: Boolean = false,

    /** How loud the last primary was only goes for the next one if that was heard within this long. */
    var priorMs: Long? = null,

    /** An app on its way back up isn't waiting for anything any more: what [prime] put there is over. */
    var releaseUnprimes: Boolean = false,

    /** An offset is taken from a hand's level, or from how an app was turned down by hand, only once the primary's first seconds are over. */
    var trustAfterAcquire: Boolean = false,

    /** A player that was heard a moment ago and plays on after a pause keeps the hold it had (see [blipHold]). */
    var resumeKeepsHold: Boolean = false,
) {
    companion object {
        /**
         * MusicBalance's numbers as they are now, said as changes to what they were: what the
         * simulation led to. [MusicBalanceSimTest.theCopyIsTheEngine] holds the two together.
         */
        fun now(): Tuning = Tuning().apply {
            // A video's first seconds.
            earlyMs = 3_000L
            faintDb = primaryMinDb
            faintMs = 15_000L
            faintFreeze = true
            acquireNearDb = 6f
            acquireNearMs = acquireFallMs
            floorOnPrimary = true
            deferStart = true
            coldFloorDb = 0f
            // A quieter video nobody announced, and a room with nobody speaking.
            lowDb = 4f
            lowSpreadDb = 8f
            unheardDb = primaryQuietDb
            unheardFaint = true
            unheardSteadyDb = 8f
            blipHold = true
            // The music's side.
            usualWholeOnly = true
            gapMinTrackS = 45
            knownHoldsShare = 0.6f
            // A level set by hand.
            pinFoldsFalls = true
            pinMs = adoptMs
            minOffsetDb = -40f
            // The second review: pauses in a video's first seconds, the room, the prior, a
            // player playing on, primes, and offsets only from what is heard for what it is.
            acquireQuietDb = 10f
            acquireQuietMs = 1_500L
            acquireQuietHolds = true
            faintKeepsOn = true
            priorMs = 1_800_000L
            releaseUnprimes = true
            trustAfterAcquire = true
            resumeKeepsHold = true
        }
    }
}

/**
 * MusicBalance, word for word, with its numbers taken from a [Tuning] and with the other ways
 * of doing things that were tried, each behind a switch that is off: for trying them in the
 * simulation without building the app again for each. With the tuning it starts with it is
 * the engine as it was when the simulation was written, and stays so; with [Tuning.now] it
 * is MusicBalance as it is, which the simulation checks step for step.
 *
 * Not the place to read how the balance works: MusicBalance is, and has the comments.
 */
internal class TunableBalance(
    private val t: Tuning = Tuning(),
    offsets: Map<String, Float> = emptyMap(), last: Map<String, Float> = emptyMap(), held: Set<String> = emptySet(),
) : BalanceEngine {

    private class Background(usual: Float) {
        /** How far under the primary audio it is held; null until its first time under one. */
        var offset: Float? = null

        /** How loud the loud parts of what it plays are (its track's, see [hear]); null before its first sound. */
        var loud: Float? = null

        /**
         * For how many seconds the track now playing was heard at each level, in steps of 1 dB
         * up from [HEARD_MIN_DB], older seconds counting for less; and their sum.
         */
        val heard = FloatArray(HEARD_STEPS)
        var heardS = 0f

        /** How many seconds of this track were heard, each for one; and how long the track is, where its app says. */
        var heardWhole = 0
        var lengthS: Float? = null

        /** How loud the loud parts of this app's tracks have mostly been: where one that isn't known starts. */
        var usual = usual

        /** The loudest reading of the second under way, and how much of that second has passed. */
        var second: Float? = null
        var secondMs = 0L

        /** The track now playing, as the service names it; null when it isn't known which. */
        var track: String? = null

        /** Whether the service ever named a track for it: then a silence isn't taken for a new one. */
        var named = false

        /** How loud this track's loud parts were found to be the last time it played, if it did. */
        var known: Float? = null

        /** How long it has been silent in this run of steps, after having sounded. */
        var silentMs = 0L

        /** How long it has sounded in this run of steps: [loud] takes a moment to be right. */
        var heardMs = 0L

        /** The gain it is held at; null while it plays at its own level. */
        var gain: Float? = null

        /** The gain it was last held at under something, to start from the next time. */
        var last: Float? = null

        /** A gain set by hand while held, until it is known how far under the primary that is. */
        var pin: Float? = null

        /** Whether its next move is the user's own, and so made at once. */
        var jump = false

        /** Whether it was held already when the primary audio now playing began (see [Tuning.firstMs]). */
        var wait = false

        /** Whether the user let it go ([release]): it isn't held again until the primary audio is next heard. */
        var free = false

        /** Whether it was put where it is before it played ([prime]), and hasn't played under the primary since. */
        var primed = false

        /** Where it was last held before the primary audio now playing began (see [Tuning.earlyMs]). */
        var anchor: Float? = null

        /** How long it has played under the primary while its offset is being found. */
        var adoptMs = 0L

        /** For a trial (see [Tuning.pinFoldsFalls]): the loudness its offset was last worked out against. */
        var pinLoud: Float? = null

        /** For a trial (see [Tuning.pinMs]): how long both have sounded since the level was set by hand. */
        var pinnedMs = 0L
    }

    private val apps = HashMap<String, Background>()

    /** How loud the primary audio's loud parts are; null before any was heard. */
    private var primary: Float? = null
    private var primaryQuietMs = 0L

    /** How long the primary audio now playing has been heard: its loudness is found quickly at first. */
    private var acquiredMs = 0L

    /** The same, counted further: for [Tuning.earlyMs] it isn't taken to be much quieter than the last. */
    private var startedMs = 0L

    // For the trials (see [Tuning]).
    private var acquireQuietFor = 0L
    private var acquireWaited = false
    private var faintFor = 0L
    private var cold = false
    private var loudFor = 0L
    private var pending = false
    private var resumed = false
    private var prior: Float? = null
    private var faintAt = NEVER
    private val acquired = ArrayList<FloatArray>() // each: for how long, and the level
    private var lowFor = 0L
    private var lowLeast = Float.POSITIVE_INFINITY
    private var lowMost = Float.NEGATIVE_INFINITY
    private val window = ArrayDeque<LongArray>() // each: when, for how long, and the level in thousandths of a dB

    /** How long primary audio has sounded since the background was last let go: decides [holdMs]. */
    private var soundedMs = 0L

    /** When primary audio was last heard. */
    private var heardAt = NEVER

    /** Until when what is held stays held without primary audio being heard (see [step]). */
    private var graceUntil = NEVER

    /** Whether that moment was given and nothing was heard in it: it isn't given again for the same hold. */
    private var graceSpent = false

    private var lastAt = NEVER

    /** Whether an offset was set since this was last set to false: worth saving. */
    var changed = false

    /** Whether some app is on its way down by more than a little: the next step should come soon. */
    override var hurry = false
        private set

    init {
        // The first test builds wrote down their starting offset for every app; that is no
        // choice of the user's, and it gives way to the one that came of listening.
        for ((pkg, offset) in offsets) {
            app(pkg).offset = if (offset == FIRST_DEFAULT_OFFSET_DB) t.defaultOffsetDb else offset.coerceIn(t.minOffsetDb, t.maxOffsetDb)
            if (offset == FIRST_DEFAULT_OFFSET_DB) changed = true
        }
        for ((pkg, gain) in last) app(pkg).last = gain.coerceIn(t.minGainDb, MAX_GAIN_DB)
        // Without these, a song held well down would play at its own level after a restart of
        // the helper, too loud until the first steps had taken it down again.
        for (pkg in held) apps[pkg]?.let { it.gain = it.last }
    }

    private fun app(pkg: String) = apps.getOrPut(pkg) { Background(t.usualLoudDb) }

    /**
     * One step. [background]: every background app that plays (see [Sound]). [primaryDb]: the
     * level of everything else that plays, as it is heard before the phone's volume (null:
     * nothing else sounds, or it can't be measured). Returns the gain each of those apps is held
     * at, null for one that plays at its own level.
     */
    override fun step(now: Long, background: Map<String, MusicBalance.Sound>, primaryDb: Float?): Map<String, Float?> {
        val running = lastAt != NEVER && now - lastAt in 0..MAX_STEP_MS
        val dt = if (running) now - lastAt else 0L
        lastAt = now
        if (graceUntil != NEVER && now >= graceUntil) {
            graceSpent = true // unless the primary audio is heard, below
            graceUntil = NEVER
        }
        if (!running) {
            for (app in apps.values) {
                app.heardMs = 0
                app.silentMs = 0 // it was paused, or nothing was measured: no silence between two tracks
            }
            // The steps start with something held (it was paused, or the helper restarted): what
            // it was held under may be about to be heard again. It is given a moment, once: an
            // app that plays in short bursts would otherwise be given one with every burst,
            // and never be let go.
            if (busy && !graceSpent) graceUntil = now + t.graceMs
        }
        val primarySound = primaryDb?.takeIf { it > PRIMARY_GATE_DB }
        if (primarySound != null) {
            hearPrimary(now, primarySound, dt)
            // An app that was put where it is before it played: the other app has been playing
            // without it for who knows how long. No passing sound, then.
            for (pkg in background.keys) {
                val app = apps[pkg] ?: continue
                if (app.primed) {
                    app.primed = false
                    soundedMs = t.holdMs
                }
            }
        }
        val heard = heardAt != NEVER && now - heardAt < holdMs()
        val under = heard || (graceUntil != NEVER && now < graceUntil)
        val p = primary.takeIf { heard }
        if (!under) {
            soundedMs = 0
            // The ones that don't play are let go at once: nobody hears that.
            for ((pkg, app) in apps) if (pkg !in background) letGo(app)
        }
        hurry = false
        val gains = HashMap<String, Float?>()
        for ((pkg, sound) in background) {
            val app = app(pkg)
            val level = sound.level?.takeIf { it > GATE_DB }
            if (level != null) hear(app, level, dt) else if (sound.measured) app.silentMs += dt
            gains[pkg] = when {
                sound.own <= AppVolumes.MIN_DB -> when {
                    // Muted, and nothing to hold it under: it isn't kept held.
                    !under || app.free -> {
                        letGo(app)
                        null
                    }
                    // Muted: nothing of it is heard. Where it would be held is worked out all
                    // the same (against full level: what it comes back to isn't known here, and
                    // AppVolumes never plays it above that), so that it is there when unmuted.
                    app.offset != null -> tuck(app, 0f, sounding = false, measured = true, p, primarySound != null, dt)
                    else -> app.gain
                }
                under && !app.free -> tuck(app, sound.own, level != null, sound.measured, p, primarySound != null, dt)
                else -> release(app, sound.own, dt)
            }
        }
        if (!busy) graceSpent = false
        return gains
    }

    /** The primary audio sounds, or did a moment ago: where [app] is held under it now. */
    private fun tuck(
        app: Background, own: Float, sounding: Boolean, measured: Boolean, p: Float?, primarySounds: Boolean, dt: Long,
    ): Float? {
        val m = app.loud
        if (p != null && m != null) {
            val settled = app.heardMs >= t.settleMs && acquiredMs >= (if (t.trustAfterAcquire) t.acquireMs else t.settleMs)
            val pin = app.pin
            when {
                pin != null -> if (run {
                        if (sounding && primarySounds) app.pinnedMs += dt
                        settled && (!t.pinUntilEarly || startedMs >= t.earlyMs) && app.pinnedMs >= (t.pinMs ?: 0L)
                    }
                ) {
                    // Where the user put it is how far under it stays from now on.
                    app.offset = (p - m - pin).coerceIn(t.minOffsetDb, t.maxOffsetDb)
                    app.pin = null
                    if (t.pinFoldsFalls) app.pinLoud = m
                    changed = true
                }
                app.offset != null -> Unit
                own >= 0f -> {
                    app.offset = t.defaultOffsetDb
                    changed = true
                }
                // Turned down by hand before it was a background app: that may be the very
                // relation the user wants, so it is taken as it is, once it can be told.
                sounding && primarySounds && settled -> {
                    app.adoptMs += dt
                    if (app.adoptMs >= t.adoptMs) {
                        val found = p - m - own
                        app.offset = if (found >= t.minAdoptDb) found.coerceAtMost(t.maxOffsetDb) else t.defaultOffsetDb
                        changed = true
                    }
                }
            }
        }
        val offset = app.offset
        val computed = if (p == null || m == null || offset == null) null else {
            // The primary's first seconds are often its quietest (a fade in, the silence before
            // the first word), and the way back up is slow: for that long the music isn't
            // taken much further down than where it was held under the last one.
            // In its very first moment (its first sound is still filling the meter) no
            // further than there at all: on a phone, a video that resumed read 20 dB too
            // quiet for a few steps, and the music went 3 dB too far down for two seconds.
            val before = prior.takeIf { t.floorOnPrimary }
            if (before != null) {
                val taken = when {
                    acquiredMs < t.firstMs -> before
                    startedMs < t.earlyMs -> maxOf(p, before - t.earlyDropDb)
                    else -> p
                }
                taken - offset - m
            } else {
                val anchor = app.anchor ?: (own - t.firstAnchorDb)
                val floor = when {
                    acquiredMs < t.firstMs -> anchor
                    startedMs < t.earlyMs -> anchor - t.earlyDropDb
                    else -> null
                }
                (p - offset - m).let { if (floor != null) maxOf(it, floor) else it }
            }
        }
        val target = when {
            app.pin != null -> app.pin
            computed == null -> app.gain // nothing to go by: it stays where it is, held or not
            // The primary's first moment says even less: an app that is held somewhere already
            // waits there for it.
            app.wait && acquiredMs < t.firstMs && !(t.floorOnPrimary && prior != null) -> app.gain
            else -> computed
        } ?: return app.gain
        val to = target.coerceIn(minOf(t.minGainDb, own), own) // never louder than its own level
        val from = app.gain ?: own
        // What nobody hears move, and what the user moved, is there at once. An app that
        // isn't measured this moment may well be heard: it moves like one that is.
        val gain = if (app.jump || (!sounding && measured)) to else towards(from, to, dt)
        if (sounding && gain - to > t.hurryDb) hurry = true
        app.jump = false
        app.gain = gain
        app.last = gain
        return gain
    }

    /** Nothing else has sounded for a while: [app] comes back up to its own level. */
    private fun release(app: Background, own: Float, dt: Long): Float? {
        val gain = app.gain ?: return null
        app.pin = null
        app.jump = false
        app.adoptMs = 0
        if (t.releaseUnprimes) app.primed = false
        val next = gain + t.releaseDbPerS * dt / 1000f
        app.gain = if (next >= own) null else next
        return app.gain
    }

    private fun letGo(app: Background) {
        app.gain = null
        app.pin = null
        app.jump = false
        app.primed = false
        app.adoptMs = 0
    }

    /**
     * [app] sounds at [sound]: what that says about how loud its track is.
     *
     * A song is judged by its loud parts and held to that all the way through: its intro, a
     * break before the drop and its ending are quieter because they are meant to be, and
     * turned up they would be the loudest thing in the room just before the loud part comes
     * back. So the estimate goes up at once with anything louder, and comes down only slowly,
     * and only towards the loud parts of the track as far as it was heard (the level that its
     * loudest tenth reaches), never towards the moment's sound. A quieter song after a loud
     * one therefore takes a minute or two to come up the first time it is heard; the next
     * time, how loud it gets is known from its first second ([trackChanged]).
     */
    private fun hear(app: Background, sound: Float, dt: Long) {
        app.heardMs += dt
        // A silence, then sound: most likely the next track, for an app that doesn't say.
        if (app.silentMs >= t.trackGapMs && !app.named && app.heardWhole >= (t.gapMinTrackS ?: 0)) forgetTrack(app)
        app.silentMs = 0
        app.second = maxOf(app.second ?: sound, sound)
        app.secondMs += dt
        if (app.secondMs >= 1_000) {
            count(app, app.second ?: sound)
            app.second = null
            app.secondMs = 0
        }
        val level = app.loud
        val parts = loudParts(app)
        when {
            // Its first sound may be an intro: until more is known, a track is taken to
            // get about as loud as most music does.
            level == null -> app.loud = maxOf(sound, app.known ?: app.usual)
            sound >= level -> if (app.heardMs >= t.loudAfterMs) app.loud = level + (sound - level) * share(dt, t.riseMs)
            // A track's first half minute is its intro as often as not: it proves nothing yet.
            app.heardWhole < (t.unknownIntroS?.takeIf { app.known == null } ?: t.introS) -> Unit
            else -> {
                // Down, slowly, as far as this track's loud parts as they are known so far.
                // What was known of it from before holds for its first minute (its intro);
                // after that the track speaks for itself, or one wrong memory would hold a
                // radio station or an hour's mix down for good.
                val holds = t.knownHoldsShare?.let { share -> app.lengthS?.let { (it * share).coerceIn(t.knownHoldsS.toFloat(), t.knownHoldsMaxS) } }
                    ?: t.knownHoldsS.toFloat()
                val before = app.known?.takeIf { app.heardWhole < holds }
                val to = maxOf(parts ?: sound, before ?: Float.NEGATIVE_INFINITY)
                var fall = t.unknownFallDbPerS?.takeIf { app.known == null } ?: t.fallDbPerS
                t.unknownFallGrowS?.takeIf { app.known == null }?.let { fall *= 1f + app.heardWhole.toFloat() / it }
                if (to < level) app.loud = maxOf(to, level - fall * dt / 1000f)
            }
        }
        val against = app.pinLoud
        val now = app.loud
        if (against != null && now != null && now < against) {
            // The estimate has come down since the user set the level: the level stays, the offset takes it up.
            app.offset = app.offset?.let { (it + (against - now)).coerceIn(t.minOffsetDb, t.maxOffsetDb) }
            app.pinLoud = now
            changed = true
        }
    }

    /** One more second of [app]'s track heard at [level]. */
    private fun count(app: Background, level: Float) {
        // An app that doesn't name its tracks, and plays them without a silence between,
        // has to forget the last one by itself, and sooner.
        val fade = if (app.track == null) t.unnamedFade else t.heardFade
        var sum = 0f
        for (i in app.heard.indices) {
            app.heard[i] *= fade
            sum += app.heard[i]
        }
        app.heardWhole++
        val step = (level - HEARD_MIN_DB).toInt().coerceIn(0, HEARD_STEPS - 1)
        app.heard[step] += 1f
        app.heardS = sum + 1f
    }

    /** The level the loudest tenth of [app]'s track reaches, as far as it was heard; null before a few seconds of it. */
    private fun loudParts(app: Background): Float? {
        if (app.heardS < t.minHeardS) return null
        var above = 0f
        for (i in app.heard.indices.reversed()) {
            above += app.heard[i]
            if (above >= app.heardS * t.loudShare) return HEARD_MIN_DB + i + 0.5f
        }
        return null
    }

    private fun forgetTrack(app: Background) {
        app.pinLoud = null
        app.heard.fill(0f)
        app.heardS = 0f
        app.heardWhole = 0
        app.lengthS = null
        app.second = null
        app.secondMs = 0
        app.track = null
        app.known = null
    }

    private fun learned(app: Background): MusicBalance.Learned? {
        val track = app.track ?: return null
        val parts = loudParts(app) ?: return null
        if (app.heardWhole < t.minTrackS) return null
        val whole = app.heardWhole >= (app.lengthS?.times(t.wholeShare) ?: t.wholeS)
        return MusicBalance.Learned(track, parts, whole)
    }

    /**
     * [pkg] has gone on to another track: [key] names it (null: its app doesn't say which, or
     * no longer does), [known] is how loud its loud parts were found to be before, if it was
     * heard, and [lengthMs] how long it is, where the app says. A track that is known is held
     * to that from its first second. One that isn't starts from how loud the last one was, but
     * no quieter than this app's tracks mostly are: after a quiet track that was known, the
     * next one would otherwise start turned up. Returns what was heard of the track that has
     * ended, to be remembered, if it was enough to tell.
     */
    override fun trackChanged(pkg: String, key: String?, known: Float?, lengthMs: Long?): MusicBalance.Learned? {
        val app = app(pkg)
        val length = lengthMs?.takeIf { it > 0 }?.let { it / 1000f }
        if (key != null && key == app.track) {
            // Its app only said it again, perhaps with its length this time.
            if (length != null) app.lengthS = length
            return null
        }
        val ended = learned(app)
        if (ended != null && (ended.whole || !t.usualWholeOnly)) app.usual += t.usualShare * (ended.loudDb - app.usual)
        forgetTrack(app)
        app.named = key != null
        app.track = key
        app.lengthS = length
        app.known = known?.takeIf { it.isFinite() }?.coerceIn(HEARD_MIN_DB, 0f)
        app.loud = app.known ?: app.loud?.let { maxOf(it, app.usual) }
        return ended
    }

    /** What [trackChanged] would return for [pkg]'s track if it ended now: for keeping it when the measuring stops. */
    override fun trackSoFar(pkg: String): MusicBalance.Learned? = apps[pkg]?.let(::learned)

    private fun hearPrimary(now: Long, heardDb: Float, dt: Long) {
        val unheardDb = t.unheardDb
        val estimate = primary
        var tracked = false
        if (unheardDb != null && estimate != null && !pending && acquiredMs >= t.acquireMs && primaryQuietMs >= t.primaryQuietMs &&
            heardDb < estimate - unheardDb && (!t.unheardFaint || heardDb <= t.primaryMinDb)
        ) {
            val steadyDb = t.unheardSteadyDb ?: return // the room, long after the last word: as good as silence
            lowFor += dt
            if (lowFor >= t.lowSkipMs) spread(heardDb, dt)
            tracked = true
            if (lowMost - lowLeast < steadyDb) {
                if (t.faintKeepsOn) faintAt = now
                return
            }
        }
        for (app in apps.values) app.free = false
        graceSpent = false
        // Very faint sound counts as faint, not as fainter still: the music isn't taken to nothing.
        val sound = heardDb.coerceIn(t.primaryMinDb, 0f)
        val level = primary
        val known = heardAt != NEVER && now - heardAt < holdMs()
        val stale = t.priorMs?.let { heardAt != NEVER && now - heardAt !in 0 until it } == true
        val resuming = pending && resumed
        // Sound again after a silence longer than a pause in speech: likely something else.
        if (pending) {
            pending = false
            resumed = false
            started(stale)
        }
        val lastHeard = if (t.faintKeepsOn) maxOf(heardAt, faintAt) else heardAt
        if (known && now - lastHeard >= t.reacquireGapMs) {
            if (t.blipHold && !resuming) soundedMs = (heardAt + holdMs() - now).coerceAtLeast(0)
            started(stale)
        }
        when {
            level == null || !known -> {
                // Something new plays: how loud the last one was says nothing about it.
                primary = t.coldFloorDb?.takeIf { level != null && !stale }?.let { maxOf(sound, level!! - it) } ?: sound
                started(stale)
                prior = level.takeIf { !stale }
                cold = true
            }
            t.faintFreeze && faint(sound) -> Unit
            // Its first seconds: found quickly, the music waits on it.
            t.acquirePercentile != null && acquiredMs < t.acquireMs -> {
                acquired += floatArrayOf(dt.coerceAtLeast(1).toFloat(), sound)
                val sorted = acquired.sortedBy { it[1] }
                val all = sorted.sumOf { it[0].toDouble() }
                var under = 0.0
                primary = sorted.firstOrNull { under += it[0]; under * 100 >= all * t.acquirePercentile!! }?.get(1) ?: sorted.last()[1]
            }
            acquiredMs < t.acquireMs -> {
                val quietDb = t.acquireQuietDb
                when {
                    sound >= level -> {
                        val jump = (t.firstJump || (t.coldJump && cold)) && acquiredMs < t.firstMs
                        val rise = if (t.acquireNearDb?.let { sound - level <= it } == true) t.acquireNearMs else t.acquireRiseMs
                        primary = if (jump) sound else level + (sound - level) * share(dt, rise)
                        acquireQuietFor = 0
                    }
                    t.firstNoFall && acquiredMs < t.firstMs -> Unit
                    quietDb != null && sound < level - quietDb -> {
                        acquireQuietFor += dt
                        if (acquireQuietFor >= t.acquireQuietMs) primary = level + (sound - level) * share(dt, t.acquireFallMs) else acquireWaited = true
                    }
                    else -> {
                        primary = level + (sound - level) * share(dt, t.acquireFallMs)
                        acquireQuietFor = 0
                    }
                }
            }
            sound >= level -> {
                val over = (sound - level).let { d -> t.riseCapDb?.let { d.coerceAtMost(it) } ?: d }
                val loudDb = t.loudDb
                if (loudDb != null && sound > level + loudDb) {
                    // Applause, or a louder video: believed only if it lasts.
                    loudFor += dt
                    if (loudFor >= t.loudMs) primary = level + over * share(dt, t.primaryRiseMs)
                } else {
                    primary = level + over * share(dt, t.primaryRiseMs)
                    loudFor = 0
                }
                primaryQuietMs = 0
                lowFor = 0
                lowLeast = Float.POSITIVE_INFINITY
                lowMost = Float.NEGATIVE_INFINITY
            }
            sound >= level - t.primaryQuietDb -> {
                val lowDb = t.lowDb
                if (lowDb != null) {
                    if (sound >= level - lowDb) {
                        lowFor = 0
                        lowLeast = Float.POSITIVE_INFINITY
                        lowMost = Float.NEGATIVE_INFINITY
                    } else {
                        lowFor += dt
                        if (lowFor >= t.lowSkipMs) spread(heardDb, dt)
                    }
                }
                val moves = t.lowSpreadDb?.let { lowMost - lowLeast >= it } ?: true
                val tau = if (lowDb != null && lowFor >= t.lowMs && moves) t.lowTauMs else t.primaryFallMs
                val weight = t.taperFromDb?.let { from -> ((t.primaryQuietDb - (level - sound)) / (t.primaryQuietDb - from)).coerceIn(0f, 1f) } ?: 1f
                primary = level + (sound - level) * weight * share(dt, tau)
                primaryQuietMs = 0
            }
            else -> {
                // A pause between sentences, or a quiet scene: believed only if it lasts.
                if (t.lowDb != null && !t.lowBand && !tracked) {
                    lowFor += dt
                    if (lowFor >= t.lowSkipMs) spread(heardDb, dt)
                }
                val tau = if (t.lowDb != null && !t.lowBand && t.lowSpreadDb == null && lowFor >= t.lowMs) t.lowTauMs else t.primaryFallMs
                primaryQuietMs += dt
                if (primaryQuietMs >= t.primaryQuietMs) primary = level + (sound - level) * share(dt, tau)
            }
        }
        if (faint(sound)) {
            // The quiet before a video's first word, as often as not: its first seconds haven't begun.
            faintFor += dt
        } else {
            if (!(t.acquireQuietHolds && acquireWaited)) acquiredMs = (acquiredMs + dt).coerceAtMost(t.acquireMs)
            startedMs = (startedMs + dt).coerceAtMost(t.earlyMs)
        }
        acquireWaited = false
        t.percentile?.let { percent ->
            window.addLast(longArrayOf(now, dt.coerceAtLeast(1), (sound * 1000).toLong()))
            while (window.isNotEmpty() && now - window.first()[0] > t.windowMs) window.removeFirst()
            if (acquiredMs >= t.acquireMs) primary = percentileOf(percent) ?: primary
        }
        soundedMs = (soundedMs + dt).coerceAtMost(t.holdMs)
        heardAt = now
    }

    /** The highest and the lowest that was heard lately in a stretch under the estimate: each gives way by [Tuning.lowForgetDbPerS], so that it is the last seconds' and not all of a long stretch's. */
    private fun spread(heardDb: Float, dt: Long) {
        val gives = t.lowForgetDbPerS * dt / 1000f
        lowMost = maxOf(heardDb, lowMost - gives)
        lowLeast = minOf(heardDb, lowLeast + gives)
    }

    private fun faint(sound: Float): Boolean = t.faintDb?.let { sound <= it && faintFor < t.faintMs && acquiredMs < t.firstMs } == true

    /** The level that [percent] percent of the time in [window] was under. */
    private fun percentileOf(percent: Int): Float? {
        if (window.isEmpty()) return null
        val sorted = window.sortedBy { it[2] }
        val all = sorted.sumOf { it[1] }
        var under = 0L
        for (reading in sorted) {
            under += reading[1]
            if (under * 100 >= all * percent) return reading[2] / 1000f
        }
        return sorted.last()[2] / 1000f
    }

    /**
     * Another app has just started to play, or to play again: how loud the primary audio is
     * now is found as quickly as the first time, from what it was. Without this the music
     * would follow a new, quieter video only over many seconds, and step on it meanwhile.
     */
    override fun primaryStarted(resumed: Boolean) {
        if (t.deferStart) {
            pending = true
            this.resumed = resumed && t.resumeKeepsHold
        } else {
            started(false)
        }
    }

    private fun started(stale: Boolean) {
        prior = primary.takeIf { !stale }
        acquired.clear()
        lowFor = 0
        lowLeast = Float.POSITIVE_INFINITY
        lowMost = Float.NEGATIVE_INFINITY
        acquiredMs = 0
        startedMs = 0
        primaryQuietMs = 0
        acquireQuietFor = 0
        faintFor = 0
        cold = false
        loudFor = 0
        window.clear()
        for (app in apps.values) {
            app.wait = app.gain != null
            app.anchor = app.last.takeIf { !stale }
        }
    }

    /**
     * The background apps are others now: what was heard as primary audio may have been one
     * of them, so it is forgotten, and heard anew if it still plays. What is held is given
     * the usual moment for that ([Tuning.graceMs]) before it is let go.
     */
    fun forgetPrimary(now: Long) {
        primary = null
        prior = null
        pending = false
        resumed = false
        faintAt = NEVER
        lowFor = 0
        lowLeast = Float.POSITIVE_INFINITY
        lowMost = Float.NEGATIVE_INFINITY
        primaryQuietMs = 0
        acquiredMs = 0
        startedMs = 0
        faintFor = 0
        soundedMs = 0
        heardAt = NEVER
        if (busy) graceUntil = now + t.graceMs
    }

    /**
     * How long the background stays held after the primary audio went silent: as long as that
     * had sounded, within limits. A video paused for a moment changes nothing, and a sound of a
     * second doesn't keep the music down for half a minute.
     */
    private fun holdMs(): Long = soundedMs.coerceIn(t.minHoldMs, t.holdMs)

    private fun towards(from: Float, to: Float, dt: Long): Float {
        val most = (if (to < from) t.downDbPerS else t.upDbPerS) * dt / 1000f
        return when {
            abs(to - from) <= most -> to
            to < from -> from - most
            else -> from + most
        }
    }

    /** Whether any app is held: there is something to keep stepping for, or to let go. */
    override val busy: Boolean get() = apps.values.any { it.gain != null }

    /** The gain [pkg] is held at, or null when it plays at its own level. */
    override fun held(pkg: String): Float? = apps[pkg]?.gain

    /** Every app that is held, with its gain. */
    fun holds(): Map<String, Float> {
        val holds = HashMap<String, Float>()
        for ((pkg, app) in apps) app.gain?.let { holds[pkg] = it }
        return holds
    }

    /** Whether primary audio was heard within the last [ms]. */
    fun heardWithin(now: Long, ms: Long): Boolean = heardAt != NEVER && now - heardAt in 0 until ms

    /**
     * Whether [pkg] is held under something that was heard, and not so long ago that it is
     * about to be let go: only then does a level set by hand say how far under that it
     * belongs. Held on the strength of a guess (before its first sound under a player that
     * may be silent), or on its way back up, it doesn't.
     */
    fun holding(pkg: String, now: Long): Boolean =
        apps[pkg]?.let { it.gain != null && !it.free } == true && heardAt != NEVER && now - heardAt in 0 until holdMs()

    /**
     * Another app plays while the background apps [pkgs] don't: each goes where it was last
     * held, so that it starts there and not at its own level for a second. Whether the other
     * app can be heard isn't known here; [step] lets them go again if it can't.
     */
    override fun prime(pkgs: Collection<String>) {
        for (pkg in pkgs) {
            val app = apps[pkg] ?: continue
            app.free = false
            if (app.gain == null && app.offset != null && app.last != null) {
                app.gain = app.last
                app.primed = true
            }
        }
    }

    /**
     * The user set [pkg] to [gainDb] while it was held: it is there at once, and how far under
     * the primary audio that is becomes its offset as soon as both can be told.
     */
    override fun setByHand(pkg: String, gainDb: Float) {
        val app = app(pkg)
        val gain = gainDb.coerceIn(t.minGainDb, MAX_GAIN_DB)
        app.pinnedMs = 0
        app.pinLoud = null
        app.pin = gain
        app.gain = gain
        app.last = gain
        app.free = false
    }

    /** [pkg] goes back to the offset every app starts with, at once if it is held. */
    fun resetOffset(pkg: String) {
        val app = app(pkg)
        app.pinLoud = null
        if (app.offset != t.defaultOffsetDb) changed = true
        app.offset = t.defaultOffsetDb
        app.pin = null
        app.adoptMs = 0
        app.jump = app.gain != null
    }

    /**
     * The user put [pkg] back at its own level with nothing sounding over it: it plays there
     * from now, and is held again only when the primary audio is next heard.
     */
    fun release(pkg: String) {
        val app = apps[pkg] ?: return
        letGo(app)
        app.free = true
    }

    /**
     * Nothing plays any more, or the balance is off: every app is at its own level again, and
     * what they were held under is forgotten.
     */
    override fun releaseAll() {
        apps.values.forEach(::letGo)
        soundedMs = 0
        heardAt = NEVER
        graceUntil = NEVER
        graceSpent = false
    }

    /** Each app's offset, to be saved and passed in again after a restart. */
    fun offsets(): Map<String, Float> {
        val found = HashMap<String, Float>()
        for ((pkg, app) in apps) app.offset?.let { found[pkg] = it }
        return found
    }

    /** The gain each app was last held at, to be saved with [offsets]. */
    fun last(): Map<String, Float> {
        val found = HashMap<String, Float>()
        for ((pkg, app) in apps) app.last?.let { found[pkg] = it }
        return found
    }

    /** What it holds, for problem reports. */
    fun summary(now: Long): List<String> {
        fun db(v: Float?) = if (v == null) "?" else "%.1f".format(v)
        val lines = apps.entries.sortedBy { it.key }.map { (pkg, app) ->
            val offset = app.offset?.let { "held ${db(it)} dB under the rest" } ?: "offset not found yet"
            val where = app.gain?.let { "at ${db(it)} dB" + if (app.pin != null) " (set by hand)" else "" } ?: "at its own level"
            val parts = loudParts(app)?.let { ", this track's loud parts ${db(it)} dB over ${app.heardS.toInt()} s" } ?: ""
            val before = app.known?.let { ", known from before at ${db(it)} dB" } ?: ""
            "$pkg: loudness ${db(app.loud)} dB$parts$before, $offset, $where"
        }
        val ago = if (heardAt == NEVER) "never heard" else "last heard ${(now - heardAt) / 1000} s ago, holds for ${holdMs() / 1000} s"
        return lines + "primary audio: loudness ${db(primary)} dB, $ago"
    }

    override fun estimates(pkg: String, now: Long): Pair<Float?, Float?> = primary to apps[pkg]?.loud

    private companion object {
        const val NEVER = Long.MIN_VALUE
        const val MAX_STEP_MS = 2_000L
        const val GATE_DB = -60f
        const val PRIMARY_GATE_DB = -65f
        const val FIRST_DEFAULT_OFFSET_DB = 6f
        const val MAX_GAIN_DB = AppVolumes.MAX_DB
        const val HEARD_MIN_DB = -60f
        const val HEARD_STEPS = 61

        fun share(dt: Long, tau: Long): Float = (1.0 - exp(-dt.toDouble() / tau)).toFloat()
    }
}
