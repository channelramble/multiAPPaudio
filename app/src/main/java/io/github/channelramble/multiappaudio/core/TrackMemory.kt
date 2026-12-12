package io.github.channelramble.multiappaudio.core

/**
 * How loud the loud parts of tracks were found to be (see MusicBalance.trackChanged), so that a
 * song heard before is held right from its first second. Kept by a hash of what names the
 * track, never by the name: what someone listens to is nobody's business, a saved file's
 * included (and the file it is kept in is left out of backups).
 *
 * A track is only taken at its word once most of it was heard: the first forty seconds of a
 * song are often its quiet intro, and remembered as "this is how loud it gets" they would have
 * it turned up into its own loud part the next time. A part of a track can only say that the
 * track gets at least that loud.
 *
 * Least recently used first; [MAX] at most. Pure, not thread-safe.
 */
class TrackMemory(saved: String = "") {

    private val tracks = LinkedHashMap<String, Float>(64, 0.75f, true)

    /** Whether anything was learned since this was last set to false: worth saving. */
    var changed = false

    init {
        for (entry in saved.split(';')) {
            val loud = entry.substringAfter('=', "").toFloatOrNull()?.takeIf { it.isFinite() } ?: continue
            val key = entry.substringBefore('=')
            if (key.isNotEmpty()) tracks[key] = loud.coerceIn(MIN_DB, 0f)
        }
        while (tracks.size > MAX) tracks.remove(tracks.keys.first())
    }

    /** How loud the loud parts of the track [key] get, if it is known. */
    fun known(key: String): Float? = tracks[key]

    /**
     * The track [key] was heard, and its loud parts reached [loudDb]. [whole]: most of it was
     * heard, so that is how loud it gets; otherwise only that it gets at least that loud.
     */
    fun remember(key: String, loudDb: Float, whole: Boolean) {
        if (!loudDb.isFinite()) return
        val loud = loudDb.coerceIn(MIN_DB, 0f)
        val before = tracks[key]
        when {
            before == loud -> return
            whole || (before != null && loud > before) -> tracks[key] = loud
            else -> return
        }
        while (tracks.size > MAX) tracks.remove(tracks.keys.first())
        changed = true
    }

    val size: Int get() = tracks.size

    /** Everything known, to be saved and passed in again. */
    fun saved(): String = tracks.entries.joinToString(";") { "${it.key}=${it.value}" }

    companion object {
        const val MAX = 500
        private const val MIN_DB = -60f

        /**
         * What the track [track] of [pkg] is kept by, or null when the app says nothing to
         * tell it by. [track] is SessionWatcher's: media id, title and length, joined by "|";
         * the length is left out, since some apps only add it a moment later.
         */
        fun key(pkg: String, track: String): String? {
            val name = track.substringBeforeLast('|')
            if (name == "null|null" || name.isEmpty()) return null
            var h = -0x340d631b7bdddcdbL // FNV-1a, 64 bit
            for (c in "$pkg|$name") {
                h = h xor c.code.toLong()
                h *= 0x100000001b3L
            }
            return java.lang.Long.toHexString(h)
        }

        /** How long [track] is, where its app says. */
        fun lengthMs(track: String): Long? = track.substringAfterLast('|', "").toLongOrNull()?.takeIf { it > 0 }
    }
}
