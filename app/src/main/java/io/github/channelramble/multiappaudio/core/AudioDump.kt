package io.github.channelramble.multiappaudio.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Who is playing what, read in-process through the public [Debug.dumpService] API: `dumpsys audio`
 * (AudioService) where Android allows it, otherwise `dumpsys media.audio_flinger`.
 *
 * Both need android.permission.DUMP, a "development" permission a user can grant once over ADB
 * (`pm grant <app> android.permission.DUMP`); it survives reboots. No shell process, root or
 * Shizuku is involved. Android 17 also locks AudioService's dump behind signature permissions
 * (MODIFY_AUDIO_ROUTING, QUERY_AUDIO_STATE), so there the players come from AudioFlinger's track
 * list, and the audio focus details below are unknown.
 *
 * Neither dump is an API: a new build can change a line so the parser no longer reads it.
 * [unparsed] tells that apart from nothing playing.
 */
class AudioDump private constructor(private val raw: String, val source: String) {

    /**
     * One player (AudioService) or track (AudioFlinger), in AudioService's terms. [usage] is named
     * the way AudioAttributes names it (USAGE_MEDIA, ...), or is [UNREADABLE_USAGE] when the dump's
     * usage field couldn't be read. That may well be media, so code that leaves some usages alone
     * should count it in and fail open.
     *
     * AudioFlinger also prints each track's volume, which Music balance goes by. [mixerDb] is all
     * of it (the "G db" column: the app's own volume, the volume shaper's and the phone's volume
     * for that sound, as one gain). [trackDb] is the app's own part (the track's left and right
     * volume, as AudioTrack.setVolume sets it) and [shaperDb] the volume shaper's, which is how
     * Android itself ducks and fades a player. All are null where the dump doesn't print them.
     */
    data class Player(
        val piid: Int,
        val uid: Int,
        val pid: Int,
        val state: String,
        val usage: String,
        val sessionId: Int,
        val muted: String,
        val mixerDb: Float? = null,
        val trackDb: Float? = null,
        val shaperDb: Float? = null,
    ) {
        /**
         * Whether the player itself is silenced, whatever the phone's volume is: its app has
         * set its volume to nothing (a video in a feed that plays muted), or Android mutes the
         * app (the Mute apps command). Told by AudioService from Android 14 on, and by
         * AudioFlinger's track volume. A fade by a volume shaper isn't one: that passes.
         */
        val silenced: Boolean
            get() = muted.split(' ').any { it in PLAYER_MUTES } || (trackDb != null && trackDb <= MUTED_DB)
    }

    /**
     * One reading of who is playing what: [dump], or [failure] saying why there is none, and how
     * long the dump took in [ms] (-1 without one). Each [read] returns its own, so callers on
     * other threads can't see each other's failures.
     */
    class Capture(val dump: AudioDump?, val failure: String?, val ms: Long) {
        /** Why the players can't be read from this capture, or null when they can. */
        val problem: String?
            get() = failure ?: dump?.let { d -> d.unparsed?.let { "unknown format in ${d.source}: $it" } }
    }

    /** One raw dump for a report: [text], or [failure] saying why it couldn't be read. */
    class Raw(val text: String?, val failure: String?)

    /** What [firstUsable] got: the dump's [text] and [how] it came, or why not in [failures]. */
    internal class Received(val text: String?, val how: String?, val failures: List<String>, val refused: Boolean)

    /** "Multi Audio Focus enabled :true" (MediaFocusControl#dumpMultiAudioFocus). */
    val multiAudioFocusEnabled: Boolean? =
        Regex("Multi Audio Focus enabled :(true|false)").find(raw)?.groupValues?.get(1)?.toBoolean()

    /**
     * An external focus policy (Android Auto while projecting, for instance) takes every focus
     * decision itself and bypasses the multi audio focus logic entirely.
     */
    val externalFocusPolicy: Boolean? = when {
        raw.contains("External focus policy:") -> true
        raw.contains("No external focus policy") -> false
        else -> null
    }

    /** One audio-focus holder as AudioService prints it (FocusRequester#toString). */
    data class FocusEntry(val pkg: String, val gain: String, val loss: String, val uid: Int, val usage: String)

    /** Whether this dump shows the focus stack at all (AudioService's dump, readable up to Android 16). */
    val focusReadable: Boolean = source == AUDIO_SERVICE && raw.contains("Audio Focus stack entries")

    /** The ordinary focus stack, bottom first: the last entry holds focus. Empty if none or unreadable. */
    val focusStack: List<FocusEntry> = focusEntries(
        section(raw, "Audio Focus stack entries", listOf("No external focus policy", "External focus policy", "Notify on duck"))
    )

    /** One line of MediaFocusControl's event log, as far as the car helper needs it (see [focusEvents]). */
    data class FocusEvent(val kind: Kind, val pkg: String, val forGood: Boolean) {
        enum class Kind { REQUEST, ABANDON, LOSS }
    }

