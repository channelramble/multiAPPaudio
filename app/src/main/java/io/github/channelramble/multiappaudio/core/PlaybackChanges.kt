package io.github.channelramble.multiappaudio.core

import android.media.AudioAttributes

/**
 * Tells which playback callbacks are worth a player scan.
 *
 * AudioManager's playback callback fires for every app's player starting, pausing, stopping,
 * being routed, reporting its format or mute state, or being released, notification sounds
 * included. One notification sound fires it about seven times (seen in `dumpsys audio` on a
 * razr fold 2026: new attributes, started, muted, format, device, stopped, released). An app
 * without MODIFY_AUDIO_ROUTING is shown only the players that are playing, without their owner
 * or session (PlaybackActivityMonitor#anonymizeForPublicConsumption), so each call is compared
 * with the one before to see what changed.
 */
class PlaybackChanges(private val quietMs: Long = QUIET_MS) {

    enum class Change {
        /** A media, game or unknown-usage player started or stopped: a new player may be coming. */
        MEDIA,

        /** Another player that the list or the car helper counts (navigation, the assistant, a call) started or stopped. */
        OTHER,

        /** Only notification, alarm or UI sounds started or stopped. */
        QUIET,

        /**
         * Nothing that can be seen changed, after a quiet spell: maybe a player that hasn't started
         * yet being set up (a MediaPlayer reports its audio attributes then), so worth one look.
         */
        HIDDEN,

        /** Nothing that can be seen changed, moments after another change: that player's own follow-ups. */
        NONE,
    }

    /** A playing player as the callback reports it; [key] is the same for the same player. */
    data class Player(val key: String, val usage: Int)

    private var media = emptySet<String>()
    private var other = emptySet<String>()
    private var quiet = emptySet<String>()
    private var lastAt: Long? = null

    /** Whether anything but notification, alarm and UI sounds was playing at the last call. */
    val playing: Boolean get() = media.isNotEmpty() || other.isNotEmpty()

    /** Whether the last call showed a notification, alarm or UI sound that wasn't playing before. */
    var quietStarted = false
        private set

    /** What changed since the last call; [now] is elapsedRealtime. */
    fun update(players: List<Player>, now: Long): Change {
        val m = HashSet<String>()
        val o = HashSet<String>()
        val q = HashSet<String>()
        for (p in players) {
            when {
                isMedia(p.usage) -> m += p.key
                isQuiet(p.usage) -> q += p.key
                else -> o += p.key
            }
        }
        // A player's route, format and mute reports and its release come within moments of the
        // change itself (about 200 ms at most on the razr).
        val afterQuietSpell = lastAt.let { it == null || now - it >= quietMs }
        val change = when {
            m != media -> Change.MEDIA
            o != other -> Change.OTHER
            q != quiet -> Change.QUIET
            afterQuietSpell -> Change.HIDDEN
            else -> Change.NONE
        }
        quietStarted = q.any { it !in quiet }
        media = m
        other = o
        quiet = q
        lastAt = now
        return change
    }

    /** Starts again from [players], when the callback is registered again. */
    fun reset(players: List<Player>) {
        update(players, 0L)
        lastAt = null
    }

    companion object {
        /** How long without a callback counts as a quiet spell. */
        const val QUIET_MS = 1_000L

        private val PIID = Regex("""piid:(\d+)""")

        @Suppress("DEPRECATION")
        private val QUIET_USAGES = setOf(
            AudioAttributes.USAGE_ALARM, AudioAttributes.USAGE_NOTIFICATION, AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
            AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_REQUEST, AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT,
            AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_DELAYED, AudioAttributes.USAGE_NOTIFICATION_EVENT,
            AudioAttributes.USAGE_ASSISTANCE_SONIFICATION,
        )

        /**
         * The player id in AudioPlaybackConfiguration#toString, the only public place it shows; the
         * whole text if it isn't there. The route, format and mute state are left out on purpose:
         * they change for a player that keeps playing.
         */
        fun keyOf(description: String): String = PIID.find(description)?.groupValues?.get(1) ?: description

        /** Media, games, and players that don't say (system usages read as unknown too). */
        fun isMedia(usage: Int): Boolean =
            usage == AudioAttributes.USAGE_MEDIA || usage == AudioAttributes.USAGE_GAME || usage == AudioAttributes.USAGE_UNKNOWN

        /** Notification, alarm and UI sounds: the App volume list leaves them out, and they mostly come from the system. */
        fun isQuiet(usage: Int): Boolean = usage in QUIET_USAGES
    }
}
