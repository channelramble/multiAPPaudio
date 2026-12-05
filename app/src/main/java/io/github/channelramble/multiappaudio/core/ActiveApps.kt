package io.github.channelramble.multiappaudio.core

/**
 * The apps the App volume controls list: the ones playing right now. An app that stops stays
 * listed for a few seconds (as paused or stopped), so a buffering pause or a track change doesn't
 * make its row flicker. An app the user paused from the list itself stays for as long as the
 * caller holds it there, so that it can be played again from the same place. Fed from the same
 * player list that per-app volume uses, with the same idea of what an app's own audio is
 * ([AppAudio]).
 */
class ActiveApps(private val packagesForUid: (Int) -> List<String>, private val ownPackage: String) {

    enum class State { PLAYING, PAUSED, STOPPED }

    /**
     * [blocked]: its level isn't reaching its audio right now, for the reason in [blockReason]
     * (see [AppVolumes.blockReasons]).
     * [muted]: Android silences it (the Mute apps command, or Do Not Disturb), so nothing it plays
     * is heard whatever its level. From the dump where it reports it (`dumpsys audio`, Android
     * 14-16); elsewhere (AudioFlinger on Android 17, AudioService before Android 14)
     * AudioControlService sets it from the PLAY_AUDIO app-op of the apps chosen to be muted.
     * [controllable]: it has a media session the app can reach, so it can be paused and played
     * from the list.
     */
    data class App(
        val pkg: String,
        val state: State,
        val blocked: Boolean = false,
        val muted: Boolean = false,
        val blockReason: AppVolumes.Block? = null,
        val controllable: Boolean = false,
    )

    private var playing: Set<String> = emptySet()
    private var paused: Set<String> = emptySet()
    private var muted: Set<String> = emptySet()
    private val stoppedAt = HashMap<String, Long>() // package -> elapsedRealtime it stopped playing

    fun update(players: List<AudioDump.Player>, now: Long) {
        val nowPlaying = HashSet<String>()
        val nowPaused = HashSet<String>()
        val silenced = HashSet<String>() // apps with a listed player that Android mutes...
        val heard = HashSet<String>() // ...and with one it doesn't
        val owners = HashMap<Int, String?>() // uid -> package, looked up once per update
        for (p in players) {
            if (!AppAudio.isAppUid(p.uid) || !AppAudio.isAppUsage(p.usage)) continue
            val pkg = if (p.uid in owners) owners[p.uid] else packagesForUid(p.uid).firstOrNull().also { owners[p.uid] = it }
            if (pkg == null || pkg == ownPackage) continue
            when (p.state) {
                "started" -> nowPlaying += pkg
                "paused" -> nowPaused += pkg
                else -> continue
            }
            if (AppAudio.isMutedByAppOps(p.muted)) silenced += pkg else heard += pkg
        }
        for (pkg in playing - nowPlaying) stoppedAt[pkg] = now
        stoppedAt.keys.removeAll(nowPlaying)
        playing = nowPlaying
        paused = nowPaused
        muted = silenced - heard
    }

    /**
     * Playing apps plus ones that stopped moments ago, alphabetical so rows don't jump around.
     * Each name is asked for once: an app's name can change between two asks (AppLabels.clear
     * after an update), and the sort needs one answer per app. [held] are apps to list though
     * they don't play: paused, whatever their players say.
     */
    fun list(now: Long, held: Set<String> = emptySet(), label: (String) -> String): List<App> {
        stoppedAt.values.removeAll { now - it >= LINGER_MS }
        val names = (playing + stoppedAt.keys + held).associateWith { label(it).lowercase() }
        return names.keys.sortedBy { names.getValue(it) }.map { pkg ->
            val state = when (pkg) {
                in playing -> State.PLAYING
                in paused, in held -> State.PAUSED
                else -> State.STOPPED
            }
            App(pkg, state, muted = pkg in muted)
        }
    }

    /** The apps playing right now, as of the last [update]. */
    fun playingNow(): Set<String> = playing

    /** When the next app that stopped drops off the list (elapsedRealtime), if any. */
    fun nextExpiry(): Long? = stoppedAt.values.minOrNull()?.plus(LINGER_MS)

    companion object {
        private const val LINGER_MS = 5_000L
    }
}
