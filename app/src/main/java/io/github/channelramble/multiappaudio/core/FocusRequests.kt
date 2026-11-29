package io.github.channelramble.multiappaudio.core

/**
 * The car helper's audio focus request (FocusProxy's [FocusProxy.Gate]): never more than one at a
 * time, and only the current one is heard from. Each request gets its own listener, so Android
 * treats it as its own client. Before, a new request left the old one on record, and a loss
 * meant for the old one, arriving late, made FocusProxy think it had lost the one it held: that
 * one could then never be given back, and the car stayed on the phone with nothing playing.
 */
class FocusRequests(
    private val audio: Audio,
    /** Focus changes (AudioManager.AUDIOFOCUS_*) of the current request. */
    private val onChange: (Int) -> Unit,
) : FocusProxy.Gate {

    /** AudioManager, apart so this can be tested. */
    interface Audio {
        /**
         * Requests media focus, with [listener] hearing its focus changes. Returns the request (to
         * give it back with [abandon]) and AudioManager's AUDIOFOCUS_REQUEST_ result.
         */
        fun request(listener: (Int) -> Unit): Pair<Any, Int>

        fun abandon(request: Any)
    }

    private var current: Any? = null

    override fun request(): Int {
        // A request still on record (a loss can be on its way) is given back first.
        abandon()
        var mine: Any? = null
        val (request, result) = audio.request { change -> if (mine != null && mine === current) onChange(change) }
        mine = request
        // A refused request isn't on record, but giving it back next time is harmless.
        current = request
        return result
    }

    override fun abandon() {
        current?.let { audio.abandon(it) }
        current = null
    }
}
