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
 * over its last 25 buffers of the output thread it is on (EffectVisualizer.cpp): about half a
 * second on a mixer thread (on the emulator, 25 x 1088 frames at 48 kHz), up to a second on a
 * deep-buffer one. A session that has just begun to sound therefore reads low for that long,
 * by how much of the window is still silence; a paused one is fed silence, and "-9600" means
 * silence, or that nothing has passed for two seconds.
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
 * A meter that stops working is put on again at once, the first time; one that keeps being
 * lost (another app's visualizer on the same session takes it over each time) is left alone
 * for a while.
 *
 * Not thread-safe: the service's thread only.
 */
class LevelMeters(private val factory: LevelMeterFactory, private val log: EventLog) {

    private class Metered(val pkg: String, val meter: LevelMeter, val since: Long)

    /** A session without a meter that should have one: Android refused it [attempts] times, or it was [lost]. */
    private class Refusal(val pkg: String) {
        var attempts = 0
        var retryAt = 0L
        var lost = 0
        var lostAt = 0L
    }

    private val meters = HashMap<Int, Metered>()
    private val refusals = HashMap<Int, Refusal>()

    /** The sessions last asked for, the ones that matter most first. */
    private var wanted: Map<Int, String> = emptyMap()

    /** How many meters were put on so far: a scan that led to one has found something (see ScanScheduler). */
    var attachments = 0
        private set

    /**
     * Meters the sessions in [wanted] (session id to the app that plays there, the ones that
     * matter most first): the new ones get a meter, the ones no longer in it lose theirs. No
     * more than [MAX_METERS] at once: the first of [wanted] get them. [now] is elapsedRealtime.
     */
    fun sync(wanted: Map<Int, String>, now: Long) {
        this.wanted = LinkedHashMap(wanted)
        val keep = wanted.keys.take(MAX_METERS).toSet()
        for (session in meters.keys.filter { it !in keep }) release(session)
        refusals.keys.retainAll(wanted.keys)
        attach(now)
    }

    /**
     * Tries the sessions again that should have a meter and have none, where it is time to:
     * between scans, so that a meter lost or refused under a video that plays on is back
     * without waiting for something else to start or stop. Returns whether one went on.
     */
    fun retry(now: Long): Boolean = meters.size < minOf(wanted.size, MAX_METERS) && attach(now)

    private fun attach(now: Long): Boolean {
        var any = false
        for ((session, pkg) in wanted.entries.take(MAX_METERS)) {
            if (session in meters) continue
            val refusal = refusals[session]
            if (refusal != null && now < refusal.retryAt) continue
            try {
                meters[session] = Metered(pkg, factory.create(session), now)
                attachments++
                any = true
                when {
                    refusal == null -> Unit
                    refusal.lost == 0 -> refusals.remove(session)
                    else -> refusal.attempts = 0 // how often it was lost stays counted: see [read]
                }
            } catch (t: Throwable) {
                val r = refusal ?: Refusal(pkg).also { refusals[session] = it }
                r.attempts++
                r.retryAt = now + (RETRY_MS shl (r.attempts - 1).coerceAtMost(RETRY_MAX_SHIFT))
                if (r.attempts == 1) log.add("balance", "$pkg: can't measure session $session (${EventLog.brief(t)})")
            }
        }
        return any
    }

    /**
     * Each metered session's level right now, for the ones something came through. A meter that
     * no longer works is dropped; [retry] or the next [sync] puts a new one on, unless it
     * keeps happening. [now] is elapsedRealtime.
     */
    fun read(now: Long = 0L): Map<Int, Float> {
        val levels = HashMap<Int, Float>()
        for ((session, m) in meters.entries.toList()) {
            try {
                m.meter.read()?.let { levels[session] = it }
            } catch (t: Throwable) {
                release(session)
                val r = refusals.getOrPut(session) { Refusal(m.pkg) }
                if (now - r.lostAt > LOST_WINDOW_MS) r.lost = 0
                r.lost++
                r.lostAt = now
                // Once is an accident (the audio server restarted, the session moved). Again
                // within the minute, something else wants that session's visualizer: it can
                // have it for a while, since taking it back each time stops theirs.
                val again = r.lost > 1
                r.retryAt = if (again) now + LOST_RETRY_MS else now
                log.add(
                    "balance",
                    "${m.pkg}: lost the meter on session $session (${EventLog.brief(t)})" +
                        if (again) "; leaving it alone for ${LOST_RETRY_MS / 60_000} min" else "",
                )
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

    /** The sessions without a meter that should have one (refused, or lost), of those last asked for. */
    fun refused(): Set<Int> = refusals.keys.filterTo(HashSet()) { it !in meters }

    /** The apps among [pkgs] that play only on sessions that should have a meter and have none. */
    fun unmeasured(pkgs: Set<String>): Set<String> =
        refusals.filterKeys { it !in meters }.values.mapTo(HashSet()) { it.pkg }.filterTo(HashSet()) { it in pkgs } -
            meters.values.mapTo(HashSet()) { it.pkg }

    /** The apps whose sessions got no meter because more play at once than there are meters. */
    fun crowdedOut(): Set<String> = wanted.entries.drop(MAX_METERS).mapTo(HashSet()) { it.value } - meters.values.mapTo(HashSet()) { it.pkg }

    fun count(): Int = meters.size

    fun releaseAll() {
        for (session in meters.keys.toList()) release(session)
        refusals.clear()
        wanted = emptyMap()
    }

    private fun release(session: Int) {
        meters.remove(session)?.meter?.release()
    }

    companion object {
        /** Most sessions metered at once: a few apps, a few players each. */
        const val MAX_METERS = 8
        private const val RETRY_MS = 5_000L
        private const val RETRY_MAX_SHIFT = 5 // tops out at a few minutes

        /** A meter lost again within this long of the last time is left alone for [LOST_RETRY_MS]. */
        private const val LOST_WINDOW_MS = 60_000L
        private const val LOST_RETRY_MS = 300_000L
    }
}
