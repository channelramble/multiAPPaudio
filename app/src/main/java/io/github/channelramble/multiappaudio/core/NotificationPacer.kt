package io.github.channelramble.multiappaudio.core

/**
 * Paces the helper's notification updates. Android drops an update to a notification that's
 * already showing once an app posts more than five a second (NotificationManagerService's enqueue
 * rate check), without a word, and the one dropped can be the last: tapping + quickly left an old
 * level in the shade, and nothing posted it again because nothing changed after.
 *
 * So updates go out at least [MIN_GAP_MS] apart, a change always waits [DEBOUNCE_MS] for the next
 * (a slider drag is many changes), the newest state is always the one that goes out last, and an
 * update that came close behind another is posted once more [CONFIRM_MS] later in case Android
 * dropped it anyway. Plain bookkeeping on elapsedRealtime: the service posts and keeps the timers.
 */
class NotificationPacer {

    private var lastPostAt = Long.MIN_VALUE / 2
    private var lastKey: String? = null

    /** Something changed at [now]: how long to wait before posting it. */
    fun delayFor(now: Long): Long = maxOf(DEBOUNCE_MS, lastPostAt + MIN_GAP_MS - now)

    /** Whether to post the state [key]: it differs from the last one posted, or [confirm] (the confirming post) asks for it again. */
    fun shouldPost(key: String, confirm: Boolean): Boolean = confirm || key != lastKey

    /**
     * [key] was posted at [now]. Returns when to post it once more to be sure it landed
     * (elapsedRealtime), or null when it came after a quiet spell: Android doesn't drop those.
     */
    fun posted(key: String, now: Long, confirm: Boolean): Long? {
        val crowded = now - lastPostAt < CONFIRM_MS
        lastPostAt = now
        lastKey = key
        return if (crowded && !confirm) now + CONFIRM_MS else null
    }

    companion object {
        /** Four a second at most, under Android's five. */
        const val MIN_GAP_MS = 250L
        const val DEBOUNCE_MS = 150L
        const val CONFIRM_MS = 1_000L
    }
}
