package io.github.channelramble.multiappaudio.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The sounds of the Music balance simulation ([MusicBalanceSimTest]): talks, songs, applause and
 * room tone as their loudness in every 20 ms, and the meter that reads them the way the phone's
 * does. Everything is made from fixed seeds, so every run of the simulation is the same run.
 *
 * What the numbers are set by is in docs/RESEARCH.md (a talk in YouTube over YouTube Music on a
 * Pixel, a reading a second): a talk read -15 to -22 dB while the speaker spoke and dipped to
 * -25 to -35 dB in pauses of 0.3 to 2 s; a drum and bass song's intro read about -26 dB, its
 * build-up -16.5, its drops -11 (single readings -10.5 to -12.5), its breaks -17 or -18 and its
 * ending -20; songs differed from -10 to -16 dB in their loud parts.
 */
internal const val FRAME_MS = 20L

/** The meter's window: its last 25 buffers, taken as 20 ms each (see LevelMeter). */
internal const val METER_FRAMES = 25

/** Below this the meter reads nothing (the visualizer's floor is -96 dB). */
internal const val METER_FLOOR_DB = -90f

internal fun powerOf(db: Float): Float = 10.0.pow(db / 10.0).toFloat()

internal fun dbOf(power: Double): Float = if (power <= 0.0) Float.NEGATIVE_INFINITY else (10 * log10(power)).toFloat()

/** SplitMix64: the same numbers from the same seed on any machine and with any library. */
internal class Rng(seed: Long) {
    private var s = seed + shift * 7_919L

    fun next(): Long {
        s += -0x61c8864680b583ebL
        var z = s
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }

    /** In [0, 1). */
    fun unit(): Float = (next() ushr 40).toFloat() / (1 shl 24).toFloat()

    fun between(a: Float, b: Float): Float = a + (b - a) * unit()

    fun below(n: Int): Int = ((next() ushr 33) % n).toInt()

    /** About normal, mean 0 and deviation 1. */
    fun gauss(): Float {
        val u = unit().coerceAtLeast(1e-7f)
        return (sqrt(-2.0 * ln(u.toDouble())) * cos(2 * PI * unit())).toFloat()
    }

    companion object {
        /** Other talks and other songs of the same kinds: every seed moved on by this much. 0 for the ones the report describes. */
        var shift = 0L
    }
}

/**
 * A sound: its power in every 20 ms ([power], 1 is full scale and 0 digital silence), whether
 * that moment is what it is about ([content]: a speaker's words, a song; not the pause between
 * two sentences or the room) and whether it is something passing that is louder than what it
 * is about ([event]: applause, a jingle).
 */
internal class Clip(val power: FloatArray, val content: BooleanArray, val event: BooleanArray = BooleanArray(power.size)) {

    val frames: Int get() = power.size
    val ms: Long get() = power.size * FRAME_MS

    /**
     * How loud it is (see [SimOracle.PRIMARY_PERCENTILE]). A part of a clip ([slice]) is as
     * loud as the whole: a video paused and played on is the same video.
     */
    val loudDb: Float by lazy { whole?.loudDb ?: SimOracle.loudness(this) }

    private var whole: Clip? = null

    /** The reading a meter that has been on all along gives at the end of frame [i]. */
    fun reading(i: Int): Float {
        var sum = 0.0
        val from = maxOf(0, i - METER_FRAMES + 1)
        for (k in from..i) sum += power[k]
        return dbOf(sum / (i - from + 1))
    }

    fun slice(fromMs: Long, toMs: Long = ms): Clip {
        val a = (fromMs / FRAME_MS).toInt().coerceIn(0, frames)
        val b = (toMs / FRAME_MS).toInt().coerceIn(a, frames)
        return Clip(power.copyOfRange(a, b), content.copyOfRange(a, b), event.copyOfRange(a, b)).also { it.whole = whole ?: this }
    }

