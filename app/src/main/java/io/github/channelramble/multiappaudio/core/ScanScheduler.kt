package io.github.channelramble.multiappaudio.core

import java.util.TreeSet

/**
 * Decides when to read the players. Each scan is a full system dump (see [AudioDump]) that the
 * audio services pay for, so events ask for scans freely and this keeps them in check:
 *
 * * **Requests that land close together share one scan.** A scan already due around the time
 *   asked for covers it, and the further off that time is, the wider "around" gets, so a stream
 *   of events doesn't queue a follow-up for each. A request's own times are all kept: a schedule
 *   like 0, 120, 300, 550 ms means to look at each of those moments.
 * * **A scan starts no sooner than twice what the last one took after that one ended**, so the
 *   audio services spend at most a third of their time dumping, however slow a dump is that day.
 *   An urgent request skips that wait once: a player has just started, and every moment until its
 *   scan is a moment it plays at the wrong level. On a Pixel 10 Pro Fold a dump takes 40 to 230
 *   ms while music starts, so the wait was up to half a second of loud sound.
 * * **A budget turns a stream of scans into a trickle.** [BUDGET] scans can run back to back and
 *   one is earned back every [REFILL_MS]. If the budget stays nearly empty for [SLOW_AFTER_MS]
 *   (some app keeps starting and stopping players: a game, endless scrolling) and none of those
 *   scans finds a new session of an adjusted app, one is earned back only every
 *   [SLOW_REFILL_MS]. A scan that finds one, or an important request, ends that at once: an
 *   adjusted app's next player must still get its level before it makes much sound.
 *
 * One scan at a time: [start] it when [nextAt] comes, and report its end with [finished]. Plain
 * bookkeeping on an injected clock (elapsedRealtime), so it can be tested without a device. Not
 * thread-safe: the service thread only.
 */
class ScanScheduler(private val clock: () -> Long) {

    private val due = TreeSet<Long>()
    private var running = false
    private var lastEnd: Long? = null
    private var lastTookMs = 0L
    private var budget = BUDGET.toDouble()
    private var budgetAt = clock()

    /** Since when the budget has been nearly empty with nothing new found, or null. */
    private var lowSince: Long? = null

    /** An urgent request is waiting: the next scan needn't keep its distance from the last. */
    private var urgent = false

    /** A scan has [start]ed and not [finished] yet. */
    val isRunning: Boolean get() = running

    /** A scan is waiting to run. */
    val hasDue: Boolean get() = due.isNotEmpty()

    /** When the last scan ended (elapsedRealtime), or null before the first. */
    val lastEndAt: Long? get() = lastEnd

    /** Scans are down to one every [SLOW_REFILL_MS] (see the class comment). */
    val isSlowedDown: Boolean
        get() {
            val now = clock()
            refill(now)
            return slow(now)
        }

    /**
     * Asks for a scan after each of [delaysMs] from now. [important]: a specific sign that a look
     * is needed (an adjusted app's media session getting ready to play, an output change, the
     * car, someone looking at the panel), not one of the playback callback's many changes. It
     * ends a slowdown. [urgent]: a player has just started playing, so the first of these scans
     * starts as soon as no other is running, while the budget lasts.
     */
    fun request(vararg delaysMs: Long, important: Boolean = false, urgent: Boolean = false) {
        val now = clock()
        if (important) lowSince = null
        if (urgent) this.urgent = true
        // Only scans queued before this request can cover its times, so a schedule is kept whole.
        val added = ArrayList<Long>(delaysMs.size)
        for (delay in delaysMs) {
            val at = now + delay
            val near = due.floor(at + MERGE_MS)
            if (near == null || near < at - maxOf(MERGE_MS, delay / 2)) added += at
        }
        due += added
        while (due.size > MAX_DUE) due.pollLast()
    }

    /** When the next scan may start (elapsedRealtime), or null: none is due, or one is running. */
    fun nextAt(): Long? = plan(clock())

    /** Starts the next scan if its time has come; true if it has. */
    fun start(): Boolean {
        val now = clock()
        val at = plan(now) ?: return false
        if (at > now) return false
        // One look serves everything that was due by now.
        due.headSet(now, true).clear()
        budget = (budget - 1).coerceAtLeast(0.0)
        if (budget < LOW_BUDGET && lowSince == null) lowSince = now
        running = true
        urgent = false
        return true
    }

    /**
     * The scan [start] began has ended, after [tookMs]. [foundNew]: it found a session of an
     * adjusted app that had no effect yet, so the scans are paying off.
     */
    fun finished(tookMs: Long, foundNew: Boolean = false) {
        running = false
        lastEnd = clock()
        lastTookMs = tookMs.coerceAtLeast(0)
        if (foundNew) lowSince = null
    }

    private fun plan(now: Long): Long? {
        refill(now)
        if (running) return null
        val first = due.firstOrNull() ?: return null
        val end = lastEnd ?: return first
        if (urgent && budget >= 1) return first
        val spacing = 2 * lastTookMs
        val gap = if (budget >= 1) maxOf(MIN_GAP_MS, spacing) else maxOf(refillMs(now), spacing)
        return maxOf(first, end + gap.coerceAtMost(MAX_GAP_MS))
    }

    private fun refill(now: Long) {
        val earned = (now - budgetAt).coerceAtLeast(0).toDouble() / refillMs(budgetAt)
        budget = (budget + earned).coerceAtMost(BUDGET.toDouble())
        budgetAt = now
        if (budget >= LOW_BUDGET) lowSince = null else if (lowSince == null) lowSince = now
    }

    private fun refillMs(at: Long): Long = if (slow(at)) SLOW_REFILL_MS else REFILL_MS

    private fun slow(at: Long): Boolean = lowSince.let { it != null && at - it >= SLOW_AFTER_MS }

    companion object {
        /** Scans allowed back to back, and how long each one takes to earn back. */
        const val BUDGET = 16
        const val REFILL_MS = 750L

        /** How long the budget may stay nearly empty before scans slow down further, and to what. */
        const val SLOW_AFTER_MS = 60_000L
        const val SLOW_REFILL_MS = 5_000L

        /** "Nearly empty": fewer scans left than this. */
        private const val LOW_BUDGET = 2.0

        /** Requests this close to a scan already due share it. */
        const val MERGE_MS = 40L

        /** Least and most time between one scan's end and the next one's start. */
        const val MIN_GAP_MS = 50L
        const val MAX_GAP_MS = 10_000L

        /** Most scans queued at once; the latest go first. */
        const val MAX_DUE = 32
    }
}
