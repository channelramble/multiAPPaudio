package io.github.channelramble.multiappaudio.ui

import android.view.HapticFeedbackConstants
import io.github.channelramble.multiappaudio.ui.Haptics.Feel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HapticsTest {

    private val gap = Haptics.GRAIN_GAP_MS

    @Test
    fun aSlowDragTicksThroughEveryPercent() {
        val slide = Haptics.Slide(max = 100, mark = null)
        var now = 1_000L
        for (v in 41..60) {
            assertEquals("to $v", Feel.TEXTURE, slide.moved(v - 1, v, now))
            now += gap
        }
    }

    @Test
    fun aFastDragKeepsItsGrainsApart() {
        // A value a millisecond, as a quick swipe gives: far more than a motor can tick apart.
        val slide = Haptics.Slide(max = 100, mark = null)
        val played = (11..90).mapNotNull { v -> slide.moved(v - 1, v, 5_000L + v)?.let { 5_000L + v } }
        assertTrue("some grains", played.size >= 2)
        assertTrue("apart: $played", played.zipWithNext().all { (a, b) -> b - a >= gap })
    }

    @Test
    fun noFeelWithoutAMove() {
        val slide = Haptics.Slide(max = 100, mark = null)
        assertNull(slide.moved(50, 50, 0))
        assertNull(slide.moved(100, 100, 10_000)) // held against the end
        assertNull(slide.jumped(30, 30))
    }

    @Test
    fun theEndsStopAndTheMarkNotchesHoweverFastTheFingerGoes() {
        val slide = Haptics.Slide(max = 200, mark = 100)
        assertEquals(Feel.TEXTURE, slide.moved(97, 98, 0))
        assertNull(slide.moved(98, 99, 1))
        assertEquals(Feel.NOTCH, slide.moved(99, 100, 2))
        assertNull(slide.moved(100, 150, 3))
        assertEquals(Feel.STOP, slide.moved(150, 200, 4))
        assertEquals(Feel.STOP, slide.moved(3, 0, 5))
        // Off the end again: a grain once the stop has had its moment.
        assertNull(slide.moved(0, 1, 6))
        assertEquals(Feel.TEXTURE, slide.moved(1, 2, 5 + gap))
    }

    @Test
    fun withoutBoostThereIsNoMarkAndTheEndIs100() {
        val slide = Haptics.Slide(max = 100, mark = null)
        assertEquals(Feel.STOP, slide.moved(99, 100, 0))
        assertEquals(Feel.TEXTURE, slide.moved(49, 50, 1_000))
    }

    @Test
    fun aTapOnTheTrackLandsWithANotchOrAStop() {
        val slide = Haptics.Slide(max = 100, mark = null)
        assertEquals(Feel.NOTCH, slide.jumped(20, 70))
        assertEquals(Feel.STOP, slide.jumped(20, 100))
        assertEquals(Feel.STOP, slide.jumped(20, 0))
    }

    @Test
    fun android14sNamedFeelsAndTheirStandInsBeforeIt() {
        assertEquals(HapticFeedbackConstants.SEGMENT_FREQUENT_TICK, Haptics.constant(Feel.TEXTURE, 34))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, Haptics.constant(Feel.TEXTURE, 33))
        assertEquals(HapticFeedbackConstants.SEGMENT_TICK, Haptics.constant(Feel.NOTCH, 36))
        assertEquals(HapticFeedbackConstants.CONTEXT_CLICK, Haptics.constant(Feel.NOTCH, 31))
        assertEquals(HapticFeedbackConstants.TOGGLE_ON, Haptics.constant(Feel.ON, 34))
        assertEquals(HapticFeedbackConstants.TOGGLE_OFF, Haptics.constant(Feel.OFF, 34))
        assertEquals(HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE, Haptics.constant(Feel.PAST, 34))
        assertEquals(HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE, Haptics.constant(Feel.BACK, 34))
        // Android 12 and 13 (the app's oldest) have none of the constants Android 14 added.
        val added = setOf(
            HapticFeedbackConstants.SEGMENT_FREQUENT_TICK, HapticFeedbackConstants.SEGMENT_TICK,
            HapticFeedbackConstants.TOGGLE_ON, HapticFeedbackConstants.TOGGLE_OFF,
            HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE, HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE,
            HapticFeedbackConstants.DRAG_START, HapticFeedbackConstants.NO_HAPTICS,
        )
        for (feel in Feel.values()) for (sdk in 31..33) assertFalse("$feel on $sdk", Haptics.constant(feel, sdk) in added)
    }

    @Test
    fun everyTouchGoesThroughHaptics() {
        // One vocabulary: a control that vibrates by itself would drift from the rest.
        val app = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "app") }
            .firstOrNull { File(it, "src/main/java").isDirectory } ?: File("").absoluteFile
        val sources = File(app, "src/main/java").walk().filter { it.extension == "kt" && it.name != "Haptics.kt" }.toList()
        assertTrue(sources.size > 10)
        for (file in sources) {
            val text = file.readText()
            assertFalse(file.name, text.contains("performHapticFeedback"))
            assertFalse(file.name, text.contains("HapticFeedbackConstants"))
        }
    }
}