    /** The same, [db] louder. */
    fun louder(db: Float): Clip {
        val g = powerOf(db)
        return Clip(FloatArray(frames) { power[it] * g }, content.copyOf(), event.copyOf())
    }

    /** This, then [next]. One clip: its loudness is that of all of it. */
    operator fun plus(next: Clip): Clip = Clip(power + next.power, content + next.content, event + next.event)

    /** [other] in place of what is here from [atMs] on: something passing, not what the clip is about. */
    fun with(other: Clip, atMs: Long): Clip {
        val out = Clip(power.copyOf(), content.copyOf(), event.copyOf())
        val at = (atMs / FRAME_MS).toInt()
        for (i in 0 until other.frames) {
            val k = at + i
            if (k >= frames) break
            out.power[k] = other.power[i]
            out.content[k] = false
            out.event[k] = true
        }
        return out
    }

    /** [other] sounding over this from [atMs] on, added to it. */
    fun under(other: Clip, atMs: Long): Clip {
        val out = Clip(power.copyOf(), content.copyOf(), event.copyOf())
        val at = (atMs / FRAME_MS).toInt()
        for (i in 0 until other.frames) {
            val k = at + i
            if (k >= frames) break
            out.power[k] += other.power[i]
            out.event[k] = true
        }
        return out
    }
}

/** A song: its sound, what its app calls it, and how loud its loud parts get over all of it. */
internal class Song(val name: String, val clip: Clip) {
    val ms: Long get() = clip.ms

    /** The level the loudest tenth of its seconds reaches: what a listener who knows the song would hold it by. */
    val loudDb: Float = SimOracle.loudParts(clip)
}

/** How long a speaker's pauses are: each kind with its chance and its shortest and longest, in ms. */
internal class Pauses(vararg val kinds: Triple<Float, Int, Int>) {
    fun next(rng: Rng): Int {
        var pick = rng.unit() * kinds.sumOf { it.first.toDouble() }.toFloat()
        for ((chance, shortest, longest) in kinds) {
            pick -= chance
            if (pick <= 0f) return rng.between(shortest.toFloat(), longest.toFloat()).toInt()
        }
        return kinds.last().second
    }

    companion object {
        /** A talk on a stage: half the pauses a breath, a third between sentences, the rest for effect. */
        val TALK = Pauses(Triple(0.50f, 150, 400), Triple(0.35f, 400, 1_000), Triple(0.13f, 1_000, 2_000), Triple(0.02f, 2_000, 3_500))

        /** Someone reading into a microphone: hardly ever more than a breath. */
        val DENSE = Pauses(Triple(0.70f, 120, 300), Triple(0.26f, 300, 700), Triple(0.04f, 700, 1_200))

        /** Someone thinking aloud: long silences are part of it. */
        val SLOW = Pauses(Triple(0.35f, 200, 500), Triple(0.35f, 500, 1_500), Triple(0.20f, 1_500, 4_000), Triple(0.10f, 4_000, 8_000))
    }
}

/** One part of a song: [s] seconds that go from [fromDb] to [db]; [beat] is how much of the drums is in it. */
internal class Part(val s: Float, val db: Float, val fromDb: Float = db, val beat: Float = 1f)

internal object SimSignals {

    /**
     * How loud the talk is, and how far under it its room: with these a reading a second runs
     * from -14 to -37 dB, most of them -15 to -22 while the speaker speaks, and the engine's
     * estimate stays between -17.5 and -21 dB, as on the phone.
     */
    const val TALK_DB = -19f
    const val ROOM_UNDER_DB = 17.5f

