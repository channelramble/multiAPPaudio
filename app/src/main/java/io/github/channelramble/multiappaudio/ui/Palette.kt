package io.github.channelramble.multiappaudio.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build

/**
 * Material 3 colour roles from the phone's own dynamic palette (Material You), so the app matches
 * the system and the wallpaper. Android 14+ publishes the roles directly; on 12 and 13 they're
 * taken from the tonal palettes the roles are built from (system_accent1_600 is tone 40, _200 is
 * tone 80, and so on), with the surface containers blended between neighbouring tones.
 */
class Palette(context: Context) {
    val dark: Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    val primary: Int
    val onPrimary: Int
    val primaryContainer: Int
    val onPrimaryContainer: Int
    val secondaryContainer: Int
    val onSecondaryContainer: Int
    val tertiaryContainer: Int
    val onTertiaryContainer: Int
    val surface: Int
    val surfaceContainerLow: Int
    val surfaceContainer: Int
    val surfaceContainerHigh: Int
    val surfaceContainerHighest: Int
    val onSurface: Int
    val onSurfaceVariant: Int
    val outline: Int
    val outlineVariant: Int
    val errorContainer: Int
    val onErrorContainer: Int

    /** Status colours; Material has no "fine" or "warning" roles, so these are fixed hues. */
    val okContainer = if (dark) 0xFF1D4A2C.toInt() else 0xFFC7EFCF.toInt()
    val onOkContainer = if (dark) 0xFFC7EFCF.toInt() else 0xFF06290F.toInt()
    val warnContainer = if (dark) 0xFF5A4200.toInt() else 0xFFFFDF9E.toInt()
    val onWarnContainer = if (dark) 0xFFFFDF9E.toInt() else 0xFF261A00.toInt()

    init {
        fun c(id: Int) = context.getColor(id)
        if (Build.VERSION.SDK_INT >= 34) {
            fun role(light: Int, darkId: Int) = c(if (dark) darkId else light)
            primary = role(android.R.color.system_primary_light, android.R.color.system_primary_dark)
            onPrimary = role(android.R.color.system_on_primary_light, android.R.color.system_on_primary_dark)
            primaryContainer = role(android.R.color.system_primary_container_light, android.R.color.system_primary_container_dark)
            onPrimaryContainer = role(android.R.color.system_on_primary_container_light, android.R.color.system_on_primary_container_dark)
            secondaryContainer = role(android.R.color.system_secondary_container_light, android.R.color.system_secondary_container_dark)
            onSecondaryContainer = role(android.R.color.system_on_secondary_container_light, android.R.color.system_on_secondary_container_dark)
            tertiaryContainer = role(android.R.color.system_tertiary_container_light, android.R.color.system_tertiary_container_dark)
            onTertiaryContainer = role(android.R.color.system_on_tertiary_container_light, android.R.color.system_on_tertiary_container_dark)
            surface = role(android.R.color.system_surface_light, android.R.color.system_surface_dark)
            surfaceContainerLow = role(android.R.color.system_surface_container_low_light, android.R.color.system_surface_container_low_dark)
            surfaceContainer = role(android.R.color.system_surface_container_light, android.R.color.system_surface_container_dark)
            surfaceContainerHigh = role(android.R.color.system_surface_container_high_light, android.R.color.system_surface_container_high_dark)
            surfaceContainerHighest = role(android.R.color.system_surface_container_highest_light, android.R.color.system_surface_container_highest_dark)
            onSurface = role(android.R.color.system_on_surface_light, android.R.color.system_on_surface_dark)
            onSurfaceVariant = role(android.R.color.system_on_surface_variant_light, android.R.color.system_on_surface_variant_dark)
            outline = role(android.R.color.system_outline_light, android.R.color.system_outline_dark)
            outlineVariant = role(android.R.color.system_outline_variant_light, android.R.color.system_outline_variant_dark)
            errorContainer = role(android.R.color.system_error_container_light, android.R.color.system_error_container_dark)
            onErrorContainer = role(android.R.color.system_on_error_container_light, android.R.color.system_on_error_container_dark)
        } else {
            val n10 = c(android.R.color.system_neutral1_10)
            val n50 = c(android.R.color.system_neutral1_50)
            val n100 = c(android.R.color.system_neutral1_100)
            val n700 = c(android.R.color.system_neutral1_700)
            val n800 = c(android.R.color.system_neutral1_800)
            val n900 = c(android.R.color.system_neutral1_900)
            val n1000 = c(android.R.color.system_neutral1_1000)
            if (dark) {
                primary = c(android.R.color.system_accent1_200)
                onPrimary = c(android.R.color.system_accent1_800)
                primaryContainer = c(android.R.color.system_accent1_700)
                onPrimaryContainer = c(android.R.color.system_accent1_100)
                secondaryContainer = c(android.R.color.system_accent2_700)
                onSecondaryContainer = c(android.R.color.system_accent2_100)
                tertiaryContainer = c(android.R.color.system_accent3_700)
                onTertiaryContainer = c(android.R.color.system_accent3_100)
                surface = mix(n1000, n900, 0.6f) // tone 6
                surfaceContainerLow = n900 // 10
                surfaceContainer = mix(n900, n800, 0.2f) // 12
                surfaceContainerHigh = mix(n900, n800, 0.7f) // 17
                surfaceContainerHighest = mix(n800, n700, 0.2f) // 22
                onSurface = c(android.R.color.system_neutral1_100)
                onSurfaceVariant = c(android.R.color.system_neutral2_200)
                outline = c(android.R.color.system_neutral2_400)
                outlineVariant = c(android.R.color.system_neutral2_700)
                errorContainer = 0xFF93000A.toInt()
                onErrorContainer = 0xFFFFDAD6.toInt()
            } else {
                primary = c(android.R.color.system_accent1_600)
                onPrimary = c(android.R.color.system_accent1_0)
                primaryContainer = c(android.R.color.system_accent1_100)
                onPrimaryContainer = c(android.R.color.system_accent1_900)
                secondaryContainer = c(android.R.color.system_accent2_100)
                onSecondaryContainer = c(android.R.color.system_accent2_900)
                tertiaryContainer = c(android.R.color.system_accent3_100)
                onTertiaryContainer = c(android.R.color.system_accent3_900)
                surface = mix(n10, n50, 0.25f) // tone 98
                surfaceContainerLow = mix(n10, n50, 0.75f) // 96
                surfaceContainer = mix(n50, n100, 0.2f) // 94
                surfaceContainerHigh = mix(n50, n100, 0.6f) // 92
                surfaceContainerHighest = n100 // 90
                onSurface = n900
                onSurfaceVariant = c(android.R.color.system_neutral2_700)
                outline = c(android.R.color.system_neutral2_500)
                outlineVariant = c(android.R.color.system_neutral2_200)
                errorContainer = 0xFFFFDAD6.toInt()
                onErrorContainer = 0xFF410002.toInt()
            }
        }
    }

    companion object {
        /** [a] blended towards [b] by [t] (0..1), alpha included. */
        fun mix(a: Int, b: Int, t: Float): Int = Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).toInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
        )

        /** [color] with its alpha set to [alpha] (0..1). */
        fun alpha(color: Int, alpha: Float): Int =
            Color.argb((alpha.coerceIn(0f, 1f) * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))
    }
}
