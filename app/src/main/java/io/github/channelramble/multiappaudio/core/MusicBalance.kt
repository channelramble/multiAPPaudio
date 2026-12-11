package io.github.channelramble.multiappaudio.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/**
 * Music balance: holds an app that plays in the background (music, usually) at a steady loudness
 * under whatever else plays, so that it stays audible without stepping on it.
 *
 * The user marks an app as a background app and sets its level as before. From then on the app
 * plays at that level plus a correction (its trim) worked out here, from two things measured
 * while the apps play (see [LevelMeter] for what is measured where):
 *
 * * **How loud the background app's own sound is.** Songs differ by several dB, which the user
 *   had to even out by hand. A louder song is taken down and a quieter one brought up, to the
 *   loudness the app had over the first minute its balance was on (its reference). So the
 *   balance itself changes nothing at first, and the level the user set keeps meaning what it
 *   meant.
 * * **How loud everything else is** (the primary audio: the video, the podcast, the game). A
 *   quieter one takes the background down with it and a louder one lets it come up, by
 *   [FOLLOW] of the difference from the first primary heard, within limits.
 *
 * Loudness here is the level of the loud parts: an estimate that follows the measured level up
 * within half a second and comes down over many seconds, and that waits before it believes a
 * much quieter stretch at all. A song's quiet intro or break therefore isn't turned up into the
 * loud part that follows, and the pauses in speech don't count as a quieter video. The trim
 * moves the same way: down at once when the background gets too loud, up slowly.
 *
 * What it can't do: know a song before it plays. The first second of a much louder song is
 * heard too loud, and a much quieter song takes half a minute to come all the way up.
 *
 * All levels are in dB; times are elapsedRealtime milliseconds. Pure arithmetic, so it can be
 * tested without a phone. Not thread-safe: the service's thread only.
 */
class MusicBalance(refs: Map<String, Float> = emptyMap(), primaryRef: Float? = null, trims: Map<String, Float> = emptyMap()) {

    private class Background(var ref: Float?) {
        /** How loud its loud parts are; null before its first sound. */
        var level: Float? = null

        /** The correction in effect. */
        var trim = 0f

        /** How long it has sounded while its reference was being found. */
        var soundedMs = 0L

        /** How long its sound has been much quieter than [level]. */
        var quietMs = 0L
    }

    private val apps = HashMap<String, Background>()

    /** How loud the primary audio's loud parts are; null before any was heard. */
    private var primary: Float? = null
    private var primaryRef: Float? = primaryRef
    private var primarySoundedMs = 0L
    private var primaryQuietMs = 0L
    private var primaryAbsentMs = 0L

    private var lastAt = NEVER

    /** Whether a reference was found since this was last set to false: worth saving. */
    var changed = false

    init {
        // What was saved: each app's reference, and the trim it was last held at. Without the
        // trim, a song held well down would play at the level alone after a restart, too loud
        // until the first steps had taken it down again.
        for ((pkg, ref) in refs) {
            apps[pkg] = Background(ref).also {
                it.soundedMs = CALIBRATE_MS
                it.trim = (trims[pkg] ?: 0f).coerceIn(MIN_TRIM_DB, MAX_TRIM_DB)
            }
        }
    }

    /**
     * One step. [background]: each background app that plays, with its sound's level as the app
     * makes it (null: nothing came through this moment). [primaryDb]: the level of everything
     * else that plays, as it is heard before the phone's volume (null: nothing else plays, or it
     * can't be measured). Returns each of those apps' trim.
     */
    fun step(now: Long, background: Map<String, Float?>, primaryDb: Float?): Map<String, Float> {
        // After a long gap (the steps had stopped) there is nothing to smooth over.
        val dt = if (lastAt == NEVER) 0L else (now - lastAt).takeIf { it in 0..MAX_STEP_MS } ?: 0L
        lastAt = now
        hearPrimary(primaryDb?.takeIf { it > PRIMARY_GATE_DB }, dt)
        val lift = lift()
        val trims = HashMap<String, Float>()
        for ((pkg, reading) in background) {
            val app = apps.getOrPut(pkg) { Background(null) }
            // Between songs and while it's paused nothing is learned and nothing moves.
            val sound = reading?.takeIf { it > GATE_DB }
            if (sound != null) {
                hear(app, sound, dt)
                val level = app.level
                val ref = app.ref
                if (level != null && ref != null) {
                    app.trim = towards(app.trim, (ref - level + lift).coerceIn(MIN_TRIM_DB, MAX_TRIM_DB), dt)
                }
            }
            trims[pkg] = app.trim
        }
        return trims
    }

    private fun hear(app: Background, sound: Float, dt: Long) {
        val level = app.level
        when {
            level == null -> app.level = sound
            sound >= level -> {
                app.level = level + (sound - level) * share(dt, RISE_MS)
                app.quietMs = 0
            }
            sound >= level - QUIET_DB -> {
                app.level = level + (sound - level) * share(dt, FALL_MS)
                app.quietMs = 0
            }
            else -> {
                // Much quieter: a break in the song, most likely. Believed only if it lasts.
                app.quietMs += dt
                if (app.quietMs >= QUIET_HOLD_MS) app.level = level + (sound - level) * share(dt, FALL_MS)
            }
        }
        val heard = app.level ?: return
        if (app.soundedMs < CALIBRATE_MS) {
            // Its reference is the loudest it gets while the balance is new: nothing is turned
            // down in that time, so what plays then goes on sounding as it did.
            app.soundedMs += dt
            app.ref = maxOf(app.ref ?: heard, heard)
            if (app.soundedMs >= CALIBRATE_MS) changed = true
        }
    }

