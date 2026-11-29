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
 * So while Android Auto is connected, a pass-through app is playing, and no other app has the car
 * (playing, or holding media focus), the helper takes focus in its place. The pass-through app
 * still holds none, so it still can't be paused or swapped out.
 *
 * When it asks: only at a fresh reason (Android Auto connects, a pass-through app starts, the app
 * that had the car stops or lets go), never on a timer, and never while another app plays or a
 * prompt speaks, since taking focus then would pause it. One exception covers a race: if Android
 * Auto's own grab at the start of a session lands just after the helper asked, it asks once more.
 * If the car takes its audio back later (another source, a call), the helper loses focus like any
 * app and leaves it there, so it can never fight the car or the driver.
 *
 * Pure bookkeeping: the focus calls go through [Gate] so this can be tested without a device.
 */
class FocusProxy(private val gate: Gate, private val log: EventLog) {

    interface Gate {
        /** Asks for media focus; returns an AudioManager.AUDIOFOCUS_REQUEST_ result. */
        fun request(): Int

        fun abandon()
    }

    var enabled = true

    /** Whether the helper holds focus right now, as far as it has been told. */
    var holding = false
        private set

    /** Asked and neither refused nor lost for good since. */
    private var asked = false
    private var wanted = false
    private var othersHaveCar = false
    private var car = false
    private var carSince = 0L

    /** When to ask once more after Android Auto's own grab at the start of a session (0 = no). */
    private var retryAt = 0L
    private var retriedThisSession = false

    /**
     * Call whenever any input changes; [now] is elapsedRealtime.
     * [car]: Android Auto is connected. [passThroughPlaying]: a pass-through app is playing.
     * [othersHaveCar]: another app is playing (media, a navigation prompt, the assistant) or holds
     * media focus, so it has, or is getting, the car's audio, or must not be interrupted.
     */
    fun update(car: Boolean, passThroughPlaying: Boolean, othersHaveCar: Boolean, now: Long) {
        if (car && !this.car) {
            carSince = now
            retriedThisSession = false
        }
        this.car = car
        val want = enabled && car && passThroughPlaying
        val wasWanted = wanted
        val othersHadCar = this.othersHaveCar
        wanted = want
        this.othersHaveCar = othersHaveCar
        if (!want) {
            if (asked) {
                gate.abandon()
                log.add("proxy", "gave focus back (${if (!car) "Android Auto disconnected" else "the pass-through app stopped"})")
            }
            asked = false
            holding = false
            retryAt = 0L
            return
        }
        if (othersHaveCar || asked) return
        when {
            !wasWanted -> ask("a pass-through app is playing in the car on its own")
            // Also right after connecting: Android Auto's grab pauses whatever else was playing
            // and leaves the pass-through app unheard.
            othersHadCar -> ask("the app that had the car stopped")
            retryAt != 0L && now >= retryAt -> {
                retryAt = 0L
                ask("Android Auto took focus back while connecting")
            }
            // Lost focus earlier and nothing new has happened: leave it.
        }
    }

    private fun ask(because: String) {
        when (val result = gate.request()) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                asked = true
                holding = true
                log.add("proxy", "took focus for the pass-through app ($because)")
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                asked = true
                log.add("proxy", "focus will come once a call or prompt ends ($because)")
            }
            else -> log.add("proxy", "focus was refused (result $result): the car won't play pass-through apps on their own")
        }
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
        retryAt = 0L
    }

    fun describe(): String = when {
        !enabled -> "off"
        holding -> "holding focus for a pass-through app"
        asked -> "waiting for focus"
        wanted && othersHaveCar -> "not needed: another app has the car"
        wanted && retryAt != 0L -> "asking again shortly"
        wanted -> "lost focus, leaving it"
        else -> "idle"
    }

    companion object {
        /** How long after Android Auto connects a lost focus counts as its own start-of-session grab. */
        const val CONNECT_GRACE_MS = 15_000L
        const val RETRY_DELAY_MS = 1_500L
    }
}
