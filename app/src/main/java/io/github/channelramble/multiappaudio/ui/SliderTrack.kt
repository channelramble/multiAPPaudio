package io.github.channelramble.multiappaudio.ui

import kotlin.math.roundToInt

/**
 * Where values sit along [ExpressiveSlider]'s track: 0 at its start edge, the maximum at its end
 * edge. Right to left, the start is the right edge, as with SeekBar. The slider draws and reads
 * touches and arrow keys through here, so the handle is always where a touch reads its value.
 *
 * [left] and [right] are the furthest left and right the handle's centre goes, in view pixels.
 */
object SliderTrack {

    /** The handle's centre for [value] out of [max]. */
    fun x(value: Int, max: Int, left: Float, right: Float, rtl: Boolean): Float {
        val fromStart = (right - left) * value / max.toFloat()
        return if (rtl) right - fromStart else left + fromStart
    }

    /** The value whose handle centre is nearest [x]; past either end, that end's value. */
    fun value(x: Float, max: Int, left: Float, right: Float, rtl: Boolean): Int {
        if (right <= left) return 0 // no room to slide (it would divide by zero)
        val fraction = ((x - left) / (right - left)).coerceIn(0f, 1f)
        return ((if (rtl) 1 - fraction else fraction) * max).roundToInt()
    }

    /** What the right ([rightArrow]) or left arrow key adds: the handle moves the way it points. */
    fun arrowStep(rightArrow: Boolean, step: Int, rtl: Boolean): Int = if (rightArrow != rtl) step else -step
}