    /**
     * MediaFocusControl's log of focus requests, abandons and losses ("focus commands as seen by
     * MediaFocusControl"), oldest first; empty if the dump has none. [FocusEvent.forGood] marks a
     * request for AUDIOFOCUS_GAIN (req=1) and a permanent loss. From Android 16 (and 15 QPR2)
     * FocusRequester logs a loss with its code, except AUDIOFOCUS_LOSS (-1), which it prints
     * without one: as "handleLoss", or as "dispatch: loss after fade" when the loser's sound was
     * faded out first, which can come seconds after the request that caused it. Before that the
     * log has no losses, and its abandons name no package, so only its requests are read (see
     * FocusProxy.carTookFocus).
     */
    val focusEvents: List<FocusEvent> =
        if (!focusReadable) emptyList() else focusEventsOf(section(raw, FOCUS_EVENTS, listOf("\n\n")))

    /**
     * AudioFlinger's clients: every process that has used audio and is still alive, as its
     * "Notification Clients" list has them. [byUid] has them by the uid they run as
     * (AudioFlinger::dumpClients has listed it since Android 12 at least; seen on Android 16),
     * null for a list of pids only. [server] is the audio server's own process, which is a
     * client of itself, when it's listed.
     */
    class Clients(val pids: Set<Int>, val byUid: Map<Int, Set<Int>>?, val server: Int? = null) {
        val uids: Set<Int>? get() = byUid?.keys
    }

    /**
     * The processes that use audio, when this is AudioFlinger's dump (see [clientsOf]); null
     * for AudioService's dump or when the list isn't there.
     */
    val clients: Clients? = if (source == AUDIO_FLINGER) clientsOf(raw) else null

    /**
     * The sessions whose volume an effect holds, when this is AudioFlinger's dump (see
     * [volumeHeldOf]); empty for AudioService's. Not the ones where only the process
     * [exceptPid] holds it: the caller knows its own effects better than a dump that is a
     * moment old.
     */
    fun volumeHeld(exceptPid: Int? = null): Set<Int> = if (source == AUDIO_FLINGER) volumeHeldOf(raw, exceptPid) else emptySet()

    val clientPids: Set<Int>? get() = clients?.pids

    /** Apps holding focus side by side in multi-audio-focus mode. */
    val multiFocusList: List<FocusEntry> = focusEntries(section(raw, "Multi Audio Focus List:", listOf("\n\n")))

    /**
     * A media app holding plain AUDIOFOCUS_GAIN in the ordinary focus stack. With multi audio focus
     * really in effect that can't happen: every such request goes to the multi focus list instead
     * (MediaFocusControl#requestAudioFocus). Seeing one while the mode reports enabled means this
     * build doesn't apply the mode, as on Motorola phones, which only do while Smart Connect shows
     * a desktop on another screen.
     */
    val mediaGainInFocusStack: Boolean = run {
        val start = raw.indexOf("Audio Focus stack entries")
        if (start < 0) return@run false
        val end = listOf("No external focus policy", "External focus policy", "Notify on duck")
            .map { raw.indexOf(it, start) }.filter { it > 0 }.minOrNull() ?: raw.length
        raw.substring(start, end).lineSequence().any {
            it.contains("-- gain: GAIN --") && (it.contains("usage=USAGE_MEDIA") || it.contains("usage=USAGE_GAME"))
        }
    }

    val players: List<Player> = if (source == AUDIO_SERVICE) audioServicePlayers(raw) else audioFlingerTracks(raw)

    /**
     * Set when the dump shows players but none of them could be read, which is what a format
     * change in a new Android build looks like: the first line that should have been one, for the
     * log. [players] is then empty although apps may be playing, so it must not be taken for
     * "nothing is playing", and per-app volume can't follow them. Also set ("no player list", "no
     * playback threads") when the part of the dump that lists them is missing. Null when the
     * players were read, or the dump rightly lists none.
     */
    val unparsed: String? = when {
        players.isNotEmpty() -> null
        source == AUDIO_SERVICE -> unreadPlayer(raw)
        else -> unreadTrack(raw)
    }

    /** Focus stack + multi-focus section, for the diagnostics report. */
    fun focusSection(): String {
        if (source != AUDIO_SERVICE) return "(not readable on this Android version; players come from $source)"
        val start = raw.indexOf("Audio Focus stack entries")
        if (start < 0) return "(focus section not found)"
        val end = listOf("Notify on duck", "In ring or call").map { raw.indexOf(it, start) }
            .filter { it > 0 }.minOrNull() ?: (start + 4000).coerceAtMost(raw.length)
        val multi = raw.indexOf("Multi Audio Focus enabled")
        val multiPart = if (multi >= 0) {
            val stop = raw.indexOf("\n\n", multi).takeIf { it > 0 } ?: (multi + 2000).coerceAtMost(raw.length)
            "\n" + raw.substring(multi, stop)
        } else ""
        return (raw.substring(start, end) + multiPart).lines().filter { it.isNotBlank() }.joinToString("\n")
    }