    private fun hearPrimary(sound: Float?, dt: Long) {
        val level = primary
        if (sound == null) {
            // Gone for a while: what it was says less and less about what comes next.
            primaryAbsentMs += dt
            val ref = primaryRef
            if (primaryAbsentMs >= ABSENT_MS && level != null && ref != null) primary = level + (ref - level) * share(dt, RELAX_MS)
            return
        }
        primaryAbsentMs = 0
        when {
            level == null -> primary = sound
            sound >= level -> {
                primary = level + (sound - level) * share(dt, PRIMARY_RISE_MS)
                primaryQuietMs = 0
            }
            sound >= level - PRIMARY_QUIET_DB -> {
                primary = level + (sound - level) * share(dt, PRIMARY_FALL_MS)
                primaryQuietMs = 0
            }
            else -> {
                // A pause between sentences, or a quiet scene: believed only if it lasts.
                primaryQuietMs += dt
                if (primaryQuietMs >= PRIMARY_HOLD_MS) primary = level + (sound - level) * share(dt, PRIMARY_FALL_MS)
            }
        }
        if (primaryRef == null) {
            primarySoundedMs += dt
            if (primarySoundedMs >= SETTLE_MS) {
                primaryRef = primary
                changed = true
            }
        }
    }

    /** What the primary audio's loudness adds to every background app's trim. */
    private fun lift(): Float {
        val level = primary ?: return 0f
        val ref = primaryRef ?: return 0f
        return ((level - ref) * FOLLOW).coerceIn(MIN_LIFT_DB, MAX_LIFT_DB)
    }

    private fun towards(from: Float, to: Float, dt: Long): Float {
        val most = (if (to < from) DOWN_DB_PER_S else UP_DB_PER_S) * dt / 1000f
        return when {
            abs(to - from) <= most -> to
            to < from -> from - most
            else -> from + most
        }
    }

    /** [pkg]'s trim as of the last step it was in; 0 for an app that hasn't been in one. */
    fun trim(pkg: String): Float = apps[pkg]?.trim ?: 0f

    /** [pkg]'s balance starts afresh: it was just turned on, so its reference is found anew. */
    fun reset(pkg: String) {
        apps.remove(pkg)
    }

    /** Only [pkgs] are background apps now: the rest is forgotten. */
    fun keep(pkgs: Set<String>) {
        apps.keys.retainAll(pkgs)
    }

    /** The primary audio is to be learned anew: the balance as a whole was just turned on. */
    fun resetPrimary() {
        primary = null
        primaryRef = null
        primarySoundedMs = 0
        primaryQuietMs = 0
        primaryAbsentMs = 0
    }

    /** Every app's trim as it stands, to be saved with [refs]. */
    fun trims(): Map<String, Float> = apps.mapValues { it.value.trim }

    /** The references found so far, to be saved and passed in again after a restart. */
    fun refs(): Map<String, Float> {
        val found = HashMap<String, Float>()
        for ((pkg, app) in apps) {
            val ref = app.ref
            if (ref != null && app.soundedMs >= CALIBRATE_MS) found[pkg] = ref
        }
        return found
    }

    fun primaryRef(): Float? = primaryRef

    /** What it holds, for problem reports. */
    fun summary(): List<String> {
        fun db(v: Float?) = if (v == null) "?" else "%.1f".format(v)
        val lines = apps.entries.sortedBy { it.key }.map { (pkg, app) ->
            val finding = if (app.soundedMs < CALIBRATE_MS) ", finding its reference" else ""
            "$pkg: loudness ${db(app.level)} dB, reference ${db(app.ref)} dB, trim ${"%+.1f".format(app.trim)} dB$finding"
        }
        return lines + "primary audio: loudness ${db(primary)} dB, reference ${db(primaryRef)} dB, lift ${"%+.1f".format(lift())} dB"
    }

    companion object {
        private const val NEVER = Long.MIN_VALUE

        /** Steps further apart than this aren't smoothed over: the stepping had stopped. */
        const val MAX_STEP_MS = 2_000L

        /** Below this nothing is playing as far as the balance goes: digital silence and its like. */
        const val GATE_DB = -60f
        const val PRIMARY_GATE_DB = -65f

        /** A background app's loudness follows its sound up this fast, and down this slowly. */
        const val RISE_MS = 500L
        const val FALL_MS = 15_000L

        /** Sound this much below its loudness is a quiet stretch, believed after [QUIET_HOLD_MS]. */
        const val QUIET_DB = 12f
        const val QUIET_HOLD_MS = 5_000L

        /** How long a background app has to sound before its reference stands. */
        const val CALIBRATE_MS = 60_000L

        /** The trim's limits, and how fast it moves: down at once, up slowly. */
        const val MIN_TRIM_DB = -24f
        const val MAX_TRIM_DB = 18f
        const val DOWN_DB_PER_S = 12f
        const val UP_DB_PER_S = 1.5f

        /** The primary audio's loudness: slower both ways, speech has pauses and scenes change. */
        const val PRIMARY_RISE_MS = 4_000L
        const val PRIMARY_FALL_MS = 8_000L
        const val PRIMARY_QUIET_DB = 15f
        const val PRIMARY_HOLD_MS = 4_000L

        /** How long the first primary has to sound before it becomes the reference. */
        const val SETTLE_MS = 5_000L

        /** After this long without primary audio its loudness drifts back to the reference. */
        const val ABSENT_MS = 20_000L
        const val RELAX_MS = 20_000L

        /** How much of the primary's change the background follows, and how far. */
        const val FOLLOW = 0.7f
        const val MIN_LIFT_DB = -9f
        const val MAX_LIFT_DB = 6f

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
