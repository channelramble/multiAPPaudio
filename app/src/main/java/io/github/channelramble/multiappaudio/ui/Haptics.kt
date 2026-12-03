package io.github.channelramble.multiappaudio.ui

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * What the app's controls feel like under the finger. Every one goes through the touched view
 * (View.performHapticFeedback), so it needs no permission, follows the phone's own "touch
 * feedback" setting, and plays what the phone's maker tuned for that kind of touch.
 *
 * From lightest to strongest, as Android plays them (HapticFeedbackVibrationProvider,
 * android16-release): a texture tick, a tick, a click, a heavy click, a double click.
 */
object Haptics {

    enum class Feel {
        /** A slider moving under the finger: one grain of its travel. Very soft, made to repeat. */
        TEXTURE,

        /** Settling on one of several places: the slider's mark at 100%, a held - / + step, a choice in a list. */
        NOTCH,

        /** Running into an end: the slider at 0 or at its maximum. */
        STOP,

        /** An ordinary button did what it says. */
        TAP,

        /** A - / + button moved the level one step. */
        STEP,

        /** Something switched on, or came back (unmuted). */
        ON,

        /** Something switched off (muted). */
        OFF,

        /** Something was put back or carried out: a level reset to 100%. */
        DONE,

        /** Nothing happened, because nothing could: + at the maximum, - at 0. */
        REFUSED,

        /** A - / + button, held, starts to run. */
        HELD,

        /** A dragged sheet is now far enough out that letting go closes it. */
        PAST,

        /** The dragged sheet came back inside that distance. */
        BACK,

        /** The sheet was flung shut. */
        FLUNG,
    }

    /** Plays [feel] on [view]; nothing where the user has touch feedback turned off. */
    fun play(view: View, feel: Feel) {
        view.performHapticFeedback(constant(feel, Build.VERSION.SDK_INT))
    }

    /**
     * The HapticFeedbackConstants value for [feel] on Android [sdk]. Android 14 named the slider,
     * toggle and drag-distance feels; before it, the nearest of the older ones of the same
     * strength stands in.
     */
    fun constant(feel: Feel, sdk: Int): Int {
        val named = sdk >= 34
        return when (feel) {
            Feel.TEXTURE -> if (named) HapticFeedbackConstants.SEGMENT_FREQUENT_TICK else HapticFeedbackConstants.CLOCK_TICK
            Feel.NOTCH -> if (named) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CONTEXT_CLICK
            Feel.STOP -> HapticFeedbackConstants.VIRTUAL_KEY
            Feel.TAP -> HapticFeedbackConstants.CONTEXT_CLICK
            Feel.STEP -> HapticFeedbackConstants.VIRTUAL_KEY
            Feel.ON -> if (named) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.CONTEXT_CLICK
            Feel.OFF -> if (named) HapticFeedbackConstants.TOGGLE_OFF else HapticFeedbackConstants.CLOCK_TICK
            Feel.DONE -> HapticFeedbackConstants.CONFIRM
            Feel.REFUSED -> HapticFeedbackConstants.REJECT
            Feel.HELD -> HapticFeedbackConstants.LONG_PRESS
            Feel.PAST -> if (named) HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else HapticFeedbackConstants.CONTEXT_CLICK
            Feel.BACK -> if (named) HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE else HapticFeedbackConstants.CLOCK_TICK
            Feel.FLUNG -> HapticFeedbackConstants.GESTURE_END
        }
    }

    /**
     * What a slider feels like as its value follows the finger: a grain for every value it
     * passes, so a slow drag ticks through each percent, a notch at its mark, and a stop at
     * either end. A fast drag passes values quicker than a vibration motor can tick them apart
     * (they would run together into a buzz), so grains keep [GRAIN_GAP_MS] between them; notches
     * and stops always play.
     */
    class Slide(private val max: Int, private val mark: Int?) {
        private var lastAt = Long.MIN_VALUE / 2

        /** The feel of going [from] to [to] at [nowMs] (any steady clock), or null for none. */
        fun moved(from: Int, to: Int, nowMs: Long): Feel? {
            if (to == from) return null
            val feel = when {
                to <= 0 || to >= max -> Feel.STOP
                to == mark -> Feel.NOTCH
                nowMs - lastAt >= GRAIN_GAP_MS -> Feel.TEXTURE
                else -> return null
            }
            lastAt = nowMs
            return feel
        }

        /** The feel of a tap on the track taking the value straight from [from] to [to]. */
        fun jumped(from: Int, to: Int): Feel? = when {
            to == from -> null
            to <= 0 || to >= max -> Feel.STOP
            else -> Feel.NOTCH
        }
    }

    /** About 35 grains a second at most: apart enough to feel as travel, not as a hum. */
    const val GRAIN_GAP_MS = 28L
}
