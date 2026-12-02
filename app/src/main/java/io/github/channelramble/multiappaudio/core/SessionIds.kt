package io.github.channelramble.multiappaudio.core

/**
 * Which audio session ids other apps were handed between two of this app's own.
 *
 * AudioFlinger hands out session ids in order, one counter for the whole phone, each 8 above the
 * last (AudioFlinger::nextUniqueId: the low three bits say what kind of id it is). An app gets
 * one when it builds a player (ExoPlayer: one per player instance, kept for every track it then
 * plays), and AudioManager.generateAudioSessionId() gives this app the next one. So the ids
 * between the one it got last time and the one it gets now are exactly those handed to others
 * in between, one of them maybe to an app that is about to play (see AppVolumes.expect).
 */
object SessionIds {
    private const val STEP = 8

    /** Further back than this the ids are old news, and a gap that large more likely a restarted audio server. */
    private const val MAX_BACK = 6

    /**
     * The ids handed out after [previous] (this app's last own id; 0 or less if it has none)
     * and before [newest] (its own id of just now), oldest first, the last [MAX_BACK] at most.
     * Without a previous id, only the one right before [newest]. Empty when the two don't fit the
     * counter described above, in which case nothing can be told.
     */
    fun between(previous: Int, newest: Int): List<Int> {
        if (newest <= STEP) return emptyList()
        if (previous <= 0 || previous >= newest) return listOf(newest - STEP)
        if ((newest - previous) % STEP != 0) return emptyList()
        val first = maxOf(previous + STEP, newest - MAX_BACK * STEP)
        return (first until newest step STEP).toList()
    }
}
