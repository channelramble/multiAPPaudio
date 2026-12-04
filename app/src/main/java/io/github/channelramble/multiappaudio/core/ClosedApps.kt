package io.github.channelramble.multiappaudio.core

/**
 * Tells when an app that has a level of its own has closed, for "back to 100% when it closes".
 *
 * Closed means its process is gone: swiped away and ended, force-stopped, or cleared out by
 * Android after a while in the background. What an app can see of that without special access is
 * AudioFlinger's list of its clients ([AudioDump.Clients]): every process that has used audio
 * and is still alive, with its uid. So an app is running while its uid is in that list, and has
 * closed when it isn't. An app that has started again but made no sound yet isn't in it either,
 * and rightly counts as closed: the process that played at that level is gone.
 *
 * Where the list can't speak for an app, its level stays:
 *
 * * Its level was set while it wasn't in the list: an app that hasn't played yet in this
 *   process, listed in the panel for its media session. It may be running, so it counts as
 *   closed only once that media session is gone too, or after it was seen in a list and left.
 * * It has a player and still isn't in the list: its sound is played for it by another process
 *   (Android's media player service). Its level stays until the user resets it.
 * * The audio server has started anew, which empties the list until each app next uses audio:
 *   an app missing from it then may well be running. Every app has to be seen in a list again
 *   before leaving it means anything.
 * * The list has no uids, or the app can't be found.
 *
 * Not thread-safe: the service's thread only.
 */
class ClosedApps {
    /** Apps whose level was set while they weren't in the list, until they are seen in one. */
    private val unseen = HashSet<String>()

    /** Apps missing from the list since the audio server restarted, until they are seen in one. */
    private val unproven = HashSet<String>()

    /** Apps seen with a player while not in the list. */
    private val unlisted = HashSet<String>()

    /** The apps in the list at the last look; null before the first. */
    private var running: Set<String>? = null

    private var lastPids: Set<Int> = emptySet()
    private var lastServer: Int? = null

    /**
     * A control set [pkg]'s level just now. True when the app wasn't in the last list, so that
     * the caller looks again soon: if it runs, it should be seen running before it closes.
     */
    fun levelSet(pkg: String): Boolean {
        if (running?.contains(pkg) == true) return false
        unseen += pkg
        return true
    }

    /**
     * The apps among [adjusted] that have closed, going by [clients]. [uidOf] gives an installed
     * app's uid (null when it can't be found), [playing] the apps with a player right now, and
     * [sessions] the apps with a media session, or null when media sessions can't be read.
     */
    fun look(
        adjusted: Set<String>,
        uidOf: (String) -> Int?,
        clients: AudioDump.Clients,
        playing: Set<String>,
        sessions: Set<String>?,
    ): Set<String> {
        unseen.retainAll(adjusted)
        unproven.retainAll(adjusted)
        unlisted.retainAll(adjusted)
        val appIds = clients.uids?.mapTo(HashSet()) { it % PER_USER } ?: return emptySet()
        val restarted = serverRestarted(clients)
        val nowRunning = HashSet<String>()
        val closed = HashSet<String>()
        for (pkg in adjusted) {
            val listed = uidOf(pkg)?.let { it % PER_USER in appIds }
            when {
                listed == true -> {
                    nowRunning += pkg
                    unseen -= pkg
                    unproven -= pkg
                    unlisted -= pkg
                }
                pkg in playing -> {
                    nowRunning += pkg
                    unlisted += pkg
                }
                restarted -> unproven += pkg
                listed == null || pkg in unlisted || pkg in unproven -> Unit
                // Never seen running: what listed it was its media session, so that decides.
                pkg in unseen && (sessions == null || pkg in sessions) -> Unit
                else -> closed += pkg
            }
        }
        running = nowRunning
        return closed
    }

    /**
     * Whether the audio server looks to have started anew since the last look: its own process
     * in the list is another one, or most of the processes that were in the list are gone at
     * once (apps come and go a few at a time; Android's own processes stay).
     */
    private fun serverRestarted(clients: AudioDump.Clients): Boolean {
        val before = lastPids
        val serverBefore = lastServer
        lastPids = clients.pids
        lastServer = clients.server
        if (before.isEmpty()) return false
        if (serverBefore != null && clients.server != serverBefore) return true
        return clients.pids.count { it in before } * 2 < before.size
    }

    private companion object {
        /** Android's uid range per user: an app has the same uid within it in every profile. */
        const val PER_USER = 100_000
    }
}
