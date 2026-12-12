package io.github.channelramble.multiappaudio.core

import io.github.channelramble.multiappaudio.core.HandLevel.Does
import io.github.channelramble.multiappaudio.core.HandLevel.Result
import org.junit.Assert.assertEquals
import org.junit.Test

class HandLevelTest {

    /** A control asks for [percent] of an app held at [held] (null: not held under anything). */
    private fun decide(percent: Int, own: Int = 100, before: Int = own, held: Int? = 30, sounding: Boolean = true) =
        HandLevel.decide(percent, own, before, held, sounding)

    @Test
    fun anAppAtItsOwnLevelIsSimplyGivenTheLevel() {
        assertEquals(Result(Does.OWN, 40), decide(40, held = null))
        assertEquals(Result(Does.OWN, 0), decide(0, held = null))
        assertEquals("nothing to save", Result(Does.OWN, null), decide(100, held = null))
        // Also one that is on its way back up, or held on a guess: not held under anything.
        assertEquals(Result(Does.OWN, 60), decide(60, own = 100, held = null, sounding = false))
    }

    @Test
    fun aHeldAppIsHeldWhereItIsPutAndItsOwnLevelIsLeftAlone() {
        assertEquals(Result(Does.HOLD, null), decide(20))
        assertEquals(Result(Does.HOLD, null), decide(99))
        // The video is paused and it is turned down: still how far under it, for when it
        // plays on. Not its own level: the music would stay this quiet after the video.
        assertEquals(Result(Does.HOLD, null), decide(26, sounding = false))
    }

    @Test
    fun moreThanItsOwnLevelAllowsRaisesThatLevelWithIt() {
        assertEquals(Result(Does.HOLD, 50), decide(50, own = 30, held = 20))
        assertEquals("with boost, too", Result(Does.HOLD, 130), decide(130, own = 100))
        assertEquals("for now, too", Result(Does.LET_GO, 50), decide(50, own = 30, held = 20, sounding = false))
    }

    @Test
    fun aDragThatOvershootsLeavesTheOwnLevelWhereItWas() {
        // Own 40%, held at 20%. Up to 80% ...
        assertEquals(Result(Does.HOLD, 80), decide(80, own = 40, before = 40, held = 20))
        // ... and back to 30% in the same gesture: the own level comes back with it.
        assertEquals(Result(Does.HOLD, 40), decide(30, own = 80, before = 40, held = 20))
        assertEquals(Result(Does.HOLD, 60), decide(60, own = 80, before = 40, held = 20))
        // Never under where it was before the gesture.
        assertEquals(Result(Does.HOLD, null), decide(10, own = 40, before = 40, held = 20))
    }

    @Test
    fun downToNothingItIsMutedLikeTheButtonDoes() {
        assertEquals(Result(Does.MUTE, null), decide(0, own = 40, held = 20))
        assertEquals(Result(Does.MUTE, null), decide(0, own = 40, held = 20, sounding = false))
    }

    @Test
    fun pulledAllTheWayUpWithNothingPlayingOverItItIsLetGo() {
        // The video has stopped; the user wants the music back.
        assertEquals(Result(Does.LET_GO, null), decide(100, sounding = false))
        assertEquals("nearly there counts", Result(Does.LET_GO, null), decide(92, sounding = false))
        // Its own level is what "all the way" is measured by.
        assertEquals(Result(Does.LET_GO, null), decide(28, own = 30, held = 10, sounding = false))
        assertEquals(Result(Does.LET_GO, 50), decide(50, own = 30, held = 10, sounding = false))
        // While the video plays, the same move says how loud it is to be under it.
        assertEquals(Result(Does.HOLD, null), decide(100))
    }

    @Test
    fun turnedUpWithNothingPlayingOverItItIsThereForNow() {
        // Nobody sets a balance against silence: how far under the video it belongs stays.
        assertEquals(Result(Does.FOR_NOW, null), decide(50, sounding = false))
        assertEquals(Result(Does.FOR_NOW, null), decide(31, sounding = false))
        assertEquals(Result(Does.FOR_NOW, null), decide(85, sounding = false))
        // Turned down, it is how far under.
        assertEquals(Result(Does.HOLD, null), decide(29, sounding = false))
        // While the video plays, both ways are.
        assertEquals(Result(Does.HOLD, null), decide(50))
    }

