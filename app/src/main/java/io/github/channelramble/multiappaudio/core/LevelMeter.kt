package io.github.channelramble.multiappaudio.core

import android.media.audiofx.Visualizer

/**
 * How loud one audio session plays, for Music balance. Split from [LevelMeters], which decides
 * which sessions get one, so that bookkeeping can be tested without a phone.
 */
interface LevelMeter {
    /**
     * The level of the last moments, in dB below full scale (0 is the loudest there is), or null
     * when nothing came through. Throws once the meter no longer works: the audio server
     * restarted, or another app's meter on the same session took it over.
     */
    fun read(): Float?

    fun release()
}

fun interface LevelMeterFactory {
    /** A meter on [session]. Throws when Android refuses one there. */
    fun create(session: Int): LevelMeter
}

/**
 * Android's [Visualizer] used as a level meter: it reports the RMS of what passed through it
 * over its last 25 buffers (0.1 to 0.5 s, by the phone's buffer size).
 *
 * Where it sits decides what it measures (EffectVisualizer.cpp, Effects.cpp, Threads.cpp;
 * android16-release). It is the first effect on its session whatever was put there before it.
 * On a session that has this app's volume effect, that effect holds the session's volume (it is
 * the chain's volume controller: the mixer passes the sound in at full level and the effect
 * applies the volume last), so the meter reads the app's sound as the app made it, before its
 * level here, its own volume and the phone's volume. On a session without, the mixer has applied
 * all the volume already, and the meter reads the sound as it goes out.
 *
 * Android asks for the RECORD_AUDIO permission to create one, on any session: a visualizer can
 * also hand out the sound's waveform. This meter never asks for that, only for the level, and
 * nothing here touches the microphone. The check is for the permission alone (not for the app
 * being in front), and it starts no recording, so no microphone indicator shows.
 */
class VisualizerMeter(session: Int) : LevelMeter {

    private val visualizer = Visualizer(session)
    private val measured = Visualizer.MeasurementPeakRms()

    init {
        try {
            status("setMeasurementMode", visualizer.setMeasurementMode(Visualizer.MEASUREMENT_MODE_PEAK_RMS))
            status("setEnabled", visualizer.setEnabled(true))
        } catch (t: Throwable) {
            runCatching { visualizer.release() }
            throw t
        }
    }

    override fun read(): Float? {
        status("getMeasurementPeakRms", visualizer.getMeasurementPeakRms(measured))
        return dbOf(measured.mRms)
    }

    override fun release() {
        runCatching { visualizer.setEnabled(false) }
        runCatching { visualizer.release() }
    }

    private fun status(what: String, status: Int) {
        if (status != Visualizer.SUCCESS) throw IllegalStateException("$what returned $status")
    }

    companion object {
        /**
         * What the visualizer reports in millibels as dB, or null for its floor: -9600 stands for
         * silence, and for "nothing has passed through for two seconds".
         */
        fun dbOf(millibels: Int): Float? = if (millibels <= SILENCE_MB) null else millibels / 100f

        private const val SILENCE_MB = -9500

        val FACTORY = LevelMeterFactory { session -> VisualizerMeter(session) }
    }
}

/**
 * Which sessions have a [LevelMeter], kept in line with the sessions that should have one. A
 * session Android refuses a meter on is tried again later, less and less often: a low-latency
 * or direct session never takes one, and asking costs a call into the audio server each time.
 *
 * Not thread-safe: the service's thread only.
 */
class LevelMeters(private val factory: LevelMeterFactory, private val log: EventLog) {

    private class Metered(val pkg: String, val meter: LevelMeter, val since: Long)

    private class Refusal(val pkg: String) {
        var attempts = 0
        var retryAt = 0L
    }

    private val meters = HashMap<Int, Metered>()
    private val refusals = HashMap<Int, Refusal>()

    /**
     * Meters exactly the sessions in [wanted] (session id to the app that plays there): the new
     * ones get a meter, the ones no longer in it lose theirs. [now] is elapsedRealtime.
     */
    fun sync(wanted: Map<Int, String>, now: Long) {
        for (session in meters.keys.filter { it !in wanted }) release(session)
        refusals.keys.retainAll(wanted.keys)
        for ((session, pkg) in wanted) {
            if (session in meters || meters.size >= MAX_METERS) continue
            val refusal = refusals[session]
            if (refusal != null && now < refusal.retryAt) continue
            try {
                meters[session] = Metered(pkg, factory.create(session), now)
                refusals.remove(session)
            } catch (t: Throwable) {
                val r = refusal ?: Refusal(pkg).also { refusals[session] = it }
                r.attempts++
                r.retryAt = now + (RETRY_MS shl (r.attempts - 1).coerceAtMost(RETRY_MAX_SHIFT))
                if (r.attempts == 1) log.add("balance", "$pkg: can't measure session $session (${EventLog.brief(t)})")
            }
        }
    }

    /**
     * Each metered session's level right now, for the ones something came through. A meter that
     * no longer works is dropped; the next [sync] puts a new one on.
     */
    fun read(): Map<Int, Float> {
        val levels = HashMap<Int, Float>()
        for ((session, m) in meters.entries.toList()) {
            try {
                m.meter.read()?.let { levels[session] = it }
            } catch (t: Throwable) {
                log.add("balance", "${m.pkg}: lost the meter on session $session (${EventLog.brief(t)})")
                release(session)
            }
        }
        return levels
    }

    /** The app metered on [session], or null. */
    fun appOn(session: Int): String? = meters[session]?.pkg

    /** When [session] got its meter (as [sync]'s now), or null without one. */
    fun since(session: Int): Long? = meters[session]?.since

    /**
     * Takes off meters a stopped helper left on [sessions] (see LeftoverEffects): a new one on
     * the same session takes the old one over, and letting go of that removes both.
     */
    fun clearLeftovers(sessions: Collection<Int>) {
        var cleared = 0
        for (session in sessions) {
            if (session <= 0 || session in meters) continue
            runCatching { factory.create(session).release() }.onSuccess { cleared++ }
        }
        if (cleared > 0) log.add("balance", "took off $cleared meter(s) a stopped helper had left behind")
    }

    /** The metered sessions and the apps that play there. */
    fun sessions(): Map<Int, String> = meters.mapValues { it.value.pkg }

    /** The sessions Android refused a meter on, of those last asked for. */
    fun refused(): Set<Int> = refusals.keys.toSet()

    /** The apps among [pkgs] that play only on sessions Android refused a meter on. */
    fun unmeasured(pkgs: Set<String>): Set<String> =
        refusals.values.mapTo(HashSet()) { it.pkg }.filterTo(HashSet()) { it in pkgs } - meters.values.mapTo(HashSet()) { it.pkg }

    fun count(): Int = meters.size

    fun releaseAll() {
        for (session in meters.keys.toList()) release(session)
        refusals.clear()
    }

    private fun release(session: Int) {
        meters.remove(session)?.meter?.release()
    }

    private companion object {
        /** Most sessions metered at once: a few apps, a few players each. */
        const val MAX_METERS = 8
        const val RETRY_MS = 5_000L
        const val RETRY_MAX_SHIFT = 5 // tops out at a few minutes
    }
}
