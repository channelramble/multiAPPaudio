package io.github.channelramble.multiappaudio.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/**
 * Music balance: holds an app that plays in the background (music, usually) under whatever else
 * plays, so that it stays audible without stepping on it, and lets it go when it plays alone.
 *
 * The user only says which apps are background apps. Nothing changes for one that plays alone:
 * it plays at its own level, as always. When another app starts to sound (the primary audio: a
 * video, a podcast, a call recording), the background app is turned down until its sound sits a
 * set distance (its offset) under the other's, and is kept there from song to song and from
 * video to video. When the other has been silent for a while, it comes back up to its own
 * level. It is never played louder than its own level.
 *
 * Two things are measured while both play (see [LevelMeter] for what is measured where):
 *
 * * **How loud the background app's own sound is**, before this app's gain. Songs differ by
 *   several dB, which the user had to even out by hand.
 * * **How loud everything else is**, as it is heard before the phone's volume.
 *
 * Loudness here is the level of the loud parts. For the primary audio that is an estimate that
 * follows the measured level slowly, is found again quickly for each new player and each
 * resume, and doesn't take the pauses in speech, the quiet before a video's first word or a
 * room with nobody speaking for a quieter video; a quieter stretch that lasts and moves like
 * speech is believed within seconds (see [hearPrimary]). For the background app it
 * is the loudness of its track's loud parts, held through the whole track (see [hear]): a
 * song's intro or the break before its drop isn't turned up, and a track that was heard before
 * is held right from its first second. The gain moves the same way: down at once when the
 * music is too loud, up slowly.
 *
 * The offset starts at [DEFAULT_OFFSET_DB]. An app the user had turned down by hand before it
 * became a background app keeps the relation it had instead ([ADOPT_MS] of both playing decide
 * it, or a second where it is plainly as loud as the other sound even so: then it gets the
 * usual one), so turning the balance on changes nothing for it. After that the user sets it by
 * moving the app's level while it is held ([setByHand]): where they put it is how far under it
 * stays. On top of every app's offset comes how loud the user wants the music kept ([down]).
 *
 * What it can't do: know a song it has never heard before it plays. The first moment of a
 * much louder one is heard too loud, and a much quieter one takes a few minutes to come all
 * the way up (30 s, then 4 dB a minute), that once.
 *
 * All levels and gains are in dB; times are elapsedRealtime milliseconds. Pure arithmetic, so
 * it can be tested without a phone. Not thread-safe: the service's thread only.
 *
 * [offsets]: each app's offset as saved. [last]: the gain each was last held at. [held]: the
 * apps that were held when that was saved, a moment ago: they start out held there. [down]:
 * see the property; what was saved was saved with it in effect.
 */