    @Test
    fun onItsWayBackUpAMoveDownNeverMakesItLouder() {
        for (held in listOf(5, 30, 60, 89)) for (percent in 1 until held) {
            val result = HandLevel.decide(percent, 100, 100, heldBefore = held, sounding = false, climbing = true)
            assertEquals("$percent from $held", Result(Does.OWN, percent), result)
        }
        assertEquals(Result(Does.FOR_NOW, null), HandLevel.decide(50, 100, 100, heldBefore = 30, sounding = false, climbing = true))
        assertEquals(Result(Does.LET_GO, null), HandLevel.decide(92, 100, 100, heldBefore = 30, sounding = false, climbing = true))
        assertEquals(Result(Does.BACK, null), HandLevel.decide(30, 100, 100, heldBefore = 30, sounding = false, climbing = true))
        assertEquals(Result(Does.MUTE, null), HandLevel.decide(0, 100, 100, heldBefore = 30, sounding = false, climbing = true))
    }

    @Test
    fun aboveWhereItBelongsIsForNowWhereverTheGestureBegan() {
        // It shows 63% (turned up for now earlier), and belongs at 25%.
        assertEquals(Result(Does.FOR_NOW, null), HandLevel.decide(50, 100, 100, heldBefore = 63, sounding = false, belongs = 25))
        assertEquals(Result(Does.HOLD, null), HandLevel.decide(20, 100, 100, heldBefore = 63, sounding = false, belongs = 25))
        assertEquals(Result(Does.BACK, null), HandLevel.decide(63, 100, 100, heldBefore = 63, sounding = false, belongs = 25))
        // While the video plays every level is how far under, as ever.
        assertEquals(Result(Does.HOLD, null), HandLevel.decide(50, 100, 100, heldBefore = 63, sounding = true, belongs = 25))
    }

    @Test
    fun backWhereItBeganNothingHasChanged() {
        assertEquals(Result(Does.BACK, null), decide(30))
        assertEquals(Result(Does.BACK, null), decide(30, sounding = false))
        // The own level a drag raised on its way comes back down with it.
        assertEquals(Result(Does.BACK, 40), decide(20, own = 80, before = 40, held = 20))
        // Muted, it showed 0: asking for 0 again is the mute it has.
        assertEquals(Result(Does.MUTE, null), decide(0, held = 0))
    }
}

class HandGesturesTest {

    private val hands = HandGestures(1_500)

    /** The app as the service would have it: its own level, where it is held (and where it belongs, if that is only for now), and what a mute keeps. */
    private var own = 100
    private var held: Int? = 30
    private var belongs: Int? = null
    private var sounding = true
    private var climbing = false
    private var at = 0L

    /** One event [after] ms after the last; what it does. The own level follows, as the service saves it. */
    private fun set(percent: Int, after: Long = 100): Does {
        at += after
        val g = hands.touch("music", at) { held?.let { HandGestures.Held(it, belongs ?: it, sounding, climbing) } }
        val result = hands.decide(g, percent, own)
        result.own?.let { own = it }
        return result.does
    }

    @Test
    fun aGestureMeansTheSameThingThroughoutWhateverHappensToTheHold() {
        assertEquals(Does.HOLD, set(40))
        // The hold ends under the hand (the video stopped half a minute ago): the drag goes
        // on being about the hold, and doesn't turn into the app's own level halfway.
        held = null
        assertEquals(Does.HOLD, set(45))
        assertEquals(100, own)
        // The next gesture finds it at its own level.
        assertEquals(Does.OWN, set(45, after = 2_000))
        assertEquals(45, own)
    }

    @Test
    fun onlyWhereAGestureEndsCountsForTheOwnLevel() {
        own = 40
        held = 20
        assertEquals(Does.HOLD, set(80))
        assertEquals(80, own)
        assertEquals(Does.HOLD, set(30))
        assertEquals("back where it was before the drag", 40, own)
    }

    @Test
    fun anOwnLevelRaisedUnderAHoldGoesBackWhenALaterGestureAsksForLess() {
        own = 47
        held = 30
        // Tried louder under the video ...
        assertEquals(Does.HOLD, set(80))
        assertEquals(80, own)
        // ... and turned back down seconds later, in another gesture, still held.
        held = 80
        assertEquals(Does.HOLD, set(35, after = 5_000))
        assertEquals(47, own)
    }

