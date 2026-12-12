package io.github.channelramble.multiappaudio.core

import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing

/**
 * A gain stage on one audio session. Split from [AppVolumes] so the bookkeeping there (which
 * sessions to attach to, keep, repair and drop) can be tested without a device.
 *
 * All of them die when the audio server restarts. A dead effect doesn't announce it the same way
 * everywhere: setting anything throws, [readGain] returns null, and [hasControl] just says false,
 * exactly as it does when another app has taken the engine over. [AppVolumes] tells the two apart
 * by reading the gain, which a live effect allows with or without control.
 */
interface GainEffect {
    /** Sets the level; [gainDb] is as saved (0 = unchanged, [AppVolumes.MIN_DB] = silent). */
    fun apply(gainDb: Float)

    /**
     * Moves the level a little, as Music balance does several times a second: the same as
     * [apply] for what is heard, with no more calls into the audio server than it takes.
     */
    fun nudge(gainDb: Float) = apply(gainDb)

    /** The gain the engine reports right now, or null if it can't be read (the effect is dead). */
    fun readGain(): Float?

    /** False while another app's effect of the same kind on this session has taken over, or once dead. */
    fun hasControl(): Boolean

    /** Setting it throws if the engine refuses, so a level that isn't in effect is never recorded as set. */
    var enabled: Boolean

    fun release()
}

fun interface GainEffectFactory {
    /**
     * A new effect on [session], built at [gainDb] (as saved, like [GainEffect.apply]) rather than
     * at 100%. [onControlChange] fires when it loses or regains control of the session's engine.
     */
    fun create(session: Int, gainDb: Float, onControlChange: (granted: Boolean) -> Unit): GainEffect
}

/**
 * [DynamicsProcessing] used as a plain gain: the input gain turns the session down or up, and the
 * limiter only works while boosting, against clipping. (A 10:1 limiter with a 1 ms attack over
 * -1 dB: a boost of up to 6 dB keeps steady sound under full scale; whether the sharpest
 * transients get past its attack hasn't been measured.)
 */
class DynamicsGain(session: Int, gainDb: Float, onControlChange: (Boolean) -> Unit) : GainEffect {

    private val effect: DynamicsProcessing

    init {
        // The level is part of the configuration. On a session that still has a working engine
        // (one a stopped helper left behind, see LeftoverEffects) the constructor rebuilds it and
        // writes the configuration straight into it, and with the builder's defaults that engine
        // would play at 100% until apply() runs.
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            /* channelCount */ 2, // the effect adapts it to the session's real channel count
            /* preEqInUse */ false, 0,
            /* mbcInUse */ false, 0,
            /* postEqInUse */ false, 0,
            /* limiterInUse */ true,
        )
            .setInputGainAllChannelsTo(engineDb(gainDb))
            .setLimiterAllChannelsTo(limiter(gainDb))
            .build()
        effect = DynamicsProcessing(PRIORITY, session, config)
        effect.setControlStatusListener { _, granted -> onControlChange(granted) }
    }

    /** Whether the limiter was last set to work (the level was a boost); null before the first [apply]. */
    private var limiting: Boolean? = null

    override fun apply(gainDb: Float) {
        effect.setInputGainAllChannelsTo(engineDb(gainDb))
        effect.setLimiterAllChannelsTo(limiter(gainDb))
        limiting = gainDb > 0f
    }

    /** The limiter only changes when the level crosses 100%: one call otherwise, not two. */
    override fun nudge(gainDb: Float) {
        if (limiting != (gainDb > 0f)) return apply(gainDb)
        effect.setInputGainAllChannelsTo(engineDb(gainDb))
    }

    override fun readGain(): Float? = runCatching { effect.getInputGainByChannelIndex(0) }.getOrNull()

    override fun hasControl(): Boolean = effect.hasControl()

    override var enabled: Boolean
        get() = effect.enabled
        set(value) {
            // setEnabled reports a refusal (no control, a dead effect, the system's effect budget
            // used up) as a status code, not an exception.
            val status = effect.setEnabled(value)
            if (status != AudioEffect.SUCCESS) throw IllegalStateException("setEnabled($value) returned $status")
        }

    override fun release() {
        runCatching { effect.enabled = false }
        runCatching { effect.release() }
    }

    companion object {
        /**
         * Top priority, so an equalizer app's effect of the same kind on the session can't take
         * over the shared engine, unless it asks for top priority too and attaches later: of equal
         * priorities the newest wins (EffectBase::addHandle). AppVolumes then takes it back once.
         */
        private const val PRIORITY = Int.MAX_VALUE

        /** What 0% is sent to the engine as: far enough down that nothing is left to hear. */
        const val SILENT_DB = -120f

        /** The gain the engine is given for a saved level. */
        fun engineDb(gainDb: Float): Float = if (gainDb <= AppVolumes.MIN_DB) SILENT_DB else gainDb

        /** The limiter only works while boosting, against clipping (see the class comment). */
        private fun limiter(gainDb: Float) = DynamicsProcessing.Limiter(
            /* inUse */ true, /* enabled */ gainDb > 0f, /* linkGroup */ 0,
            /* attackTime ms */ 1f, /* releaseTime ms */ 60f, /* ratio */ 10f,
            /* threshold dB */ -1f, /* postGain dB */ 0f,
        )

        val FACTORY = GainEffectFactory { session, gainDb, onControlChange -> DynamicsGain(session, gainDb, onControlChange) }
    }
}
