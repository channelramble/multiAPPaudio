package io.github.channelramble.multiappaudio.core

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.SystemClock

/**
 * Follows every active MediaSession and reports each app's playback state as it changes.
 * Needs notification-listener access for the listener component (Settings, or one ADB command).
 *
 * States are reported per app: an app plays while any of its sessions plays, so a session that
 * replaces another and plays on, or a second session of the same app, is no change. A session
 * found already playing or paused is reported as a change from NONE. The session list arrives
 * late (it waits behind whatever the service thread is doing), so a video can be playing by the
 * time its session is seen, and the car helper and the guard still have to hear that it plays.
 */
class SessionWatcher(
    private val source: Source,
    private val log: EventLog,
    private val listener: Listener,
    /** uptimeMillis, for [lastPlayingAt]. */
    private val clock: () -> Long = SystemClock::uptimeMillis,
) {
    /** For the service: the phone's media sessions, with their callbacks on [handler]'s thread. */
    constructor(context: Context, listenerComponent: ComponentName, handler: Handler, log: EventLog, listener: Listener) :
        this(MediaSessions(context, listenerComponent, handler), log, listener)

    interface Listener {
        /** [pkg]'s state went from [old] to [new] (PlaybackState.STATE_*). Only settled states are reported. */
        fun onStateChanged(pkg: String, old: Int, new: Int)

        /**
         * Something moved in [pkg]'s session: any state change (buffering and connecting included),
         * a new track, or the session appearing. A player is often about to be created or started
         * right after, so this is an early cue to look at the audio sessions again.
         */
        fun onActivity(pkg: String) {}

        /** The session list was read again, after its changes were reported. */
        fun onSessionsChanged() {}

        /**
         * [pkg]'s session has gone on to another track, or was found with one: [track] tells
         * one from another (it has the title in it: not for logs), null when the app doesn't say.
         */
        fun onTrack(pkg: String, track: String?) {}
    }

    /** Where the sessions come from: MediaSessionManager on the phone, a fake in tests. */
    interface Source {
        /**
         * Starts passing every new list of active sessions to [onChange] and returns the list as it
         * is now. Throws SecurityException without notification access.
         */
        fun start(onChange: (List<Session>) -> Unit): List<Session>

        fun stop()
    }

    /** One media session (a MediaController on the phone). */
    interface Session {
        /** The same for the same session in every list (its session token). */
        val key: Any
        val packageName: String

        /** Its PlaybackState's state right now, STATE_NONE without one. */
        val state: Int

        /** What tells its track from another right now (see [Events.onMetadata]); null without metadata. */
        val track: String? get() = null

        /** Starts passing this session's changes to [events]; [unwatch] ends that. */
        fun watch(events: Events)

        fun unwatch()

        fun play()

        fun pause()
    }

    /** One session's changes, as [Session.watch] passes them on. */
    interface Events {
        fun onState(state: Int)

        /** New metadata; [track] tells tracks apart (media id, title and length), null without metadata. */
        fun onMetadata(track: String?)

        fun onDestroyed()
    }

    private class Tracked(val session: Session, now: Long) {
        val pkg: String = session.packageName

        /** The last settled state (the first one is whatever it was found in). */
        var state: Int = session.state

        /** The last state exactly as reported, passing ones included. */
        var rawState: Int = state
        var lastPlayingAt: Long = if (state == PlaybackState.STATE_PLAYING) now else 0L
        var track: String? = session.track
        var trackSeen = track != null
    }

    /** In the order they were found, so an app's oldest session decides its state ([stateOf]). */
    private val tracked = LinkedHashMap<Any, Tracked>()
    private var started = false

    val isRunning: Boolean get() = started

    /** Returns false when notification access hasn't been granted yet. */
    fun start(): Boolean {
        if (started) return true
        val found = try {
            // A list already on its way when the watcher stops has nothing more to say.
            source.start { list -> log.guard("sessions changed") { if (started) sync(list) } }
        } catch (e: SecurityException) {
            return false
        }
        started = true
        sync(found)
        log.add("session", "watching ${tracked.size} media session${if (tracked.size == 1) "" else "s"}")
        return true
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { source.stop() }
        tracked.values.forEach { runCatching { it.session.unwatch() } }
        // Nobody says what plays any more.
        for (pkg in packages()) listener.onTrack(pkg, null)
        tracked.clear()
    }

    /** [pkg]'s state: PLAYING while any of its sessions plays, else PAUSED while one is paused, else its oldest session's. */
    fun stateOf(pkg: String): Int {
        var first: Int? = null
        var paused = false
        for (t in tracked.values) {
            if (t.pkg != pkg) continue
            if (t.state == PlaybackState.STATE_PLAYING) return PlaybackState.STATE_PLAYING
            if (t.state == PlaybackState.STATE_PAUSED) paused = true
            if (first == null) first = t.state
        }
        return if (paused) PlaybackState.STATE_PAUSED else first ?: PlaybackState.STATE_NONE
    }

    fun isPlaying(pkg: String) = stateOf(pkg) == PlaybackState.STATE_PLAYING

    fun lastPlayingAt(pkg: String): Long =
        tracked.values.filter { it.pkg == pkg }.maxOfOrNull { it.lastPlayingAt } ?: 0L

    fun play(pkg: String, why: String): Boolean {
        val t = pick(pkg) ?: return false
        log.add("action", "play() -> $pkg ($why)")
        return runCatching { t.session.play(); true }.getOrDefault(false)
    }

    fun pause(pkg: String, why: String): Boolean {
        val t = pick(pkg) ?: return false
        log.add("action", "pause() -> $pkg ($why)")
        return runCatching { t.session.pause(); true }.getOrDefault(false)
    }

    /** Whether [pkg] has a media session, which [play] and [pause] act on. */
    fun has(pkg: String): Boolean = tracked.values.any { it.pkg == pkg }

    /** What tells [pkg]'s track from another right now (see [Listener.onTrack]); null when it isn't known. */
    fun track(pkg: String): String? = pick(pkg)?.track

    /** The apps with a media session, whatever its state. */
    fun packages(): Set<String> = tracked.values.mapTo(HashSet()) { it.pkg }

    fun playingPackages(): Set<String> =
        tracked.values.filter { it.state == PlaybackState.STATE_PLAYING }.map { it.pkg }.toSet()

    fun summary(): Array<String> =
        tracked.values.map { "${it.pkg}: ${stateName(it.state)}" }.distinct().sorted().toTypedArray()

    private fun pick(pkg: String): Tracked? =
        tracked.values.filter { it.pkg == pkg }
            .maxByOrNull { maxOf(it.lastPlayingAt, if (it.state == PlaybackState.STATE_PAUSED) 1L else 0L) }

    private fun states(): Map<String, Int> = tracked.values.map { it.pkg }.distinct().associateWith(::stateOf)

    private fun sync(sessions: List<Session>) {
        val before = states()
        val live = LinkedHashMap<Any, Session>()
        sessions.forEach { live.putIfAbsent(it.key, it) }
        // New sessions first, so one replacing a session that's gone is there by the time the old
        // one goes, and its app doesn't seem to stop and start again.
        for ((key, session) in live) {
            if (key in tracked) continue
            val t = Tracked(session, clock())
            tracked[key] = t
            session.watch(eventsFor(key))
            log.add("session", "+ ${t.pkg} (${stateName(t.state)})")
            listener.onActivity(t.pkg)
            if (t.track != null && pick(t.pkg) === t) listener.onTrack(t.pkg, t.track)
        }
        for (key in tracked.keys.filter { it !in live }) {
            val gone = tracked.remove(key) ?: continue
            runCatching { gone.session.unwatch() }
            // Its app has another session to speak for it, or nobody says what it plays now.
            listener.onTrack(gone.pkg, pick(gone.pkg)?.track)
        }
        val after = states()
        for (pkg in before.keys + after.keys) {
            val old = before[pkg] ?: PlaybackState.STATE_NONE
            val new = after[pkg] ?: PlaybackState.STATE_NONE
            if (old != new && new in REPORTED) listener.onStateChanged(pkg, old, new)
        }
        listener.onSessionsChanged()
    }

    private fun eventsFor(key: Any) = object : Events {
        override fun onState(state: Int) = log.guard("playback state") { update(key, state) }

        override fun onMetadata(track: String?) = log.guard("metadata") { metadata(key, track) }

        override fun onDestroyed() = log.guard("session destroyed") { update(key, PlaybackState.STATE_NONE) }
    }

    private fun update(key: Any, newState: Int) {
        // A session that's gone (or a watcher that stopped) has nothing more to say.
        val t = tracked[key] ?: return
        if (newState != t.rawState) {
            t.rawState = newState
            listener.onActivity(t.pkg)
        }
        // Buffering / connecting / skipping are passing states; keep the last settled one so a
        // PLAYING -> BUFFERING -> PLAYING blip is not mistaken for an interruption.
        if (newState !in REPORTED || newState == t.state) return
        val old = stateOf(t.pkg)
        log.add("session", "${t.pkg}: ${stateName(t.state)} -> ${stateName(newState)}")
        t.state = newState
        if (newState == PlaybackState.STATE_PLAYING) t.lastPlayingAt = clock()
        val new = stateOf(t.pkg)
        if (new != old && new in REPORTED) listener.onStateChanged(t.pkg, old, new)
    }

    /**
     * Only a new track is a cue: some apps send the same metadata again every few seconds (live
     * streams do), and each cue asks for a burst of scans of an adjusted app.
     */
    private fun metadata(key: Any, track: String?) {
        val t = tracked[key] ?: return
        if (t.trackSeen && track == t.track) return
        t.trackSeen = true
        t.track = track
        listener.onActivity(t.pkg)
        // Only the session that counts for its app: a second one (a paused tab, a cast) with
        // a new title says nothing about what is heard.
        if (pick(t.pkg) === t) listener.onTrack(t.pkg, track)
    }

    companion object {
        private val REPORTED = setOf(
            PlaybackState.STATE_PLAYING, PlaybackState.STATE_PAUSED,
            PlaybackState.STATE_STOPPED, PlaybackState.STATE_NONE, PlaybackState.STATE_ERROR,
        )

        fun stateName(state: Int) = when (state) {
            PlaybackState.STATE_PLAYING -> "PLAYING"
            PlaybackState.STATE_PAUSED -> "PAUSED"
            PlaybackState.STATE_STOPPED -> "STOPPED"
            PlaybackState.STATE_BUFFERING -> "BUFFERING"
            PlaybackState.STATE_CONNECTING -> "CONNECTING"
            PlaybackState.STATE_ERROR -> "ERROR"
            PlaybackState.STATE_NONE -> "NONE"
            else -> "STATE_$state"
        }
    }
}

