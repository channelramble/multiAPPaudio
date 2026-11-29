package io.github.channelramble.multiappaudio.core

/**
 * Why an app shows "Can't adjust": its audio doesn't take the volume effect (see
 * AppVolumes.blockedPackages). The advice depends on the cause, and closing and reopening the app
 * only helps with one of them.
 */
enum class Blocked {
    /**
     * Low-latency audio (an AAudio MMAP track, as many games use): Android allows no effect on it
     * (AudioFlinger checkEffectCompatibility_l), so it can never be adjusted.
     */
    LOW_LATENCY,

    /** Another sound app, such as an equalizer, took over the effect on the app's audio. */
    TAKEN_OVER,

    /**
     * Refused right after the helper restarted, while the app's audio still holds the effect the
     * helper had before; it goes away when the app lets go of its audio.
     */
    AFTER_RESTART;

    companion object {
        /**
         * What the App volume panel says about [apps] (name to cause, null where it isn't known),
         * one sentence per cause; null when there are none.
         */
        fun advice(apps: List<Pair<String, Blocked?>>): String? {
            if (apps.isEmpty()) return null
            return apps.groupBy({ it.second }, { it.first }).entries
                .sortedBy { it.key?.ordinal ?: Blocked.entries.size } // known causes first
                .joinToString(" ") { (cause, names) -> sentence(cause, names) }
        }

        private fun sentence(cause: Blocked?, names: List<String>): String {
            val who = names.dropLast(1).joinToString(", ").let { if (it.isEmpty()) names.last() else "$it and ${names.last()}" }
            val one = names.size == 1
            val them = if (one) "it" else "them"
            return when (cause) {
                LOW_LATENCY -> "$who ${if (one) "uses" else "use"} low-latency audio, which can't take a volume " +
                    "effect. Use ${if (one) "its" else "their"} own volume setting instead."
                TAKEN_OVER -> "Another sound app, such as an equalizer, has taken over the volume control on $who. " +
                    "Turn that app off to adjust $them here."
                AFTER_RESTART -> "The volume control can't reach $who yet. Closing and reopening $them fixes this."
                null -> "The volume control can't reach $who. Closing and reopening $them usually fixes this, " +
                    "unless ${if (one) "it uses" else "they use"} low-latency audio, as many games do, or an " +
                    "equalizer app has taken over."
            }
        }
    }
}