class MusicBalance(
    offsets: Map<String, Float> = emptyMap(), last: Map<String, Float> = emptyMap(), held: Set<String> = emptySet(),
    down: Float = 0f,
) {

    /**
     * A background app that plays, at one step. [level]: how loud its sound is as the app makes
     * it, or null when nothing came through this moment. [own]: the gain of its own level, the
     * one it plays at alone. [measured]: whether [level] is a reading at all; when it isn't (no
     * meter on the app, or one that has only just gone on), null says nothing about whether the
     * app can be heard.
     */
    class Sound(val level: Float?, val own: Float, val measured: Boolean = true)

    /**
     * What was heard of a track: [loudDb] is the level its loud parts reached. [whole]: most
     * of the track was heard, so that is how loud it gets; otherwise it only gets at least
     * that loud (what was heard may have been its intro).
     */
    class Learned(val key: String, val loudDb: Float, val whole: Boolean)

    private class Background {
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
        var usual = USUAL_LOUD_DB

        /** The loudest reading of the second under way, and how much of that second has passed. */
        var second: Float? = null
        var secondMs = 0L

        /** The track now playing, as the service names it; null when it isn't known which. */
        var track: String? = null

        /** Whether its app names the track now playing: then a silence isn't taken for a new one. */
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

        /** A gain set by hand that stands only until the primary audio is next heard ([setForNow]). */
        var forNow: Float? = null

        /**
         * How loud its track was taken to be when a level set by hand became its offset, for
         * as long as the track hasn't shown that it gets that loud (see [keepHandLevel]); and
         * how much further under the primary audio than [offset] it is held for that by now,
         * which becomes part of [offset] (and worth saving) a piece at a time.
         */
        var handLoud: Float? = null
        var unsaved = 0f

        /** How far under the primary audio it is held right now. */
        val under: Float? get() = offset?.plus(unsaved)

        /** What [undoHand] puts back: how it was when the gesture under way began. */
        var before: Before? = null

        /** For how long both it and the primary audio have sounded since its level was set by hand: [ADOPT_MS] of that say how far under it is. */
        var pinnedMs = 0L

        /**
         * Where the balance aimed it at its last step under something, before its own level,
         * a level set by hand and the pace of its moves had their say: what a level set by hand
         * is measured against (see [setByHand]). Null while that isn't known.
         */
        var aim: Float? = null

        /** For how long it has been plainly too loud to have been turned down on purpose (see [ADOPT_SURE_DB]). */
        var sureMs = 0L

        /** Whether its next move is the user's own, and so made at once. */
        var jump = false

        /** Whether it was held already when the primary audio now playing began (see [FIRST_MS]); only gone by where there is no [prior]. */
        var wait = false

        /** Whether the user let it go ([release]): it isn't held again until the primary audio is next heard. */
        var free = false

        /** Whether it was put where it is before it played ([prime]), and hasn't played under the primary since. */
        var primed = false

        /** Where it was last held before the primary audio now playing began (see [EARLY_MS]); only gone by where there is no [prior]. */
        var anchor: Float? = null

        /** How long it has played under the primary while its offset is being found. */
        var adoptMs = 0L
    }

    /** A background app's offset and hold as a gesture on its level found them (see [beginHand]). */
    private class Before(
        val offset: Float?, val unsaved: Float, val handLoud: Float?, val gain: Float?, val last: Float?, val pin: Float?, val forNow: Float?,
        val down: Float,
    )

    private val apps = HashMap<String, Background>()

    /**
     * How many dB further under the primary audio than its offset every background app is
     * held: the user's choice of how loud the music stays (BalanceLevels: nothing for Normal,
     * more for Low and Lowest). The balance works as it always does, only with a lower aim.
     * An app's own offset is counted from here, so one that was put somewhere by hand keeps
     * its distance from the others when this changes.
     *
     * Changed while apps are held, they are in their new place at once: it is the user's
     * own doing, like a level set by hand.
     */
    var down: Float = if (down.isNaN()) 0f else down.coerceIn(MIN_DOWN_DB, MAX_DOWN_DB)
        set(value) {
            val to = if (value.isNaN()) 0f else value.coerceIn(MIN_DOWN_DB, MAX_DOWN_DB)
            val by = to - field
            field = to
            if (by == 0f) return
            // Held under sound heard a moment ago (or waiting for the next): where it is held
            // moves. On its way back up with nothing over it, it goes on up from where it is.
            val under = heardAt != NEVER && lastAt != NEVER && lastAt - heardAt in 0 until holdMs()
            for (app in apps.values) {
                fun moved(gain: Float) = (gain - by).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
                // Where it was last held, to start from the next time, is that much further
                // down too; and where it is held now, unless that is only for the moment.
                app.last = app.last?.let(::moved)
                app.anchor = app.anchor?.let(::moved)
                app.pin = app.pin?.let(::moved)
                app.aim = app.aim?.let(::moved)
                val gain = app.gain ?: continue
                if (app.forNow == null && (under || app.primed)) {
                    app.gain = moved(gain)
                    app.jump = true
                }
                // Never said to have been held above where it is (see [setForNow]).
                app.last = app.last?.coerceAtMost(app.gain ?: gain)
            }
        }

    /** How loud the primary audio's loud parts are; null before any was heard. */
    private var primary: Float? = null
    private var primaryQuietMs = 0L

    /** How long the primary audio now playing has been heard: its loudness is found quickly at first. */
    private var acquiredMs = 0L

    /**
     * How long the primary audio now playing has been heard, pauses in its first seconds
     * included (which [acquiredMs] waits out): for [EARLY_MS] of it, it isn't taken to be
     * much quieter than the last one was.
     */
    private var startedMs = 0L

    /** For how long readings in the primary's first seconds have been far under its estimate (see [ACQUIRE_QUIET_DB]); and whether this step waited on them. */
    private var acquireQuietFor = 0L
    private var acquireWaited = false

    /** For how long the primary audio now playing has only been as faint as sound gets, before its first real sound (see [FAINT_MS]). */
    private var faintMs = 0L

    /**
     * How loud the primary audio was found to be before the one now playing began: what this
     * one is taken to be like until it has been heard for a moment (see [tuck]). Null when
     * there was none before it.
     */
    private var prior: Float? = null

    /** Whether a player has started of which nothing was heard yet (see [primaryStarted]); and whether it is one that was heard a moment ago, playing on. */
    private var pending = false
    private var resumed = false

    /**
     * For how long nothing within [LOWER_DB] of the estimate was heard, and the highest and
     * the lowest that was heard lately in that time (see [moves]): a lower level that lasts and
     * goes up and down like speech is a quieter video, one that stands still is a room.
     */
    private var lowerMs = 0L
    private var lowerMost = Float.NEGATIVE_INFINITY
    private var lowerLeast = Float.POSITIVE_INFINITY

    /** For how much longer louder primary audio is caught up with quickly (see [setByHand]). */
    private var catchUpMs = 0L

    /**
     * How long the background stays held after the primary audio's last sound (see [holdMs]):
     * as long as that has sounded since the background was last let go; after a silence, what
     * was left of it plus what sounds from then (see [hearPrimary]); and no more than
     * [GONE_HOLD_MS] once the other app's player is gone ([primaryGone]).
     */
    private var soundedMs = 0L

    /**
     * When primary audio was last heard; when a room with nobody speaking in it was (see
     * [hearPrimary]: it counts as silence, but the video goes on); and how loud the primary
     * has been over about the last second.
     */
    private var heardAt = NEVER
    private var faintAt = NEVER
    private var recent: Float? = null

    /** Until when what is held stays held without primary audio being heard (see [step]). */
    private var graceUntil = NEVER

    /** Whether that moment was given and nothing was heard in it: it isn't given again for the same hold. */
    private var graceSpent = false

    private var lastAt = NEVER

    /** Whether an offset was set since this was last set to false: worth saving. */
    var changed = false

    /** Whether some app is on its way down by more than a little: the next step should come soon. */
    var hurry = false
        private set

    init {
        // What was saved may have been damaged: something that is no number is left out.
        for ((pkg, offset) in offsets) if (offset.isFinite()) app(pkg).offset = offset.coerceIn(MIN_OFFSET_DB, MAX_OFFSET_DB)
        for ((pkg, gain) in last) if (!gain.isNaN()) app(pkg).last = gain.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        // Without these, a song held well down would play at its own level after a restart of
        // the helper, too loud until the first steps had taken it down again.
        for (pkg in held) apps[pkg]?.let { it.gain = it.last }
    }

    private fun app(pkg: String) = apps.getOrPut(pkg) { Background() }

    /**
     * One step. [background]: every background app that plays (see [Sound]). [primaryDb]: the
     * level of everything else that plays, as it is heard before the phone's volume (null:
     * nothing else sounds, or it can't be measured). Returns the gain each of those apps is held
     * at, null for one that plays at its own level.
     */
    fun step(now: Long, background: Map<String, Sound>, primaryDb: Float?): Map<String, Float?> {
        val running = lastAt != NEVER && now - lastAt in 0..MAX_STEP_MS
        val dt = if (running) now - lastAt else 0L
        // Steps that come one at a time, far apart (a phone half asleep), stand for no time
        // in what is measured. For the way back up each stands for a little all the same:
        // an app held with nothing over it would never get there otherwise.
        val away = if (running || lastAt == NEVER) dt else (now - lastAt).coerceIn(0, MAX_STEP_MS)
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
            if (busy && !graceSpent && graceUntil == NEVER) graceUntil = now + GRACE_MS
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
                    soundedMs = HOLD_MS
                }
            }
        }
        val heard = heardAt != NEVER && now - heardAt in 0 until holdMs()
        val under = heard || (graceUntil != NEVER && graceUntil - now in 1..GRACE_MS)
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
            // Nothing is louder than full scale by more than a reading's error.
            val level = sound.level?.takeIf { it > GATE_DB }?.coerceAtMost(LOUDEST_DB)
            if (level != null) hear(app, level, dt) else if (sound.measured) app.silentMs += dt
            if (sound.own.isNaN()) {
                gains[pkg] = app.gain
                continue
            }
            val own = sound.own.coerceAtMost(MAX_GAIN_DB)
            gains[pkg] = when {
                own <= AppVolumes.MIN_DB -> when {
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
                under && !app.free -> tuck(app, own, level != null, sound.measured, p, primarySound != null, dt)
                else -> release(app, own, away)
            }
            // A move the user asked for is made in the step that follows, or not at all:
            // it doesn't wait for a later one to be made at once out of nowhere.
            app.jump = false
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
            // Both are heard for what they are: the music for a moment, the primary past its
            // first seconds (its loudness is still being found then, after every start and
            // every resume), and not on its way up to a sound that got louder a moment ago.
            val trusted = app.heardMs >= SETTLE_MS && acquiredMs >= ACQUIRE_MS && catchUpMs == 0L
            val pin = app.pin
            when {
                // Where the user put it is how far under it stays from now on: told for good
                // once both have sounded for [ADOPT_MS] since, and are heard for what they
                // are. An offset taken from a guess would have the music drift off
                // afterwards, and stay wrong for every song after. Until then it stays where
                // the hand put it.
                pin != null -> {
                    if (sounding && primarySounds) app.pinnedMs += dt
                    if (trusted && app.pinnedMs >= ADOPT_MS) {
                        setOffset(app, p - m - pin - down)
                        app.pin = null
                        // A track that hasn't shown yet that it gets as loud as it is taken
                        // to be: see [keepHandLevel] for what happens when it turns out not to.
                        val parts = loudParts(app)
                        app.handLoud = m.takeIf { parts == null || m > parts + PROVEN_DB }
                    }
                }
                app.offset != null -> Unit
                own >= 0f -> {
                    app.offset = DEFAULT_OFFSET_DB
                    changed = true
                }
                // Turned down by hand before it was a background app: that may be the very
                // relation the user wants, so it is taken as it is, once it can be told.
                sounding && primarySounds && trusted -> {
                    app.adoptMs += dt
                    val found = p - m - own
                    // Even turned down as it is, it is as loud as the other sound or louder,
                    // and has been for a second: no relation worth keeping, and no need to
                    // listen for ten seconds to say so while it plays over it.
                    app.sureMs = if (found < MIN_ADOPT_DB - ADOPT_SURE_DB) app.sureMs + dt else 0L
                    if (app.sureMs >= SURE_MS) {
                        app.offset = DEFAULT_OFFSET_DB
                        changed = true
                    } else if (app.adoptMs >= ADOPT_MS) {
                        // Kept as it is: its offset is what that comes to from where every
                        // app is held ([down]).
                        app.offset = if (found >= MIN_ADOPT_DB) (found - down).coerceIn(MIN_OFFSET_DB, MAX_OFFSET_DB) else DEFAULT_OFFSET_DB
                        changed = true
                    }
                }
            }
        }
        val offset = app.under?.plus(down)
        val computed = if (p == null || m == null || offset == null) null else {
            // The primary's first seconds are often its quietest (a fade in, the silence before
            // the first word), and the way back up is slow: for that long it isn't taken to
            // be much quieter than the last one was. In its very first moment (its first
            // sound is still filling the meter) it is taken to be just as loud: on a phone,
            // a video that resumed read 20 dB too quiet for a few steps, and the music went
            // 3 dB too far down for two seconds.
            // It is the primary's loudness that is held to the last one's, not the music's
            // gain to where it last was: the song may be another by now. (Held to its last
            // gain, a loud song that followed a quiet one while the video was paused played
            // 14 dB too loud into the video's first seconds.)
            val before = prior
            if (before != null) {
                val taken = when {
                    acquiredMs < FIRST_MS -> before
                    startedMs < EARLY_MS -> maxOf(p, before - EARLY_DROP_DB)
                    else -> p
                }
                taken - offset - m
            } else {
                // Nothing was heard before it (the helper has just started): where the music
                // was last held, or is taken to belong, is all there is to go by.
                val anchor = app.anchor ?: (own - FIRST_ANCHOR_DB)
                val floor = when {
                    acquiredMs < FIRST_MS -> anchor
                    startedMs < EARLY_MS -> anchor - EARLY_DROP_DB
                    else -> null
                }
                (p - offset - m).let { if (floor != null) maxOf(it, floor) else it }
            }
        }
        if (computed != null) app.aim = computed
        val forNow = app.forNow
        val target = when {
            app.pin != null -> app.pin
            forNow != null -> forNow
            computed == null -> app.gain // nothing to go by: it stays where it is, held or not
            // The primary's first moment says even less: an app that is held somewhere already
            // waits there for it, where nothing better is known.
            app.wait && prior == null && acquiredMs < FIRST_MS -> app.gain
            else -> computed
        } ?: return app.gain
        val to = target.coerceIn(minOf(MIN_GAIN_DB, own), own) // never louder than its own level
        val from = app.gain ?: own
        // What nobody hears move, and what the user moved, is there at once. An app that
        // isn't measured this moment may well be heard: it moves like one that is.
        val gain = if (app.jump || (!sounding && measured)) to else towards(from, to, dt)
        if (sounding && gain - to > HURRY_DB) hurry = true
        app.jump = false
        app.gain = gain
        // Where it is for now isn't where it belongs under something; but it is never said
        // to have been held above where it is (see [setForNow]).
        if (forNow == null || app.last.let { it == null || it > gain }) app.last = gain
        return gain
    }

    private fun setOffset(app: Background, offset: Float) {
        val to = offset.coerceIn(MIN_OFFSET_DB, MAX_OFFSET_DB)
        if (app.offset != to) changed = true
        app.offset = to
        app.unsaved = 0f
    }

    /** Nothing else has sounded for a while: [app] comes back up to its own level. */
    private fun release(app: Background, own: Float, dt: Long): Float? {
        val gain = app.gain ?: return null
        app.pin = null
        app.forNow = null
        app.jump = false
        app.adoptMs = 0
        app.sureMs = 0
        // Not waiting for anything any more: on its way up because nothing sounds over it.
        app.primed = false
        val next = gain + RELEASE_DB_PER_S * dt / 1000f
        app.gain = if (next >= own) null else next
        if (app.gain == null) app.aim = null
        return app.gain
    }

    private fun letGo(app: Background) {
        app.gain = null
        app.pin = null
        app.forNow = null
        app.aim = null
        app.jump = false
        app.primed = false
        app.adoptMs = 0
        app.sureMs = 0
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
     * one therefore takes a few minutes to come up the first time it is heard; the next
     * time, how loud it gets is known from its first second ([trackChanged]).
     */
    private fun hear(app: Background, sound: Float, dt: Long) {
        app.heardMs += dt
        // A silence, then sound: most likely the next track, for an app that doesn't say. Not
        // after less than a track's worth of sound, though: what plays in short pieces with
        // silences between would begin anew with each, and never get past its first half
        // minute, in which nothing comes down.
        if (app.silentMs >= TRACK_GAP_MS && !app.named && app.heardWhole >= GAP_TRACK_S) forgetTrack(app)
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
            sound >= level -> app.loud = level + (sound - level) * share(dt, RISE_MS)
            // A track's first half minute is its intro as often as not: it proves nothing yet.
            app.heardWhole < INTRO_S -> Unit
            else -> {
                // Down, slowly, as far as this track's loud parts as they are known so far.
                // What was known of it from before holds for its first minute (its intro),
                // or for most of it where its app says how long it is (an intro of three
                // minutes was turned up by 8 dB before its loud part otherwise); after that
                // the track speaks for itself, or one wrong memory would hold a radio
                // station or an hour's mix down for good.
                val holds = app.lengthS?.let { (it * KNOWN_HOLDS_SHARE).coerceIn(KNOWN_HOLDS_S.toFloat(), KNOWN_HOLDS_MOST_S) }
                    ?: KNOWN_HOLDS_S.toFloat()
                val before = app.known?.takeIf { app.heardWhole < holds }
                val to = maxOf(parts ?: sound, before ?: Float.NEGATIVE_INFINITY)
                if (to < level) app.loud = maxOf(to, level - FALL_DB_PER_S * dt / 1000f)
            }
        }
        keepHandLevel(app, parts)
    }

    /**
     * The user set [app]'s level while its track was taken to be louder than it has shown
     * itself to be (one that isn't known starts from a guess). They set it by what they heard,
     * and that was the track as it is: when the estimate comes down to it, the level they
     * chose stays, and what moves is the offset. Otherwise the music would creep up from where
     * it was put, all the way to its own level for a track 8 dB under the guess, and the
     * offset that was too small would stay for every track after.
     */
    private fun keepHandLevel(app: Background, parts: Float?) {
        val taken = app.handLoud ?: return
        val loud = app.loud ?: return
        if (loud < taken && app.offset != null) {
            app.unsaved += taken - loud
            app.handLoud = loud
            // Saved now and then, not at every step of the way.
            if (app.unsaved >= SAVE_SHIFT_DB) keepUnsaved(app)
        }
        // It has come down to what the track shows: from here on the track is known.
        if (parts != null && loud <= parts + PROVEN_DB) endHandLevel(app)
    }

    private fun endHandLevel(app: Background) {
        app.handLoud = null
        keepUnsaved(app)
    }

    /** What [app]'s offset has moved by without being marked as worth saving becomes part of it. */
    private fun keepUnsaved(app: Background) {
        val offset = app.offset
        if (offset != null && app.unsaved != 0f) {
            app.offset = (offset + app.unsaved).coerceIn(MIN_OFFSET_DB, MAX_OFFSET_DB)
            changed = true
        }
        app.unsaved = 0f
    }

    /** One more second of [app]'s track heard at [level]. */
    private fun count(app: Background, level: Float) {
        // An app that doesn't name its tracks, and plays them without a silence between,
        // has to forget the last one by itself, and sooner.
        val fade = if (app.track == null) UNNAMED_FADE else HEARD_FADE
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
        if (app.heardS < MIN_HEARD_S) return null
        var above = 0f
        for (i in app.heard.indices.reversed()) {
            above += app.heard[i]
            if (above >= app.heardS * LOUD_SHARE) return (HEARD_MIN_DB + i + 0.5f).coerceAtMost(0f)
        }
        return null
    }

    private fun forgetTrack(app: Background) {
        // A level set by hand on this track was set by what was heard of it: as much quieter
        // as the track has shown itself to be than it was taken to be (its loud parts as
        // heard, once there was enough of it to say), so much further under it belongs. The
        // estimate only comes down slowly: without this, a track that ended before it had
        // come all the way left every later one that much louder than the user set it.
        val taken = app.handLoud
        val parts = loudParts(app)
        if (taken != null && parts != null && app.heardWhole >= MIN_TRACK_S && taken > parts) app.unsaved += taken - parts
        endHandLevel(app)
        // A level set by hand a moment ago was set against the track that has ended: how far
        // under that was, as well as it could be told, is the offset (see [setByHand]), and
        // the next track is held by it.
        app.pin = null
        app.heard.fill(0f)
        app.heardS = 0f
        app.heardWhole = 0
        app.lengthS = null
        app.second = null
        app.secondMs = 0
        app.track = null
        app.known = null
    }

    private fun learned(app: Background): Learned? {
        val track = app.track ?: return null
        val parts = loudParts(app) ?: return null
        if (app.heardWhole < MIN_TRACK_S) return null
        val whole = app.heardWhole >= (app.lengthS?.times(WHOLE_SHARE) ?: WHOLE_S)
        return Learned(track, parts, whole)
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
    fun trackChanged(pkg: String, key: String?, known: Float?, lengthMs: Long? = null): Learned? {
        val app = app(pkg)
        val length = lengthMs?.takeIf { it > 0 }?.let { it / 1000f }
        if (key != null && key == app.track) {
            // Its app only said it again, perhaps with its length this time.
            if (length != null) app.lengthS = length
            return null
        }
        val ended = learned(app)
        // Only a track heard through says how loud this app's tracks get: three skipped in
        // their intros made the next one out to be 8 dB quieter than it was.
        if (ended != null && ended.whole) app.usual += USUAL_SHARE * (ended.loudDb - app.usual)
        forgetTrack(app)
        app.named = key != null
        app.track = key
        app.lengthS = length
        app.known = known?.takeIf { it.isFinite() }?.coerceIn(HEARD_MIN_DB, 0f)
        app.loud = app.known ?: app.loud?.let { maxOf(it, app.usual) }
        return ended
    }

    /** What [trackChanged] would return for [pkg]'s track if it ended now: for keeping it when the measuring stops. */
    fun trackSoFar(pkg: String): Learned? = apps[pkg]?.let(::learned)

    private fun hearPrimary(now: Long, heardDb: Float, dt: Long) {
        val estimate = primary
        var followed = false
        if (estimate != null && !pending && acquiredMs >= ACQUIRE_MS && primaryQuietMs >= PRIMARY_QUIET_MS &&
            heardDb < estimate - PRIMARY_QUIET_DB && heardDb <= PRIMARY_MIN_DB
        ) {
            // As faint as sound gets, long after the last word, and standing still: the room
            // the video was recorded in, with nobody speaking. That is as good as silence:
            // the music stays where it is for as long as it would without any sound, and
            // comes back up then. (Followed down, the music went from 21% to 2% while a
            // speaker said nothing for 20 s, and was half a minute coming back.) Something
            // that faint which goes up and down is a faint video, and is heard.
            lowerMs += dt
            if (lowerMs >= LOWER_SKIP_MS) moves(heardDb, dt)
            followed = true
            if (lowerMost - lowerLeast < LOWER_MOVES_DB) {
                // The video goes on all the same: when its speaker is back, that is no new
                // video to be found from scratch (see [REACQUIRE_GAP_MS]).
                faintAt = now
                return
            }
        }
        for (app in apps.values) {
            app.free = false
            app.forNow = null
        }
        graceSpent = false
        graceUntil = NEVER
        // Very faint sound counts as faint, not as fainter still: the music isn't taken to nothing.
        val sound = heardDb.coerceIn(PRIMARY_MIN_DB, 0f)
        val level = primary
        val known = heardAt != NEVER && now - heardAt in 0 until holdMs()
        // How loud the last primary was says something about this one for a while ([PRIOR_MS]).
        val stale = heardAt != NEVER && now - heardAt !in 0 until PRIOR_MS
        val resuming = pending && resumed
        if (pending) {
            pending = false
            resumed = false
            started(stale)
        }
        // Sound again after a silence longer than a pause in speech: likely something else.
        // (A room with nobody speaking in it is no such silence: the video went on.)
        if (known && now - maxOf(heardAt, faintAt) >= REACQUIRE_GAP_MS) {
            // What it holds the music for is counted anew, from what was left: a sound of a
            // second, 20 s after a long video ended, held it for another 30 otherwise. Not
            // for the player that was heard a moment ago, playing on: paused again, it is
            // given the time a pause always is.
            if (!resuming) soundedMs = (heardAt + holdMs() - now).coerceAtLeast(0)
            started(stale)
        }
        when {
            level == null || !known -> {
                // Something new plays. Its first reading is of a meter that is still filling
                // and says little; it is taken to be no quieter than the last one was until
                // more is heard, if that wasn't long ago.
                primary = if (level == null || stale) sound else maxOf(sound, level)
                started(stale)
                prior = level.takeIf { !stale }
            }
            // The quiet before its first word (see below): nothing is made of it.
            faint(heardDb) -> Unit
            // Its first seconds: found quickly, the music waits on it.
            acquiredMs < ACQUIRE_MS -> when {
                // Quickly from afar, that is. Close under what is heard, the estimate goes up
                // no faster than it comes down: it would end on the loudest word of the first
                // sentence otherwise, and the music with it, too loud until the slow way down
                // has put that right.
                sound >= level -> {
                    primary = level + (sound - level) * share(dt, if (sound - level > ACQUIRE_NEAR_DB) ACQUIRE_RISE_MS else ACQUIRE_FALL_MS)
                    acquireQuietFor = 0
                }
                // Far under it: a pause (the first sentence has them like any other), or a
                // meter still filling as the video resumes. Believed only if it lasts; and
                // its first seconds don't run out meanwhile, so that what comes after is
                // still found quickly. (Followed, a pause of a second at the end of those
                // seconds left the music 13 dB too quiet for ten more.)
                sound < level - ACQUIRE_QUIET_DB -> {
                    acquireQuietFor += dt
                    if (acquireQuietFor >= ACQUIRE_QUIET_MS) primary = level + (sound - level) * share(dt, ACQUIRE_FALL_MS) else acquireWaited = true
                }
                else -> {
                    primary = level + (sound - level) * share(dt, ACQUIRE_FALL_MS)
                    acquireQuietFor = 0
                }
            }
            // Louder than it was taken to be when a level was set by hand a moment ago.
            catchUpMs > 0 && sound > level -> {
                primary = level + (sound - level) * share(dt, ACQUIRE_RISE_MS)
                primaryQuietMs = 0
                notLower()
            }
            sound >= level -> {
                primary = level + (sound - level) * share(dt, PRIMARY_RISE_MS)
                primaryQuietMs = 0
                notLower()
            }
            sound >= level - PRIMARY_QUIET_DB -> {
                if (sound >= level - LOWER_DB) {
                    notLower()
                } else {
                    lowerMs += dt
                    if (lowerMs >= LOWER_SKIP_MS) moves(heardDb, dt)
                }
                // Nothing as loud as the estimate for a while, and what there is goes up and
                // down as speech does: a quieter video in the same player (after an
                // advertisement, a jingle), which nobody announced. It is believed quickly;
                // a room with nobody speaking stands still, and is followed as slowly as
                // ever. (Without this the music was 18 dB over the quieter video at first,
                // and more than 3 dB over it for 40 s.)
                val quieter = lowerMs >= LOWER_MS && lowerMost - lowerLeast >= LOWER_MOVES_DB
                primary = level + (sound - level) * share(dt, if (quieter) LOWER_FALL_MS else PRIMARY_FALL_MS)
                primaryQuietMs = 0
            }
            else -> {
                // A pause between sentences, or a quiet scene: believed only if it lasts.
                if (!followed) {
                    lowerMs += dt
                    if (lowerMs >= LOWER_SKIP_MS) moves(heardDb, dt)
                }
                primaryQuietMs += dt
                if (primaryQuietMs >= PRIMARY_QUIET_MS) primary = level + (sound - level) * share(dt, PRIMARY_FALL_MS)
            }
        }
        if (faint(heardDb)) {
            // As faint as sound gets, and nothing else was heard of it yet: the room before a
            // video's first word, far more often than the video. Its first seconds haven't
            // begun: the music waits where it was last held, and how loud the video is, is
            // looked for from its first real sound. (Counted as its first seconds, they were
            // over by the first word after three seconds of this, and the music was gone
            // for half a minute.)
            faintMs += dt
        } else {
            if (!acquireWaited) acquiredMs = (acquiredMs + dt).coerceAtMost(ACQUIRE_MS)
            startedMs = (startedMs + dt).coerceAtMost(EARLY_MS)
        }
        acquireWaited = false
        catchUpMs = (catchUpMs - dt).coerceAtLeast(0)
        soundedMs = (soundedMs + dt).coerceAtMost(HOLD_MS)
        recent = recent?.let { it + (sound - it) * share(dt, RECENT_MS) } ?: sound
        heardAt = now
    }

    /** Whether [heardDb] is still the quiet before the primary audio's first real sound (see [FAINT_MS]). */
    private fun faint(heardDb: Float): Boolean = heardDb <= PRIMARY_MIN_DB && acquiredMs < FIRST_MS && faintMs < FAINT_MS

    /** What was heard lately in a stretch under the estimate went from [lowerLeast] to [lowerMost]: each gives way slowly, so that it is the last seconds' and not a whole minute's. */
    private fun moves(heardDb: Float, dt: Long) {
        val gives = LOWER_FORGET_DB_PER_S * dt / 1000f
        lowerMost = maxOf(heardDb, lowerMost - gives)
        lowerLeast = minOf(heardDb, lowerLeast + gives)
    }

    private fun notLower() {
        lowerMs = 0
        lowerMost = Float.NEGATIVE_INFINITY
        lowerLeast = Float.POSITIVE_INFINITY
    }

    /**
     * Another app has just started to play, or to play again: how loud the primary audio is
     * now is found as quickly as the first time, from what it was. Without this the music
     * would follow a new, quieter video only over many seconds, and step on it meanwhile.
     *
     * It begins with the player's first sound, not here: a player that gives no sound (a
     * video on mute) would otherwise leave everything waiting for a first moment that never
     * comes, and a louder song that started meanwhile wasn't taken down. [resumed]: it is a
     * player that was heard a moment ago, playing on after a pause (see [hearPrimary]).
     */
    fun primaryStarted(resumed: Boolean = false) {
        pending = true
        this.resumed = resumed
    }

    /** What [primaryStarted] says, done at the first sound. [stale]: the last primary was heard too long ago to go by ([PRIOR_MS]). */
    private fun started(stale: Boolean) {
        prior = primary.takeIf { !stale }
        notLower()
        catchUpMs = 0
        acquiredMs = 0
        startedMs = 0
        faintMs = 0
        primaryQuietMs = 0
        acquireQuietFor = 0
        recent = null
        for (app in apps.values) {
            app.wait = app.gain != null
            app.anchor = app.last.takeIf { !stale }
        }
    }

    /**
     * The background apps are others now: what was heard as primary audio may have been one
     * of them, so it is forgotten, and heard anew if it still plays. What is held is given
     * the usual moment for that ([GRACE_MS]) before it is let go.
     */
    fun forgetPrimary(now: Long) {
        primary = null
        prior = null
        pending = false
        resumed = false
        catchUpMs = 0
        notLower()
        primaryQuietMs = 0
        acquiredMs = 0
        startedMs = 0
        faintMs = 0
        acquireQuietFor = 0
        soundedMs = 0
        heardAt = NEVER
        faintAt = NEVER
        recent = null
        for (app in apps.values) app.aim = null
        if (busy) graceUntil = now + GRACE_MS
    }

    /**
     * How long the background stays held after the primary audio went silent: as long as that
     * had sounded, within limits. A video paused for a moment changes nothing, and a sound of a
     * second doesn't keep the music down for half a minute.
     */
    private fun holdMs(): Long = soundedMs.coerceIn(MIN_HOLD_MS, HOLD_MS)

    /**
     * No other app has a player any more, not even a paused one: nothing is about to play on.
     * What is held under the last sound stays held for [GONE_HOLD_MS] of quiet at the most,
     * not for the half minute that a pause is given.
     */
    fun primaryGone() {
        soundedMs = soundedMs.coerceAtMost(GONE_HOLD_MS)
    }

    private fun towards(from: Float, to: Float, dt: Long): Float {
        val most = (if (to < from) DOWN_DB_PER_S else UP_DB_PER_S) * dt / 1000f
        return when {
            abs(to - from) <= most -> to
            to < from -> from - most
            else -> from + most
        }
    }

    /** Whether any app is held: there is something to keep stepping for, or to let go. */
    val busy: Boolean get() = apps.values.any { it.gain != null }

    /** The gain [pkg] is held at, or null when it plays at its own level. */
    fun held(pkg: String): Float? = apps[pkg]?.gain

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
    fun prime(pkgs: Collection<String>) {
        var any = false
        for (pkg in pkgs) {
            val app = apps[pkg] ?: continue
            app.free = false
            // Also one that was on its way back up when it stopped: under the next video
            // it would start as far up as it had got.
            val last = app.last
            if (app.offset != null && last != null && app.gain.let { it == null || it > last }) {
                app.gain = last
                app.primed = true
                any = true
            }
        }
        // There is a new reason to hold something: when the steps begin, what is held is
        // given its moment for that to be heard, whatever came of the last one.
        if (any) {
            graceSpent = false
            graceUntil = NEVER
        }
    }

    /**
     * Nothing plays any more: the apps that were only put somewhere ahead of playing ([prime])
     * and never played there are at their own level again. Nothing was heard over them, so
     * nothing is left to hold them for.
     */
    fun releasePrimed() {
        for (app in apps.values) if (app.primed) letGo(app)
    }

    /**
     * The user set [pkg] to [gainDb] while it was held: it is there at once, and how far under
     * the primary audio that is becomes its offset. As well as it can be told right now, so
     * that it isn't lost if nothing plays long enough to tell it better (by how far the hand
     * moved it from where it was held, or else from what is known of both sounds); and for
     * good as soon as both are heard for what they are (see [tuck]).
     */
    fun setByHand(pkg: String, gainDb: Float) {
        if (gainDb.isNaN()) return
        val app = app(pkg)
        val gain = gainDb.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        val held = app.gain
        val offset = app.under
        val aim = app.aim.takeIf { held != null }
        // Where it is held under the other: not a level it is at only for the moment.
        val belongs = if (app.forNow != null) app.last ?: held else held
        val p = primary
        val m = app.loud
        when {
            // As much further under (or closer) as the hand put it from where the balance was
            // aiming it: not from where it happened to be on its way there, or held at its own
            // level short of that.
            aim != null && offset != null -> setOffset(app, offset + (aim - gain))
            belongs != null && offset != null -> setOffset(app, offset - (gain - belongs))
            p != null && m != null -> setOffset(app, p - m - gain - down)
        }
        // The primary audio has just got louder than it is taken to be (the estimate follows
        // slowly): the user set this against what they hear now, so the estimate catches up
        // with that quickly before the level becomes an offset. Otherwise the music would
        // climb by the difference over the next half minute. Louder over the last second,
        // that is: one loud word is no louder video.
        val sound = recent
        if (p != null && sound != null && heardAt != NEVER && heardAt == lastAt && sound > p + CATCH_UP_DB) catchUpMs = CATCH_UP_MS
        // A track that hasn't shown yet how loud it gets: see [keepHandLevel] and [forgetTrack].
        val parts = loudParts(app)
        app.handLoud = m?.takeIf { parts == null || it > parts + PROVEN_DB }
        app.pinnedMs = 0
        app.pin = gain
        app.forNow = null
        app.gain = gain
        app.last = gain
        // In the primary's first seconds the music isn't taken far under where it was last
        // held (see [tuck]): that is here now.
        app.anchor = gain
        app.free = false
    }

    /**
     * The user turned [pkg] up to [gainDb] while nothing sounded over it: it plays there until
     * the primary audio is next heard, or is let go like any hold. How far under it belongs
     * doesn't change.
     */
    fun setForNow(pkg: String, gainDb: Float) {
        if (gainDb.isNaN()) return
        val app = app(pkg)
        val gain = gainDb.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        app.pin = null
        app.forNow = gain
        app.gain = gain
        // Never held above where it is said to have been held last: that is where a helper
        // that restarts puts it, and it must not come back louder than it was.
        if (app.last.let { it == null || it > gain }) app.last = gain
        app.free = false
    }

    /** A gesture on [pkg]'s level begins: how it is now is what [undoHand] puts back. */
    fun beginHand(pkg: String) {
        val app = app(pkg)
        app.before = Before(app.offset, app.unsaved, app.handLoud, app.gain, app.last, app.pin, app.forNow, down)
    }

    /**
     * The gesture on [pkg]'s level has come to something that sets no offset (muted, let go,
     * turned up for now, or back where it began): the offset is the one from before it again,
     * whatever the levels it passed through made of it, and so is where the app is held, if
     * it still is. (What comes next may move it again: a let-go, or a level for now.)
     */
    fun undoHand(pkg: String) {
        val app = apps[pkg] ?: return
        val before = app.before ?: return
        if (app.offset != before.offset) changed = true
        app.offset = before.offset
        app.unsaved = before.unsaved
        app.handLoud = before.handLoud
        app.pin = null
        app.forNow = null
        if (app.gain != null && before.gain != null) {
            // Where it was then, moved as everything held was if how loud the music stays was
            // changed meanwhile (see [down]).
            val by = down - before.down
            fun moved(gain: Float) = (gain - by).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
            app.gain = moved(before.gain)
            app.last = before.last?.let(::moved)
            app.pin = before.pin?.let(::moved)
            app.forNow = before.forNow
        }
    }

    /**
     * Where [pkg] is held under the other audio right now, not counting a level it was turned
     * up to only until that plays on ([setForNow]); null while it isn't held.
     */
    fun belongs(pkg: String): Float? {
        val app = apps[pkg] ?: return null
        val gain = app.gain ?: return null
        return if (app.forNow != null) app.last ?: gain else gain
    }

    /** [pkg] goes back to the offset every app starts with, at once if it is held. */
    fun resetOffset(pkg: String) {
        val app = app(pkg)
        if (app.offset != DEFAULT_OFFSET_DB) changed = true
        app.offset = DEFAULT_OFFSET_DB
        app.handLoud = null
        app.unsaved = 0f
        app.before = null
        app.pin = null
        app.forNow = null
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
    fun releaseAll() {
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
            val offset = app.under?.let { "held ${db(it + down)} dB under the rest" } ?: "offset not found yet"
            val how = when {
                app.pin != null -> " (set by hand)"
                app.forNow != null -> " (set by hand, for now)"
                else -> ""
            }
            val where = app.gain?.let { "at ${db(it)} dB$how" } ?: "at its own level"
            val parts = loudParts(app)?.let { ", this track's loud parts ${db(it)} dB over ${app.heardS.toInt()} s" } ?: ""
            val before = app.known?.let { ", known from before at ${db(it)} dB" } ?: ""
            "$pkg: loudness ${db(app.loud)} dB$parts$before, $offset, $where"
        }
        val ago = if (heardAt == NEVER) "never heard" else "last heard ${(now - heardAt) / 1000} s ago, holds for ${holdMs() / 1000} s"
        return lines + "primary audio: loudness ${db(primary)} dB, $ago"
    }

    companion object {
        private const val NEVER = Long.MIN_VALUE

        /** Steps further apart than this aren't smoothed over: the stepping had stopped. */
        const val MAX_STEP_MS = 2_000L

        /** Below this nothing is playing as far as the balance goes: digital silence and its like. */
        const val GATE_DB = -60f
        const val PRIMARY_GATE_DB = -65f

        /** The faintest the primary audio is taken to be. */
        const val PRIMARY_MIN_DB = -45f

        /**
         * How far under the primary audio a background app's loud parts are held unless the
         * user says otherwise. Found by ear: its owner liked a drum and bass track under a
         * talk "around 30%", which is this.
         */
        const val DEFAULT_OFFSET_DB = 4.5f

        /**
         * As far as an offset goes either way: every level the hand can set under any sound
         * there is has one within these (a held app at 1% under a loud video, one at full
         * level over the faintest), so that the level the user sets is the level they get.
         */
        const val MIN_OFFSET_DB = -60f
        const val MAX_OFFSET_DB = 100f

        /**
         * Sound at the last step this far above what the primary audio is taken to be, and a
         * level set by hand has the estimate follow louder sound for this long as quickly as
         * in a video's first seconds (see [setByHand]).
         */
        private const val CATCH_UP_DB = 4f
        private const val CATCH_UP_MS = 1_500L

        /** The loudest a background app's reading is taken to be. */
        private const val LOUDEST_DB = 6f

        /** No further than this above its loud parts as heard so far, a track has shown how loud it is (see [keepHandLevel]). */
        private const val PROVEN_DB = 0.05f

        /** An offset that follows a track's loudness down is saved each time it has moved this far. */
        private const val SAVE_SHIFT_DB = 0.5f

        /**
         * An app that was turned down by hand keeps that relation as its offset when it is at
         * least this far under the primary audio, found over this long of both playing; one
         * that is [ADOPT_SURE_DB] or more short of that needs no such time to be told. A
         * level set by hand while it is held takes as long to become its offset.
         */
        const val MIN_ADOPT_DB = 3f
        const val ADOPT_MS = 10_000L
        const val ADOPT_SURE_DB = 3f
        const val SURE_MS = 1_000L

        /** How long both have to have sounded before their loudness is taken for what it is. */
        const val SETTLE_MS = 1_500L

        /** The quietest a held app is played (1%), and the most any gain can be. */
        const val MIN_GAIN_DB = -40f
        const val MAX_GAIN_DB = AppVolumes.MAX_DB

        /**
         * A background app's loudness follows louder sound up this fast, and comes down no
         * faster than this (4 dB a minute), and only as far as its track's loud parts (see
         * [hear]).
         */
        const val RISE_MS = 500L
        const val FALL_DB_PER_S = 0.07f

        /** The levels a track's seconds are counted at: 1 dB steps from here up to full scale. */
        const val HEARD_MIN_DB = -60f
        private const val HEARD_STEPS = 61

        /**
         * A second heard three minutes ago counts half (so the loud parts of a track that
         * began loud are still its loud parts ten minutes on); for an app that never says
         * when its track changes, one heard a minute ago does: it has to forget the last
         * track by this alone, and still takes some three minutes over it.
         */
        private const val HEARD_FADE = 0.99616f
        private const val UNNAMED_FADE = 0.98851f

        /** A track's loud parts are its loudest tenth, told from this many seconds of it on. */
        private const val LOUD_SHARE = 0.1f
        private const val MIN_HEARD_S = 5f

        /** How loud the loud parts of music mostly are, as it is measured here: taken for a track nothing is known of yet. */
        const val USUAL_LOUD_DB = -14f

        /**
         * A track is remembered once this many seconds of it were heard, as at least that
         * loud; as that loud and no more once most of it was, or this much of one whose
         * length isn't known (see [Learned]).
         */
        const val MIN_TRACK_S = 30
        const val WHOLE_SHARE = 0.6f
        const val WHOLE_S = 150f

        /** For this many seconds from its start a track doesn't bring the estimate down at all. */
        const val INTRO_S = 30

        /**
         * For how much of a track what was known of it from before stands, before what is
         * heard of it does: this many seconds, or this share of its length where its app
         * says that, but no longer than the last.
         */
        const val KNOWN_HOLDS_S = 60
        const val KNOWN_HOLDS_SHARE = 0.6f
        const val KNOWN_HOLDS_MOST_S = 300f

        /** How much of the way an app's usual loudness goes to each track that ends. */
        private const val USUAL_SHARE = 0.3f

        /** A silence this long between sounds is the next track, for an app that doesn't name its tracks, after this many seconds of the one before. */
        const val TRACK_GAP_MS = 700L
        const val GAP_TRACK_S = 45

        /** How fast a held app's gain moves: down at once, up slowly; and back up when let go. */
        const val DOWN_DB_PER_S = 30f
        const val UP_DB_PER_S = 1.5f
        const val RELEASE_DB_PER_S = 2f

        /** Further than this above where it should be, an app is on its way down: see [hurry]. */
        const val HURRY_DB = 2f

        /**
         * The primary audio's loudness: not gone by in its first moment where there is something
         * better (see [tuck]), found within its first seconds, then slow both ways. Within
         * those seconds the estimate goes up quickly only while what is heard is more than
         * [ACQUIRE_NEAR_DB] above it; closer than that, as slowly as it comes down.
         */
        const val FIRST_MS = 500L
        const val ACQUIRE_MS = 3_000L
        const val ACQUIRE_RISE_MS = 300L
        const val ACQUIRE_FALL_MS = 1_500L

        /**
         * In those first seconds, readings this far under the estimate are a pause or a meter
         * still filling, and aren't believed before they have lasted this long (see
         * [hearPrimary]).
         */
        const val ACQUIRE_QUIET_DB = 10f
        const val ACQUIRE_QUIET_MS = 1_500L

        /**
         * How loud the last primary audio was goes for the next one if it was heard this
         * recently: the same sitting, as a rule, and loudness evened out by the apps (YouTube's
         * is). Longer ago it may be anything (a quiet podcast an hour after a loud video).
         */
        const val PRIOR_MS = 1_800_000L

        /** Over about this long "how loud the primary is right now" is taken, for [setByHand]: one loud word isn't a louder video. */
        private const val RECENT_MS = 500L
        const val ACQUIRE_NEAR_DB = 6f

        /**
         * For this long, sound no louder than [PRIMARY_MIN_DB] at the very start of the primary
         * audio is taken for the quiet before its first word: its first seconds begin with
         * its first real sound. Longer than that, and it is what plays.
         */
        const val FAINT_MS = 15_000L
        const val PRIMARY_RISE_MS = 10_000L
        const val PRIMARY_FALL_MS = 15_000L
        const val PRIMARY_QUIET_DB = 15f
        const val PRIMARY_QUIET_MS = 4_000L

        /**
         * Nothing within [LOWER_DB] of the estimate for [LOWER_MS], while what is heard goes
         * up and down by [LOWER_MOVES_DB] or more: a quieter video, followed down with
         * [LOWER_FALL_MS] in place of [PRIMARY_FALL_MS] (see [hearPrimary]). How much it
         * moves is taken from [LOWER_SKIP_MS] into such a stretch (the meter is still
         * emptying before), over about the last few seconds ([LOWER_FORGET_DB_PER_S]).
         */
        const val LOWER_DB = 4f
        const val LOWER_MS = 4_000L
        const val LOWER_FALL_MS = 4_000L
        const val LOWER_MOVES_DB = 8f
        const val LOWER_SKIP_MS = 600L
        const val LOWER_FORGET_DB_PER_S = 1.5f

        /** Silence this long before the primary audio sounds again, and it is found anew (see [started]). */
        const val REACQUIRE_GAP_MS = 4_000L

        /**
         * For this long after the primary audio began (its first [FIRST_MS]: not at all) it isn't
         * taken to be more than [EARLY_DROP_DB] quieter than the last one was, if that was
         * heard within [PRIOR_MS]. Without one to go by, a background app isn't taken more than
         * [EARLY_DROP_DB] under where it was last held, or, never held, [FIRST_ANCHOR_DB] under
         * its own level. (Twice as long was no better for a video that opens quietly, see
         * [FAINT_MS], and left the music 4 dB over a quieter video for its first six seconds.)
         */
        const val EARLY_MS = 3_000L
        const val EARLY_DROP_DB = 6f
        const val FIRST_ANCHOR_DB = 12f

        /** As far as [down] goes either way. */
        const val MIN_DOWN_DB = -6f
        const val MAX_DOWN_DB = 20f

        /** How long the background stays held after the primary audio's last sound (see [holdMs]); and the most once the other app's player is gone altogether. */
        const val MIN_HOLD_MS = 2_500L
        const val HOLD_MS = 30_000L
        const val GONE_HOLD_MS = 10_000L

        /** How long what was held when the steps began stays held without the primary being heard. */
        const val GRACE_MS = 3_000L

        /** How much of the way a value goes in [dt] ms when it follows with time constant [tau] ms. */
        private fun share(dt: Long, tau: Long): Float = (1.0 - exp(-dt.toDouble() / tau)).toFloat()

        /** Two sounds at once: their levels added as powers. Null stands for no sound. */
        fun sum(a: Float?, b: Float?): Float? = when {
            a == null -> b
            b == null -> a
            else -> (10 * log10(10.0.pow(a / 10.0) + 10.0.pow(b / 10.0))).toFloat()
        }
    }
}
