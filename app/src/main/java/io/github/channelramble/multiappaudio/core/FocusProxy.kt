package io.github.channelramble.multiappaudio.core

import android.media.AudioManager

/**
 * Speaks for pass-through apps while Android Auto is projecting.
 *
 * Android Auto only asks the car for its audio when an app on the phone takes audio focus away
 * from it. As a session starts it requests focus itself ("Requesting initial Android audio
 * focus"), tells the car it needs no audio (AUDIO_FOCUS_RELEASE), and from then on forwards every
 * app's focus request to the car, except calls and notification sounds (seen in Android Auto 18.1's
 * own log and code on a razr fold 2026). A pass-through app never asks for focus, so on its own it
 * plays into a car that isn't listening: Android Auto captures the sound, can't send it ("Couldn't
 * get bottom half"), and the car shows its volume but plays nothing.
 *
 * So while Android Auto is connected and a pass-through app is playing, and no other app has the
 * car, the helper takes focus in its place, the way the app itself would have. Rules, each from a
 * failure it prevents:
 *
 * * It asks only for a reason, never on a timer: a pass-through app starts playing (a pause or a
 *   track change shorter than [START_GAP_MS] isn't a new start), Android Auto connects while one
 *   plays, the app that had the car stops, or Android Auto's own start-of-session grab lands just
 *   after it asked (once per connection).
 * * "Another app has the car" means another app is playing (media, a navigation prompt, the
 *   assistant) or holds focus. Taking focus then would pause it or cut it off, so it waits.
 * * When that app stops, it waits [SETTLE_MS] for it to come back (a track change is a stop and a
 *   start 20 ms apart), so a track change in another app never pauses it.
 * * Once it has lost focus (to another app, or to the car when the driver picks the radio) it
 *   doesn't take it back on its own: only a new reason above does.
 * * Never during a call or while ringing; what it was about to do waits for the call to end.
 * * After the pass-through app stops it keeps focus for [HOLD_AFTER_STOP_MS], so a pause or the
 *   next video doesn't send the car away and back.
 * * At most [MAX_ASKS] requests in [ASK_WINDOW_MS], whatever happens, so it can never loop.
 * * With Android's multi-app audio mode live (not on Motorola) a request pauses nobody, but
 *   Android Auto hears about an app that already had focus only when focus changes. There it asks
 *   whenever anything plays in the car, so the car always hears it.
 *
 * Pure bookkeeping: the focus calls go through [Gate] so this can be tested without a device.
 */
class FocusProxy(private val gate: Gate, private val log: EventLog) {

    interface Gate {
        /** Asks for media focus; returns an AudioManager.AUDIOFOCUS_REQUEST_ result. */
        fun request(): Int

        fun abandon()
    }

    /** Everything the helper decides on, read fresh for each [update]. */
    data class Inputs(
        /** Android Auto is connected. */
        val car: Boolean,
        /** An app whose focus requests Android really refuses (pass-through) is playing. */
        val passThroughPlaying: Boolean,
        /** Another app is playing or holds focus, so it has the car or must not be interrupted. */
        val othersHaveCar: Boolean,
        /** Any app is playing; only used in multi-app audio mode. */
        val anyPlaying: Boolean = passThroughPlaying || othersHaveCar,
        /** Android's multi-app audio mode is live. */
        val multiFocus: Boolean = false,
        /** Ringing, in a call or in a VoIP call. */
        val inCall: Boolean = false,
    )

    private enum class Reason(val text: String) {
        START("a pass-through app is playing in the car"),
        OTHER_STOPPED("the app that had the car stopped"),
        RETRY("Android Auto took focus back while connecting"),
        MULTI("media is playing in the car (multi-app audio)"),
    }

    var enabled = true

    /** Whether the helper holds focus right now, as far as it has been told. */
    var holding = false
        private set

    /** Asked, and neither refused nor lost for good since. */
    private var asked = false
    private var wanted = false
    private var othersHadCar = false
    private var car = false
    private var carSince = 0L
    private var startedThisSession = false
    private var lastWantedAt = Long.MIN_VALUE / 2
    private var pending: Reason? = null
    private var settleUntil = 0L
    private var releaseAt = 0L
    private var retryAt = 0L
    private var retriedThisSession = false
    private val askTimes = ArrayDeque<Long>()
    private var lastNote: String? = null

