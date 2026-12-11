package io.github.channelramble.multiappaudio.core

import kotlin.math.roundToInt

/**
 * What a level set by hand means for a background app of Music balance: the panel's slider and
 * - / +, and the notification's - / +. An app that plays at its own level is simply given the
 * level, as any app is. One that is held under something shows where it is held, so what the
 * user sets there is where they want it held: how far under the other sound, from then on.
 *
 * The app's own level is the user's too, and nothing here lowers it: the music would stay quiet
 * after the video for a tap made during it. It only goes up, when the user asks for more than
 * it allows, and then no further than where the hand comes to rest: [ownBefore] is the own level
 * from before the gesture (a drag, or taps in quick succession), so a drag that overshoots and
 * comes back leaves it where it was.
 *
 * Pure, so the rules can be tested without a phone.
 */
object HandLevel {

    enum class Does {
        /** The level is the app's own; it isn't held (any longer). */
        OWN,

        /** The app is held where the user put it, and stays that far under the primary audio. */
        HOLD,

        /** The app plays at its own level from now, until the primary audio is next heard. */
        LET_GO,

        /** Muted the way the mute button does it: its own level is kept to come back to. */
        MUTE,
    }

    /** What to do, and the own level to save with it (null: leave it as it is). */
    data class Result(val does: Does, val own: Int?)

    /**
     * A control asks for [percent] for an app whose own level is [own] now and was [ownBefore]
     * when the gesture began. [holding]: Music balance holds the app under something it has
     * heard (MusicBalance.holding), as it did when the gesture began. [sounding]: that
     * something plays right now.
     */
    fun decide(percent: Int, own: Int, ownBefore: Int, holding: Boolean, sounding: Boolean): Result {
        if (!holding) return Result(Does.OWN, percent.takeIf { it != own })
        if (percent <= 0) return Result(Does.MUTE, null)
        val wanted = maxOf(ownBefore, percent)
        val save = wanted.takeIf { it != own }
        // Nothing plays over it any more and the user pulls it all the way back up: that
        // isn't "this far under the video", it is "give me my music back".
        return if (!sounding && percent >= nearly(ownBefore)) Result(Does.LET_GO, save) else Result(Does.HOLD, save)
    }

    /** From where on a level counts as "all the way up" to [own]. */
    fun nearly(own: Int): Int = (own * ALL_THE_WAY).roundToInt()

    private const val ALL_THE_WAY = 0.9f
}
