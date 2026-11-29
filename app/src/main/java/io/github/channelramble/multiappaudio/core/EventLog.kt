package io.github.channelramble.multiappaudio.core

import android.util.Log
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.Locale

/**
 * Small thread-safe ring buffer of human-readable events, also mirrored to logcat.
 *
 * Each line starts with the date and time ("11-28 22:41:49.007"), the same form as the system
 * dumps a report puts next to it: the helper runs for days, so a time alone doesn't say which
 * drive a line is from. [now] is read for every line, in the phone's current time zone, so the
 * log stays in step with the dumps after travelling.
 */
class EventLog(
    private val capacity: Int = 600,
    private val now: () -> ZonedDateTime = { ZonedDateTime.now() },
) {
    private val lines = ArrayDeque<String>(capacity)

    @Synchronized
    fun add(tag: String, message: String) {
        val line = "${STAMP.format(now())} [$tag] $message"
        Log.i(LOG_TAG, line)
        if (lines.size >= capacity) lines.removeFirst()
        lines.addLast(line)
    }

    @Synchronized
    fun dump(): String = lines.joinToString("\n")

    @Synchronized
    fun clear() = lines.clear()

    /** Runs a callback from the system, logging instead of crashing the service on failure. */
    inline fun guard(where: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            add("error", "$where: ${brief(t)}")
        }
    }

    companion object {
        const val LOG_TAG = "MultiAppAudio"
        private const val BRIEF_LINES = 4

        /** Immutable, so safe from any thread (SimpleDateFormat isn't). */
        private val STAMP = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS", Locale.US)

        /**
         * [t] on one line: the message and the first few frames, then the root cause and where it
         * was thrown, which a wrapped exception only shows further down.
         */
        fun brief(t: Throwable): String {
            val trace = t.stackTraceToString().lines().map { it.trim() }.filter { it.isNotEmpty() }
            val kept = trace.take(BRIEF_LINES).toMutableList()
            val cause = trace.indexOfLast { it.startsWith("Caused by:") }
            if (cause >= BRIEF_LINES) {
                kept += trace[cause]
                trace.getOrNull(cause + 1)?.takeIf { it.startsWith("at ") }?.let { kept += it }
            }
            return kept.joinToString(" | ")
        }
    }
}
