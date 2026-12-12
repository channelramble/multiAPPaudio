package io.github.channelramble.multiappaudio.core

import kotlin.math.roundToInt

/**
 * What a level set by hand means for a background app of Music balance: the panel's slider and
 * - / +, and the notification's - / +. An app that plays at its own level is simply given the
 * level, as any app is. One that is held under something shows where it is held, so what the
 * user sets there is about the hold:
 *
 * * **While the other sound plays**, where they put it is where they want it under that: how
 *   far under, from then on.
 * * **While nothing sounds over it** (the video is paused, or over a moment ago), turning it
 *   down still says how far under. Turning it up doesn't: nobody sets a balance against
 *   silence, they want to hear their music. It is played there for now, and is back in its
 *   place under the next sound. All the way up, it is let go.
 * * **On its way back up** after the other sound has gone, it is about the music as it is:
 *   turned down, that is its own level from now; turned up, it goes on up from there.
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

        /** The app plays where the user put it until the primary audio is next heard; how far under it belongs stays as it was. */
        FOR_NOW,

        /** Back where it was when the gesture began: nothing has changed. */
        BACK,

        /** The app plays at its own level from now, until the primary audio is next heard. */
        LET_GO,

        /** Muted the way the mute button does it: its own level is kept to come back to. */
        MUTE,
    }

    /** What to do, and the own level to save with it (null: leave it as it is). */
    data class Result(val does: Does, val own: Int?)

    /**
     * A control asks for [percent] for an app whose own level is [own] now and was [ownBefore]
     * when the gesture began. [heldBefore]: what its controls showed when the gesture began,
     * if Music balance held it under something then (see AudioControlService.heldUnder); null
     * when it didn't. [belongs]: where it was held under that something, in percent, if it
     * was turned up only for the moment (MusicBalance.setForNow); what it showed otherwise.
     * [sounding]: that something can be heard right now.
     */
    fun decide(
        percent: Int, own: Int, ownBefore: Int, heldBefore: Int?, sounding: Boolean, belongs: Int? = heldBefore, climbing: Boolean = false,
    ): Result {
        if (heldBefore == null) return Result(Does.OWN, percent.takeIf { it != own })
        if (percent <= 0) return Result(Does.MUTE, null)
        val wanted = maxOf(ownBefore, percent)
        val save = wanted.takeIf { it != own }
        return when {
            percent == heldBefore -> Result(Does.BACK, save)
            // On its way back up, nothing over it ([climbing]): its controls show where it is,
            // and a move down must make it quieter. So down is its own level from now (it is
            // on its way to that anyway), up is for now (and on up from there), and all the
            // way up lets it go.
            climbing -> when {
                percent >= nearly(ownBefore) -> Result(Does.LET_GO, save)
                percent > heldBefore -> Result(Does.FOR_NOW, save)
                else -> Result(Does.OWN, percent.takeIf { it != own })
            }
            sounding -> Result(Does.HOLD, save)
            // Nothing plays over it any more and the user pulls it all the way back up: that
            // isn't "this far under the video", it is "give me my music back".
            percent >= nearly(ownBefore) -> Result(Does.LET_GO, save)
            // Anywhere above where it belongs under the video is for now, also coming down
            // from a level that was for now already.
            percent > (belongs ?: heldBefore) -> Result(Does.FOR_NOW, save)
            else -> Result(Does.HOLD, save)
        }
    }

    /** From where on a level counts as "all the way up" to [own]. */
    fun nearly(own: Int): Int = (own * ALL_THE_WAY).roundToInt()

    private const val ALL_THE_WAY = 0.9f
}

/**
 * The gestures made on background apps' levels, one at a time: what each began from, so that
 * every level it passes through is judged the same way and only where it ends counts.
 *
 * Levels set for one app no further apart than [gestureMs] are one gesture: a slider's drag, or
 * taps that follow each other closely. Whatever happens to the app meanwhile (the hold ends,
 * the video stops), the gesture goes on meaning what it meant when it began.
 *
 * Also remembers, per app, the own level from before a gesture raised it while the app was
 * held ([forget] and [keep] end that): trying the music louder under a video and turning it
 * back down a moment later, in another gesture, puts the own level back too. Otherwise the
 * music would be louder than it ever was when the video is over.
 *
 * Not thread-safe: the service's thread only.
 */
class HandGestures(private val gestureMs: Long) {

    /**
     * One gesture on [pkg]. [heldBefore]: the level its controls showed when it began, if that
     * was where Music balance held it; null when it wasn't held. [belongsBefore]: where it was
     * held under the other sound then, a level that was only for the moment aside;
     * [sounding]: that sound could be heard; [climbing]: it was on its way back up with
     * nothing over it (see HandLevel.decide). All as the gesture began: it goes on meaning
     * what it meant then, whatever happens meanwhile.
     */
    class Gesture(
        val pkg: String, val heldBefore: Int?, val belongsBefore: Int? = heldBefore,
        val sounding: Boolean = false, val climbing: Boolean = false,
    ) {
        internal var at = 0L
        internal var ownBefore: Int? = null
    }

    /** How an app was when a gesture on it began (see [Gesture]). */
    class Held(val shown: Int, val belongs: Int, val sounding: Boolean, val climbing: Boolean = false)

    private var gesture: Gesture? = null
    private val raisedFrom = HashMap<String, Int>()

    /**
     * A control of [pkg] was touched at [at]: the gesture this belongs to, begun now unless
     * one on the same app is under way. [held] is asked when it begins (see [Gesture]).
     */
    fun touch(pkg: String, at: Long, held: () -> Held?): Gesture {
        var g = gesture?.takeIf { it.pkg == pkg && at - it.at in 0..gestureMs }
        if (g == null) {
            val start = held()
            g = Gesture(pkg, start?.shown, start?.belongs, start?.sounding == true, start?.climbing == true)
            gesture = g
            // An own level raised under a hold only stands to be put back while that hold lasts.
            if (g.heldBefore == null) raisedFrom.remove(pkg)
        }
        g.at = at
        return g
    }

    /**
     * The gesture [g] asks for [percent]; [own] is the app's own level now (after unmuting, if
     * it was muted and the gesture is about a hold).
     */
    fun decide(g: Gesture, percent: Int, own: Int): HandLevel.Result {
        val ownBefore = g.ownBefore ?: (raisedFrom[g.pkg] ?: own).also { g.ownBefore = it }
        val result = HandLevel.decide(percent, own, ownBefore, g.heldBefore, g.sounding, g.belongsBefore, g.climbing)
        when (result.does) {
            HandLevel.Does.OWN, HandLevel.Does.LET_GO -> raisedFrom.remove(g.pkg)
            HandLevel.Does.HOLD, HandLevel.Does.FOR_NOW, HandLevel.Does.BACK ->
                if (percent > ownBefore) raisedFrom[g.pkg] = ownBefore else raisedFrom.remove(g.pkg)
            HandLevel.Does.MUTE -> Unit
        }
        return result
    }

    /** [pkg]'s level was put back to normal: no gesture on it goes on, nothing is put back later. */
    fun forget(pkg: String) {
        if (gesture?.pkg == pkg) gesture = null
        raisedFrom.remove(pkg)
    }

    /** Only [held] are held now: an own level raised under a hold that is over stays raised. */
    fun keep(held: Set<String>) {
        raisedFrom.keys.retainAll(held)
    }
}
