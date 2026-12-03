package io.github.channelramble.multiappaudio.ui

import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.TextView
import java.util.function.Consumer
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Small pieces of Material 3 Expressive, built on the platform alone (the app has no
 * dependencies): springy motion, rounded and morphing shapes, the type scale, and window blur.
 */
object Expressive {

    /** The M3 type scale, with the expressive (heavier) weights for headings. */
    enum class Type(val sp: Float, val weight: Int, val tracking: Float = 0f) {
        DISPLAY(34f, 600, -0.01f),
        HEADLINE(24f, 600),
        TITLE_LARGE(22f, 600),
        TITLE(16f, 600),
        BODY_LARGE(16f, 400),
        BODY(14f, 400),
        BODY_SMALL(13f, 400),
        LABEL(14f, 600, 0.01f),
        LABEL_SMALL(12f, 500, 0.02f),
    }

    fun TextView.style(type: Type, color: Int) {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, type.sp)
        typeface = Typeface.create(Typeface.DEFAULT, type.weight, false)
        letterSpacing = type.tracking
        setTextColor(color)
    }

    /** A rounded shape filled with [color]; [radius] in px, or per-corner radii. */
    fun shape(color: Int, radius: Float = 0f, radii: FloatArray? = null) = GradientDrawable().apply {
        setColor(color)
        if (radii != null) cornerRadii = radii else cornerRadius = radius
    }

    /** Corner radii array: top-left, top-right, bottom-right, bottom-left. */
    fun corners(tl: Float, tr: Float, br: Float, bl: Float) = floatArrayOf(tl, tl, tr, tr, br, br, bl, bl)

    /** [content] with a bounded ripple in [rippleColor], clipped to the same shape. */
    fun ripple(content: Drawable?, rippleColor: Int, mask: Drawable? = content) =
        RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask ?: ColorDrawable(0xFFFFFFFF.toInt()))

    /**
     * The expressive press: a button's corners tighten while it's held and spring back after,
     * so the shape answers the touch. Call [press] / [release] from the touch handling.
     */
    class PressMorph(private val drawable: GradientDrawable, private val rest: Float, private val pressed: Float) {
        private var animator: ValueAnimator? = null

        init {
            drawable.cornerRadius = rest
        }

        fun press() = animateTo(pressed, PRESS_MS, null)

        fun release() = animateTo(rest, RELEASE_MS, Spring(dampingRatio = 0.55f, stiffness = 900f, durationMs = RELEASE_MS))

        private fun animateTo(target: Float, duration: Long, interpolator: TimeInterpolator?) {
            animator?.cancel()
            val start = drawable.cornerRadius
            animator = ValueAnimator.ofFloat(start, target).apply {
                this.duration = duration
                if (interpolator != null) this.interpolator = interpolator
                addUpdateListener { drawable.cornerRadius = it.animatedValue as Float }
                start()
            }
        }

        private companion object {
            const val PRESS_MS = 90L
            const val RELEASE_MS = 320L
        }
    }

    /**
     * A damped spring as a time interpolator, after the M3 Expressive motion scheme (spatial
     * springs with a little overshoot). The spring runs for [durationMs] and is settled by then
     * for the defaults used here.
     */
    class Spring(
        private val dampingRatio: Float = 0.78f,
        stiffness: Float = 380f,
        durationMs: Long,
    ) : TimeInterpolator {
        private val w0 = sqrt(stiffness)
        private val wd = w0 * sqrt(1 - dampingRatio * dampingRatio)
        private val seconds = durationMs / 1000f

        override fun getInterpolation(input: Float): Float {
            val t = input * seconds
            val decay = exp(-dampingRatio * w0 * t)
            return 1f - decay * (cos(wd * t) + (dampingRatio * w0 / wd) * sin(wd * t))
        }
    }

    /**
     * Cross-window blur (Android 12+). It is off when the device can't afford it, in battery
     * saver, or when turned off in developer options; [onAvailability] hears about every change,
     * first right away, so a frosted look can fall back to solid colours.
     */
    class Blur(private val context: Context, private val onAvailability: (Boolean) -> Unit) {
        private val windowManager = context.getSystemService(WindowManager::class.java)
        private val listener = Consumer<Boolean> { enabled -> onAvailability(enabled) }
        private var listening = false

        fun start() {
            if (Build.VERSION.SDK_INT < 31) {
                onAvailability(false)
                return
            }
            if (listening) return
            listening = true
            windowManager.addCrossWindowBlurEnabledListener(context.mainExecutor, listener)
        }

        fun stop() {
            if (Build.VERSION.SDK_INT < 31 || !listening) return
            listening = false
            windowManager.removeCrossWindowBlurEnabledListener(listener)
        }

        companion object {
            /** Blurs everything behind [window] by [radiusPx] (0 turns it off). */
            fun behind(window: Window, radiusPx: Int) {
                if (Build.VERSION.SDK_INT < 31) return
                if (radiusPx > 0) window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.attributes = window.attributes.also { it.blurBehindRadius = radiusPx }
            }

            /** Blurs what shows through [window]'s own (translucent) background. */
            fun background(window: Window, radiusPx: Int) {
                if (Build.VERSION.SDK_INT >= 31) window.setBackgroundBlurRadius(radiusPx)
            }
        }
    }

    fun View.dp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}
