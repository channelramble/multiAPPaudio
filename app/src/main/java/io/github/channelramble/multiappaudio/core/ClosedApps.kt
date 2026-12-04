package io.github.channelramble.multiappaudio.core

/**
 * Tells when an app that has a level of its own has closed, for "back to 100% when it closes".
 *
 * Closed means its process is gone: swiped away and ended, force-stopped, or cleared out by
 * Android after a while in the background. Android tells no app that another one has closed,
 * and without special access an app can't list the running ones. What it can see is
 * AudioFlinger's list of its clients ([AudioDump.Clients]): every process that has used audio
 * and is still alive, with its uid. So an app has closed when none of its processes is in that
 * list any more. An app that has started again without a sound yet isn't in it either, and
 * rightly counts as closed: the process that played at that level is gone. So does an app that
 * is in the list with other processes than at the last look and none of the same: it closed and
 * was opened again in between.
 *
 * The list only knows processes that have used audio, so where something else shows that the
 * app runs, or the list can't speak for it, the level stays:
 *
 * * **It has a media session** (readable with notification access). That covers an app that is
 *   open and hasn't played yet, and one whose sound comes from a helper process of its own that
 *   it ends and starts again (a browser, some players) while the app itself stays: new
 *   processes don't mean "closed in between" for an app that had its media session all along.
 * * **Its level was set just now** and it hasn't been seen in a list since: whatever closed
 *   before, the user chose this level for the app as it is now.
 * * **It has a player and still isn't in the list**: its sound is played for it by another
 *   process (Android's media player service). Its level stays until the user resets it.
 * * **The audio server has started anew**, which empties the list until each app next uses
 *   audio: an app missing from it then may well be running. It has to be seen in a list again
 *   before leaving it means anything.
 * * The list has no uids, or the app can't be found.
 *
 * An app that keeps its audio in a helper process can still lose its level while it's open:
 * when the helper goes and no media session is left (a browser tab closed), or always where
 * there's no notification access and so no media sessions to go by. The user can leave such an
 * app out.
 *
 * Not thread-safe: the service's thread only.
 */
class ClosedApps {
    /** Apps whose level was set since they were last seen in a list. */
    private val unseen = HashSet<String>()

    /** Apps missing from the list since the audio server restarted, until they are seen in one. */
    private val unproven = HashSet<String>()

    /** Apps seen with a player while not in the list. */
    private val unlisted = HashSet<String>()

    /** Apps whose media sessions all went away, until a look has settled what that meant. */
    private val ended = HashSet<String>()

    /** The listed apps' processes at the last look. */
    private val processes = HashMap<String, Set<Int>>()

    /** The apps that had a media session at the last look. */
    private val withSession = HashSet<String>()

    private var lastPids: Set<Int> = emptySet()
    private var lastServer: Int? = null

    /** A control set [pkg]'s level just now: a look should follow soon. */
    fun levelSet(pkg: String) {
        unseen += pkg
        processes -= pkg
        ended -= pkg
    }

    /** [pkg]'s last media session went away. */
    fun sessionEnded(pkg: String) {
        ended += pkg
    }

    /** Only [adjusted] still have a level to reset: everything known about other apps goes. */
    fun keep(adjusted: Set<String>) {
        unseen.retainAll(adjusted)
        unproven.retainAll(adjusted)
        unlisted.retainAll(adjusted)
        ended.retainAll(adjusted)
        withSession.retainAll(adjusted)
        processes.keys.retainAll(adjusted)
        // Without looks in between, an old list says nothing about a restart (see serverRestarted).
        if (adjusted.isEmpty()) lastPids = emptySet()
    }

    /**
     * Whether [pid], seen playing for [pkg], is a process the last look didn't list for it:
     * the app may have closed and started again since, which a look now can tell.
     */
    fun isNewProcess(pkg: String, pid: Int): Boolean = processes[pkg]?.let { pid > 0 && pid !in it } ?: false

    /**
     * The apps among [adjusted] that have closed, going by [clients]. [uidOf] gives an installed
     * app's uid (null when it can't be found), [playing] the apps with a player in the same
     * reading as [clients], and [sessions] the apps with a media session, or null when media
     * sessions can't be read.
     */
    fun look(
        adjusted: Set<String>,
        uidOf: (String) -> Int?,
        clients: AudioDump.Clients,
        playing: Set<String>,
        sessions: Set<String>?,
    ): Set<String> {
        keep(adjusted)
        val byUid = clients.byUid ?: return emptySet()
        val byApp = HashMap<Int, MutableSet<Int>>()
        for ((uid, pids) in byUid) byApp.getOrPut(uid % PER_USER) { HashSet() } += pids
        val restarted = serverRestarted(clients)
        val closed = HashSet<String>()
        for (pkg in adjusted) {
            val now = uidOf(pkg)?.let { byApp[it % PER_USER].orEmpty() } ?: continue
            val hasSession = sessions?.contains(pkg)
            when {
                now.isNotEmpty() -> {
                    val before = processes.put(pkg, now)
                    unseen -= pkg
                    unproven -= pkg
                    unlisted -= pkg
                    val others = before != null && before.none { it in now }
                    // Other processes than last time: it closed in between, unless it had its
                    // media session all along, which says it only replaced a process of its own.
                    val sameRun = hasSession == true && pkg in withSession && pkg !in ended
                    if (others && !restarted && !sameRun) closed += pkg
                    // In the same processes with a media session (again): it never closed.
                    else if (!others && hasSession == true) ended -= pkg
                }
                pkg in playing -> unlisted += pkg
                // Before its media session is asked: that one may go while the app stays.
                restarted -> unproven += pkg
                hasSession == true -> Unit
                pkg in unlisted || pkg in unproven -> Unit
                // Its level was set on a row that a media session put in the panel, and those
                // can't be read any more: nothing to go by.
                pkg in unseen && sessions == null -> Unit
                else -> closed += pkg
            }
            if (now.isEmpty()) processes -= pkg
        }
        ended.removeAll(closed)
        withSession.clear()
        if (sessions != null) adjusted.filterTo(withSession) { it in sessions && it !in closed }
        return closed
    }

    /**
     * Whether the audio server has started anew since the last look: its own process in the
     * list is another one. Where the list doesn't name it, most of the processes that were in
     * the list being gone at once says the same (apps come and go a few at a time, Android's
     * own processes stay).
     */
    private fun serverRestarted(clients: AudioDump.Clients): Boolean {
        val before = lastPids
        val serverBefore = lastServer
        lastPids = clients.pids
        if (clients.server != null) lastServer = clients.server
        if (serverBefore != null && clients.server != null) return clients.server != serverBefore
        if (before.isEmpty()) return false
        return clients.pids.count { it in before } * 2 < before.size
    }

    private companion object {
        /** Android's uid range per user: an app has the same uid within it in every profile. */
        const val PER_USER = 100_000
    }
}
