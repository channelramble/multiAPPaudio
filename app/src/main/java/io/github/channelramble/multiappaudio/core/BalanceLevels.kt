package io.github.channelramble.multiappaudio.core

/**
 * How loud Music balance keeps the music under the rest, as the main screen offers it: Normal,
 * Low, Lowest, or anywhere between and around them with a slider. None of these is a level:
 * each is a number of dB further under the other sound than Normal, added to how far under it
 * every app is held anyway (see MusicBalance.down), so the balance goes on working the same
 * way, only aiming lower.
 *
 * Pure, so the screen, the settings and the tests share it.
 */
object BalanceLevels {

    val NAMES = listOf("Normal", "Low", "Lowest")

    /** How many dB further down than Normal each of [NAMES] is: a tad for Low, a good way for Lowest. */
    val DOWN_DB = listOf(0, 4, 10)

    /** The slider's ends: a little louder than Normal, and well under Lowest. */
    const val LOUDEST_DB = -3
    const val QUIETEST_DB = 16

    /** The slider runs from 0 (quietest) to this (loudest), a dB a step: further right is louder, as on any volume slider. */
    const val SLIDER_MAX = QUIETEST_DB - LOUDEST_DB

    fun sliderOf(downDb: Int): Int = (QUIETEST_DB - downDb).coerceIn(0, SLIDER_MAX)

    fun downOf(slider: Int): Int = QUIETEST_DB - slider.coerceIn(0, SLIDER_MAX)

    /** Where each of [NAMES] stands on the slider. */
    val MARKS: List<Int> = DOWN_DB.map(::sliderOf)

    /** The dB in effect: the slider's while it is in use ([custom]), the chosen level's otherwise. */
    fun downDb(level: Int, custom: Boolean, customDb: Int): Int =
        if (custom) customDb.coerceIn(LOUDEST_DB, QUIETEST_DB) else DOWN_DB[level.coerceIn(0, DOWN_DB.size - 1)]

    /** The level of [NAMES] that [downDb] is nearest to; of two as near, the quieter one. */
    fun nearest(downDb: Int): Int = DOWN_DB.indices.minByOrNull { kotlin.math.abs(DOWN_DB[it] - downDb) * 2 - if (DOWN_DB[it] > downDb) 1 else 0 } ?: 0

    /** [downDb] in words: the level's name where it is one, how far from Normal otherwise. */
    fun describe(downDb: Int): String {
        val named = DOWN_DB.indexOf(downDb)
        return when {
            named >= 0 -> NAMES[named]
            downDb < 0 -> "${-downDb} dB louder than Normal"
            else -> "$downDb dB quieter than Normal"
        }
    }

    /** What to add to the card's status ("On for X, kept low"), or null for Normal, which needs no saying. */
    fun label(downDb: Int): String? {
        val named = DOWN_DB.indexOf(downDb)
        return when {
            downDb == 0 -> null
            named >= 0 -> "kept ${NAMES[named].lowercase()}"
            else -> "kept ${describe(downDb)}"
        }
    }
}
