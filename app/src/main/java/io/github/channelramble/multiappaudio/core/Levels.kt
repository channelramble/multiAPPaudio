package io.github.channelramble.multiappaudio.core

/**
 * The arithmetic behind the App volume controls: the panel's slider, - / + and mute button, and
 * the notification's - / +. Levels are saved as gains in dB (see AppVolumes); the controls show
 * the level in effect, which is capped at 100% while boost is off. A saved boost is kept for when
 * boost is turned back on, so a control that wouldn't change the level in effect must save
 * nothing: saving 100% over a boost would erase it. Pure, so Config and the tests share it.
 */
object Levels {

    /** The level in effect for a saved gain ([savedDb], 0 for none), in percent, up to [maxPercent]. */
    fun inEffect(savedDb: Float, maxPercent: Int): Int = AppVolumes.dbToPercent(savedDb).coerceAtMost(maxPercent)

    /**
     * The level an app's controls show: its [own], or where Music balance holds it ([held], null
     * while it doesn't), which is never above its own. Muted is muted, wherever it is held.
     */
    fun shown(own: Int, held: Int?): Int = if (own == 0 || held == null) own else minOf(held, own)

    /**
     * The gain to save when a control asks for [percent] (kept within 0..[maxPercent]), or null
     * when that is the level in effect already.
     */
    fun set(savedDb: Float, percent: Int, maxPercent: Int): Float? {
        val target = percent.coerceIn(0, maxPercent)
        return if (target == inEffect(savedDb, maxPercent)) null else AppVolumes.percentToDb(target)
    }

    /** One - / + step of [step] percent from the level in effect (see AppVolumes.stepPercent); null at either end. */
    fun step(savedDb: Float, up: Boolean, maxPercent: Int, step: Int): Float? =
        set(savedDb, AppVolumes.stepPercent(inEffect(savedDb, maxPercent), up, maxPercent, step), maxPercent)

    /**
     * The mute button. An app that can be heard is muted, and its saved gain (boost included) is
     * kept to come back to. A muted app goes back to that gain ([mutedFromDb]), or to 100% when
     * it was turned down to 0% some other way. Returns the gain to save and the one to keep for
     * unmuting (null: nothing to keep).
     */
    fun toggleMute(savedDb: Float, mutedFromDb: Float?, maxPercent: Int): Pair<Float, Float?> = when {
        inEffect(savedDb, maxPercent) > 0 -> AppVolumes.MIN_DB to savedDb
        mutedFromDb != null && AppVolumes.dbToPercent(mutedFromDb) > 0 -> mutedFromDb to null
        else -> 0f to null
    }
}