    /**
     * [ms] of someone speaking: the phrases of [voice] one after another with a speaker's pauses
     * between them, each phrase a little louder or quieter than the last ([phraseDb]) and the
     * whole drifting by [driftDb] over half a minute, in a room whose own sound is [roomUnderDb]
     * under the speech (null: a studio, digital silence between the words). Its loudness is
     * put at [levelDb] exactly (see [Clip.loudDb]).
     */
    fun speech(
        seed: Long, ms: Long, levelDb: Float = TALK_DB, voice: List<FloatArray> = SimSpeech.LECTURER, pauses: Pauses = Pauses.TALK,
        roomUnderDb: Float? = ROOM_UNDER_DB, phraseDb: Float = 1.2f, driftDb: Float = 1f,
    ): Clip {
        val rng = Rng(seed)
        val n = (ms / FRAME_MS).toInt()
        val power = FloatArray(n)
        val content = BooleanArray(n)
        var phrase = rng.below(voice.size)
        val phase1 = rng.between(0f, (2 * PI).toFloat())
        val phase2 = rng.between(0f, (2 * PI).toFloat())
        var at = 0
        while (at < n) {
            val levels = voice[phrase++ % voice.size]
            val gain = rng.gauss().coerceIn(-2.5f, 2.5f) * phraseDb
            for (level in levels) {
                if (at >= n) break
                val t = at * FRAME_MS / 1000f
                val drift = driftDb * (sin(2 * PI * t / 23f + phase1) + sin(2 * PI * t / 61f + phase2)).toFloat() / 1.4f
                power[at] = if (level <= SimSpeech.SILENT) 0f else powerOf(level + gain + drift)
                content[at] = true
                at++
            }
            at += pauses.next(rng) / FRAME_MS.toInt()
        }
        val dry = Clip(power, content)
        val scale = powerOf(levelDb - SimOracle.loudness(dry))
        for (i in 0 until n) power[i] *= scale
        if (roomUnderDb != null) {
            val room = room(seed + 1, ms, levelDb - roomUnderDb)
            for (i in 0 until n) power[i] += room.power[i]
            // The room adds a little to what the meter reads of the speaker: taken off again.
            val rest = powerOf(levelDb - SimOracle.loudness(Clip(power, content)))
            for (i in 0 until n) power[i] *= rest
        }
        return Clip(power, content)
    }

    /** [ms] of a room with nobody speaking: about [db], never quite still. */
    fun room(seed: Long, ms: Long, db: Float, wobbleDb: Float = 1.5f): Clip {
        val rng = Rng(seed)
        val n = (ms / FRAME_MS).toInt()
        val slow = wander(rng, n, everyFrames = 100, db = wobbleDb)
        return Clip(FloatArray(n) { powerOf(db + slow[it] + rng.gauss().coerceIn(-2f, 2f) * 0.7f) }, BooleanArray(n))
    }

    /**
     * [ms] of applause, laughter or the like at about [db]: up within [attackMs], and down
     * again over its last [decayMs].
     */
    fun burst(seed: Long, ms: Long, db: Float, attackMs: Long = 300, decayMs: Long = 1_500, wobbleDb: Float = 1.5f): Clip {
        val rng = Rng(seed)
        val n = (ms / FRAME_MS).toInt()
        val slow = wander(rng, n, everyFrames = 25, db = wobbleDb)
        val attack = (attackMs / FRAME_MS).toInt().coerceAtLeast(1)
        val decay = (decayMs / FRAME_MS).toInt().coerceAtLeast(1)
        return Clip(
            FloatArray(n) { i ->
                val shape = minOf(1f, (i + 1f) / attack, (n - i).toFloat() / decay)
                powerOf(db + slow[i] + rng.gauss().coerceIn(-2f, 2f) - 25f * (1f - shape))
            },
            BooleanArray(n),
        )
    }

    /** A sound that is all content from its first moment to its last, steady at [db]: a tone, a jingle, noise from a test player. */
    fun steady(seed: Long, ms: Long, db: Float, wobbleDb: Float = 0.5f): Clip {
        val rng = Rng(seed)
        val n = (ms / FRAME_MS).toInt()
        val slow = wander(rng, n, everyFrames = 100, db = wobbleDb)
        return Clip(FloatArray(n) { powerOf(db + slow[it] + rng.gauss().coerceIn(-2f, 2f) * 0.5f) }, BooleanArray(n) { true })
    }