    /**
     * Call whenever an input changes, and at the time it returns; [now] is elapsedRealtime.
     * Returns when to call it again (elapsedRealtime), or null.
     */
    fun update(i: Inputs, now: Long): Long? {
        if (i.car && !car) {
            carSince = now
            retriedThisSession = false
            startedThisSession = false
            retryAt = 0L
        }
        car = i.car
        val want = enabled && i.car && if (i.multiFocus) i.anyPlaying else i.passThroughPlaying
        val wasWanted = wanted
        val othersHad = othersHadCar
        wanted = want
        othersHadCar = i.othersHaveCar
        if (i.othersHaveCar) settleUntil = 0L else if (othersHad) settleUntil = now + SETTLE_MS

        if (!want) {
            // What it was about to do is kept: a blip shorter than START_GAP_MS doesn't drop it,
            // and a longer stop is a fresh start next time anyway.
            if (wasWanted) lastWantedAt = now
            if (!asked) {
                holding = false
                releaseAt = 0L
                return null
            }
            // Keep it a moment after the app stops: a pause or the next video shouldn't send the
            // car away and back. Android Auto disconnecting, or the switch, gives it back at once.
            if (i.car && enabled) {
                if (releaseAt == 0L) releaseAt = now + HOLD_AFTER_STOP_MS
                if (now < releaseAt) return releaseAt
            }
            giveBack(
                when {
                    !i.car -> "Android Auto disconnected"
                    !enabled -> "switched off"
                    else -> "nothing it speaks for is playing"
                }
            )
            return null
        }
        releaseAt = 0L
        if (asked) {
            pending = null
            return null
        }

        // New reasons to ask.
        if (i.multiFocus) {
            if (pending == null) pending = Reason.MULTI
        } else {
            if (!wasWanted && (!startedThisSession || now - lastWantedAt >= START_GAP_MS)) pending = Reason.START
            if (othersHad && !i.othersHaveCar && pending == null) pending = Reason.OTHER_STOPPED
            if (retryAt != 0L && now >= retryAt) {
                retryAt = 0L
                if (pending == null) pending = Reason.RETRY
            }
        }
        startedThisSession = true
        val reason = pending ?: return retryAt.takeIf { it != 0L }

        if (i.inCall) return null // the call ending is an input change, which brings this back
        if (reason != Reason.MULTI) {
            if (i.othersHaveCar) {
                // A start waits for the other app (a prompt, a notification sound) to finish. The
                // other app stopping only counts once it has really stopped.
                if (reason == Reason.OTHER_STOPPED) pending = null
                return null
            }
            // Let a stop settle (a track change is a stop and a start 20 ms apart).
            if (now < settleUntil) return settleUntil
        }
        // Never loop, whatever the inputs do.
        while (askTimes.isNotEmpty() && now - askTimes.first() >= ASK_WINDOW_MS) askTimes.removeFirst()
        if (askTimes.size >= MAX_ASKS) {
            note("asked $MAX_ASKS times in a minute: waiting before asking again")
            return askTimes.first() + ASK_WINDOW_MS
        }
        askTimes.addLast(now)
        pending = null
        ask(reason)
        return null
    }

    /** Logs [why] unless it was the last thing noted, so a repeated decision isn't logged each scan. */
    private fun note(why: String) {
        if (why != lastNote) log.add("proxy", why)
        lastNote = why
    }

    private fun ask(reason: Reason) {
        lastNote = null
        when (val result = gate.request()) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                asked = true
                holding = true
                log.add("proxy", "took focus (${reason.text})")
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                asked = true
                log.add("proxy", "focus will come once a call or prompt ends (${reason.text})")
            }
            else -> log.add("proxy", "focus was refused (result $result): the car won't play pass-through apps on their own")
        }
    }

    private fun giveBack(why: String) {
        gate.abandon()
        log.add("proxy", "gave focus back ($why)")
        asked = false
        holding = false
        releaseAt = 0L
    }

    /**
     * From the focus listener; [now] is elapsedRealtime. Returns when [update] should run again
     * (elapsedRealtime) to ask once more, or null.
     */
    fun onFocusChange(change: Int, now: Long): Long? {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                holding = true
                log.add("proxy", "has focus")
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                // Another app or the car took it for good, and Android has dropped the request.
                holding = false
                asked = false
                releaseAt = 0L
                if (car && wanted && !retriedThisSession && now - carSince < CONNECT_GRACE_MS) {
                    // Android Auto requests focus itself as a session starts. If that landed just
                    // after the helper asked, the car was told to let go: ask once more.
                    retriedThisSession = true
                    retryAt = now + RETRY_DELAY_MS
                    log.add("proxy", "lost focus while Android Auto was connecting; asking once more shortly")
                    return retryAt
                }
                log.add("proxy", "lost focus to another app or the car")
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                holding = false
                log.add("proxy", "focus interrupted for a moment")
            }
        }
        return null
    }

    /** Drops everything, e.g. when the helper stops. */
    fun release() {
        if (asked) gate.abandon()
        asked = false
        holding = false
        wanted = false
        pending = null
        releaseAt = 0L
        retryAt = 0L
    }

    fun describe(): String = when {
        !enabled -> "off"
        holding && !wanted -> "holding focus a moment after the app stopped"
        holding -> "holding focus so the car plays the pass-through app"
        asked -> "waiting for focus"
        !wanted -> "idle"
        othersHadCar -> "not needed: another app has the car"
        pending != null -> "about to ask (${pending?.text})"
        retryAt != 0L -> "asking again shortly"
        else -> "left the car's choice alone"
    }

    companion object {
        /** How long after Android Auto connects a lost focus counts as its own start-of-session grab. */
        const val CONNECT_GRACE_MS = 15_000L
        const val RETRY_DELAY_MS = 1_500L

        /** How long the other app has to stay stopped before the helper steps in. */
        const val SETTLE_MS = 1_500L

        /** A pass-through app that stopped for less than this and plays again hasn't started anew. */
        const val START_GAP_MS = 3_000L

        /** How long to keep focus after the pass-through app stops. */
        const val HOLD_AFTER_STOP_MS = 12_000L

        const val MAX_ASKS = 4
        const val ASK_WINDOW_MS = 60_000L
    }
}
