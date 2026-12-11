package io.github.channelramble.multiappaudio.core

import android.content.Context

/**
 * Finds gain effects that no app holds anymore, in `dumpsys media.audio_flinger`.
 *
 * When this helper's process dies without releasing its effects (Force stop, Stop in Quick
 * Settings' active apps, a crash, an update, Clear storage), AudioFlinger keeps each of them on the
 * other app's session, enabled and at its last gain, until that app closes its audio: the effect
 * was created pinned to a session the app holds, and EffectHandle's destructor disconnects with
 * unpinIfLast=false. The dump still lists such an effect, with "0 Clients". A live app's effect
 * always has at least one client, so an equalizer app that is running is never mistaken for one.
 * [AppVolumes.adoptLeftovers] then takes each one over or puts it back to 100%.
 */
object LeftoverEffects {
    /** DynamicsProcessing's effect type (AudioEffect.EFFECT_TYPE_DYNAMICS_PROCESSING). */
    private const val DYNAMICS_PROCESSING = "7261676f-6d75-7369-6364-28e2fd3ac39e"

    // EffectChain::dump and EffectBase::dump.
    private val CHAIN = Regex("""^\s*\d+ effects for session (-?\d+)\s*$""")
    private val EFFECT = Regex("""^\s*Effect ID \d+:\s*$""")
    private val TYPE = Regex("""^\s*- TYPE: (\S+)\s*$""")
    private val CLIENTS = Regex("""^\s*(\d+) Clients:\s*$""")

    /** The visualizer's effect type (Visualizer.TYPE): Music balance's meters. */
    private const val VISUALIZER = "e46b26a0-dddd-11db-8afd-0002a5d5c51b"

    /** Sessions (app sessions only, never the global ones) carrying a DynamicsProcessing effect with no clients. */
    fun parse(audioFlingerDump: String): Set<Int> = parse(audioFlingerDump, DYNAMICS_PROCESSING)

    /**
     * The same for visualizers: meters a stopped helper left on apps' sessions. They change
     * nothing that is heard, but they stay in the way of a session's low-latency path, so they
     * are taken off too.
     */
    fun parseMeters(audioFlingerDump: String): Set<Int> = parse(audioFlingerDump, VISUALIZER)

    private fun parse(audioFlingerDump: String, wanted: String): Set<Int> {
        val found = HashSet<Int>()
        var session = 0
        var dynamics = false
        for (line in audioFlingerDump.lineSequence()) {
            val chain = CHAIN.find(line)
            if (chain != null) {
                session = chain.groupValues[1].toIntOrNull() ?: 0
                dynamics = false
                continue
            }
            if (EFFECT.containsMatchIn(line)) {
                dynamics = false
                continue
            }
            val type = TYPE.find(line)
            if (type != null) {
                dynamics = type.groupValues[1].equals(wanted, ignoreCase = true)
                continue
            }
            val clients = CLIENTS.find(line) ?: continue
            if (dynamics && session > 0 && clients.groupValues[1] == "0") found += session
        }
        return found
    }

    /** What a stopped helper left behind: sessions with its gain effect, and sessions with its meter. */
    class Found(val gains: Set<Int>, val meters: Set<Int>)

    /** Reads AudioFlinger's dump (needs DUMP) and parses it. Blocking; null if it can't be read. */
    fun find(context: Context): Found? =
        AudioDump.raw(context, AudioDump.AUDIO_FLINGER)?.let { Found(parse(it), parseMeters(it)) }
}
