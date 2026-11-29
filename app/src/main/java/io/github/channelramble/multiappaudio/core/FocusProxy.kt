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
 *   plays (also while car mode was on already), the app that had the car stops, or Android Auto's
 *   own start-of-session grab lands just after it asked (once per connection).
 * * "Another app has the car" means another app is playing (media, a navigation prompt, the
 *   assistant) or holds focus. Taking focus then would pause it or cut it off, so it waits.
 * * When that app stops, it waits [SETTLE_MS] for it to come back (a track change is a stop and a
 *   start 20 ms apart), so a track change in another app never pauses it.
 * * Once it has lost focus (to another app, or to the car when the driver picks the radio) it
 *   doesn't take it back on its own: only a new reason above does.
 * * When the car switches to another source, Android Auto takes focus from whoever had the car,
 *   the helper or another app (its "Request Android audio focus upon loss from HU"). Seen in the
 *   focus stack outside the connect grace ([Holder.ANDROID_AUTO] after [Holder.APP]), that is the
 *   car's choice: then another app stopping, or a prompt or notification sound ending, is no
 *   reason any more, only a pass-through app starting anew or a new connection. An app letting go
 *   looks the same unless a look catches the stack empty in between (Android Auto then releases
 *   the car, and takes focus again when the car answers), so then too a fresh start is needed,
 *   except from Android 16, where the focus event log tells the two apart ([carTookFocus]).
 * * Never during a call or while ringing; what it was about to do waits for the call to end. A
 *   pass-through app paused for the call and played again as it ends ([PassThroughPauses]) hasn't
 *   started anew: after the car's choice that play leaves the car alone.
 * * After the pass-through app stops it keeps focus for [HOLD_AFTER_STOP_MS], so a pause or the
 *   next video doesn't send the car away and back.
 * * At most [MAX_ASKS] requests in [ASK_WINDOW_MS], whatever happens, so it can never loop.
 * * With Android's multi-app audio mode really in effect ([multiFocusLive]; not on Motorola, which
 *   reports it on without applying it) a request pauses nobody, but Android Auto hears about an
 *   app that already had focus only when focus changes. There it asks whenever anything plays in
 *   the car, so the car always hears it.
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
        /** Android Auto is connected, or car mode is on. */
        val car: Boolean,
        /** An app whose focus requests Android really refuses (pass-through) is playing. */
        val passThroughPlaying: Boolean,
        /** Another app is playing or holds focus, so it has the car or must not be interrupted. */
        val othersHaveCar: Boolean,
        /** Any app is playing; only used in multi-app audio mode. */
        val anyPlaying: Boolean = passThroughPlaying || othersHaveCar,
        /** Android's multi-app audio mode is really in effect (see [multiFocusLive]). */
        val multiFocus: Boolean = false,
        /** Ringing, in a call or in a VoIP call. */
        val inCall: Boolean = false,
        /** Android Auto itself is connected, car mode aside: it starting is a new connection. */
        val projecting: Boolean = car,
        /** Who holds audio focus, from the focus stack read at [focusAt]; null when that can't be told. */
        val holder: Holder? = null,
        /** When [holder] was read (elapsedRealtime, at the start of its dump): each reading counts once. */
        val focusAt: Long = 0L,
        /**
         * From the same dump as [holder]: whether Android Auto's latest request took focus from an
         * app (see [carTookFocus]); null when that can't be told.
         */
        val carTookFocus: Boolean? = null,
    )

    /** Who holds audio focus, as far as the car is concerned (see [holderOf]). */
    enum class Holder {
        NOBODY,

        /** An app holds it for good (this helper too): the car plays the phone, or would for a paused app. */
        APP,

        /** Only a short request: a notification sound, a navigation prompt, a call, the assistant. */
        PROMPT,

        /** Android Auto holds it, maybe under a short request: the car isn't playing the phone. */
        ANDROID_AUTO,
    }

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
    private var projecting = false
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

    /** The car switched to another source (see the class comment); a fresh start or connection clears it. */
    private var carChoseSource = false

    /**
     * Whether the last [update] was in a call, when the last call ended, and whether the
     * pass-through app stopped during it after the car's choice (see [resumedAfterCall]).
     */
    private var inCall = false
    private var callEndedAt = Long.MIN_VALUE / 2
    private var stoppedInCallUnheard = false

    /** The last [Inputs.holder] taken in (null: unknown), and when it was read. */
    private var lastHolder: Holder? = null
    private var focusReadAt = 0L

    /**
     * Call whenever an input changes, and at the time it returns; [now] is elapsedRealtime.
     * Returns when to call it again (elapsedRealtime), or null.
     */
    fun update(i: Inputs, now: Long): Long? {
        // Android Auto starting while car mode was on already is a connection of its own: its
        // start-of-session grab lands seconds before it shows as connected, so a pass-through app
        // already playing counts as a fresh start, as when car mode is off.
        if (i.car && (!car || i.projecting && !projecting)) {
            carSince = now
            retriedThisSession = false
            startedThisSession = false
            retryAt = 0L
            carChoseSource = false
            lastHolder = null
            wanted = false
        }
        car = i.car
        projecting = i.projecting
        if (inCall && !i.inCall) callEndedAt = now
        inCall = i.inCall
        readFocus(i, now)
        val want = enabled && i.car && if (i.multiFocus) i.anyPlaying else i.passThroughPlaying
        val wasWanted = wanted
        val othersHad = othersHadCar
        wanted = want
        othersHadCar = i.othersHaveCar
        if (i.othersHaveCar) settleUntil = 0L else if (othersHad) settleUntil = now + SETTLE_MS

        if (!want) {
            // What it was about to do is kept: a blip shorter than START_GAP_MS doesn't drop it,
            // and a longer stop is a fresh start next time anyway.
            if (wasWanted) {
                lastWantedAt = now
                stoppedInCallUnheard = i.inCall && carChoseSource
            }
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
                },
                now,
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
            if (!wasWanted && (!startedThisSession || now - lastWantedAt >= START_GAP_MS)) {
                if (resumedAfterCall(now)) {
                    note("a pass-through app plays again after the call, but the car chose its own source: leaving it")
                } else {
                    pending = Reason.START
                    // Pressing play anew takes the car back from its own source, as any app's play would.
                    carChoseSource = false
                }
            }
            if (othersHad && !i.othersHaveCar && pending == null) {
                if (carChoseSource) note("another app stopped, but the car chose its own source: leaving it")
                else pending = Reason.OTHER_STOPPED
            }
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
        ask(reason, now)
        return null
    }

    /**
     * Takes in a new reading of who holds focus. Android Auto taking it from an app (the helper
     * included: its own loss counts as an app having had it) is the car switching to another
     * source, unless it's Android Auto's own grab as it connects.
     */
    private fun readFocus(i: Inputs, now: Long) {
        val holder = i.holder ?: return
        // A reading taken before the helper's own last request, loss or give-back is out of date.
        if (!i.car || i.multiFocus || i.focusAt <= focusReadAt) return
        focusReadAt = i.focusAt
        val before = lastHolder
        lastHolder = holder
        when (holder) {
            // An app's request takes focus from Android Auto: the car plays the phone again.
            Holder.APP -> carChoseSource = false
            Holder.ANDROID_AUTO -> if (before == Holder.APP && !asked && !carChoseSource && now - carSince >= CONNECT_GRACE_MS) {
                if (i.carTookFocus == false) {
                    // Its request took focus from nobody: the app that had the car let go first,
                    // and Android Auto only took focus back after releasing the car. Or the loss is
                    // still fading out, to be logged a moment later. Either way not the car's choice
                    // yet: keep the earlier reading, so a later look still sees the change.
                    lastHolder = Holder.APP
                    return
                }
                carChoseSource = true
                pending = null
                retryAt = 0L
                lastNote = null
                log.add("proxy", "Android Auto took focus from the app that had the car (another source, or leaving the car): leaving it until a pass-through app starts anew")
            }
            else -> Unit
        }
    }

    /**
     * Whether a pass-through app playing again at [now] is the play PassThroughPauses gives the
     * apps it paused for a call, shortly after it ends, while the car still plays the source it
     * chose. That play is the helper's, not the driver pressing play: a normal app in its place
     * would have lost focus to the car for good, and nothing would play it again.
     */
    private fun resumedAfterCall(now: Long): Boolean =
        stoppedInCallUnheard && carChoseSource && !inCall && now - callEndedAt < CALL_RESUME_MS

    /** Logs [why] unless it was the last thing noted, so a repeated decision isn't logged each scan. */
    private fun note(why: String) {
        if (why != lastNote) log.add("proxy", why)
        lastNote = why
    }

    private fun ask(reason: Reason, now: Long) {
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
            else -> {
                log.add("proxy", "focus was refused (result $result): the car won't play pass-through apps on their own")
                return
            }
        }
        // The stack changed under any dump already on its way; the next reading starts afresh.
        lastHolder = null
        focusReadAt = now
    }

    private fun giveBack(why: String, now: Long) {
        gate.abandon()
        log.add("proxy", "gave focus back ($why)")
        asked = false
        holding = false
        releaseAt = 0L
        // Android Auto takes focus once nobody holds it: that's not the car choosing a source.
        lastHolder = null
        focusReadAt = now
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
                // Whoever took it is on top of the stack now: the next reading tells who it was.
                lastHolder = Holder.APP
                focusReadAt = now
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
        carChoseSource = false
        lastHolder = null
    }

    fun describe(): String = when {
        !enabled -> "off"
        holding && !wanted -> "holding focus a moment after the app stopped"
        holding -> "holding focus so the car plays the pass-through app"
        asked -> "waiting for focus"
        !wanted -> "idle"
        carChoseSource -> "left the car's choice alone"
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

        /**
         * How long after a call ends a pass-through app that stopped during it and plays again is
         * PassThroughPauses' play: its delay, and a start gap more for the play to show.
         */
        const val CALL_RESUME_MS = PassThroughPauses.RESUME_DELAY_MS + START_GAP_MS

        /** The API level from which FocusRequester logs focus losses (Android 16), see [carTookFocus]. */
        const val LOSSES_LOGGED_SDK = 36

        const val MAX_ASKS = 4
        const val ASK_WINDOW_MS = 60_000L

        /**
         * Who holds focus in [stack] (bottom first, as AudioDump reads it). Android Auto anywhere in
         * it comes first: a request for good removes every entry below it, so Android Auto still
         * being there means no app has taken focus from it since, only short requests on top.
         */
        fun holderOf(stack: List<AudioDump.FocusEntry>): Holder = when {
            stack.any { it.pkg == ProblemReport.ANDROID_AUTO } -> Holder.ANDROID_AUTO
            stack.any { it.gain == "GAIN" } -> Holder.APP
            stack.isNotEmpty() -> Holder.PROMPT
            else -> Holder.NOBODY
        }

        /**
         * Whether Android Auto's latest request for good took focus from an app, from
         * MediaFocusControl's event log ([AudioDump.focusEvents]): an app's permanent loss follows
         * it before any later request for good (the loss of an app whose sound was faded out comes
         * a few seconds late, after other short requests maybe, as on 11-28 at 22:41:49-51).
         * True: the car took its audio (the driver picked another source; or Android Auto's grab
         * as the drive ends). False: the request took nothing, so nobody held focus any more and
         * Android Auto only took it back after releasing the car. Null: no such request in the log.
         * Only a log with losses in it can say true: see [carTookFocus].
         */
        fun androidAutoTookFocus(events: List<AudioDump.FocusEvent>): Boolean? {
            val last = events.indexOfLast {
                it.kind == AudioDump.FocusEvent.Kind.REQUEST && it.forGood && it.pkg == ProblemReport.ANDROID_AUTO
            }
            if (last < 0) return null
            for (e in events.subList(last + 1, events.size)) {
                // A later request for good would be what any loss after it belongs to.
                if (e.kind == AudioDump.FocusEvent.Kind.REQUEST && e.forGood) return false
                if (e.kind == AudioDump.FocusEvent.Kind.LOSS && e.forGood && e.pkg != ProblemReport.ANDROID_AUTO) return true
            }
            return false
        }

        /**
         * [androidAutoTookFocus] where the log can tell, on Android [sdk], for [Inputs.carTookFocus].
         * FocusRequester logs losses from Android 16 (and 15 QPR2, which shares 15's API level).
         * Before that the log has requests and abandons only, so every request of Android Auto's
         * would seem to take nothing and the car's choice would never count: unknown there, and
         * the stack alone decides (Android Auto after an app, outside the connect grace).
         */
        fun carTookFocus(events: List<AudioDump.FocusEvent>, sdk: Int): Boolean? =
            if (sdk < LOSSES_LOGGED_SDK) null else androidAutoTookFocus(events)

        /**
         * Whether Android's multi-app audio mode is really in effect, from [dump], for
         * [Inputs.multiFocus]. Some builds report it on without acting on it: Motorola's only does
         * while Smart Connect shows a desktop, and any other shows itself by a media app holding
         * plain focus in the ordinary stack, which the mode never allows. An external focus policy
         * decides on its own. In each of these a request still pauses the app holding focus.
         */
        fun multiFocusLive(dump: AudioDump?, manufacturer: String): Boolean =
            dump?.multiAudioFocusEnabled == true && !manufacturer.equals("motorola", ignoreCase = true) &&
                dump.externalFocusPolicy != true && !dump.mediaGainInFocusStack
    }
}