    @Test
    fun anOwnLevelRaisedUnderAHoldThatIsOverStays() {
        own = 47
        held = 30
        assertEquals(Does.HOLD, set(80))
        assertEquals(80, own)
        // The video ends; the music plays at 80% for an hour. The next video holds it at
        // 30% again, and the user nudges it down: that says nothing about its own level.
        hands.keep(emptySet())
        held = 30
        assertEquals(Does.HOLD, set(25, after = 3_600_000))
        assertEquals("not back to 47", 80, own)
    }

    @Test
    fun aGestureOnAnAppThatIsNotHeldForgetsWhatAHoldRaised() {
        own = 47
        held = 30
        set(80)
        // Not held any more, and set by hand: that is its own level, and stays.
        held = null
        assertEquals(Does.OWN, set(60, after = 5_000))
        assertEquals(60, own)
        held = 30
        assertEquals(Does.HOLD, set(25, after = 5_000))
        assertEquals(60, own)
    }

    @Test
    fun theLevelButtonEndsTheGestureAndWhatItWouldPutBack() {
        own = 47
        held = 30
        set(80)
        hands.forget("music")
        own = 100
        held = null
        // Right after: a new gesture, on an app at its own level.
        assertEquals(Does.OWN, set(90, after = 200))
        assertEquals(90, own)
    }

    @Test
    fun anotherAppsGestureIsItsOwn() {
        assertEquals(Does.HOLD, set(40))
        val other = hands.touch("podcasts", at + 100) { null }
        assertEquals(Does.OWN, hands.decide(other, 70, 100).does)
        // Back on the first within the time: a new gesture all the same, from how it is now.
        held = 40
        assertEquals(Does.BACK, set(40, after = 200))
    }

    @Test
    fun withTheVideoPausedADragUpIsForNowAndADragDownIsHowFarUnder() {
        sounding = false
        assertEquals(Does.FOR_NOW, set(45))
        assertEquals(Does.FOR_NOW, set(60))
        assertEquals("all the way: let go", Does.LET_GO, set(95))
        assertEquals("and back down under where it began", Does.HOLD, set(20))
        assertEquals(Does.BACK, set(30))
        assertEquals(100, own)
    }

    @Test
    fun comingDownFromALevelThatWasForNowIsStillForNowAboveWhereItBelongs() {
        // The video is paused; the music was turned up to 63% for now. It belongs at 25%.
        sounding = false
        held = 63
        belongs = 25
        // Down a little, in a gesture of its own: still above where it belongs, so still for
        // now. (Taken for "how far under", the music played 6 dB louder under every video after.)
        assertEquals(Does.FOR_NOW, set(50, after = 5_000))
        // Down under where it belongs: that is how far under.
        assertEquals(Does.HOLD, set(20, after = 5_000))
        // Back to where the gesture began: nothing changes.
        assertEquals(Does.BACK, set(63, after = 5_000))
        assertEquals(100, own)
    }

    @Test
    fun aGestureBegunWhileTheVideoWasPausedStaysForNowIfItPlaysOnMeanwhile() {
        sounding = false
        assertEquals(Does.FOR_NOW, set(45))
        // The next video starts mid-drag: the drag goes on meaning what it meant.
        sounding = true
        assertEquals(Does.FOR_NOW, set(50))
        // A gesture of its own afterwards is about the video that plays.
        assertEquals(Does.HOLD, set(40, after = 5_000))
    }

    @Test
    fun onItsWayBackUpDownIsQuieterAndUpGoesOnFromThere() {
        // The video is over; the music shows 40% on its way back up to 100%.
        sounding = false
        climbing = true
        held = 40
        // One step down: quieter, as asked, and that is its own level from now.
        assertEquals(Does.OWN, set(39))
        assertEquals(39, own)
        // Up, in a gesture of its own: from there, for now.
        own = 100
        held = 45
        assertEquals(Does.FOR_NOW, set(60, after = 5_000))
        assertEquals(100, own)
        // All the way up: let go.
        assertEquals(Does.LET_GO, set(95))
    }

    @Test
    fun aDragToNothingMutesAndTheWayBackUnmutes() {
        assertEquals(Does.HOLD, set(10))
        assertEquals(Does.MUTE, set(0))
        // The service unmutes before it asks (Config.unmute), so the own level is back.
        assertEquals(Does.HOLD, set(15))
        assertEquals(100, own)
    }
}
