package io.github.channelramble.multiappaudio.core

import android.media.AudioManager

/**
 * Speaks for pass-through apps while Android Auto is projecting.
 *
 * Android Auto holds the phone's audio focus itself (an ordinary AUDIOFOCUS_GAIN request from
 * com.google.android.projection.gearhead) for as long as the car hasn't given the phone its
 * audio. It asks the car when a phone app takes that focus away from it. A pass-through app never
 * asks for focus, so on its own it plays into a car that isn't listening: the video runs and
 * nothing is heard. Observed on a razr fold 2026: Android Auto on top of the focus stack, YouTube
 * playing, no sound.
 *
 * So while Android Auto is connected and a pass-through app is playing with nothing else playing,
 * the helper takes focus in its place. The pass-through app still holds none, so it still can't
 * be paused or swapped out. The helper asks only at a fresh reason to (the car connects, the
 * pass-through app starts, the other app that had the car stops), never on a timer, and it never
 * asks while another app is playing, because that would pause that app. If the car takes its
 * audio back (another source, a call), the helper loses focus like any app and leaves it there,
 * so the worst it does is bring the car back to the phone once.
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
    private var othersPlaying = false

    /**
     * Call whenever any input changes.
     * [car]: Android Auto is connected. [passThroughPlaying]: a pass-through app is playing.
     * [othersPlaying]: some other app is playing, so it has (or is getting) the car's audio.
     */
    fun update(car: Boolean, passThroughPlaying: Boolean, othersPlaying: Boolean) {
        val want = enabled && car && passThroughPlaying
        val wasWanted = wanted
        val othersWerePlaying = this.othersPlaying
        wanted = want
        this.othersPlaying = othersPlaying
        if (!want) {
            if (asked) {
                gate.abandon()
                log.add("proxy", "gave focus back (${if (!car) "Android Auto disconnected" else "the pass-through app stopped"})")
            }
            asked = false
            holding = false
            return
        }
        if (othersPlaying || asked) return
        when {
            !wasWanted -> ask("a pass-through app is playing in the car on its own")
            // Also the case right after connecting: Android Auto takes focus as it connects,
            // which pauses whatever else was playing and leaves the pass-through app unheard.
            othersWerePlaying -> ask("the other app stopped")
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

    /** From the focus listener. */
    fun onFocusChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                holding = true
                log.add("proxy", "has focus")
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                // Another app or the car took it for good. Android has dropped the request.
                holding = false
                asked = false
                log.add("proxy", "lost focus to another app or the car")
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                holding = false
                log.add("proxy", "focus interrupted for a moment")
            }
        }
    }

    /** Drops everything, e.g. when the helper stops. */
    fun release() {
        if (asked) gate.abandon()
        asked = false
        holding = false
        wanted = false
    }

    fun describe(): String = when {
        !enabled -> "off"
        holding -> "holding focus for a pass-through app"
        asked -> "waiting for focus"
        wanted && othersPlaying -> "not needed: another app has the car"
        wanted -> "lost focus, leaving it"
        else -> "idle"
    }
}