    companion object {
        const val AUDIO_SERVICE = "audio"
        const val AUDIO_FLINGER = "media.audio_flinger"

        /** [Player.usage] when the dump's usage field couldn't be read. */
        const val UNREADABLE_USAGE = "USAGE_-1"

        // EffectChain::dump and EffectBase::dump.
        private val EFFECT_CHAIN = Regex("""^\s*\d+ effects for session (-?\d+)\s*$""")
        // The values under "Session State Registered Internal Enabled Suspended"; up to
        // Android 14 there is no "Internal".
        private val EFFECT_STATE = Regex("""^\s*\d+\s+\d+\s+[yn]\s+(?:[yn]\s+)?([yn])\s+[yn]\s*$""")
        private val EFFECT_FLAGS = Regex("""^\s*- flags: (\p{XDigit}+)""")
        private val EFFECT_START = Regex("""^\s*Effect ID \d+:\s*$""")
        private val EFFECT_CLIENTS = Regex("""^\s*(\d+) Clients:\s*$""")
        private val EFFECT_CLIENT = Regex("""^\s*(\d+)\s""")

        /** The reasons in AudioService's muted state that silence one player, not the phone (AudioPlaybackConfiguration#toString). */
        private val PLAYER_MUTES = setOf("clientVolume", "appOps", "opControlAudio")

        /** A volume this low is none: AudioFlinger prints -inf, read as -120. */
        const val MUTED_DB = -100f

        /**
         * Whether a player's description (AudioPlaybackConfiguration#toString, as the playback
         * callback hands it out) says the player itself is silenced: see [Player.silenced].
         */
        fun silencedIn(playerDescription: String): Boolean =
            MUTED.find(playerDescription)?.groupValues?.get(1)?.split(' ')?.any { it in PLAYER_MUTES } == true

        /** EFFECT_FLAG_VOLUME_MASK and EFFECT_FLAG_VOLUME_CTRL (audio_effect.h). */
        private const val VOLUME_MASK = 0x1C0
        private const val VOLUME_CTRL = 0x40

        /**
         * The sessions that have an enabled effect which controls volume, in an AudioFlinger
         * dump: DynamicsProcessing does, this app's or an equalizer app's. The mixer then
         * passes the session's sound to its effects at full level and leaves the volume to
         * that effect (EffectChain::setVolume_l), which decides what a meter on the session
         * reads (see LevelMeter). Each effect is printed with its state ("Session State
         * Registered Internal Enabled Suspended" and a line of values; up to Android 14 without
         * "Internal") and its flags in hex.
         */
        fun volumeHeldOf(audioFlingerDump: String, exceptPid: Int? = null): Set<Int> {
            val held = HashSet<Int>()
            var session = 0
            var enabled = false
            // The effect being read: whether it is an enabled volume controller, and how many
            // of its clients (the processes that hold it, listed after its flags) are
            // [exceptPid]. One with no client at all is a stopped app's, and still at work.
            var controls = false
            var clients = 0
            var own = 0
            var toCome = 0
            fun done() {
                if (controls && session > 0 && !(clients > 0 && own == clients)) held += session
                controls = false
                clients = 0
                own = 0
                toCome = 0
            }
            for (line in audioFlingerDump.lineSequence()) {
                val chain = EFFECT_CHAIN.find(line)
                if (chain != null) {
                    done()
                    session = chain.groupValues[1].toIntOrNull() ?: 0
                    enabled = false
                    continue
                }
                if (session <= 0) continue
                if (EFFECT_START.containsMatchIn(line)) {
                    done()
                    enabled = false
                    continue
                }
                val state = EFFECT_STATE.find(line)
                if (state != null) {
                    enabled = state.groupValues[1] == "y"
                    continue
                }
                val flags = EFFECT_FLAGS.find(line)?.groupValues?.get(1)?.toIntOrNull(16)
                if (flags != null) {
                    controls = enabled && flags and VOLUME_MASK == VOLUME_CTRL
                    enabled = false
                    continue
                }
                if (!controls) continue
                val count = EFFECT_CLIENTS.find(line)?.groupValues?.get(1)?.toIntOrNull()
                if (count != null) {
                    clients = count
                    toCome = count
                } else if (toCome > 0) {
                    // Its column heading comes first, then one line a client, pid first.
                    val pid = EFFECT_CLIENT.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: continue
                    if (pid == exceptPid) own++
                    toCome--
                }
            }
            done()
            return held
        }

        private const val CLIENTS = "Notification Clients:"

        /** AID_AUDIOSERVER: the uid Android's audio server runs as. */
        private const val AUDIOSERVER_UID = 1041
        private val CLIENT = Regex("""^\s*(\d+)(?:\s+(\d+))?(\s|$)""")

        /**
         * The process ids in the "Notification Clients" list of an AudioFlinger dump: every process
         * that has talked to AudioFlinger and is still alive (it registers on its first use of
         * audio, and AudioFlinger drops it when its binder dies). Each line starts with the pid;
         * newer builds add the uid and a name. Null when the list isn't in [audioFlingerDump].
         */
        fun clientPidsOf(audioFlingerDump: String): Set<Int>? = clientsOf(audioFlingerDump)?.pids

        /**
         * The same list with the uids, which are only taken from a list whose heading names the
         * column and whose every line has one: a second number that is something else must not
         * pass for a uid.
         */
        fun clientsOf(audioFlingerDump: String): Clients? {
            val from = audioFlingerDump.indexOf(CLIENTS)
            if (from < 0) return null
            val pids = HashSet<Int>()
            val byUid = HashMap<Int, MutableSet<Int>>()
            var server: Int? = null
            var uidColumn = false
            for ((i, line) in audioFlingerDump.substring(from + CLIENTS.length).lineSequence().drop(1).withIndex()) {
                val match = CLIENT.find(line)
                val pid = match?.groupValues?.get(1)?.toIntOrNull()
                if (pid != null) {
                    pids += pid
                    val uid = match.groupValues[2].toIntOrNull()
                    if (uid != null) byUid.getOrPut(uid) { HashSet() } += pid else uidColumn = false
                    if (uid == AUDIOSERVER_UID) server = pid
                } else if (i == 0 && line.any { it.isLetter() }) {
                    uidColumn = Regex("""\buid\b""").containsMatchIn(line) // the column heading
                } else {
                    break
                }
            }
            return if (pids.isEmpty()) null else Clients(pids, byUid.takeIf { uidColumn }, server.takeIf { uidColumn })
        }

        private const val FOCUS_EVENTS = "focus commands as seen by MediaFocusControl"
        private val FOCUS_REQUEST = Regex("""requestAudioFocus\(\) from uid/pid \d+/-?\d+ .*?callingPack=(\S+) req=(-?\d+)""")
        private val FOCUS_ABANDON = Regex("""abandonAudioFocus\(\) from uid/pid \d+/-?\d+ .*?callingPack=(\S+)""")
        private val FOCUS_OWNER = Regex("""focus owner: \S+ in uid: -?\d+ pack: (\S+)( code: -?\d+)? event: (.*)""")

        /** The event log's lines, see [focusEvents]; lines it can't read are left out. */
        internal fun focusEventsOf(text: String): List<FocusEvent> = text.lineSequence().mapNotNull { line ->
            FOCUS_REQUEST.find(line)?.let { m ->
                return@mapNotNull FocusEvent(FocusEvent.Kind.REQUEST, m.groupValues[1], forGood = m.groupValues[2] == "1")
            }
            FOCUS_ABANDON.find(line)?.let { m -> return@mapNotNull FocusEvent(FocusEvent.Kind.ABANDON, m.groupValues[1], forGood = false) }
            FOCUS_OWNER.find(line)?.let { m ->
                val event = m.groupValues[3]
                if (!event.startsWith("handleLoss") && !event.startsWith("dispatch")) return@mapNotNull null
                // No code is AUDIOFOCUS_LOSS; a "dispatch" with a code is a gain or a short loss.
                return@mapNotNull FocusEvent(FocusEvent.Kind.LOSS, m.groupValues[1], forGood = m.groupValues[2].isEmpty())
            }
            null
        }.toList()

        private val FOCUS_ENTRY = Regex(
            """-- pack: (\S+) -- .*?-- gain: (\S+) -- .*?-- loss: (\S+) -- .*?-- uid: (\d+) -- attr: .*?usage=(\w+)"""
        )

        /** The text from [start] up to the first of [ends] after it, or "" when [start] is missing. */
        private fun section(raw: String, start: String, ends: List<String>): String {
            val from = raw.indexOf(start)
            if (from < 0) return ""
            val to = ends.map { raw.indexOf(it, from + start.length) }.filter { it > 0 }.minOrNull() ?: raw.length
            return raw.substring(from, to)
        }

        private fun focusEntries(text: String): List<FocusEntry> = text.lineSequence().mapNotNull { line ->
            val g = FOCUS_ENTRY.find(line)?.groupValues ?: return@mapNotNull null
            val uid = g[4].toIntOrNull() ?: return@mapNotNull null
            FocusEntry(pkg = g[1], gain = g[2], loss = g[3], uid = uid, usage = g[5])
        }.toList()

        private val PIID = Regex("piid:(\\d+)")
        private val UID_PID = Regex("u/pid:(\\d+)/(-?\\d+)")
        private val STATE = Regex(" state:(\\S+)")
        private val USAGE = Regex("usage=(\\w+)")
        private val SESSION = Regex("sessionId:(-?\\d+)")
        // Each reason is followed by a space; the "format:" field that comes next isn't one.
        private val MUTED = Regex("mutedState:((?:[a-zA-Z]+ )*)")

        /**
         * A playback track line (Track::appendDump): optional fast-track index and type letter, then
         * `Id Active pid/uid Session PortId State Flags Format ChannelMask`, then the rest (sample
         * rate, stream type, usage, ...). Up to Android 14 the client is the pid alone, and the
         * uid is looked up in the client list (see [audioFlingerTracks]). Log lines start with a
         * date and record tracks with yes/no, so neither matches.
         */
        private val TRACK = Regex(
            """^\s*(?:F\d+\s+)?(?:[A-Z?]\s+)?(\d+)\s+(yes|no)\s+(\d+)(?:/\s*(\d+))?\s+(-?\d+)\s+(-?\d+)\s+(\S{1,2})\s+0x\p{XDigit}+\s+\p{XDigit}+\s+\p{XDigit}+\s+(.*)$"""
        )
        /**
         * A low-latency (AAudio MMAP) playback track (MmapTrack::appendDump):
         * `pid/uid Session PortId Format ChannelMask SampleRate Flags Usage ContentType PortVol
         * PortMuted`. These can't take the volume effect, but listing them lets the app say so.
         * Capture tracks end with their source instead of a volume and mute, so they don't match.
         */
        private val MMAP_TRACK = Regex(
            """^\s*(\d+)/\s*(\d+)\s+(-?\d+)\s+(-?\d+)\s+\p{XDigit}{8}\s+\p{XDigit}{8}\s+\d+\s+0x\p{XDigit}+\s+(\p{XDigit}+)\s+\p{XDigit}+\s+\S+\s+(true|false)\s*$"""
        )
        /**
         * A playback thread's track count (PlaybackThread::dumpTracks_l), printed only when it has
         * tracks; the column header and the tracks follow. Low-latency threads print theirs
         * without "of which", so they don't count.
         */
        private val TRACK_COUNT = Regex("""^\s*[1-9]\d* Tracks of which \d+ are active""")
        private val WHITESPACE = Regex("\\s+")

        /**
         * Where the usage sits after the sample rate. Builds differ ("SRate ST Usg" on the Android
         * 17 emulator, "SRate x ST Usg" on a Pixel 10), so it's read from the column header.
         */
        private const val DEFAULT_USAGE_OFFSET = 2

        /** audio_usage_t values, named like AudioAttributes.usageToString. */
        private val USAGE_NAMES = mapOf(
            0 to "USAGE_UNKNOWN", 1 to "USAGE_MEDIA", 2 to "USAGE_VOICE_COMMUNICATION",
            3 to "USAGE_VOICE_COMMUNICATION_SIGNALLING", 4 to "USAGE_ALARM", 5 to "USAGE_NOTIFICATION",
            6 to "USAGE_NOTIFICATION_RINGTONE", 7 to "USAGE_NOTIFICATION_COMMUNICATION_REQUEST",
            8 to "USAGE_NOTIFICATION_COMMUNICATION_INSTANT", 9 to "USAGE_NOTIFICATION_COMMUNICATION_DELAYED",
            10 to "USAGE_NOTIFICATION_EVENT", 11 to "USAGE_ASSISTANCE_ACCESSIBILITY",
            12 to "USAGE_ASSISTANCE_NAVIGATION_GUIDANCE", 13 to "USAGE_ASSISTANCE_SONIFICATION", 14 to "USAGE_GAME",
            16 to "USAGE_ASSISTANT", 17 to "USAGE_CALL_ASSISTANT", 1000 to "USAGE_EMERGENCY", 1001 to "USAGE_SAFETY",
            1002 to "USAGE_VEHICLE_STATUS", 1003 to "USAGE_ANNOUNCEMENT", 1004 to "USAGE_SPEAKER_CLEANUP",
        )

        /** How long the rest may take after the call returns: a part another process writes ([HANDED_ON]) comes then. */
        private const val PIPE_READ_TIMEOUT_MS = 5_000L

        /** Below this much free space the pipe, which needs none, is tried before a file. */
        private const val MIN_FREE_FOR_FILE = 16L * 1024 * 1024

        /**
         * Services that hand the dump on to another process, which writes its part after the call
         * has returned. bluetooth_manager prints its own status, then passes the rest to the
         * Bluetooth app with a one-way dumpAsync: every device, its profiles and the volume it
         * remembers for each. A file is read and deleted before that part comes; a pipe's
         * end-of-file waits until every writer has closed it, as adb's dumpsys does.
         */
        private val HANDED_ON = setOf("bluetooth_manager")

        /**
         * Less than this left after a dump means the disk filled up while the service wrote. Its
         * writes then just stop, with no error, so the file would end early and still look like a
         * whole dump.
         */
        private const val FULL_DISK = 64L * 1024

        /** A refusal is the first thing a dump says; the words further down don't make it one. */
        private const val DENIAL = "Permission Denial"
        private const val DENIAL_LINES = 3

        /** Longest line kept for a failure or [unparsed] note. */
        private const val MAX_NOTE = 160

        /** Parses an already captured dump; [source] is [AUDIO_SERVICE] or [AUDIO_FLINGER]. */
        fun parse(raw: String, source: String) = AudioDump(raw, source)

        /** How long the helper's last successful scan ([capture]) took, for diagnostics. */
        @Volatile
        var lastCaptureMs = -1L
            private set

        /**
         * Why the helper's last scan ([capture]) couldn't read the players: the dump failed, or it
         * lists them in a format this version can't read ([unparsed]). Null when they were read.
         * Only [capture] sets it, so a screen or a report reading with [read] can't change it.
         */
        @Volatile
        var lastFailure: String? = null
            private set

        /** Set once AudioService refuses with a SecurityException: it won't change while this process lives. */
        @Volatile
        private var audioServiceRefused = false

        /** Services whose dump last came through the pipe: it's tried first for them next time. */
        private val viaPipe: MutableSet<String> = ConcurrentHashMap.newKeySet()

        fun hasPermission(context: Context) =
            context.checkSelfPermission(Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED

        /**
         * The helper's scan: [read], also kept in [lastFailure] and [lastCaptureMs] for the screens,
         * which show why the helper can't see the players. Screens and reports should call [read].
         * Blocking; call off the main thread. Null when DUMP isn't granted or the dump failed.
         */
        fun capture(context: Context): AudioDump? {
            val result = read(context)
            lastFailure = result.problem
            if (result.dump != null) lastCaptureMs = result.ms
            return result.dump
        }

        /** Who is playing what right now, with its own failure (see [Capture]). Blocking; call off the main thread. */
        fun read(context: Context): Capture {
            if (!hasPermission(context)) return Capture(null, "DUMP not granted", -1)
            val failures = ArrayList<String>()
            val services = if (audioServiceRefused) listOf(AUDIO_FLINGER) else listOf(AUDIO_SERVICE, AUDIO_FLINGER)
            for (service in services) {
                val started = SystemClock.elapsedRealtime()
                val got = receive(context, service, emptyArray())
                val text = got.text
                if (text == null) {
                    failures += got.failures
                    continue
                }
                val ms = SystemClock.elapsedRealtime() - started
                return Capture(AudioDump(text, service), null, ms)
            }
            return Capture(null, failures.joinToString("; "), -1)
        }

        /**
         * The unparsed dump of [service] with [args] (as in `dumpsys <service> <args>`), for problem
         * reports. Blocking; null if it can't be read. Like [read] it leaves [lastFailure] alone, so
         * a report can't change what the app shows about reading the players.
         */
        fun raw(context: Context, service: String, args: Array<String> = emptyArray()): String? =
            readRaw(context, service, args).text

        /** [raw] together with why it couldn't be read. Blocking. */
        fun readRaw(context: Context, service: String, args: Array<String> = emptyArray()): Raw {
            if (!hasPermission(context)) return Raw(null, "DUMP not granted")
            val got = receive(context, service, args)
            return Raw(got.text, if (got.text == null) got.failures.joinToString("; ") else null)
        }

        /** Why [raw] returned null, for the report text. Reads the dump again; [readRaw] gives both at once. */
        fun rawFailure(context: Context, service: String, args: Array<String> = emptyArray()): String {
            val again = readRaw(context, service, args)
            return if (again.text != null) "read fine on retry" else again.failure.orEmpty()
        }

        /**
         * [service]'s dump through a file or, if the system can't write into this app's storage, a
         * pipe. When the pipe goes first, see [pipeFirst].
         */
        private fun receive(context: Context, service: String, args: Array<String>): Received {
            val file = "file" to { dumpToFile(context, service, args) }
            val pipe = "pipe" to { dumpToPipe(service, args) }
            val pipeFirst = pipeFirst(service, service in viaPipe, context.cacheDir.usableSpace)
            val got = firstUsable(service, if (pipeFirst) listOf(pipe, file) else listOf(file, pipe))
            if (got.refused && service == AUDIO_SERVICE && args.isEmpty()) audioServiceRefused = true
            when (got.how) {
                "pipe" -> viaPipe += service
                "file" -> viaPipe -= service
            }
            return got
        }

        /**
         * Whether [receive] tries the pipe before a file: for a service that hands part of its dump
         * to another process ([HANDED_ON]), for one whose dump last came through the pipe
         * ([lastViaPipe]), so a scan doesn't waste a whole dump on the file each time, and while
         * storage is low ([freeBytes]).
         */
        internal fun pipeFirst(service: String, lastViaPipe: Boolean, freeBytes: Long): Boolean =
            service in HANDED_ON || lastViaPipe || freeBytes < MIN_FREE_FOR_FILE

        /**
         * Tries [methods] (a name and the call) in order until one gives a usable dump of [service].
         * A refusal ends it there: no other way of receiving the dump can help. Only a
         * SecurityException counts as [Received.refused], which is how Android 17 locks AudioService's
         * dump for good; a "Permission Denial" line only says DUMP was missing at that moment.
         */
        internal fun firstUsable(service: String, methods: List<Pair<String, () -> String?>>): Received {
            val failures = ArrayList<String>()
            for ((how, call) in methods) {
                val result = runCatching(call)
                val error = result.exceptionOrNull()
                val text = result.getOrNull()
                val problem = error?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: dumpProblem(text)
                if (problem == null) return Received(text, how, failures, refused = false)
                failures += "$service via $how: $problem"
                if (error is SecurityException) return Received(null, null, failures, refused = true)
                if (error == null && problem.contains(DENIAL)) break
            }
            return Received(null, null, failures, refused = false)
        }

        /**
         * What's wrong with a received dump, or null if it's usable. A refusal is all a refused dump
         * says, so "Permission Denial" only counts near the top: further down (an event log quoting
         * one, say) it doesn't make a dump unusable.
         */
        internal fun dumpProblem(text: String?): String? = when {
            text == null -> "dumpService failed"
            text.isBlank() -> "empty dump"
            else -> text.lineSequence().filter { it.isNotBlank() }.take(DENIAL_LINES)
                .firstOrNull { it.contains(DENIAL) }?.trim()?.take(MAX_NOTE)
        }

        /** Null when the service couldn't be reached. Throws when the disk filled up, see [FULL_DISK]. */
        private fun dumpToFile(context: Context, service: String, args: Array<String>): String? {
            val dir = context.cacheDir
            val file = File.createTempFile("dump", ".txt", dir)
            try {
                val ok = FileOutputStream(file).use { Debug.dumpService(service, it.fd, args) }
                if (!ok) return null
                if (dir.usableSpace < FULL_DISK) throw IOException("storage full, the dump may be cut short")
                return file.readText()
            } finally {
                file.delete()
            }
        }

        /** The call is synchronous and the dump outgrows a pipe buffer, so read it concurrently. */
        private fun dumpToPipe(service: String, args: Array<String>): String? {
            val (read, write) = ParcelFileDescriptor.createPipe()
            var text = ""
            val reader = thread(name = "dump-reader") {
                text = ParcelFileDescriptor.AutoCloseInputStream(read).use { it.readBytes().toString(Charsets.UTF_8) }
            }
            val ok = try {
                Debug.dumpService(service, write.fileDescriptor, args)
            } finally {
                write.close()
            }
            reader.join(PIPE_READ_TIMEOUT_MS)
            return if (ok && !reader.isAlive) text else null
        }

        /** [values] as numbers, or null if any doesn't fit an Int: the line is skipped then. */
        private fun ints(vararg values: String): List<Int>? = values.map { it.toIntOrNull() ?: return null }

        /** A line for the log: whitespace squeezed, at most [MAX_NOTE] characters. */
        private fun shorten(line: String): String = line.trim().replace(WHITESPACE, " ").take(MAX_NOTE)

        /**
         * Players, parsed from AudioPlaybackConfiguration#toString (same format on Android 14-16):
         * `AudioPlaybackConfiguration piid:.. deviceIds:[..] type:.. u/pid:UID/PID state:started
         * attr:AudioAttributes: usage=USAGE_MEDIA .. sessionId:N mutedState:none ..`
         */
        private fun audioServicePlayers(raw: String): List<Player> = raw.lineSequence()
            .filter { it.contains("AudioPlaybackConfiguration piid:") }
            .mapNotNull { line ->
                val ids = UID_PID.find(line) ?: return@mapNotNull null
                Player(
                    piid = PIID.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: -1,
                    uid = ids.groupValues[1].toIntOrNull() ?: return@mapNotNull null,
                    pid = ids.groupValues[2].toIntOrNull() ?: -1,
                    state = STATE.find(line)?.groupValues?.get(1) ?: "unknown",
                    usage = USAGE.find(line)?.groupValues?.get(1) ?: UNREADABLE_USAGE,
                    sessionId = SESSION.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                    muted = MUTED.find(line)?.groupValues?.get(1)?.trim() ?: "",
                )
            }
            .toList()

        /**
         * The first line of AudioService's player list (PlaybackActivityMonitor#dump), or else any
         * AudioPlaybackConfiguration line, for when none of them could be read. "no player list"
         * when the list isn't there at all; null when it is there and empty.
         */
        private fun unreadPlayer(raw: String): String? {
            val lines = raw.lines()
            val header = lines.indexOfFirst { it.trim() == "players:" }
            val first = lines.getOrNull(header + 1)?.takeIf { header >= 0 && it.isNotBlank() }
                ?: lines.firstOrNull { it.contains("AudioPlaybackConfiguration") }
            return first?.let(::shorten) ?: if (header < 0) "no player list" else null
        }

        /**
         * Playback tracks from AudioFlinger's thread dump, with states mapped to AudioService's
         * names. The usage column is printed in hex (`%3x`).
         */
        private fun audioFlingerTracks(raw: String): List<Player> {
            val tracks = ArrayList<Player>()
            var usageOffset = DEFAULT_USAGE_OFFSET
            var volumes: VolumeColumns? = null
            // Up to Android 14 a track's line names its client by pid alone (the column is
            // "Client", not "Client(pid/uid)"): the uid is then the one the client list has for
            // that pid. A pid the list doesn't have leaves the line unread, like any other line
            // that can't be understood, so that a dump without the list is reported and not
            // taken for silence.
            val uidOfPid: Map<Int, Int> by lazy {
                val found = HashMap<Int, Int>()
                clientsOf(raw)?.byUid?.forEach { (uid, pids) -> pids.forEach { found[it] = uid } }
                found
            }
            for (line in raw.lineSequence()) {
                if (line.contains("Client") && line.contains("Session") && line.contains("SRate")) {
                    val names = line.trim().split(WHITESPACE)
                    val rate = names.indexOf("SRate")
                    val usg = names.indexOf("Usg")
                    if (rate >= 0 && usg > rate) usageOffset = usg - rate
                    volumes = if (rate >= 0) VolumeColumns.of(names.drop(rate)) else null
                    continue
                }
                val g = TRACK.find(line)?.groupValues
                if (g == null) {
                    val m = MMAP_TRACK.find(line)?.groupValues ?: continue
                    val (pid, uid, session, port) = ints(m[1], m[2], m[3], m[4]) ?: continue
                    tracks += Player(
                        piid = port,
                        uid = uid,
                        pid = pid,
                        state = "started", // only active low-latency tracks are listed
                        usage = usageName(m[5].toIntOrNull(16)),
                        sessionId = session,
                        muted = if (m[6] == "true") "portMute" else "",
                    )
                    continue
                }
                val (id, pid, session) = ints(g[1], g[3], g[5]) ?: continue
                val uid = g[4].toIntOrNull() ?: uidOfPid[pid] ?: continue
                val cells = g[8].trim().split(WHITESPACE)
                val usage = cells.getOrNull(usageOffset)?.toIntOrNull(16)
                tracks += Player(
                    piid = id,
                    uid = uid,
                    pid = pid,
                    state = when (g[7].first()) {
                        'A', 'R', '1', '2' -> "started"
                        'P', 'p' -> "paused"
                        'T' -> "released"
                        'I' -> "idle"
                        else -> "stopped"
                    },
                    usage = usageName(usage),
                    sessionId = session,
                    muted = "",
                    mixerDb = volumes?.mixerDb(cells),
                    trackDb = volumes?.trackDb(cells),
                    shaperDb = volumes?.shaperDb(cells),
                )
            }
            return tracks
        }

        /**
         * Where a track line has its volumes, counted from the sample rate: the columns `G db`,
         * `L dB`, `R dB` and `VS dB` of the header (Track::appendDumpHeader), whose units are
         * words of their own there and not in the lines. Read from the header, like the usage:
         * builds differ in what comes between.
         */
        private class VolumeColumns(private val g: Int, private val l: Int, private val r: Int, private val vs: Int) {

            fun mixerDb(cells: List<String>): Float? = db(cells.getOrNull(g))

            fun trackDb(cells: List<String>): Float? {
                val left = db(cells.getOrNull(l)) ?: return null
                val right = db(cells.getOrNull(r)) ?: return null
                // The louder side: a track panned to one side still plays at that side's volume.
                return maxOf(left, right)
            }

            fun shaperDb(cells: List<String>): Float? = db(cells.getOrNull(vs))

            companion object {
                /** [fromRate]: the header's words from "SRate" on. Null when a column is missing. */
                fun of(fromRate: List<String>): VolumeColumns? {
                    val columns = fromRate.filterNot { it.equals("db", ignoreCase = true) }
                    val at = listOf("G", "L", "R", "VS").map { columns.indexOf(it) }
                    return if (at.any { it < 1 }) null else VolumeColumns(at[0], at[1], at[2], at[3])
                }

                /**
                 * A volume as printed (`%5.2g`: "-23", "-6.5", "0", "-1.2e+02"), and "-inf" for
                 * none at all. The volume shaper's has an "A" stuck to it while one is running.
                 */
                private fun db(cell: String?): Float? {
                    val text = cell?.trimEnd('A') ?: return null
                    if (text == "-inf") return SILENT_DB
                    return text.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(SILENT_DB, 40f)
                }

                private const val SILENT_DB = -120f
            }
        }

        /** AudioAttributes' name for an audio_usage_t value; null (unreadable) is [UNREADABLE_USAGE]. */
        private fun usageName(value: Int?): String =
            if (value == null) UNREADABLE_USAGE else USAGE_NAMES[value] ?: "USAGE_$value"

        /**
         * The first track of a playback thread, for when [audioFlingerTracks] read none; "no playback
         * threads" when the dump has none at all. Record threads count their tracks the same way, so
         * only counts under an "Output thread" header are used, and the closed threads AudioFlinger
         * still lists for a while have "- " in front of every line, so they don't count either.
         */
        private fun unreadTrack(raw: String): String? {
            val lines = raw.lines()
            var output = false
            var anyOutput = false
            for ((i, line) in lines.withIndex()) {
                when {
                    line.startsWith("Output thread ") -> {
                        output = true
                        anyOutput = true
                    }
                    line.startsWith("Input thread ") -> output = false
                    // The count is followed by the column header, then the first track.
                    output && TRACK_COUNT.containsMatchIn(line) -> return shorten(lines.getOrNull(i + 2) ?: line)
                }
            }
            return if (anyOutput) null else "no playback threads"
        }
    }
}
