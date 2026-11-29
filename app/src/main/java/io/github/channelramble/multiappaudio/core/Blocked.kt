package io.github.channelramble.multiappaudio.core

/**
 * What the App volume panel says about apps that show "Can't adjust", by why their level isn't
 * reaching their audio ([AppVolumes.Block], from AppVolumes.blockReasons). Closing and reopening
 * an app helps with only one of the causes, and nothing here can help with another, so each cause
 * gets its own advice.
 */
object Blocked {

    /**
     * The advice for [apps] (name to cause, null where it isn't known): a sentence or two per
     * cause, naming its apps, known causes first. Null when there are none.
     */
    fun advice(apps: List<Pair<String, AppVolumes.Block?>>): String? {
        if (apps.isEmpty()) return null
        return apps.groupBy({ it.second }, { it.first }).entries
            .sortedBy { it.key?.ordinal ?: Int.MAX_VALUE }
            .joinToString(" ") { (cause, names) -> sentence(cause, names) }
    }

    private fun sentence(cause: AppVolumes.Block?, names: List<String>): String {
        val who = names.dropLast(1).joinToString(", ").let { if (it.isEmpty()) names.last() else "$it and ${names.last()}" }
        val one = names.size == 1
        val them = if (one) "it" else "them"
        return when (cause) {
            // An equalizer app's effect of the same kind won the session (AudioFlinger gives it to
            // the newest of equal priority), and App volume took it back once already.
            AppVolumes.Block.TAKEN_OVER -> "Another sound app, such as an equalizer, has taken over the volume " +
                "control on $who. Turn its effect off for $who to adjust $them here."
            // SoundPool's tracks list no session of their own (up to Android 16), so there's
            // nothing to put an effect on.
            AppVolumes.Block.NO_SESSION -> "$who ${if (one) "plays" else "play"} through a shared sound player " +
                "(SoundPool), which Android doesn't let other apps adjust. Use ${if (one) "its" else "their"} own " +
                "volume setting instead."
            // Low-latency (MMAP or fast) audio never takes an effect; right after the helper
            // restarts, the effect it left pinned on the session can refuse it for a while.
            AppVolumes.Block.REFUSED -> "Android refuses the volume effect on $who: low-latency audio, as many " +
                "games use, can't take one, and right after an update or a restart it can be refused for a while. " +
                "Closing and reopening $who sometimes helps."
            null -> "The volume control can't reach $who. Closing and reopening $them usually fixes this, unless " +
                "${if (one) "it uses" else "they use"} low-latency audio, as many games do, or an equalizer app has " +
                "taken over."
        }
    }
}
