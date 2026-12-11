package io.github.channelramble.multiappaudio.core

import io.github.channelramble.multiappaudio.core.HandLevel.Does
import io.github.channelramble.multiappaudio.core.HandLevel.Result
import org.junit.Assert.assertEquals
import org.junit.Test

class HandLevelTest {

    private fun decide(percent: Int, own: Int = 100, before: Int = own, holding: Boolean = true, sounding: Boolean = true) =
        HandLevel.decide(percent, own, before, holding, sounding)

    @Test
    fun anAppAtItsOwnLevelIsSimplyGivenTheLevel() {
        assertEquals(Result(Does.OWN, 40), decide(40, holding = false))
        assertEquals(Result(Does.OWN, 0), decide(0, holding = false))
        assertEquals("nothing to save", Result(Does.OWN, null), decide(100, holding = false))
        // Also one that is on its way back up, or held on a guess: not "holding".
        assertEquals(Result(Does.OWN, 60), decide(60, own = 100, holding = false, sounding = false))
    }

    @Test
    fun aHeldAppIsHeldWhereItIsPutAndItsOwnLevelIsLeftAlone() {
        assertEquals(Result(Does.HOLD, null), decide(20))
        assertEquals(Result(Does.HOLD, null), decide(99))
        // The video is paused: still how far under it, for when it plays on. Not its own
        // level: the music would stay this quiet after the video for one tap during it.
        assertEquals(Result(Does.HOLD, null), decide(26, sounding = false))
    }

    @Test
    fun moreThanItsOwnLevelAllowsRaisesThatLevelWithIt() {
        assertEquals(Result(Does.HOLD, 50), decide(50, own = 30))
        assertEquals("with boost, too", Result(Does.HOLD, 130), decide(130, own = 100))
    }

    @Test
    fun aDragThatOvershootsLeavesTheOwnLevelWhereItWas() {
        // Own 40%, held at 20%. Up to 80% ...
        assertEquals(Result(Does.HOLD, 80), decide(80, own = 40, before = 40))
        // ... and back to 30% in the same gesture: the own level comes back with it.
        assertEquals(Result(Does.HOLD, 40), decide(30, own = 80, before = 40))
        assertEquals(Result(Does.HOLD, 60), decide(60, own = 80, before = 40))
        // Never under where it was before the gesture.
        assertEquals(Result(Does.HOLD, null), decide(10, own = 40, before = 40))
    }

    @Test
    fun downToNothingItIsMutedLikeTheButtonDoes() {
        assertEquals(Result(Does.MUTE, null), decide(0, own = 40))
        assertEquals(Result(Does.MUTE, null), decide(0, own = 40, sounding = false))
    }

    @Test
    fun pulledAllTheWayUpWithNothingPlayingOverItItIsLetGo() {
        // The video has stopped; the user wants the music back.
        assertEquals(Result(Does.LET_GO, null), decide(100, sounding = false))
        assertEquals("nearly there counts", Result(Does.LET_GO, null), decide(92, sounding = false))
        assertEquals(Result(Does.HOLD, null), decide(85, sounding = false))
        // Its own level is what "all the way" is measured by.
        assertEquals(Result(Does.LET_GO, null), decide(28, own = 30, sounding = false))
        assertEquals(Result(Does.LET_GO, 50), decide(50, own = 30, sounding = false))
        // While the video plays, the same move says how loud it is to be under it.
        assertEquals(Result(Does.HOLD, null), decide(100))
    }
}