    /**
     * A film at night: people speaking at [speechDb] for a quarter to half a minute, then a
     * quarter of a minute to a minute of nothing but the scene, between [quietDb] and 10 dB
     * under that. What it is about is what is said.
     */
    fun film(seed: Long, ms: Long, speechDb: Float = -25f, quietDb: Float = -35f): Clip {
        val rng = Rng(seed)
        val n = (ms / FRAME_MS).toInt()
        val power = FloatArray(n)
        val content = BooleanArray(n)
        var at = 0
        var part = 0
        while (at < n) {
            val talks = part % 2 == 0
            val length = ((if (talks) rng.between(15f, 40f) else rng.between(20f, 60f)) * 1000 / FRAME_MS).toInt().coerceAtMost(n - at)
            val scene = room(seed + 31L * part + 7, length * FRAME_MS, quietDb - rng.between(0f, 10f), wobbleDb = 2.5f)
            if (talks) {
                val said = speech(seed + 31L * part, length * FRAME_MS, speechDb, roomUnderDb = null, pauses = Pauses.TALK)
                for (i in 0 until length) {
                    power[at + i] = said.power[i] + scene.power[i]
                    content[at + i] = said.content[i]
                }
            } else {
                for (i in 0 until length) power[at + i] = scene.power[i]
            }
            at += length
            part++
        }
        return Clip(power, content)
    }

    /**
     * A song of [parts] at [bpm] beats a minute. Each part's level is the level a meter reads
     * over it; within it the sound goes with the beat (a hit on every beat that rings out, as
     * far as the part has drums) and wanders by [wobbleDb] from bar to bar, as music does.
     */
    fun song(name: String, seed: Long, bpm: Float, parts: List<Part>, wobbleDb: Float = 0.8f): Song {
        val rng = Rng(seed)
        val n = parts.sumOf { (it.s * 1000 / FRAME_MS).toInt() }
        val power = FloatArray(n)
        val slow = wander(rng, n, everyFrames = 125, db = wobbleDb)
        val beatFrames = 60_000f / bpm / FRAME_MS
        var at = 0
        for (part in parts) {
            val length = (part.s * 1000 / FRAME_MS).toInt()
            var made = 0.0
            var meant = 0.0
            for (i in 0 until length) {
                val level = part.fromDb + (part.db - part.fromDb) * i / length
                val phase = ((at + i) / beatFrames) % 1f
                // A hit that is 5 dB over the part's level and 4 dB under it by the next one.
                val beat = part.beat * (9f * exp(-phase * 3f) - 4f)
                power[at + i] = powerOf(level + beat + slow[at + i] + rng.gauss().coerceIn(-2f, 2f) * 0.8f)
                made += power[at + i]
                meant += powerOf(level)
            }
            val scale = (meant / made).toFloat()
            for (i in 0 until length) power[at + i] *= scale
            at += length
        }
        return Song(name, Clip(power, BooleanArray(n) { true }))
    }

    /**
     * A drum and bass track as it measured on the phone: a long quiet intro, a build-up, the
     * drop, a break, the drop again and an ending. [dropDb] is where its drops sit.
     */
    fun drumAndBass(name: String = "dnb", seed: Long = 11, dropDb: Float = -11f): Song = song(
        name, seed, bpm = 174f,
        parts = listOf(
            Part(40f, dropDb - 15f, beat = 0.3f), Part(20f, dropDb - 5.5f, fromDb = dropDb - 9f, beat = 0.7f),
            Part(70f, dropDb), Part(40f, dropDb - 6.5f, beat = 0.4f), Part(60f, dropDb), Part(20f, dropDb - 9f, beat = 0.5f),
        ),
    )

