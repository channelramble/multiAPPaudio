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

    /** The gain the engine reports right now, or null if it can't be read (the effect is dead). */
    fun readGain(): Float?

    /** False while another app's effect of the same kind on this session has taken over, or once dead. */
    fun hasControl(): Boolean

    /** Setting it throws if the engine refuses, so a level that isn't in effect is never recorded as set. */
    var enabled: Boolean

    fun release()
}

fun interface GainEffectFactory {
    /** [onControlChange] fires when this effect loses or regains control of the session's engine. */
    fun create(session: Int, onControlChange: (granted: Boolean) -> Unit): GainEffect
}

/**
 * [DynamicsProcessing] used as a plain gain: the input gain turns the session down or up, and the
 * limiter only works while boosting, so a boost can't clip.
 */
class DynamicsGain(session: Int, onControlChange: (Boolean) -> Unit) : GainEffect {

    private val effect: DynamicsProcessing

    init {
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            /* channelCount */ 2, // the effect adapts it to the session's real channel count
            /* preEqInUse */ false, 0,
            /* mbcInUse */ false, 0,
            /* postEqInUse */ false, 0,
            /* limiterInUse */ true,
        ).build()
        effect = DynamicsProcessing(PRIORITY, session, config)
        effect.setControlStatusListener { _, granted -> onControlChange(granted) }
    }

    override fun apply(gainDb: Float) {
        effect.setInputGainAllChannelsTo(engineDb(gainDb))
        effect.setLimiterAllChannelsTo(
            DynamicsProcessing.Limiter(
                /* inUse */ true, /* enabled */ gainDb > 0f, /* linkGroup */ 0,
                /* attackTime ms */ 1f, /* releaseTime ms */ 60f, /* ratio */ 10f,
                /* threshold dB */ -1f, /* postGain dB */ 0f,
            )
        )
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
        /** High priority so we keep control of the effect if an equalizer app attaches too. */
        private const val PRIORITY = Int.MAX_VALUE

        /** What 0% is sent to the engine as: far enough down that nothing is left to hear. */
        const val SILENT_DB = -120f

        /** The gain the engine is given for a saved level. */
        fun engineDb(gainDb: Float): Float = if (gainDb <= AppVolumes.MIN_DB) SILENT_DB else gainDb

        val FACTORY = GainEffectFactory { session, onControlChange -> DynamicsGain(session, onControlChange) }
    }
}