/** The phone's active media sessions, through MediaSessionManager; callbacks arrive on [handler]'s thread. */
private class MediaSessions(
    context: Context,
    private val component: ComponentName,
    private val handler: Handler,
) : SessionWatcher.Source {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private var listener: MediaSessionManager.OnActiveSessionsChangedListener? = null

    override fun start(onChange: (List<SessionWatcher.Session>) -> Unit): List<SessionWatcher.Session> {
        val l = MediaSessionManager.OnActiveSessionsChangedListener { list -> onChange(list.orEmpty().map { ControllerSession(it) }) }
        manager.addOnActiveSessionsChangedListener(l, component, handler)
        listener = l
        return try {
            manager.getActiveSessions(component).map { ControllerSession(it) }
        } catch (e: SecurityException) {
            stop()
            throw e
        }
    }

    override fun stop() {
        listener?.let { runCatching { manager.removeOnActiveSessionsChangedListener(it) } }
        listener = null
    }

    private inner class ControllerSession(private val controller: MediaController) : SessionWatcher.Session {
        override val key: Any = controller.sessionToken

        // Every list brings new controllers, also for the sessions already watched: only ask
        // the session for its package (a call into it) when it's new.
        override val packageName: String by lazy { controller.packageName }
        override val state: Int get() = controller.playbackState?.state ?: PlaybackState.STATE_NONE
        override val track: String? get() = controller.metadata?.let(::trackOf)
        private var callback: MediaController.Callback? = null

        override fun watch(events: SessionWatcher.Events) {
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = events.onState(state?.state ?: PlaybackState.STATE_NONE)

                override fun onMetadataChanged(metadata: MediaMetadata?) = events.onMetadata(metadata?.let(::trackOf))

                override fun onSessionDestroyed() = events.onDestroyed()
            }
            callback = cb
            controller.registerCallback(cb, handler)
        }

        override fun unwatch() {
            callback?.let { controller.unregisterCallback(it) }
            callback = null
        }

        override fun play() = controller.transportControls.play()

        override fun pause() = controller.transportControls.pause()

        private fun trackOf(m: MediaMetadata): String = listOf(
            m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID),
            m.getString(MediaMetadata.METADATA_KEY_TITLE),
            m.getLong(MediaMetadata.METADATA_KEY_DURATION),
        ).joinToString("|")
    }
}