    /** A song with verses and choruses, its choruses at [loudDb]; [quietDb] is how far under them its quietest parts are. */
    fun verseChorus(name: String, seed: Long, loudDb: Float, bpm: Float = 120f, quietDb: Float = 8f): Song = song(
        name, seed, bpm,
        parts = listOf(
            Part(15f, loudDb - quietDb, beat = 0.4f), Part(40f, loudDb - 3f, beat = 0.8f), Part(30f, loudDb),
            Part(35f, loudDb - 3f, beat = 0.8f), Part(30f, loudDb), Part(20f, loudDb - quietDb * 0.75f, beat = 0.5f),
            Part(35f, loudDb), Part(12f, loudDb - 20f, fromDb = loudDb - 4f, beat = 0.6f),
        ),
    )

    /** A song that is as loud from its first bar to its last. */
    fun even(name: String, seed: Long, db: Float, s: Float, bpm: Float = 128f): Song = song(name, seed, bpm, listOf(Part(s, db)))

    /** Something that wanders smoothly within [db] either way, changing direction every [everyFrames]. */
    private fun wander(rng: Rng, n: Int, everyFrames: Int, db: Float): FloatArray {
        val knots = FloatArray(n / everyFrames + 2) { rng.between(-db, db) }
        return FloatArray(n) { i ->
            val k = i / everyFrames
            val f = (i % everyFrames).toFloat() / everyFrames
            val smooth = (1 - cos(PI * f).toFloat()) / 2
            knots[k] * (1 - smooth) + knots[k + 1] * smooth
        }
    }
}

/**
 * What a level meter on a session reads (see LevelMeter): the RMS of the last half second of
 * what has gone through it since it was put on, nothing below its floor.
 */
internal class SimMeter(power: FloatArray) {
    private val sums = DoubleArray(power.size + 1)

    init {
        for (i in power.indices) sums[i + 1] = sums[i] + power[i]
    }

    /** The reading at [now] of a meter that was put on at [since]; its window is [frames] of 20 ms (25 mix buffers are half a second on a fast mixer, a whole one on a deep-buffer thread). */
    fun read(now: Long, since: Long = 0, frames: Int = METER_FRAMES): Float? {
        val end = (now / FRAME_MS).toInt().coerceAtMost(sums.size - 1)
        val start = maxOf(end - frames, ((since + FRAME_MS - 1) / FRAME_MS).toInt(), 0)
        if (end <= start) return null
        return dbOf((sums[end] - sums[start]) / (end - start)).takeIf { it >= METER_FLOOR_DB }
    }
}

/** What is true of the sounds, which the balance has to find out: how loud a talk is, and a song's loud parts. */
internal object SimOracle {

    /**
     * How loud a talk is, is where this share of the meter's readings lies while the speaker
     * speaks. Set by the engine the owner has listened to and likes: under a talk in a quiet
     * room its estimate comes to rest there, whatever the speaker's pauses are like (see
     * MusicBalanceSimTest.theRoomUnderTheSpeaker). So an engine that is as far under a talk
     * as that one, is right by this; what is scored is how well it stays there.
     */
    const val PRIMARY_PERCENTILE = 40

    /** How loud [clip] is: see [Clip.loudDb]. */
    fun loudness(clip: Clip): Float {
        val readings = ArrayList<Float>()
        for (i in 0 until clip.frames) if (clip.content[i] && !clip.event[i]) readings += clip.reading(i)
        return percentile(readings, PRIMARY_PERCENTILE)
    }

    /** The level the loudest tenth of [clip]'s seconds reaches. */
    fun loudParts(clip: Clip): Float {
        val perSecond = (1000 / FRAME_MS).toInt()
        val seconds = ArrayList<Float>()
        var at = 0
        while (at + perSecond <= clip.frames) {
            var sum = 0.0
            for (i in at until at + perSecond) sum += clip.power[i]
            seconds += dbOf(sum / perSecond)
            at += perSecond
        }
        return percentile(seconds, 90)
    }

    fun percentile(values: List<Float>, percent: Int): Float {
        require(values.isNotEmpty()) { "nothing to take a percentile of" }
        val sorted = values.sorted()
        return sorted[((sorted.size - 1) * percent / 100f).toInt()]
    }
}
